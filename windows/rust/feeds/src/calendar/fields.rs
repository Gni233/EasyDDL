use super::{series, Event, Start, INCOMPLETE};
use crate::{cut, net::link, time::Zone};
use chrono::{NaiveDate, NaiveDateTime};
use std::collections::{BTreeMap, BTreeSet};
use url::Url;

#[derive(Clone, Copy)]
struct Property<'a> {
    args: &'a str,
    value: &'a str,
}

impl<'a> Property<'a> {
    fn parameter(self, key: &str) -> &'a str {
        self.args
            .split(';')
            .filter_map(|s| s.split_once('='))
            .find(|(k, _)| k.eq_ignore_ascii_case(key))
            .map(|(_, value)| value.trim_matches('"'))
            .unwrap_or_default()
    }
    fn start(self, zone: Zone) -> Option<Start> {
        Start::parse(self.value.trim(), self.parameter("TZID"), zone)
    }
}

impl Start {
    pub(super) fn parse(value: &str, tz: &str, device: Zone) -> Option<Self> {
        if value.len() == 8 && value.bytes().all(|b| b.is_ascii_digit()) {
            let day = NaiveDate::parse_from_str(value, "%Y%m%d").ok()?;
            let millis = device.millis(day.and_hms_opt(0, 0, 0)?)?;
            return Some(Self {
                day,
                clock: None,
                zone: device,
                millis,
            });
        }
        let (raw, zone) = if let Some(v) = value.strip_suffix('Z') {
            (v, Zone::Named(chrono_tz::UTC))
        } else if tz.is_empty() {
            (value, device)
        } else {
            (value, Zone::parse(tz.trim_start_matches('/'))?)
        };
        if raw.len() != 15 || !raw.is_ascii() {
            return None;
        }
        let at = NaiveDateTime::parse_from_str(raw, "%Y%m%dT%H%M%S").ok()?;
        let millis = zone.millis(at)?;
        Some(Self {
            day: at.date(),
            clock: Some(at.time()),
            zone,
            millis,
        })
    }
}

fn property(line: &str) -> Option<(String, Property<'_>)> {
    let mut quoted = false;
    for (i, b) in line.bytes().enumerate() {
        if b == b'"' {
            quoted = !quoted
        }
        if b != b':' || quoted {
            continue;
        }
        let head = &line[..i];
        let (name, args) = head.split_once(';').unwrap_or((head, ""));
        if name.is_empty() || name.len() > 128 || !name.is_ascii() {
            return None;
        }
        return Some((
            name.to_ascii_uppercase(),
            Property {
                args,
                value: &line[i + 1..],
            },
        ));
    }
    None
}

fn unescape(value: &str) -> String {
    let mut result = String::new();
    let mut chars = value.chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            result.push(match chars.next() {
                Some('n' | 'N') => '\n',
                Some(ch) => ch,
                None => '\\',
            })
        } else if c == '\t' || !c.is_control() {
            result.push(c);
        }
    }
    result.trim().to_owned()
}

#[derive(Default)]
struct Fields<'a>(BTreeMap<String, Vec<Property<'a>>>);

impl<'a> Fields<'a> {
    fn get(&self, key: &str) -> &[Property<'a>] {
        self.0.get(key).map(Vec::as_slice).unwrap_or_default()
    }
    fn first(&self, key: &str) -> Option<Property<'a>> {
        self.get(key).first().copied()
    }
    fn value(&self, key: &str) -> &'a str {
        self.first(key).map(|p| p.value).unwrap_or_default()
    }
    fn text(&self, key: &str, limit: usize) -> String {
        cut(&unescape(self.value(key)), limit).to_owned()
    }
    fn start(&self, key: &str, device: Zone) -> Result<Option<Start>, ()> {
        self.first(key)
            .map(|x| x.start(device).ok_or(()))
            .transpose()
    }
    fn dates(&self, key: &str, device: Zone, complete: &mut bool) -> Vec<Start> {
        let mut output = Vec::new();
        for field in self.get(key) {
            let tz = field.parameter("TZID");
            for date in field.value.split(',') {
                if let Some(start) = Start::parse(date.trim(), tz, device) {
                    output.push(start)
                } else {
                    *complete = false
                }
            }
        }
        output
    }

    fn event(&self, uid: &str, device: Zone, resource: &Url) -> Result<Event, ()> {
        let cancelled = self.value("STATUS").eq_ignore_ascii_case("CANCELLED");
        if self
            .first("RECURRENCE-ID")
            .is_some_and(|p| !p.parameter("RANGE").is_empty())
        {
            return Err(());
        }
        let start = self.start("DTSTART", device)?;
        let recurrence = self.start("RECURRENCE-ID", device)?;
        let end = self.start("DTEND", device)?;
        if start.is_none() && !cancelled {
            return Err(());
        }
        let mut days = None;
        let mut duration = None;
        match (start, end) {
            (Some(a), Some(b)) if a.clock.is_none() && b.clock.is_none() => {
                days = Some((b.day - a.day).num_days())
            }
            (Some(a), Some(b)) if a.clock.is_some() && b.clock.is_some() => {
                duration = Some(b.millis - a.millis)
            }
            (_, None) if !self.value("DURATION").is_empty() => {
                let length = parse_duration(self.value("DURATION")).ok_or(())?;
                if start.is_some_and(|s| s.clock.is_none()) {
                    days = Some(length / 86_400_000)
                } else {
                    duration = Some(length)
                }
            }
            _ => {}
        }
        let changed = self
            .start("LAST-MODIFIED", Zone::Named(chrono_tz::UTC))?
            .or_else(|| {
                self.first("DTSTAMP")
                    .and_then(|x| x.start(Zone::Named(chrono_tz::UTC)))
            })
            .map(|s| s.millis)
            .unwrap_or_default();
        let sequence = match self.value("SEQUENCE") {
            "" => 0,
            raw => raw.parse::<i32>().map_err(|_| ())?.max(0),
        };
        let mut complete = [
            "RRULE",
            "DTSTART",
            "DTEND",
            "RECURRENCE-ID",
            "SEQUENCE",
            "STATUS",
        ]
        .iter()
        .all(|name| self.get(name).len() <= 1)
            && self.get("EXRULE").is_empty();
        let included = self.dates("RDATE", device, &mut complete);
        let excluded = self.dates("EXDATE", device, &mut complete);
        let event_url = self.value("URL").trim();
        let url = if event_url
            .get(..8)
            .is_some_and(|s| s.eq_ignore_ascii_case("https://"))
        {
            link(resource, event_url)
                .map(String::from)
                .unwrap_or_default()
        } else {
            String::new()
        };
        Ok(Event {
            uid: uid.into(),
            start,
            recurrence,
            title: re!(r"[\t\n]+")
                .replace_all(&self.text("SUMMARY", 500), " ")
                .into_owned(),
            notes: self.text("DESCRIPTION", 11000),
            location: self.text("LOCATION", 11000),
            url,
            duration,
            days,
            changed,
            sequence,
            cancelled,
            rule: self.value("RRULE").to_owned(),
            included,
            excluded,
            complete,
        })
    }
}

fn parse_duration(raw: &str) -> Option<i64> {
    if raw.len() > 48 {
        return None;
    }
    let values = re!(r"(?i)^\+?P(?:(\d+)W|(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?)$")
        .captures(raw)?;
    if !raw.contains(|c: char| c.is_ascii_digit()) {
        return None;
    }
    let mut ms = 0i64;
    for (index, factor) in [604_800_000, 86_400_000, 3_600_000, 60_000, 1000]
        .into_iter()
        .enumerate()
    {
        if let Some(s) = values.get(index + 1) {
            ms = ms.checked_add(s.as_str().parse::<i64>().ok()?.checked_mul(factor)?)?;
        }
    }
    Some(ms)
}

pub(super) struct Parsed {
    pub name: String,
    pub groups: Vec<BTreeMap<String, Event>>,
    pub incomplete: BTreeSet<String>,
    pub auditable: bool,
}

// RFC 5545 folds octets, and a producer can even split an UTF-8 code point.
fn unfold(input: &[u8]) -> String {
    let mut bytes = Vec::with_capacity(input.len());
    let mut index = 0;
    while index < input.len() {
        let ch = input[index];
        index += 1;
        if matches!(ch, b'\r' | b'\n') {
            if ch == b'\r' && input.get(index) == Some(&b'\n') {
                index += 1
            }
            if matches!(input.get(index), Some(b' ' | b'\t')) {
                index += 1;
                continue;
            }
            bytes.push(b'\n')
        } else {
            bytes.push(ch)
        }
    }
    String::from_utf8_lossy(&bytes).into_owned()
}

pub(super) fn parse(
    body: &[u8],
    resource: &Url,
    address: &str,
    device: Zone,
) -> Result<Parsed, String> {
    let unfolded = unfold(body.strip_prefix(b"\xef\xbb\xbf").unwrap_or(body));
    let mut finished = false;
    let mut complete = !unfolded.contains('\u{fffd}');
    let mut components = Vec::new();
    let mut calendar = Fields::default();
    let mut current: Option<Fields<'_>> = None;
    let mut groups: Vec<BTreeMap<String, Event>> = Vec::new();
    let mut indexes = BTreeMap::new();
    let mut incomplete = BTreeSet::new();
    let mut n_events = 0usize;
    for line in unfolded.lines() {
        if line.trim().is_empty() {
            continue;
        }
        if finished {
            complete = false;
            break;
        }
        let Some((key, field)) = property(line) else {
            complete = false;
            continue;
        };
        let depth = components.len();
        match key.as_str() {
            "BEGIN" => {
                if depth >= 64 || (depth == 0 && !field.value.eq_ignore_ascii_case("VCALENDAR")) {
                    return Err(INCOMPLETE.into());
                }
                if depth == 1 && field.value.eq_ignore_ascii_case("VEVENT") {
                    current = Some(Fields::default())
                }
                components.push(field.value);
            }
            "END" => {
                if !components
                    .pop()
                    .is_some_and(|s| s.eq_ignore_ascii_case(field.value))
                {
                    return Err(INCOMPLETE.into());
                }
                if depth == 2 {
                    if let Some(fields) = current.take() {
                        n_events += 1;
                        if n_events > 20_000 {
                            return Err("日历中的日程数量过多。".into());
                        }
                        let uid = fields.value("UID").trim();
                        if uid.is_empty()
                            || uid.encode_utf16().count() > 1000
                            || fields.get("UID").len() != 1
                        {
                            complete = false;
                            continue;
                        }
                        let parsed = fields.event(uid, device, resource);
                        if !parsed.as_ref().is_ok_and(|e| e.complete) {
                            incomplete.insert(series(address, uid));
                        }
                        if let Ok(event) = parsed {
                            let index = *indexes.entry(uid).or_insert_with(|| {
                                groups.push(BTreeMap::new());
                                groups.len() - 1
                            });
                            let group = &mut groups[index];
                            let slot = event.recurrence.map(Start::key).unwrap_or_default();
                            let replace = group.get(&slot).is_none_or(|old| {
                                (event.sequence, event.changed, event.cancelled)
                                    > (old.sequence, old.changed, old.cancelled)
                            });
                            if replace {
                                group.insert(slot, event);
                            }
                        }
                    }
                }
                if components.is_empty() {
                    finished = field.value.eq_ignore_ascii_case("VCALENDAR")
                }
            }
            _ => {
                if depth == 1
                    && matches!(key.as_str(), "VERSION" | "NAME" | "X-WR-CALNAME" | "METHOD")
                {
                    calendar.0.entry(key).or_default().push(field);
                } else if depth == 2
                    && matches!(
                        key.as_str(),
                        "UID"
                            | "DTSTART"
                            | "DTEND"
                            | "SUMMARY"
                            | "URL"
                            | "LOCATION"
                            | "DESCRIPTION"
                            | "STATUS"
                            | "RECURRENCE-ID"
                            | "SEQUENCE"
                            | "RDATE"
                            | "EXDATE"
                            | "LAST-MODIFIED"
                            | "DTSTAMP"
                            | "DURATION"
                            | "RRULE"
                            | "EXRULE"
                    )
                {
                    if let Some(fields) = current.as_mut() {
                        fields.0.entry(key).or_default().push(field)
                    }
                } else if depth == 0 {
                    complete = false
                }
            }
        }
    }
    if !finished {
        return Err(INCOMPLETE.into());
    }
    let mut name = calendar.text("NAME", 200);
    if name.is_empty() {
        name = calendar.text("X-WR-CALNAME", 200)
    }
    if name.is_empty() {
        name = format!("日历 · {}", resource.host_str().unwrap_or_default())
    }
    let auditable = complete
        && calendar.get("VERSION").len() == 1
        && calendar.value("VERSION").trim() == "2.0"
        && calendar.get("METHOD").is_empty();
    Ok(Parsed {
        name,
        groups,
        incomplete,
        auditable,
    })
}
