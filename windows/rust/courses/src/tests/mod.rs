use super::*;
use serde_json::{json, Value};
use std::{
    fs,
    path::PathBuf,
    thread,
    time::{Duration, Instant},
};
use tempfile::TempDir;

mod cli;

const UCAS: Provider = Provider::Ucas;
const NOW: i64 = 1_797_120_000_000;
const LINK: &str = "https://mooc.mooc.ucas.edu.cn/work/view?courseId=543&clazzId=7&workId=102";
const PAGE: &str = "https://mooc.mooc.ucas.edu.cn/work/list?courseId=543&clazzId=7";
const COURSE: &str = "量子力学";
const TARGET: &str = "543/7";

fn inbox() -> Inbox {
    let mut inbox = Inbox::default();
    inbox.set("rule.sources", "CHAOXING");
    inbox.set("rule.kinds", "HOMEWORK");
    assert!(easyddl_rules::Rule::from_inbox(&inbox).course_homework("UCAS"));
    inbox
}

fn page() -> Value {
    json!({
        "course":COURSE,"page":PAGE,"inspected":1,"capturedAt":NOW,
        "rows":[{"url":LINK,"title":"第三次作业","status":"未提交","deadline":"2027-01-16 20:10"}],
        "closedRows":[], "completed":[], "explicitCompleted":[], "pendingConflicts":[]
    })
}

fn scratch() -> TempDir {
    tempfile::Builder::new()
        .prefix("fixture-")
        .tempdir()
        .unwrap()
}

fn run_to_end(client: &mut Courses, inbox: &mut Inbox, now: i64) -> Vec<Event> {
    let mut events = vec![];
    let start = Instant::now();
    while client.busy() {
        assert!(
            start.elapsed() < Duration::from_secs(35),
            "client did not terminate {events:?}"
        );
        let batch = client.poll(inbox, now, |db, inputs| {
            easyddl_ingest::capture(db, inputs, now).map(|_| ())
        });
        if batch.contains(&Event::Changed) {
            client.saved(inbox, true).unwrap();
        }
        events.extend(batch);
        if client.busy() {
            thread::sleep(Duration::from_millis(10));
        }
    }
    events
}

#[test]
fn complete_list_preserves_class_and_title() {
    let scan = scan::scan(
        &[page()],
        scan::Options {
            catalog_class: TARGET,
            ..scan::Options::complete(UCAS)
        },
        NOW,
    );
    assert!(!scan.partial);
    assert!(scan.class_read.unwrap().exact);
    assert_eq!(scan.inputs.len(), 1);
    let work = &scan.inputs[0];
    assert_eq!(work.evidence.link, LINK);
    assert_eq!(work.extra["course.target"], TARGET);
    let mut db = inbox();
    easyddl_ingest::capture(&mut db, scan.inputs, NOW).unwrap();
    assert_eq!(db.items.len(), 1);
    assert_eq!(db.items[0].link, LINK);
    assert_eq!(db.items[0].kind, "HOMEWORK");
    assert!(!db.items[0].submitted);
}
