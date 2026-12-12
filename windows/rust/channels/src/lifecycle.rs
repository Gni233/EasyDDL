//! End-to-end pipe tests. The only executable supplied to Channels is the
//! platform-neutral offline double built here into a new disposable directory.
use crate::{
    common::{encode, now},
    test_support::{chat_inbox, Temp},
    *,
};
use easyddl_rules::Scope;
use std::{
    fs,
    path::Path,
    process::Command,
    time::{Duration, Instant},
};

fn fixture(temp: &Temp) -> Channels {
    let path = temp.path().join("EasyDDLBridge.exe");
    let src = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/bridge.rs");
    let mut compile = Command::new("rustc");
    compile
        .args(["--edition=2021", "--crate-name=offline_channels"])
        .arg(src)
        .arg("-o")
        .arg(&path);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        compile.creation_flags(0x0800_0000);
    }
    assert!(compile.status().unwrap().success());
    assert!(path.is_file());
    Channels::new(temp.path(), &path)
}

fn pump(
    service: &mut Channels,
    inbox: &Inbox,
    until: impl Fn(&Channels, &[Event]) -> bool,
) -> Vec<Event> {
    let deadline = Instant::now() + Duration::from_secs(10);
    let mut all = Vec::new();
    loop {
        all.extend(service.poll(inbox));
        if until(service, &all) {
            return all;
        }
        assert!(Instant::now() < deadline, "offline child did not complete");
        std::thread::park_timeout(Duration::from_millis(10));
    }
}

fn batches(events: Vec<Event>) -> Vec<Batch> {
    events
        .into_iter()
        .filter_map(|e| match e {
            Event::Batch(b) => Some(b),
            Event::Error(err) => panic!("unexpected bridge error: {err}"),
            _ => None,
        })
        .collect()
}

#[test]
fn synthetic_bridge_modes_replay_and_stale_checkpoints() {
    let temp = Temp::new();
    let dir = temp.path();
    let mut service = fixture(&temp);
    let mut inbox = chat_inbox("QQ", &["HOMEWORK"], &[]);
    service.resume(&inbox).unwrap();
    assert!(!service.busy());
    assert!(service.open_chat("APP").is_err());
    fs::write(dir.join("chat-open.exit"), "3").unwrap();
    service.open_chat("QQ").unwrap();
    let events = pump(&mut service, &inbox, |s, _| !s.opening());
    assert!(events
        .iter()
        .any(|e| matches!(e,Event::Error(s) if s.contains("找不到"))));
    assert!(service.take_opened().unwrap().is_err());
    assert!(service.take_opened().is_none());
    assert_eq!(
        fs::read_to_string(dir.join("chat-open.args")).unwrap(),
        "QQ"
    );

    let time = chrono::Local::now().format("%Y-%m-%dT%H:%M").to_string();
    let msg = format!(
        "QQ_MSG\t{}\t{}\t{}\nQQ_DONE\t1\t1\t0\n",
        encode("验证群"),
        encode(&time),
        encode("第3次作业已发布，请于下周五提交。")
    );
    fs::write(dir.join("qq-history.out"), msg).unwrap();
    let choice = service.history(&inbox, "QQ").remove(0);
    service
        .start_checked_history(&inbox, &choice, HistoryMode::Append)
        .unwrap();
    assert!(service.history_running());
    assert!(service
        .start_history(&inbox, "QQ", 0, HistoryMode::Full)
        .is_err());
    let result = batches(pump(&mut service, &inbox, |s, _| !s.history_running()));
    assert_eq!(result.len(), 1);
    assert_eq!(
        result[0].origin(),
        Origin::History {
            source: "QQ".into(),
            index: 0
        }
    );
    assert_eq!(result[0].messages.len(), 1);
    assert!(result[0].successful() && !result[0].partial());
    drop(result);
    assert!(!dir.join("qq-history.properties").exists());
    let args = fs::read_to_string(dir.join("qq-history.args")).unwrap();
    assert!(args.starts_with("manual\n"));
    assert!(args.contains("论文") && args.contains("实验报告"));
    service
        .start_checked_history(&inbox, &choice, HistoryMode::Append)
        .unwrap();
    let mut batch = batches(pump(&mut service, &inbox, |s, _| !s.history_running())).remove(0);
    let added = easyddl_ingest::capture(&mut inbox, std::mem::take(&mut batch.messages), now())
        .unwrap()
        .added;
    assert_eq!(added, 1);
    service.acknowledge(&inbox, batch, added).unwrap();
    let latest = service.history(&inbox, "QQ").remove(0);
    assert!(latest.checked_at > 0 && !latest.covered_through.is_empty());
    assert_ne!(latest.token, choice.token);
    assert!(service
        .start_checked_history(&inbox, &choice, HistoryMode::Append)
        .is_err());

    fs::write(dir.join("qq-history.delay"), "200").unwrap();
    service
        .start_checked_history(&inbox, &latest, HistoryMode::Append)
        .unwrap();
    service.cancel_history();
    let stopped = pump(&mut service, &inbox, |s, _| !s.history_running());
    assert!(batches(stopped).is_empty());
    assert!(service.take_completed().iter().any(|c| c.cancelled));
    assert_eq!(
        latest.checked_at,
        service.history(&inbox, "QQ")[0].checked_at
    );
    service
        .start_checked_history(&inbox, &latest, HistoryMode::Append)
        .unwrap();
    service.set_qq_course("物理").unwrap();
    service.refresh(&inbox).unwrap();
    assert!(batches(pump(&mut service, &inbox, |s, _| !s.history_running())).is_empty());
    assert!(service
        .take_completed()
        .iter()
        .any(|c| c.text.contains("已变化")));
    assert_eq!(service.history(&inbox, "QQ")[0].checked_at, 0);

    let app = Binding {
        identity: "fixture!app".into(),
        label: "测试应用".into(),
        scope: Scope::new(&["OTHER"]),
    };
    change_bindings(
        &mut inbox,
        &[Change {
            before: None,
            after: Some(app.clone()),
        }],
    )
    .unwrap();
    let app_toast = format!(
        "APPTOAST\t{}\t{}\t{}\t{}\n",
        now(),
        encode(&app.identity),
        encode("审批通知"),
        encode("流程有变化")
    );
    let qq_toast = format!(
        "TOAST\tQQ\t{}\t{}\t{}\t{}\n",
        now(),
        encode("物理课程"),
        encode("第4次作业已发布，请于周五提交。"),
        encode("synthetic-id")
    );
    fs::write(
        dir.join("watch.out"),
        format!("{qq_toast}STATE\tALLOWED\t\n{app_toast}"),
    )
    .unwrap();
    fs::write(
        dir.join("notification-snapshot.out"),
        format!("STATE\tALLOWED\t\n{qq_toast}{qq_toast}STATE\tDONE\tQQ\n"),
    )
    .unwrap();
    fs::write(
        dir.join("notification-app-snapshot.out"),
        format!("STATE\tALLOWED\t\n{app_toast}STATE\tDONE\t\n"),
    )
    .unwrap();
    service.start_notifications(&inbox, true, false).unwrap();
    service.replay(&inbox, "QQ").unwrap();
    service.replay(&inbox, "QQ").unwrap();
    service.replay(&inbox, &app.identity).unwrap();
    let events = pump(&mut service, &inbox, |s, events| {
        s.listening()
            && !s.notifications(&inbox).replaying
            && events.iter().any(|e| matches!(e, Event::Batch(_)))
    });
    assert!(crate::enabled(dir));
    assert_eq!(
        fs::read_to_string(dir.join("watch.args")).unwrap(),
        format!("{}\nask-live\napps", std::process::id())
    );
    assert_eq!(
        fs::read_to_string(dir.join("watch.input")).unwrap(),
        format!("{}\n", encode(&app.identity))
    );
    let batches = batches(events);
    assert_eq!(batches.len(), 3);
    let mut live = 0;
    for batch in batches {
        assert!(batch.successful());
        assert_eq!(batch.messages.len(), 1);
        match batch.origin() {
            Origin::Live => {
                live += 1;
                assert_eq!(batch.source, "APP");
            }
            Origin::Replay { target } if target == "QQ" => assert!(batch.partial()),
            Origin::Replay { target } => assert_eq!(target, app.identity),
            other => panic!("unexpected delivery {other:?}"),
        }
        service.acknowledge(&inbox, batch, 1).unwrap();
    }
    assert_eq!(live, 1);
    let status = service.notifications(&inbox);
    assert!(status.running && status.allowed && !status.replaying);
    assert!(status
        .sources
        .iter()
        .all(|s| s.readable == 1 && s.added == 1 && s.last_body > 0));
    assert_eq!(
        fs::read_to_string(dir.join("notification-app-snapshot.input")).unwrap(),
        format!("{}\n", encode(&app.identity))
    );
    service.replay(&inbox, &app.identity).unwrap();
    service.cancel_replay();
    assert_eq!(service.take_completed().len(), 1);
    service.stop_notifications().unwrap();
    assert!(!service.busy() && !crate::enabled(dir));

    fs::write(dir.join("watch.out"), "STATE\tDENIED\t\n").unwrap();
    fs::write(dir.join("watch.exit"), "0").unwrap();
    service.start_notifications(&inbox, true, true).unwrap();
    let denied = pump(&mut service, &inbox, |s, _| !s.busy());
    assert_eq!(service.notification_code(), "DENIED");
    assert!(denied.iter().any(|e| matches!(e, Event::Error(_))));
    assert!(!crate::enabled(dir));
}

#[test]
fn invalid_component_cannot_start_a_listener_or_launch_another_binary() {
    let temp = Temp::new();
    let dir = temp.path();
    let mut service = Channels::new(dir, &dir.join("unrelated.exe"));
    let inbox = Inbox::default();
    service.start_notifications(&inbox, false, false).unwrap();
    let events = pump(&mut service, &inbox, |s, _| !s.busy());
    assert!(events.iter().any(|e| matches!(e, Event::Error(_))));
    assert_eq!(service.notification_code(), "ERROR");
    assert!(!crate::enabled(dir));
}
