//! Pure synthetic deliveries. These fixtures never access a live source.
use chrono::{Local, TimeZone};
use easyddl_domain::{Evidence, Input};

pub fn time(month: u32, day: u32, hour: u32) -> i64 {
    Local
        .with_ymd_and_hms(2026, month, day, hour, 0, 0)
        .single()
        .unwrap()
        .timestamp_millis()
}

pub fn now() -> i64 {
    time(12, 4, 16)
}

pub fn history(channel: &str, group: &str, body: &str, at: i64) -> Input {
    let protocol = if channel == "QQ" {
        "qq-history"
    } else {
        "wechat-copy"
    };
    let origin = group.split_ascii_whitespace().collect::<String>();
    let compact = body.split_ascii_whitespace().collect::<Vec<_>>().join(" ");
    let key = format!("{protocol}:2:{origin}\n{at}\n{compact}");
    Input {
        evidence: Evidence {
            channel: channel.into(),
            origin: group.into(),
            body: body.into(),
            time: at,
            key,
            ..Default::default()
        },
        extra: [("group".into(), group.into())].into(),
        ..Default::default()
    }
}
