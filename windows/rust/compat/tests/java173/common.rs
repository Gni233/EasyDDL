use chrono::{Local, TimeZone};
use easyddl_dates::Date;
use serde_json::Value;

pub(crate) fn now() -> i64 {
    Local
        .with_ymd_and_hms(2026, 12, 12, 14, 0, 0)
        .single()
        .expect("fixture local time")
        .timestamp_millis()
}

pub(crate) fn stamp(at: Option<i64>) -> String {
    at.map(|ms| {
        Local
            .timestamp_millis_opt(ms)
            .single()
            .expect("fixture instant")
            .format("%Y-%m-%d %H:%M:%S")
            .to_string()
    })
    .unwrap_or_default()
}

pub(crate) fn date(value: Option<Date>) -> String {
    value
        .map(|value| {
            let label = match value.time {
                Some(_) => stamp(value.time),
                None => value.day.to_string(),
            };
            if value.approximate {
                format!("~{label}")
            } else {
                label
            }
        })
        .unwrap_or_default()
}

pub(crate) fn rows(raw: &str) -> Vec<Value> {
    let rows: Vec<Value> = serde_json::from_str(raw).expect("valid .173 reference JSON");
    assert!(!rows.is_empty(), "empty .173 reference");
    rows
}

pub(crate) fn text(value: &Value) -> &str {
    value.as_str().expect("fixture string")
}

/// Include every independent difference in a run. A missing or extra row is
/// significant, as are order, alert instants and exact course URLs.
#[derive(Default)]
pub(crate) struct Checks {
    failures: Vec<String>,
}

impl Checks {
    pub(crate) fn check(&mut self, context: &str, expected: &Value, actual: Value) {
        if expected != &actual {
            self.failures
                .push(format!("{context}\n  .173 {expected}\n  Rust {actual}"));
        }
    }

    pub(crate) fn finish(self) {
        assert!(
            self.failures.is_empty(),
            "{} differences\n{}",
            self.failures.len(),
            self.failures.join("\n")
        );
    }
}
