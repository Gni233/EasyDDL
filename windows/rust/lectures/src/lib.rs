//! UCAS lecture lookup, timetable checks and explicit import previews.
//! Only the WebView bridge reads the site. Login forms and the personal
//! timetable do not become part of an imported lecture.
#![forbid(unsafe_code)]

mod bridge;
mod calendar;
mod dates;
mod html;
mod intent;
mod portal;
mod review;
mod site;
mod timetable;

pub use bridge::{query, query_while, query_with_bridge, Outcome};
pub use calendar::{compare_calendars, compare_snapshots, CalendarCheck};
pub use intent::{
    campus_lecture_request, local, local_at, parameters, request, should_import, Request,
    LECTURE_EXAMPLE, TOOL_HELP, TOOL_NAME,
};
pub use portal::{preview, Page};
pub use review::{Availability, Preview, Row};
pub use site::{lectures, on_site, same_path, selection_site, trusted, LOGIN, ORIGIN, SCHEDULE};

use chrono::{DateTime, NaiveDate, NaiveDateTime, TimeDelta};
use unicode_normalization::UnicodeNormalization;

// The official site publishes dates in 20xx in Asia/Shanghai throughout.
const CHINA: TimeDelta = TimeDelta::hours(8);

fn shanghai_day(millis: i64) -> Option<NaiveDate> {
    DateTime::from_timestamp_millis(millis)?
        .naive_utc()
        .checked_add_signed(CHINA)
        .map(|dt| dt.date())
}

fn timestamp(time: NaiveDateTime) -> i64 {
    time.and_utc().timestamp_millis() - CHINA.num_milliseconds()
}

fn normalize(text: &str) -> String {
    text.trim().nfkc().flat_map(char::to_lowercase).collect()
}

// Keep the relatively large CJK matchers out of per-row loops.
macro_rules! pattern {
    ($re:literal) => {{
        static RE: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
            regex::Regex::new($re).expect("invalid built-in lecture expression")
        });
        &*RE
    }};
}
use pattern;
