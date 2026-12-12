use easyddl_domain::{Evidence, Inbox, Input};
use easyddl_rules::*;

const CAL: &str = "https://calendar.example.org/share?access=fixture-secret";
const SECOND: &str = "https://calendar.example.net/archive.ics";
const WEB: &str = "https://example.org/registration.atom";
const PRIVATE_QUERY: &str = "https://program.example.test/feed?key=MiXed+token";

#[test]
fn calendar_addresses_are_private_and_do_not_enable_unrelated_sources() {
    let mut inbox = Inbox::default();
    Rule::empty().write(&mut inbox).unwrap();
    let p = preview(&inbox, &format!("汇入日历 {CAL}，{SECOND}")).unwrap();
    assert_eq!(p.feeds, [CAL, SECOND]);
    assert!(p.intake.sources.is_empty());
    assert!(p.intake.calendar_feed(CAL));
    assert!(p.intake.calendar_feed(SECOND));
    assert!(p.intake.uses_web(CAL));
    assert!(!p.intake.uses_web(WEB));
    assert!(!p.preview.contains("fixture-secret"));
    assert!(!p.memory.encoded().unwrap().contains("fixture-secret"));
    assert!(!p
        .memory
        .model_context()
        .to_string()
        .contains("calendar.example.org"));
    p.apply(&mut inbox).unwrap();
    let restored = Rule::try_from_inbox(&inbox).unwrap();
    assert_eq!(restored, p.intake);
    let mut i = Input {
        evidence: Evidence {
            channel: "WEB".into(),
            ..Evidence::default()
        },
        ..Input::default()
    };
    i.extra.insert("webAddress".into(), CAL.into());
    assert!(restored.accepts_input(&i, "SCHEDULE", ""));
    assert!(!restored.accepts_input(&i, "HOMEWORK", ""));
    i.extra.insert("webAddress".into(), WEB.into());
    assert!(!restored.authorizes(&i));
    undo_last(&mut inbox).unwrap();
    assert_eq!(inbox.get("feed.0"), "");
}

#[test]
fn mixed_calendar_and_sources_are_independent() {
    let mut inbox = Inbox::default();
    let p = preview(&inbox, &format!("汇入 QQ 作业并同步日历 {CAL}，微信报名")).unwrap();
    assert!(p.intake.calendar_feed(CAL));
    assert_eq!(
        p.intake.for_source("QQ").kinds,
        ["HOMEWORK".to_owned()].into()
    );
    assert_eq!(
        p.intake.for_source("WECHAT").kinds,
        ["EVENT".to_owned()].into()
    );
    p.apply(&mut inbox).unwrap();
    let p = preview(&inbox, &format!("汇入网页报名 {WEB}，同时接入日历")).unwrap();
    assert!(p.intake.calendar_feed(CAL));
    assert!(!p.intake.calendar_feed(WEB));
    assert!(p.calendar_address_pending);
    assert_eq!(p.feeds, [CAL, WEB]);
    p.apply(&mut inbox).unwrap();
    assert!(calendar_pending(&inbox));
    let next = preview(&inbox, SECOND).unwrap();
    assert!(!next.calendar_address_pending);
    assert!(next.intake.calendar_feed(SECOND));
    assert!(
        !preview(&inbox, "取消待接入的日历。")
            .unwrap()
            .calendar_address_pending
    );
    let shared = preview(&Inbox::default(), &format!("汇入 QQ 作业和日历 {CAL}")).unwrap();
    assert!(shared.intake.uses_source("QQ") && shared.intake.calendar_feed(CAL));
}

#[test]
fn deferred_entries_keep_separate_scopes_and_ordinal_identity() {
    let mut inbox = Inbox::default();
    let first = preview(
        &inbox,
        "再收一个新网页的报名，关键词是讲座，另一个新网页的资料，关键词是手册，同时接入日历",
    )
    .unwrap();
    assert_eq!(first.pending_web_addresses.len(), 2);
    assert!(first.calendar_address_pending);
    assert_eq!(first.pending_web_addresses[0].scope.keywords, ["讲座"]);
    assert_eq!(first.pending_web_addresses[1].scope.keywords, ["手册"]);
    assert_eq!(first.intake, Rule::default());
    first.apply(&mut inbox).unwrap();
    assert_eq!(pending_addresses(&inbox), first.pending_web_addresses);
    assert_eq!(
        decode_pending_addresses(r#"{"kinds":["SCHEDULE"],"keywords":[]}"#).unwrap()[0].id,
        "00000000-0000-0000-0000-000000000001"
    );
    assert!(preview(&inbox, &format!("网页地址为 {WEB}")).is_err());
    let second = preview(&inbox, &format!("第 ２ 个网页的地址是：{PRIVATE_QUERY}")).unwrap();
    assert_eq!(second.feeds, [PRIVATE_QUERY]);
    assert_eq!(second.pending_web_addresses.len(), 1);
    assert!(second.calendar_address_pending);
    assert_eq!(second.intake.for_web(PRIVATE_QUERY).keywords, ["手册"]);
    assert!(!second.preview.contains("MiXed+token"));
    assert!(!second.memory.encoded().unwrap().contains("MiXed+token"));
    let both = preview(
        &inbox,
        &format!("日历链接为{CAL}以及第二个网页地址是{PRIVATE_QUERY}"),
    )
    .unwrap();
    assert!(!both.calendar_address_pending);
    assert!(both.intake.calendar_feed(CAL));
    assert_eq!(both.intake.for_web(PRIVATE_QUERY).keywords, ["手册"]);
    let multi=preview(&inbox,&format!("第一个网页地址是{WEB}\nhttps://manual2.example.test/feed；第二个网页地址是{PRIVATE_QUERY}")).unwrap();
    assert_eq!(multi.feeds.len(), 3);
    assert_eq!(
        multi
            .intake
            .for_web("https://manual2.example.test/feed")
            .keywords,
        ["讲座"]
    );
    assert!(multi.pending_web_addresses.is_empty());
    assert!(preview(
        &inbox,
        &format!("第一个网页地址是{WEB}，第二个网页地址是{WEB}")
    )
    .is_err());
    let removed = preview(&inbox, "取消第二个待接入的网页").unwrap();
    assert_eq!(removed.pending_web_addresses.len(), 1);
    assert_eq!(removed.pending_web_addresses[0].scope.keywords, ["讲座"]);
}

#[test]
fn explicit_public_sources_and_literal_links() {
    let i = Inbox::default();
    let t = requested(
        "跟进北大教务公告，并且关注 GitHub demo/reader 的版本发布",
        &i,
    )
    .unwrap();
    assert!(t
        .iter()
        .any(|v| v.address == "https://dean.pku.edu.cn/web/notice.php"));
    assert!(t
        .iter()
        .any(|v| v.address == "https://github.com/demo/reader/releases.atom" && v.release));
    assert_eq!(
        requested("汇入国科大官网公告", &i).unwrap()[0].address,
        UCAS_NOTICES
    );
    assert!(requested("汇入国科大在线作业", &i).unwrap().is_empty());
    assert!(requested("只收微信群里的北大教务公告", &i)
        .unwrap()
        .is_empty());
    assert!(requested("不要跟进北大教务公告", &i).unwrap().is_empty());
    assert_eq!(
        requested(&format!("接入网页 {PRIVATE_QUERY}"), &i).unwrap()[0].address,
        PRIVATE_QUERY
    );
    let mut inbox = Inbox::default();
    let p = preview(&inbox, &format!("接入网页 {WEB} 只收报名，关键词是讲座")).unwrap();
    assert_eq!(p.feeds, [WEB]);
    assert_eq!(p.intake.for_web(WEB).keywords, ["讲座"]);
    p.apply(&mut inbox).unwrap();
    let scoped = preview(&inbox, &format!("网页 {WEB} 只收资料，关键词改为手册")).unwrap();
    assert_eq!(scoped.intake.for_web(WEB).keywords, ["手册"]);
    assert_eq!(
        scoped.intake.for_web(WEB).kinds,
        ["REFERENCE".to_string()].into()
    );
}

#[test]
fn unsupported_urls_cannot_be_confirmed() {
    for address in [
        "http://example.org/feed",
        "https://name@foo.example.org/",
        "https://example.org/feed#frag",
        "https://127.0.0.1/",
        "https://127.1/",
        "https://localhost/",
        "https://internal.local/",
        "https://10.20.0.1/",
        "https://[::1]/",
        "https://[::ffff:127.0.0.1]/",
        "https://169.254.169.254/",
        "https://foo.invalid\\@example.org/feed",
    ] {
        assert!(!valid_address(address), "{address}");
        assert!(
            preview(&Inbox::default(), &format!("接入网页 {address}")).is_err(),
            "{address}"
        );
    }
}
