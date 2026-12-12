use super::*;
use crate::test_support::{wait_until, Offline};
use std::fs;
const ENDPOINT: &str = "https://feedback.invalid/feedback";
const PNG: &[u8] = b"\x89PNG\r\n\x1a\n1234";
const JPEG: &[u8] = b"\xff\xd8\xff123456789";
const GIF: &[u8] = b"GIF89a123456";
const WEBP: &[u8] = b"RIFF1234WEBP";

fn finished(session: &FeedbackSession) -> FeedbackScreen {
    wait_until(|| !session.screen().sending);
    session.screen()
}

#[test]
fn disabled_or_unsafe_endpoints_never_send() {
    assert!(endpoint(DEFAULT_URL).is_some());
    assert!(endpoint(" https://feedback.invalid:444/feedback ").is_some());
    let client = Arc::new(Offline::default());
    for bad in [
        "",
        "http://feedback.invalid",
        "https:/broken",
        "https:///host/path",
        "https://",
        "https://host/feedback#fragment",
        "https://host/feedback?token=value",
        "https://user:pass@host/feedback",
        "https://@host/path",
        "https://host\\other/path",
        "https://host/p a t h",
        "file:///path",
    ] {
        let session = FeedbackSession::with_client(bad, client.clone());
        assert!(!session.screen().enabled, "{bad}");
        assert_eq!(session.send("synthetic", &[]), Err(DISABLED.into()));
    }
    assert!(client.requests().is_empty());
}

#[test]
fn duplicate_clicks_while_sending_do_not_submit_twice() {
    use std::{sync::mpsc, time::Duration};
    struct Paused {
        client: Offline,
        resume: Mutex<mpsc::Receiver<()>>,
    }
    impl Transport for Paused {
        fn request(&self, request: Request<'_>) -> Result<crate::net::Response, String> {
            lock(&self.resume)
                .recv_timeout(Duration::from_secs(5))
                .map_err(|_| "timeout")?;
            self.client.request(request)
        }
    }
    let (resume, rx) = mpsc::channel();
    let client = Arc::new(Paused {
        client: Offline::default(),
        resume: Mutex::new(rx),
    });
    client.client.confirm(200);
    let session = FeedbackSession::with_client(ENDPOINT, client.clone());
    session.send("first", &[]).unwrap();
    assert!(session.screen().sending && !session.screen().enabled);
    assert!(session.send("second", &[]).is_err());
    resume.send(()).unwrap();
    assert!(finished(&session).delivered);
    assert_eq!(client.client.messages().len(), 1);
    assert_eq!(client.client.messages()[0]["text"], "first");
}

#[test]
fn validates_text_using_utf16_and_limits_unique_files() {
    let client = Arc::new(Offline::default());
    let session = FeedbackSession::with_client(ENDPOINT, client.clone());
    assert_eq!(session.screen().status, IMAGE_LIMIT);
    assert!(session.send(" \n\t ", &[]).is_err());
    assert!(session.send(&"文".repeat(4001), &[]).is_err());
    assert!(session.send(&"🙂".repeat(2001), &[]).is_err());
    assert!(validate(&"🙂".repeat(2000), &[]).is_ok());
    let paths: Vec<PathBuf> = ["a", "A", "b", "c", "d"]
        .into_iter()
        .map(PathBuf::from)
        .collect();
    assert_eq!(validate("", &paths[..4]).unwrap().len(), 3);
    assert_eq!(session.send("", &paths).unwrap_err(), IMAGE_LIMIT);
    assert!(client.requests().is_empty());
}

#[test]
fn detects_content_instead_of_extensions_and_enforces_two_megabytes() {
    for (data, format) in [
        (PNG, "png"),
        (JPEG, "jpg"),
        (WEBP, "webp"),
        (GIF, "gif"),
        (b"GIF87a123456", "gif"),
    ] {
        assert_eq!(image_format(data), Some(format));
    }
    assert_eq!(image_format(b"GIF89a"), None);
    assert_eq!(image_format(b"RIFF1234AVI "), None);
    let home = tempfile::tempdir().unwrap();
    let image = home.path().join("photo.png");
    let client = Arc::new(Offline::default());
    let session = FeedbackSession::with_client(ENDPOINT, client.clone());
    for (bytes, expected) in [
        (None, BAD_FILE),
        (Some(b"not an image".to_vec()), BAD_FORMAT),
        (Some(vec![0; MAX_IMAGE_BYTES + 1]), LARGE_FILE),
    ] {
        if let Some(bytes) = bytes {
            fs::write(&image, bytes).unwrap();
        }
        session.send("", std::slice::from_ref(&image)).unwrap();
        let screen = finished(&session);
        assert_eq!(screen.status, expected);
        assert!(screen.enabled && !screen.delivered);
    }
    assert!(client.requests().is_empty());
    let mut exact = PNG.to_vec();
    exact.resize(MAX_IMAGE_BYTES, 0);
    fs::write(&image, exact).unwrap();
    assert_eq!(read_image(&image).unwrap().0.len(), MAX_IMAGE_BYTES);
}

#[test]
fn only_explicit_feedback_and_image_bytes_are_sent() {
    let home = tempfile::tempdir().unwrap();
    let first = home.path().join("private-location.jpg");
    let second = home.path().join("another.webp");
    fs::write(&first, PNG).unwrap();
    fs::write(&second, JPEG).unwrap();
    let client = Arc::new(Offline::default());
    let session = FeedbackSession::with_client(ENDPOINT, client.clone());
    client.confirm(201);
    assert!(client.requests().is_empty());
    session
        .send("  中文 \"quoted\"\n内容 ", &[first.clone(), second, first])
        .unwrap();
    let screen = finished(&session);
    assert!(screen.delivered && !screen.enabled);
    assert_eq!(screen.status, "反馈已送达");
    assert!(session.send("duplicate", &[]).is_err());
    let body = &client.messages()[0];
    assert_eq!(client.requests(), [ENDPOINT]);
    assert_eq!(body["text"], "中文 \"quoted\"\n内容");
    assert_eq!(body.as_object().unwrap().len(), 3);
    assert!(!body.to_string().contains("private-location"));
    assert_eq!(body["images"].as_array().unwrap().len(), 2);
    assert_eq!(body["images"][0]["format"], "png");
    assert_eq!(body["images"][0]["data"], STANDARD.encode(PNG));
    assert_eq!(body["images"][1]["format"], "jpg");
    assert_eq!(body["images"][1]["data"], STANDARD.encode(JPEG));
    let id = Uuid::parse_str(body["id"].as_str().unwrap()).unwrap();
    assert_eq!(id.get_version_num(), 4);
}

#[test]
fn rejects_redirects_limits_receipts_and_reuses_id_on_exact_retries() {
    let client = Arc::new(Offline::default());
    let session = FeedbackSession::with_client(ENDPOINT, client.clone());
    client.redirect(307, "https://other.invalid/");
    client.respond(429, "");
    client.respond(200, r#"{"received":true,"id":"different"}"#);
    client.respond(201, vec![b' '; 513]);
    client.respond(500, b"");
    client.confirm(200);
    for (text, expected) in [
        ("first", FAILURE),
        ("first", "发送过于频繁，请稍后再试。"),
        ("first", NO_RECEIPT),
        ("edited", NO_RECEIPT),
        ("edited", FAILURE),
        ("edited", "反馈已送达"),
    ] {
        session.send(text, &[]).unwrap();
        assert_eq!(finished(&session).status, expected);
    }
    assert_eq!(client.requests(), [ENDPOINT; 6]);
    let messages = client.messages();
    assert_eq!(messages[0]["id"], messages[2]["id"]);
    assert_ne!(messages[2]["id"], messages[3]["id"]);
    assert_eq!(messages[3]["id"], messages[5]["id"]);
}

#[test]
fn image_only_retry_watches_content_changes_at_the_same_path() {
    let home = tempfile::tempdir().unwrap();
    let image = home.path().join("picture.gif");
    let client = Arc::new(Offline::default());
    let session = FeedbackSession::with_client(ENDPOINT, client.clone());
    client.respond(201, "{}");
    client.confirm(200);
    for bytes in [GIF, WEBP] {
        fs::write(&image, bytes).unwrap();
        session.send("", std::slice::from_ref(&image)).unwrap();
        finished(&session);
    }
    let messages = client.messages();
    assert_ne!(messages[0]["id"], messages[1]["id"]);
    assert!(session.screen().delivered);
}
