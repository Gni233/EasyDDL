use super::*;
use crate::net::Failure;
use crate::pending::{complete, Verified};
use easyddl_domain::Inbox;
use easyddl_rules::{Rule, Scope};

const PUBLIC: &str = "https://faculty.example.org/";
const SECOND: &str = "https://campus.example.org/announcements";
const CALENDAR: &str = "https://calendar.example.org/share?key=offline-secret";
const PUBLISHER: &str = "示例大学商学院";

fn sample() -> Inbox {
    let mut inbox = Inbox::default();
    propose(
        &mut inbox,
        PUBLISHER,
        PUBLIC,
        Scope::new(&["EVENT"]),
        "NOTICES",
    )
    .unwrap();
    inbox
}

#[test]
fn local_sources_and_mixed_case_query_tokens() {
    let mut inbox = Inbox::default();
    add(&mut inbox, CALENDAR, true).unwrap();
    add(&mut inbox, PUBLIC, false).unwrap();
    add(&mut inbox, "https://FACULTY.example.org:443", false).unwrap();
    assert_eq!(list(&inbox), [CALENDAR, PUBLIC]);
    assert!(Rule::from_inbox(&inbox).calendar_feed(CALENDAR));
    assert!(add(&mut inbox, PUBLIC, true).is_err());
    let before = inbox.clone();
    assert!(replace(&mut inbox, &[PUBLIC.into(), "http://example.org/".into()]).is_err());
    assert_eq!(before, inbox);
    remove(&mut inbox, CALENDAR).unwrap();
    assert_eq!(list(&inbox), [PUBLIC]);
    assert_eq!(inbox.get("feed.1"), "");
    assert!(!Rule::from_inbox(&inbox).calendar_feed(CALENDAR));
    let direct = discover(
        "跟进北大教务公告，并且关注 GitHub demo/reader 的版本发布",
        &inbox,
    )
    .unwrap();
    assert!(direct
        .iter()
        .any(|t| t.address == "https://dean.pku.edu.cn/web/notice.php"));
    assert!(direct
        .iter()
        .any(|t| t.address == "https://github.com/demo/reader/releases.atom" && t.release));
}

#[test]
fn suggestions_are_bounded_to_public_publisher_and_section() {
    let inbox = Inbox::default();
    let request = "跟进示例大学商学院官网通知公告里的研讨会报名";
    let suggest = |instruction: &str, name: &str, address: &str| {
        suggestion(&inbox, instruction, name, address, Scope::new(&["EVENT"]))
    };
    let site = suggest(request, PUBLISHER, PUBLIC).unwrap().unwrap();
    assert_eq!(site.section, "NOTICES");
    assert_eq!(Pending::from_json(&site.json()).unwrap(), site);
    assert_eq!(
        suggest("跟进示例大学商学院官网新闻动态", PUBLISHER, PUBLIC)
            .unwrap()
            .unwrap()
            .section,
        "NEWS"
    );
    for (request, who, address) in [
        (request, "其他大学", PUBLIC),
        (request, PUBLISHER, "http://example.org"),
        (request, PUBLISHER, "https://intranet.internal/"),
        (request, PUBLISHER, "https://127.0.0.1/"),
        (request, PUBLISHER, "https://news.example.test/"),
        (request, PUBLISHER, "https://example.org:8443/blog/"),
        (request, PUBLISHER, "https://example.org/?key=secret"),
        ("不要跟进示例大学商学院官网", PUBLISHER, PUBLIC),
        (
            "跟进示例大学商学院官网 https://example.org/news",
            PUBLISHER,
            PUBLIC,
        ),
        ("跟进示例大学商学院内部网站", PUBLISHER, PUBLIC),
        ("只汇入微信里的示例大学商学院官网通知", PUBLISHER, PUBLIC),
        ("跟进ExampleWare官网", "Example", PUBLIC),
    ] {
        assert!(suggest(request, who, address).is_err(), "{request} / {who}")
    }
}

#[test]
fn correcting_and_retrying_invalidates_old_pending_job() {
    let mut inbox = sample();
    let old = pending(&inbox).remove(0);
    let request = format!("请把示例大学商学院的地址改为 {SECOND}。");
    let (id, value) = correction(&inbox, &request).unwrap().unwrap();
    assert_eq!(id, old.id);
    assert_eq!(value, SECOND);
    assert!(correct(&mut inbox, &id, "https://faculty.example.org:443").is_err());
    assert!(correct(&mut inbox, &id, CALENDAR).is_err());
    correct(&mut inbox, &id, &value).unwrap();
    let updated = pending(&inbox).remove(0);
    assert_ne!(updated.id, id);
    assert_eq!(updated.scope, old.scope);
    assert!(complete(
        &mut inbox,
        &old,
        Ok(Verified {
            address: PUBLIC.into(),
            discovery: PUBLIC.into()
        }),
        500
    )
    .unwrap()
    .is_none());
    edit_pending(&mut inbox, &updated.id, true).unwrap();
    let retried = pending(&inbox).remove(0);
    assert_ne!(retried.id, updated.id);
    edit_pending(&mut inbox, &retried.id, false).unwrap();
    assert_eq!(inbox.get("pendingWebsites"), "");
    assert!(list(&inbox).is_empty());
}

#[test]
fn pending_backoff_is_independent_and_verified_address_is_recorded() {
    let mut inbox = sample();
    let mut now = 1_800_000_000_000i64;
    for wait in [15, 30, 60, 120, 240, 360, 360] {
        let old = pending(&inbox).remove(0);
        complete(&mut inbox, &old, Err(Failure::http(503)), now)
            .unwrap()
            .unwrap()
            .unwrap_err();
        let after = pending(&inbox).remove(0);
        assert_eq!(after.next, now + wait * 60_000);
        assert!(after.attempts <= 6);
        now = after.next;
    }
    let last = pending(&inbox).remove(0);
    complete(&mut inbox, &last, Err(Failure::http(403)), now)
        .unwrap()
        .unwrap()
        .unwrap_err();
    assert_eq!(pending(&inbox)[0].next, -1);
    edit_pending(&mut inbox, &last.id, true).unwrap();
    let new = pending(&inbox).remove(0);
    let resolved = "https://faculty.example.org/news";
    complete(
        &mut inbox,
        &new,
        Ok(Verified {
            address: resolved.into(),
            discovery: PUBLIC.into(),
        }),
        now,
    )
    .unwrap()
    .unwrap()
    .unwrap();
    let rule = Rule::from_inbox(&inbox);
    assert_eq!(list(&inbox), [resolved]);
    assert!(rule.verified_websites.contains(resolved));
    assert_eq!(rule.website_names[resolved].publisher, PUBLISHER);
    assert_eq!(rule.website_names[resolved].discovery_address, PUBLIC);
    assert_eq!(rule.for_web(resolved).kinds, new.scope.kinds);
    assert!(pending(&inbox).is_empty());
    remove(&mut inbox, resolved).unwrap();
    let after = Rule::from_inbox(&inbox);
    assert!(
        after.verified_websites.is_empty()
            && after.website_names.is_empty()
            && after.web_scopes.is_empty()
    );
}

#[test]
fn direct_addition_replaces_pending_and_never_exceeds_twelve_sources() {
    let mut inbox = sample();
    let sites = (0..12)
        .map(|i| format!("https://site{i}.example.org/feed"))
        .collect::<Vec<_>>();
    assert!(replace(&mut inbox, &sites).is_err());
    assert_eq!(pending(&inbox).len(), 1);
    add(&mut inbox, PUBLIC, false).unwrap();
    assert!(pending(&inbox).is_empty());
    replace(&mut inbox, &sites).unwrap();
    assert!(add(&mut inbox, SECOND, false).is_err());
    assert_eq!(list(&inbox), sites);
}
