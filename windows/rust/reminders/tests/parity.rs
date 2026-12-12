//! Synthetic fixtures only. The tests never touch a profile or system tray.
use chrono::{Local, TimeZone};
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_reminders::*;

#[path = "cases/card.rs"]
mod card;
#[path = "cases/delivery.rs"]
mod delivery;
#[path = "cases/edits.rs"]
mod edits;

const MINUTE: i64 = 60_000;
const HOUR: i64 = 60 * MINUTE;
const DAY: i64 = 24 * HOUR;

fn local(day: u32, hour: u32, minute: u32) -> i64 {
    Local
        .with_ymd_and_hms(2027, 1, day, hour, minute, 0)
        .earliest()
        .unwrap()
        .timestamp_millis()
}

fn item(id: i64, kind: &str, due: i64) -> Item {
    Item {
        id,
        kind: kind.into(),
        title: format!("待办 {id}"),
        identity: format!("live:import:{id}"),
        updated: local(12, 8, 0),
        due: Some(due),
        evidence: vec![Evidence {
            channel: "IMPORT".into(),
            key: format!("{id:064x}"),
            body: format!("合成事项 {id}"),
            time: local(12, 8, 0),
            ..Evidence::default()
        }],
        ..Item::default()
    }
}

fn inbox(items: Vec<Item>) -> Inbox {
    let mut book = Inbox {
        next_id: items.iter().map(|item| item.id).max().unwrap_or_default() + 1,
        items,
        ..Inbox::default()
    };
    book.set("rule.hours", 2);
    book
}

fn repeated(book: &mut Inbox) {
    book.set(
        "rule.itemRules",
        r#"{"rules":[{"kind":"HOMEWORK","reminderOffsets":[1440,120]}]}"#,
    );
}

fn homework() -> Inbox {
    inbox(vec![item(1, "HOMEWORK", local(15, 20, 0))])
}
