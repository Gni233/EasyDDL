use super::*;
use std::{fs, io, sync::atomic::AtomicUsize};

struct Fixture(Transfer);

impl Fixture {
    fn new(image: bool) -> Self {
        static NEXT: AtomicUsize = AtomicUsize::new(0);
        let folder = std::env::temp_dir().join(format!(
            "easyddl-media-test-{}-{}",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed),
        ));
        fs::create_dir(&folder).unwrap();
        Self(Transfer {
            referer: secure_media_url("https://mooc.ucas.edu.cn/dir/file?a=1").unwrap(),
            output: folder.join("附件"),
            image,
            canceled: false.into(),
        })
    }

    fn receive(&self, response: Response<Body>) -> Result<Option<Url>, String> {
        self.0.receive(&self.0.referer, response)
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0.output);
        let _ = fs::remove_dir(self.0.output.parent().unwrap());
    }
}

fn reply(status: u16, headers: &[(&str, &str)], bytes: &[u8]) -> Response<Body> {
    let mut builder = Response::builder().status(status);
    for &(key, value) in headers {
        builder = builder.header(key, value);
    }
    builder.body(Body::builder().data(bytes)).unwrap()
}

#[test]
fn cookies_preserve_order_and_exclude_invalid_pairs() {
    let header = cookie_header([
        ("name", "a=b"),
        ("untrusted", "one; forged=two"),
        ("", "empty"),
        ("unsafe\r", "name"),
        ("unsafe", "value\n"),
        ("k=v", "other"),
        ("ok", ""),
    ])
    .unwrap()
    .unwrap();
    assert_eq!(header.as_bytes(), b"name=a=b; ok=");
    assert!(header.is_sensitive());
    assert!(cookie_header([("bad name", "value")]).unwrap().is_none());
}

#[test]
fn authenticated_request_uses_only_the_cookie_set_for_its_hop() {
    use ureq::{http::Request, middleware::MiddlewareNext, SendBody};

    // This terminal middleware returns in-memory responses. No transmission,
    // DNS, or account is involved.
    fn mock(request: Request<SendBody>, _: MiddlewareNext) -> Result<Response<Body>, ureq::Error> {
        assert_eq!(request.method(), "GET");
        let headers = request.headers();
        assert_eq!(headers[header::ACCEPT_ENCODING], "identity");
        assert_eq!(
            headers[header::REFERER],
            "https://mooc.ucas.edu.cn/dir/file?a=1"
        );
        assert!(headers[header::REFERER].is_sensitive());
        match request.uri().host() {
            Some("mooc.ucas.edu.cn") => {
                assert!(headers[header::COOKIE].is_sensitive());
                assert_eq!(headers[header::COOKIE], "fixture=one");
                Ok(reply(
                    302,
                    &[("Location", "https://img.chaoxing.com/picture")],
                    b"",
                ))
            }
            Some("img.chaoxing.com") => {
                assert!(!headers.contains_key(header::COOKIE));
                Ok(reply(200, &[("Content-Type", "image/jpeg")], b"picture"))
            }
            _ => panic!("unexpected synthetic destination"),
        }
    }
    let agent = client_config().middleware(mock).build().new_agent();
    assert!(agent.config().https_only());
    assert_eq!(agent.config().max_redirects(), 0);
    let tls = agent.config().tls_config();
    assert_eq!(tls.provider(), TlsProvider::NativeTls);
    assert!(matches!(tls.root_certs(), RootCerts::PlatformVerifier));
    assert!(!tls.disable_verification());

    let file = Fixture::new(true);
    let transfer = &file.0;
    let cookies = cookie_header([("fixture", "one")]).unwrap();
    let invalid = Url::parse("https://outside.invalid/file").unwrap();
    assert!(transfer.get(&agent, &invalid, cookies.clone()).is_err());
    let next = transfer
        .get(&agent, &transfer.referer, cookies)
        .unwrap()
        .unwrap();
    assert!(!transfer.output.exists());
    assert!(transfer.get(&agent, &next, None).unwrap().is_none());
    assert_eq!(fs::read(&transfer.output).unwrap(), b"picture");
}

#[test]
fn redirects_are_manual_and_secure_at_each_hop() {
    let fixture = Fixture::new(false);
    for status in [301, 302, 303, 307, 308] {
        let next = fixture
            .receive(reply(status, &[("Location", "../next?x=%2B#local")], b"x"))
            .unwrap()
            .unwrap();
        assert_eq!(next.as_str(), "https://mooc.ucas.edu.cn/next?x=%2B");
    }
    let base = &fixture.0.referer;
    assert_eq!(
        redirect(base, "http://img.chaoxing.com:80/pic")
            .unwrap()
            .as_str(),
        "https://img.chaoxing.com/pic"
    );
    assert_eq!(
        redirect(base, "//pan.mooc.ucas.edu.cn/d").unwrap().as_str(),
        "https://pan.mooc.ucas.edu.cn/d"
    );
    for blocked in [
        "",
        "#foo",
        "javascript:void(0)",
        "file:///C:/temp",
        "//outside.invalid/p",
        "https://mooc.ucas.edu.cn.outside.invalid/",
        "https://u@chaoxing.com/",
        "//@chaoxing.com/",
        "https://sep.ucas.ac.cn/",
        "http://chaoxing.com:443/",
        "https://chaoxing.com:8080/",
        "/new\r\n",
        r"\\outside.invalid\path",
    ] {
        assert!(redirect(base, blocked).is_none(), "{blocked}");
    }
    assert!(fixture.receive(reply(302, &[], b"")).is_err());
    assert!(!fixture.0.output.exists());
    assert_eq!(MAX_REDIRECTS, 6);
}

#[test]
fn image_and_download_have_distinct_mime_and_length_limits() {
    let image = Fixture::new(true);
    for headers in [
        vec![],
        vec![("content-type", "text/html")],
        vec![("content-type", "application/pdf")],
        vec![
            ("content-type", "image/png"),
            ("content-length", "12582913"),
        ],
        vec![("content-type", "image/png"), ("content-length", "invalid")],
    ] {
        assert!(image.receive(reply(200, &headers, b"image")).is_err());
    }
    assert!(!image.0.output.exists());
    image
        .receive(reply(
            200,
            &[("content-type", "IMAGE/PNG; name=a")],
            b"image",
        ))
        .unwrap();
    assert_eq!(fs::read(&image.0.output).unwrap(), b"image");

    let file = Fixture::new(false);
    for headers in [
        vec![("content-length", "536870913")],
        vec![("content-length", "0")],
        vec![("content-type", "Text/HTML; charset=utf-8")],
        vec![
            ("content-type", "text/html"),
            ("content-disposition", "inline; filename=attachment"),
        ],
    ] {
        assert!(file.receive(reply(200, &headers, b"download")).is_err());
    }
    assert!(!file.0.output.exists());
    file.receive(reply(
        200,
        &[
            ("content-type", "text/html"),
            ("content-disposition", "Attachment; filename=test.html"),
        ],
        b"html",
    ))
    .unwrap();
    assert_eq!(fs::read(&file.0.output).unwrap(), b"html");
}

#[test]
fn incomplete_and_failed_copies_do_not_publish_or_replace_output() {
    let file = Fixture::new(false);
    for response in [
        reply(401, &[], b"error"),
        reply(206, &[], b"partial"),
        reply(200, &[], b""),
        reply(200, &[("content-length", "5")], b"four"),
        reply(200, &[("content-length", "3")], b"four"),
    ] {
        assert!(file.receive(response).is_err());
        assert!(!file.0.output.exists());
    }
    assert!(crate::native::is_new_file(&file.0.output));
    file.receive(reply(200, &[("content-length", "4")], b"four"))
        .unwrap();
    assert!(!crate::native::is_new_file(&file.0.output));
    assert!(file.receive(reply(200, &[], b"replacement")).is_err());
    assert_eq!(fs::read(&file.0.output).unwrap(), b"four");
}

#[test]
fn legacy_image_placeholder_must_be_empty_and_unlinked() {
    let mut image = Fixture::new(true);
    image
        .0
        .output
        .set_file_name("easyddl-course-image-123456.tmp");
    fs::write(&image.0.output, []).unwrap();
    assert!(image.0.image_placeholder());
    let headers = [("Content-Type", "image/png")];
    let link = image.0.output.with_extension("other");
    if fs::hard_link(&image.0.output, &link).is_ok() {
        assert!(image.receive(reply(200, &headers, b"image")).is_err());
        assert_eq!(fs::metadata(&link).unwrap().len(), 0);
        fs::remove_file(link).unwrap();
    }
    let incomplete = [headers[0], ("Content-Length", "6")];
    assert!(image.receive(reply(200, &incomplete, b"short")).is_err());
    assert_eq!(fs::metadata(&image.0.output).unwrap().len(), 0);
    image.receive(reply(200, &headers, b"image")).unwrap();
    assert!(!image.0.image_placeholder());
    assert!(image.receive(reply(200, &headers, b"replace")).is_err());
    assert_eq!(fs::read(&image.0.output).unwrap(), b"image");
    let other = Fixture::new(true);
    fs::write(&other.0.output, []).unwrap();
    assert!(other.receive(reply(200, &headers, b"image")).is_err());
}

#[test]
fn unknown_lengths_are_capped_even_across_read_boundaries() {
    let file = Fixture::new(false);
    let mut sink = Vec::new();
    file.0
        .stream(&mut &b"1234"[..], &mut sink, 4, None)
        .unwrap();
    assert_eq!(sink, b"1234");
    let mut sink = Vec::new();
    assert!(file
        .0
        .stream(&mut io::repeat(7).take(32769), &mut sink, 32768, None)
        .is_err());
    assert_eq!(sink.len(), 32768);
}

#[test]
fn cancel_during_a_read_discards_already_received_bytes() {
    struct CancelDuringRead<'a>(&'a AtomicBool);
    impl Read for CancelDuringRead<'_> {
        fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
            buf[0] = 1;
            self.0.store(true, Ordering::Release);
            Ok(1)
        }
    }
    let file = Fixture::new(false);
    let mut sink = Vec::new();
    let mut reader = CancelDuringRead(&file.0.canceled);
    assert!(file.0.stream(&mut reader, &mut sink, 4, None).is_err());
    assert!(sink.is_empty());
    assert!(file.receive(reply(200, &[], b"payload")).is_err());
    assert!(!file.0.output.exists());
}
