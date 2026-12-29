use super::notice::{combined_chat, detail_date, list_date, notice_date, revision, revision_cue};
use super::parser::{normalize, plain, question, unclear};
use super::{from_time, Date, DeadlineBasis, DeadlineMarker, Proof, ProofKind, TimingRule, DAY_MS};
use easyddl_domain::Evidence;
use regex::Regex;
use std::collections::BTreeMap;

fn countdown_syntax() -> &'static Regex {
    pattern!(
        r"^\s*剩余\s*(?:时间\s*:?\s*)?(?:([0-9]{1,3})\s*(?:天|日)\s*)?(?:([0-9]{1,4})\s*(?:个\s*)?小时\s*)?(?:([0-9]{1,4})\s*分钟\s*)?(?:([0-9]{1,2})\s*秒\s*)?\(抓取时\)\s*$"
    )
}

pub fn has_countdown(value: &str) -> bool {
    countdown_syntax().is_match(&format!("{}(抓取时)", normalize(value)))
}

pub fn observed_at(capture: i64, received: i64) -> i64 {
    if capture > 0 && capture <= received && received - capture <= 5 * 60_000 {
        capture
    } else {
        received
    }
}

pub fn deduplication_text(body: &str) -> String {
    if let Some((head, line)) = body.rsplit_once('\n') {
        if countdown_syntax().is_match(&normalize(line)) {
            return format!("{head}\n倒计时");
        }
    }
    body.to_owned()
}

pub fn countdown(body: &str, observed_ms: i64) -> Option<Date> {
    let text = normalize(body);
    let (_, tail) = text.rsplit_once('\n')?;
    let c = countdown_syntax().captures(tail)?;
    let unit = |n| {
        c.get(n)
            .and_then(|m| m.as_str().parse::<i64>().ok())
            .unwrap_or(0)
    };
    let millis = unit(1) * DAY_MS + unit(2) * 3_600_000 + unit(3) * 60_000 + unit(4) * 1_000;
    if !(1..=125 * DAY_MS).contains(&millis) {
        return None;
    }
    let estimate = observed_ms.checked_add(millis)?;
    // A platform which omits the next smaller unit only establishes a day.
    if c.get(1).is_some() && c.get(2).is_none() || c.get(2).is_some() && c.get(3).is_none() {
        return Some(Date {
            time: None,
            ..from_time(estimate, true)?
        });
    }
    from_time(estimate.checked_sub(estimate.rem_euclid(60_000))?, true)
}

pub fn newer_countdown(previous: &str, previous_at: i64, incoming: &str, incoming_at: i64) -> bool {
    if incoming_at <= previous_at {
        return false;
    }
    let Some(new) = countdown(incoming, incoming_at) else {
        return false;
    };
    let Some(old) = countdown(previous, previous_at) else {
        return true;
    };
    match (old.time, new.time) {
        (Some(a), Some(b)) => a.abs_diff(b) > 120_000,
        _ => old.day != new.day || old.time.is_none() && new.time.is_some(),
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RevisionDecision {
    pub date: Option<Date>,
    pub revised: bool,
    pub conflict: bool,
    pub changed_at: i64,
    pub source: String,
    pub evidence_key: String,
}

impl RevisionDecision {
    pub fn exact_time(&self) -> Option<i64> {
        self.date.and_then(Date::exact_time)
    }
}

#[derive(Clone, Copy)]
struct CourseBatch<'a> {
    at: i64,
    date: Option<Date>,
    original: &'a Evidence,
    conflict: bool,
}

#[derive(Clone, Copy)]
struct Formal<'a> {
    transition: CourseBatch<'a>,
    latest: CourseBatch<'a>,
    conflict: bool,
    had_conflict: bool,
}

fn new_formal_value(old: Date, new: Date) -> bool {
    !old.compatible(new) || old.time.is_none() && new.time.is_some()
}

fn resolves_formal_conflict(old: Formal<'_>, new: Date) -> bool {
    // The shared day alone does not settle two conflicting exact clocks.
    new.time.is_some() || old.transition.date.is_none_or(|prior| prior.day != new.day)
}

fn course_batch<'a>(at: i64, rows: &mut [(Date, &'a Evidence)]) -> CourseBatch<'a> {
    rows.sort_by(|(_, a), (_, b)| (&a.key, &a.body, &a.origin).cmp(&(&b.key, &b.body, &b.origin)));
    let mut selected = rows[0];
    let mut shared_day = Some(selected.0.day);
    let mut conflict = false;
    for &(date, original) in rows.iter() {
        if shared_day != Some(date.day) {
            shared_day = None;
        }
        if !selected.0.compatible(date) {
            conflict = true;
        } else if selected.0.time.is_none() && date.time.is_some() {
            selected = (date, original);
        }
    }
    CourseBatch {
        at,
        date: if conflict {
            shared_day.map(Date::date_only)
        } else {
            Some(selected.0)
        },
        original: selected.1,
        conflict,
    }
}

/// Separate the instant a list value changed from its latest refresh. Merely
/// seeing the old value again cannot undo a later chat amendment.
fn formal(evidence: &[Evidence]) -> Option<Formal<'_>> {
    let mut batches: BTreeMap<i64, Vec<(Date, &Evidence)>> = BTreeMap::new();
    for source in evidence
        .iter()
        .filter(|e| !e.approximate && e.channel == "CHAOXING")
    {
        if let Some(date) = list_date(&source.body, source.time) {
            batches.entry(source.time).or_default().push((date, source));
        }
    }
    let mut current: Option<Formal<'_>> = None;
    for (at, mut rows) in batches {
        let next = course_batch(at, &mut rows);
        current = Some(match current {
            _ if next.conflict => Formal {
                transition: next,
                latest: next,
                conflict: true,
                had_conflict: true,
            },
            None => Formal {
                transition: next,
                latest: next,
                conflict: false,
                had_conflict: false,
            },
            Some(old) if old.conflict => {
                if next
                    .date
                    .is_some_and(|date| resolves_formal_conflict(old, date))
                {
                    Formal {
                        transition: next,
                        latest: next,
                        conflict: false,
                        had_conflict: true,
                    }
                } else {
                    Formal {
                        latest: next,
                        ..old
                    }
                }
            }
            Some(old)
                if old
                    .transition
                    .date
                    .zip(next.date)
                    .is_some_and(|(previous, new)| new_formal_value(previous, new)) =>
            {
                Formal {
                    transition: next,
                    latest: next,
                    ..old
                }
            }
            Some(old) => Formal {
                latest: next,
                ..old
            },
        });
    }
    current
}

/// Propagate a real formal conflict through intake even without a chat amendment.
fn formal_conflict_decision(course: Option<Formal<'_>>) -> Option<RevisionDecision> {
    let course = course?;
    if course.conflict {
        return Some(RevisionDecision {
            date: None,
            revised: false,
            conflict: true,
            changed_at: 0,
            source: "CHAOXING".into(),
            evidence_key: String::new(),
        });
    }
    course.had_conflict.then(|| RevisionDecision {
        date: course.transition.date,
        revised: false,
        conflict: false,
        changed_at: course.transition.at,
        source: course.transition.original.channel.clone(),
        evidence_key: course.transition.original.key.clone(),
    })
}

pub fn reobserved_course_change(previous: &[Evidence], body: &str, at: i64) -> bool {
    let Some(date) = list_date(body, at) else {
        return false;
    };
    formal(previous).is_some_and(|old| {
        at > old.latest.at
            && if old.conflict {
                resolves_formal_conflict(old, date)
            } else {
                old.transition
                    .date
                    .is_some_and(|previous| new_formal_value(previous, date))
            }
    })
}

fn source_order(channel: &str) -> usize {
    ["QQ", "WECHAT", "CHAOXING", "WEB", "IMPORT", "APP"]
        .iter()
        .position(|&source| source == channel)
        .unwrap_or(usize::MAX)
}

pub fn revision_decision(evidence: &[Evidence]) -> Option<RevisionDecision> {
    revision_with_formal(evidence, formal(evidence))
}

fn revision_with_formal(
    evidence: &[Evidence],
    course: Option<Formal<'_>>,
) -> Option<RevisionDecision> {
    let mut originals: BTreeMap<String, &Evidence> = BTreeMap::new();
    let mut established = false;
    for e in evidence.iter().filter(|e| !e.approximate) {
        if e.channel == "CHAOXING" {
            established = true;
            continue;
        }
        if combined_chat(e) {
            continue;
        }
        let text = plain(&e.body);
        if revision_cue(&text) {
            originals
                .entry(text)
                .and_modify(|old| {
                    if e.time < old.time {
                        *old = e;
                    }
                })
                .or_insert(e);
        } else if !question(&text) {
            established = true;
        }
    }
    if !established || originals.is_empty() {
        return formal_conflict_decision(course);
    }
    let mut chosen: Option<(Date, &Evidence)> = None;
    let mut conflict = false;
    for e in originals.values().copied() {
        if chosen.is_some_and(|(_, prior)| prior.time > e.time) {
            continue;
        }
        let Some(next) = revision(&e.body, e.time) else {
            continue;
        };
        if let Some((target, publisher)) = chosen.filter(|(_, prior)| prior.time == e.time) {
            if !target.compatible(next) {
                conflict = true;
            } else if target.time.is_none() && next.time.is_some()
                || target == next && source_order(&e.channel) < source_order(&publisher.channel)
            {
                chosen = Some((next, e));
            }
        } else {
            chosen = Some((next, e));
            conflict = false;
        }
    }
    let Some((target, publisher)) = chosen else {
        return formal_conflict_decision(course);
    };
    let latest = publisher.time;
    if let Some(course) = course {
        if !course.conflict && (conflict || course.transition.at >= latest) {
            return Some(RevisionDecision {
                date: course.transition.date,
                revised: false,
                conflict: false,
                changed_at: course.transition.at,
                source: course.transition.original.channel.clone(),
                evidence_key: course.transition.original.key.clone(),
            });
        }
        conflict |= course.conflict && course.latest.at >= latest;
    }
    Some(RevisionDecision {
        date: (!conflict).then_some(target),
        revised: !conflict,
        conflict,
        changed_at: if conflict { 0 } else { latest },
        source: publisher.channel.clone(),
        evidence_key: if conflict {
            String::new()
        } else {
            publisher.key.clone()
        },
    })
}

fn compatible_detail(evidence: &[Evidence], detail_deadline: i64) -> Option<Date> {
    if detail_deadline <= 0 {
        return None;
    }
    let date = from_time(detail_deadline, false)?;
    if formal(evidence).is_some_and(|course| {
        course.conflict
            || course
                .transition
                .date
                .is_none_or(|listed| !listed.compatible(date))
    }) {
        return None;
    }
    Some(date)
}

pub fn course_detail_time(evidence: &[Evidence], detail_deadline: Option<i64>) -> Option<i64> {
    let ms = detail_deadline?;
    if revision_decision(evidence).is_some() {
        return None;
    }
    compatible_detail(evidence, ms)?.exact_time()
}

pub(crate) fn learning_reference(
    originals: &[Evidence],
    detail_deadline: Option<i64>,
) -> Option<i64> {
    let current = formal(originals);
    if current.is_some_and(|course| course.conflict) {
        return None;
    }
    let reference = match detail_deadline {
        Some(ms) => from_time(ms, false)?,
        None => current?.transition.date?,
    };
    let ms = reference.exact_time().filter(|&t| t > 0)?;
    let mut local_course = false;
    for e in originals
        .iter()
        .filter(|e| !e.approximate && e.channel == "CHAOXING" && e.time > 0)
    {
        local_course = true;
        if list_date(&e.body, e.time).is_some_and(|date| !date.compatible(reference)) {
            return None;
        }
    }
    if !local_course {
        return None;
    }
    if detail_deadline.is_some()
        && revision_decision(originals).is_some_and(|revision| {
            revision.conflict || revision.date.is_none_or(|date| !date.compatible(reference))
        })
    {
        return None;
    }
    Some(ms)
}

/// Resolve a homework item from local observations, listing the exact originals
/// responsible for its day and clock. A manual edit or saved due is applied by
/// the item resolver only after this evidence has been evaluated.
pub fn explain_homework(
    evidence: &[Evidence],
    overview: &str,
    detail_deadline: Option<i64>,
    updated: i64,
    markers: &[DeadlineMarker],
    learned: &[TimingRule],
) -> DeadlineBasis {
    let course = formal(evidence);
    if let Some(decision) = revision_with_formal(evidence, course) {
        let Some(date) = decision.date else {
            return DeadlineBasis::conflicting();
        };
        let kind = if decision.revised {
            ProofKind::Revision
        } else {
            ProofKind::CourseList
        };
        return DeadlineBasis::single(
            date,
            Proof::new(kind, &decision.source, &decision.evidence_key),
        );
    }
    let detail = match detail_deadline {
        Some(ms) => compatible_detail(evidence, ms),
        None => detail_date(overview, updated),
    };
    let mut platform = course
        .filter(|listed| !listed.conflict)
        .and_then(|listed| {
            listed.latest.date.map(|date| {
                DeadlineBasis::observed(date, ProofKind::CourseList, listed.latest.original)
            })
        })
        .unwrap_or_default();
    let mut relative = DeadlineBasis::default();
    let mut last_relative = i64::MIN;
    let mut notice = DeadlineBasis::default();
    let mut conflict = false;
    let mut unresolved = false;
    let mut eligible = Vec::new();
    for e in evidence.iter().filter(|e| !e.approximate) {
        if e.channel == "CHAOXING" {
            if e.time >= last_relative {
                if let Some(date) = countdown(&e.body, e.time) {
                    relative = DeadlineBasis::observed(date, ProofKind::Countdown, e);
                    last_relative = e.time;
                }
            }
            continue;
        }
        if combined_chat(e)
            || question(&e.body)
            || unclear(&e.body)
            || revision_cue(&plain(&e.body))
        {
            continue;
        }
        let field = notice_date(e, markers);
        if let Some(date) = field.date {
            if notice
                .date
                .is_none_or(|old| old.time.is_none() && old.compatible(date))
            {
                notice = DeadlineBasis::observed(date, ProofKind::Notice, e);
            } else if notice.date.is_some_and(|old| !old.compatible(date)) {
                conflict = true;
            }
        }
        unresolved |= field.unresolved;
        if !learned.is_empty() {
            eligible.push(e);
        }
    }
    let learned_notice = super::timing::learned_homework(eligible, learned);
    if let Some(learned_date) = learned_notice.date {
        if !conflict
            && !unresolved
            && notice
                .date
                .is_none_or(|old| old.time.is_none() && old.compatible(learned_date))
        {
            notice = learned_notice.clone();
        }
    }
    if let Some(date) = detail {
        if platform.date.is_none_or(|listed| {
            date.time.is_some() && (detail_deadline.is_none() || listed.time.is_none())
        }) {
            platform =
                DeadlineBasis::single(date, Proof::new(ProofKind::CourseDetail, "CHAOXING", ""));
        }
    }
    if platform.date.is_some_and(|date| date.time.is_some()) {
        return platform;
    }
    if let Some(base) = platform.date.or(relative.date) {
        if !conflict
            && notice
                .date
                .is_some_and(|d| d.time.is_some() && d.day == base.day)
        {
            let first = if platform.date.is_some() {
                platform
            } else {
                relative
            };
            return first.with_clock(notice);
        }
        if platform.date.is_none() {
            return relative;
        }
        if relative.date.is_some_and(|date| date.day == base.day) {
            return platform.with_clock(relative);
        }
        return platform;
    }
    if conflict {
        return DeadlineBasis::conflicting();
    }
    if notice.date.is_some() {
        return notice;
    }
    if learned_notice.date.is_none() {
        learned_notice
    } else {
        DeadlineBasis::default()
    }
}
