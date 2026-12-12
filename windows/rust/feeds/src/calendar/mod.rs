//! iCalendar snapshots. A missing occurrence closes only after independent,
//! complete confirmation in the same series and observation window.
mod fields;
mod recurrence;

use crate::{cut, key, net::source_url, time::Zone, MAX_BYTES, TOO_BIG, TWO_DAYS};
use chrono::{Days, NaiveDate, NaiveTime};
use easyddl_domain::{Evidence, Fields, Input, Item};
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write;
use url::Url;

const INCOMPLETE: &str = "该地址没有返回完整的 iCalendar 日历。";
const MAX_OUTPUT: usize = 512;
const EXPANSION_BUDGET: usize = 60_000;
const CONFIRMATION_GAP: i64 = 600_000;

#[derive(Debug, Clone)]
pub struct Calendar {
    pub entries: Vec<Input>,
    pub coverage: CalendarCoverage,
}

#[derive(Debug, Clone)]
pub struct CalendarCoverage {
    pub source_key: String,
    pub checked_at: i64,
    pub through: NaiveDate,
    pub present: BTreeSet<String>,
    pub incomplete_series: BTreeSet<String>,
    pub can_check_absences: bool,
    zone: Zone,
}

impl CalendarCoverage {
    pub fn day(&self, when: i64) -> Option<NaiveDate> {
        self.zone.day(when)
    }

    pub fn covers(&self, when: i64) -> bool {
        self.day(when).is_some_and(|day| day <= self.through)
    }

    pub fn summary(&self, count: usize) -> String {
        let mut detail = format!("本次读取 {count} 条日程");
        if !self.incomplete_series.is_empty() {
            let _ = write!(detail, " · {} 组日程待核对", self.incomplete_series.len());
        }
        if !self.can_check_absences {
            detail.push_str(" · 本次仅核对明确更新")
        }
        detail
    }

    pub(crate) fn limited(&self) -> bool {
        !self.can_check_absences || !self.incomplete_series.is_empty()
    }

    /// Returns whether the stored item changed, including the first observation.
    pub fn reconcile(&self, item: &mut Item) -> bool {
        if item.sample || item.kind != "SCHEDULE" {
            return false;
        }
        let general: Vec<&str> = item.general.split('\t').collect();
        let [reference, publisher, decided, calendar, status] = general.as_slice() else {
            return false;
        };
        if matches!(*status, "CANCELLED" | "SOURCE_MISSING") || reference.is_empty() {
            return false;
        }
        let slot: Vec<&str> = calendar.split(':').collect();
        let ["calendar", sequence, day, source, series, missing] = slot.as_slice() else {
            return false;
        };
        if *source != self.source_key {
            return false;
        }
        let Ok(missing) = missing.parse::<i64>() else {
            return false;
        };
        if missing < 0 || self.checked_at < missing {
            return false;
        }
        let present = self.present.contains(*reference);
        let (observed, removed) = if present {
            if missing == 0 {
                return false;
            }
            (0, false)
        } else {
            if !self.can_check_absences
                || series.is_empty()
                || self.incomplete_series.contains(*series)
                || item.closed()
            {
                return false;
            }
            let Some(due) = item.due else { return false };
            let Some(today) = self.zone.day(self.checked_at) else {
                return false;
            };
            let active = if day.is_empty() {
                due > self.checked_at && self.zone.day(due).is_some_and(|d| d <= self.through)
            } else {
                day.parse::<NaiveDate>()
                    .is_ok_and(|d| d > today && d <= self.through)
            };
            if !active {
                return false;
            }
            if missing == 0 {
                (self.checked_at, false)
            } else if self.checked_at.saturating_sub(missing) >= CONFIRMATION_GAP {
                (missing, true)
            } else {
                return false;
            }
        };
        let status = if removed { "SOURCE_MISSING" } else { status };
        item.general=format!("{reference}\t{publisher}\t{decided}\tcalendar:{sequence}:{day}:{source}:{series}:{observed}\t{status}");
        if removed {
            item.done = true;
            item.completed_at = Some(self.checked_at);
        }
        true
    }
}

#[derive(Debug, Clone, Copy)]
struct Start {
    day: NaiveDate,
    clock: Option<NaiveTime>,
    zone: Zone,
    millis: i64,
}

impl Start {
    fn key(self) -> String {
        if self.clock.is_none() {
            self.day.to_string()
        } else {
            self.millis.to_string()
        }
    }
    fn on(self, day: NaiveDate) -> Option<Self> {
        let millis = self
            .zone
            .millis(day.and_time(self.clock.unwrap_or(NaiveTime::MIN)))?;
        Some(Self {
            day,
            millis,
            ..self
        })
    }
    fn display(self, device: Zone) -> String {
        if self.clock.is_none() {
            format!("{} 全天", self.day)
        } else {
            device
                .local(self.millis)
                .map(|v| v.format("%Y-%m-%d %H:%M").to_string())
                .unwrap_or_default()
        }
    }
}

struct Event {
    uid: String,
    start: Option<Start>,
    recurrence: Option<Start>,
    title: String,
    notes: String,
    location: String,
    url: String,
    duration: Option<i64>,
    days: Option<i64>,
    changed: i64,
    sequence: i32,
    cancelled: bool,
    rule: String,
    included: Vec<Start>,
    excluded: Vec<Start>,
    complete: bool,
}

struct Window {
    first: NaiveDate,
    last: NaiveDate,
    device: Zone,
}

impl Window {
    fn includes(&self, at: Start) -> bool {
        let day = if at.clock.is_none() {
            Some(at.day)
        } else {
            self.device.day(at.millis)
        };
        day.is_some_and(|d| d >= self.first && d <= self.last)
    }
}

struct Collector<'a> {
    window: Window,
    name: &'a str,
    address: &'a str,
    publisher: String,
    entries: Vec<Input>,
    coverage: CalendarCoverage,
}

fn series(source: &str, uid: &str) -> String {
    key(&format!("{source}\n{uid}"))
}

impl Collector<'_> {
    fn group(&mut self, mut events: BTreeMap<String, Event>, budget: &mut usize) {
        let base = events.remove("");
        if let Some(event) = base.as_ref() {
            let repeating = !event.rule.is_empty()
                || !event.included.is_empty()
                || !event.excluded.is_empty()
                || !events.is_empty();
            if !repeating {
                self.add(event, None, None, event.start, event.cancelled);
            } else {
                let mut starts = BTreeMap::new();
                if let Some(start) = event.start {
                    starts.insert(start.key(), start);
                    match recurrence::expand(&event.rule, start, &self.window, budget) {
                        Some(values) => {
                            for slot in values {
                                starts.entry(slot.key()).or_insert(slot);
                            }
                        }
                        None => {
                            self.coverage
                                .incomplete_series
                                .insert(series(self.address, &event.uid));
                        }
                    }
                }
                for slot in &event.included {
                    starts.entry(slot.key()).or_insert(*slot);
                }
                for &slot in &event.excluded {
                    starts.remove(&slot.key());
                    if !events.contains_key(&slot.key()) {
                        self.add(event, None, Some(slot), Some(slot), true)
                    }
                }
                for (id, slot) in starts {
                    if !events.contains_key(&id) {
                        self.add(event, None, Some(slot), Some(slot), event.cancelled)
                    }
                }
            }
        }
        for change in events.values() {
            let cancelled = change.cancelled
                || base
                    .as_ref()
                    .is_some_and(|e| e.cancelled && e.sequence >= change.sequence);
            self.add(
                change,
                base.as_ref(),
                change.recurrence,
                change.start.or(change.recurrence),
                cancelled,
            )
        }
    }

    fn add(
        &mut self,
        event: &Event,
        parent: Option<&Event>,
        occurrence: Option<Start>,
        start: Option<Start>,
        cancelled: bool,
    ) {
        let reference = key(&format!(
            "{}\n{}\n{}",
            self.address,
            event.uid,
            occurrence.map(Start::key).unwrap_or_default()
        ));
        self.coverage.present.insert(reference.clone());
        if self.entries.len() >= 4 * MAX_OUTPUT
            || (start.is_none() && !cancelled)
            || (start.is_some()
                && !start.is_some_and(|d| self.window.includes(d))
                && !occurrence.is_some_and(|d| self.window.includes(d)))
        {
            return;
        }
        let fallback = parent.unwrap_or(event);
        let title = if event.title.is_empty() {
            &fallback.title
        } else {
            &event.title
        };
        let title = if title.is_empty() {
            "日程"
        } else {
            title.as_str()
        };
        let notes = if event.notes.is_empty() {
            &fallback.notes
        } else {
            &event.notes
        };
        let location = if event.location.is_empty() {
            &fallback.location
        } else {
            &event.location
        };
        let url = if event.url.is_empty() {
            &fallback.url
        } else {
            &event.url
        };
        let changed = if fallback.cancelled && fallback.sequence >= event.sequence {
            fallback.changed.max(event.changed)
        } else {
            event.changed
        };
        let sequence = if fallback.cancelled {
            event.sequence.max(fallback.sequence)
        } else {
            event.sequence
        };
        let days = event.days.or(fallback.days).unwrap_or_default();
        let duration = event.duration.or(fallback.duration).unwrap_or_default();
        let due = start.map(|s| s.millis);
        let all_day = start.filter(|v| v.clock.is_none()).map(|v| v.day);
        let mut display = title.to_owned();
        let mut extra = Fields::new();
        if let Some(start) = start {
            let _ = write!(display, "\n开始 {}", start.display(self.window.device));
            if let Some(day) = all_day {
                if (2..1000).contains(&days) {
                    if let Some(last) = day.checked_add_days(Days::new(days as u64 - 1)) {
                        let _ = write!(display, "\n至 {last}");
                    }
                }
            } else if (1..=366 * 86_400_000).contains(&duration) {
                if let Some(end) = start.millis.checked_add(duration) {
                    if let Some(clock) = self.window.device.local(end) {
                        let _ = write!(display, "\n结束 {}", clock.format("%Y-%m-%d %H:%M"));
                        extra.insert("end".into(), end.to_string());
                    }
                }
            }
        }
        if !location.is_empty() {
            let _ = write!(display, "\n地点 {location}");
        }
        if !notes.is_empty() {
            let _ = write!(display, "\n{notes}");
        }
        if cancelled {
            display.push_str("\n已取消")
        }
        if !url.is_empty() {
            let _ = write!(display, "\n{url}");
        }
        let body = cut(&display, 11000).to_owned();
        let raw_due = due.map(|d| d.to_string()).unwrap_or_else(|| "null".into());
        let raw_key =
            format!("calendar:{reference}\n{sequence}\n{changed}\n{cancelled}\n{raw_due}\n{body}");
        let now = self.coverage.checked_at;
        let time = if changed > 0 && changed < now.saturating_add(TWO_DAYS) {
            changed
        } else {
            now
        };
        let day = all_day.map(|v| v.to_string()).unwrap_or_default();
        let slot = format!(
            "calendar:{sequence}:{day}:{}:{}:0",
            self.coverage.source_key,
            series(self.address, &event.uid)
        );
        for (k, v) in [
            ("webAddress", self.address),
            ("reference", &reference),
            ("publisher", &self.publisher),
            ("dated", "true"),
            ("article", "true"),
            ("headline", title),
            ("calendar", &slot),
        ] {
            extra.insert(k.into(), v.into());
        }
        self.entries.push(Input {
            evidence: Evidence {
                channel: "WEB".into(),
                origin: self.name.to_owned(),
                body,
                time,
                link: url.clone(),
                key: raw_key,
                ..Evidence::default()
            },
            kind: "SCHEDULE".into(),
            title: cut(title, 160).into(),
            due,
            status: if cancelled { "CANCELLED" } else { "OPEN" }.into(),
            extra,
            ..Input::default()
        });
    }
}

pub(crate) fn looks_like(bytes: &[u8]) -> bool {
    let prefix = &bytes[..128.min(bytes.len())];
    String::from_utf8_lossy(prefix)
        .trim_start_matches('\u{feff}')
        .trim_start()
        .get(..15)
        .is_some_and(|header| header.eq_ignore_ascii_case("BEGIN:VCALENDAR"))
}

/// Parse a local snapshot. IANA names are supported, e.g. Asia/Shanghai.
/// Empty timezone uses the same local clock as the rest of the desktop.
pub fn parse_calendar(
    address: &str,
    body: &[u8],
    now: i64,
    timezone: &str,
) -> Result<Calendar, String> {
    let resource = source_url(address)?;
    let device = Zone::parse(timezone).ok_or("无法识别日历时区。")?;
    read(address.trim(), &resource, body, now, device, true)
}

pub(crate) fn read(
    address: &str,
    resource: &Url,
    body: &[u8],
    now: i64,
    device: Zone,
    snapshot: bool,
) -> Result<Calendar, String> {
    if body.len() > MAX_BYTES {
        return Err(TOO_BIG.into());
    }
    if !looks_like(body) {
        return Err(INCOMPLETE.into());
    }
    let parsed = fields::parse(body, resource, address, device)?;
    let today = device.day(now).ok_or(INCOMPLETE)?;
    let first = today.checked_sub_days(Days::new(7)).ok_or(INCOMPLETE)?;
    let last = today.checked_add_days(Days::new(45)).ok_or(INCOMPLETE)?;
    let mut out = Collector {
        window: Window {
            first,
            last,
            device,
        },
        name: &parsed.name,
        address,
        publisher: resource.origin().ascii_serialization(),
        entries: Vec::new(),
        coverage: CalendarCoverage {
            source_key: key(address),
            checked_at: now,
            through: last,
            present: BTreeSet::new(),
            incomplete_series: parsed.incomplete,
            can_check_absences: snapshot && parsed.auditable,
            zone: device,
        },
    };
    let mut budget = EXPANSION_BUDGET;
    for group in parsed.groups {
        out.group(group, &mut budget)
    }
    out.entries.sort_by_key(|e| e.due);
    if out.entries.len() > MAX_OUTPUT {
        out.coverage.can_check_absences = false;
        out.entries.truncate(MAX_OUTPUT);
    }
    Ok(Calendar {
        entries: out.entries,
        coverage: out.coverage,
    })
}

#[cfg(test)]
mod tests;
