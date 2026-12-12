use chrono::{DateTime, Datelike, FixedOffset, Local, NaiveDate, NaiveDateTime, TimeZone, Utc};
use chrono_tz::Tz;

#[derive(Debug, Clone, Copy)]
pub(crate) enum Zone {
    System,
    Named(Tz),
    Fixed(FixedOffset),
}

impl Zone {
    pub fn parse(name: &str) -> Option<Self> {
        let name = name.trim();
        if name.is_empty() {
            return Some(Self::System);
        }
        if let Ok(zone) = name.parse::<Tz>() {
            return Some(Self::Named(zone));
        }
        if name == "Z" {
            return Some(Self::Named(chrono_tz::UTC));
        }
        let offset = name
            .strip_prefix("UTC")
            .or_else(|| name.strip_prefix("GMT"))
            .unwrap_or(name);
        offset.parse().ok().map(Self::Fixed)
    }

    pub fn local(self, when: i64) -> Option<NaiveDateTime> {
        let utc = DateTime::<Utc>::from_timestamp_millis(when)?;
        if !(1..=9999).contains(&utc.year()) {
            return None;
        }
        Some(match self {
            Self::System => utc.with_timezone(&Local).naive_local(),
            Self::Named(zone) => utc.with_timezone(&zone).naive_local(),
            Self::Fixed(offset) => utc.with_timezone(&offset).naive_local(),
        })
    }

    pub fn day(self, when: i64) -> Option<NaiveDate> {
        self.local(when).map(|stamp| stamp.date())
    }

    pub fn millis(self, local: NaiveDateTime) -> Option<i64> {
        // During a fall-back overlap Java's atZone uses the earlier offset.
        match self {
            Self::System => Local
                .from_local_datetime(&local)
                .earliest()
                .map(|v| v.timestamp_millis()),
            Self::Named(zone) => zone
                .from_local_datetime(&local)
                .earliest()
                .map(|v| v.timestamp_millis()),
            Self::Fixed(offset) => offset
                .from_local_datetime(&local)
                .earliest()
                .map(|v| v.timestamp_millis()),
        }
    }
}

pub(crate) fn chinese_date(millis: i64) -> String {
    Zone::System
        .local(millis)
        .map(|date| date.format("%m月%d日 %H:%M").to_string())
        .unwrap_or_default()
}
