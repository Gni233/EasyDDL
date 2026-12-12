use super::{
    common::{date, now, rows, stamp, text, Checks},
    view,
};
use easyddl_actions::{self as actions, Connection, Health, NewItem, Original};
use easyddl_domain::Inbox;
use easyddl_reminders::{self as reminders, Progress};
use serde_json::{json, Value};

fn migrated() -> Inbox {
    let seed = rows(include_str!("inactive.json"));
    restore(&seed[0], &seed[1])
}

fn restore(base: &Value, data: &Value) -> Inbox {
    let mut inbox: Inbox = serde_json::from_value(data.clone()).unwrap();
    // Rebase local deadlines only. Chat delivery hashes include the original
    // sender timestamp, so preserve that instant when changing time zones.
    let shift = now() - base.as_i64().unwrap();
    for item in &mut inbox.items {
        item.due = item.due.map(|value| value + shift);
        item.reminded = item.reminded.map(|value| value + shift);
        if let Some(mut saved) = easyddl_dates::decode_saved(&item.local_deadline) {
            saved.edit.time = saved.edit.time.map(|value| value + shift);
            item.local_deadline = saved.encode();
        }
    }
    inbox
}

#[test]
fn duplicate_choices_redirect_originals_and_preserve_sent_receipts() {
    let mut checks = Checks::default();
    for row in rows(include_str!("duplicates.json")) {
        let name = text(&row[0]);
        let mut inbox = restore(&row[1], &row[2]);
        let preference = i32::try_from(row[3].as_i64().unwrap()).unwrap();
        let stale = row[4].as_bool().unwrap();
        let first = actions::item_ref(&inbox, 1).unwrap();
        let second = actions::item_ref(&inbox, 2).unwrap();
        let preview = easyddl_ingest::preview(&inbox, 1, 2).unwrap();
        if stale {
            actions::set_done(&mut inbox, 2, true, now()).unwrap();
        }
        let before = inbox.clone();
        let accepted = easyddl_ingest::resolve(&mut inbox, &preview, preference, now()).is_ok();
        if !accepted {
            assert_eq!(before, inbox, "rejected merge {name} mutated inbox");
        } else if preference < 0 {
            assert!(easyddl_ingest::kept_apart(&inbox, 1, 2));
        }
        let state = actions::items(&inbox)
            .into_iter()
            .map(|item| {
                json!([
                    item.id,
                    item.evidence.len(),
                    item.done,
                    date(easyddl_dates::effective_in(&inbox, item)),
                    item.reminder_override,
                    stamp(item.reminded),
                    item.link
                ])
            })
            .collect::<Vec<_>>();
        let result = json!([
            preview.can_merge,
            preview.choose,
            accepted,
            actions::remembered_item(&inbox, &first).map(|i| i.id),
            actions::remembered_item(&inbox, &second).map(|i| i.id),
            state,
            view::pending(&inbox, &Progress::default(), now())
        ]);
        checks.check(name, &row[5], result);
    }
    checks.finish();
}

#[test]
fn inactive_legacy_rows_and_sync_only_reminder() {
    let inbox = migrated();
    let expected = &rows(include_str!("inactive.json"))[2];
    let actual = view::snapshot(&inbox, &Progress::default(), now(), true);
    let mut checks = Checks::default();
    for (key, value) in expected.as_object().unwrap() {
        checks.check(key, value, actual[key].clone());
    }
    checks.finish();
}

#[test]
fn delayed_click_and_delivery_require_current_proof() {
    let mut inbox = migrated();
    let mut progress = Progress::default();
    let cards = reminders::card_rows(&inbox, now());
    let row = cards
        .iter()
        .find(|row| row.id == 17)
        .expect("corrected row on the card");
    let offered = reminders::due(&inbox, &progress, now())
        .into_iter()
        .find(|r| r.id == row.id)
        .expect("corrected item is due");
    // The user completes the specific item while a tray offer is outstanding.
    assert!(actions::set_done(&mut inbox, row.id, true, now()).unwrap());
    let closed = reminders::resolve_row(&inbox, row).expect("closed item still has details");
    assert!(!reminders::can_submit(closed));
    assert!(!reminders::acknowledge(
        &mut inbox,
        &mut progress,
        &offered,
        now()
    ));
    // Model a stale saved view after migration. Neither an item with the same
    // ID nor a new resident of the same slot may inherit the old arrow.
    let replacement = inbox.item(13).unwrap().clone();
    *inbox.item_mut(row.id).unwrap() = easyddl_domain::Item {
        id: row.id,
        ..replacement
    };
    assert!(reminders::resolve_row(&inbox, row).is_none());
}

#[test]
fn weekly_intake_deduplicates_originals_and_tracks_coverage() {
    const MINUTE: i64 = 60_000;
    const HOUR: i64 = 60 * MINUTE;
    const DAY: i64 = 24 * HOUR;
    let at = now();
    let expected = rows(include_str!("coverage.json"));
    let connections = [
        Connection {
            key: "qq".into(),
            label: "课程群".into(),
            configured: true,
            connected: true,
            automatic: true,
            recent_health: Health::Healthy,
            last_attempt_at: at - MINUTE,
            last_success_at: at - MINUTE,
            current_coverage: true,
        },
        Connection {
            key: "app".into(),
            label: "校务".into(),
            configured: true,
            connected: true,
            automatic: true,
            recent_health: Health::Healthy,
            last_attempt_at: at - MINUTE,
            last_success_at: at - HOUR,
            current_coverage: false,
        },
        Connection {
            key: "site".into(),
            label: "校园网".into(),
            configured: true,
            recent_health: Health::Paused,
            last_attempt_at: at - HOUR,
            ..Default::default()
        },
        Connection {
            key: "manual".into(),
            label: "导入".into(),
            configured: true,
            ..Default::default()
        },
        Connection {
            key: "off".into(),
            label: "已停用".into(),
            recent_health: Health::Attention,
            ..Default::default()
        },
    ];
    let originals = [
        ("a", "qq", at - HOUR),
        ("a", "app", at - DAY),
        ("a", "qq", at - HOUR + MINUTE),
        ("b", "qq", at - DAY * 5),
        ("c", "site", at - DAY * 6),
        ("d", "site", at - DAY * 8),
        ("e", "app", at + HOUR),
        ("zero", "app", 0),
        ("free", "unconfigured", at - MINUTE),
    ]
    .map(|(id, source, when)| Original {
        identity: id.into(),
        source_key: source.into(),
        intake_at: when,
    });
    let items = [
        ("12", at - 2 * HOUR),
        ("12", at - DAY),
        ("7", at - DAY * 6),
        ("8", at - HOUR),
        ("9", at + MINUTE),
    ]
    .map(|(id, when)| NewItem {
        canonical_identity: id.into(),
        intake_at: when,
    });
    assert_eq!(expected[0], actions::brief(at, &connections));
    for (i, from) in [0, at - 3 * DAY, at - 8 * DAY].into_iter().enumerate() {
        let stats =
            actions::compute_statistics(at, from, &connections, &originals, &items).unwrap();
        let mut observed = vec![
            json!(stats.configured_count),
            json!(stats.connected_count),
            json!(stats.automatic_healthy_count),
            json!(stats.week_originals),
            json!(stats.week_new_items),
            json!(stats.week_coverage_complete),
        ];
        for c in &connections {
            let source = &stats.sources[&c.key];
            let days = source
                .days
                .iter()
                .map(|day| json!([day.date.to_string(), day.originals, day.coverage_complete]))
                .collect::<Vec<_>>();
            observed.push(json!([
                c.key,
                source.total_originals,
                source.automatic_healthy,
                days
            ]));
        }
        assert_eq!(
            expected[i + 1],
            Value::Array(observed),
            "tracking since {from}"
        );
    }
}
