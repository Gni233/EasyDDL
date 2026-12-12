//! All data in these tests is synthetic. No provider page is opened.
use std::{fs, path::PathBuf, rc::Rc};

use base64::{engine::general_purpose::STANDARD, Engine};
use easyddl_osbridge::{read_protected_text, write_protected};
use indexmap::IndexMap;
use serde_json::{json, Value};

use crate::{
    editor::{Action, Editor},
    protocol::{
        evidence, valid_attempt, NativeDraft, ACTION_UNAVAILABLE, ATTACHMENT_UNAVAILABLE, CLEAN,
        CONFIRMED, SAVE_FAILED, UNAVAILABLE,
    },
    scripts::Document,
    session::Session,
    store::{summary_stamp, token, Edit, Edits, Revisions, Store},
    submission::Attempt,
    *,
};

const KEY: &str = "mooc.ucas.edu.cn|classid=4&courseid=3&workid=123";
const PAGE: &str = "https://mooc.ucas.edu.cn/work/detail?courseId=3&classId=4&workId=123";
const LANDING: &str = "https://mooc.ucas.edu.cn/work/list?courseId=3&classId=4";
const SUMMARY: &str = "00000000-bbbb-4444-aaaa-000000000001";
const ATTEMPT: &str = "11111111bbbb4444aaaa111111111111";
const ENTROPY: &[u8] = b"EasyDDL.Windows.CourseEditor.v1";

struct Fixture {
    root: PathBuf,
    path: PathBuf,
    store: Store,
}

impl Fixture {
    fn new() -> Self {
        let root = std::env::temp_dir().join(format!("easyddl-editor-{}", token().unwrap()));
        fs::create_dir(&root).unwrap();
        let path = editor_draft_path(&root, KEY);
        let store = Store::new(&root, KEY);
        Self { root, path, store }
    }

    fn editor(&self) -> Editor {
        Editor::new(self.store.clone()).unwrap()
    }

    fn session(&self) -> Session {
        let mut session = Session::new(String::new());
        session.navigate(101);
        session.draft = Some(document());
        session.editor = Some(self.editor());
        session
    }

    fn attachment(&self) -> PathBuf {
        self.root.join("合成测试附件.txt")
    }

    fn read(&self) -> Vec<EditorDraft> {
        read_editor_drafts(&self.root, KEY).unwrap()
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.path);
        let _ = fs::remove_file(self.attachment());
        let _ = fs::remove_dir(self.root.join("assignment-editor-drafts"));
        let _ = fs::remove_dir(&self.root);
    }
}

fn document() -> Document {
    Document {
        navigation: 101,
        address: PAGE.into(),
        token: "bound".into(),
    }
}

fn native_draft(payload: &Value) -> Option<NativeDraft> {
    NativeDraft::decode(&STANDARD.encode(payload.to_string()))
}

fn summary(action: &str) -> NativeDraft {
    native_draft(&json!({"id": SUMMARY, "text": "本地合成草稿", "files": [], "action": action}))
        .unwrap()
}

fn answer(text: &str) -> Value {
    json!({"edit":"single", "baseline":"", "text":text, "refs":[], "count":0})
}

fn receive(session: &mut Session, value: &Value) -> Option<Action> {
    session.receive(PAGE, &format!("bound:editor:{value}"), &[])
}

fn edit(revision: &str) -> Edit {
    Edit {
        revision: revision.into(),
        baseline: "".into(),
        text: format!("合成答案 {revision}"),
        files: vec![],
        origin: None,
    }
}

#[test]
fn cli_validates_the_route_before_touching_a_profile() {
    assert_eq!(run(&[]), None);
    assert_eq!(run(&["assignment-content".into()]), None);
    for command in ["assignment", "assignment-inline", "editor-drafts-read"] {
        assert_eq!(run(&[command.into()]), Some(2));
    }
    assert!(matches_key(PAGE, KEY));
    assert!(matches_key(&format!("{PAGE}&cpi=99&workId=123"), KEY));
    assert!(matches_key(PAGE, &KEY.replace("classid", "clazzid")));
    assert!(!matches_key(PAGE, &KEY.replace("workid=123", "workid=124")));
    assert!(!matches_key(&PAGE.replace("classId=4", "classId=5"), KEY));
    assert!(!matches_key(&PAGE.replace("https", "http"), KEY));
    assert!(!matches_key(&format!("{PAGE}&workId=124"), KEY));
    assert!(!matches_key(
        &PAGE.replace("mooc.ucas.edu.cn", "invalid.example"),
        ""
    ));
    assert!(valid_attachment("id-A_B01"));
    assert!(valid_attachment(""));
    for value in ["short", "';click()", "abcd1234\n", &"a".repeat(97)] {
        assert!(!valid_attachment(value));
    }
}

#[test]
fn draft_protocol_checks_ids_paths_and_explicit_actions() {
    for invalid in ["", "%%", "eyJhIjoxfQ=="] {
        assert!(NativeDraft::decode(invalid).is_none());
    }
    for id in [ATTEMPT, "foo", &format!("{SUMMARY}\tWORK_ERROR")] {
        assert!(native_draft(&json!({"id":id, "text":"x", "files":[]})).is_none());
    }
    assert!(
        native_draft(&json!({"id":SUMMARY, "text":"", "files":[], "action":"submit"})).is_none()
    );
    for path in [
        "sample.txt",
        "\\relative",
        "C:\\",
        "C:drive-relative.txt",
        "C:\\mal\0formed",
    ] {
        assert!(native_draft(&json!({"id":SUMMARY, "text":"", "files":[path]})).is_none());
    }
    assert!(native_draft(&json!({"id":SUMMARY, "text":"x", "files":[r"C:\x.txt"]})).is_some());
    for action in ["", "submit ", "submit\n", "Save", "transfer"] {
        assert_eq!(summary(action).requested_action(), None);
    }
    for action in ["save", "submit"] {
        assert_eq!(summary(action).requested_action(), Some(action));
    }
    assert!(valid_attempt(ATTEMPT));
    assert!(!valid_attempt(SUMMARY));
    assert!(!valid_attempt(&ATTEMPT.to_uppercase()));
    assert!(evidence("test", &json!({"data": "汉".repeat(124_000)})).is_none());
}

#[test]
fn legacy_hash_and_javascript_serializer_escaping_are_preserved() {
    // The expected hashes were computed with the original Windows .NET code.
    assert_eq!(
        editor_draft_path(Path::new("root"), KEY),
        Path::new("root")
            .join("assignment-editor-drafts")
            .join("dZx5PMfGEyoF6fgYdhZsV5a55-p9WBZ1o1-KEh61jvI.dpapi")
    );
    let text: String = (0..=40)
        .chain([47, 60, 62, 92, 133, 8232, 8233, 37320])
        .map(|n| char::from_u32(n).unwrap())
        .collect();
    assert_eq!(
        summary_stamp(&text, &[r"C:\Folder\file.txt".into()]),
        "3aLo9EalNEEwkG7_zjUSeGAgvDDEcfppaDVBfZE3UaY"
    );
    assert!(valid_attempt(&token().unwrap()));
}

#[test]
fn protected_legacy_files_roundtrip_without_leaking_internal_fields() {
    let f = Fixture::new();
    assert_eq!(f.read(), Vec::<EditorDraft>::new());
    let legacy = json!({
        "question:q2/answer": {"revision":"two","baseline":"B","text":"local test 2","files":[r"C:\file.txt"],"origin":null},
        "question:q1/answer": {"revision":"one","baseline":"","text":"local test 1","files":[]}
    });
    write_protected(&f.path, ENTROPY, &legacy.to_string()).unwrap();
    let answers = f.read();
    assert_eq!(
        serde_json::to_value(&answers).unwrap(),
        json!([
            {"text":"local test 2","files":[r"C:\file.txt"]},{"text":"local test 1","files":[]}
        ])
    );
    assert!(read_protected_text(&f.path, b"EasyDDL.Windows.AssignmentDraft.v1").is_err());
    assert!(!String::from_utf8_lossy(&fs::read(&f.path).unwrap()).contains("local test 2"));
    assert!(read_editor_drafts(&f.root, "other").unwrap().is_empty());
    let offer = f.editor().offer();
    assert!(valid_attempt(offer[0]["id"].as_str().unwrap()));
    assert!(!offer.to_string().contains("file.txt"));
}

#[test]
fn malformed_encrypted_drafts_are_never_overwritten_as_empty() {
    let f = Fixture::new();
    for broken in [
        "null",
        "[]",
        r#"{"single":{"text":"synthetic"}}"#,
        r#"{"single":{"text":"x","baseline":"b","files":["relative"],"revision":"r"}}"#,
    ] {
        write_protected(&f.path, ENTROPY, broken).unwrap();
        assert!(f.store.read().is_err());
        let pending = IndexMap::from([("single".into(), Some(edit("new")))]);
        assert!(f.store.replace(&Edits::new(), &pending).is_err());
        assert_eq!(read_protected_text(&f.path, ENTROPY).unwrap(), broken);
    }
}

#[test]
fn concurrent_windows_merge_only_non_conflicting_slots_and_retire_exact_versions() {
    let f = Fixture::new();
    let first = IndexMap::from([("field:a".into(), Some(edit("answer-a")))]);
    let empty = Edits::new();
    f.store.replace(&empty, &first).unwrap();
    let second = IndexMap::from([
        ("field:a".into(), Some(edit("stale-a"))),
        ("field:b".into(), Some(edit("answer-b"))),
    ]);
    let applied = f.store.replace(&empty, &second).unwrap();
    assert_eq!(applied.len(), 1);
    assert!(applied.contains("field:b"));
    let stored = f.store.read().unwrap();
    assert_eq!(stored["field:a"].revision, "answer-a");
    assert_eq!(stored["field:b"].revision, "answer-b");
    let revisions = Revisions::from([
        ("field:a".into(), "stale-a".into()),
        ("field:b".into(), "answer-b".into()),
    ]);
    let retired = f.store.retire(&revisions).unwrap();
    assert_eq!(retired.len(), 1);
    assert!(retired.contains("field:b"));
    assert!(f.store.read().unwrap().contains_key("field:a"));
    f.store
        .retire(&Revisions::from([("field:a".into(), "answer-a".into())]))
        .unwrap();
    assert!(!f.path.exists());
}

#[test]
fn messages_must_match_document_navigation_and_random_token() {
    let f = Fixture::new();
    let mut s = f.session();
    let message = format!("bound:editor:{}", answer("private synthetic draft"));
    s.receive(LANDING, &message, &[]);
    s.receive(PAGE, &message.replace("bound:", "guessed:"), &[]);
    s.receive(PAGE, "bound:editor:not-json", &[]);
    s.receive(PAGE, "bound:dirty:other", &[]);
    assert!(!s.dirty);
    s.flush();
    assert!(!f.path.exists());
    s.receive(PAGE, "bound:dirty", &[]);
    assert!(s.dirty);
    s.receive(PAGE, &message, &[]);
    assert!(!f.path.exists()); // debounced write
    s.navigate(102);
    assert_eq!(f.read()[0].text, "private synthetic draft");
    assert!(s.reports().contains(&"WORK_EDITOR_BACKED_UP".to_owned()));
    s.receive(PAGE, "bound:clean", &[]);
    s.receive(PAGE, &message.replace("private", "wrong"), &[]);
    s.flush();
    assert!(s.dirty);
    assert_eq!(f.read()[0].text, "private synthetic draft");
}

#[test]
fn editor_guards_outstanding_offers_and_uses_only_real_file_objects() {
    let f = Fixture::new();
    let mut s = f.session();
    let mut files = answer("synthetic");
    files["count"] = json!(2);
    let payload = format!("bound:editor:{files}");
    let file = f.attachment();
    fs::write(&file, "synthetic file").unwrap();
    s.receive(PAGE, &payload, std::slice::from_ref(&file));
    s.flush();
    assert!(!f.path.exists());
    assert_eq!(s.reports(), [ATTACHMENT_UNAVAILABLE]);
    s.receive(PAGE, &payload, &[file.clone(), file.clone()]);
    s.flush();
    assert_eq!(f.read()[0].files.len(), 1);
    let mut restored = f.editor();
    let offer = restored.offer();
    restored.receive(&answer("must not overwrite").to_string(), &[], PAGE);
    restored.flush();
    assert_eq!(f.read()[0].text, "synthetic");
    assert!(!restored.backed_up());
    let request = json!({"restore":offer[0]["id"]}).to_string();
    let Some(Action::Restore(restore)) = restored.receive(&request, &[], PAGE) else {
        panic!()
    };
    assert_eq!(restore.files, [file.to_str().unwrap()]);
    assert_eq!(restore.payload["count"], 1);
    assert!(!restore.payload.to_string().contains(file.to_str().unwrap()));
    restored.restored(&restore, true);
    assert!(restored.backed_up());
    assert!(restored.receive(&request, &[], PAGE).is_none());
}

#[test]
fn missing_attachments_have_opaque_references_bound_to_one_slot() {
    let f = Fixture::new();
    let mut original = edit("revision");
    original
        .files
        .push(f.attachment().to_str().unwrap().to_owned());
    f.store
        .replace(
            &Edits::new(),
            &IndexMap::from([("single".into(), Some(original))]),
        )
        .unwrap();
    let mut editor = f.editor();
    let request = json!({"restore":editor.offer()[0]["id"]}).to_string();
    let Some(Action::Restore(r)) = editor.receive(&request, &[], PAGE) else {
        panic!()
    };
    assert!(r.files.is_empty());
    assert_eq!(r.payload["missing"][0][1], "合成测试附件.txt");
    let reference = r.payload["missing"][0][0].as_str().unwrap();
    assert!(valid_attempt(reference));
    editor.restored(&r, true);
    let mut attempts = answer("changed");
    attempts["edit"] = json!("field:other");
    attempts["refs"] = json!([reference]);
    editor.receive(&attempts.to_string(), &[], PAGE);
    editor.flush();
    assert_eq!(f.read().len(), 1);
    assert!(editor
        .reports()
        .contains(&ATTACHMENT_UNAVAILABLE.to_owned()));
    attempts["edit"] = json!("single");
    editor.receive(&attempts.to_string(), &[], PAGE);
    editor.flush();
    assert_eq!(f.read()[0].text, "changed");
    assert_eq!(f.read()[0].files, [f.attachment().to_str().unwrap()]);
}

#[test]
fn native_transfer_rejects_overlap_and_receipts_cannot_confirm_twice() {
    let f = Fixture::new();
    let mut s = f.session();
    s.queue(summary("save"));
    let draft = s.take_pending(&document()).unwrap();
    assert_eq!(draft.requested_action(), Some("save"));
    s.queue(summary("submit"));
    assert!(s.take_pending(&document()).is_none());
    s.receive(PAGE, "bound:confirmed:other", &[]);
    assert!(s.transferring(SUMMARY));
    s.receive(PAGE, &format!("bound:confirmed:{SUMMARY}"), &[]);
    s.receive(PAGE, &format!("bound:confirmed:{SUMMARY}"), &[]);
    assert_eq!(s.reports(), [format!("{CONFIRMED}\t{SUMMARY}")]);
    s.queue(summary(""));
    s.take_pending(&document()).unwrap();
    s.navigate(102);
    assert_eq!(s.reports(), [format!("{UNAVAILABLE}\t{SUMMARY}")]);
}

#[test]
fn recovered_matching_summary_requires_explicit_course_acknowledgement() {
    let f = Fixture::new();
    let mut s = f.session();
    s.queue(summary(""));
    let draft = s.take_pending(&document()).unwrap();
    let mut value = answer(&draft.text);
    value["summary"] = json!(SUMMARY);
    receive(&mut s, &value);
    s.flush();
    assert!(!s.reports().iter().any(|m| m.starts_with(CONFIRMED)));
    let mut reopened = f.session();
    reopened.queue(summary("submit"));
    assert!(reopened.take_pending(&document()).is_none());
    assert_eq!(
        reopened.reports(),
        [format!("{ACTION_UNAVAILABLE}\t{SUMMARY}")]
    );
    let id = reopened.editor.as_ref().unwrap().offer()[0]["id"].clone();
    let Some(Action::Restore(r)) = receive(&mut reopened, &json!({"restore":id})) else {
        panic!()
    };
    reopened.editor.as_mut().unwrap().restored(&r, true);
    value["baseline"] = json!(&draft.text);
    value["acknowledged"] = json!(true);
    value["summary"] = json!("");
    receive(&mut reopened, &value);
    assert!(!f.path.exists());
    assert!(reopened
        .reports()
        .contains(&format!("{CONFIRMED}\t{SUMMARY}")));
}

fn checkpoint(s: &mut Session) -> Rc<Attempt> {
    s.queue(summary("submit"));
    let draft = s.take_pending(&document()).unwrap();
    s.receive(PAGE, "bound:dirty", &[]);
    let mut value = answer(&draft.text);
    value["summary"] = json!(SUMMARY);
    value["checkpoint"] = json!(ATTEMPT);
    receive(s, &value);
    let Some(Action::Prepared {
        attempt: Some(attempt),
        ..
    }) = receive(
        s,
        &json!({
            "prepareSubmit":ATTEMPT, "slots":["single"], "before":{"page":PAGE,"status":"待提交"}
        }),
    )
    else {
        panic!()
    };
    let reports = s.reports();
    assert!(reports.contains(&attempt.started_event()));
    assert_eq!(attempt.sent_at.to_string().len(), 13);
    assert_eq!(attempt.summary.as_ref().unwrap().1, SUMMARY);
    attempt
}

#[test]
fn preparation_requires_every_exact_checkpoint_and_no_concurrent_writers() {
    let f = Fixture::new();
    let mut s = f.session();
    let mut value = answer("sample");
    value["checkpoint"] = json!(ATTEMPT);
    receive(&mut s, &value);
    for slots in [
        json!([]),
        json!(["single", "single"]),
        json!(["single", "field:b"]),
    ] {
        assert!(matches!(
            receive(&mut s, &json!({"prepareSubmit":ATTEMPT, "slots":slots})),
            Some(Action::Prepared { attempt: None, .. })
        ));
    }
    let mut other = f.session();
    let installed = f.store.read().unwrap();
    f.store
        .replace(
            &installed,
            &IndexMap::from([("single".into(), Some(edit("external")))]),
        )
        .unwrap();
    receive(&mut s, &value);
    assert!(matches!(
        receive(
            &mut s,
            &json!({"prepareSubmit":ATTEMPT, "slots":["single"]})
        ),
        Some(Action::Prepared { attempt: None, .. })
    ));
    assert!(s.reports().contains(&SAVE_FAILED.to_owned()));
    other.flush();
    assert_eq!(f.read()[0].text, "合成答案 external");
}

#[test]
fn cancellation_or_a_later_edit_revokes_the_departing_submission() {
    for cancel in [false, true] {
        let f = Fixture::new();
        let mut s = f.session();
        let attempt = checkpoint(&mut s);
        if cancel {
            receive(&mut s, &json!({"cancelSubmit":ATTEMPT}));
        } else {
            receive(&mut s, &answer("changed after click"));
        }
        assert!(!s.editor.as_ref().unwrap().prepared(&attempt));
        s.navigate(102);
        assert!(s.returned.is_none());
        assert!(s.dirty);
        assert!(f.path.exists());
    }
}

#[test]
fn going_back_requires_fresh_evidence_then_parent_confirmation() {
    let f = Fixture::new();
    let mut s = f.session();
    let attempt = checkpoint(&mut s);
    let store = Some(&f.store);
    s.submission_command("recorded-submission wrong", store);
    assert!(!attempt.recorded.get());
    s.submission_command(&format!("recorded-submission {ATTEMPT}"), store);
    assert!(attempt.recorded.get());
    s.navigate(102);
    s.navigate(102);
    let returned = s.returned.as_ref().unwrap().clone();
    let confirm = format!("confirm-submission {ATTEMPT}");
    s.submission_command(&confirm, store);
    assert!(f.path.exists());
    assert!(returned.offer(101, LANDING, "list", &json!({})).is_none());
    let packet = returned
        .offer(102, LANDING, "list", &json!({"page":LANDING}))
        .unwrap();
    let (event, encoded) = packet.split_once('\t').unwrap();
    assert_eq!(event, "WORK_SUBMISSION_EVIDENCE");
    let raw: Value = serde_json::from_slice(&STANDARD.decode(encoded).unwrap()).unwrap();
    assert_eq!(raw["id"], ATTEMPT);
    assert_eq!(raw["document"], PAGE);
    assert_eq!(raw["sentAt"], attempt.sent_at);
    assert_eq!(raw["before"]["status"], "待提交");
    assert_eq!(raw["proof"]["page"], LANDING);
    s.submission_command("confirm-submission wrong", store);
    assert!(s.dirty && f.path.exists());
    s.submission_command(&format!("continue-submission {ATTEMPT}"), store);
    assert!(returned.wants_more());
    assert!(returned.offer(102, PAGE, "pages", &json!({})).is_none());
    assert!(returned
        .offer(102, LANDING, "pages", &json!({"pages":[{},{}]}))
        .is_some());
    s.submission_command(&confirm, store);
    assert_eq!(
        s.reports(),
        [format!("{CONFIRMED}\t{SUMMARY}"), CLEAN.to_string()]
    );
    assert!(returned.confirmed());
    assert!(!s.dirty);
    assert!(!f.path.exists());
    s.submission_command(&confirm, store);
    assert!(s.reports().is_empty());
}

#[test]
fn older_proof_never_removes_edits_from_another_window_or_later_navigation() {
    for changed_page in [true, false] {
        let f = Fixture::new();
        let mut s = f.session();
        checkpoint(&mut s);
        s.navigate(102);
        let returned = s.returned.as_ref().unwrap().clone();
        returned
            .offer(102, PAGE, "detail", &json!({"receipt":{}}))
            .unwrap();
        if changed_page {
            s.navigate(103);
        } else {
            let loaded = f.store.read().unwrap();
            f.store
                .replace(
                    &loaded,
                    &IndexMap::from([("single".into(), Some(edit("newer")))]),
                )
                .unwrap();
        }
        s.submission_command(&format!("confirm-submission {ATTEMPT}"), Some(&f.store));
        assert!(s.dirty && f.path.exists());
        assert_eq!(s.reports(), [format!("{UNAVAILABLE}\t{SUMMARY}")]);
    }
}

#[test]
fn detail_packets_are_utf8_and_unchanged_probes_do_not_repeat() {
    let mut s = Session::new(String::new());
    let text = json!({"prompts":"合成题目"}).to_string();
    s.publish(text.clone());
    s.publish(text.clone());
    assert_eq!(
        s.reports(),
        [format!("WORK_DETAIL\t{}", STANDARD.encode(text))]
    );
}

#[test]
fn autosave_coalesces_edits_and_only_reports_actual_backup_transitions() {
    use std::time::{Duration, Instant};
    let f = Fixture::new();
    let mut editor = f.editor();
    let before = Instant::now();
    assert!(matches!(
        editor.receive(&answer("first").to_string(), &[], PAGE),
        Some(Action::ScheduleWrite)
    ));
    assert!(editor
        .receive(&answer("second").to_string(), &[], PAGE)
        .is_none());
    editor.tick(before);
    assert!(!f.path.exists());
    assert!(editor.reports().is_empty());
    let after = Instant::now() + Duration::from_millis(300);
    editor.tick(after);
    editor.tick(after);
    assert_eq!(f.read()[0].text, "second");
    assert_eq!(editor.reports(), ["WORK_EDITOR_BACKED_UP"]);
    assert!(matches!(
        editor.receive(&answer("next").to_string(), &[], PAGE),
        Some(Action::ScheduleWrite)
    ));
    assert_eq!(editor.reports(), ["WORK_EDITOR_UNSAVED"]);
    editor.flush();
    assert_eq!(editor.reports(), ["WORK_EDITOR_BACKED_UP"]);
}

#[test]
fn direct_login_return_does_not_swallow_a_later_submission_receipt() {
    let mut direct = Session::new(String::new());
    assert!(!direct.resume_after_login(false));
    direct.signed_in_again = true;
    assert!(!direct.resume_after_login(true));
    assert!(!direct.resume_after_login(false));
    let mut portal = Session::new(String::new());
    portal.signed_in_again = true;
    assert!(portal.resume_after_login(false));
    assert!(!portal.resume_after_login(false));
}
