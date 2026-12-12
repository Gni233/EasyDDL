use super::common::{date, stamp};
use easyddl_actions::{self as actions, Connection};
use easyddl_dates as dates;
use easyddl_domain::Inbox;
use easyddl_reminders::{self as reminders, Progress};
use easyddl_rules::{application_key, ItemRules};
use serde_json::{json, Value};

const APP_ID: &str = "synthetic.test.school";

fn history(inbox: &Inbox, at: i64) -> Value {
    let key = application_key(APP_ID);
    let channels = [
        "notification:QQ",
        "notification:WECHAT",
        "course:UCAS",
        "course:CHAOXING",
        "original:IMPORT",
        &key,
    ];
    let connections = channels
        .iter()
        .map(|name| Connection {
            key: (*name).to_owned(),
            configured: true,
            connected: true,
            ..Default::default()
        })
        .collect::<Vec<_>>();
    let stats = actions::statistics(inbox, at, &connections).expect("snapshot of original counts");
    let mut counts = vec![stats.week_originals, stats.week_new_items];
    counts.extend(
        channels
            .iter()
            .map(|name| stats.sources[*name].total_originals),
    );
    json!(counts)
}

pub(crate) fn pending(inbox: &Inbox, progress: &Progress, at: i64) -> Value {
    let mut next = Vec::new();
    for reminder in reminders::pending(inbox, progress, at) {
        next.push(json!([
            reminder.id,
            stamp(Some(reminder.deadline)),
            stamp(Some(reminder.at)),
            reminder.repeated,
            reminder.at <= at
        ]));
    }
    Value::Array(next)
}

pub(crate) fn deliver(
    inbox: &mut Inbox,
    progress: &mut Progress,
    at: i64,
    succeeded: bool,
) -> Value {
    let mut offered = Vec::new();
    for notice in reminders::due(inbox, progress, at) {
        offered.push(notice.id);
        if succeeded {
            assert!(reminders::acknowledge(inbox, progress, &notice, at));
            assert!(
                !reminders::acknowledge(inbox, progress, &notice, at),
                "duplicate receipt for {}",
                notice.id
            );
        }
    }
    json!(offered)
}

pub(crate) fn snapshot(
    inbox: &Inbox,
    progress: &Progress,
    at: i64,
    include_identity: bool,
) -> Value {
    let rules = ItemRules::from_inbox(inbox);
    let mut items = Vec::new();
    for item in actions::items(inbox) {
        let effective = dates::effective_in(inbox, item);
        let display = rules.display_on(item, effective.map(|d| d.day));
        let evidence = item
            .evidence
            .iter()
            .map(|e| {
                let receipts = actions::receipts(&e.provenance, e.time)
                    .into_keys()
                    .collect::<Vec<_>>();
                json!([e.channel, e.approximate, receipts])
            })
            .collect::<Vec<_>>();
        let activity = actions::activity(item)
            .iter()
            .map(|event| json!([event.kind, event.source, event.change()]))
            .collect::<Vec<_>>();
        let flags = [
            item.done,
            item.submitted,
            item.sample,
            item.amended,
            item.attention,
        ];
        let targets = [
            actions::status_target(inbox, item.id).is_some(),
            dates::deadline_target(inbox, item).is_some(),
            reminders::reminder_target(inbox, item, at).is_some(),
        ];
        let alerts = reminders::reminder_times(inbox, item)
            .into_iter()
            .map(|ms| stamp(Some(ms)))
            .collect::<Vec<_>>();
        let mut row = json!([
            item.id,
            item.kind,
            display.title,
            display.priority,
            actions::status(item),
            flags,
            item.link,
            stamp(item.due),
            date(effective),
            alerts,
            targets,
            evidence,
            activity
        ]);
        if include_identity {
            let proof = actions::item_ref(inbox, item.id).expect("visible item reference");
            row.as_array_mut().unwrap().push(json!([
                item.identity,
                proof.key,
                stamp(item.reminded)
            ]));
        }
        items.push(row);
    }
    let updates = actions::updates(inbox)
        .into_iter()
        .map(|update| {
            let item = inbox.item(update.item_id).expect("existing update target");
            let change = update
                .event(item)
                .map(|event| event.change())
                .unwrap_or_default();
            json!([update.item_id, update.sequence, update.label(), change])
        })
        .collect::<Vec<_>>();
    let rows = reminders::card_rows(inbox, at);
    let cards = rows
        .iter()
        .map(|row| {
            let target = reminders::resolve_row(inbox, row).expect("card reference still valid");
            assert_eq!(target.id, row.id, "card resolved to wrong item");
            assert_eq!(reminders::can_submit(target), row.can_submit);
            json!([
                row.id,
                row.title,
                row.kind,
                date(Some(row.deadline)),
                row.deadline_label,
                row.urgent,
                row.can_submit
            ])
        })
        .collect::<Vec<_>>();
    json!({
        "items":items,
        "pending":pending(inbox,progress,at),
        "updates":updates,
        "cards":cards,
        "countdown":reminders::countdown(&rows,at),
        "history":history(inbox,at),
    })
}
