use crate::{date, items::General, local_time};
use chrono::Timelike;
use easyddl_domain::Item;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;

fn kind_label(kind: &str) -> &'static str {
    match kind {
        "RECEIVED" => "新收录",
        "RESCHEDULED" => "改期",
        "CANCELLED" => "取消",
        "REOPENED" => "恢复",
        "SOURCE_MISSING" => "日历未显示",
        "SUBMITTED" => "已提交",
        "APPROVAL_CONFIRMED" => "审批通过",
        "MANUAL_REOPENED_APPROVAL" => "已恢复待办",
        "NOTICE_SPLIT" => "已分开收录作业",
        "NOTICE_STATUS_CHOSEN" => "已调整通知处理状态",
        _ => "",
    }
}

fn source_label(source: &str) -> &'static str {
    match source {
        "QQ" => "QQ",
        "WECHAT" => "微信",
        "CHAOXING" => "学习通",
        "WEB" => "网页",
        "APP" => "应用通知",
        "IMPORT" => "手动导入",
        _ => "",
    }
}

fn valid_moment(value: &str) -> Option<String> {
    if value == "P" {
        return Some("P".to_owned());
    }
    if let Some(value) = value.strip_prefix('T') {
        return value.parse::<i64>().ok().map(|ts| format!("T{ts}"));
    }
    let day = value.strip_prefix(['A', 'D'])?;
    date(day).map(|_| value.to_owned())
}

/// Format Java AgendaActivity.Moment, preserving date-only and all-day intent.
pub fn display_moment(value: &str) -> String {
    if value == "P" {
        return "新截止待公布".into();
    }
    if let Some(day) = value.strip_prefix('A').and_then(date) {
        return format!("{day} 全天");
    }
    if let Some(day) = value.strip_prefix('D').and_then(date) {
        return format!("{day}（时刻待确认）");
    }
    let Some(time) = value
        .strip_prefix('T')
        .and_then(|s| s.parse().ok())
        .and_then(local_time)
    else {
        return String::new();
    };
    let format = if time.second() == 0 {
        "%Y-%m-%d %H:%M"
    } else {
        "%Y-%m-%d %H:%M:%S"
    };
    time.format(format).to_string()
}

fn moment(item: &Item, general: General) -> Option<String> {
    if general.status == "DEADLINE_PENDING" {
        return Some("P".into());
    }
    if let Some(day) = general.all_day {
        return Some(format!("A{day}"));
    }
    if let Some(at) = item.due {
        return Some(format!("T{at}"));
    }
    general.deadline_day.map(|d| format!("D{d}"))
}

#[derive(Clone, Debug, Eq, PartialEq, Ord, PartialOrd, Hash, Serialize, Deserialize)]
pub struct ActivityKey {
    pub kind: String,
    pub source: String,
    pub at: i64,
}

impl ActivityKey {
    pub fn new(kind: &str, source: &str, at: i64) -> Self {
        Self {
            kind: kind.to_owned(),
            source: source.to_owned(),
            at,
        }
    }
    pub fn label(&self) -> &'static str {
        kind_label(&self.kind)
    }
    pub fn encode(&self) -> String {
        format!("{}:{}:{}", self.kind, self.source, self.at)
    }
    pub fn stored(value: &str) -> Option<Self> {
        let mut parts = value.split(':');
        let key = Self::new(parts.next()?, parts.next()?, parts.next()?.parse().ok()?);
        (parts.next().is_none() && key.valid()).then_some(key)
    }
    fn valid(&self) -> bool {
        self.at > 0 && !self.label().is_empty() && !source_label(&self.source).is_empty()
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct Activity {
    pub kind: String,
    pub source: String,
    pub at: i64,
    /// Java wire values: T<millis>, A<date>, D<date>, P (pending), or None.
    pub before: Option<String>,
    pub after: Option<String>,
}

impl Activity {
    pub fn new(kind: &str, source: &str, at: i64) -> Self {
        Self {
            kind: kind.into(),
            source: source.into(),
            at,
            before: None,
            after: None,
        }
    }
    pub fn key(&self) -> ActivityKey {
        ActivityKey::new(&self.kind, &self.source, self.at)
    }
    pub fn label(&self) -> &'static str {
        kind_label(&self.kind)
    }
    pub fn source_label(&self) -> &'static str {
        source_label(&self.source)
    }
    pub fn appears_in_updates(&self) -> bool {
        matches!(
            self.kind.as_str(),
            "RESCHEDULED" | "CANCELLED" | "REOPENED" | "SOURCE_MISSING" | "RECEIVED"
        )
    }
    pub fn protects_approval(&self) -> bool {
        matches!(
            self.kind.as_str(),
            "APPROVAL_CONFIRMED" | "MANUAL_REOPENED_APPROVAL"
        )
    }

    pub fn change(&self) -> String {
        let before = self
            .before
            .as_deref()
            .map(display_moment)
            .unwrap_or_default();
        let after = self
            .after
            .as_deref()
            .map(display_moment)
            .unwrap_or_default();
        if !before.is_empty() && !after.is_empty() && self.before != self.after {
            return format!("{before} → {after}");
        }
        if self.after.as_deref() == Some("P") {
            return after;
        }
        if self.kind == "RESCHEDULED" && !after.is_empty() {
            return format!("改至 {after}");
        }
        String::new()
    }

    pub fn description(&self) -> String {
        let day = local_time(self.at)
            .map(|t| format!("{} · ", t.date_naive()))
            .unwrap_or_default();
        let mut text = format!("{day}{} · {}", self.label(), self.source_label());
        let change = self.change();
        if !change.is_empty() {
            text.push('\n');
            text.push_str(&change);
        }
        text
    }

    pub fn encode(&self) -> String {
        let mut line = format!("{}\t{}\t{}", self.kind, self.source, self.at);
        if self.before.is_some() || self.after.is_some() {
            line.push('\t');
            line.push_str(
                &self
                    .before
                    .as_deref()
                    .and_then(valid_moment)
                    .unwrap_or_default(),
            );
            line.push('\t');
            line.push_str(
                &self
                    .after
                    .as_deref()
                    .and_then(valid_moment)
                    .unwrap_or_default(),
            );
        }
        line
    }

    pub fn stored(line: &str) -> Option<Self> {
        let mut parts = line.split('\t');
        let kind = parts.next()?;
        let source = parts.next()?;
        let at = parts.next()?.parse().ok()?;
        if kind == "RECEIVED"
            || at <= 0
            || kind_label(kind).is_empty()
            || source_label(source).is_empty()
        {
            return None;
        }
        let mut event = Self::new(kind, source, at);
        if let Some(before) = parts.next() {
            event.before = valid_moment(before);
            event.after = valid_moment(parts.next()?);
            if parts.next().is_some() {
                return None;
            }
        }
        Some(event)
    }
}

pub fn activity(item: &Item) -> Vec<Activity> {
    item.extra
        .get("activity")
        .map(|s| s.lines().filter_map(Activity::stored).collect())
        .unwrap_or_default()
}

pub fn activity_answer(item: &Item, key: Option<&ActivityKey>) -> Option<Activity> {
    match key {
        Some(key) if key.kind == "RECEIVED" && key.valid() => {
            Some(Activity::new(&key.kind, &key.source, key.at))
        }
        Some(key) => activity(item).into_iter().find(|e| e.key() == *key),
        None => activity(item).into_iter().max_by_key(|e| e.at),
    }
}

/// Append without disturbing unknown optional lines from future versions.
/// This low-level helper does not increment the inbox update sequence.
/// Use mark_changes when the surrounding capture finishes.
pub fn record_activity(item: &mut Item, event: Activity) -> bool {
    let key = event.key();
    if !key.valid() || event.kind == "RECEIVED" || activity(item).iter().any(|e| e.key() == key) {
        return false;
    }
    let raw = item.extra.entry("activity".to_owned()).or_default();
    if !raw.is_empty() && !raw.ends_with('\n') {
        raw.push('\n');
    }
    raw.push_str(&event.encode());
    true
}

fn last(item: &Item, kind: &str, source: &str) -> i64 {
    activity(item)
        .iter()
        .filter(|e| e.kind == kind && e.source == source)
        .map(|e| e.at)
        .max()
        .unwrap_or(0)
}
pub fn last_manual_reopen(item: &Item) -> i64 {
    last(item, "MANUAL_REOPENED_APPROVAL", "APP")
}
pub fn last_course_reopen(item: &Item) -> i64 {
    last(item, "REOPENED", "CHAOXING")
}
pub use last_course_reopen as last_reopen;
pub fn last_course_submission(item: &Item) -> i64 {
    last(item, "SUBMITTED", "CHAOXING")
}

/// Distinguish a change to a publisher's schedule from a local correction.
/// This also handles a change from a precise clock to a day or to "pending".
pub fn transition(before: &Item, after: &Item, source: &str, at: i64) -> Option<Activity> {
    if at <= 0 || after.sample || source_label(source).is_empty() {
        return None;
    }
    let previous = General::read(before);
    let current = General::read(after);
    let moved = before.due != after.due
        || previous.all_day != current.all_day
        || previous.deadline_day != current.deadline_day;
    let changed = previous.status != current.status;
    let kind = match current.status {
        "CANCELLED" | "SOURCE_MISSING" if changed => current.status,
        "CANCELLED" | "SOURCE_MISSING" => return None,
        "REOPENED" if changed => "REOPENED",
        "REOPENED" | "RESCHEDULED" if moved => "RESCHEDULED",
        "DEADLINE_PENDING" if changed => "RESCHEDULED",
        "OPEN" if previous.calendar && current.calendar && moved => "RESCHEDULED",
        "OPEN"
            if after.kind == "HOMEWORK"
                && moved
                && after.due.is_some()
                && !after.attention
                && (after.amended || before.due.is_some()) =>
        {
            "RESCHEDULED"
        }
        _ => return None,
    };
    let mut event = Activity::new(kind, source, at);
    if (moved || current.status == "DEADLINE_PENDING") && matches!(kind, "RESCHEDULED" | "REOPENED")
    {
        event.before = moment(before, previous);
        event.after = moment(after, current);
    }
    Some(event)
}

/// An explicit event supplied by the ingestion service carries more precise
/// provenance than a comparison of the two final snapshots can infer.
pub(crate) fn inferred(
    before: &Item,
    after: &Item,
    now: i64,
    explicit: &[Activity],
) -> Vec<Activity> {
    let mut events = Vec::new();
    if after.sample {
        return events;
    }
    if before.submitted != after.submitted && after.kind == "HOMEWORK" {
        let kind = if after.submitted {
            "SUBMITTED"
        } else {
            "REOPENED"
        };
        if !explicit
            .iter()
            .any(|e| e.kind == kind && e.source == "CHAOXING")
        {
            let at = if after.submitted {
                after.completed_at.unwrap_or(now)
            } else {
                now
            };
            if at > 0 {
                events.push(Activity::new(kind, "CHAOXING", at));
            }
        }
    }
    if before.due == after.due && before.general == after.general
        || explicit.iter().any(Activity::appears_in_updates)
    {
        return events;
    }
    let previous = General::read(before);
    let current = General::read(after);
    let original_keys: HashSet<_> = before.evidence.iter().map(|e| &e.key).collect();
    let added = after
        .evidence
        .iter()
        .filter(|e| !e.approximate && !original_keys.contains(&e.key))
        .max_by_key(|e| e.time);
    let source = if current.calendar || current.status == "SOURCE_MISSING" {
        "WEB"
    } else {
        added
            .or_else(|| after.latest())
            .map(|e| e.channel.as_str())
            .unwrap_or("IMPORT")
    };
    let publisher_time = previous.status == "DEADLINE_PENDING"
        || previous.deadline_day.is_some()
        || current.status == "DEADLINE_PENDING"
        || current.deadline_day.is_some()
        || after.kind != "EVENT" && after.general.contains("\tarticle\t");
    let at = if source == "WEB" && !publisher_time {
        now
    } else {
        added
            .map(|e| e.time)
            .filter(|at| *at > 0)
            .or_else(|| (current.decided_at > previous.decided_at).then_some(current.decided_at))
            .or_else(|| (after.updated > before.updated).then_some(after.updated))
            .unwrap_or(now)
    };
    if let Some(event) = transition(before, after, source, at) {
        events.push(event);
    }
    events
}
