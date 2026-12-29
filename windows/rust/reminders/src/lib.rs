//! Local deadline notifications and desktop card projections.
//!
//! All times are Unix milliseconds. Reads never consume an alert. A host should call
//! [`acknowledge`] only after its tray accepts the notification, then persist the
//! changed [`Progress`] (every alert) and the legacy marker on a single alert.
#![forbid(unsafe_code)]

mod cards;
mod edits;
mod progress;
mod schedule;

pub use cards::{
    can_submit, card_rows, countdown, next_card_change, resolve_row, upcoming, CardRow, Tone,
};
pub use edits::{
    apply_reminder, reminder_target, reminder_target_ref, AgendaReminder, ReminderTarget,
};
pub use progress::{Progress, PROGRESS_FILE};
pub use schedule::{
    acknowledge, at, detail, due, has_reminder_plan, next_occurrence, next_reminder, next_wake,
    pending, reminder_times, reset_reopened_receipts, seed_changed_plans, times, Reminder,
    ReminderKey, MAX_LEADS, MAX_MINUTES,
};

use chrono::{DateTime, Local, TimeZone};

const MINUTE: i64 = 60_000;
const HOUR: i64 = 60 * MINUTE;
const DAY: i64 = 24 * HOUR;

fn local(at: i64) -> Option<DateTime<Local>> {
    let result = Local.timestamp_millis_opt(at).single()?;
    // Check the local date is representable as well as the UTC instant.
    result.naive_utc().checked_add_offset(*result.offset())?;
    Some(result)
}

/// The compact local timestamp used by the Windows tray and reminder preview.
pub fn stamp(at: i64) -> String {
    local(at)
        .map(|time| time.format("%-m 月 %-d 日 %H:%M").to_string())
        .unwrap_or_default()
}
