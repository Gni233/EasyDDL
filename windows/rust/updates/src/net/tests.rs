use super::*;
use crate::test_support::Offline;
const ASSET: &str =
    "https://github.com/Gni233/EasyDDL/releases/download/v0.6.1/easyddl-win-x64-0.6.1.zip";

#[test]
fn checks_every_redirect_and_keeps_signed_query_strings() {
    let client = Offline::default();
    let final_url = "https://release-assets.githubusercontent.com/asset?sig=abc&path=a%2Fb";
    client.redirect(301, "/next");
    client.redirect(302, "https://objects.githubusercontent.com/next");
    client.redirect(307, final_url);
    client.respond(200, b"ok");
    let mut bytes = Vec::new();
    get(&client, ASSET, &AtomicBool::new(false))
        .unwrap()
        .read_to_end(&mut bytes)
        .unwrap();
    assert_eq!(bytes, b"ok");
    assert_eq!(
        client.requests(),
        [
            ASSET,
            "https://github.com/next",
            "https://objects.githubusercontent.com/next",
            final_url
        ]
    );
}

#[test]
fn blocks_untrusted_locations_before_io() {
    for redirect in [
        "http://github.com/file",
        "https://github.com:8080/file",
        "https://github.com.evil.invalid/file",
        "https://github.com@other.invalid/file",
        "https://user@github.com/file",
        "https://@github.com/file",
        "//untrusted.invalid/path",
        "file:///C:/file",
        "https://api.github.com/repos/",
        "https://github.com/file#frag",
        "https://github.com\\@other.invalid/file",
        "\n/next",
        "",
    ] {
        let client = Offline::default();
        client.redirect(302, redirect);
        client.respond(200, "unreachable");
        assert!(
            get(&client, ASSET, &AtomicBool::new(false)).is_err(),
            "{redirect}"
        );
        assert_eq!(client.requests(), [ASSET]);
    }
    let client = Offline::default();
    client.redirect(301, ASSET);
    assert!(get(&client, CATALOG, &AtomicBool::new(false)).is_err());
    assert_eq!(client.requests(), [CATALOG]);
}

#[test]
fn bounded_redirects_and_no_io_after_cancellation() {
    let client = Offline::default();
    for _ in 0..7 {
        client.redirect(308, ASSET);
    }
    assert!(get(&client, ASSET, &AtomicBool::new(false)).is_err());
    assert!(get(&client, ASSET, &AtomicBool::new(true)).is_err());
    assert_eq!(client.requests().len(), 6);
}

#[test]
fn refuses_partial_or_unexpected_responses() {
    for status in [204, 206, 302, 304, 429, 500] {
        let client = Offline::default();
        client.respond(status, "not a package");
        assert!(get(&client, ASSET, &AtomicBool::new(false)).is_err());
    }
}
