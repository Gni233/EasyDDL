//! End-to-end tests for the native single writer. Use a real store, fresh
//! directories, protected draft files and no external processes or accounts.
use easyddl_conversation::Context;
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_engine::*;
use easyddl_store::{self as store, INBOX_FILE};
use std::{
    fs,
    path::Path,
    sync::Arc,
    time::{Duration, Instant},
};
use tempfile::{tempdir, TempDir};

fn engine(dir: &Path) -> Engine {
    Engine::start(
        Config {
            directory: dir.to_owned(),
            bridge: dir.join("missing-bridge.exe"),
            child: 0,
            offline: true,
            notification_edition: false,
            dark: false,
        },
        || {},
    )
    .unwrap()
}
fn send(e: &Engine, cmd: Command) {
    assert!(e.send(cmd), "stopped before test completed");
}
fn event<T>(e: &Engine, mut find: impl FnMut(Event) -> Option<T>) -> T {
    let until = Instant::now() + Duration::from_secs(10);
    loop {
        let item = e
            .wait(until.saturating_duration_since(Instant::now()))
            .expect("engine timed out");
        match item {
            Event::Fatal(message) => panic!("fatal: {message}"),
            Event::Offer(_) => panic!("offline engine should never notify"),
            other => {
                if let Some(value) = find(other) {
                    return value;
                }
            }
        }
    }
}
fn saved(e: &Engine) -> Arc<Inbox> {
    event(e, |item| match item {
        Event::Saved(book) => Some(book),
        Event::Error(message) => panic!("cannot commit: {message}"),
        _ => None,
    })
}
fn error(e: &Engine) -> String {
    event(e, |item| match item {
        Event::Error(message) => Some(message),
        _ => None,
    })
}
fn work(e: &Engine, id: i64, ready: impl Fn(&Work) -> bool) -> Box<Work> {
    event(e, |item| match item {
        Event::Detail(w) if w.view.id == id && ready(&w) => Some(w),
        Event::Error(message) => panic!("unexpected detail error: {message}"),
        _ => None,
    })
}
fn stop(e: Engine) {
    send(&e, Command::Close);
    event(&e, |item| match item {
        Event::Stopped => Some(()),
        Event::Error(s) => panic!("close: {s}"),
        _ => None,
    });
    drop(e);
}

fn course(id: i64) -> Item {
    let now = chrono::Utc::now().timestamp_millis();
    let link = format!(
        "https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId={}",
        id + 7
    );
    let due = Some(now + 90_000_000 + id * 1_000);
    let key = format!("{id:064x}");
    Item {
        id,
        kind: "HOMEWORK".into(),
        updated: now,
        identity: format!("fixture-{id}"),
        title: format!("习题 {id}"),
        link: link.clone(),
        due,
        work: Some(easyddl_domain::Work {
            prompts: format!("线性代数习题 {id} 的完整题干"),
            deadline: due,
            ..Default::default()
        }),
        evidence: vec![Evidence {
            key,
            time: now,
            body: format!("请完成习题 {id}"),
            link,
            channel: "CHAOXING".into(),
            origin: "国科大在线".into(),
            ..Default::default()
        }],
        ..Default::default()
    }
}

fn setup() -> (TempDir, Engine, Arc<Inbox>) {
    let dir = tempdir().unwrap();
    let book = Inbox {
        items: vec![course(1), course(2)],
        next_id: 3,
        ..Default::default()
    };
    store::save(dir.path(), &book).unwrap();
    let e = engine(dir.path());
    let book = saved(&e);
    assert_eq!(book.items.len(), 2);
    (dir, e, book)
}

#[test]
fn parallel_views_reject_stale_target_but_keep_independent_commits_and_undo() {
    let (dir, e, before) = setup();
    let edit = |id, action| {
        Command::Edit(EditItem {
            id,
            observed: before.clone(),
            action,
        })
    };
    send(&e, edit(1, Change::Done(true)));
    send(&e, edit(1, Change::Delete));
    send(&e, edit(2, Change::Remind(Some(120))));
    let first = saved(&e);
    assert!(first.item(1).unwrap().done);
    let undo = event(&e, |item| match item {
        Event::Updated { undo, .. } => undo,
        _ => None,
    });
    assert!(error(&e).contains("已更新"));
    let both = saved(&e);
    assert!(both.item(1).unwrap().done);
    assert_eq!(both.item(2).unwrap().reminder_override, Some(120));
    send(&e, Command::Edit(undo));
    let end = saved(&e);
    assert!(!end.item(1).unwrap().done);
    assert_eq!(end.item(2).unwrap().reminder_override, Some(120));
    stop(e);
    let disk = store::load(dir.path()).unwrap();
    assert_eq!(disk.item(1).unwrap().done, end.item(1).unwrap().done);
    assert_eq!(disk.item(2).unwrap().reminder_override, Some(120));
}

#[test]
fn no_speculative_success_if_disk_fails_then_retry() {
    let (dir, e, before) = setup();
    let path = dir.path().join(INBOX_FILE);
    let backup = dir.path().join("captured");
    fs::rename(&path, &backup).unwrap();
    fs::create_dir(&path).unwrap();
    let apply = || {
        Command::Edit(EditItem {
            id: 1,
            observed: before.clone(),
            action: Change::Done(true),
        })
    };
    send(&e, apply());
    event(&e, |item| match item {
        Event::Error(_) => Some(()),
        Event::Updated { .. } | Event::Saved(_) => panic!("published before commit"),
        _ => None,
    });
    fs::remove_dir(path.as_path()).unwrap();
    fs::rename(backup, path).unwrap();
    send(&e, apply());
    assert!(saved(&e).item(1).unwrap().done);
    stop(e);
    assert!(store::load(dir.path()).unwrap().item(1).unwrap().done);
}

#[test]
fn switching_assignments_checks_unsaved_work_and_restores_local_answer() {
    let (dir, e, _) = setup();
    let begin = |id| {
        Command::Begin(Pick {
            id: Some(id),
            remember: false,
        })
    };
    let edit = |sequence, text: &str| {
        Command::Assignment(
            1,
            Assignment::SetText {
                sequence,
                text: text.into(),
            },
        )
    };
    send(&e, begin(1));
    let first = work(&e, 1, |w| {
        w.view.editor.as_ref().is_some_and(|e| !e.loading)
    });
    assert!(first.view.prompts.contains("完整题干"));
    send(&e, edit(1, "临时答案"));
    send(&e, edit(2, "未提交的回答 🧭"));
    send(&e, edit(1, "过期输入"));
    let revised = work(&e, 1, |w| w.text_sequence == 2);
    assert!(revised.dirty);
    assert_eq!(revised.view.editor.unwrap().text, "未提交的回答 🧭");
    send(&e, Command::CheckLeave(Leave::Selection));
    event(&e, |item| match item {
        Event::Leave {
            reason: Leave::Selection,
            unsaved: true,
        } => Some(()),
        _ => None,
    });
    send(&e, Command::Assignment(1, Assignment::SubmitRequested));
    let revision = event(&e, |item| match item {
        Event::SubmitConfirm {
            id: 1,
            revision,
            preview,
        } => {
            assert_eq!(preview, "未提交的回答 🧭");
            Some(revision)
        }
        Event::Error(s) => panic!("{s}"),
        _ => None,
    });
    send(&e, edit(3, "最后的本机版本"));
    send(
        &e,
        Command::Assignment(1, Assignment::SubmitConfirmed { revision }),
    );
    assert!(error(&e).contains("重新确认"));
    send(&e, begin(2));
    let other = work(&e, 2, |w| {
        w.view.editor.as_ref().is_some_and(|e| !e.loading)
    });
    assert!(other.view.editor.unwrap().text.is_empty());
    send(&e, Command::CheckLeave(Leave::Quit));
    event(&e, |item| match item {
        Event::Leave {
            reason: Leave::Quit,
            unsaved: true,
        } => Some(()),
        _ => None,
    });
    stop(e);
    let e = engine(dir.path());
    assert!(!saved(&e).item(1).unwrap().submitted);
    send(&e, begin(1));
    let resumed = work(&e, 1, |w| {
        w.view.editor.as_ref().is_some_and(|e| !e.loading)
    });
    assert_eq!(resumed.view.editor.unwrap().text, "最后的本机版本");
    stop(e);
}

#[test]
fn unknown_future_format_stays_read_only_on_automatic_and_explicit_actions() {
    let dir = tempdir().unwrap();
    let path = dir.path().join(INBOX_FILE);
    let raw = b"format=32\nitems=0\n";
    fs::write(&path, raw).unwrap();
    let e = engine(dir.path());
    let backup = event(&e, |item| match item {
        Event::ReadOnly { backup, .. } => Some(backup),
        _ => None,
    });
    assert_eq!(fs::read(backup).unwrap(), raw);
    for cmd in [
        Command::Sample(Sample::Load),
        Command::RestoreRecovery,
        Command::RetryRecovery,
    ] {
        send(&e, cmd);
        assert!(!error(&e).is_empty());
    }
    stop(e);
    assert_eq!(fs::read(&path).unwrap(), raw);
}

#[test]
fn reset_isolates_agenda_queries_and_sample_changes_never_touch_real_items() {
    let (dir, e, before) = setup();
    send(
        &e,
        Command::Conversation(Chat::Submit(Context::General, "明天有哪些作业？".into())),
    );
    let observed = event(&e, |x| match x {
        Event::Chat(t) if t.messages.len() >= 2 => Some(t),
        Event::Error(s) => panic!("{s}"),
        _ => None,
    });
    assert!(!observed.agent);
    send(&e, Command::Conversation(Chat::Reset));
    event(&e, |x| match x {
        Event::Chat(t) if t.messages.is_empty() => Some(()),
        _ => None,
    });
    assert!(easyddl_intake::recent_selection(&store::load(dir.path()).unwrap()).is_empty());
    send(&e, Command::Sample(Sample::Load));
    let demo = saved(&e);
    assert!(demo.items.iter().any(|i| i.sample));
    send(&e, Command::Sample(Sample::Clear));
    assert_eq!(saved(&e).items, before.items);
    stop(e);
    assert_eq!(store::load(dir.path()).unwrap().items, before.items);
}
