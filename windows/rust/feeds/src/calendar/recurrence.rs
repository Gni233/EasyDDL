//! Calendar recurrence rules are expanded in the event's time zone, never by
//! adding 24-hour durations. Unsupported selectors cannot prove a deletion.
use super::{Start, Window};
use chrono::{Datelike, Days, NaiveDate, Weekday};
use std::collections::{BTreeMap, BTreeSet};

fn weekday(name: &str) -> Option<Weekday> {
    match name {
        "MO" => Some(Weekday::Mon),
        "TU" => Some(Weekday::Tue),
        "WE" => Some(Weekday::Wed),
        "TH" => Some(Weekday::Thu),
        "FR" => Some(Weekday::Fri),
        "SA" => Some(Weekday::Sat),
        "SU" => Some(Weekday::Sun),
        _ => None,
    }
}

fn numbers(value: Option<&&str>, min: i32, max: i32) -> Option<BTreeSet<i32>> {
    let mut values = BTreeSet::new();
    if let Some(list) = value {
        for token in list.split(',') {
            let n = token.parse::<i32>().ok()?;
            if n == 0 || !(min..=max).contains(&n) {
                return None;
            }
            values.insert(n);
        }
    }
    Some(values)
}

#[derive(Debug)]
struct Rule<'a> {
    freq: &'a str,
    interval: i32,
    count: Option<i32>,
    until: Option<Start>,
    days: Vec<(i32, Weekday)>,
    months: BTreeSet<i32>,
    month_days: BTreeSet<i32>,
    week: Weekday,
}

impl<'a> Rule<'a> {
    fn parse(raw: &'a str, start: Start) -> Option<Self> {
        let mut options = BTreeMap::new();
        for entry in raw.split(';') {
            let (name, value) = entry.split_once('=')?;
            if !matches!(
                name,
                "FREQ"
                    | "INTERVAL"
                    | "COUNT"
                    | "UNTIL"
                    | "BYDAY"
                    | "BYMONTHDAY"
                    | "BYMONTH"
                    | "WKST"
            ) || options.insert(name, value).is_some()
            {
                return None;
            }
        }
        let freq = *options.get("FREQ")?;
        if !matches!(freq, "DAILY" | "WEEKLY" | "MONTHLY" | "YEARLY")
            || (freq == "WEEKLY" && options.contains_key("BYMONTHDAY"))
        {
            return None;
        }
        let count = match options.get("COUNT") {
            Some(value) => Some(value.parse::<i32>().ok().filter(|&c| c > 0)?),
            None => None,
        };
        let interval = options
            .get("INTERVAL")
            .unwrap_or(&"1")
            .parse::<i32>()
            .ok()
            .filter(|&n| n > 0)?;
        let until = match options.get("UNTIL") {
            Some(value) if count.is_none() => Some(Start::parse(value, "", start.zone)?),
            Some(_) => return None,
            None => None,
        };
        let mut days = Vec::new();
        if let Some(raw) = options.get("BYDAY") {
            for value in raw.split(',') {
                if !value.is_ascii() || value.len() < 2 || days.len() >= 70 {
                    return None;
                }
                let (prefix, day) = value.split_at(value.len() - 2);
                let ordinal = if prefix.is_empty() {
                    0
                } else {
                    if !(freq == "MONTHLY" || freq == "YEARLY" && options.contains_key("BYMONTH")) {
                        return None;
                    }
                    prefix
                        .parse::<i32>()
                        .ok()
                        .filter(|&n| n != 0 && (-5..=5).contains(&n))?
                };
                days.push((ordinal, weekday(day)?));
            }
        }
        Some(Self {
            freq,
            interval,
            count,
            until,
            days,
            months: numbers(options.get("BYMONTH"), 1, 12)?,
            month_days: numbers(options.get("BYMONTHDAY"), -31, 31)?,
            week: weekday(options.get("WKST").unwrap_or(&"MO"))?,
        })
    }

    fn matches(&self, day: NaiveDate, base: NaiveDate) -> bool {
        let distance = day.signed_duration_since(base).num_days() as i32;
        let offset = match self.freq {
            "DAILY" => distance,
            "WEEKLY" => (distance + base.weekday().days_since(self.week) as i32) / 7,
            "MONTHLY" => (day.year() - base.year()) * 12 + day.month() as i32 - base.month() as i32,
            _ => day.year() - base.year(),
        };
        if offset % self.interval != 0 {
            return false;
        }
        if !self.months.is_empty() && !self.months.contains(&(day.month() as i32)) {
            return false;
        }
        if self.freq == "YEARLY"
            && self.months.is_empty()
            && self.month_days.is_empty()
            && self.days.is_empty()
            && day.month() != base.month()
        {
            return false;
        }
        let d = day.day() as i32;
        let last = day
            .with_day(1)
            .and_then(|start| start.checked_add_months(chrono::Months::new(1)))
            .and_then(|date| date.pred_opt())
            .map(|v| v.day() as i32)
            .unwrap_or(31);
        if !self.days.is_empty()
            && !self.days.iter().any(|&(number, weekday)| {
                day.weekday() == weekday
                    && (number == 0 || number == (d + 6) / 7 || number == -(1 + (last - d) / 7))
            })
        {
            return false;
        }
        if !self.month_days.is_empty()
            && !self.month_days.contains(&d)
            && !self.month_days.contains(&(d - last - 1))
        {
            return false;
        }
        if self.freq == "WEEKLY" && self.days.is_empty() {
            return day.weekday() == base.weekday();
        }
        if matches!(self.freq, "MONTHLY" | "YEARLY")
            && self.month_days.is_empty()
            && self.days.is_empty()
        {
            return day.day() == base.day();
        }
        true
    }
}

/// Returns None on any unhandled rule or exhausted expansion budget. A series
/// can still contribute its explicit DTSTART, EXDATE, RDATE, and overrides.
pub(super) fn expand(
    raw: &str,
    base: Start,
    window: &Window,
    budget: &mut usize,
) -> Option<Vec<Start>> {
    if raw.is_empty() {
        return Some(Vec::new());
    }
    if raw.len() > 8192 {
        return None;
    }
    let upper = raw.to_ascii_uppercase();
    let rule = Rule::parse(&upper, base)?;
    let mut cursor = base.day.succ_opt()?;
    if rule.count.is_none() {
        cursor = cursor.max(window.first.checked_sub_days(Days::new(2))?);
    }
    let last = window.last.checked_add_days(Days::new(2))?;
    let mut result = Vec::new();
    let mut seen = 1;
    while cursor <= last && seen < rule.count.unwrap_or(i32::MAX) {
        *budget = budget.checked_sub(1)?;
        if let Some(start) = base.on(cursor) {
            if rule.until.is_some_and(|end| {
                if end.clock.is_none() {
                    cursor > end.day
                } else {
                    start.millis > end.millis
                }
            }) {
                break;
            }
            if rule.matches(cursor, base.day) {
                seen += 1;
                if window.includes(start) {
                    result.push(start)
                }
            }
        }
        cursor = cursor.succ_opt()?;
    }
    Some(result)
}
