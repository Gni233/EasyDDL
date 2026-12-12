//! Wire-compatible non-homework state. Keep a publisher's decision time separate
//! from the last evidence time, especially for same-edition article previews.
use crate::capture::Prepared;
use crate::classify::{cancelled, reopened, signup_question};
use crate::util::*;
use chrono::NaiveDate;
use easyddl_domain::Item;

#[derive(Default, Clone, Debug, PartialEq, Eq)]
pub(super) struct Slot {
    day: Option<NaiveDate>,
    sequence: i32,
    pub source: String,
    series: String,
    pub missing_since: i64,
}

impl Slot {
    fn parse(raw: &str) -> Option<Self> {
        let fields: Vec<_> = raw.split(':').collect();
        if !matches!(fields.len(), 3 | 6) || fields[0] != "calendar" {
            return None;
        }
        let mut s = Self {
            day: if fields[2].is_empty() {
                None
            } else {
                Some(fields[2].parse().ok()?)
            },
            sequence: fields[1].parse().ok()?,
            ..Default::default()
        };
        if fields.len() == 6 {
            s.source = fields[3].to_owned();
            s.series = fields[4].to_owned();
            s.missing_since = fields[5].parse().ok()?;
        }
        Some(s)
    }
    fn encoded(&self) -> String {
        let day = self.day.map(|d| d.to_string()).unwrap_or_default();
        let mut result = format!("calendar:{}:{day}", self.sequence);
        if !self.source.is_empty() {
            result.push_str(&format!(
                ":{}:{}:{}",
                self.source, self.series, self.missing_since
            ));
        }
        result
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct State {
    pub reference: String,
    pub publisher: String,
    pub decided: i64,
    pub status: String,
    pub article: bool,
    pub(super) slot: Option<Slot>,
    pub day: Option<NaiveDate>,
}

impl Default for State {
    fn default() -> Self {
        Self {
            reference: String::new(),
            publisher: String::new(),
            decided: 0,
            status: "OPEN".into(),
            article: false,
            slot: None,
            day: None,
        }
    }
}

impl State {
    fn parse(raw: &str) -> Option<Self> {
        let fields: Vec<_> = raw.split('\t').collect();
        if !matches!(fields.len(), 4 | 5) {
            return None;
        }
        let status = *fields.last()?;
        if !matches!(
            status,
            "OPEN"
                | "REOPENED"
                | "RESCHEDULED"
                | "CANCELLED"
                | "DEADLINE_PENDING"
                | "SOURCE_MISSING"
        ) {
            return None;
        }
        let mut result = Self {
            reference: fields[0].into(),
            publisher: fields[1].into(),
            decided: fields[2].parse().ok()?,
            status: status.into(),
            ..Default::default()
        };
        if fields.len() == 5 {
            if let Some(day) = fields[3].strip_prefix("article-day:") {
                result.day = Some(day.parse().ok()?);
                result.article = true;
            } else if fields[3] == "article" {
                result.article = true;
            } else {
                result.slot = Some(Slot::parse(fields[3])?);
            }
        }
        Some(result)
    }
    pub fn of(item: &Item) -> Self {
        Self::parse(&item.general).unwrap_or_default()
    }
    pub fn encoded(&self) -> String {
        if self == &Self::default() {
            return String::new();
        }
        let mut raw = format!("{}\t{}\t{}", self.reference, self.publisher, self.decided);
        if let Some(slot) = &self.slot {
            raw.push('\t');
            raw.push_str(&slot.encoded());
        } else if let Some(day) = self.day {
            raw.push_str(&format!("\tarticle-day:{day}"));
        } else if self.article {
            raw.push_str("\tarticle");
        }
        raw.push('\t');
        raw.push_str(&self.status);
        raw
    }
    pub fn unbound_revision(&self) -> bool {
        self.status == "RESCHEDULED" && self.reference.is_empty() && self.publisher.is_empty()
    }
    pub fn closed(&self) -> bool {
        matches!(self.status.as_str(), "CANCELLED" | "SOURCE_MISSING")
    }
    pub fn incomplete(&self) -> bool {
        self.status == "DEADLINE_PENDING" || self.day.is_some()
    }
    pub fn calendar(&self) -> bool {
        self.slot.is_some()
    }
    pub(super) fn same(&self, feed: &Feed) -> bool {
        !self.reference.is_empty() && self.reference == feed.reference
    }
}

#[derive(Clone, Default)]
pub(super) struct Feed {
    pub web: bool,
    pub reference: String,
    pub publisher: String,
    pub article: bool,
    pub dated: bool,
    pub headline: String,
    pub signup: String,
    pub slot: Option<Slot>,
    pub day: Option<NaiveDate>,
    pub clock: String,
    pub status: String,
    pub schedule_publication: bool,
    pub topic: bool,
}

impl Feed {
    pub fn new(entry: &Prepared) -> Option<Self> {
        if entry.evidence.channel != "WEB" {
            return Some(Self::default());
        }
        let extra = &entry.input.extra;
        let reference = get(extra, "reference");
        let publisher = get(extra, "publisher");
        let article = flag(extra, "article");
        let dated = flag(extra, "dated");
        if [reference, publisher, get(extra, "calendar")]
            .iter()
            .any(|s| s.chars().any(char::is_control))
        {
            return None;
        }
        let slot = if get(extra, "calendar").is_empty() {
            None
        } else {
            Some(Slot::parse(get(extra, "calendar"))?)
        };
        if slot.is_some() && (reference.is_empty() || entry.candidate.kind != "SCHEDULE") {
            return None;
        }
        let day = if get(extra, "deadlineDay").is_empty() {
            None
        } else {
            Some(get(extra, "deadlineDay").parse().ok()?)
        };
        let form = get(extra, "signup");
        let signup = if signup_key(form).is_some() {
            form.into()
        } else {
            String::new()
        };
        let schedule_publication = entry.candidate.kind == "SCHEDULE"
            && slot.is_none()
            && dated
            && article
            && !reference.is_empty()
            && !publisher.is_empty();
        Some(Self {
            web: true,
            reference: reference.into(),
            publisher: publisher.into(),
            article,
            dated,
            headline: get(extra, "headline").into(),
            signup,
            slot,
            day,
            clock: get(extra, "retainedClock").into(),
            status: entry.input.status.clone(),
            schedule_publication,
            topic: article && entry.candidate.kind == "OTHER",
        })
    }
    fn decide(&self, day: Option<NaiveDate>, entry: &Prepared) -> Option<i64> {
        if self.clock.is_empty() {
            return entry.candidate.due;
        }
        let date = day?;
        easyddl_dates::deadline(&format!("{date} {}", self.clock), entry.evidence.time)
    }
}

fn schedule(item: &mut Item, entry: &Prepared, feed: &Feed, now: i64) -> bool {
    let mut prev = State::of(item);
    let time = entry.evidence.time;
    let c = &entry.candidate;
    let cancel = feed.status == "CANCELLED";
    let prior_cancel = prev.status == "CANCELLED";
    let mut alert = false;
    if let Some(incoming) = &feed.slot {
        let missing = prev.status == "SOURCE_MISSING";
        if let Some(known) = &prev.slot {
            if !prev.same(feed)
                || prev.publisher != feed.publisher
                || incoming.sequence < known.sequence
                || incoming.sequence == known.sequence
                    && (time < prev.decided || time == prev.decided && prior_cancel && !cancel)
            {
                return false;
            }
        }
        let mut next = incoming.clone();
        next.missing_since = 0;
        if cancel {
            if let Some(known) = prev.slot {
                next.day = known.day;
            }
            item.done = true;
            item.completed_at.get_or_insert(time.min(now));
            prev.status = "CANCELLED".into();
        } else {
            let changed = prev
                .slot
                .as_ref()
                .is_some_and(|s| s.day != next.day || next.day.is_none() && item.due != c.due);
            let future = next.day.map_or_else(
                || c.due.is_some_and(|t| t > now),
                |d| day(now).is_some_and(|today| d > today),
            );
            alert = future && (changed || prior_cancel);
            if alert || future && missing {
                item.done = false;
                item.completed_at = None;
            }
            if prior_cancel || missing {
                prev.status = "REOPENED".into();
            } else if alert {
                prev.status = "RESCHEDULED".into();
            }
            item.due = c.due;
            item.link.clone_from(&c.link);
        }
        prev.slot = Some(next);
        prev.article = false;
        prev.day = None;
    } else if prev.slot.is_some() {
        return false;
    } else if feed.schedule_publication {
        if !prev.reference.is_empty()
            && (!prev.same(feed) || prev.publisher != feed.publisher || time <= prev.decided)
        {
            return false;
        }
        if cancel {
            item.done = true;
            item.completed_at.get_or_insert(time.min(now));
            prev.status = "CANCELLED".into();
        } else if let Some(due) = c.due {
            let changed = item.due.is_some_and(|t| t != due);
            alert = (prior_cancel || changed) && due > now;
            if prior_cancel {
                prev.status = "REOPENED".into();
            } else if changed {
                prev.status = "RESCHEDULED".into();
            }
            if alert {
                item.done = false;
                item.completed_at = None;
            }
            item.link.clone_from(&c.link);
            item.due = Some(due);
        } else {
            return false;
        }
        prev.article = true;
    } else {
        item.due = item.due.or(c.due);
        if item.link.is_empty() {
            item.link.clone_from(&c.link);
        }
        return false;
    }
    prev.reference.clone_from(&feed.reference);
    prev.publisher.clone_from(&feed.publisher);
    prev.decided = time;
    item.attention = false;
    item.general = prev.encoded();
    alert
}

fn collection(item: &mut Item, entry: &Prepared, feed: &Feed, now: i64) -> bool {
    let mut prev = State::of(item);
    let c = &entry.candidate;
    let time = entry.evidence.time;
    let link = if item.link.is_empty() {
        &c.link
    } else {
        &item.link
    };
    let current = link_key(&c.link);
    let same = feed.web
        && !feed.reference.is_empty()
        && current.is_some()
        && current == link_key(link)
        && (prev.reference.is_empty() || prev.same(feed));
    let direct = same
        && feed.dated
        && !feed.publisher.is_empty()
        && feed.publisher == origin(link)
        && (prev.publisher.is_empty() || prev.publisher == feed.publisher);
    if same {
        prev.reference.clone_from(&feed.reference);
    }
    if direct && feed.article && (!prev.article || time > prev.decided) {
        let withdrawn = feed.status == "DEADLINE_PENDING";
        let due = feed.decide(prev.day, entry);
        if withdrawn || due.is_some() || feed.day.is_some() {
            let changed = !withdrawn
                && (item.due.is_some() || prev.incomplete())
                && (prev.status == "DEADLINE_PENDING" || item.due != due || prev.day != feed.day);
            if withdrawn {
                prev.status = "DEADLINE_PENDING".into();
            } else if changed {
                prev.status = "RESCHEDULED".into();
            }
            prev.publisher.clone_from(&feed.publisher);
            prev.decided = time;
            prev.day = feed.day;
            prev.article = true;
            item.link.clone_from(&c.link);
            item.due = if withdrawn { None } else { due };
            item.attention = false;
            item.general = prev.encoded();
            return changed && !item.closed() && due.is_some_and(|t| t > now);
        }
    }
    if prev.article {
        return false;
    }
    if same && c.due.is_some() && (item.due.is_none() || c.kind == "OTHER" && feed.article) {
        item.due = c.due;
    }
    if direct {
        prev.publisher.clone_from(&feed.publisher);
    }
    if item.link.is_empty() {
        item.link.clone_from(&c.link);
    }
    item.general = prev.encoded();
    false
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Signal {
    None,
    Cancel,
    Reopen,
    Withdraw,
    Change,
}

fn signal(entry: &Prepared, feed: &Feed, revision: bool) -> Signal {
    if feed.article {
        match feed.status.as_str() {
            "CANCELLED" => return Signal::Cancel,
            "REOPENED" => return Signal::Reopen,
            "DEADLINE_PENDING" if revision => return Signal::Withdraw,
            _ => {}
        }
    }
    let raw = if feed.article {
        &feed.headline
    } else {
        &entry.evidence.body
    };
    let text = normalize(&without_links(raw));
    if signup_question(&text)
        || re!(r"(?:如果|若|如遇|是否|可能|一旦|暂未).{0,12}(?:取消|恢复报名|重新开放报名)")
            .is_match(&text)
    {
        return Signal::None;
    }
    if cancelled(&text) {
        Signal::Cancel
    } else if reopened(&text) {
        Signal::Reopen
    } else if entry.candidate.is_change {
        Signal::Change
    } else {
        Signal::None
    }
}

fn event(item: &mut Item, existed: bool, entry: &Prepared, feed: &Feed, now: i64) -> bool {
    let c = &entry.candidate;
    let at = entry.evidence.time;
    let mut prev = State::of(item);
    let direct = feed.dated && !feed.publisher.is_empty();
    let revision = direct && feed.article;
    let announced_day = if revision { feed.day } else { None };
    let announced = if revision {
        feed.decide(prev.day, entry)
    } else {
        c.due
    };
    if revision && !feed.clock.is_empty() && announced.is_none() {
        return false;
    }
    let signal = signal(entry, feed, revision);
    if prev.article
        && !revision
        && signal != Signal::Cancel
        && !(prev.status == "CANCELLED" && signal == Signal::Reopen)
    {
        return false;
    }
    let incomplete = prev.incomplete();
    if incomplete
        && !matches!(signal, Signal::Cancel | Signal::Reopen | Signal::Withdraw)
        && announced.is_none()
        && announced_day.is_none()
    {
        return false;
    }
    let same = prev.same(feed);
    let own = same && !prev.publisher.is_empty();
    let authoritative = feed.dated
        && (direct || own)
        && (prev.publisher.is_empty() || own || prev.publisher == feed.publisher)
        && (!revision
            || (prev.reference.is_empty() || same)
                && (prev.publisher.is_empty() || prev.publisher == feed.publisher));
    let first = authoritative && prev.publisher.is_empty();
    let fresh = first || prev.decided == 0 || at > prev.decided;
    let same_time_preview = at == prev.decided && !prev.article;
    let corroborates =
        signal == Signal::Cancel || signal == Signal::None && c.due.is_some() && c.due == item.due;
    let settle =
        authoritative && (fresh || same_time_preview && if revision { own } else { corroborates });
    if prev.reference.is_empty() && feed.web || direct && !revision && prev.publisher.is_empty() {
        prev.reference.clone_from(&feed.reference);
    }
    let mut link = if item.link.is_empty() {
        c.link.clone()
    } else {
        item.link.clone()
    };
    if !settle {
        if !feed.signup.is_empty()
            && !revision
            && !prev.article
            && (prev.publisher.is_empty() || own && at >= prev.decided)
        {
            link.clone_from(&feed.signup);
        }
        if prev.publisher.is_empty() && fresh && !item.closed() {
            if signal == Signal::None && c.due.is_some() && item.due.is_none() {
                item.due = c.due;
                prev.decided = at;
            } else if signal != Signal::None
                || item.due.is_some() && c.due.is_some() && item.due != c.due
            {
                item.attention = true;
                prev.decided = at;
            }
        }
        item.link = link;
        item.general = prev.encoded();
        return false;
    }
    if !feed.signup.is_empty() {
        link.clone_from(&feed.signup);
    } else if !c.link.is_empty()
        && (item.link.is_empty()
            || !revision && !prev.article
            || signal == Signal::Reopen && prev.status == "CANCELLED")
    {
        link.clone_from(&c.link);
    }
    let mut alert = false;
    if signal == Signal::Cancel {
        if prev.status != "CANCELLED" && (!item.done || item.completed_at.is_none()) {
            item.completed_at = Some(at.min(now));
        }
        prev.status = "CANCELLED".into();
        item.done = true;
        item.attention = false;
    } else if prev.status == "CANCELLED" && signal != Signal::Reopen {
        link.clone_from(&item.link);
    } else if signal == Signal::Withdraw {
        prev.status = "DEADLINE_PENDING".into();
        item.due = None;
        prev.day = None;
        item.attention = false;
    } else if signal == Signal::Reopen {
        if prev.status == "CANCELLED"
            || prev.status != "REOPENED" && item.done
            || announced_day.is_some() && prev.day != announced_day
            || (prev.status != "REOPENED" || revision && announced.is_some())
                && item.due != announced
        {
            prev.status = "REOPENED".into();
            item.due = announced;
            prev.day = announced_day;
            alert = existed && item.due.is_none_or(|t| t > now);
            if alert {
                item.done = false;
                item.completed_at = None;
            }
        }
        item.attention = false;
    } else if announced_day.is_some() || incomplete && announced.is_some() {
        let changed =
            prev.status == "DEADLINE_PENDING" || prev.day != announced_day || item.due != announced;
        if changed && (incomplete || item.due.is_some()) {
            prev.status = "RESCHEDULED".into();
        }
        item.due = announced;
        prev.day = announced_day;
        alert = changed && !item.closed() && item.due.is_some_and(|t| t > now);
        item.attention = false;
    } else if let Some(due) = announced {
        let changed = item.due.is_some_and(|prior| prior != due);
        item.due = Some(due);
        item.attention = false;
        if changed && (!first || signal == Signal::Change || revision && same) {
            prev.status = "RESCHEDULED".into();
            alert = due > now;
            if alert {
                item.done = false;
                item.completed_at = None;
            }
        }
    } else if signal == Signal::Change && !item.closed() {
        item.attention = true;
    }
    if direct {
        prev.publisher.clone_from(&feed.publisher);
    }
    prev.decided = if first { at } else { at.max(prev.decided) };
    prev.article |= revision;
    item.link = link;
    item.general = prev.encoded();
    alert
}

pub(super) fn apply(
    item: &mut Item,
    existed: bool,
    entry: &Prepared,
    feed: &Feed,
    now: i64,
) -> bool {
    match entry.candidate.kind.as_str() {
        "SCHEDULE" => schedule(item, entry, feed, now),
        "REFERENCE" | "OTHER" => collection(item, entry, feed, now),
        _ => event(item, existed, entry, feed, now),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn roundtrip_java_state() {
        for raw in [
            "",
            "ref\tpublisher\t31\tarticle\tRESCHEDULED",
            "a\tb\t12\tarticle-day:2026-11-23\tOPEN",
            "c\td\t11\tcalendar:2:2026-05-03:src:series:12\tSOURCE_MISSING",
            "\t\t100\tOPEN",
        ] {
            assert_eq!(State::parse(raw).unwrap_or_default().encoded(), raw);
        }
        assert!(State::parse("a\tb\t1\tarticle-day:broken\tOPEN").is_none());
        assert!(State::parse("a\tb\t1\tUNKNOWN").is_none());
    }
}
