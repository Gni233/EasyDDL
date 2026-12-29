//! Replay .173 observations in memory. The cases contain only synthetic
//! notices and inert platform identifiers. A receipt is a simulated read.
use super::{
    common::{now, rows, text, Checks},
    view,
};
use easyddl_actions::{self as actions, CourseReceipt, ItemRef, StatusEdit};
use easyddl_dates as dates;
use easyddl_domain::{Inbox, Input};
use easyddl_reminders::{self as reminders, AgendaReminder, Progress};
use serde_json::{json, Value};

const MINUTE: i64 = 60_000;

fn number(value: &Value) -> i64 {
    value.as_i64().expect("integer in .173 fixture")
}

fn capture(inbox: &mut Inbox, inputs: &Value, at: i64) -> Result<Value, String> {
    let mut inputs: Vec<Input> =
        serde_json::from_value(inputs.clone()).expect("synthetic originals");
    // Received time is an offset from the scenario start. It is also part
    // of both legacy and current chat delivery identities.
    for input in &mut inputs {
        let e = &mut input.evidence;
        e.time += now();
        e.key = e.key.replace("@time", &e.time.to_string());
    }
    let batch = easyddl_ingest::capture(inbox, inputs, at)?;
    let mut deliveries = Vec::new();
    for delivery in batch.deliveries {
        let mut targets = Vec::new();
        for (id, key) in delivery.refs {
            let reference = ItemRef { id, key };
            let target = actions::remembered_item(inbox, &reference)
                .ok_or_else(|| format!("delivery {id} no longer resolves to its original"))?;
            targets.push(target.id);
        }
        deliveries.push(json!([
            delivery.id,
            delivery.added,
            delivery.changed,
            targets
        ]));
    }
    Ok(Value::Array(deliveries))
}

fn scenario(script: &Value, checks: &mut Checks) -> Result<(), String> {
    let name = text(&script[0]);
    let mut inbox = Inbox::default();
    let mut progress = Progress::default();
    let mut at = now();
    let mut statuses = Vec::new();
    let mut alerts = Vec::new();
    for (index, step) in script.as_array().unwrap().iter().enumerate().skip(1) {
        let op = text(&step[0]);
        let context = format!("{name} step {index} {op}");
        let id = || number(&step[1]);
        match op {
            "clock" => at = now() + id() * MINUTE,
            "rules" => {
                let rules = easyddl_rules::ItemRules::stored(&step[1].to_string())?;
                rules.write(&mut inbox)?;
            }
            "bind" => inbox.set("application.bindings", step[1].to_string()),
            "capture" => checks.check(&context, &step[2], capture(&mut inbox, &step[1], at)?),
            "identity" => checks.check(
                &context,
                &step[2],
                json!(inbox.item(id()).map(|item| &item.identity)),
            ),
            "receipt" => {
                let receipt =
                    CourseReceipt::new(text(&step[2]), now() + number(&step[3]) * MINUTE, None);
                let before = inbox.clone();
                actions::apply_course_receipt(&mut inbox, id(), &receipt, at)?;
                // The native actor performs this receipt reset at the same commit boundary.
                reminders::reset_reopened_receipts(&before, &inbox, &mut progress);
            }
            "review" => {
                actions::review_updates(&mut inbox, id());
            }
            "done" => {
                actions::set_done(&mut inbox, id(), step[2].as_bool().unwrap(), at)?;
            }
            "delete" => {
                let old = actions::item_ref(&inbox, id()).expect("delete target");
                assert!(actions::delete(&mut inbox, id(), at));
                assert!(actions::remembered_item(&inbox, &old).is_none());
            }
            "correct" => {
                let edit = dates::parse_edit(text(&step[2]), at)?;
                let target = inbox
                    .item(id())
                    .and_then(|item| dates::deadline_target(&inbox, item))
                    .ok_or_else(|| format!("{context} missing deadline target"))?;
                assert!(
                    dates::apply_deadline(&mut inbox, &target, edit, at)?,
                    "{context}"
                );
            }
            "lead" => {
                let minutes = step[2].as_i64().map(|m| i32::try_from(m).unwrap());
                let target = inbox
                    .item(id())
                    .and_then(|item| reminders::reminder_target(&inbox, item, at))
                    .ok_or_else(|| format!("{context} missing reminder target"))?;
                let edit = AgendaReminder::new(minutes, None)?;
                assert!(
                    reminders::apply_reminder(&mut inbox, &[target], &edit, at)?,
                    "{context}"
                );
            }
            "preview" => {
                statuses.clear();
                alerts.clear();
                for item_id in step[1].as_array().unwrap().iter().map(number) {
                    statuses.push(
                        actions::status_target(&inbox, item_id)
                            .ok_or_else(|| format!("{context} status {item_id}"))?,
                    );
                    alerts.push(
                        inbox
                            .item(item_id)
                            .and_then(|item| reminders::reminder_target(&inbox, item, at))
                            .ok_or_else(|| format!("{context} reminder {item_id}"))?,
                    );
                }
            }
            "confirm" => {
                let before = inbox.clone();
                let set = reminders::apply_reminder(
                    &mut inbox,
                    &alerts,
                    &AgendaReminder::new(Some(90), None)?,
                    at,
                )?;
                let marked = actions::apply_status(
                    &mut inbox,
                    &statuses,
                    &StatusEdit {
                        done: true,
                        kind: None,
                    },
                    at,
                )?;
                checks.check(&context, &json!([step[1], step[2]]), json!([set, marked]));
                if !set && !marked {
                    assert_eq!(before, inbox, "{context} partial edit after stale preview");
                }
            }
            "offer" => {
                let succeeded = step[1].as_bool().unwrap();
                checks.check(
                    &context,
                    &step[2],
                    view::deliver(&mut inbox, &mut progress, at, succeeded),
                );
                // A successful multiple-stage delivery must remain acknowledged on restart.
                progress = Progress::parse(&progress.encode(at), at);
                checks.check(&context, &step[3], view::pending(&inbox, &progress, at));
            }
            "demo" => match text(&step[1]) {
                "load" => {
                    actions::load_sample(&mut inbox, at)?;
                }
                "change" => {
                    actions::sample_change(&mut inbox, at)?;
                }
                "clear" => {
                    actions::clear_samples(&mut inbox, at);
                }
                action => panic!("unknown demo action {action}"),
            },
            "check" => {
                let actual = view::snapshot(&inbox, &progress, at, false);
                let expected = step[2].as_object().expect("state checkpoint");
                assert_eq!(actual.as_object().unwrap().len(), expected.len());
                for (field, value) in expected {
                    checks.check(
                        &format!("{name} {} {field}", text(&step[1])),
                        value,
                        actual[field].clone(),
                    );
                }
            }
            _ => panic!("unknown .173 operation {context}"),
        }
    }
    Ok(())
}

fn run(names: &[&str]) {
    let scripts = rows(include_str!("flows.json"));
    let mut checks = Checks::default();
    for name in names {
        let script = scripts
            .iter()
            .find(|script| script[0] == *name)
            .expect("named .173 case");
        scenario(script, &mut checks).unwrap_or_else(|error| panic!("{name}: {error}"));
    }
    checks.finish();
}

#[test]
fn recurring_reminders_sleep_retry_and_deadline_boundary() {
    run(&["periodic", "catchup"]);
}

#[test]
fn stale_previews_and_corrections() {
    run(&["proposal"]);
}

#[test]
fn separate_answers_and_stale_receipts() {
    run(&["answers"]);
}

#[test]
fn upgrade_old_course_identity_and_review_updates() {
    run(&["legacy"]);
}

#[test]
fn revision_after_manual_completion() {
    run(&["revision"]);
}

#[test]
fn original_counts_survive_replay_and_deletion() {
    run(&["history", "app"]);
}

#[test]
fn split_notifications_and_mixed_kinds() {
    run(&["mixed"]);
}

#[test]
fn demo_isolation() {
    run(&["demo"]);
}
