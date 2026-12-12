//! Read-only content preloading, detail validation and bounded preview history.
//! The retry file contains only SHA-256 fingerprints and timestamps.
use super::links::{
    self, assignment_course_target, assignment_fingerprint, assignment_key, assignment_match, hash,
    issued_answer_of, valid_hash, Provider,
};
use super::state::{cutoff, local_day, target};
use super::wire::{text, truncate};
use chrono::{Local, NaiveDateTime, TimeZone};
use easyddl_dates::{self as dates, DeadlineResolver};
use easyddl_domain::{Inbox, Item, Work};
use easyddl_work::{attachments, available, has_assignment_content};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

const FILE: &str = "course-preview-attempts.tsv";
const MAX: usize = 256;
const RETRY: i64 = 3 * 60 * 60_000;
const RECENT: i64 = 7 * 86_400_000;
pub(crate) const LIMIT: usize = 3;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Gap {
    pub id: i64,
    pub key: String,
    pub title: String,
    pub reason: String,
    pub assignment: String,
}

pub(crate) fn eligible(item: &Item) -> bool {
    !item.sample
        && item.kind == "HOMEWORK"
        && !dates::source_closed(item)
        && links::assignment_address(&item.link).is_some()
}

pub(crate) fn needs_content(item: &Item) -> bool {
    eligible(item)
        && item.work.as_ref().is_none_or(|w| {
            !has_assignment_content(w, &item.title) || !attachments::scanned(&w.attachments)
        })
}

fn reason(date: Option<dates::Date>, unconfirmed: bool) -> Option<&'static str> {
    if unconfirmed {
        Some("来源时间待确认")
    } else if let Some(date) = date {
        if date.approximate {
            Some("仅有倒计时推算")
        } else if date.time.is_none() {
            Some("仅有截止日期")
        } else {
            None
        }
    } else {
        Some("暂未收录截止日期")
    }
}

pub fn deadline_gaps(inbox: &Inbox, provider: Provider, now: i64) -> Vec<Gap> {
    let since = cutoff(now);
    let resolver = DeadlineResolver::from_inbox(inbox);
    inbox
        .items
        .iter()
        .filter_map(|item| {
            if item.closed()
                || dates::source_closed(item)
                || target(item, provider, since).is_none()
                || !links::assigned_work_identity(&assignment_key(&item.link)?)
                || easyddl_ingest::notice_envelope(item)
            {
                return None;
            }
            let label = reason(
                resolver.effective(item),
                item.attention && dates::corrected(item).is_none(),
            )?;
            let reference = easyddl_actions::item_ref(inbox, item.id)?;
            Some(Gap {
                id: item.id,
                key: reference.key,
                title: item.title.clone(),
                reason: label.into(),
                assignment: item.link.clone(),
            })
        })
        .collect()
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
enum Priority {
    Deadline,
    Details,
}

fn priority(item: &Item, key: &str, resolver: &DeadlineResolver) -> Option<Priority> {
    if item.closed() || !eligible(item) || assignment_key(&item.link).as_deref() != Some(key) {
        return None;
    }
    let fill = item.work.as_ref().is_none_or(|w| w.deadline.is_none())
        && item.due.is_none()
        && dates::corrected(item).is_none()
        && !dates::awaiting_deadline(item);
    if fill && reason(resolver.source(item), item.attention).is_some() {
        return Some(Priority::Deadline);
    }
    (fill
        || item
            .work
            .as_ref()
            .is_none_or(|w| !available(w, &item.title)))
    .then_some(Priority::Details)
}

pub fn candidate(reference: &str, url: &str) -> bool {
    let Some(key) = assignment_key(reference) else {
        return false;
    };
    if assignment_key(url).as_deref() != Some(&key) || !links::study_page(url) {
        return false;
    }
    let Some(uri) = links::parse_url(url) else {
        return false;
    };
    if uri.fragment().is_some()
        || !matches!(
            uri.path()
                .trim_end_matches('/')
                .rsplit('/')
                .next()
                .map(str::to_ascii_lowercase)
                .as_deref(),
            Some("detail" | "read" | "view")
        )
    {
        return false;
    }
    uri.query().is_some_and(|query| {
        query.split('&').all(|field| {
            field.split_once('=').is_some_and(|(name, value)| {
                matches!(
                    name.to_ascii_lowercase().as_str(),
                    "courseid"
                        | "classid"
                        | "clazzid"
                        | "cpi"
                        | "workid"
                        | "answerid"
                        | "workanswerid"
                        | "workrelationid"
                        | "homeworkid"
                ) && links::valid_id(value)
            })
        })
    })
}

fn exact_deadline(raw: &Value, expected: &str) -> Option<i64> {
    let page = text(raw, "deadlinePage");
    if !links::study_page(page) || assignment_match(expected, &assignment_key(page)?) != 2 {
        return None;
    }
    let date = text(raw, "deadline");
    if date.len() != 16 {
        return None;
    }
    let time = NaiveDateTime::parse_from_str(date, "%Y-%m-%d %H:%M").ok()?;
    if time.format("%Y-%m-%d %H:%M").to_string() != date {
        return None;
    }
    let ms = Local
        .from_local_datetime(&time)
        .single()?
        .timestamp_millis();
    (ms > 0).then_some(ms)
}

fn detail_text(raw: &Value, key: &str, max: usize, strict: bool) -> Option<String> {
    let raw = text(raw, key).trim();
    if strict && raw.encode_utf16().count() > max {
        return None;
    }
    let value = raw.replace(
        |c: char| c.is_ascii_control() && !matches!(c, '\n' | '\r' | '\t'),
        " ",
    );
    Some(truncate(value.trim(), max))
}

fn read(raw: &Value, expected: &str, strict: bool) -> Option<Work> {
    if !raw.is_object() {
        return None;
    }
    Some(Work {
        overview: detail_text(raw, "overview", 3000, strict)?,
        prompts: detail_text(raw, "prompts", 18_000, strict)?,
        attachments: attachments::from_page(raw, &detail_text(raw, "attachments", 3000, strict)?),
        deadline: exact_deadline(raw, expected),
    })
}

pub fn read_detail(raw: &Value, expected_key: &str) -> Option<Work> {
    read(raw, expected_key, false)
}
pub fn read_preview(raw: &Value, expected_key: &str) -> Option<Work> {
    if assignment_match(expected_key, &assignment_key(text(raw, "reference"))?) != 2 {
        return None;
    }
    read(raw.get("work")?, expected_key, true)
}
pub fn read_content(packet: &Value, reference: &str) -> Option<Work> {
    let key = assignment_key(reference)?;
    let page = text(packet, "page");
    let observed = assignment_key(page)?;
    if !links::study_page(page)
        || assignment_match(&key, &observed) != 2 && !issued_answer_of(&key, &observed)
    {
        return None;
    }
    read_detail(packet.get("work")?, &key)
}

pub fn apply_detail(
    inbox: &mut Inbox,
    id: i64,
    key: &str,
    mut incoming: Work,
    preview: bool,
) -> bool {
    let Some(item) = inbox.item(id).filter(|i| eligible(i)) else {
        return false;
    };
    let Some(current) = assignment_key(&item.link) else {
        return false;
    };
    let score = assignment_match(key, &current);
    if score == 0 || preview && priority(item, key, &DeadlineResolver::from_inbox(inbox)).is_none()
    {
        return false;
    }
    // Text may follow an issued answer. Only the exact page can supply a clock.
    if score != 2 || preview && item.work.as_ref().is_some_and(|w| w.deadline.is_some()) {
        incoming.deadline = None;
    }
    if !available(&incoming, &item.title)
        && incoming.deadline.is_none()
        && (preview || !attachments::scanned(&incoming.attachments))
    {
        return false;
    }
    let refreshed = !preview && !incoming.overview.is_empty();
    if let Some(old) = &item.work {
        let preserve = preview && available(old, &item.title);
        if incoming.overview.is_empty() || preserve && !old.overview.is_empty() {
            incoming.overview.clone_from(&old.overview);
        }
        if incoming.prompts.is_empty() || preserve && !old.prompts.is_empty() {
            incoming.prompts.clone_from(&old.prompts);
        }
        incoming.attachments = if preserve {
            attachments::prefer(&old.attachments, &incoming.attachments)
        } else {
            attachments::prefer(&incoming.attachments, &old.attachments)
        };
        incoming.deadline = incoming.deadline.or(old.deadline);
    }
    let mut revised = item.clone();
    let compatible =
        |deadline: i64| dates::stored_day(item).is_none_or(|day| Some(day) == local_day(deadline));
    if let Some(deadline) = incoming.deadline {
        if item.due.is_none()
            && !dates::awaiting_deadline(item)
            && compatible(deadline)
            && dates::course_detail_time(&item.evidence, Some(deadline)).is_some()
        {
            revised.attention = false;
        }
    } else if item.due.is_none() || refreshed {
        if let Some(at) =
            dates::detail_time(&incoming.overview, item.updated).filter(|t| compatible(*t))
        {
            if item.due.is_none() || dates::course_detail_time(&item.evidence, Some(at)).is_some() {
                revised.due = Some(at);
                revised.attention = false;
            }
        }
    }
    revised.work = Some(incoming);
    dates::reconcile(&mut revised);
    if &revised == item {
        return false;
    }
    if let Some(destination) = inbox.item_mut(id) {
        *destination = revised;
        return true;
    }
    false
}

#[derive(Clone, Debug)]
struct Attempt {
    at: i64,
    course: String,
}
#[derive(Debug, Default)]
pub(crate) struct Attempts {
    checked: BTreeMap<String, Attempt>,
    reserved: BTreeMap<String, Attempt>,
    loaded: bool,
}

fn cap(entries: &mut BTreeMap<String, Attempt>) {
    while entries.len() > MAX {
        let first = entries
            .iter()
            .min_by_key(|(_, a)| a.at)
            .map(|(k, _)| k.clone());
        if let Some(key) = first {
            entries.remove(&key);
        } else {
            break;
        }
    }
}

fn course_key(provider: Provider, course: &str) -> String {
    hash(&format!("{}:{course}", provider.name()))
}

impl Attempts {
    fn refresh(&mut self, root: &Path, now: i64) {
        if !self.loaded {
            self.loaded = true;
            let file = root.join(FILE);
            if std::fs::symlink_metadata(&file).is_ok_and(|m| m.is_file() && m.len() <= 65_536) {
                if let Ok(data) = std::fs::read_to_string(file) {
                    for line in data.lines() {
                        if self.checked.len() >= MAX {
                            break;
                        }
                        let mut fields = line.split('\t');
                        let (Some(key), Some(at), Some(course), None) =
                            (fields.next(), fields.next(), fields.next(), fields.next())
                        else {
                            continue;
                        };
                        if !valid_hash(key)
                            || !course.is_empty() && !valid_hash(course)
                            || at.len() > 17
                        {
                            continue;
                        }
                        let Ok(at) = at.parse::<i64>() else {
                            continue;
                        };
                        if at > 0 && at <= now {
                            self.checked.insert(
                                key.into(),
                                Attempt {
                                    at,
                                    course: course.to_owned(),
                                },
                            );
                        }
                    }
                }
            }
        }
        self.reserved
            .retain(|_, a| a.at <= now && now.saturating_sub(a.at) < 30_000);
        self.checked
            .retain(|_, a| a.at <= now && now.saturating_sub(a.at) < RECENT);
    }
    fn ready(&self, key: &str, now: i64) -> bool {
        !self.reserved.contains_key(key)
            && self
                .checked
                .get(key)
                .is_none_or(|prior| now < prior.at || now - prior.at >= RETRY)
    }
    pub fn priority_courses(
        &mut self,
        root: &Path,
        inbox: &Inbox,
        provider: Provider,
        now: i64,
    ) -> Vec<String> {
        self.refresh(root, now);
        let resolver = DeadlineResolver::from_inbox(inbox);
        let mut courses = BTreeSet::new();
        for gap in deadline_gaps(inbox, provider, now) {
            let Some(course) =
                assignment_course_target(&gap.assignment).filter(|s| links::exact_class(s))
            else {
                continue;
            };
            if courses.contains(&course)
                || !assignment_fingerprint(&gap.assignment).is_some_and(|key| self.ready(&key, now))
            {
                continue;
            }
            let Some(key) = assignment_key(&gap.assignment) else {
                continue;
            };
            if inbox
                .item(gap.id)
                .and_then(|i| priority(i, &key, &resolver))
                == Some(Priority::Deadline)
            {
                courses.insert(course);
            }
        }
        let mut courses: Vec<_> = courses.into_iter().collect();
        courses.sort_by_cached_key(|course| {
            let key = course_key(provider, course);
            self.checked
                .values()
                .filter(|a| a.course == key)
                .map(|a| a.at)
                .max()
                .unwrap_or_default()
        });
        courses
    }
    pub fn select(
        &mut self,
        root: &Path,
        inbox: &Inbox,
        offered: &[Value],
        batch: &BTreeMap<String, i64>,
        remaining: usize,
        now: i64,
    ) -> Vec<(String, i64)> {
        self.refresh(root, now);
        if remaining == 0 || offered.len() > 300 {
            return Vec::new();
        }
        let resolver = DeadlineResolver::from_inbox(inbox);
        let mut ready = Vec::new();
        for row in offered {
            let reference = text(row, "reference");
            if !candidate(reference, text(row, "url")) {
                continue;
            }
            let Some(key) = assignment_key(reference) else {
                continue;
            };
            let Some(&id) = batch.get(&key) else {
                continue;
            };
            let Some(needed) = inbox
                .item(id)
                .and_then(|item| priority(item, &key, &resolver))
            else {
                continue;
            };
            let Some(fingerprint) =
                assignment_fingerprint(reference).filter(|s| self.ready(s, now))
            else {
                continue;
            };
            let prior = self.checked.get(&fingerprint).map_or(i64::MIN, |a| a.at);
            ready.push((needed, prior, reference, fingerprint, id));
        }
        ready.sort_by_key(|r| (r.0, r.1));
        let mut selected = Vec::new();
        let mut ids = BTreeSet::new();
        for (_, _, reference, key, id) in ready {
            if selected.len() >= remaining.min(LIMIT) {
                break;
            }
            if self.reserved.contains_key(&key) || !ids.insert(id) {
                continue;
            }
            let course = assignment_course_target(reference)
                .filter(|s| links::exact_class(s))
                .zip(Provider::for_assignment(reference))
                .map(|(target, provider)| course_key(provider, &target))
                .unwrap_or_default();
            self.reserved.insert(key, Attempt { at: now, course });
            selected.push((reference.to_owned(), id));
        }
        cap(&mut self.reserved);
        selected
    }

    pub fn dispatched(
        &mut self,
        root: &Path,
        references: &[String],
        now: i64,
    ) -> Result<(), String> {
        self.refresh(root, now);
        let mut dirty = false;
        for key in references.iter().filter_map(|s| assignment_fingerprint(s)) {
            if let Some(mut attempt) = self.reserved.remove(&key) {
                attempt.at = now;
                self.checked.insert(key, attempt);
                dirty = true;
            }
        }
        if !dirty {
            return Ok(());
        }
        cap(&mut self.checked);
        let mut data = String::new();
        for (key, attempt) in &self.checked {
            data.push_str(&format!("{key}\t{}\t{}\n", attempt.at, attempt.course));
        }
        easyddl_store::atomic_write(&root.join(FILE), data.as_bytes())
            .map_err(|_| "预读进度暂时无法保存。".into())
    }
}
