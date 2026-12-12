//! All paths point into a fresh temporary fixture. No test opens WebView2,
//! reads a real inbox, or connects to a course provider.

use base64::{engine::general_purpose::STANDARD, Engine};
use easyddl_assignments::{attachments, fit_image, layout, Assignments, CourseHost, Notice, Open};
use easyddl_course_links::{assignment_key, hash};
use easyddl_courses::Event;
use easyddl_domain::{Inbox, Item, Work};
use easyddl_editorbridge::editor_draft_path;
use easyddl_osbridge::{read_draft, write_draft, write_protected};
use serde_json::{json, Value};
use std::{
    cell::{Cell, RefCell},
    fs,
    path::{Path, PathBuf},
};
use tempfile::{tempdir, TempDir};

const LINK: &str = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId=8";
const PARENT: isize = 37;

#[derive(Default)]
struct Host {
    next: u64,
    opened: Vec<(i64, isize)>,
    previews: Vec<(String, isize)>,
    commands: RefCell<Vec<(u64, String)>>,
    closed: Vec<u64>,
    fail_send: Cell<bool>,
    fail_launch: bool,
    synthetic: bool,
    busy: Option<&'static str>,
}

impl CourseHost for Host {
    fn synthetic(&self) -> bool {
        self.synthetic
    }

    fn assignment(
        &mut self,
        _: &Inbox,
        id: i64,
        hwnd: isize,
        attachment: &str,
    ) -> Result<u64, String> {
        assert!(attachment.is_empty());
        self.opened.push((id, hwnd));
        if hwnd != 0 && self.fail_launch {
            return Err("本次读取失败。".into());
        }
        self.next += 1;
        Ok(self.next)
    }

    fn preview(&mut self, address: &str, hwnd: isize) -> Result<u64, String> {
        self.previews.push((address.into(), hwnd));
        self.next += 1;
        Ok(self.next)
    }

    fn command(&self, token: u64, cmd: &str) -> Result<(), String> {
        if self.busy.is_some_and(|prefix| cmd.starts_with(prefix)) {
            return Err(easyddl_courses::COMMAND_RETRY.into());
        }
        if self.fail_send.get() {
            return Err("模拟中断。".into());
        }
        self.commands.borrow_mut().push((token, cmd.into()));
        Ok(())
    }

    fn close(&mut self, token: u64) {
        self.closed.push(token)
    }
}

impl Host {
    fn drafts(&self) -> Vec<Value> {
        self.commands
            .borrow()
            .iter()
            .filter_map(|(_, cmd)| {
                cmd.strip_prefix("draft ").map(|encoded| {
                    serde_json::from_slice(&STANDARD.decode(encoded).unwrap()).unwrap()
                })
            })
            .collect()
    }
}

fn item(id: i64) -> Item {
    Item {
        id,
        title: format!("练习 {id}"),
        link: LINK.replace("workId=8", &format!("workId={}", id + 7)),
        kind: "HOMEWORK".into(),
        ..Default::default()
    }
}

fn fixture() -> (TempDir, Host, Inbox, Assignments) {
    let root = tempdir().unwrap();
    let mut host = Host::default();
    let inbox = Inbox {
        items: (1..=10).map(item).collect(),
        ..Default::default()
    };
    let mut ui = Assignments::new(root.path());
    ui.follow(&mut host, inbox.item(1));
    (root, host, inbox, ui)
}

fn key() -> String {
    assignment_key(LINK).unwrap()
}

fn path(root: &Path) -> PathBuf {
    root.join("assignment-drafts")
        .join(format!("{}.dpapi", hash(&key())))
}

fn read(root: &Path) -> Value {
    serde_json::from_str(&read_draft(&path(root)).unwrap()).unwrap()
}

fn status(events: Vec<Notice>, text: &str) -> bool {
    events
        .iter()
        .any(|e| matches!(e, Notice::Status(s) if s.contains(text)))
}

fn work(ui: &mut Assignments, token: u64, msg: &str) {
    ui.on_course(&Event::Work(token, msg.into()));
}

fn confirm(ui: &mut Assignments, token: u64, payload: &Value) {
    work(
        ui,
        token,
        &format!(
            "WORK_NATIVE_DRAFT_CONFIRMED\t{}",
            payload["id"].as_str().unwrap()
        ),
    );
}

#[test]
fn offline_mode_gates_content_transfers_and_requires_an_explicit_synthetic_host() {
    fn snapshot<T: Send + Sync + Clone>() {}
    snapshot::<easyddl_assignments::View>();
    let (root, mut host, mut inbox, mut ui) = fixture();
    ui.set_offline(true);
    assert!(!ui.view().needs_content);
    inbox.items[0].work = Some(Work {
        attachments: attachments::from_page(
            &json!({
                "files":[{"name":"fixture.png","href":"https://pu.ananas.chaoxing.com/fixture.png"}],
                "images":[{"image":"https://pu.ananas.chaoxing.com/fixture.png"}]
            }),
            "",
        ),
        ..Default::default()
    });
    ui.follow(&mut host, inbox.item(1));
    ui.poll();
    assert!(!ui.view().needs_content);
    assert!(matches!(
        ui.view().images[0].state,
        easyddl_assignments::ImageState::Unavailable
    ));
    assert!(ui.retry_image(0).is_err());
    assert!(ui.download(0, &root.path().join("offline.png")).is_err());
    assert!(!ui.downloading());
    assert!(ui.preview_image(&mut host, 0, PARENT).is_err());
    assert!(ui.open(&mut host, &inbox, 0, Open::Platform).is_err());
    assert!(host.opened.is_empty() && host.previews.is_empty());
    host.synthetic = true;
    ui.preview_file(&mut host, 0, PARENT).unwrap();
    ui.summary(&mut host);
    ui.set_text("仅限本机测试".into()).unwrap();
    ui.open(&mut host, &inbox, PARENT, Open::Save).unwrap();
    assert_eq!(host.drafts().len(), 1);
    ui.summary(&mut host);
    ui.set_offline(false);
    assert!(ui.view().needs_content);
    assert!(ui.open(&mut host, &inbox, PARENT, Open::Inline).is_err());
    ui.set_offline(true);
    ui.close(&mut host).unwrap();
}

#[test]
fn responsive_layout_keeps_the_edit_area_pinned() {
    let split = layout(735, 340, true);
    let answer = split.answer.unwrap();
    assert_eq!(answer.width, 279);
    assert_eq!(answer.x, split.reading.width + 8);
    assert_eq!(answer.y, 0);
    assert_eq!(layout(516, 200, true).reading.width, 268);
    let narrow = layout(438, 255, true);
    assert_eq!(narrow.answer.unwrap().height, 173);
    assert_eq!(narrow.reading.height + 8, narrow.answer.unwrap().y);
    assert_eq!(layout(438, 255, false).reading.width, 438);
    assert!(layout(438, 255, false).answer.is_none());
    assert_eq!(layout(-2, -3, true).reading.height, 0);
    assert_eq!(fit_image(720, 1280, 600), (287, 510));
    assert_eq!(fit_image(1250, 750, 0), (420, 252));
    assert_eq!(fit_image(40, 30, 120), (40, 30));
    assert_eq!(fit_image(0, 0, 0), (0, 0));
}

#[test]
fn prevents_hidden_sample_cancelled_or_stale_edits() {
    let (_root, mut host, mut inbox, mut ui) = fixture();
    assert!(ui.view().embedded && ui.view().missing_content && ui.view().needs_content);
    assert!(ui.can_standby());
    assert!(!ui.needs_exit_confirmation());
    assert!(ui.validate_send().is_err());
    assert!(ui
        .open(&mut host, &inbox, PARENT, Open::SubmitConfirmed)
        .is_err());
    ui.set_text("一份本地草稿".into()).unwrap();
    ui.showing(&mut host, false);
    assert!(ui.open(&mut host, &inbox, PARENT, Open::Save).is_err());
    ui.showing(&mut host, true);

    let original = inbox.items[0].clone();
    for value in [
        Item {
            sample: true,
            ..original.clone()
        },
        Item {
            general: "ref\tlocal\t0\tCANCELLED".into(),
            ..original.clone()
        },
        Item {
            general: "ref\tlocal\t0\tarticle\tSOURCE_MISSING".into(),
            ..original.clone()
        },
        Item {
            kind: "EVENT".into(),
            ..original.clone()
        },
        Item {
            link: "https://example.invalid/work/answer?workId=8".into(),
            ..original.clone()
        },
    ] {
        inbox.items[0] = value;
        assert!(ui.open(&mut host, &inbox, PARENT, Open::Save).is_err());
        ui.follow(&mut host, inbox.item(1));
        assert!(!ui.view().embedded);
        assert!(ui.view().editor.is_none());
        assert!(ui.set_text("不得写入".into()).is_err());
        inbox.items[0] = original.clone();
        ui.follow(&mut host, inbox.item(1));
    }
    inbox.items[0] = item(3);
    inbox.items[0].id = 1;
    assert!(ui
        .open(&mut host, &inbox, PARENT, Open::SubmitConfirmed)
        .is_err());
    assert!(host.opened.is_empty());
    assert_eq!(ui.view().editor.as_ref().unwrap().text, "一份本地草稿");
    ui.close(&mut host).unwrap();
}

#[test]
fn summary_is_dpapi_bound_and_restores_text_files_and_unsent_state() {
    let (root, mut host, inbox, mut ui) = fixture();
    let a = root.path().join("测试一.txt");
    let b = root.path().join("测试二.txt");
    fs::write(&a, "synthetic").unwrap();
    fs::write(&b, "synthetic").unwrap();
    let first = ui.view().editor.as_ref().unwrap().revision;
    ui.add_files(&[
        a.clone(),
        a.clone(),
        root.path().to_owned(),
        root.path().join("missing"),
        b.clone(),
    ])
    .unwrap();
    let e = ui.view().editor.as_ref().unwrap();
    assert!(e.revision > first && e.dirty);
    assert_eq!(e.files.len(), 2);
    assert_eq!(e.files[0].name, "测试一.txt");
    let revision = e.revision;
    ui.add_files(std::slice::from_ref(&a)).unwrap();
    assert_eq!(ui.view().editor.as_ref().unwrap().revision, revision);
    assert!(ui.needs_leave_confirmation() && ui.needs_exit_confirmation());
    ui.follow(&mut host, None);
    assert!(!ui.needs_leave_confirmation());
    assert!(ui.needs_exit_confirmation() && !ui.can_standby());
    ui.follow(&mut host, inbox.item(1));
    ui.set_text("只用于测试的本地草稿 📁\r\n第二行".into())
        .unwrap();
    ui.close(&mut host).unwrap();
    let raw = fs::read(path(root.path())).unwrap();
    assert!(!String::from_utf8_lossy(&raw).contains("只用于测试"));
    assert_eq!(
        read(root.path()),
        json!({"work":key(),"text":"只用于测试的本地草稿 📁\r\n第二行","files":[a,b]})
    );
    assert!(host.opened.is_empty());

    fs::remove_file(&a).unwrap();
    let mut restored = Assignments::new(root.path());
    restored.follow(&mut host, inbox.item(1));
    assert!(restored.view().editor.as_ref().unwrap().loading);
    assert!(restored.set_text("覆盖".into()).is_err());
    restored.flush().unwrap();
    let e = restored.view().editor.as_ref().unwrap();
    assert!(e.dirty && !e.loading);
    assert_eq!(e.text, "只用于测试的本地草稿 📁\r\n第二行");
    assert_eq!(e.files[0].label(), "测试一.txt · 原文件不可用");
    assert!(restored
        .open(&mut host, &inbox, PARENT, Open::Save)
        .is_err());
    restored.remove_file(0).unwrap();
    assert!(restored.remove_file(4).is_err());
    assert!(restored.validate_send().is_ok());
    restored.remove_file(0).unwrap();
    restored.set_text(String::new()).unwrap();
    restored.flush().unwrap();
    assert!(!restored.needs_exit_confirmation() && restored.can_standby());
    assert!(!path(root.path()).exists());
    assert!(b.is_file());
    assert!(host.opened.is_empty());
}

#[test]
fn summary_transfer_accepts_only_its_own_confirmed_revision() {
    let (root, mut host, inbox, mut ui) = fixture();
    ui.set_text("初稿\n多行".into()).unwrap();
    ui.open(&mut host, &inbox, PARENT, Open::Save).unwrap();
    let first = host.drafts().remove(0);
    assert_eq!(first["text"], "初稿\n多行");
    assert_eq!(first["action"], "save");
    assert_eq!(first["files"], json!([]));
    assert_eq!(
        first["id"]
            .as_str()
            .unwrap()
            .split('-')
            .map(str::len)
            .collect::<Vec<_>>(),
        [8, 4, 4, 4, 12]
    );
    assert_eq!(host.commands.borrow()[0], (1, "show".into()));
    assert!(ui.view().inline_title.is_some());
    assert!(ui.set_text("内嵌时不能编辑摘要".into()).is_err());
    work(&mut ui, 1, "WORK_DRAFT_CLEAN");
    work(&mut ui, 1, "WORK_NATIVE_DRAFT_CONFIRMED\tbad-id");
    confirm(&mut ui, 2, &first);
    ui.flush().unwrap();
    assert_eq!(read(root.path())["text"], "初稿\n多行");
    assert!(ui.needs_exit_confirmation());

    ui.summary(&mut host);
    ui.set_text("新版本".into()).unwrap();
    confirm(&mut ui, 1, &first);
    ui.flush().unwrap();
    assert_eq!(read(root.path())["text"], "新版本");

    ui.open(&mut host, &inbox, PARENT, Open::SubmitConfirmed)
        .unwrap();
    assert_eq!(host.opened.len(), 1);
    let second = host.drafts().pop().unwrap();
    assert_eq!(second["text"], "新版本");
    assert_eq!(second["action"], "submit");
    assert_ne!(first["id"], second["id"]);
    work(&mut ui, 1, "WORK_DRAFT_DIRTY");
    work(
        &mut ui,
        1,
        &format!(
            "WORK_NATIVE_DRAFT_ACTION_UNAVAILABLE\t{}",
            second["id"].as_str().unwrap()
        ),
    );
    assert!(status(ui.poll(), "确认所选操作"));
    confirm(&mut ui, 1, &second);
    ui.flush().unwrap();
    assert!(!path(root.path()).exists());
    assert!(ui.needs_exit_confirmation());
    work(&mut ui, 1, "WORK_DRAFT_CLEAN");
    assert!(!ui.needs_exit_confirmation());
    assert!(ui.view().editor.as_ref().unwrap().text.is_empty());
    ui.close(&mut host).unwrap();
    assert_eq!(host.closed, [1]);
}

#[test]
fn platform_and_inline_do_not_imply_save_or_submit() {
    let (_root, mut host, inbox, mut ui) = fixture();
    ui.set_text("仅查看".into()).unwrap();
    ui.open(&mut host, &inbox, 0, Open::Platform).unwrap();
    assert_eq!(host.opened, [(1, 0)]);
    assert!(host.drafts().is_empty());
    ui.open(&mut host, &inbox, PARENT, Open::Inline).unwrap();
    assert!(
        host.drafts().is_empty(),
        "viewing must not transfer any draft"
    );
    assert!(ui
        .open(&mut host, &inbox, PARENT, Open::SubmitConfirmed)
        .is_err());
    ui.summary(&mut host);
    ui.open(&mut host, &inbox, PARENT, Open::Save).unwrap();
    assert_eq!(host.drafts().len(), 1);
    let payload = host.drafts().remove(0);
    assert_eq!(payload["action"], "save");
    work(
        &mut ui,
        2,
        &format!(
            "WORK_NATIVE_DRAFT_UNAVAILABLE\t{}",
            payload["id"].as_str().unwrap()
        ),
    );
    assert!(status(ui.poll(), "摘要里的草稿已保留"));
    ui.summary(&mut host);
    ui.open(&mut host, &inbox, PARENT, Open::Save).unwrap();
    assert_eq!(host.drafts().len(), 2);
    assert!(ui.needs_exit_confirmation());
    ui.close(&mut host).unwrap();
}

#[test]
fn confirmation_does_not_retire_a_newer_answer_saved_by_another_window() {
    let (root, mut host, inbox, mut ui) = fixture();
    ui.set_text("早先版本".into()).unwrap();
    ui.open(&mut host, &inbox, PARENT, Open::Save).unwrap();
    ui.flush().unwrap();
    let first = host.drafts().remove(0);

    let mut other = Assignments::new(root.path());
    other.follow(&mut host, inbox.item(1));
    other.flush().unwrap();
    other.set_text("另一窗口的新版本".into()).unwrap();
    other.flush().unwrap();
    confirm(&mut ui, 1, &first);
    ui.flush().unwrap();
    assert_eq!(read(root.path())["text"], "另一窗口的新版本");
    assert_eq!(ui.view().editor.as_ref().unwrap().text, "早先版本");
    assert!(ui.needs_exit_confirmation());
    assert!(status(ui.poll(), "无法清理"));
}

#[test]
fn interrupted_windows_keep_backups_and_route_focus_only_for_active_item() {
    let (_root, mut host, inbox, mut ui) = fixture();
    ui.open(&mut host, &inbox, PARENT, Open::Inline).unwrap();
    ui.focus(&mut host);
    ui.resize(&mut host);
    ui.showing(&mut host, false);
    work(&mut ui, 1, "WORK_FOCUS_NEXT");
    assert!(!ui.poll().contains(&Notice::FocusNext));
    ui.showing(&mut host, true);
    work(&mut ui, 1, "WORK_FOCUS_PREVIOUS");
    work(&mut ui, 1, "WORK_FOCUS_NEXT");
    let notices = ui.poll();
    assert!(notices.contains(&Notice::FocusPrevious) && notices.contains(&Notice::FocusNext));
    work(&mut ui, 1, "WORK_DRAFT_DIRTY");
    assert!(ui.needs_leave_confirmation());
    ui.follow(&mut host, inbox.item(2));
    assert!(!ui.needs_leave_confirmation() && ui.needs_exit_confirmation());
    ui.open(&mut host, &inbox, PARENT, Open::Inline).unwrap();
    work(&mut ui, 1, "WORK_LOGIN");
    assert!(!status(ui.poll(), "登录"));
    work(&mut ui, 2, "WORK_EDITOR_BACKED_UP");
    ui.on_course(&Event::Closed(2));
    assert!(status(ui.poll(), "重新打开可恢复本机草稿"));
    assert!(ui.view().inline_title.is_none());
    work(&mut ui, 1, "WORK_DRAFT_CLEAN");
    ui.follow(&mut host, inbox.item(1));
    ui.open(&mut host, &inbox, PARENT, Open::Inline).unwrap();
    assert_eq!(host.opened.len(), 2);
    work(&mut ui, 1, "WORK_STALE");
    ui.on_course(&Event::Closed(1));
    assert!(status(ui.poll(), "入口需要更新"));
    assert!(ui.can_standby());
}

#[test]
fn unavailable_inline_only_falls_back_when_no_local_draft_exists() {
    let (_root, mut host, inbox, mut ui) = fixture();
    host.fail_launch = true;
    ui.open(&mut host, &inbox, PARENT, Open::Inline).unwrap();
    assert_eq!(host.opened, [(1, PARENT), (1, 0)]);
    ui.set_text("保留这份草稿".into()).unwrap();
    assert!(ui.open(&mut host, &inbox, PARENT, Open::Inline).is_err());
    assert!(ui.open(&mut host, &inbox, 0, Open::Save).is_err());
    assert_eq!(host.opened, [(1, PARENT), (1, 0), (1, PARENT)]);
    host.fail_launch = false;
    host.fail_send.set(true);
    assert!(ui.open(&mut host, &inbox, PARENT, Open::Save).is_err());
    assert!(ui.view().inline_title.is_none());
    assert!(ui.needs_exit_confirmation());
    assert_eq!(host.closed, [2]);
}

#[test]
fn queue_pressure_preserves_dirty_sessions_and_never_replays_a_submit() {
    let (_root, mut host, inbox, mut ui) = fixture();
    ui.set_text("待平台确认".into()).unwrap();
    host.busy = Some("draft ");
    assert!(ui
        .open(&mut host, &inbox, PARENT, Open::SubmitConfirmed)
        .is_err());
    assert!(host.closed.is_empty() && host.drafts().is_empty());
    assert!(ui.view().inline_title.is_none() && ui.needs_exit_confirmation());
    host.busy = None;
    ui.open(&mut host, &inbox, PARENT, Open::Save).unwrap();
    assert_eq!(host.drafts()[0]["action"], "save");
    work(&mut ui, 1, "WORK_DRAFT_DIRTY");
    host.busy = Some("resize");
    ui.resize(&mut host);
    assert!(ui.needs_leave_confirmation());
    host.busy = Some("hide");
    ui.follow(&mut host, inbox.item(2));
    assert!(ui.view().inline_title.is_none());
    assert!(ui.open(&mut host, &inbox, PARENT, Open::Inline).is_err());
    assert_eq!(host.opened.len(), 1);
    host.busy = None;
    ui.open(&mut host, &inbox, PARENT, Open::Inline).unwrap();
    assert!(host.closed.is_empty() && ui.needs_exit_confirmation());
    assert_eq!(host.drafts().len(), 1);
    ui.close(&mut host).unwrap();
    assert!(!ui.needs_exit_confirmation());
}

#[test]
fn refuses_to_evict_dirty_sessions_at_capacity() {
    let (_root, mut host, inbox, mut ui) = fixture();
    for i in 1..=8 {
        ui.follow(&mut host, inbox.item(i));
        ui.open(&mut host, &inbox, PARENT, Open::Inline).unwrap();
        work(&mut ui, i as u64, "WORK_DRAFT_DIRTY");
    }
    ui.follow(&mut host, inbox.item(9));
    ui.set_text("不丢弃已有窗口".into()).unwrap();
    assert!(ui.open(&mut host, &inbox, PARENT, Open::Save).is_err());
    assert_eq!(host.opened.len(), 8);
    assert!(host.closed.is_empty());
    ui.close(&mut host).unwrap();
    assert_eq!(host.closed.len(), 8);
}

#[test]
fn blocked_write_prevents_close_and_retry_keeps_the_latest_revision() {
    let (root, mut host, _inbox, mut ui) = fixture();
    let blocked = root.path().join("assignment-drafts");
    fs::write(&blocked, b"temporary synthetic obstruction").unwrap();
    ui.set_text("第一版".into()).unwrap();
    assert!(ui.close(&mut host).is_err());
    assert!(ui.needs_exit_confirmation());
    assert!(status(ui.poll(), "暂时无法保存"));
    ui.set_text("重试保留后一次编辑".into()).unwrap();
    fs::remove_file(&blocked).unwrap();
    ui.flush().unwrap();
    assert_eq!(read(root.path())["text"], "重试保留后一次编辑");
    ui.close(&mut host).unwrap();
}

#[test]
fn blocked_read_does_not_overwrite_mismatched_or_invalid_records() {
    let (root, mut host, inbox, mut ui) = fixture();
    ui.follow(&mut host, None);
    let target = path(root.path());
    for invalid in [
        json!({"work":"another-work","text":"别的作业","files":[]}),
        json!({"work":key(),"text":"不安全路径","files":["../relative.txt"]}),
        json!({"work":key(),"text":"格式错误","files":123}),
    ] {
        write_draft(&target, &invalid.to_string()).unwrap();
        ui.follow(&mut host, inbox.item(1));
        ui.flush().unwrap();
        let editor = ui.view().editor.as_ref().unwrap();
        assert!(editor.loading && !editor.error.is_empty());
        assert!(ui.set_text("不可覆盖".into()).is_err());
        assert_eq!(read(root.path()), invalid);
        ui.follow(&mut host, None);
    }
    ui.follow(&mut host, inbox.item(1));
    ui.flush().unwrap();
    write_draft(
        &target,
        &json!({"work":key(),"text":"可恢复","files":[]}).to_string(),
    )
    .unwrap();
    ui.retry_read().unwrap();
    ui.flush().unwrap();
    assert_eq!(ui.view().editor.as_ref().unwrap().text, "可恢复");
    assert!(ui.needs_exit_confirmation());
}

#[test]
fn shows_both_archive_sources_filters_duplicates_and_discards_only_summary() {
    let (root, mut host, mut inbox, mut ui) = fixture();
    let attachment = root.path().join("测试附件.txt");
    fs::write(&attachment, "synthetic").unwrap();
    ui.set_text("摘要文本".into()).unwrap();
    ui.add_files(std::slice::from_ref(&attachment)).unwrap();
    let editor_path = editor_draft_path(root.path(), &key());
    let store_editor = |text: &str| {
        let content = json!({
            "single":{"revision":"v1","baseline":"fixture","text": text, "files":[attachment], "origin":null},
            "question:2":{"revision":"v2","baseline":"fixture","text":"第二题", "files":[], "origin":null}
        });
        write_protected(
            &editor_path,
            b"EasyDDL.Windows.CourseEditor.v1",
            &content.to_string(),
        )
        .unwrap();
    };
    store_editor("第一题");
    inbox.items[0].submitted = true;
    ui.follow(&mut host, inbox.item(1));
    assert!(ui.view().editor.is_none());
    assert_eq!(ui.view().open_label, "查看提交详情");
    assert!(!ui.view().archive.as_ref().unwrap().expanded);
    ui.toggle_archive().unwrap();
    ui.flush().unwrap();
    let archive = ui.view().archive.as_ref().unwrap();
    assert!(archive.expanded && !archive.loading);
    assert_eq!(archive.answers.len(), 3);
    assert_eq!(archive.answers[0].heading, "事项摘要草稿");
    assert_eq!(
        archive.answers[0].files[0].path,
        attachment.to_string_lossy()
    );
    assert_eq!(archive.answers[1].heading, "答题区草稿 1");
    assert_eq!(archive.answers[2].text, "第二题");

    store_editor("摘要文本");
    ui.toggle_archive().unwrap();
    ui.toggle_archive().unwrap();
    ui.flush().unwrap();
    let archive = ui.view().archive.as_ref().unwrap();
    assert_eq!(archive.answers.len(), 2);
    assert_eq!(archive.answers[0].heading, "答题区草稿 1");
    assert!(ui.open(&mut host, &inbox, PARENT, Open::Save).is_err());
    ui.discard(&mut host, LINK).unwrap();
    ui.flush().unwrap();
    assert!(!path(root.path()).exists());
    assert!(editor_path.exists() && attachment.exists());
    assert!(ui.view().archive.is_none());
    assert!(!ui.needs_exit_confirmation());
}

#[test]
fn malformed_archive_keeps_the_readable_source_and_late_reads_do_not_reopen_it() {
    let (root, mut host, mut inbox, mut ui) = fixture();
    ui.set_text("可用摘要".into()).unwrap();
    ui.flush().unwrap();
    let editor_path = editor_draft_path(root.path(), &key());
    fs::create_dir_all(editor_path.parent().unwrap()).unwrap();
    fs::write(&editor_path, "invalid encrypted data").unwrap();
    inbox.items[0].done = true;
    ui.follow(&mut host, inbox.item(1));
    ui.toggle_archive().unwrap();
    ui.toggle_archive().unwrap();
    ui.flush().unwrap();
    assert!(!ui.view().archive.as_ref().unwrap().expanded);
    ui.toggle_archive().unwrap();
    ui.flush().unwrap();
    let archive = ui.view().archive.as_ref().unwrap();
    assert_eq!(archive.answers[0].text, "可用摘要");
    assert!(archive.message.contains("可重试"));
    ui.toggle_archive().unwrap();
    ui.toggle_archive().unwrap();
    ui.follow(&mut host, inbox.item(2));
    ui.flush().unwrap();
    assert!(ui.view().archive.is_none());
}

#[test]
fn shows_preview_data_and_closes_media_without_touching_local_answers() {
    let (_root, mut host, mut inbox, mut ui) = fixture();
    let attachment = attachments::from_page(
        &json!({
            "attachmentsScanned":true,
            "files":[
                {"name":"说明.pdf","size":"21 KB","embedId":"demo_id_1"},
                {"name":"失效链接.txt","href":"https://example.invalid/secret"}
            ],
            "images":[{"image":"https://pu.ananas.chaoxing.com/test.png","caption":"图片说明"}]
        }),
        "",
    );
    inbox.items[0].work = Some(Work {
        overview: "练习 1\n满分: 100\n请简述方法。".into(),
        prompts: "1. （简答题）写下步骤。".into(),
        attachments: attachment,
        deadline: None,
    });
    ui.follow(&mut host, inbox.item(1));
    ui.set_text("保留".into()).unwrap();
    let view = ui.view();
    assert_eq!(view.overview, "请简述方法。");
    assert_eq!(view.prompts, "1. 写下步骤。");
    assert!(!view.needs_content && !view.missing_content);
    assert_eq!(view.files[0].metadata, "PDF · 21 KB");
    assert!(view.files[0].previewable && view.files[0].downloadable);
    assert!(!view.files[1].previewable && !view.files[1].downloadable);
    assert_eq!(view.images[0].label(), "图片说明");
    assert!(ui.preview_file(&mut host, 1, PARENT).is_err());
    ui.preview_file(&mut host, 0, PARENT).unwrap();
    assert!(ui.view().is_preview);
    assert_eq!(ui.view().inline_title.as_deref(), Some("说明.pdf"));
    assert!(host.previews[0].0.contains("objectId=demo_id_1"));
    ui.preview_image(&mut host, 0, PARENT).unwrap();
    assert_eq!(host.closed, [1]);
    ui.on_course(&Event::Closed(1));
    assert!(ui.view().is_preview);
    ui.follow(&mut host, inbox.item(2));
    assert_eq!(host.closed, [1, 2]);
    assert!(!ui.view().is_preview && ui.view().inline_title.is_none());
    assert!(ui.needs_exit_confirmation());
    assert!(!ui.needs_leave_confirmation());
    ui.close(&mut host).unwrap();
}
