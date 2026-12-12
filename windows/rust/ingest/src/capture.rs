use crate::assignments::Assignments;
use crate::chat::{all_linked, split_chat};
use crate::classify::{
    automatic, classified, course_input, history_rejection, valid_kind, Candidate,
};
use crate::patterns::Patterns;
use crate::transfer::{target, transfer};
use crate::util::*;
use crate::{approval, general, homework};
use easyddl_actions as actions;
use easyddl_domain::{Evidence, Inbox, Input, Item};
use easyddl_rules::{group_key, website_key, Rule};
use easyddl_syncstate as sync;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashMap};

/// Counts represent deliveries, not the number of cards left after folding.
/// When a delivery splits into several items, refs contains every new original.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Batch {
    pub added: usize,
    pub changed: usize,
    pub skipped: usize,
    pub ids: Vec<i64>,
    pub deliveries: Vec<Delivery>,
    pub transfers: BTreeMap<i64, i64>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Delivery {
    pub id: i64,
    pub added: bool,
    pub changed: bool,
    pub evidence_changed: bool,
    pub refs: Vec<(i64, String)>,
}

impl Delivery {
    pub(crate) fn skipped() -> Self {
        Self::existing(-1, false)
    }
    pub(crate) fn existing(id: i64, evidence_changed: bool) -> Self {
        Self {
            id,
            added: false,
            changed: false,
            evidence_changed,
            refs: vec![],
        }
    }
    pub(crate) fn added(id: i64, key: &str, changed: bool) -> Self {
        Self {
            id,
            added: true,
            changed,
            evidence_changed: false,
            refs: vec![(id, key.to_owned())],
        }
    }
    fn priority(&self) -> (bool, bool, bool, bool) {
        (self.added, self.changed, self.evidence_changed, self.id > 0)
    }
    fn push(&mut self, mut part: Self) {
        if part.priority() > self.priority() {
            self.id = part.id;
        }
        self.added |= part.added;
        self.changed |= part.changed;
        self.evidence_changed |= part.evidence_changed;
        self.refs.append(&mut part.refs);
    }
}

fn scope_id(id: &str, sample: bool) -> String {
    let id = id.trim();
    if id.is_empty() {
        return String::new();
    }
    let prefix = if sample { "sample:" } else { "live:" };
    if id.starts_with(prefix) {
        id.to_string()
    } else {
        format!("{prefix}{id}")
    }
}

pub(crate) struct Prepared {
    pub input: Input,
    pub candidate: Candidate,
    pub identity: String,
    pub legacy_identity: String,
    pub evidence: Evidence,
    pub restored: String,
    pub source: String,
}

fn source_key(input: &Input) -> String {
    if !automatic(input) {
        return String::new();
    }
    let e = &input.evidence;
    match e.channel.as_str() {
        "APP" => get(&input.extra, "applicationKey").to_owned(),
        "WEB" => website_key(get(&input.extra, "webAddress")),
        "QQ" | "WECHAT" if history(&e.key).is_some() => group_key(&e.channel, &e.origin),
        _ => String::new(),
    }
}

fn normalize_input(mut input: Input, now: i64) -> Option<Input> {
    let e = &mut input.evidence;
    e.channel = e.channel.trim().to_ascii_uppercase();
    if e.channel.is_empty() {
        e.channel = "IMPORT".into();
    }
    if !matches!(
        e.channel.as_str(),
        "IMPORT" | "WEB" | "QQ" | "WECHAT" | "CHAOXING" | "APP"
    ) {
        return None;
    }
    e.origin = limited(e.origin.trim(), 240).to_owned();
    e.body = limited(e.body.trim(), 12000).to_owned();
    input.kind = input.kind.trim().to_ascii_uppercase();
    if !input.kind.is_empty() && !valid_kind(&input.kind) {
        return None;
    }
    if e.time == 0 && e.key.is_empty() {
        e.time = now;
    }
    if e.body.is_empty() || day(e.time).is_none() {
        return None;
    }
    Some(input)
}

impl Prepared {
    fn new(
        identities: Option<&sync::IdentityContext>,
        input: Input,
        rule: &Rule,
        patterns: &Patterns,
        now: i64,
    ) -> Option<Self> {
        let auto = automatic(&input);
        let e = &input.evidence;
        if auto
            && e.key.starts_with("windows-notification:")
            && chat(&e.channel)
            && rule.has_exclusive_chat_scope(&e.channel)
            && get(&input.extra, "confirmedRoute").is_empty()
        {
            return None;
        }
        let mut candidate = classified(&input, rule, patterns);
        if candidate.is_none() && !auto && !input.sample && input.kind.is_empty() {
            // Undated text pasted into a named source still has explicit user intent.
            let mut fallback = input.clone();
            fallback.evidence.channel = "IMPORT".into();
            candidate = crate::candidate(&fallback);
        }
        let candidate = candidate?;
        if auto {
            if history_rejection(&input, &candidate, now, patterns).is_some() {
                return None;
            }
            if !matches!(candidate.kind.as_str(), "EVENT" | "REFERENCE" | "SCHEDULE")
                && !(candidate.kind == "OTHER"
                    && e.channel == "WEB"
                    && flag(&input.extra, "article"))
                && !rule.accepts_input(&input, &candidate.kind, "")
            {
                return None;
            }
            if course_input(&input)
                && candidate.due.is_some_and(|due| due <= e.time)
                && !matches!(input.status.as_str(), "可补交" | "待重做")
            {
                return None;
            }
        }
        let mut evidence = e.clone();
        evidence.key = evidence_key(&input);
        evidence.link.clone_from(&candidate.link);
        if e.channel == "WEB" && candidate.kind == "HOMEWORK" && flag(&input.extra, "article") {
            if let Some(page) = e.body.lines().nth(1).filter(|s| link_key(s).is_some()) {
                evidence.link = page.to_string();
            }
        }
        for field in [
            "course",
            "courseMatch",
            "course.target",
            "applicationKey",
            "applicationLabel",
            "provider",
        ] {
            if let Some(v) = input.extra.get(field).filter(|s| !s.is_empty()) {
                evidence.extra.insert(field.to_owned(), v.clone());
            }
        }
        let source = source_key(&input);
        with_receipt(&mut evidence, &source, e.time);
        let restored =
            if let Some(context) = identities.filter(|_| !input.sample && !candidate.is_change) {
                let mut identity_evidence = evidence.clone();
                let form = get(&input.extra, "signup");
                identity_evidence.link = if !form.is_empty() && signup_key(form).is_some() {
                    form.into()
                } else {
                    candidate.link.clone()
                };
                context
                    .restored_identity_for(&candidate.kind, &identity_evidence)
                    .unwrap_or_default()
            } else {
                String::new()
            };
        let identity = scope_id(&candidate.key, input.sample);
        let legacy_identity = scope_id(&input.legacy_identity, input.sample);
        Some(Self {
            input,
            candidate,
            identity,
            legacy_identity,
            evidence,
            restored,
            source,
        })
    }
}

pub(crate) fn insert(inbox: &mut Inbox, item: Item) -> Result<i64, String> {
    if inbox.next_id <= 0 || inbox.next_id == i64::MAX {
        return Err("事项编号已超出可保存范围。".into());
    }
    Ok(inbox.insert(item))
}

fn prepare_inbox(inbox: &mut Inbox) -> Result<(), String> {
    let mut ids = BTreeSet::new();
    let mut next = inbox.next_id.max(1);
    for item in &inbox.items {
        if item.id <= 0 || !ids.insert(item.id) {
            return Err("事项编号重复或无效，请先恢复收件箱。".into());
        }
        next = next.max(item.id.saturating_add(1));
    }
    inbox.next_id = next;
    Ok(())
}

#[derive(Default)]
struct Index {
    keys: HashMap<String, i64>,
    by_id: HashMap<i64, usize>,
    assignments: Assignments,
}

impl Index {
    fn new(inbox: &Inbox, assignments: Assignments) -> Self {
        let mut index = Self {
            assignments,
            ..Self::default()
        };
        for (at, item) in inbox.items.iter().enumerate() {
            index.by_id.insert(item.id, at);
            for e in &item.evidence {
                if !e.key.is_empty() {
                    index.keys.entry(e.key.clone()).or_insert(item.id);
                }
            }
        }
        index
    }
    fn known(&self, inbox: &Inbox, input: &Input, key: &str) -> Option<usize> {
        let valid = |idx: usize| {
            inbox
                .items
                .get(idx)
                .is_some_and(|item| item.sample == input.sample)
        };
        if let Some(&idx) = self
            .keys
            .get(key)
            .and_then(|id| self.by_id.get(id))
            .filter(|&&i| valid(i))
        {
            return Some(idx);
        }
        let e = &input.evidence;
        let protocol = history(&e.key)?;
        if e.key != history_key(protocol, &e.origin, &e.body, e.time, false) {
            return None;
        }
        let legacy = digest(&format!(
            "live:{}",
            history_key(protocol, &e.origin, &e.body, e.time, true)
        ));
        let &idx = self.keys.get(&legacy).and_then(|id| self.by_id.get(id))?;
        if !valid(idx) {
            return None;
        }
        // Legacy IDs removed *all* whitespace. Only accept after recomputing
        // the modern key from the actual saved body, not from the new input.
        inbox.items[idx]
            .evidence
            .iter()
            .any(|prior| {
                prior.key == legacy
                    && prior.channel == e.channel
                    && history_key(protocol, &prior.origin, &prior.body, prior.time, false) == e.key
            })
            .then_some(idx)
    }

    fn parts(&self, inbox: &Inbox, input: Input) -> Vec<Input> {
        if !automatic(&input) || !chat(&input.evidence.channel) {
            return vec![input];
        }
        let raw = &input.evidence.key;
        if !raw.starts_with("windows-notification:")
            && !raw.starts_with("qq-history:2:")
            && !raw.starts_with("wechat-copy:2:")
        {
            return vec![input];
        }
        let parts = split_chat(&input);
        if parts.is_empty()
            || !all_linked(&parts) && self.known(inbox, &input, &evidence_key(&input)).is_some()
        {
            vec![input]
        } else {
            parts
        }
    }

    fn refresh(&mut self, inbox: &Inbox, entry: &Prepared, delivery: &Delivery, before: usize) {
        if delivery.id <= 0 {
            return;
        }
        if inbox.items.len() < before {
            *self = Self::new(inbox, std::mem::take(&mut self.assignments));
            return;
        }
        for (index, item) in inbox.items.iter().enumerate().skip(before) {
            self.by_id.insert(item.id, index);
        }
        if let Some(index) = self.by_id.get(&delivery.id).copied() {
            if let Some(item) = inbox.items.get(index) {
                self.assignments.record(item);
            }
            if inbox
                .items
                .get(index)
                .is_some_and(|i| i.evidence.iter().any(|e| e.key == entry.evidence.key))
            {
                self.keys.insert(entry.evidence.key.clone(), delivery.id);
            }
        }
    }
}

fn dispatch(
    inbox: &mut Inbox,
    entry: &Prepared,
    known: Option<usize>,
    assignments: &Assignments,
    rule: &Rule,
    now: i64,
    changes: &mut BTreeMap<i64, i64>,
) -> Result<Delivery, String> {
    let kind = entry.candidate.kind.as_str();
    if kind == "OTHER" && entry.evidence.channel == "APP" && !entry.input.sample {
        if let Some(outcome) = approval::ingest(inbox, entry, known, now, changes)? {
            return Ok(outcome);
        }
    }
    if matches!(kind, "EVENT" | "REFERENCE" | "SCHEDULE")
        || kind == "OTHER" && entry.evidence.channel == "WEB"
    {
        general::ingest(inbox, entry, known, rule, now, changes)
    } else {
        homework::ingest(inbox, entry, known, assignments, now)
    }
}

fn capture_one(
    inbox: &mut Inbox,
    index: &mut Index,
    mut entry: Prepared,
    rule: &Rule,
    now: i64,
    changes: &mut BTreeMap<i64, i64>,
) -> Result<Delivery, String> {
    let known = index.known(inbox, &entry.input, &entry.evidence.key);
    if let Some(i) = known {
        let e = &entry.input.evidence;
        if let Some(protocol) = history(&e.key) {
            if let Some(original) = inbox.items[i].evidence.iter().find(|prior| {
                prior.channel == e.channel
                    && history_key(protocol, &prior.origin, &prior.body, prior.time, false) == e.key
            }) {
                entry.evidence.key.clone_from(&original.key);
            }
        }
    }
    let len = inbox.items.len();
    let mut delivery = dispatch(inbox, &entry, known, &index.assignments, rule, now, changes)?;
    index.refresh(inbox, &entry, &delivery, len);
    if known.is_some() && delivery.id > 0 {
        if let Some(item) = index
            .by_id
            .get(&delivery.id)
            .and_then(|&i| inbox.items.get_mut(i))
        {
            if let Some(prior) = item
                .evidence
                .iter_mut()
                .find(|e| e.key == entry.evidence.key)
            {
                let mut changed = with_receipt(prior, &entry.source, entry.evidence.time);
                for (field, value) in &entry.evidence.extra {
                    if !prior.extra.contains_key(field) && !value.is_empty() {
                        prior.extra.insert(field.clone(), value.clone());
                        changed = true;
                    }
                }
                delivery.evidence_changed |= changed;
            }
        }
    }
    Ok(delivery)
}

fn reconcile(
    inbox: &mut Inbox,
    rule: &Rule,
    patterns: &Patterns,
    checked: &BTreeMap<String, String>,
    now: i64,
    changes: &mut BTreeMap<i64, i64>,
) {
    if !changes.is_empty() {
        transfer(inbox, changes);
    }
    if let Some(workspace) = sync::saved_workspace(inbox) {
        let restored = sync::attach_restored(inbox, &workspace);
        if !restored.is_empty() {
            transfer(inbox, &restored);
            changes.extend(restored);
        }
    }
    homework::reconcile(inbox, rule, patterns, checked, now, changes);
    if !changes.is_empty() {
        transfer(inbox, changes);
        let followed: Vec<_> = changes
            .iter()
            .map(|(&from, &to)| (from, target(to, changes)))
            .collect();
        changes.extend(followed);
    }
}

fn finish(
    before: &Inbox,
    inbox: &Inbox,
    deliveries: Vec<Vec<Delivery>>,
    transfers: BTreeMap<i64, i64>,
) -> Batch {
    let mut out = Batch {
        transfers,
        ..Default::default()
    };
    let old: HashMap<_, _> = before.items.iter().map(|i| (i.id, i)).collect();
    let current: HashMap<_, _> = inbox.items.iter().map(|i| (i.id, i)).collect();
    let mut announced = BTreeSet::new();
    let mut ids = BTreeSet::new();
    for fragments in deliveries {
        let mut delivery = Delivery::skipped();
        for mut part in fragments {
            part.id = target(part.id, &out.transfers);
            if part.id > 0 {
                if ids.insert(part.id) {
                    out.ids.push(part.id);
                }
                if let (Some(previous), Some(item)) = (old.get(&part.id), current.get(&part.id)) {
                    if item.kind == "HOMEWORK" && !item.sample {
                        if let Some(revision) = easyddl_dates::revision_decision(&item.evidence) {
                            let different = previous.due != revision.exact_time()
                                || previous.due.is_none()
                                    && revision.date.is_some()
                                    && easyddl_dates::revision_decision(&previous.evidence)
                                        .and_then(|d| d.date)
                                        != revision.date;
                            part.changed = !previous.closed()
                                && !revision.conflict
                                && different
                                && announced.insert(part.id);
                        }
                    }
                }
                for (id, _) in &mut part.refs {
                    *id = target(*id, &out.transfers);
                }
            }
            delivery.push(part);
        }
        out.added += usize::from(delivery.added);
        out.changed += usize::from(delivery.changed);
        out.skipped += usize::from(delivery.id < 0);
        out.deliveries.push(delivery);
    }
    out
}

/// One atomic in-memory batch, including split deliveries and subsequent
/// cross-source folds. Persist the inbox only after this function succeeds.
pub fn capture(inbox: &mut Inbox, inputs: Vec<Input>, now: i64) -> Result<Batch, String> {
    if inputs.is_empty() {
        return Ok(Batch::default());
    }
    let rule = Rule::try_from_inbox(inbox)?;
    let patterns = Patterns::read(inbox);
    let mut next = inbox.clone();
    prepare_inbox(&mut next)?;
    let identities = sync::IdentityContext::from_inbox(&next);
    let mut index = Index::new(&next, Assignments::batch(inbox, &inputs));
    let mut groups = Vec::with_capacity(inputs.len());
    let mut changes = BTreeMap::new();
    for raw in inputs {
        let mut deliveries = vec![];
        if let Some(input) = normalize_input(raw, now) {
            for part in index.parts(&next, input) {
                if let Some(entry) = Prepared::new(identities.as_ref(), part, &rule, &patterns, now)
                {
                    deliveries.push(capture_one(
                        &mut next,
                        &mut index,
                        entry,
                        &rule,
                        now,
                        &mut changes,
                    )?);
                }
            }
        }
        groups.push(deliveries);
    }
    if next != *inbox {
        reconcile(
            &mut next,
            &rule,
            &patterns,
            &BTreeMap::new(),
            now,
            &mut changes,
        );
        actions::mark_changes(inbox, &mut next, now);
    }
    let result = finish(inbox, &next, groups, changes);
    *inbox = next;
    Ok(result)
}

pub fn repair(inbox: &mut Inbox, now: i64) -> Result<Batch, String> {
    repair_with_groups(inbox, now, &BTreeMap::new())
}

/// Reconcile a legacy load with already verified group-to-class bindings.
/// This does not inspect files, initiate synchronization or create a receipt.
pub fn repair_with_groups(
    inbox: &mut Inbox,
    now: i64,
    checked: &BTreeMap<String, String>,
) -> Result<Batch, String> {
    let rule = Rule::try_from_inbox(inbox)?;
    let patterns = Patterns::read(inbox);
    let mut next = inbox.clone();
    prepare_inbox(&mut next)?;
    let mut changes = BTreeMap::new();
    let receipts = sync::receipt_index(&next);
    for item in &mut next.items {
        if item.sample {
            continue;
        }
        if item.kind == "EVENT" {
            let synced = receipts
                .get(&item.id)
                .is_some_and(|r| r.contains_key("WEB"));
            easyddl_dates::repair_signup_deadline(item, synced);
        } else if item.kind == "OTHER" {
            approval::annotate(item, &rule);
        }
    }
    reconcile(&mut next, &rule, &patterns, checked, now, &mut changes);
    let mut batch = Batch {
        transfers: changes,
        ..Default::default()
    };
    if next != *inbox {
        actions::mark_sync_changes(inbox, &mut next, now);
        let previous: HashMap<_, _> = inbox.items.iter().map(|i| (i.id, i)).collect();
        batch.ids = next
            .items
            .iter()
            .filter(|item| previous.get(&item.id).copied() != Some(*item))
            .map(|i| i.id)
            .collect();
        batch.changed = batch.ids.len();
        *inbox = next;
    }
    Ok(batch)
}
