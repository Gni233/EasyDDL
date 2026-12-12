use super::*;
use tempfile::tempdir;

const FIRST: &str = "fixture|workid=1";
const SECOND: &str = "fixture|workid=2";

#[test]
fn debounce_saves_all_changed_forms_even_after_navigation() {
    let root = tempdir().unwrap();
    let mut drafts = Drafts::new(root.path());
    drafts.follow(Some(FIRST), true);
    drafts.set_text("先写".into()).unwrap();
    drafts.set_text("后写".into()).unwrap();
    drafts.follow(Some(SECOND), true);
    drafts.set_text("另一项作业".into()).unwrap();
    drafts.follow(None, false);
    let due = drafts.autosave.unwrap();
    drafts.poll(due - Duration::from_millis(1));
    assert!(drafts.worker.is_none());
    assert!(!drafts.store.exists(FIRST));
    assert!(!drafts.can_standby());
    drafts.poll(due);
    assert_eq!(drafts.worker.as_ref().unwrap().outstanding, 2);
    drafts.drain(true).unwrap();
    assert_eq!(drafts.store.read(FIRST).unwrap().text, "后写");
    assert_eq!(drafts.store.read(SECOND).unwrap().text, "另一项作业");
    assert!(drafts.unconfirmed());
    assert!(!drafts.selected_dirty());
}

#[test]
fn a_stale_completion_cannot_mark_a_newer_edit_saved_or_clear_it() {
    let root = tempdir().unwrap();
    let mut drafts = Drafts::new(root.path());
    drafts.follow(Some(FIRST), true);
    drafts.set_text("一".into()).unwrap();
    drafts.dispatch(FIRST).unwrap();
    drafts.set_text("二".into()).unwrap();
    drafts.drain(true).unwrap();
    assert!(drafts.forms[FIRST].progress == Progress::Pending);
    assert_eq!(drafts.store.read(FIRST).unwrap().text, "一");
    let editor = drafts.forms[FIRST].editor.clone();
    drafts
        .confirm(FIRST, editor.revision, Draft::from(&editor))
        .unwrap();
    drafts.set_text("三".into()).unwrap();
    drafts.flush().unwrap();
    assert_eq!(drafts.store.read(FIRST).unwrap().text, "三");
    assert_eq!(drafts.forms[FIRST].editor.text, "三");
    assert!(drafts.selected_dirty());
}

#[test]
fn discarded_generation_cannot_erase_or_restore_a_reopened_form() {
    let root = tempdir().unwrap();
    let mut drafts = Drafts::new(root.path());
    drafts.follow(Some(FIRST), true);
    drafts.set_text("已删除".into()).unwrap();
    drafts.dispatch(FIRST).unwrap();
    drafts.discard(FIRST).unwrap();
    drafts.follow(Some(FIRST), true);
    drafts.set_text("重新打开".into()).unwrap();
    drafts.flush().unwrap();
    assert_eq!(drafts.store.read(FIRST).unwrap().text, "重新打开");
    assert_eq!(drafts.forms[FIRST].editor.text, "重新打开");
    drafts.discard(FIRST).unwrap();
    drafts.flush().unwrap();
    assert!(!drafts.store.exists(FIRST));
    assert!(drafts.can_standby());
}

#[test]
fn late_ack_after_status_change_removes_stale_archive_without_losing_other_work() {
    let root = tempdir().unwrap();
    let mut drafts = Drafts::new(root.path());
    drafts.follow(Some(SECOND), true);
    drafts.set_text("其他".into()).unwrap();
    drafts.follow(Some(FIRST), true);
    drafts.set_text("已确认".into()).unwrap();
    let editor = drafts.forms[FIRST].editor.clone();
    drafts.follow(Some(FIRST), false);
    drafts.toggle_archive().unwrap();
    drafts
        .confirm(FIRST, editor.revision, Draft::from(&editor))
        .unwrap();
    drafts.flush().unwrap();
    assert!(drafts.archive.is_none());
    assert!(drafts.unconfirmed());
    assert_eq!(drafts.store.read(SECOND).unwrap().text, "其他");
    assert!(!drafts.store.exists(FIRST));
}
