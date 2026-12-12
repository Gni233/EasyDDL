use super::*;
use crate::{apps::Binding, test_support::Temp};
use easyddl_domain::Inbox;
use easyddl_rules::{ChatAddition, Scope};

fn check(at: i64, outcome: Outcome, readable: usize, added: usize) -> Check {
    Check {
        at,
        outcome,
        readable,
        added,
    }
}

#[test]
fn java_wire_order_and_platform_scope_restrictions() {
    let mut rule = Rule::default();
    let wire = "QQ\n[QQ]\n[HOMEWORK, EVENT, REFERENCE, OTHER, SCHEDULE]\n\n\n\n\nfalse\n";
    let qq = notification_scope(&rule, "QQ");
    assert_eq!(qq, hash(wire));
    assert!(toast_scope(&rule, "QQ") && toast_scope(&rule, "WECHAT"));
    assert!(!toast_scope(&rule, "CHAOXING"));
    assert_eq!(notification_scope(&rule, "CHAOXING"), "");
    rule.chat_groups
        .insert("WECHAT".into(), vec!["物理实验".into()]);
    assert!(!toast_scope(&rule, "WECHAT"));
    assert_eq!(notification_scope(&rule, "QQ"), qq);
    rule.chat_additions.push(ChatAddition {
        source: "QQ".into(),
        scope: Scope::new(&["EVENT"]),
        groups: vec!["实验组".into()],
        exclusive: true,
        ..Default::default()
    });
    assert!(!toast_scope(&rule, "QQ"));
    assert_ne!(notification_scope(&rule, "QQ"), qq);
    rule.chat_additions.clear();
    rule.current_qq_courses = true;
    assert!(toast_scope(&rule, "QQ"));
    rule.scopes.insert("QQ".into(), Scope::new(&["HOMEWORK"]));
    assert!(!toast_scope(&rule, "QQ"));
}

#[test]
fn legacy_formats_and_late_delivery_body_time_are_preserved() {
    let temp = Temp::new();
    let dir = temp.path();
    let target = Target::chat(dir, &Rule::default(), &Inbox::default(), "QQ");
    let path = dir.join("notification-replay-qq.txt");
    std::fs::write(&path, format!("{}\t100\tCHECKED\t3\t1", target.scope)).unwrap();
    assert_eq!(Coverage::read(dir, &target).last_body, 100);
    Coverage::remember(dir, &target, Some(check(120, Outcome::Checked, 0, 0)), 0).unwrap();
    let empty = Coverage::read(dir, &target);
    assert_eq!(empty.last_body, 100);
    assert_eq!(empty.latest.unwrap().readable, 0);
    Coverage::remember(dir, &target, Some(check(110, Outcome::Partial, 1, 0)), 0).unwrap();
    let late = Coverage::read(dir, &target);
    assert_eq!(late.last_body, 110);
    assert_eq!(late.latest.unwrap().at, 120);
    Coverage::remember(dir, &target, None, 130).unwrap();
    Coverage::remember(dir, &target, None, 125).unwrap();
    assert_eq!(Coverage::read(dir, &target).last_body, 130);
    let changed = Target::chat(
        dir,
        &Rule {
            excluded_keywords: vec!["广告".into()],
            ..Default::default()
        },
        &Inbox::default(),
        "QQ",
    );
    assert_eq!(Coverage::read(dir, &changed), Coverage::default());
    std::fs::write(&path, format!("{}\t100\tPARTIAL\t3\t2\t150", target.scope)).unwrap();
    assert_eq!(Coverage::read(dir, &target).last_body, 150);
    std::fs::write(&path, format!("{}\t100\tPARTIAL\t1\t2", target.scope)).unwrap();
    assert_eq!(Coverage::read(dir, &target), Coverage::default());
}

#[test]
fn app_category_and_full_scope_have_separate_coverage() {
    let temp = Temp::new();
    let dir = temp.path();
    let rule = Rule::default();
    let original = Binding {
        identity: "fixture.test".into(),
        label: "验证应用".into(),
        scope: Scope::new(&["EVENT", "REFERENCE"]),
    };
    let full = Target::application(&rule, original.clone(), "");
    let subset = Target::application(&rule, original.clone(), "EVENT");
    let id = application_key(&original.identity);
    assert_eq!(
        full.scope,
        hash(&format!(
            "{id}\nnull\n\n验证应用\n[APP]\n[EVENT, REFERENCE]\n\n\n\n\nfalse"
        ))
    );
    Coverage::remember(dir, &full, Some(check(100, Outcome::Checked, 2, 1)), 0).unwrap();
    let restored = Coverage::read(dir, &full);
    Coverage::remember(dir, &subset, Some(check(101, Outcome::Checked, 4, 2)), 0).unwrap();
    assert_eq!(Coverage::read(dir, &subset), Coverage::default());
    assert_eq!(restored, Coverage::read(dir, &full));
    Coverage::remember(dir, &full, Some(check(102, Outcome::Unavailable, 0, 0)), 0).unwrap();
    Coverage::remember(dir, &full, Some(check(100, Outcome::Checked, 2, 1)), 0).unwrap();
    let failed = Coverage::read(dir, &full);
    assert_eq!(failed.latest.unwrap().outcome, Outcome::Unavailable);
    assert_eq!(failed.last_body, 100);
    let other = Target::application(
        &rule,
        Binding {
            identity: "other".into(),
            ..original.clone()
        },
        "",
    );
    let changed = Target::application(
        &rule,
        Binding {
            label: "重命名".into(),
            ..original
        },
        "",
    );
    assert_eq!(Coverage::read(dir, &other), Coverage::default());
    assert_eq!(Coverage::read(dir, &changed), Coverage::default());
    Coverage::remember(dir, &other, None, 135).unwrap();
    assert_eq!(
        Coverage::read(dir, &other),
        Coverage {
            latest: None,
            last_body: 135
        }
    );
    assert_eq!(Coverage::read(dir, &full).last_body, 100);
}
