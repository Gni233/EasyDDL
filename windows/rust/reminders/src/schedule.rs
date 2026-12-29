use crate::{local, next_card_change, stamp, CardRow, Progress, MINUTE};
use easyddl_actions::{source_closed, visible};
use easyddl_dates::{
    all_day, awaiting_deadline, corrected, reminder_notice, Date, DeadlineResolver,
};
use easyddl_domain::{Inbox, Item};
use easyddl_rules::Rule;
pub use easyddl_rules::{MAX_LEADS, MAX_MINUTES};

/// Zero turns reminders off. An invalid or unrepresentable lead cannot
/// accidentally wrap around into the future.
pub fn at(deadline: Option<i64>, minutes: i32) -> Option<i64> {
    if !(1..=MAX_MINUTES).contains(&minutes) {
        return None;
    }
    deadline?.checked_sub(i64::from(minutes) * MINUTE)
}

/// The timeline used for detail and preview. Retains elapsed instants.
pub fn times(deadline: Option<i64>, minutes: &[i32]) -> Vec<i64> {
    let mut instants: Vec<_> = minutes.iter().filter_map(|&m| at(deadline, m)).collect();
    instants.sort_unstable();
    instants.dedup();
    instants
}

/// After sleep, offer only the latest missed threshold. Do not discard
/// remaining future thresholds, and never replay a send after clock rollback.
pub fn next_occurrence(
    deadline: Option<i64>,
    minutes: &[i32],
    delivered_through: i64,
    now: i64,
) -> Option<i64> {
    let deadline = deadline.filter(|&when| when > now)?;
    let mut missed = None::<i64>;
    let mut future = None::<i64>;
    for when in minutes.iter().filter_map(|&m| at(Some(deadline), m)) {
        if when <= delivered_through {
            continue;
        }
        if when <= now {
            missed = Some(missed.map_or(when, |old| old.max(when)));
        } else {
            future = Some(future.map_or(when, |old| old.min(when)));
        }
    }
    missed.or(future)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct ReminderKey {
    pub id: i64,
    pub at: i64,
    pub deadline: i64,
}

/// Tray-only content. The title already includes the EasyDDL prefix.
/// `at` is always the scheduled time, including for catch-up deliveries.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Reminder {
    pub id: i64,
    pub at: i64,
    pub deadline: i64,
    pub repeated: bool,
    pub title: String,
    pub message: String,
}

impl Reminder {
    pub fn key(&self) -> ReminderKey {
        ReminderKey {
            id: self.id,
            at: self.at,
            deadline: self.deadline,
        }
    }
}

fn unconfirmed(item: &Item) -> bool {
    (item.attention || awaiting_deadline(item)) && corrected(item).is_none()
}

/// Eligibility is shared with the edit preview, but deliberately independent
/// of the current reminder setting. A muted item can be unmuted.
pub(super) fn target_date(resolver: &DeadlineResolver, item: &Item, now: i64) -> Option<Date> {
    if item.id <= 0
        || item.sample
        || item.closed()
        // Most retained history is already past. No observation can
        // supersede a stored deadline unless a correction was saved.
        || (item.local_deadline.is_empty() && item.due.is_some_and(|due| due <= now))
        || source_closed(item)
        || unconfirmed(item)
        || all_day(item).is_some()
        || !visible(item)
    {
        return None;
    }
    let mut date = resolver.effective(item)?;
    let due = date.exact_time().filter(|&due| due > now)?;
    if !item.local_deadline.is_empty() {
        date.day = local(due)?.date_naive();
    }
    Some(date)
}

// The timer recalculates on edits, resume and heartbeat. Decode the inbox
// settings only once per pass, even with thousands of old observations.
struct Schedule {
    resolver: DeadlineResolver,
    default_minutes: i32,
    scoped: bool,
}

impl Schedule {
    fn new(inbox: &Inbox) -> Self {
        let resolver = DeadlineResolver::from_inbox(inbox);
        let scoped = resolver.rules.has_reminder_rules();
        let default_minutes = Rule::from_inbox(inbox).reminder_hours.saturating_mul(60);
        Self {
            resolver,
            default_minutes,
            scoped,
        }
    }

    fn planned(&self, item: &Item, date: Date) -> Vec<i64> {
        let Some(deadline) = date.exact_time() else {
            return Vec::new();
        };
        let Some(day) = local(deadline).map(|d| d.date_naive()) else {
            return Vec::new();
        };
        let display =
            self.resolver
                .rules
                .display_on_with_default(item, Some(day), self.default_minutes);
        times(Some(deadline), &display.reminders)
    }

    fn for_item(&self, item: &Item, progress: &Progress, now: i64) -> Option<Scheduled> {
        if item.reminder_override == Some(0)
            || (item.reminder_override.is_none() && !self.scoped && self.default_minutes == 0)
        {
            return None;
        }
        let date = target_date(&self.resolver, item, now)?;
        let deadline = date.exact_time()?;
        let display =
            self.resolver
                .rules
                .display_on_with_default(item, Some(date.day), self.default_minutes);
        let through = progress.through_with_legacy(item.id, deadline, item.reminded);
        let at = next_occurrence(Some(deadline), &display.reminders, through, now)?;
        let heading = match item.kind.as_str() {
            "SCHEDULE" => "日程即将开始",
            "OTHER" => "事项时间将至",
            _ => "即将截止",
        };
        Some(Scheduled {
            key: ReminderKey {
                id: item.id,
                at,
                deadline,
            },
            repeated: display.reminders.len() > 1,
            heading,
            title: display.title,
        })
    }
}

// Keep wake checks and stale-delivery checks free of date string formatting.
struct Scheduled {
    key: ReminderKey,
    repeated: bool,
    heading: &'static str,
    title: String,
}

impl Scheduled {
    fn notification(self) -> Reminder {
        Reminder {
            id: self.key.id,
            at: self.key.at,
            deadline: self.key.deadline,
            repeated: self.repeated,
            title: format!("EasyDDL · {}", self.heading),
            message: format!("{} · {}", self.title, stamp(self.key.deadline)),
        }
    }
}

fn entries<'a>(
    inbox: &'a Inbox,
    progress: &'a Progress,
    now: i64,
) -> impl Iterator<Item = Scheduled> + 'a {
    let schedule = Schedule::new(inbox);
    inbox
        .items
        .iter()
        .filter_map(move |item| schedule.for_item(item, progress, now))
}

/// One next or latest missed reminder per eligible item, in inbox order.
/// Read-only, so a failed offer can be retried without restoring any state.
pub fn pending(inbox: &Inbox, progress: &Progress, now: i64) -> Vec<Reminder> {
    entries(inbox, progress, now)
        .map(Scheduled::notification)
        .collect()
}

pub fn due(inbox: &Inbox, progress: &Progress, now: i64) -> Vec<Reminder> {
    entries(inbox, progress, now)
        .filter(|r| r.key.at <= now)
        .map(Scheduled::notification)
        .collect()
}

/// An instant in the past means "offer on this pass". If the tray is
/// unavailable, retry on the next heartbeat rather than in a busy loop.
pub fn next_reminder(inbox: &Inbox, progress: &Progress, now: i64) -> Option<i64> {
    entries(inbox, progress, now).map(|r| r.key.at).min()
}

/// Earliest reminder or card maintenance time. Pass no rows for a hidden card.
pub fn next_wake(inbox: &Inbox, progress: &Progress, rows: &[CardRow], now: i64) -> Option<i64> {
    next_reminder(inbox, progress, now)
        .into_iter()
        .chain(next_card_change(rows, now))
        .min()
}

/// A verified submitted item may be reopened for rework without a new deadline.
/// The prior completion cycle has ended; forget its local delivery progress.
/// Return true for a real reopening even if the journal held no row, so the host
/// can require a readable journal before committing the reopened inbox.
/// Persist first: if saving the reopened inbox fails, the old item is still closed.
pub fn reset_reopened_receipts(before: &Inbox, after: &Inbox, progress: &mut Progress) -> bool {
    if before == after {
        return false;
    }
    let submitted: std::collections::HashSet<_> = before
        .items
        .iter()
        .filter(|item| item.submitted)
        .map(|item| item.id)
        .collect();
    let mut reopened = false;
    for item in &after.items {
        if !item.done && !item.submitted && submitted.contains(&item.id) {
            progress.forget(item.id);
            reopened = true;
        }
    }
    reopened
}

/// Conservatively migrate legacy receipts only when the effective plan changes.
/// Keep all original planned instants suppressed even if the clock ran backward
/// or the inbox write fails after the local journal was persisted.
pub fn seed_changed_plans(
    before: &Inbox,
    after: &Inbox,
    progress: &mut Progress,
    now: i64,
) -> bool {
    if now <= 0 || before == after {
        return false;
    }
    let old = Schedule::new(before);
    let new = Schedule::new(after);
    let mut changed = false;
    for item in &after.items {
        let Some(deadline) = item.reminded.filter(|&deadline| deadline > now) else {
            continue;
        };
        if progress.overrides_legacy(item.id, deadline) {
            continue;
        }
        let Some(previous) = before
            .item(item.id)
            .filter(|i| i.reminded == Some(deadline))
        else {
            continue;
        };
        let (Some(old_date), Some(new_date)) = (
            target_date(&old.resolver, previous, now),
            target_date(&new.resolver, item, now),
        ) else {
            continue;
        };
        if old_date.exact_time() != Some(deadline) || new_date.exact_time() != Some(deadline) {
            continue;
        }
        let old_plan = old.planned(previous, old_date);
        if old_plan != new.planned(item, new_date) {
            let seed = old_plan.iter().copied().max().unwrap_or(now).max(now);
            changed |= progress.record_with_legacy(item.id, deadline, seed, true);
        }
    }
    changed
}

/// Call only on a successful delivery. Re-read the current plan so a late tray
/// callback cannot consume a replacement deadline or an alert that is not due.
/// Persist the journal for both single and repeated sends; retain the legacy
/// inbox marker on a single send for readers of an older local format.
#[must_use]
pub fn acknowledge(inbox: &mut Inbox, progress: &mut Progress, sent: &Reminder, now: i64) -> bool {
    if sent.at > now || sent.deadline <= now {
        return false;
    }
    let Some(current) = inbox
        .item(sent.id)
        .and_then(|item| Schedule::new(inbox).for_item(item, progress, now))
    else {
        return false;
    };
    if current.key != sent.key() || current.repeated != sent.repeated {
        return false;
    }
    if !progress.record_with_legacy(sent.id, sent.deadline, sent.at, !current.repeated) {
        return false;
    }
    progress.prune(now);
    if !current.repeated {
        if let Some(item) = inbox.item_mut(sent.id) {
            item.reminded = Some(sent.deadline);
        }
    }
    true
}

/// Configured times for the detail pane, including sample previews. This is
/// independent of delivery receipts. Use [`due`] to obtain deliverable alerts.
pub fn reminder_times(inbox: &Inbox, item: &Item) -> Vec<i64> {
    if all_day(item).is_some() {
        return Vec::new();
    }
    let schedule = Schedule::new(inbox);
    let Some(date) = schedule.resolver.effective(item) else {
        return Vec::new();
    };
    schedule.planned(item, date)
}

pub fn has_reminder_plan(inbox: &Inbox, item: &Item) -> bool {
    !reminder_times(inbox, item).is_empty()
}

/// Localized explanation or future reminder list for an item. Sample items
/// can preview a schedule but never produce a tray offer.
pub fn detail(inbox: &Inbox, item: &Item, now: i64) -> String {
    if item.closed() || source_closed(item) || unconfirmed(item) || all_day(item).is_some() {
        return String::new();
    }
    if item.reminder_override == Some(0) {
        return "此事项的时间提醒已关闭".into();
    }
    let schedule = Schedule::new(inbox);
    let Some(date) = schedule.resolver.effective(item) else {
        return String::new();
    };
    let notice = reminder_notice(Some(date), now);
    if !notice.is_empty() {
        return notice.to_owned();
    }
    let planned = schedule.planned(item, date);
    let future: Vec<_> = planned
        .iter()
        .copied()
        .filter(|&at| at > now)
        .map(stamp)
        .collect();
    if !future.is_empty() {
        let prefix = if item.sample {
            "示例提醒"
        } else {
            "提醒时间"
        };
        return format!("{prefix}  {}", future.join("、"));
    }
    if item.sample || planned.is_empty() {
        return String::new();
    }
    let defaults = item.reminder_override.is_none() && !schedule.scoped;
    let prefix = if defaults {
        "默认提醒时刻已过"
    } else {
        "提醒时刻已过"
    };
    format!("{prefix}，可在「更多」中设置提醒。")
}
