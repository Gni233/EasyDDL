use super::*;
use crate::test_support::Temp;
use easyddl_domain::Evidence;
use easyddl_rules::Scope;

fn scope() -> Scope {
    Scope {
        keywords: vec!["校内".into(), "竞赛".into()],
        excluded_keywords: vec!["广告".into()],
        require_all_keywords: true,
        ..Scope::new(&["EVENT"])
    }
}
fn app() -> Binding {
    Binding {
        identity: "fixture.app".into(),
        label: "验证应用".into(),
        scope: scope(),
    }
}
fn inbox() -> Inbox {
    let mut inbox = Inbox::default();
    change_bindings(
        &mut inbox,
        &[Change {
            before: None,
            after: Some(app()),
        }],
    )
    .unwrap();
    let mut rule = Rule::from_inbox(&inbox);
    for source in CHATS {
        rule.filter_group(
            source,
            "活动组",
            &scope().kinds,
            Some(&scope().keywords),
            true,
            &scope().excluded_keywords,
        )
        .unwrap();
    }
    rule.write(&mut inbox).unwrap();
    inbox
}
fn delivery(channel: &str, origin: &str, body: &str, key: &str, at: i64) -> (Input, Candidate) {
    (
        Input {
            evidence: Evidence {
                channel: channel.to_owned(),
                origin: origin.to_owned(),
                body: body.into(),
                time: at,
                ..Default::default()
            },
            ..Default::default()
        },
        Candidate {
            kind: "EVENT".into(),
            key: key.to_owned(),
            title: body.to_owned(),
            ..Default::default()
        },
    )
}

#[test]
fn excludes_repeated_items_and_success_resets_streak() {
    let temp = Temp::new();
    let mut inbox = inbox();
    let full = Rule::from_inbox(&inbox);
    let stamp = now();
    let send = |body: &str, key: &str, offset: i64| {
        let (input, candidate) = delivery("APP", "验证应用", body, key, stamp - offset);
        let passed = app()
            .route(&full)
            .accepts("APP", "EVENT", "验证应用", body, "");
        let row = application(&app(), &full, &input, &candidate, passed);
        observe(temp.path(), row.into_iter().collect(), stamp).unwrap();
    };
    for i in 90..100 {
        send("校内讲座", "one", i);
    }
    send("校内广告", "ad", 75);
    send("报名", "both", 72);
    send("校内招聘", "two", 62);
    assert!(suggestion(temp.path(), &inbox, stamp).is_none());
    send("校内分享", "three", 50);
    let proposed = suggestion(temp.path(), &inbox, stamp).unwrap();
    assert!(proposed.message.contains("三条报名都缺少「竞赛」"));
    assert!(proposed.preview.contains("关键词 校内、竞赛"));
    let mut after = inbox.clone();
    apply_suggestion(&mut after, &proposed).unwrap();
    let updated = &bindings(&after).unwrap()["fixture.app"].scope;
    assert!(!updated.require_all_keywords);
    assert_eq!(updated.keywords, scope().keywords);
    assert_eq!(updated.excluded_keywords, scope().excluded_keywords);
    assert!(apply_suggestion(&mut after, &proposed).is_err());
    assert!(suggestion(temp.path(), &after, stamp).is_none());
    assert!(keep(&temp.path().join("absent"), &proposed, stamp - 49).is_err());
    keep(temp.path(), &proposed, stamp - 49).unwrap();
    send("校内讲座", "one", 45);
    send("校内补录", "delayed", 55);
    send("校内讲座", "four", 40);
    send("校内会议", "five", 30);
    assert!(suggestion(temp.path(), &inbox, stamp).is_none());
    send("校内演示", "six", 20);
    assert!(suggestion(temp.path(), &inbox, stamp).is_some());
    send("校内竞赛演示", "pass", 10);
    assert!(suggestion(temp.path(), &inbox, stamp).is_none());
    let file = std::fs::read_to_string(temp.path().join(FILE)).unwrap();
    assert!(
        file.contains("keep\t")
            && !file.contains("讲座")
            && !file.contains("fixture.app")
            && !file.contains("校内")
    );
    let mut changed = full;
    changed.excluded_keywords.push("新的排除".into());
    changed.write(&mut inbox).unwrap();
    assert!(apply_suggestion(&mut inbox, &proposed).is_err());
}

#[test]
fn named_signals_remain_platform_local_and_expire() {
    let temp = Temp::new();
    let mut inbox = inbox();
    let full = Rule::from_inbox(&inbox);
    let stamp = now();
    let send = |source: &str, room: &str, index: i64| {
        let (input, candidate) = delivery(
            source,
            room,
            "竞赛讲座报名",
            &format!("notice-{index}"),
            stamp - 50 + index,
        );
        let result = Probe {
            candidate: Some(candidate),
            included: false,
            cause: "REQUIRED_WORD".into(),
            word: "校内".into(),
        };
        let row = chat(&full, &input, &result);
        observe(temp.path(), row.into_iter().collect(), stamp).unwrap();
    };
    for i in 0..3 {
        send("QQ", "活动组", i);
        send("QQ", "无关群", i);
        if i < 2 {
            send("WECHAT", "活动组", i);
        }
    }
    let qq = suggestion(temp.path(), &inbox, stamp).unwrap();
    assert!(qq.message.contains("QQ群「活动组」") && qq.message.contains("校内"));
    assert!(suggestion_for(temp.path(), &inbox, "WECHAT", "活动组", "", stamp).is_none());
    assert!(suggestion_for(temp.path(), &inbox, "QQ", "活动组", "EVENT", stamp).is_some());
    assert!(suggestion_for(temp.path(), &inbox, "QQ", "活动组", "REFERENCE", stamp).is_none());
    keep(temp.path(), &qq, stamp - 40).unwrap();
    send("WECHAT", "活动组", 3);
    let wechat = suggestion(temp.path(), &inbox, stamp).unwrap();
    assert_eq!(wechat.source, "WECHAT");
    apply_suggestion(&mut inbox, &qq).unwrap();
    let updated = Rule::from_inbox(&inbox);
    assert_eq!(
        full.chat_routes_for_group("WECHAT", "活动组"),
        updated.chat_routes_for_group("WECHAT", "活动组")
    );
    assert!(updated
        .chat_routes_for_group("QQ", "活动组")
        .iter()
        .any(|r| r.accepts("QQ", "EVENT", "活动组", "竞赛讲座报名", "")));
    assert!(suggestion(temp.path(), &inbox, stamp + WINDOW + 1).is_none());
}
