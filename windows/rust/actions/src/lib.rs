//! Inbox actions and local intake analytics. All writes target an in-memory
//! Inbox. The caller controls the durable transaction, clock and dispatch.
#![forbid(unsafe_code)]

mod activity;
mod commands;
mod coverage;
mod demo;
mod entry;
mod history;
mod items;
mod receipts;
mod recovery;
mod statistics;
mod status;
mod transfers;
mod updates;
pub use activity::*;
pub use commands::*;
pub use coverage::*;
pub use demo::*;
pub use entry::*;
pub use history::*;
pub use items::*;
pub use receipts::*;
pub use recovery::*;
pub use statistics::*;
pub use status::*;
pub use transfers::{delete, normalize_references};
pub use updates::*;

use chrono::{DateTime, Local, NaiveDate, TimeZone};
use easyddl_course_links::{hash as digest, valid_hash as is_key};
use easyddl_rules::normalize as normalized;

fn local_time(at: i64) -> Option<DateTime<Local>> {
    let dt = Local.timestamp_millis_opt(at).single()?;
    // Local dates at the limits of chrono's UTC representation can overflow.
    dt.naive_utc().checked_add_offset(*dt.offset())?;
    Some(dt)
}

fn date(value: &str) -> Option<NaiveDate> {
    let day = value.parse::<NaiveDate>().ok()?;
    (day.to_string() == value).then_some(day)
}

/// Align windows with local calendar boundaries, even on a 23- or 25-hour
/// day. At midnight transitions use the earliest valid local clock.
fn day_start(day: NaiveDate) -> Option<i64> {
    (0..1440).find_map(|minute| {
        let at = day.and_hms_opt(minute / 60, minute % 60, 0)?;
        Local
            .from_local_datetime(&at)
            .earliest()
            .map(|time| time.timestamp_millis())
    })
}
