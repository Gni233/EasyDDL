//! All paths and output belong to per-test synthetic profiles. The bridge is
//! a standalone offline fixture and web transport is replaced at compile time.
use super::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use easyddl_actions::Health;
use easyddl_channels as channels;
use easyddl_domain::Item;
use easyddl_feeds as feeds;
use easyddl_rules::{Rule, Scope};
use std::{
    fs,
    process::Command as Process,
    time::{Duration, Instant},
};
use tempfile::{tempdir, TempDir};

const NOW: i64 = 1_800_000_000_000;
const CAL: &str = "https://calendar.example.org/share?token=private-fixture";
const WEB: &str = "https://faculty.example.org/news/feed";

fn profile() -> TempDir {
    tempdir().expect("isolated test profile")
}

fn scoped(source: &str, kind: &str) -> Inbox {
    let mut inbox = Inbox::default();
    Rule::from_scope(source, Scope::new(&[kind]), vec![])
        .write(&mut inbox)
        .unwrap();
    inbox
}

fn bound_app() -> Inbox {
    let mut inbox = scoped("IMPORT", "EVENT");
    let after = channels::Binding {
        identity: "fixture.mail".into(),
        label: "样例邮箱".into(),
        scope: Scope::new(&["EVENT"]),
    };
    channels::change_bindings(
        &mut inbox,
        &[channels::Change {
            before: None,
            after: Some(after),
        }],
    )
    .unwrap();
    inbox
}

fn start(path: &Path, inbox: &Inbox, now: i64) -> Sources {
    let mut sources = Sources::new(path, &path.join("EasyDDLBridge.exe"), false);
    sources.resume(inbox, now).unwrap();
    sources
}

fn action(controls: &[Control], name: &str) -> Action {
    controls
        .iter()
        .find(|c| c.label == name && c.enabled)
        .unwrap_or_else(|| panic!("Missing enabled control {name}"))
        .action
        .clone()
}

fn row<'a>(view: &'a Dashboard, key: &str) -> &'a Row {
    view.rows.iter().find(|r| r.connection.key == key).unwrap()
}

fn checked(events: &[Event], request: u64) -> &Checked {
    let done = events
        .iter()
        .filter_map(|e| match e {
            Event::Checked(c) if c.request == request => Some(c),
            _ => None,
        })
        .collect::<Vec<_>>();
    assert_eq!(done.len(), 1);
    done[0]
}

fn until(
    s: &mut Sources,
    inbox: &mut Inbox,
    now: i64,
    done: impl Fn(&Event) -> bool,
) -> Vec<Event> {
    let deadline = Instant::now() + Duration::from_secs(10);
    let mut all = vec![];
    loop {
        let events = s.poll(inbox, now);
        let ready = events.iter().any(&done);
        let unexpected_write = events.iter().any(|e| matches!(e, Event::Changed)) && !ready;
        all.extend(events);
        if ready {
            return all;
        }
        assert!(!unexpected_write, "unacknowledged transaction");
        if Instant::now() >= deadline {
            let errors = all
                .iter()
                .filter_map(|e| match e {
                    Event::Status(s) | Event::Error(s) => Some(s),
                    _ => None,
                })
                .collect::<Vec<_>>();
            panic!("timed out waiting for synthetic source: {errors:?}");
        }
        std::thread::park_timeout(Duration::from_millis(10));
    }
}

fn changed(e: &Event) -> bool {
    matches!(e, Event::Changed)
}
fn terminal(e: &Event) -> bool {
    matches!(e, Event::Checked(_))
}

#[test]
fn snapshots_and_callbacks_can_cross_the_actor_boundary() {
    fn assert_send<T: Send>() {}
    assert_send::<Sources>();
    assert_send::<Dashboard>();
    assert_send::<Response>();
    assert_send::<Event>();
}

#[test]
fn offline_ignores_markers_and_disables_every_external_entry_point() {
    let dir = profile();
    let root = dir.path();
    fs::write(root.join("notifications.enabled"), "true").unwrap();
    let mut inbox = scoped("QQ", "HOMEWORK");
    feeds::add(&mut inbox, CAL, true).unwrap();
    let before = inbox.clone();
    let mut s = Sources::new(root, &root.join("EasyDDLBridge.exe"), true);
    s.resume(&inbox, NOW).unwrap();
    s.set_model_enabled(true);
    assert!(!s.training.enabled());
    for a in [
        Action::LoginUcas,
        Action::CheckAll,
        Action::EnableNotifications,
        Action::DisableNotifications,
        Action::History {
            source: "QQ".into(),
            index: 0,
            full: false,
        },
        Action::HistoryConfirmed {
            source: "QQ".into(),
            index: 0,
            full: true,
        },
        Action::Recheck("UCAS".into()),
        Action::Recheck("QQ".into()),
        Action::Recheck(CAL.into()),
        Action::OpenChat("WECHAT".into()),
        Action::CancelHistory,
        Action::CancelCourse,
        Action::CancelReplay,
    ] {
        assert!(s.run(&mut inbox, a, NOW).is_err());
    }
    assert!(!s.needs_poll(NOW + 86_400_000));
    assert!(s.poll(&mut inbox, NOW + 86_400_000).is_empty());
    assert!(s.saved(&inbox, true).is_empty());
    let view = s.dashboard(&inbox, NOW);
    assert!(!view.notification_ready);
    assert!(!view.checking);
    assert!(view.rows.iter().all(|r| !r.connection.connected));
    assert!(!view.summary.contains("private-fixture"));
    for r in &view.rows {
        let public = format!("{} {} {:?}", r.connection.label, r.detail, r.controls);
        assert!(!public.contains("private-fixture"));
    }
    assert!(!format!("{:?}", Action::Recheck(CAL.into())).contains("private-fixture"));
    s.stop();
    assert_eq!(inbox, before);
    assert_eq!(fs::read_dir(root).unwrap().count(), 1);
    assert!(root.join("notifications.enabled").is_file());
}

#[test]
fn recovery_and_pristine_profile_do_not_authorize_sources() {
    let dir = profile();
    let root = dir.path();
    let mut inbox = Inbox::default();
    let mut s = Sources::new(root, &root.join("unavailable"), false);
    assert!(s.run(&mut inbox, Action::EnableNotifications, NOW).is_err());
    assert!(!s.needs_poll(NOW));
    s.resume(&inbox, NOW).unwrap();
    let view = s.dashboard(&inbox, NOW);
    assert_eq!(view.rows.len(), 3);
    assert_eq!(view.statistics.as_ref().unwrap().configured_count, 0);
    assert!(s.run(&mut inbox, Action::CheckAll, NOW).is_err());
    assert!(s
        .run(&mut inbox, Action::Recheck("QQ".into()), NOW)
        .is_err());
    assert!(!s.needs_poll(NOW + 3400));
    for delay in [3500, 5000, 6500] {
        assert!(s.needs_poll(NOW + delay));
        assert!(s.poll(&mut inbox, NOW + delay).is_empty());
        assert!(!s.needs_poll(NOW + delay + 1));
    }
    assert!(!s.learning());
    assert!(!s.courses.busy());
    assert!(root.read_dir().unwrap().next().is_none());
}

#[test]
fn local_history_preview_is_bound_to_current_scope_and_single_use() {
    let dir = profile();
    let mut inbox = scoped("QQ", "HOMEWORK");
    let mut rule = Rule::from_inbox(&inbox);
    rule.chat_groups
        .insert("QQ".into(), vec!["示例教学群".into()]);
    rule.write(&mut inbox).unwrap();
    let mut s = start(dir.path(), &inbox, NOW);
    let view = s.dashboard(&inbox, NOW);
    let qq = row(&view, "notification:QQ");
    assert!(qq.connection.configured);
    assert!(!qq.connection.automatic);
    assert!(!qq.controls.iter().any(|c| c.label.contains("留存通知")));
    let button = action(&qq.controls, "补收聊天历史");
    let prompt = s
        .run(&mut inbox, button.clone(), NOW)
        .unwrap()
        .confirm
        .unwrap();
    assert!(prompt.prompt.contains("示例教学群"));
    assert!(prompt.prompt.contains("作业日期范围"));
    assert!(prompt.prompt.contains("屏幕"));
    assert!(!s.channels().unwrap().busy());
    rule.chat_groups
        .insert("QQ".into(), vec!["另一教学群".into()]);
    rule.write(&mut inbox).unwrap();
    assert!(s.run(&mut inbox, prompt.action.clone(), NOW).is_err());
    assert!(s.run(&mut inbox, button, NOW).is_err());
    assert!(s.run(&mut inbox, prompt.action, NOW).is_err());
    assert!(s
        .run(
            &mut inbox,
            Action::HistoryConfirmed {
                source: "QQ".into(),
                index: 0,
                full: false
            },
            NOW
        )
        .is_err());
    assert!(!s.channels().unwrap().busy());
    assert!(dir.path().read_dir().unwrap().next().is_none());
}

#[test]
fn unconnected_checks_recover_without_implicit_prompts_or_history() {
    let dir = profile();
    let mut inbox = bound_app();
    let mut s = start(dir.path(), &inbox, NOW);
    let view = s.dashboard(&inbox, NOW);
    let key = easyddl_rules::application_key("fixture.mail");
    let app = row(&view, &key);
    assert_eq!(app.connection.recent_health, Health::Attention);
    assert_eq!(app.connection.label, "样例邮箱");
    let response = s.run(&mut inbox, Action::CheckAll, NOW).unwrap();
    let e = s.poll(&mut inbox, NOW);
    let receipt = checked(&e, response.request.unwrap());
    assert_eq!(receipt.outcome, Outcome::Failed);
    assert!(receipt.text.contains("待连接或授权"));
    assert!(!s.channels().unwrap().busy());
    let response = s
        .run(&mut inbox, Action::Recheck("fixture.mail".into()), NOW)
        .unwrap();
    assert!(response.confirm.unwrap().prompt.contains("样例邮箱"));
    assert!(s
        .run(&mut inbox, Action::Recheck("unknown.app".into()), NOW)
        .is_err());
    assert!(s
        .run(
            &mut inbox,
            Action::Recheck("https://not-authorized.example.org".into()),
            NOW
        )
        .is_err());
    let open = action(&app.controls, "停止汇入");
    let remove = s.run(&mut inbox, open, NOW).unwrap().confirm.unwrap();
    let before = inbox.clone();
    assert!(
        s.run(&mut inbox, remove.action.clone(), NOW)
            .unwrap()
            .changed
    );
    assert!(channels::bindings(&inbox).unwrap().is_empty());
    inbox = before;
    s.saved(&inbox, false);
    assert!(s.run(&mut inbox, remove.action, NOW).is_err());
    assert!(channels::bindings(&inbox)
        .unwrap()
        .contains_key("fixture.mail"));
    assert!(!s.channels().unwrap().busy());
}

#[test]
fn local_feed_controls_do_not_disclose_urls_or_execute_before_commit() {
    let dir = profile();
    let mut inbox = scoped("IMPORT", "SCHEDULE");
    let mut s = start(dir.path(), &inbox, NOW);
    let add = action(&s.dashboard(&inbox, NOW).controls, "添加日历");
    s.run(&mut inbox, add, NOW).unwrap();
    let field = s
        .poll(&mut inbox, NOW)
        .into_iter()
        .find_map(|e| match e {
            Event::Edit { field, value, .. } => {
                assert!(value.is_empty());
                Some(field)
            }
            _ => None,
        })
        .unwrap();
    let edit = Action::Edit {
        field,
        value: CAL.into(),
    };
    assert!(!format!("{edit:?}").contains("private-fixture"));
    let response = s.run(&mut inbox, edit.clone(), NOW).unwrap();
    assert!(response.changed);
    assert!(s.run(&mut inbox, edit.clone(), NOW).is_err());
    assert!(!s.needs_poll(NOW + 100_000));
    assert!(s.poll(&mut inbox, NOW + 100_000).is_empty());
    assert!(!s.web.busy());
    easyddl_store::save(dir.path(), &inbox).unwrap();
    s.saved(&inbox, true);
    assert!(s.needs_poll(NOW));
    assert!(s.run(&mut inbox, edit, NOW).is_err());
    let view = s.dashboard(&inbox, NOW);
    let r = row(&view, &easyddl_rules::website_key(CAL));
    assert_eq!(r.category, "日历");
    assert!(!r.detail.contains("private-fixture"));
    let remove = action(&r.controls, "移除来源");
    let prompt = s.run(&mut inbox, remove, NOW).unwrap().confirm.unwrap();
    assert!(!prompt.prompt.contains("private-fixture"));
    assert!(s.run(&mut inbox, prompt.action, NOW).unwrap().changed);
    assert!(feeds::list(&inbox).is_empty());
    easyddl_store::save(dir.path(), &inbox).unwrap();
    s.saved(&inbox, true);
    assert!(s.poll(&mut inbox, NOW).iter().all(|e| !changed(e)));
    assert!(!s.web.busy());
}

#[test]
fn pending_site_edits_do_not_turn_an_unverified_site_into_an_active_feed() {
    let dir = profile();
    let mut inbox = scoped("IMPORT", "EVENT");
    feeds::propose(
        &mut inbox,
        "示例大学商学院",
        WEB,
        Scope::new(&["EVENT"]),
        "NOTICES",
    )
    .unwrap();
    let mut s = Sources::new(dir.path(), &dir.path().join("unused"), true);
    let old = feeds::pending(&inbox).remove(0);
    let view = s.dashboard(&inbox, NOW);
    let page = row(&view, &format!("website:pending:{}", old.id));
    let correct = action(&page.controls, "更正地址");
    let stale = action(&page.controls, "移除");
    s.run(&mut inbox, correct, NOW).unwrap();
    let field = s
        .poll(&mut inbox, NOW)
        .into_iter()
        .find_map(|e| match e {
            Event::Edit { field, .. } => Some(field),
            _ => None,
        })
        .unwrap();
    let edit = Action::Edit {
        field,
        value: "https://faculty.example.org/other".into(),
    };
    assert!(s.run(&mut inbox, edit, NOW).unwrap().changed);
    s.saved(&inbox, true);
    assert!(s.run(&mut inbox, stale, NOW).is_err());
    assert!(feeds::list(&inbox).is_empty());
    assert_ne!(feeds::pending(&inbox)[0].id, old.id);
}

#[test]
fn feed_scope_revocation_ends_waiting_check_before_any_work_is_dispatched() {
    let dir = profile();
    let mut inbox = scoped("IMPORT", "EVENT");
    feeds::add(&mut inbox, WEB, false).unwrap();
    let mut s = start(dir.path(), &inbox, NOW);
    let run = s
        .run(&mut inbox, Action::Recheck(WEB.into()), NOW)
        .unwrap()
        .request
        .unwrap();
    feeds::remove(&mut inbox, WEB).unwrap();
    let events = s.saved(&inbox, true);
    assert_eq!(checked(&events, run).outcome, Outcome::Cancelled);
    assert!(!s.web.busy());
    assert!(!s.poll(&mut inbox, NOW).iter().any(terminal));
}

fn compile_fixture(root: &Path) {
    let source = Path::new(env!("CARGO_MANIFEST_DIR")).join("../channels/tests/fixtures/bridge.rs");
    let rustc = std::env::var_os("RUSTC").unwrap_or_else(|| "rustc".into());
    let status = Process::new(rustc)
        .arg("--edition=2021")
        .arg("--crate-name=source_fixture")
        .arg(source)
        .arg("-o")
        .arg(root.join("EasyDDLBridge.exe"))
        .current_dir(root)
        .status()
        .unwrap();
    assert!(status.success());
}

#[test]
fn synthetic_history_and_notification_cursors_require_durable_storage() {
    let dir = profile();
    let root = dir.path();
    compile_fixture(root);
    let now = chrono::Local::now().timestamp_millis();
    let mut inbox = scoped("QQ", "HOMEWORK");
    let mut s = start(root, &inbox, now);
    let history = Action::History {
        source: "QQ".into(),
        index: 0,
        full: true,
    };
    fs::write(root.join("qq-history.out"), "QQ_DONE\t2\t0\t0\n").unwrap();
    for durable in [false, true] {
        let preview = s
            .run(&mut inbox, history.clone(), now)
            .unwrap()
            .confirm
            .unwrap();
        assert!(!s.channels().unwrap().history_running());
        let response = s.run(&mut inbox, preview.action, now).unwrap();
        let events = until(&mut s, &mut inbox, now, changed);
        assert!(!events.iter().any(terminal));
        assert!(!root.join("qq-history.properties").exists());
        assert!(!s.needs_poll(now));
        if durable {
            easyddl_store::save(root, &inbox).unwrap();
        }
        let saved = s.saved(&inbox, durable);
        assert_eq!(root.join("qq-history.properties").is_file(), durable);
        let expected = if durable {
            Outcome::Succeeded { added: 0 }
        } else {
            Outcome::Failed
        };
        assert_eq!(checked(&saved, response.request.unwrap()).outcome, expected);
        assert!(!s.saved(&inbox, durable).iter().any(terminal));
    }
    let args = fs::read_to_string(root.join("qq-history.args")).unwrap();
    assert!(args.starts_with("manual\n"));
    fs::write(root.join("qq-history.out"), "QQ_DONE\t1\t0\t1\n").unwrap();
    let preview = s.run(&mut inbox, history, now).unwrap().confirm.unwrap();
    let request = s
        .run(&mut inbox, preview.action, now)
        .unwrap()
        .request
        .unwrap();
    until(&mut s, &mut inbox, now, changed);
    easyddl_store::save(root, &inbox).unwrap();
    let events = s.saved(&inbox, true);
    assert_eq!(
        checked(&events, request).outcome,
        Outcome::Partial { added: 0 }
    );
    assert_eq!(
        row(&s.dashboard(&inbox, now), "notification:QQ")
            .connection
            .recent_health,
        Health::Attention
    );

    // A newly bound application does not entail silent permission or a history scan.
    inbox = bound_app();
    easyddl_store::save(root, &inbox).unwrap();
    s.saved(&inbox, true);
    assert!(!s.channels().unwrap().busy());
    fs::write(root.join("watch.out"), "STATE\tALLOWED\t\n").unwrap();
    fs::write(
        root.join("notification-app-snapshot.out"),
        "STATE\tALLOWED\t\nSTATE\tDONE\tAPP\n",
    )
    .unwrap();
    let reply = s
        .run(&mut inbox, Action::Recheck("fixture.mail".into()), now)
        .unwrap();
    assert!(!root.join("watch.args").exists());
    let id = s
        .run(&mut inbox, reply.confirm.unwrap().action, now)
        .unwrap()
        .request
        .unwrap();
    let events = until(&mut s, &mut inbox, now, changed);
    assert!(!events.iter().any(terminal));
    assert!(s.dashboard(&inbox, now).notification_ready);
    assert!(fs::read_to_string(root.join("watch.args"))
        .unwrap()
        .contains("ask-live"));
    assert_eq!(
        fs::read_to_string(root.join("notification-app-snapshot.input"))
            .unwrap()
            .trim(),
        STANDARD.encode("fixture.mail")
    );
    let saved = s.saved(&inbox, false);
    assert_eq!(checked(&saved, id).outcome, Outcome::Failed);
    let key = easyddl_rules::application_key("fixture.mail");
    assert_eq!(
        row(&s.dashboard(&inbox, now), &key)
            .connection
            .last_attempt_at,
        0
    );

    fs::write(
        root.join("notification-app-snapshot.out"),
        "STATE\tALLOWED\t\nSTATE\tDONE\t\n",
    )
    .unwrap();
    let id = s
        .run(&mut inbox, Action::CheckAll, now)
        .unwrap()
        .request
        .unwrap();
    until(&mut s, &mut inbox, now, changed);
    easyddl_store::save(root, &inbox).unwrap();
    let saved = s.saved(&inbox, true);
    assert_eq!(checked(&saved, id).outcome, Outcome::Succeeded { added: 0 });
    assert!(
        row(&s.dashboard(&inbox, now), &key)
            .connection
            .last_attempt_at
            > 0
    );
    s.run(&mut inbox, Action::DisableNotifications, now)
        .unwrap();
    assert!(!root.join("notifications.enabled").exists());
    s.stop();
}

#[test]
fn statistics_exclude_samples_and_show_local_week_gaps() {
    let dir = profile();
    let mut inbox = scoped("QQ", "HOMEWORK");
    let before = inbox.clone();
    inbox.insert(Item {
        title: "演示".into(),
        kind: "HOMEWORK".into(),
        sample: true,
        updated: NOW,
        ..Item::default()
    });
    easyddl_actions::mark_changes(&before, &mut inbox, NOW);
    let s = start(dir.path(), &inbox, NOW);
    let data = s.dashboard(&inbox, NOW).statistics.unwrap();
    assert_eq!(data.week_originals, 0);
    assert_eq!(data.week_new_items, 0);
    assert!(!data.week_coverage_complete);
    assert_eq!(data.sources["notification:QQ"].days.len(), 7);
    assert!(s.dashboard(&inbox, 0).statistics.is_none());
}

#[test]
fn history_only_never_launches_a_notification_bridge_or_erases_the_msix_preference() {
    let dir = profile();
    let root = dir.path();
    fs::write(root.join("notifications.enabled"), "true").unwrap();
    let mut inbox = scoped("QQ", "HOMEWORK");
    let mut s = Sources::new(root, &root.join("missing.exe"), false);
    s.restrict_to_history();
    s.resume(&inbox, NOW).unwrap();
    let view = s.dashboard(&inbox, NOW);
    assert!(view.notifications.contains("通知版"));
    assert!(view.controls.iter().all(|b| !matches!(
        b.action,
        Action::EnableNotifications | Action::DisableNotifications
    )));
    let chat = row(&view, "notification:QQ");
    assert!(!chat.connection.automatic);
    assert!(chat.detail.contains("聊天历史"));
    assert!(!s.channels().unwrap().listening());
    assert!(s.run(&mut inbox, Action::EnableNotifications, NOW).is_err());
    assert_eq!(
        fs::read_to_string(root.join("notifications.enabled")).unwrap(),
        "true"
    );
}
