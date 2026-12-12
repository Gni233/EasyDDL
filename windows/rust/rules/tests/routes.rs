use easyddl_domain::{Evidence, Inbox, Input};
use easyddl_rules::*;
use serde_json::json;
use std::collections::BTreeSet;

fn set(kinds: &[&str]) -> BTreeSet<String> {
    kinds.iter().map(|s| s.to_string()).collect()
}
fn input(channel: &str, group: &str, body: &str) -> Input {
    Input {
        evidence: Evidence {
            channel: channel.into(),
            origin: group.into(),
            body: body.into(),
            ..Evidence::default()
        },
        ..Input::default()
    }
}

#[test]
fn exclusions_are_strict_and_related_titles_can_only_help_inclusion() {
    let mut s = Scope::new(&["HOMEWORK", "OTHER"]);
    s.keywords = vec!["期末".into(), "ABC".into()];
    s.excluded_keywords = vec!["测试".into()];
    s.topic_keywords = vec!["审批".into()];
    let rule = Rule::from_scope("QQ", s.clone(), vec!["广告".into()]);
    assert!(rule.accepts("QQ", "HOMEWORK", "", "ＡＢＣ", "广告"));
    assert!(rule.accepts("QQ", "HOMEWORK", "", "期末", ""));
    assert!(rule.accepts("QQ", "OTHER", "", "审批", ""));
    assert_eq!(
        rule.admission(
            "QQ",
            "OTHER",
            "审批",
            "https://faculty.example.org/审批",
            "审批"
        )
        .exclusion,
        Some(Exclusion::Topic)
    );
    assert_eq!(
        rule.admission("QQ", "HOMEWORK", "测试群", "广告 期末", "")
            .word,
        "广告"
    );
    assert_eq!(
        rule.admission("QQ", "HOMEWORK", "测试群", "期末", "")
            .exclusion,
        Some(Exclusion::ExcludedWord)
    );
    assert_eq!(
        rule.admission("QQ", "EVENT", "", "", "").exclusion,
        Some(Exclusion::Kind)
    );
    assert_eq!(
        rule.admission("WECHAT", "HOMEWORK", "", "", "").exclusion,
        Some(Exclusion::Source)
    );
    s.require_all_keywords = true;
    let rule = Rule::from_scope("QQ", s.clone(), vec![]);
    assert_eq!(
        rule.admission("QQ", "HOMEWORK", "期末群", "习题", "").word,
        "ABC"
    );
    assert!(rule.accepts("QQ", "HOMEWORK", "期末群", "习题", "ＡＢＣ"));
    assert!(!rule.accepts("QQ", "OTHER", "审批", "期末审批", ""));
    s.require_all_keywords = false;
    let app = Rule::from_scope("APP", s, vec![]);
    assert!(!app.accepts("APP", "OTHER", "", "审批", ""));
    assert!(app.accepts("APP", "OTHER", "", "审批 期末", ""));
}

#[test]
fn group_override_preserves_other_categories_without_weakening_roster_check() {
    let mut rule = Rule::default()
        .interpret("汇入QQ本学期课程群的作业和报名，微信的报名")
        .unwrap();
    assert!(rule.current_qq_courses);
    assert!(rule.uses_automatic_qq_courses());
    let terms = ["离散".to_string(), "实验".to_string()];
    let group = "算法课程群";
    rule.filter_group(
        "QQ",
        group,
        &set(&["HOMEWORK"]),
        Some(&terms),
        true,
        &["广告".into()],
    )
    .unwrap();
    assert!(rule.has_exclusive_chat_scope("QQ"));
    let routes = rule.chat_routes_for_group("QQ", group);
    assert_eq!(routes.len(), 2);
    assert!(routes
        .iter()
        .any(|r| r.kinds == set(&["HOMEWORK"]) && r.current_qq_courses && r.require_all_keywords));
    assert!(routes
        .iter()
        .any(|r| r.kinds == set(&["EVENT"]) && !r.current_qq_courses && r.keywords.is_empty()));
    let mut i = input("QQ", group, "离散实验");
    assert!(!rule.accepts_input(&i, "HOMEWORK", ""));
    i.extra.insert("courseMatch".into(), "true".into());
    assert!(rule.accepts_input(&i, "HOMEWORK", ""));
    i.evidence.body = "实验".into();
    assert!(!rule.accepts_input(&i, "HOMEWORK", ""));
    assert!(rule.accepts_input(&i, "EVENT", ""));
    i.evidence.origin = "另一个群".into();
    assert!(rule.accepts_input(&i, "HOMEWORK", ""));
    i.evidence.origin = group.into();
    let old = rule.chat_routes_for_group("QQ", group)[0].clone();
    rule.filter_group("QQ", group, &set(&["HOMEWORK"]), Some(&terms), false, &[])
        .unwrap();
    assert!(rule.accepts_input(&i, "HOMEWORK", ""));
    assert!(!rule.accepts_chat_route("QQ", group, &old));
    assert!(rule.chat_routes_for_group("QQ", "").is_empty());
    let mut inbox = Inbox::default();
    rule.write(&mut inbox).unwrap();
    assert_eq!(Rule::try_from_inbox(&inbox).unwrap(), rule);
    assert_eq!(Rule::decode_intake(&rule.encode_intake()).unwrap(), rule);
}

#[test]
fn explicit_chat_groups_and_stale_reader_route_checks() {
    let mut inbox = Inbox::default();
    let first = preview(&inbox, "只汇入 QQ 群「C 语言」的作业").unwrap();
    assert_eq!(first.intake.groups("QQ"), ["C 语言"]);
    assert!(!first.intake.uses_source("WECHAT"));
    first.apply(&mut inbox).unwrap();
    let second = preview(
        &inbox,
        "再收 QQ 群「微信联调」的报名，微信群「活动讨论」的报名",
    )
    .unwrap();
    let rule = &second.intake;
    assert_eq!(rule.chat_additions.len(), 2);
    assert_eq!(
        rule.chat_routes_for_group("QQ", "ｃ语言")[0].kinds,
        set(&["HOMEWORK"])
    );
    assert!(rule.chat_routes_for_group("QQ", "C 语言旁听群").is_empty());
    let route = &rule.chat_routes_for_group("QQ", "微信联调")[0];
    assert_eq!(route.kinds, set(&["EVENT"]));
    assert!(rule.accepts_chat_route("QQ", "微信联调", route));
    assert!(!rule.accepts_chat_route("QQ", "活动讨论", route));
    let mut history = input("QQ", "微信联调", "报名");
    history
        .extra
        .insert("confirmedRoute".into(), route.json().to_string());
    assert!(rule.accepts_input(&history, "EVENT", ""));
    assert!(!rule.accepts_input(&history, "HOMEWORK", ""));
    history.evidence.origin = "活动讨论".into();
    assert!(!rule.authorizes(&history));
    let mut verified = input("QQ", "2026秋 C 语言课程群", "实验");
    verified.extra.insert(
        "confirmedRoute".into(),
        rule.for_source("QQ").json().to_string(),
    );
    assert!(rule.accepts_input(&verified, "HOMEWORK", ""));
    verified.extra.insert("confirmedRoute".into(), "{}".into());
    assert!(!rule.authorizes(&verified));
    second.apply(&mut inbox).unwrap();
    let stop = preview(&inbox, "停止汇入 QQ 群「微信联调」的报名").unwrap();
    assert!(stop
        .intake
        .chat_routes_for_group("QQ", "微信联调")
        .is_empty());
    assert_eq!(stop.intake.chat_additions.len(), 1);
}

#[test]
fn mixed_source_filters_do_not_spill() {
    let inbox = Inbox::default();
    let p = preview(&inbox, "汇入 QQ 的报名、微信的资料、国科大在线的作业").unwrap();
    assert_eq!(p.intake.for_source("QQ").kinds, set(&["EVENT"]));
    assert_eq!(p.intake.for_source("WECHAT").kinds, set(&["REFERENCE"]));
    assert_eq!(p.intake.for_source("CHAOXING").kinds, set(&["HOMEWORK"]));
    let p=preview(&inbox,"汇入国科大在线发布的作业，同时汇入网页 https://news.example.org/rss 上的报名，收录微信中的报名通知，排除正文包含「广告」的通知。").unwrap();
    assert!(p.intake.for_source("QQ").kinds.is_empty());
    assert_eq!(p.intake.for_source("WECHAT").excluded_keywords, ["广告"]);
    assert!(p.intake.for_source("CHAOXING").excluded_keywords.is_empty());
    assert!(p
        .intake
        .for_web("https://news.example.org/rss")
        .excluded_keywords
        .is_empty());
    assert_eq!(p.feeds, ["https://news.example.org/rss"]);
    assert_eq!(p.intake.course_providers, set(&["UCAS"]));
    let rule = Rule::default()
        .interpret("只收微信的报名通知，截止前一天提醒")
        .unwrap();
    assert_eq!(rule.sources, set(&["WECHAT"]));
    assert_eq!(rule.kinds, set(&["EVENT"]));
    assert_eq!(rule.reminder_hours, 24);
    let more = rule.interpret("也汇入QQ作业").unwrap();
    assert_eq!(more.for_source("QQ").kinds, set(&["HOMEWORK"]));
    assert_eq!(more.for_source("WECHAT").kinds, set(&["EVENT"]));
}

#[test]
fn scope_edits_and_invalid_legacy_permissions() {
    let mut s = adjust_scope(
        &Scope::new(&["HOMEWORK"]),
        "也收报名，关键词改为电路；新增排除词「推广」",
    )
    .unwrap();
    assert_eq!(s.kinds, set(&["HOMEWORK", "EVENT"]));
    assert_eq!(s.keywords, ["电路"]);
    assert_eq!(s.excluded_keywords, ["推广"]);
    s = adjust_scope(&s, "不限关键词；去掉排除词‘推广’").unwrap();
    assert!(s.keywords.is_empty() && s.excluded_keywords.is_empty());
    let mut bad = Inbox::default();
    bad.set(
        "rule.sourceScopes",
        r#"{"QQ":{"kinds":["UNKNOWN"],"keywords":[]}}"#,
    );
    assert!(Rule::try_from_inbox(&bad).is_err());
    assert!(!Rule::from_inbox(&bad).uses_source("QQ"));
    assert!(preview(&bad, "汇入QQ作业").is_err());
    let mut wire = Rule::default().encode_intake();
    wire["sources"] = json!(["QQ", "QQ"]);
    assert!(Rule::decode_intake(&wire).is_err());
    for raw in [
        "只汇入 QQ 群「未完成的群名",
        "请帮我自动提交作业",
        "汇入QQ作业，自动发送微信消息",
        "查看逾期作业",
        "未知内容",
        "汇入指定 QQ 群的作业",
    ] {
        assert!(preview(&Inbox::default(), raw).is_err(), "{raw}");
    }
}

#[test]
fn an_app_label_alone_never_authorizes_a_notice() {
    let mut inbox = Inbox::default();
    inbox.set(
        "application.bindings",
        json!({"vendor.app":{"label":"协作应用","scope":{"kinds":["OTHER"],"keywords":["审批"]}}}),
    );
    let key = application_key("vendor.app");
    let rule = Rule::from_inbox(&inbox);
    let mut value = input("APP", "协作应用", "采购审批");
    assert!(!rule.authorizes(&value));
    value.extra.insert("applicationKey".into(), key.clone());
    assert!(!rule.authorizes(&value));
    value
        .extra
        .insert("applicationLabel".into(), "协作应用".into());
    assert!(rule.accepts_input(&value, "OTHER", ""));
    value.evidence.body = "普通通知".into();
    assert!(!rule.accepts_input(&value, "OTHER", ""));
    let wire = rule.encode_intake().to_string();
    assert!(!wire.contains(&key) && !wire.contains("vendor.app"));
}

#[test]
fn bare_group_names_require_an_exact_topic_boundary() {
    for (raw, normalized) in [
        (
            "只汇入指定 QQ 群 C 语言的作业",
            "只汇入QQ 群 「C 语言」的作业",
        ),
        ("汇入指定 QQ 群 C 语言作业", "汇入QQ 群 「C 语言」的作业"),
        ("再收 QQ 群 C 语言的作业", "再收 QQ 群 「C 语言」的作业"),
        (
            "汇入 微信群 程序设计的资料和QQ 群 数字逻辑的作业",
            "汇入 微信群 「程序设计」的资料和QQ 群 「数字逻辑」的作业",
        ),
    ] {
        assert_eq!(intake_targets(raw).unwrap(), normalized);
    }
    for raw in [
        "汇入QQ群里的通知",
        "只汇入所有 QQ 群的作业",
        "汇入微信群「QQ 群 C 语言作业」的报名",
        "汇入微信群聊天的通知",
        "汇入网页 https://docs.example.org/微信群/team",
        "查看指定 QQ 群",
    ] {
        assert_eq!(intake_targets(raw).unwrap(), raw);
    }
    let inbox = Inbox::default();
    for raw in [
        "只汇入指定 QQ 群的作业",
        "汇入 QQ 群 C 语言作业",
        "汇入 QQ 群「C 语言的作业",
        "收 QQ 群 C语言或离散数学的作业",
        "只汇入指定 QQ 群作业",
        "汇入微信群「精读班」的报名和 QQ 群 C 语言作业",
    ] {
        assert!(intake_targets(raw).is_err(), "{raw}");
        assert!(preview(&inbox, raw).is_err(), "{raw}");
    }
    let plan = preview(&inbox, "再收 QQ 群 C 语言的作业").unwrap();
    assert!(!plan.intake.chat_routes_for_group("QQ", "C 语言").is_empty());
    assert!(plan
        .intake
        .chat_routes_for_group("QQ", "别的课程群")
        .is_empty());
}

#[test]
fn course_addition_respects_explicit_settings_and_unknown_negation_is_rejected() {
    let mut inbox = Inbox::default();
    preview(&inbox, "只收 QQ 群「线性代数」的作业和微信的报名")
        .unwrap()
        .apply(&mut inbox)
        .unwrap();
    for command in ["汇入国科大在线作业", "汇入课程作业"] {
        let plan = preview(&inbox, command).unwrap();
        assert!(plan.intake.course_homework("UCAS"));
        assert_eq!(plan.intake.for_source("WECHAT").kinds, set(&["EVENT"]));
        assert_eq!(plan.intake.groups("QQ"), ["线性代数"]);
    }
    for command in [
        "不要收任何通知",
        "停止所有自动汇入",
        "别收全部事项",
        "不收一切消息",
    ] {
        assert!(preview(&inbox, command).is_err(), "{command}");
    }
    let stop = preview(&inbox, "停止从 QQ 收作业").unwrap();
    assert!(!stop.intake.uses_source("QQ"));
    assert_eq!(stop.intake.for_source("WECHAT").kinds, set(&["EVENT"]));
}
