use super::*;
use easyddl_rules::{application_key, group_key, website_key, ChatAddition, Rule, Scope};
use serde_json::json;
use std::collections::BTreeSet;

fn synthetic_inbox() -> Inbox {
    let mut inbox = Inbox::default();
    inbox.set("rule.sources", "QQ,WECHAT,IMPORT");
    inbox.set("rule.kinds", "EVENT");
    inbox.set(
        "rule.chatGroups",
        json!({"QQ":["学校活动"],"WECHAT":["学校活动"]}),
    );
    inbox.set(
        "application.names",
        json!({"fixture.office":"钉钉","fixture.enter":"钉钉企业版","fixture.other":"活动事务"}),
    );
    inbox.set("feeds", 2);
    inbox.set("feed.0", "https://example.org/lab");
    inbox.set("feed.1", "https://example.org/news");
    inbox
}

#[test]
fn named_diagnostics_distinguish_platforms_group_categories_and_longest_match() {
    let mut inbox = synthetic_inbox();
    let qq = named_coverage(&inbox, "QQ 群「学校活动」最近怎么没收到报名？")
        .unwrap()
        .unwrap();
    let wx = named_coverage(&inbox, "微信群『学校活动』最近一次什么时候收到通知？")
        .unwrap()
        .unwrap();
    assert_eq!(qq.source, "QQ");
    assert_eq!(qq.heading(), "QQ群「学校活动」");
    assert_eq!(wx.heading(), "微信群「学校活动」");
    assert_eq!(qq.key(), group_key("QQ", "学校活动"));
    assert_ne!(wx.key(), qq.key());
    assert_eq!(qq.kind.as_deref(), Some("EVENT"));
    assert!(wx.kind.is_none());
    let unquoted = named_coverage(&inbox, "QQ学校活动最近怎么变少了？")
        .unwrap()
        .unwrap();
    assert_eq!(unquoted.key(), qq.key());
    assert!(unquoted.kind.is_none());
    let routes = named_chat_routes(&Rule::from_inbox(&inbox), &qq);
    assert!(!routes.is_empty() && routes.iter().all(|r| r.kinds.contains("EVENT")));
    assert!(named_chat_range(&routes, &qq).contains("报名"));
    assert!(named_coverage(&inbox, "学校活动最近怎么少了？").is_err());
    assert!(named_coverage(&inbox, "钉钉和活动事务最近怎么没收到消息？").is_err());
    let app = named_coverage(&inbox, "为什么没收到钉钉企业版的报名？")
        .unwrap()
        .unwrap();
    assert_eq!(app.identity, "fixture.enter");
    assert_eq!(app.key(), application_key("fixture.enter"));
    assert_eq!(app.kind.as_deref(), Some("EVENT"));
    let exact = named_coverage(&inbox, "应用「fixture.office」上次什么时候读到通知？")
        .unwrap()
        .unwrap();
    assert_eq!(exact.label, "钉钉");
    let site = named_coverage(&inbox, "网页「example.org/lab」汇入状态")
        .unwrap()
        .unwrap();
    assert_eq!(site.key(), website_key("https://example.org/lab"));
    let explicit = named_coverage(&inbox, "https://example.org/news 最近怎么没收到通知？")
        .unwrap()
        .unwrap();
    assert_eq!(explicit.identity, "https://example.org/news");
    let unknown = named_coverage(&inbox, "应用「新应用」汇入状态")
        .unwrap()
        .unwrap();
    assert!(unknown.identity.is_empty() && unknown.key().is_empty());
    inbox.set(
        "application.names",
        json!({"fixture.first":"钉钉","fixture.second":"钉钉"}),
    );
    assert!(named_coverage(&inbox, "应用「钉钉」为什么没收到通知？").is_err());
}

#[test]
fn coverage_never_steals_write_or_agenda_intents() {
    let inbox = synthetic_inbox();
    for text in [
        "看看最近钉钉收到的资料",
        "汇入钉钉的报名",
        "QQ 群「学校活动」怎么没收到报名，顺便关闭汇入",
        "请立即同步课程",
        "帮我设置汇入状态",
        "第二条怎么没收到通知",
        "有哪些关于同步状态的通知？",
        "应用「汇入状态」的公告",
    ] {
        assert!(named_coverage(&inbox, text).unwrap().is_none(), "{text}");
        assert!(coverage_query(text).is_none(), "{text}");
    }
    assert!(coverage_query("QQ汇入状态").unwrap().shows("QQ"));
    let all = coverage_query("汇入状态").unwrap();
    assert!(
        all.shows("COURSES")
            && all.shows("WEB")
            && !all.shows("UCAS")
            && !all.shows("NOTIFICATIONS")
    );
    let combined = coverage_query("为什么微信和国科大在线没同步作业？").unwrap();
    assert!(combined.diagnosing && combined.shows("WECHAT") && combined.shows("UCAS"));
    assert!(!combined.shows("COURSES") && !combined.shows("QQ"));
    assert!(coverage_query("网页和日历同步正常吗？")
        .unwrap()
        .shows("CALENDAR"));
    assert!(coverage_query("系统通知接入状态")
        .unwrap()
        .shows("NOTIFICATIONS"));
    assert!(coverage_query("应用「QQ」汇入状态")
        .unwrap()
        .targets
        .is_empty());
}

#[test]
fn named_source_provenance_and_legacy_app_delivery_are_proof_bound() {
    let mut inbox = synthetic_inbox();
    let when = at("2026-12-12T14:00");
    let app = NamedSource::new("APP", "fixture.office", "钉钉");
    let mut notice = row("审批", "APP", when);
    let proof = hash(&format!(
        "fixture.office\n2026-12-11\n{}",
        notice.evidence[0].body
    ));
    notice.evidence[0].key = hash(&format!("live:windows-application:{proof}"));
    assert_eq!(
        agenda_receipts(&notice.evidence[0], ["fixture.office"]).get(&app.key()),
        Some(&when)
    );
    assert!(agenda_receipts(&notice.evidence[0], ["other"]).is_empty());
    inbox.insert(notice);
    let mut qq = NamedSource::new("QQ", "学校活动", "学校活动");
    let mut record = row("报名", "QQ", when + 1);
    record.kind = "EVENT".into();
    record.evidence[0].provenance = qq.key();
    inbox.insert(record);
    let mut uncertain = row("近似", "QQ", when + 2);
    uncertain.evidence[0].provenance = qq.key();
    uncertain.evidence[0].approximate = true;
    inbox.insert(uncertain);
    let mut manual = row("手动", "IMPORT", when + 3);
    manual.evidence[0].provenance = qq.key();
    inbox.insert(manual);
    let mut example = row("示例", "QQ", when + 4);
    example.sample = true;
    example.evidence[0].provenance = qq.key();
    inbox.insert(example);
    assert_eq!(recent_source_original(&inbox, &qq), when + 1);
    assert_eq!(recent_source_original(&inbox, &app), when);
    let platform = NamedSource::chat_notifications("QQ").unwrap();
    assert_eq!(platform.key(), "notification:QQ");
    assert!(platform.chat_platform());
    assert_ne!(platform.key(), qq.key());
    assert_eq!(recent_source_original(&inbox, &platform), when + 1);
    qq.kind = Some("HOMEWORK".into());
    assert_eq!(recent_source_original(&inbox, &qq), 0);
    assert!(NamedSource::chat_notifications("APP").is_err());
    let rows = intake_originals(&inbox, when);
    assert_eq!(
        rows.iter().map(|e| e.channel.as_str()).collect::<Vec<_>>(),
        vec!["QQ", "APP"]
    );
    assert!(intake_originals(&inbox, when + 2).is_empty());
    assert_eq!(
        retained(0, |time| time.to_string()),
        "本机暂无这一个来源的原文记录。"
    );
    assert_eq!(
        retained(5, |time| time.to_string()),
        "最近留存原文的发送时间 · 5"
    );
    assert_eq!(
        notification_evidence(-12, 11, |time| time.to_string()),
        "最近通知没有可读正文"
    );
    assert_eq!(
        notification_evidence(13, 13, |time| time.to_string()),
        "最近收录 13"
    );
    assert_eq!(
        notification_evidence(10, 0, |time| time.to_string()),
        "已读到通知正文"
    );
    assert_eq!(
        notification_evidence(0, 0, |time| time.to_string()),
        "尚未读到可筛选的通知"
    );
}

#[test]
fn restoration_only_offers_active_providers_and_explicit_missing_routes() {
    let all_missing = |r: &Rule| recovery_targets(r, |_| true, |_, _| true);
    let default = Rule::default();
    assert!(all_missing(&default).is_empty());
    let reminders_only = Rule {
        reminder_hours: 2,
        ..Rule::default()
    };
    assert!(all_missing(&reminders_only).is_empty());
    let mut legacy = Rule::from_scope("CHAOXING", Scope::new(&["HOMEWORK"]), vec![]);
    assert_eq!(all_missing(&legacy), BTreeSet::from(["COURSES".into()]));
    legacy.course_providers.insert("CHAOXING".into());
    let proof = BTreeSet::from(["CHAOXING".into()]);
    assert!(all_missing(&legacy).is_empty());
    assert_eq!(restored_course_provider(&legacy, &proof), None);
    let mut selected = legacy.clone();
    selected.course_providers = BTreeSet::from(["UCAS".into()]);
    selected.chat_additions.push(ChatAddition {
        source: "WECHAT".into(),
        groups: vec!["本学期光学".into(), "实验组".into()],
        scope: Scope::new(&["HOMEWORK"]),
        ..Default::default()
    });
    assert_eq!(
        all_missing(&selected),
        BTreeSet::from(["WECHAT".into(), "UCAS".into()])
    );
    assert_eq!(
        recovery_targets(&selected, |_| false, |_, _| true),
        BTreeSet::from(["WECHAT".into()])
    );
    assert!(recovery_targets(&selected, |_| false, |_, _| false).is_empty());
    assert_eq!(restored_course_provider(&selected, &proof), Some("UCAS"));
    assert_eq!(
        restored_course_provider(&selected, &BTreeSet::from(["QQ".into()])),
        None
    );
    let mut term = Rule::from_scope("QQ", Scope::new(&["HOMEWORK"]), vec![]);
    term.current_qq_courses = true;
    assert_eq!(
        all_missing(&term),
        BTreeSet::from(["QQ".into(), "UCAS".into()])
    );
    assert!(!recovery_available(0) && recovery_available(1));
    assert_eq!(recovery_label(2), "恢复来源 · 2 项");
}
