use super::edit::iso_day;
use super::timing::receipts;
use super::{
    corrected, course_detail_time, decode_timing, detail_time, explain_homework, explain_marked,
    from_time, revision_decision, signup_deadline, Date, TimingRule,
};
use chrono::NaiveDate;
use easyddl_course_links::hash;
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_rules::{application_key, ItemRules, Rule};
use serde_json::Value;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ProofKind {
    Manual,
    CourseList,
    CourseDetail,
    Countdown,
    Notice,
    LearnedNotice,
    Revision,
    Rule,
    Stored,
    Synced,
    Conflict,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Proof {
    pub kind: ProofKind,
    /// Empty for a manual deadline, a summary, or an unattributed conflict.
    pub source: String,
    /// Empty if no single local original can be opened.
    pub evidence_key: String,
}

impl Proof {
    pub fn new(kind: ProofKind, source: &str, key: &str) -> Self {
        Self {
            kind,
            source: source.to_owned(),
            evidence_key: key.to_owned(),
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct DeadlineBasis {
    pub date: Option<Date>,
    pub proofs: Vec<Proof>,
}

impl DeadlineBasis {
    pub(crate) fn single(date: Date, proof: Proof) -> Self {
        Self {
            date: Some(date),
            proofs: vec![proof],
        }
    }

    pub(crate) fn observed(date: Date, kind: ProofKind, source: &Evidence) -> Self {
        Self::single(date, Proof::new(kind, &source.channel, &source.key))
    }

    fn summary(date: Date, kind: ProofKind) -> Self {
        Self::single(date, Proof::new(kind, "", ""))
    }

    pub(crate) fn conflicting() -> Self {
        Self {
            date: None,
            proofs: vec![Proof::new(ProofKind::Conflict, "", "")],
        }
    }

    pub(crate) fn disputed(first: &Evidence, second: &Evidence) -> Self {
        let mut proofs: Vec<_> = [first, second]
            .into_iter()
            .map(|e| Proof::new(ProofKind::Conflict, &e.channel, &e.key))
            .collect();
        proofs.dedup();
        Self { date: None, proofs }
    }

    pub(crate) fn with_clock(mut self, clock: Self) -> Self {
        self.date = clock.date;
        self.proofs.extend(clock.proofs);
        self
    }

    pub fn conflict(&self) -> bool {
        self.date.is_none() && self.proofs.iter().any(|p| p.kind == ProofKind::Conflict)
    }

    pub fn application_conflict(&self) -> bool {
        self.date.is_none()
            && self
                .proofs
                .iter()
                .any(|p| p.kind == ProofKind::Conflict && p.source == "APP")
    }
}

#[derive(Debug, Default)]
pub(crate) struct General<'a> {
    pub reference: &'a str,
    pub publisher: &'a str,
    pub decided_at: i64,
    pub status: &'a str,
    pub article: bool,
    pub calendar: bool,
    pub all_day: Option<NaiveDate>,
    pub deadline_day: Option<NaiveDate>,
}

impl<'a> General<'a> {
    fn decode(raw: &'a str) -> Option<Self> {
        let mut fields = raw.split('\t');
        let reference = fields.next()?;
        let publisher = fields.next()?;
        let decided_at = fields.next()?.parse().ok()?;
        let fourth = fields.next()?;
        let (detail, status) = fields
            .next()
            .map_or((None, fourth), |status| (Some(fourth), status));
        if fields.next().is_some()
            || !matches!(
                status,
                "OPEN"
                    | "RESCHEDULED"
                    | "REOPENED"
                    | "CANCELLED"
                    | "SOURCE_MISSING"
                    | "DEADLINE_PENDING"
            )
        {
            return None;
        }
        let mut state = Self {
            reference,
            publisher,
            decided_at,
            status,
            ..Self::default()
        };
        match detail {
            None => {}
            Some("article") => state.article = true,
            Some(value) if value.starts_with("article-day:") => {
                state.article = true;
                state.deadline_day = Some(iso_day(value.strip_prefix("article-day:")?)?);
            }
            Some(value) if value.starts_with("calendar:") => {
                state.calendar = true;
                let mut parts = value.split(':').skip(1);
                parts.next()?.parse::<i32>().ok()?;
                let day = parts.next()?;
                if !day.is_empty() {
                    state.all_day = Some(iso_day(day)?);
                }
                if parts.next().is_some() {
                    parts.next()?;
                    parts.next()?.parse::<i64>().ok()?;
                    if parts.next().is_some() {
                        return None;
                    }
                }
            }
            Some(_) => return None,
        }
        Some(state)
    }

    pub fn closed(&self) -> bool {
        matches!(self.status, "CANCELLED" | "SOURCE_MISSING")
    }
    pub fn pending(&self) -> bool {
        self.status == "DEADLINE_PENDING"
    }
}

pub(crate) fn general(item: &Item) -> General<'_> {
    General::decode(&item.general).unwrap_or(General {
        status: "OPEN",
        ..General::default()
    })
}

pub fn source_closed(item: &Item) -> bool {
    general(item).closed()
}
pub fn awaiting_deadline(item: &Item) -> bool {
    general(item).pending()
}
pub fn all_day(item: &Item) -> Option<NaiveDate> {
    general(item).all_day
}
pub fn stored_day(item: &Item) -> Option<NaiveDate> {
    general(item).deadline_day
}

fn sync_only(item: &Item) -> bool {
    item.evidence.is_empty() && item.identity.starts_with("live:sync:")
}

/// Holds a snapshot of admission rules and approved local timing styles. Build
/// once when scanning the inbox, then discard on a settings change.
#[derive(Default)]
pub struct DeadlineResolver {
    pub rules: ItemRules,
    pub timing: Vec<TimingRule>,
    legacy_apps: Vec<String>,
}

impl DeadlineResolver {
    pub fn from_inbox(inbox: &Inbox) -> Self {
        Self::build(inbox, false)
    }

    pub(crate) fn build(inbox: &Inbox, learning: bool) -> Self {
        let rules = ItemRules::from_inbox(inbox);
        let mut legacy_apps = Vec::new();
        if learning || rules.has_application_deadline_markers() {
            let known = Rule::from_inbox(inbox).applications;
            if !known.is_empty() {
                if let Ok(Value::Object(bindings)) =
                    serde_json::from_str(inbox.get("application.bindings"))
                {
                    legacy_apps.extend(
                        bindings
                            .into_iter()
                            .map(|(id, _)| id)
                            .filter(|id| known.contains_key(&application_key(id))),
                    );
                }
            }
        }
        Self {
            rules,
            timing: decode_timing(inbox.get("homework.patterns")),
            legacy_apps,
        }
    }

    pub(crate) fn application_receipts(&self, e: &Evidence) -> Vec<String> {
        let confirmed = receipts(&e.provenance, e.time);
        if !confirmed.is_empty() {
            return confirmed.into_keys().collect();
        }
        // Old Windows records had no separate receipt. Reconstruct the hashed
        // delivery key only from locally bound applications and this original.
        let Some(day) = from_time(e.time, false).map(|d| d.day) else {
            return Vec::new();
        };
        for identity in &self.legacy_apps {
            for offset in -2..=2 {
                let Some(date) = day.checked_add_signed(chrono::Duration::days(offset)) else {
                    continue;
                };
                let digest = hash(&format!("{identity}\n{date}\n{}", e.body));
                if e.key == hash(&format!("live:windows-application:{digest}")) {
                    return vec![application_key(identity)];
                }
            }
        }
        Vec::new()
    }

    fn application(&self, item: &Item) -> DeadlineBasis {
        let mut result = DeadlineBasis::default();
        let mut selected = None;
        for e in item
            .evidence
            .iter()
            .filter(|e| !e.approximate && e.channel == "APP" && e.time > 0)
        {
            for key in self.application_receipts(e) {
                let markers = self
                    .rules
                    .application_deadline_markers(&item.kind, &key, &e.body);
                let reading = explain_marked(std::slice::from_ref(e), &markers);
                if reading.proofs.is_empty() {
                    continue;
                }
                let Some(date) = reading.date else {
                    return DeadlineBasis::disputed(e, e);
                };
                if result.date.is_some_and(|old| !old.compatible(date)) {
                    return DeadlineBasis::disputed(selected.unwrap_or(e), e);
                }
                if result.date.is_none_or(|old| old.time.is_none()) {
                    result = reading;
                    selected = Some(e);
                }
            }
        }
        result
    }

    fn homework(&self, item: &Item, use_rules: bool) -> DeadlineBasis {
        let work = item.work.as_ref();
        let detail = work.and_then(|w| w.deadline);
        let mut overview = work.map_or("", |w| w.overview.as_str());
        if detail.is_none() && item.due.is_some() {
            if let Some(legacy) = detail_time(overview, item.updated) {
                if Some(legacy) != item.due
                    && course_detail_time(&item.evidence, Some(legacy)).is_none()
                {
                    overview = "";
                }
            }
        }
        let markers = if use_rules {
            self.rules.deadline_markers(item)
        } else {
            vec![]
        };
        explain_homework(
            &item.evidence,
            overview,
            detail,
            item.updated,
            &markers,
            &self.timing,
        )
    }

    /// Only original evidence or a retained article date, before applying the
    /// stored exact value and the independent local correction register.
    pub fn observed(&self, item: &Item) -> DeadlineBasis {
        let state = general(item);
        if item.sample || state.pending() {
            return DeadlineBasis::default();
        }
        if item.due.is_none() && !state.closed() {
            if let Some(day) = state.deadline_day {
                let detail = item
                    .work
                    .as_ref()
                    .and_then(|w| w.deadline)
                    .and_then(|t| from_time(t, false));
                if item.kind == "HOMEWORK" && detail.is_some_and(|date| date.day == day) {
                    let basis = self.homework(item, false);
                    if basis
                        .proofs
                        .iter()
                        .any(|p| p.kind == ProofKind::CourseDetail)
                    {
                        return basis;
                    }
                }
                return DeadlineBasis::summary(Date::date_only(day), ProofKind::Stored);
            }
        }
        if item.kind == "HOMEWORK" {
            return self.homework(item, true);
        }
        if item.attention || state.all_day.is_some() || state.closed() {
            return DeadlineBasis::default();
        }
        let marked = explain_marked(&item.evidence, &self.rules.deadline_markers(item));
        if !marked.proofs.is_empty() || item.due.is_some() {
            return marked;
        }
        if item.kind == "OTHER" && self.rules.has_application_deadline_markers() {
            return self.application(item);
        }
        if item.kind == "EVENT" {
            let learned = signup_deadline(&item.evidence, &self.timing);
            if !learned.proofs.is_empty() {
                return learned;
            }
            if state.reference.is_empty() && state.publisher.is_empty() && !state.article {
                return super::events::chat_signup_day(&item.evidence);
            }
        }
        marked
    }

    pub fn source_basis(&self, item: &Item) -> DeadlineBasis {
        let reading = self.observed(item);
        let date = match item.due {
            Some(ms) => from_time(ms, false),
            None => reading.date,
        };
        if let Some(date) = date {
            if sync_only(item) {
                return DeadlineBasis::summary(date, ProofKind::Synced);
            }
            if reading.date != Some(date) {
                return DeadlineBasis::summary(date, ProofKind::Stored);
            }
        } else if item.due.is_some() {
            return DeadlineBasis::default();
        }
        reading
    }

    pub fn explain(&self, item: &Item) -> DeadlineBasis {
        if let Some(date) = corrected(item) {
            return DeadlineBasis::summary(date, ProofKind::Manual);
        }
        self.source_basis(item)
    }

    pub fn source(&self, item: &Item) -> Option<Date> {
        if let Some(ms) = item.due {
            return from_time(ms, false);
        }
        self.observed(item).date
    }

    pub fn effective(&self, item: &Item) -> Option<Date> {
        corrected(item).or_else(|| self.source(item))
    }

    pub fn application_conflict(&self, item: &Item) -> bool {
        item.kind == "OTHER"
            && item.due.is_none()
            && corrected(item).is_none()
            && self.observed(item).application_conflict()
    }
}

pub fn source_basis(item: &Item) -> DeadlineBasis {
    DeadlineResolver::default().source_basis(item)
}
pub fn source_basis_in(inbox: &Inbox, item: &Item) -> DeadlineBasis {
    DeadlineResolver::from_inbox(inbox).source_basis(item)
}
pub fn explain(item: &Item) -> DeadlineBasis {
    DeadlineResolver::default().explain(item)
}
pub fn explain_in(inbox: &Inbox, item: &Item) -> DeadlineBasis {
    DeadlineResolver::from_inbox(inbox).explain(item)
}
pub fn source(item: &Item) -> Option<Date> {
    DeadlineResolver::default().source(item)
}
pub fn source_in(inbox: &Inbox, item: &Item) -> Option<Date> {
    if let Some(ms) = item.due {
        return from_time(ms, false);
    }
    DeadlineResolver::from_inbox(inbox).source(item)
}
pub fn effective(item: &Item) -> Option<Date> {
    DeadlineResolver::default().effective(item)
}
pub fn effective_in(inbox: &Inbox, item: &Item) -> Option<Date> {
    corrected(item).or_else(|| source_in(inbox, item))
}
pub fn exact(item: &Item) -> Option<i64> {
    effective(item)?.exact_time()
}

/// Apply a confirmed amendment (or conflict) to the automatic source register.
/// Never overwrite the manual register, including its restore timestamp.
pub fn reconcile(item: &mut Item) -> bool {
    if item.sample || sync_only(item) || item.kind != "HOMEWORK" {
        return false;
    }
    let Some(change) = revision_decision(&item.evidence) else {
        return false;
    };
    let due = change.exact_time();
    let amended = item.amended || change.revised;
    let changed = item.due != due || item.attention != change.conflict || item.amended != amended;
    item.due = due;
    item.attention = change.conflict;
    item.amended = amended;
    changed
}

/// Re-evaluate a moved original only when it previously accounted for the
/// stored clock. A separate exact value from another source is preserved.
pub fn recheck_moved_deadline(
    previous: &Item,
    item: &mut Item,
    resolver: &DeadlineResolver,
) -> bool {
    let before = resolver.observed(previous);
    let after = resolver.observed(item);
    let due = after.date.and_then(Date::exact_time);
    let conflict = after.conflict();
    if before == after
        || item.due == due && item.attention == conflict
        || item.due.is_some() && item.due != before.date.and_then(Date::exact_time)
    {
        return false;
    }
    item.due = due;
    item.attention = conflict;
    if item.kind == "HOMEWORK" && !item.sample {
        item.amended |= revision_decision(&item.evidence).is_some_and(|r| r.revised);
    }
    true
}
