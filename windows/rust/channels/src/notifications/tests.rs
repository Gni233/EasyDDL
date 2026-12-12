use super::*;
use crate::{
    apps::{change_bindings, Change},
    test_support::{chat_inbox, Temp},
};
use chrono::Local;
use easyddl_rules::Scope;
use wire::Toast;

fn chat_toast(time: i64, origin: &str, body: &str) -> Toast {
    Toast::decode(&format!(
        "TOAST\tQQ\t{time}\t{}\t{}\t{}",
        encode(origin),
        encode(body),
        encode("receipt")
    ))
    .unwrap()
}

fn app_toast(time: i64, id: &str, title: &str, body: &str) -> Toast {
    Toast::decode(&format!(
        "APPTOAST\t{time}\t{}\t{}\t{}",
        encode(id),
        encode(title),
        encode(body)
    ))
    .unwrap()
}

fn binding() -> Binding {
    Binding {
        identity: "fixture!app".into(),
        label: "验证应用".into(),
        scope: Scope {
            topic_keywords: vec!["采购审批".into()],
            excluded_keywords: vec!["广告".into()],
            ..Scope::new(&["OTHER"])
        },
    }
}

#[test]
fn app_title_key_and_scope_are_bound_to_exact_identity() {
    let temp = Temp::new();
    let mut inbox = Inbox::default();
    let app = binding();
    change_bindings(
        &mut inbox,
        &[Change {
            before: None,
            after: Some(app.clone()),
        }],
    )
    .unwrap();
    let config = Rule::from_inbox(&inbox);
    let target = Target::get(temp.path(), &inbox, &app.identity, "").unwrap();
    let stamp = now();
    let mut accepted = Filtered::default();
    for toast in [
        app_toast(stamp, "other", "采购审批", "项目已通过"),
        app_toast(stamp, "fixture!app", "新消息", "消息提醒"),
        app_toast(stamp, "fixture!app", "采购审批", "广告"),
        app_toast(stamp, "fixture!app", "采购审批", "项目已通过"),
    ] {
        accepted.receive(&target, &config, &inbox, toast);
    }
    assert_eq!(accepted.readable, 3);
    assert_eq!(accepted.messages.len(), 1);
    let input = &accepted.messages[0];
    assert_eq!(input.kind, "OTHER");
    assert_eq!(input.evidence.body, "采购审批\n项目已通过");
    assert_eq!(input.evidence.origin, "验证应用 · 采购审批");
    assert_eq!(input.extra["applicationLabel"], "验证应用");
    assert_eq!(
        input.extra["applicationKey"],
        easyddl_rules::application_key("fixture!app")
    );
    let day = day(stamp).unwrap();
    let expected = hash(&format!("fixture!app\n{day}\n采购审批\n项目已通过"));
    assert_eq!(
        input.evidence.key,
        format!("windows-application:{expected}")
    );
    assert!(config.accepts_input(input, "OTHER", ""));
    change_bindings(
        &mut inbox,
        &[Change {
            before: Some(app),
            after: None,
        }],
    )
    .unwrap();
    assert!(!target.matches(temp.path(), &inbox));
    assert!(!Rule::from_inbox(&inbox).accepts_input(input, "OTHER", ""));
}

#[test]
fn chats_use_only_platform_wide_filters_announcement_and_course_window() {
    let dir = Temp::new();
    let stamp = now();
    let inbox = chat_inbox("QQ", &["HOMEWORK"], &[]);
    let rule = Rule::from_inbox(&inbox);
    crate::history::set_qq_course(dir.path(), "工程制图").unwrap();
    let target = Target::get(dir.path(), &inbox, "QQ", "").unwrap();
    let mut accepted = Filtered::default();
    let old = stamp - 180 * 24 * 60 * 60 * 1000;
    for toast in [
        chat_toast(stamp, "建筑工程群", "第3次作业已发布，请于周五提交。"),
        chat_toast(old, "工程制图", "第3次作业已发布，请于周五提交。"),
        chat_toast(stamp, "工程制图", "请问作业还可以提交吗？"),
        chat_toast(stamp, "工程制图", "第3次作业已发布，请于周五提交。"),
    ] {
        accepted.receive(&target, &rule, &inbox, toast);
    }
    assert_eq!(accepted.readable, 4);
    assert_eq!(accepted.messages.len(), 1);
    assert_eq!(accepted.messages[0].evidence.time, stamp);
    assert!(!accepted.messages[0].extra.contains_key("group"));
    let restricted = chat_inbox("QQ", &["HOMEWORK"], &["工程制图"]);
    assert!(Target::get(dir.path(), &restricted, "QQ", "").is_err());
    assert!(!target.matches(dir.path(), &restricted));
}

#[test]
fn privacy_and_health_are_per_scope() {
    let temp = Temp::new();
    let inbox = Inbox::default();
    let mut listener = Notifications::default();
    let status = listener.status(temp.path(), &inbox);
    assert_eq!(status.code, "PAUSED");
    assert!(!status.allowed && !status.enabled);
    assert_eq!(status.sources.len(), 2);
    assert!(status.sources.iter().all(|s| s.health == "ACTION"));
    assert!(listener.replay(temp.path(), &inbox, "QQ", "").is_err());
    let qq = Target::get(temp.path(), &inbox, "QQ", "").unwrap();
    let stamp = Local::now().timestamp_millis();
    Coverage::remember(
        temp.path(),
        &qq,
        Some(Check {
            at: stamp,
            outcome: Outcome::Partial,
            readable: 2,
            added: 1,
        }),
        0,
    )
    .unwrap();
    let status = listener.status(temp.path(), &inbox);
    let qq = status.sources.iter().find(|s| s.target == "QQ").unwrap();
    assert!(qq.partial);
    assert_eq!(qq.last_body, stamp);
    assert!(qq.detail.contains("新增来源 1 条"));
    let changed = chat_inbox("QQ", &["EVENT"], &[]);
    assert_eq!(
        listener.status(temp.path(), &changed).sources[0].checked_at,
        0
    );
}

#[test]
fn named_replay_expires_without_a_clock_rollback_grace_period() {
    let temp = Temp::new();
    let qq = Target::get(temp.path(), &Inbox::default(), "QQ", "").unwrap();
    let request = Request {
        target: qq,
        started_at: 100,
    };
    assert!(!request.current(99));
    assert!(request.current(100 + LIFETIME - 1));
    assert!(!request.current(100 + LIFETIME));
}
