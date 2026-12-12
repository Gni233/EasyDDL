//! Local IDs, the actual native values observed at the preceding transaction,
//! and the last portable state are three distinct things. Comparing against
//! the native baseline avoids re-publishing a local projection as a new edit.
use crate::{
    identity::{action_id, assignment_id},
    model::*,
    settings::{self, Agenda, Capture, NativeRules},
    web,
    wire::{array, number, object, uuid},
};
use easyddl_course_links::assignment_match;
use easyddl_domain::Inbox;
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use uuid::Uuid;

pub(crate) type Locations = BTreeMap<Uuid, i64>;
pub(crate) type Transfers = BTreeMap<i64, i64>;
pub(crate) type Pairs = BTreeSet<(i64, i64)>;
pub(crate) type Projection = BTreeMap<i64, NativeItem>;
pub(crate) const KEY: &str = "sync.journal";

#[derive(Clone)]
pub(crate) struct NativeItem {
    pub item: Portable,
    pub assignment: Option<String>,
    pub action: Option<String>,
    pub original: bool,
}
#[derive(Clone)]
pub(crate) struct Link {
    pub id: Uuid,
    baseline: Portable,
    original: bool,
}
pub(crate) struct Journal {
    pub workspace: Uuid,
    pub device: Uuid,
    pub state: State,
    pub links: BTreeMap<i64, Link>,
    native: Option<NativeRules>,
    agenda: Agenda,
    pending: Option<(Uuid, Agenda)>,
}

pub(crate) struct Layout {
    pub locations: Locations,
    pub transfers: Transfers,
    pub changed: BTreeSet<Uuid>,
}
pub(crate) fn redirected(mut id: i64, transfers: &Transfers) -> i64 {
    for _ in 0..transfers.len() {
        let Some(&target) = transfers.get(&id) else {
            break;
        };
        if id == target {
            break;
        }
        id = target;
    }
    id
}
pub(crate) fn separation(inbox: &Inbox) -> Pairs {
    inbox
        .get("duplicate.separate")
        .lines()
        .filter_map(|s| {
            let (a, b) = s.split_once(':')?;
            let (a, b) = (a.parse::<i64>().ok()?, b.parse::<i64>().ok()?);
            (a > 0 && b > 0 && a != b).then_some((a.min(b), a.max(b)))
        })
        .collect()
}
pub(crate) fn transfers(inbox: &Inbox) -> Transfers {
    inbox
        .fields
        .iter()
        .filter_map(|(key, val)| {
            let a = key.strip_prefix("merged.")?.parse::<i64>().ok()?;
            let b = val.parse::<i64>().ok()?;
            (a > 0 && b > 0 && a != b).then_some((a, b))
        })
        .collect()
}

impl Layout {
    pub fn verify(&self, separated: &Pairs) -> Result<()> {
        if !self.transfers.is_empty()
            && separated
                .iter()
                .any(|&(a, b)| redirected(a, &self.transfers) == redirected(b, &self.transfers))
        {
            return Err("同步记录与本机的「分别保留」决定冲突。两条本机记录均已保留。".into());
        }
        Ok(())
    }
}

impl Journal {
    pub fn open(raw: &str, workspace: Uuid) -> Result<Self> {
        if raw.is_empty() {
            return Ok(Self {
                workspace,
                device: Uuid::new_v4(),
                state: State::default(),
                links: BTreeMap::new(),
                native: None,
                agenda: Agenda::default(),
                pending: None,
            });
        }
        let data =
            crate::wire::parse(raw.as_bytes()).map_err(|_| "本机同步记录已损坏，已有数据保留。")?;
        Self::read(&data, workspace)
    }
    pub fn read(data: &Value, workspace: Uuid) -> Result<Self> {
        if uuid(&data["workspace"])? != workspace {
            return Err("本机已绑定另一个同步工作区。".into());
        }
        let state = State::read(&data["state"])?;
        let mut links = BTreeMap::new();
        let mut ids = BTreeSet::new();
        let entries = array(&data["links"])?;
        check(entries.len() <= MAX_ITEMS)?;
        for v in entries {
            let link = array(v)?;
            check(matches!(link.len(), 3 | 4))?;
            let local = number(&link[0])?;
            let id = uuid(&link[1])?;
            let baseline = Portable::read_snapshot(&link[2])?;
            let original = match link.get(3) {
                Some(value) => value.as_bool().ok_or(INVALID)?,
                None => false,
            };
            if local <= 0
                || !ids.insert(id)
                || links
                    .insert(
                        local,
                        Link {
                            id,
                            baseline,
                            original,
                        },
                    )
                    .is_some()
            {
                return Err("本机同步标识重复。".into());
            }
        }
        // Every committed journal has exactly one local link per live logical
        // item. A partially overwritten link table must not be interpreted as
        // a user edit, deletion or re-import on the next observation.
        if ids.len()
            != state
                .rows
                .keys()
                .filter(|id| state.live(id).is_some())
                .count()
            || ids.iter().any(|id| state.live(id).is_none())
        {
            return Err("本机同步记录缺少对应事项。".into());
        }
        check(data.get("intake").is_some() == data.get("rules").is_some())?;
        let native = if let Some(v) = data.get("intake") {
            Some(NativeRules {
                intake: settings::intake(v)?,
                items: settings::items(&data["rules"])?,
                confirmed: settings::baseline(
                    data.get("nativeWebsites"),
                    MAX_SITES,
                    web::candidate,
                )?,
            })
        } else {
            None
        };
        let agenda = Agenda::read(
            data.get("nativeAgendaDefaults"),
            data.get("nativeSavedQueries"),
        )?;
        let pending = if let Some(v) = data.get("pendingAgendaDefaults") {
            object(&v["baseline"])?;
            Some((
                uuid(&v["receipt"])?,
                Agenda::read(v.get("baseline"), v.get("queries"))?,
            ))
        } else {
            None
        };
        Ok(Self {
            workspace,
            device: uuid(&data["device"])?,
            state,
            links,
            native,
            agenda,
            pending,
        })
    }
    pub fn write(&self) -> Result<Value> {
        let mut entries = Vec::with_capacity(self.links.len());
        for (local, link) in &self.links {
            let mut entry = vec![json!(local), json!(link.id), link.baseline.snapshot()];
            if link.original {
                entry.push(Value::Bool(true));
            }
            entries.push(Value::Array(entry));
        }
        let mut data = json!({"workspace":self.workspace,"device":self.device});
        data["state"] = self.state.write()?;
        data["links"] = Value::Array(entries);
        if let Some(native) = &self.native {
            data["intake"] = native.intake.clone();
            data["rules"] = native.items.clone();
            if !native.confirmed.is_empty() {
                data["nativeWebsites"] = json!(native.confirmed);
            }
        }
        if !self.agenda.defaults.is_empty() {
            data["nativeAgendaDefaults"] = json!(self.agenda.defaults);
        }
        if !self.agenda.queries.is_empty() {
            data["nativeSavedQueries"] = json!(self.agenda.queries);
        }
        if let Some((receipt, agenda)) = &self.pending {
            let mut v = json!({"receipt":receipt,"baseline":agenda.defaults});
            if !agenda.queries.is_empty() {
                v["queries"] = json!(agenda.queries);
            }
            data["pendingAgendaDefaults"] = v;
        }
        Ok(data)
    }
    pub fn layout(&self, state: &State) -> Layout {
        let mut locations: Locations = self
            .links
            .iter()
            .map(|(&local, link)| (link.id, local))
            .collect();
        let mut transfers = Transfers::new();
        let mut changed = BTreeSet::new();
        for (&local, link) in &self.links {
            if let Some(&to) = state.redirects.get(&link.id) {
                locations.remove(&link.id);
                let target = *locations.entry(to).or_insert(local);
                if target != local {
                    transfers.insert(local, target);
                }
                changed.insert(to);
            }
        }
        Layout {
            locations,
            transfers,
            changed,
        }
    }
    pub fn prepare(
        &mut self,
        mut current: Projection,
        transfers: &Transfers,
        settings: Capture,
        separated: &Pairs,
    ) -> Result<State> {
        let mut explicit = BTreeSet::new();
        for (a, b) in separated {
            let (Some(first), Some(other)) = (current.get(a), current.get(b)) else {
                continue;
            };
            let same_action = first.action.is_some() && first.action == other.action;
            let same_work = first
                .assignment
                .as_deref()
                .zip(other.assignment.as_deref())
                .is_some_and(|(a, b)| assignment_match(a, b) > 0);
            if same_action || same_work {
                explicit.extend([*a, *b]);
            }
        }
        for id in explicit {
            if let Some(row) = current.get_mut(&id) {
                row.action = None;
                row.assignment = None;
            }
        }
        self.observe(&current, transfers, settings)?;
        let mut aliases = Vec::new();
        for (local, native) in &current {
            if let Some(key) = native
                .action
                .as_deref()
                .filter(|_| native.assignment.is_none())
            {
                let link = self.links.get(local).ok_or(INVALID)?;
                aliases.push((link.id, action_id(self.workspace, key)));
            }
        }
        // Redirect only in the outgoing state. If the upload is interrupted,
        // no local rows have been prematurely removed or rebound.
        let mut outgoing = self.state.clone();
        outgoing.redirect(aliases)?;
        Ok(outgoing)
    }

    pub fn observe(
        &mut self,
        current: &Projection,
        transfers: &Transfers,
        settings: Capture,
    ) -> Result<()> {
        let mut changes = settings.changes(&self.state, self.native.as_ref(), &self.agenda);
        let mut retained = BTreeMap::new();
        let mut used = BTreeSet::new();
        let mut moved: BTreeMap<i64, Receipts> = BTreeMap::new();
        for (&local, link) in &self.links {
            if current.contains_key(&local) {
                retained.insert(local, link.clone());
                used.insert(link.id);
            }
        }
        for (&local, link) in &self.links {
            if current.contains_key(&local) {
                continue;
            }
            let target = redirected(local, transfers);
            if current.contains_key(&target) {
                if let Some(live) = self.state.live(&link.id) {
                    merge_receipts(moved.entry(target).or_default(), &live.receipts);
                }
                if let std::collections::btree_map::Entry::Vacant(entry) = retained.entry(target) {
                    entry.insert(link.clone());
                    used.insert(link.id);
                    continue;
                }
            }
            changes.removed.insert(link.id);
        }
        let official = self.state.official
            || self.state.legacy_submissions()
            || current.values().any(|n| verified(&n.item).is_some());
        let independent = official
            || self.state.independent
            || current
                .iter()
                .any(|(local, n)| n.needs_registers(retained.get(local)));
        self.state.migrate(independent, official)?;
        for (&local, native) in current {
            let actual = &native.item;
            let (id, mut next) = if let Some(old) = retained.get(&local) {
                let agreed = self
                    .state
                    .item(&old.id)
                    .ok_or("本机同步记录缺少对应事项。")?;
                let before = &old.baseline;
                let mut next = actual.clone();
                if actual.summary == before.summary {
                    next.summary = agreed.summary.clone();
                }
                if actual.effective() == before.effective() {
                    next.completion = agreed.effective();
                }
                if actual.reminder == before.reminder {
                    next.reminder = agreed.reminder;
                }
                if let Some(receipts) = moved.get(&local) {
                    merge_receipts(&mut next.receipts, receipts);
                }
                if independent {
                    next.source = native.source(old, &agreed);
                    if actual.manual.is_none()
                        || actual.manual == before.manual
                        || actual.manual == Some(Manual(None))
                            && before.manual.and_then(|m| m.0).is_none()
                    {
                        next.manual = agreed.manual;
                    }
                } else {
                    next.set_legacy(
                        if !native.original || actual.deadline() == before.deadline() {
                            agreed.deadline()
                        } else {
                            actual.deadline()
                        },
                    );
                    next.completion = next.completion.raw();
                }
                if official && next.summary.kind == "HOMEWORK" {
                    course_completion(&mut next, actual, Some(before), Some(&agreed));
                }
                (old.id, next)
            } else {
                let canonical = native
                    .assignment
                    .as_deref()
                    .map(|key| assignment_id(self.workspace, key))
                    .or_else(|| {
                        native
                            .action
                            .as_deref()
                            .map(|key| action_id(self.workspace, key))
                    });
                let id = canonical
                    .filter(|id| {
                        !used.contains(id)
                            && !changes.removed.contains(id)
                            && !self.state.deleted(id)
                    })
                    .unwrap_or_else(Uuid::new_v4);
                used.insert(id);
                let mut initial = actual.clone();
                if !independent {
                    initial.set_legacy(actual.deadline());
                } else if initial.manual == Some(Manual(None)) {
                    initial.manual = None;
                }
                if official && actual.summary.kind == "HOMEWORK" {
                    course_completion(&mut initial, actual, None, None);
                }
                (id, initial)
            };
            if !official {
                next.outcome = None;
                next.completion.basis = None;
            }
            changes.items.insert(id, next);
            retained.insert(
                local,
                Link {
                    id,
                    baseline: actual.clone(),
                    original: native.original,
                },
            );
        }
        self.state.edit(self.device, changes)?;
        self.links = retained;
        self.native = Some(settings.rules);
        self.agenda = settings.agenda;
        self.pending = None;
        Ok(())
    }

    pub fn applied(
        &mut self,
        merged: State,
        locations: &Locations,
        current: &Projection,
        settings: Capture,
    ) -> Result<()> {
        let mut links = BTreeMap::new();
        for id in merged.rows.keys().filter(|id| merged.live(id).is_some()) {
            let local = *locations.get(id).ok_or(INVALID)?;
            let observed = current.get(&local).ok_or("同步事项尚未写入本机。")?;
            if links
                .insert(
                    local,
                    Link {
                        id: *id,
                        baseline: observed.item.clone(),
                        original: observed.original,
                    },
                )
                .is_some()
            {
                return Err("两条同步事项指向同一条本机事项。".into());
            }
        }
        self.state = merged;
        self.links = links;
        self.native = Some(settings.rules);
        self.agenda = settings.agenda;
        self.pending = None;
        Ok(())
    }
}

impl NativeItem {
    fn needs_registers(&self, previous: Option<&Link>) -> bool {
        let before = previous.map(|l| &l.baseline);
        if let Some(m) = self.item.manual {
            if (m.0.is_some() || before.and_then(|p| p.manual).and_then(|m| m.0).is_some())
                && before.and_then(|p| p.manual) != Some(m)
            {
                return true;
            }
        }
        if !self.original {
            return false;
        }
        let source = self.item.source;
        let old = before.and_then(|p| p.source);
        if source == old {
            return false;
        }
        if let Some(d) = source {
            return d.empty() || self.item.manual.and_then(|m| m.0).is_some();
        }
        previous.is_some_and(|p| p.original) && old.is_some_and(|d| !d.empty())
    }
    fn source(&self, previous: &Link, agreed: &Portable) -> Option<Deadline> {
        if !self.original {
            return agreed.source;
        }
        let source = self.item.source;
        let before = previous.baseline.source;
        if source.is_some() && (source != before || agreed.source.is_none()) {
            return source;
        }
        if source.is_none() && previous.original && before.is_some_and(|d| !d.empty()) {
            return Some(Deadline::default());
        }
        agreed.source
    }
}
fn verified(p: &Portable) -> Option<Outcome> {
    p.outcome.filter(|o| o.verified)
}
fn course_completion(
    item: &mut Portable,
    native: &Portable,
    before: Option<&Portable>,
    agreed: Option<&Portable>,
) {
    let observed = verified(native);
    let known = agreed.and_then(|p| p.outcome);
    let outcome = if observed.map(Outcome::evidence) < known.map(Outcome::evidence) {
        known
    } else {
        observed
    };
    let actual = native.completion;
    let mut raw = agreed.map(|p| p.completion).unwrap_or_default();
    let rework = outcome
        .filter(|o| o.status == CourseStatus::Rework)
        .map(|o| o.checked);
    let transition = observed.is_some() && observed != before.and_then(verified);
    let explicit = rework.is_some() && rework == actual.basis;
    let changed = before.is_none_or(|p| {
        actual.raw() != p.completion.raw() || explicit && p.completion.basis != actual.basis
    });
    let after_rework = rework.is_some()
        && transition
        && observed == outcome
        && actual.status == Status::Done
        && actual.time > rework;
    if actual.status != Status::Submitted && (changed && (!transition || explicit) || after_rework)
    {
        raw = actual;
        raw.basis = if matches!(actual.status, Status::Open | Status::Done) {
            rework
        } else {
            None
        };
    }
    item.outcome = outcome;
    item.completion = raw;
}
