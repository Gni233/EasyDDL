use crate::{local, DAY, HOUR};
use easyddl_actions::{remembered_item, source_closed, visible, ItemRef};
use easyddl_dates::{card, eligible, Date, DeadlineResolver};
use easyddl_domain::{Inbox, Item};
use std::collections::HashSet;

const CARD_LIMIT: usize = 3;

/// Semantic roles only. The active theme owns the actual colors.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Tone {
    Urgent,
    Muted,
}

/// Snapshot for display, never authority to navigate or submit. Resolve the
/// evidence reference and check the current item again on a click.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CardRow {
    pub id: i64,
    pub evidence_key: String,
    pub title: String,
    pub course: String,
    pub all_day: bool,
    pub kind: String,
    pub deadline: Date,
    pub deadline_label: String,
    pub urgent: bool,
    pub can_submit: bool,
}

impl CardRow {
    pub fn tone(&self) -> Tone {
        if self.urgent {
            Tone::Urgent
        } else {
            Tone::Muted
        }
    }

    pub fn reference(&self) -> ItemRef {
        ItemRef {
            id: self.id,
            key: self.evidence_key.clone(),
        }
    }
}

/// Revalidate by id plus original, including a merge or original transfer.
/// A stale row must never silently select the new occupant of the same slot.
pub fn resolve_row<'a>(inbox: &'a Inbox, row: &CardRow) -> Option<&'a Item> {
    remembered_item(inbox, &row.reference()).filter(|item| !item.sample)
}

/// Whether the arrow may open the submission route instead of only details.
/// The assignment host still owns URL checks and any submission confirmation.
pub fn can_submit(item: &Item) -> bool {
    !item.sample && !item.closed() && !source_closed(item) && !item.link.trim().is_empty()
}

/// Up to three eligible deadlines, filling empty slots after filtering and
/// de-duplication. The desktop surface is smaller than a scrollable agenda.
pub fn card_rows(inbox: &Inbox, now: i64) -> Vec<CardRow> {
    collect_rows(inbox, now, CARD_LIMIT)
}

pub fn upcoming(inbox: &Inbox, now: i64) -> Vec<CardRow> {
    collect_rows(inbox, now, usize::MAX)
}

fn collect_rows(inbox: &Inbox, now: i64, limit: usize) -> Vec<CardRow> {
    let Some(today) = local(now).map(|d| d.date_naive()) else {
        return Vec::new();
    };
    let resolver = DeadlineResolver::from_inbox(inbox);
    let mut candidates = Vec::new();
    for item in &inbox.items {
        if item.id <= 0
            || item.closed()
            || item.sample
            || !matches!(item.kind.as_str(), "HOMEWORK" | "EVENT" | "REFERENCE")
            || (item.local_deadline.is_empty()
                && item.general.is_empty()
                && item.due.is_some_and(|due| due < now))
            || !visible(item)
        {
            continue;
        }
        // The Windows card requires an original, even for sync-only items
        // that may independently be eligible for a local tray reminder.
        let Some(evidence) = item.evidence.iter().find(|e| !e.approximate) else {
            continue;
        };
        if evidence.key.trim().is_empty() {
            continue;
        }
        let Some(mut date) = eligible(item, resolver.effective(item)) else {
            continue;
        };
        if date.approximate {
            continue;
        }
        if let Some(time) = date.time {
            if time < now {
                continue;
            }
            // A device may have switched zones since a correction was saved.
            if !item.local_deadline.is_empty() {
                let Some(local_due) = local(time) else {
                    continue;
                };
                date.day = local_due.date_naive();
            }
        } else if date.day < today {
            continue;
        }
        candidates.push((item, evidence.key.as_str(), date));
    }

    // A stated 23:59:59.999 still precedes an unspecified time that day.
    // Evidence keys are opaque. Java compares text as UTF-16 code units.
    candidates.sort_unstable_by(|(a, ka, da), (b, kb, db)| {
        (da.day, da.time.is_none(), da.time, a.id)
            .cmp(&(db.day, db.time.is_none(), db.time, b.id))
            .then_with(|| ka.encode_utf16().cmp(kb.encode_utf16()))
            .then_with(|| a.title.encode_utf16().cmp(b.title.encode_utf16()))
    });

    let mut rows = Vec::with_capacity(limit.min(candidates.len()));
    let mut ids = HashSet::new();
    let mut keys = HashSet::new();
    for (item, key, deadline) in candidates {
        if ids.contains(&item.id) || keys.contains(key) {
            continue;
        }
        let display = resolver.rules.display_on(item, Some(deadline.day));
        let title = display
            .title
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ");
        if title.is_empty() {
            continue;
        }
        ids.insert(item.id);
        keys.insert(key);
        let urgent = match deadline.time {
            Some(time) => time.saturating_sub(now) <= DAY,
            None => deadline.day == today,
        };
        rows.push(CardRow {
            id: item.id,
            evidence_key: key.to_owned(),
            course: easyddl_ingest::course_caption(item, &display.title)
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" "),
            all_day: easyddl_dates::all_day(item).is_some(),
            title,
            kind: item.kind.clone(),
            deadline,
            deadline_label: card(deadline, now, false).time,
            urgent,
            can_submit: can_submit(item),
        });
        if rows.len() == limit {
            break;
        }
    }
    rows
}

/// Complete hours for a precise deadline. Calendar days for a date without
/// a time, so the card never invents a midnight or 23:59 deadline.
pub fn countdown(rows: &[CardRow], now: i64) -> String {
    let Some(first) = rows.first() else {
        return String::new();
    };
    let deadline = first.deadline;
    if deadline.approximate {
        return String::new();
    }
    if let Some(time) = deadline.exact_time() {
        if time < now {
            return String::new();
        }
        let hours = time.saturating_sub(now) / HOUR;
        return match hours {
            0 => "不到1小时".into(),
            1..24 => format!("{hours}小时"),
            _ => format!("{}天{}小时", hours / 24, hours % 24),
        };
    }
    let Some(today) = local(now).map(|d| d.date_naive()) else {
        return String::new();
    };
    match deadline.day.signed_duration_since(today).num_days() {
        days if days < 0 => String::new(),
        0 => "今天".into(),
        days => format!("{days}天"),
    }
}

/// Next point when visible text, urgency or membership may change. Calendar
/// labels roll over at local midnight even if all reminders are muted.
pub fn next_card_change(rows: &[CardRow], now: i64) -> Option<i64> {
    rows.first()?;
    let today = local(now)?.date_naive();
    let mut next = Date::date_only(today).order().checked_add(1)?;
    for (index, row) in rows.iter().enumerate() {
        let Some(at) = row.deadline.exact_time() else {
            continue;
        };
        let left = at.saturating_sub(now);
        if index == 0 && left >= HOUR {
            // At exactly two hours the text is still "2小时". It changes
            // one millisecond later, not at the top of the wall-clock hour.
            next = next.min(now.saturating_add(left % HOUR + 1));
        }
        if left > DAY {
            next = next.min(at.saturating_sub(DAY));
        }
        // At the exact deadline the item remains on the card. Avoid
        // requesting the same timer again when it fires at that instant.
        next = next.min(at.max(now.saturating_add(1)));
    }
    Some(next)
}
