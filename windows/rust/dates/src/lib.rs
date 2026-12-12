//! Deadline extraction, reconciliation and presentation shared by the Windows inbox.
//!
//! Observations and stored clocks are Unix milliseconds. Calendar arithmetic uses the
//! local time zone. A date without a clock and a platform estimate both have a place
//! on the timeline but neither is an instant at which to schedule a reminder.

use chrono::{Datelike, Local, NaiveDate, NaiveDateTime, TimeZone};

macro_rules! pattern {
    ($pattern:expr) => {{
        static RE: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
            regex::Regex::new(($pattern).as_ref()).expect("valid built-in date pattern")
        });
        &*RE
    }};
}

mod application;
mod basis;
mod edit;
mod events;
mod follow_up;
mod homework;
mod notice;
mod parser;
mod presentation;
mod timing;

pub use application::*;
pub use basis::*;
pub use easyddl_rules::DeadlineMarker;
pub use edit::*;
pub use events::*;
pub use follow_up::*;
pub use homework::*;
pub use notice::*;
pub use parser::{deadline, deadline_day, evaluate, timing_value};
pub use presentation::*;
pub use timing::*;

const DAY_MS: i64 = 86_400_000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct Date {
    pub day: NaiveDate,
    pub time: Option<i64>,
    pub approximate: bool,
}

impl Date {
    pub fn date_only(day: NaiveDate) -> Self {
        Self {
            day,
            time: None,
            approximate: false,
        }
    }

    pub fn exact_time(self) -> Option<i64> {
        if self.approximate {
            None
        } else {
            self.time
        }
    }

    /// Only for ordering. Never store this value as a deadline or a reminder.
    pub fn order(self) -> i64 {
        self.time.unwrap_or_else(|| {
            self.day
                .succ_opt()
                .and_then(|day| day.and_hms_opt(0, 0, 0))
                .and_then(local_millis)
                .and_then(|next| next.checked_sub(1))
                .unwrap_or(i64::MAX)
        })
    }

    pub fn compatible(self, other: Date) -> bool {
        self.day == other.day
            && (self.time.is_none() || other.time.is_none() || self.time == other.time)
    }
}

pub fn from_time(ms: i64, approximate: bool) -> Option<Date> {
    Some(Date {
        day: local_at(ms)?.date(),
        time: Some(ms),
        approximate,
    })
}

pub fn exact_time(stored: Option<i64>, recovered: Option<Date>) -> Option<i64> {
    stored.or_else(|| recovered.and_then(Date::exact_time))
}

fn local_at(ms: i64) -> Option<NaiveDateTime> {
    let utc = chrono::DateTime::from_timestamp_millis(ms)?;
    if !(0..=9999).contains(&utc.year()) {
        return None;
    }
    Some(utc.with_timezone(&Local).naive_local())
}

/// Match LocalDateTime.atZone: choose the earlier occurrence during an overlap
/// and shift forward by the change in UTC offset when a clock lies in a DST gap.
fn local_millis(clock: NaiveDateTime) -> Option<i64> {
    if !(0..=9999).contains(&clock.year()) {
        return None;
    }
    if let Some(local) = Local.from_local_datetime(&clock).earliest() {
        return Some(local.timestamp_millis());
    }
    let offset = |day| {
        Local
            .from_local_datetime(&day)
            .earliest()
            .map(|time| time.offset().local_minus_utc())
    };
    let before = offset(clock.checked_sub_days(chrono::Days::new(1))?)?;
    let after = offset(clock.checked_add_days(chrono::Days::new(1))?)?;
    if after <= before {
        return None;
    }
    let shifted = clock.checked_add_signed(chrono::Duration::seconds(i64::from(after - before)))?;
    Local
        .from_local_datetime(&shifted)
        .earliest()
        .map(|t| t.timestamp_millis())
}
