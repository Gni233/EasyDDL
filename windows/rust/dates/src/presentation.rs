use super::{all_day, awaiting_deadline, corrected, local_at, source_closed, Date, DAY_MS};
use chrono::{Datelike, NaiveDate, Timelike};
pub use easyddl_domain::DeadlineStatus;
use easyddl_domain::Item;

pub const APPROXIMATE_BASIS: &str = "根据倒计时估算";
pub const APPROXIMATE_REMINDER: &str = "估算时间不会安排截止提醒，可校正截止时间。";
pub const DATE_ONLY_REMINDER: &str = "没有具体时刻，暂不安排提前提醒，可校正截止时间。";
pub const PAST_REMINDER: &str = "截止时间已过，不再安排提醒。";
pub const MISSING_REMINDER: &str = "还没有可用的截止时间，暂不安排提醒。";
pub const TIME_PENDING: &str = "时刻待确认";
pub const WAITING_FOR_DATE: &str = "时间待确认";
pub const CONFLICTING_DEADLINE: &str = "截止时间待核对";
pub const APP_DEADLINE_CONFLICT: &str = "原文给出的截止时间不一致。可展开原文核对。";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Card {
    pub time: String,
    pub remaining: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Row {
    pub time: String,
    pub note: String,
}

/// Stable addressing for the nearest deadline even after filtering or sorting.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    pub id: i64,
    pub evidence_key: String,
    pub activity: String,
    pub deadline: Date,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Nearest {
    pub entry: Entry,
    pub summary: String,
}

pub fn eligible(item: &Item, date: Option<Date>) -> Option<Date> {
    if item.attention && corrected(item).is_none()
        || source_closed(item)
        || awaiting_deadline(item)
        || matches!(item.kind.as_str(), "SCHEDULE" | "OTHER")
    {
        return None;
    }
    all_day(item).map(Date::date_only).or(date)
}

pub fn label(day: NaiveDate, today: NaiveDate) -> String {
    match (day - today).num_days() {
        0 => "今天".into(),
        1 => "明天".into(),
        -1 => "昨天".into(),
        _ => format!("{}月{}日", day.month(), day.day()),
    }
}

pub fn upcoming_soon(ms: Option<i64>, now: i64) -> bool {
    ms.is_some_and(|time| time >= now && time.saturating_sub(now) <= DAY_MS)
}

pub fn deadline_status(item: &Item, date: Option<Date>, now: i64) -> DeadlineStatus {
    use DeadlineStatus::*;
    if source_closed(item) {
        return Past;
    }
    if awaiting_deadline(item) && corrected(item).is_none() {
        return Undated;
    }
    let Some(date) = all_day(item).map(Date::date_only).or(date) else {
        return Undated;
    };
    let (past, soon) = if let Some(ms) = date.exact_time() {
        (ms < now, upcoming_soon(Some(ms), now))
    } else if let Some(today) = local_at(now).map(|d| d.date()) {
        (date.day < today, date.day == today)
    } else {
        return Undated;
    };
    if past {
        Past
    } else if item.closed() {
        Completed
    } else if soon {
        Urgent
    } else {
        Future
    }
}

pub fn display(date: Option<Date>) -> String {
    let Some(date) = date else {
        return WAITING_FOR_DATE.into();
    };
    let Some(time) = date.time.and_then(local_at) else {
        return format!("{} · {TIME_PENDING}", date.day);
    };
    let pattern = if time.second() == 0 {
        "%Y-%m-%d %H:%M"
    } else {
        "%Y-%m-%d %H:%M:%S"
    };
    let prefix = if date.approximate { "约 " } else { "" };
    format!("{prefix}{}", time.format(pattern))
}

fn describe(date: Date, now: i64, evening: bool, mark: bool) -> String {
    let Some(today) = local_at(now).map(|d| d.date()) else {
        return display(Some(date));
    };
    let mut day = label(date.day, today);
    let Some(time) = date.time.and_then(local_at) else {
        if mark && date.approximate {
            day.push_str("（估算）");
        }
        return day;
    };
    if evening && date.day == today && time.hour() >= 18 {
        day = "今晚".into();
    }
    let separator = if mark && date.approximate {
        "约 "
    } else {
        " "
    };
    format!("{day}{separator}{}", time.format("%H:%M"))
}

fn nearest_caption(date: Date, now: i64) -> String {
    let noun = if date.time.is_none() {
        "日期"
    } else {
        "时间"
    };
    let verb = if date.approximate { "约为" } else { "是" };
    format!(
        "最近的截止{noun}{verb}{}。",
        describe(date, now, true, false)
    )
}

pub fn nearest(dates: &[Date], now: i64) -> String {
    dates
        .iter()
        .copied()
        .filter(|d| d.order() >= now)
        .min_by_key(|d| d.order())
        .map(|d| nearest_caption(d, now))
        .unwrap_or_default()
}

/// Callers supply eligible active entries. Past and unaddressable entries are ignored.
pub fn nearest_item(entries: &[Entry], now: i64) -> Option<Nearest> {
    let entry = entries
        .iter()
        .filter(|e| e.id > 0 && e.deadline.order() >= now)
        .min_by_key(|e| (e.deadline.order(), e.id, &e.evidence_key, &e.activity))?;
    Some(Nearest {
        entry: entry.clone(),
        summary: nearest_caption(entry.deadline, now),
    })
}

fn remaining(date: Date, now: i64, urgent: bool) -> String {
    let Some(ms) = date
        .exact_time()
        .filter(|&ms| urgent && upcoming_soon(Some(ms), now))
    else {
        return String::new();
    };
    let minutes = (ms - now + 59_999) / 60_000;
    match minutes {
        0 => "即将截止".into(),
        1..=59 => format!("剩余 {minutes} 分钟"),
        _ => format!("剩余 {} 小时", minutes / 60),
    }
}

pub fn card(date: Date, now: i64, urgent: bool) -> Card {
    Card {
        time: describe(date, now, false, true),
        remaining: remaining(date, now, urgent),
    }
}

pub fn row(date: Date, now: i64, urgent: bool) -> Row {
    let today = local_at(now).map(|d| d.date());
    let day = today
        .map(|today| label(date.day, today))
        .unwrap_or_else(|| date.day.to_string());
    let Some(clock) = date.time.and_then(local_at) else {
        return Row {
            time: day,
            note: TIME_PENDING.into(),
        };
    };
    let prefix = if date.approximate { "约 " } else { "" };
    let time = format!("{prefix}{}", clock.format("%H:%M"));
    let remaining = remaining(date, now, urgent);
    let note = if remaining.is_empty() {
        day
    } else if time == "23:59" && Some(date.day) == today {
        "今晚截止".into()
    } else {
        remaining
    };
    Row { time, note }
}

pub fn reminder_notice(date: Option<Date>, now: i64) -> &'static str {
    match date {
        None => MISSING_REMINDER,
        Some(Date { time: None, .. }) => DATE_ONLY_REMINDER,
        Some(Date {
            approximate: true, ..
        }) => APPROXIMATE_REMINDER,
        Some(Date { time: Some(ms), .. }) if ms <= now => PAST_REMINDER,
        _ => "",
    }
}
