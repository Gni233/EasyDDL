use chrono::{Local, NaiveDateTime, TimeZone};
use easyddl_actions::*;
use easyddl_course_links::hash;
use easyddl_domain::{Evidence, Inbox, Item};

fn at(text: &str) -> i64 {
    let civil = NaiveDateTime::parse_from_str(text, "%Y-%m-%dT%H:%M").unwrap();
    Local
        .from_local_datetime(&civil)
        .earliest()
        .unwrap()
        .timestamp_millis()
}

fn original(channel: &str, key: &str, at: i64) -> Evidence {
    Evidence {
        channel: channel.into(),
        origin: "测试班".into(),
        body: format!("测试正文 {key}"),
        time: at,
        key: hash(key),
        ..Default::default()
    }
}

fn row(title: &str, channel: &str, now: i64) -> Item {
    Item {
        kind: "HOMEWORK".into(),
        title: title.into(),
        updated: now,
        due: Some(now + 3_600_000),
        evidence: vec![original(channel, title, now)],
        ..Default::default()
    }
}

#[path = "regression/course.rs"]
mod course;
#[path = "regression/coverage.rs"]
mod coverage;
#[path = "regression/entry.rs"]
mod entry;
#[path = "regression/history.rs"]
mod history;
#[path = "regression/interaction.rs"]
mod interaction;
#[path = "regression/updates.rs"]
mod update_tests;
