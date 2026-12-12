//! Synthetic, local-time versions of the Android/Java deadline regression cases.
//! No inbox, browser session, real notifications, or system clock are required.
use chrono::{Local, NaiveDate, NaiveDateTime, TimeZone};
use easyddl_dates::*;
use easyddl_domain::{Evidence, Inbox, Item, Work};
use serde_json::json;

fn time(value: &str) -> i64 {
    let fmt = if value.len() == 16 {
        "%Y-%m-%d %H:%M"
    } else {
        "%Y-%m-%d %H:%M:%S"
    };
    let local = NaiveDateTime::parse_from_str(value, fmt).unwrap();
    Local
        .from_local_datetime(&local)
        .single()
        .unwrap()
        .timestamp_millis()
}

fn day(value: &str) -> NaiveDate {
    value.parse().unwrap()
}
fn first() -> i64 {
    time("2026-11-25 12:00")
}
fn next() -> i64 {
    time("2026-11-26 12:00")
}
fn later() -> i64 {
    time("2026-11-27 12:00")
}
fn clock(value: &str) -> Date {
    from_time(time(value), false).unwrap()
}
fn date(value: &str) -> Date {
    Date::date_only(day(value))
}

fn original(channel: &str, body: &str, at: i64, key: &str) -> Evidence {
    Evidence {
        channel: channel.into(),
        body: body.into(),
        time: at,
        key: key.into(),
        ..Evidence::default()
    }
}

fn homework(evidence: Vec<Evidence>) -> Item {
    Item {
        id: 1,
        kind: "HOMEWORK".into(),
        title: "第八次作业".into(),
        updated: evidence.iter().map(|e| e.time).max().unwrap_or_default(),
        evidence,
        ..Item::default()
    }
}

#[path = "cases/application.rs"]
mod application;
#[path = "cases/correction.rs"]
mod correction;
#[path = "cases/learning.rs"]
mod learning;
#[path = "cases/parse.rs"]
mod parse;
#[path = "cases/presentation.rs"]
mod presentation;
#[path = "cases/sources.rs"]
mod sources;
