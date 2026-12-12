use super::*;
use crate::{commands::app_requests, test_support::Temp};

fn fixtures() -> Vec<App> {
    installed(
        [
            ("A!Test", "钉钉"),
            ("B", "飞书"),
            ("C", "设计、研发和评审"),
            ("C", "重复"),
            ("q", "QQ"),
            ("e", "微信"),
            ("a!test", "同一程序"),
            ("abc\n", "含控制符标识"),
            ("fake", "轻松汇"),
            ("EasyDDL.Workbench_1", "重命名"),
            ("x", "标题\n带换行"),
            ("wx", "企业微信"),
            ("empty", ""),
        ]
        .into_iter()
        .map(|(id, name)| (id.into(), name.into()))
        .collect(),
    )
}

#[test]
fn catalog_filters_and_ambiguity_are_identity_based() {
    let mut apps = fixtures();
    assert_eq!(apps.len(), 4);
    assert_eq!(matching(&apps, " A!TEST ")[0].name, "钉钉");
    assert_eq!(matching(&apps, "飞书")[0].identity, "b");
    assert!(matching(&apps, "微信").is_empty());
    assert_eq!(matching(&apps, "企业微信").len(), 1);
    apps.push(App {
        identity: "second".into(),
        name: "飞书".into(),
    });
    assert_eq!(matching(&apps, "飞书").len(), 2);
    let inbox = Inbox::default();
    let issue = prepare_apps(
        &inbox,
        &apps,
        &app_requests("汇入钉钉的审批通知，飞书的会议通知"),
    )
    .unwrap_err();
    assert!(issue.contains("同名应用") && issue.contains("second"));
    assert!(prepare_apps(&inbox, &apps, &app_requests("汇入应用「未安装」的审批通知")).is_err());
    assert!(
        prepare_apps(&inbox, &apps, &app_requests("汇入别处的资料通知"))
            .unwrap()
            .is_empty()
    );
    assert!(prepare_apps(
        &inbox,
        &apps,
        &app_requests("汇入钉钉的审批通知和 A!Test 的会议通知")
    )
    .is_err());
}

#[test]
fn only_unresolved_filter_is_submitted_to_optional_callback() {
    let apps = fixtures();
    let requests = app_requests("汇入钉钉的审批通知，飞书的将组织者发给我的日程列出来");
    let mut asked = Vec::new();
    let changes = prepare_apps_with(&Inbox::default(), &apps, &requests, |r, _| {
        asked.push(r.filters.clone());
        Ok(Scope::new(&["SCHEDULE"]))
    })
    .unwrap();
    assert_eq!(asked, ["将组织者发给我的日程列出来"]);
    assert_eq!(changes.len(), 2);
    assert_eq!(
        changes[0].after.as_ref().unwrap().scope.topic_keywords,
        ["审批"]
    );
    assert!(
        prepare_apps_with(&Inbox::default(), &apps, &requests, |_, _| Ok(Scope::new(
            &["OTHER"]
        )))
        .is_err()
    );
}

#[test]
fn stale_changes_rejected_atomically_and_disabled_names_survive() {
    let mut inbox = Inbox::default();
    let changes = prepare_apps(
        &inbox,
        &fixtures(),
        &app_requests("汇入钉钉的审批通知，飞书的会议提醒"),
    )
    .unwrap();
    assert_eq!(changes.len(), 2);
    let before = inbox.clone();
    assert!(change_bindings(&mut inbox, &[changes[0].clone(), changes[0].clone()]).is_err());
    assert_eq!(before, inbox);
    change_bindings(&mut inbox, &changes).unwrap();
    let active = bindings(&inbox).unwrap();
    assert_eq!(active["a!test"].scope.topic_keywords, ["审批"]);
    assert_eq!(active["b"].scope, Scope::new(&["SCHEDULE"]));
    assert!(inbox.get(BINDINGS).contains("topicKeywords"));
    let loaded = inbox.clone();
    assert!(change_bindings(&mut inbox, &changes).is_err());
    assert_eq!(loaded, inbox);
    change_bindings(
        &mut inbox,
        &[Change {
            before: changes[0].after.clone(),
            after: None,
        }],
    )
    .unwrap();
    assert!(!bindings(&inbox).unwrap().contains_key("a!test"));
    assert_eq!(known_names(&inbox)["a!test"], "钉钉");
    let temp = Temp::new();
    let key = hash("agenda-application-intent\n钉钉");
    assert!(link_query(temp.path(), &inbox, &key, "unconfirmed").is_err());
    link_query(temp.path(), &inbox, &key, "a!test").unwrap();
    assert_eq!(query_links(temp.path())[&key], "a!test");
    link_query(temp.path(), &inbox, &key, "").unwrap();
    assert!(query_links(temp.path()).is_empty());
}

#[test]
fn damaged_or_calendar_bindings_cannot_widen_the_filter() {
    let mut inbox = Inbox::default();
    for raw in [
        "{",
        r#"{"x":{"label":"示例","scope":{"kinds":[],"keywords":[]}}}"#,
        r#"{"x":{"label":"示例","scope":{"kinds":["SCHEDULE"],"keywords":[],"calendar":true}}}"#,
    ] {
        inbox.set(BINDINGS, raw);
        assert!(bindings(&inbox).is_err());
        assert!(change_bindings(
            &mut inbox,
            &[Change {
                before: None,
                after: None
            }]
        )
        .is_err());
        assert_eq!(inbox.get(BINDINGS), raw);
    }
}
