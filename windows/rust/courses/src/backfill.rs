//! Attach a verified course row to a previously imported notice. Distinct
//! answers remain distinct. A partial run needs a fully inspected, exact class
//! and verified conversation or a direct link in the original evidence.
use crate::links::{
    self, assignment_course_target, assignment_key, assignment_match, full_assignment_identity,
    group_key, hash, matches_assignment, Provider,
};
use crate::scan::{ClassRead, Disposition, Keys, Row};
use crate::state::{cutoff, local_day};
use easyddl_actions as actions;
use easyddl_domain::{Evidence, Inbox, Input, Item};
use easyddl_ingest::{self as ingest, Proof};
use easyddl_rules::Rule;
use std::collections::{BTreeMap, BTreeSet};

pub(crate) type Groups = BTreeMap<String, String>;

#[derive(Default, Debug)]
pub(crate) struct ClassCoverage {
    exact: BTreeMap<String, Vec<Row>>,
    incomplete: Keys,
}
impl ClassCoverage {
    pub fn add(&mut self, read: Option<&ClassRead>, rows: Option<&[Row]>) {
        let Some(read) = read else {
            return;
        };
        let target = &read.target;
        if let Some(rows) = rows.filter(|_| read.exact && !read.conflicting) {
            if !self.incomplete.contains(target) {
                self.exact
                    .entry(target.clone())
                    .or_default()
                    .extend_from_slice(rows);
            }
        } else {
            self.incomplete.insert(target.clone());
            self.exact.remove(target);
        }
    }
    pub fn complete(&self, target: &str) -> bool {
        self.exact.contains_key(target)
    }
    pub fn rows(&self, target: &str) -> &[Row] {
        self.exact
            .get(target)
            .map(Vec::as_slice)
            .unwrap_or_default()
    }
    pub fn all(&self) -> Vec<Row> {
        self.exact.values().flatten().cloned().collect()
    }
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct Target {
    pub provider: Provider,
    pub course: String,
}

impl Target {
    fn from_address(value: &str) -> Option<Self> {
        Some(Self {
            provider: Provider::for_assignment(value)?,
            course: assignment_course_target(value)?,
        })
    }
}

#[derive(Debug)]
struct Local {
    id: i64,
    address: String,
    due: Option<i64>,
    proof: Proof,
    chats: Keys,
    verified: Keys,
    confirmed: Keys,
}
impl Local {
    fn linkless(&self, since: i64) -> bool {
        !self.proof.course
            && self.proof.updated >= since
            && !self.chats.is_empty()
            && assignment_key(&self.address).is_none()
    }
}

fn locals(inbox: &Inbox, groups: &Groups, since: i64) -> Vec<Local> {
    inbox
        .items
        .iter()
        .filter(|item| {
            !item.sample
                && item.kind == "HOMEWORK"
                && item.updated >= since
                && !ingest::notice_envelope(item)
        })
        .filter_map(|item| {
            let mut chats = Keys::new();
            let mut confirmed = Keys::new();
            for original in item.evidence.iter().filter(|entry| !entry.approximate) {
                let group = group_key(&original.channel, &original.origin);
                if group.is_empty() {
                    continue;
                }
                if original.time >= since
                    && ingest::receipts(&original.provenance, original.time).contains_key(&group)
                {
                    confirmed.insert(group.clone());
                }
                chats.insert(group);
            }
            if chats.is_empty() {
                return None;
            }
            Some(Local {
                id: item.id,
                address: item.link.clone(),
                due: item.due,
                proof: ingest::describe(item, inbox),
                chats,
                verified: ingest::verified_classes(item, groups, since),
                confirmed,
            })
        })
        .collect()
}

type Anchors = BTreeMap<String, BTreeMap<Target, Keys>>;

fn anchors(local: &[Local], since: i64, confirmed: bool) -> Anchors {
    let mut result = Anchors::new();
    for item in local {
        let groups = if confirmed {
            &item.confirmed
        } else {
            &item.chats
        };
        if !item.proof.course
            || item.proof.updated < since
            || groups.is_empty()
            || item.proof.links.len() != 1
        {
            continue;
        }
        let Some(key) = assignment_key(&item.address) else {
            continue;
        };
        if !full_assignment_identity(&key) || !matches_assignment(&key, &item.proof.links) {
            continue;
        }
        let Some(target) = Target::from_address(&item.address) else {
            continue;
        };
        let Some((_, ids)) = key.split_once('|') else {
            continue;
        };
        // Two official host aliases are still only one independent anchor.
        let identity = format!("{}|{ids}", target.provider.name());
        for group in groups {
            let set = result
                .entry(group.clone())
                .or_default()
                .entry(target.clone())
                .or_default();
            if !matches_assignment(&identity, set) {
                set.insert(identity.clone());
            }
        }
    }
    result
}

/// Err denotes conflicting class evidence, distinct from no evidence.
fn class_evidence(item: &Local, anchors: &Anchors, chats: &Keys) -> Result<Option<Target>, ()> {
    let mut scopes: BTreeSet<_> = item
        .verified
        .iter()
        .map(|s| Target {
            provider: Provider::Ucas,
            course: s.clone(),
        })
        .collect();
    for chat in chats {
        let Some(known) = anchors.get(chat) else {
            continue;
        };
        if known.len() > 1 {
            return Err(());
        }
        for (scope, assignments) in known {
            if assignments.len() >= 2 || !item.verified.is_empty() {
                scopes.insert(scope.clone());
            }
        }
    }
    if scopes.len() > 1 {
        Err(())
    } else {
        Ok(scopes.pop_first())
    }
}

fn review_target(item: &Local, all: &Anchors, verified: &Anchors) -> Option<Target> {
    let broad = class_evidence(item, all, &item.chats).ok()??;
    let confirmed = class_evidence(item, verified, &item.confirmed).ok()??;
    (broad == confirmed).then_some(confirmed)
}

pub fn review_targets(inbox: &Inbox, groups: &Groups, now: i64) -> BTreeMap<i64, Target> {
    let since = cutoff(now);
    let local = locals(inbox, groups, since);
    let broad = anchors(&local, since, false);
    let verified = anchors(&local, since, true);
    local
        .iter()
        .filter(|item| {
            item.linkless(since)
                && item.proof.links.is_empty()
                && ingest::identifies_work(&item.proof)
        })
        .filter_map(|item| review_target(item, &broad, &verified).map(|target| (item.id, target)))
        .collect()
}

pub(crate) fn notice_key(item: &Item, target: &Target, scope: &str, patterns: &str) -> String {
    let mut evidence = item
        .evidence
        .iter()
        .map(|s| format!("{}\t{}", s.key, s.provenance))
        .collect::<Vec<_>>();
    evidence.sort_unstable();
    let due = item.due.map_or_else(|| "null".into(), |v| v.to_string());
    hash(&format!(
        "{}\n{}\n{}\n{}\n{}\n{due}\n{patterns}\n{scope}\n{}",
        target.provider.name(),
        target.course,
        item.id,
        item.updated,
        item.title,
        evidence.join("\n")
    ))
}

pub(crate) fn notice_keys(
    inbox: &Inbox,
    target: &Target,
    groups: &Groups,
    scope: &str,
    now: i64,
) -> BTreeMap<i64, String> {
    let targets = review_targets(inbox, groups, now);
    let patterns = ingest::patterns::fingerprint(inbox);
    inbox
        .items
        .iter()
        .filter(|item| targets.get(&item.id) == Some(target) && actions::visible(item))
        .map(|item| (item.id, notice_key(item, target, scope, &patterns)))
        .collect()
}

fn original(row: &Row) -> Evidence {
    Evidence {
        channel: "CHAOXING".into(),
        origin: row.course.clone(),
        body: row.body(),
        time: row.observed_at,
        link: row.address.clone(),
        key: row.fingerprint(),
        ..Evidence::default()
    }
}

struct Candidate<'a> {
    row: &'a Row,
    proof: Proof,
    scope: Target,
    due: Option<i64>,
}
fn candidate(row: &Row, since: i64) -> Option<Candidate<'_>> {
    let scope = Target::from_address(&row.address)?;
    if !full_assignment_identity(&row.key) {
        return None;
    }
    let due = row.due();
    if due.is_some_and(|time| time < since) {
        return None;
    }
    let item = Item {
        kind: "HOMEWORK".into(),
        identity: format!("live:chaoxing:work:{}", row.address),
        title: row.title.clone(),
        link: row.address.clone(),
        updated: row.observed_at,
        evidence: vec![original(row)],
        ..Item::default()
    };
    let proof = ingest::describe(&item, &Inbox::default());
    Some(Candidate {
        row,
        proof,
        scope,
        due,
    })
}

#[derive(Default)]
struct Matches<'a> {
    bindings: BTreeMap<i64, &'a Row>,
    unconfirmed: BTreeSet<i64>,
}

fn inspect<'a>(
    local: &[Local],
    rows: &'a [Row],
    since: i64,
    complete: bool,
    exact: &BTreeSet<&Row>,
) -> Matches<'a> {
    let mut result = Matches::default();
    if !local.iter().any(|item| item.linkless(since)) {
        return result;
    }
    let broad = anchors(local, since, false);
    let verified = anchors(local, since, true);
    let candidates: Vec<_> = rows
        .iter()
        .filter_map(|row| candidate(row, since))
        .collect();
    for item in local.iter().filter(|item| item.linkless(since)) {
        let Ok(mut scope) = class_evidence(item, &broad, &item.chats) else {
            continue;
        };
        if !complete || !item.confirmed.is_empty() {
            let Ok(confirmed) = class_evidence(item, &verified, &item.confirmed) else {
                continue;
            };
            if confirmed.is_some() && scope.is_some() && confirmed != scope {
                continue;
            }
            scope = confirmed;
        }
        let mut found: Option<&Candidate<'_>> = None;
        let mut disagreement = false;
        for current in &candidates {
            let same_day = item.due.zip(current.due).is_some_and(|(left, right)| {
                local_day(left).is_some_and(|l| Some(l) == local_day(right))
            });
            let agrees = item.due.is_none() || current.due.is_none() || same_day;
            let direct = item.proof.links.len() == 1
                && matches_assignment(&current.row.key, &item.proof.links);
            let text = agrees
                && item.proof.links.is_empty()
                && match &scope {
                    Some(class) => {
                        class == &current.scope && ingest::same_work(&item.proof, &current.proof)
                    }
                    None => {
                        complete && same_day && ingest::score(&item.proof, &current.proof) >= 45
                    }
                };
            if !direct && !text {
                continue;
            }
            if let Some(prior) = found {
                if assignment_match(&current.row.key, &prior.row.key) == 0 {
                    found = None;
                    break;
                }
                disagreement |= prior.row.disposition() != current.row.disposition()
                    || prior.due.is_some() && current.due.is_some() && prior.due != current.due;
            }
            if found.is_none() || current.due.is_some() {
                found = Some(current);
            }
        }
        let Some(found) = found else {
            continue;
        };
        let identity_only = found.row.identity_only()
            && exact.contains(&found.row)
            && (review_target(item, &broad, &verified).as_ref() == Some(&found.scope)
                || item.proof.links.len() == 1
                    && item
                        .proof
                        .links
                        .iter()
                        .any(|key| assignment_match(&found.row.key, key) == 2));
        if !disagreement && (found.row.can_bind() || identity_only) {
            result.bindings.insert(item.id, found.row);
        } else {
            result.unconfirmed.insert(item.id);
        }
    }
    result
}

fn attach(item: &mut Item, row: &Row) {
    let evidence = original(row);
    if !item.evidence.iter().any(|e| e.key == evidence.key) {
        item.evidence.push(evidence);
    }
    if !item.identity.starts_with("live:sync:") && !ingest::official(item) {
        item.identity = format!("live:chaoxing:work:{}", row.address);
    }
    if assignment_key(&item.link).is_none() {
        item.link.clone_from(&row.address);
    }
    if item.due.is_none() && !easyddl_dates::awaiting_deadline(item) {
        item.due = row.due().filter(|t| {
            easyddl_dates::stored_day(item).is_none_or(|day| local_day(*t) == Some(day))
        });
    }
    // Submission state is applied only after the durable receipt cache is
    // checked, including historical reopen events and conflicting answers.
}

fn restore(inbox: &mut Inbox, rows: &[Row], since: i64, changed: &mut BTreeSet<i64>) {
    let Some(workspace) = easyddl_syncstate::saved_workspace(inbox) else {
        return;
    };
    let mut found: BTreeMap<String, &Row> = BTreeMap::new();
    let mut conflicting = Keys::new();
    for row in rows {
        if !full_assignment_identity(&row.key) {
            continue;
        }
        let Some(id) = easyddl_syncstate::restored_assignment(&workspace, &row.key) else {
            continue;
        };
        if let Some(prior) = found.get(&id) {
            if prior.status != row.status
                || prior.course != row.course
                || prior.title != row.title
                || prior.deadline != row.deadline
            {
                conflicting.insert(id);
            }
        } else {
            found.insert(id, row);
        }
    }
    let rule = Rule::from_inbox(inbox);
    for item in &mut inbox.items {
        if !item.identity.starts_with("live:sync:")
            || item.sample
            || item.kind != "HOMEWORK"
            || item.updated < since
            || !item.link.is_empty()
            || conflicting.contains(&item.identity)
        {
            continue;
        }
        let Some(row) = found.get(&item.identity) else {
            continue;
        };
        let Some(provider) = Provider::for_assignment(&row.address) else {
            continue;
        };
        if !matches!(
            row.disposition(),
            Disposition::Submitted | Disposition::Closed
        ) || !rule.course_homework(provider.name())
            || !rule.accepts("CHAOXING", "HOMEWORK", &row.course, &row.body(), "")
        {
            continue;
        }
        attach(item, row);
        changed.insert(item.id);
    }
}

fn formal(item: &Item) -> bool {
    if item.sample
        || item.kind != "HOMEWORK"
        || !ingest::official(item)
        || !Provider::Ucas.accepts(&item.link)
    {
        return false;
    }
    let Some(key) = assignment_key(&item.link) else {
        return false;
    };
    item.evidence.iter().any(|e| {
        e.channel == "CHAOXING"
            && !e.approximate
            && assignment_key(&e.link).is_some_and(|k| assignment_match(&key, &k) == 2)
    })
}

struct Transfer {
    from: i64,
    to: i64,
    original: Evidence,
}

fn misplaced(inbox: &Inbox, groups: &Groups, exact_rows: &[Row], since: i64) -> Vec<Transfer> {
    if groups.is_empty() || exact_rows.is_empty() {
        return Vec::new();
    }
    let owners: Vec<_> = inbox.items.iter().filter(|item| formal(item)).collect();
    let mut detached = Vec::new();
    let mut notices = BTreeMap::new();
    for owner in &owners {
        let Some(owner_class) =
            assignment_course_target(&owner.link).filter(|target| links::exact_class(target))
        else {
            continue;
        };
        for source in &owner.evidence {
            if source.approximate
                || source.time < since
                || !matches!(source.channel.as_str(), "QQ" | "WECHAT")
                || ingest::patterns::question(&source.body)
                || ingest::signatures(&source.body).len() > 1
            {
                continue;
            }
            let group = group_key(&source.channel, &source.origin);
            let Some(target) = groups
                .get(&group)
                .filter(|s| links::exact_class(s) && **s != owner_class)
            else {
                continue;
            };
            let receipts = ingest::receipts(&source.provenance, source.time);
            if !receipts.contains_key(&group)
                || receipts
                    .keys()
                    .filter_map(|key| groups.get(key))
                    .any(|other| other != target)
            {
                continue;
            }
            let input = Input {
                kind: "HOMEWORK".into(),
                evidence: source.clone(),
                ..Input::default()
            };
            let Some(parsed) = ingest::candidate(&input) else {
                continue;
            };
            let item = Item {
                kind: "HOMEWORK".into(),
                title: parsed.title,
                link: source.link.clone(),
                updated: source.time,
                evidence: vec![source.clone()],
                ..Item::default()
            };
            let proof = ingest::describe(&item, &Inbox::default());
            if !proof.links.is_empty() || !ingest::identifies_work(&proof) {
                continue;
            }
            let id = detached.len() as i64;
            notices.insert(id, (owner.id, source));
            detached.push(Local {
                id,
                address: String::new(),
                due: parsed.due,
                proof,
                chats: Keys::from([group]),
                verified: Keys::from([target.clone()]),
                confirmed: Keys::new(),
            });
        }
    }
    let exact = exact_rows.iter().collect();
    let mut moves = Vec::new();
    for (id, row) in inspect(&detached, exact_rows, since, false, &exact).bindings {
        let Some(&(from, original)) = notices.get(&id) else {
            continue;
        };
        let mut matches = owners.iter().filter_map(|item| {
            let score = assignment_match(&row.key, &assignment_key(&item.link)?);
            (score > 0).then_some((item.id, score))
        });
        let Some((to, 2)) = matches.next() else {
            continue;
        };
        if from == to || matches.next().is_some() || ingest::kept_apart(inbox, from, to) {
            continue;
        }
        moves.push(Transfer {
            from,
            to,
            original: original.clone(),
        });
    }
    moves
}

fn move_originals(inbox: &mut Inbox, moves: Vec<Transfer>, changed: &mut BTreeSet<i64>) {
    if moves.is_empty() {
        return;
    }
    let mut before = BTreeMap::new();
    for Transfer { from, to, original } in moves {
        let Some(destination) = inbox.item(to) else {
            continue;
        };
        before.entry(to).or_insert_with(|| destination.clone());
        let Some(owner) = inbox.item_mut(from) else {
            continue;
        };
        let Some(index) = owner.evidence.iter().position(|e| *e == original) else {
            continue;
        };
        before.entry(from).or_insert_with(|| owner.clone());
        owner.evidence.remove(index);
        let key = original.key.clone();
        if let Some(destination) = inbox.item_mut(to) {
            if let Some(known) = destination.evidence.iter_mut().find(|e| e.key == key) {
                let mut seen = ingest::receipts(&known.provenance, known.time);
                for (id, at) in ingest::receipts(&original.provenance, original.time) {
                    seen.entry(id).or_insert(at);
                }
                known.provenance = seen
                    .iter()
                    .map(|(id, at)| format!("{id}:{at}"))
                    .collect::<Vec<_>>()
                    .join("\n");
            } else {
                destination.evidence.push(original);
            }
            destination.evidence.sort_by_key(|e| e.time);
        }
        let aliases: Vec<_> = inbox
            .fields
            .iter()
            .filter(|(_, value)| value.parse::<i64>() == Ok(from))
            .filter_map(|(name, _)| name.strip_prefix("merged.")?.parse::<i64>().ok())
            .collect();
        for owner in std::iter::once(from).chain(aliases) {
            inbox.set(&format!("movedOriginal.{owner}.{key}"), to);
        }
        changed.insert(to);
    }
    let resolver = easyddl_dates::DeadlineResolver::from_inbox(inbox);
    for (id, prior) in before {
        if let Some(item) = inbox.item_mut(id) {
            easyddl_dates::recheck_moved_deadline(&prior, item, &resolver);
        }
    }
}

#[derive(Default, Debug)]
pub struct Change {
    pub ids: BTreeSet<i64>,
    pub unconfirmed: BTreeSet<i64>,
}

pub(crate) fn bind(
    inbox: &mut Inbox,
    rows: &[Row],
    groups: &Groups,
    complete: bool,
    exact_rows: &[Row],
    focused: Option<&BTreeSet<i64>>,
    now: i64,
) -> Change {
    let since = cutoff(now);
    let mut change = Change::default();
    let moves = if focused.is_none() {
        misplaced(inbox, groups, exact_rows, since)
    } else {
        Vec::new()
    };
    if focused.is_none() {
        restore(inbox, rows, since, &mut change.ids);
    }
    let exact = exact_rows.iter().collect();
    let matches = inspect(&locals(inbox, groups, since), rows, since, complete, &exact);
    change.unconfirmed = matches.unconfirmed;
    let mut transfers = BTreeMap::new();
    for (id, row) in matches.bindings {
        if focused.is_some_and(|set| !set.contains(&id)) {
            continue;
        }
        let Some(notice) = inbox.item(id).cloned() else {
            continue;
        };
        let mut anchors = inbox
            .items
            .iter()
            .filter(|item| {
                item.id != id
                    && !item.sample
                    && item.kind == "HOMEWORK"
                    && assignment_key(&item.link)
                        .is_some_and(|key| assignment_match(&row.key, &key) > 0)
            })
            .map(|i| i.id);
        let anchor = anchors.next().unwrap_or(id);
        if anchors.next().is_some() || anchor != id && ingest::kept_apart(inbox, id, anchor) {
            continue;
        }
        if let Some(destination) = inbox.item_mut(anchor) {
            if anchor != id {
                ingest::combine(destination, &notice);
                transfers.insert(id, anchor);
            }
            attach(destination, row);
            change.ids.insert(anchor);
        }
    }
    if !transfers.is_empty() {
        inbox.items.retain(|item| !transfers.contains_key(&item.id));
        ingest::transfer(inbox, &transfers);
    }
    move_originals(inbox, moves, &mut change.ids);
    change
}
