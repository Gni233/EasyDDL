//! Independent field clocks, including the legacy deadline and course migrations.
//! Alias rows remain on disk so an older device can still edit their fields.
use chrono::NaiveDate;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    cmp::Ordering,
    collections::{BTreeMap, BTreeSet},
};
use uuid::Uuid;

pub(crate) type Result<T> = std::result::Result<T, String>;
pub(crate) type Receipts = BTreeMap<String, i64>;
pub(crate) type Registers = BTreeMap<String, Field<Value>>;
pub(crate) type Values = BTreeMap<String, Value>;
pub(crate) type Labels = BTreeSet<(String, String)>;

pub(crate) const MAX_ITEMS: usize = 15_000;
pub(crate) const MAX_CLOCK: i64 = 9_000_000_000_000_000;
pub(crate) const MAX_QUERIES: usize = 4096;
pub(crate) const MAX_SITES: usize = 256;
pub(crate) const INVALID: &str = "同步数据不完整或格式无效，已有数据保留。";
pub(crate) const NEWER: &str = "同步数据由新版 EasyDDL 写入。请更新这台设备上的 EasyDDL。";
pub(crate) const MISMATCH: &str = "同步格式与数据不匹配。";
pub(crate) const KINDS: [&str; 5] = ["HOMEWORK", "EVENT", "REFERENCE", "OTHER", "SCHEDULE"];
pub(crate) const SOURCES: [&str; 6] = ["QQ", "WECHAT", "CHAOXING", "WEB", "IMPORT", "APP"];

pub(crate) fn check(condition: bool) -> Result<()> {
    if condition {
        Ok(())
    } else {
        Err(INVALID.into())
    }
}

pub(crate) fn merge_receipts(target: &mut Receipts, incoming: &Receipts) {
    for (name, time) in incoming {
        target
            .entry(name.clone())
            .and_modify(|v| *v = (*v).min(*time))
            .or_insert(*time);
    }
}

// UUID.compareTo in Java compares two *signed* longs. The usual UUID byte
// ordering chooses a different winner in half of all same-counter races.
pub(crate) fn java_key(id: Uuid) -> (i64, i64) {
    let (hi, lo) = id.as_u64_pair();
    (hi as i64, lo as i64)
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct Stamp {
    pub count: i64,
    pub device: Uuid,
}
impl Ord for Stamp {
    fn cmp(&self, other: &Self) -> Ordering {
        self.count
            .cmp(&other.count)
            .then_with(|| java_key(self.device).cmp(&java_key(other.device)))
    }
}
impl PartialOrd for Stamp {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}
const INITIAL_OPEN: Stamp = Stamp {
    count: 1,
    device: Uuid::from_u128(0x80000000_0000_0000_8000_000000000000),
};

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Field<T> {
    pub stamp: Stamp,
    pub value: T,
}
impl<T: Eq> Field<T> {
    fn new(stamp: Stamp, value: T) -> Self {
        Self { stamp, value }
    }
    fn pick(self, other: Self, evidence: Ordering) -> Result<Self> {
        if self.stamp == other.stamp && self.value != other.value {
            return Err("同一设备的同步版本冲突。".into());
        }
        Ok(if evidence.then(self.stamp.cmp(&other.stamp)).is_lt() {
            other
        } else {
            self
        })
    }
    fn merge(self, other: Self) -> Result<Self> {
        self.pick(other, Ordering::Equal)
    }
}
fn optional_merge<T: Eq>(a: Option<Field<T>>, b: Option<Field<T>>) -> Result<Option<Field<T>>> {
    match (a, b) {
        (Some(a), Some(b)) => Ok(Some(a.merge(b)?)),
        (a, b) => Ok(a.or(b)),
    }
}
fn value<T>(field: &Option<Field<T>>) -> Option<&T> {
    field.as_ref().map(|f| &f.value)
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct Summary {
    pub kind: String,
    pub title: String,
    pub collected: i64,
}
impl Summary {
    pub fn validate(&self) -> Result<()> {
        check(
            KINDS.contains(&self.kind.as_str())
                && !self.title.trim().is_empty()
                && self.title.encode_utf16().count() <= 500
                && self.collected > 0,
        )
    }
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) struct Deadline {
    pub time: Option<i64>,
    pub day: Option<NaiveDate>,
    pub approximate: bool,
    pub corrected: bool,
}
impl Deadline {
    pub fn empty(self) -> bool {
        self.time.is_none() && self.day.is_none()
    }
    pub fn validate(self) -> Result<()> {
        check(
            !self.time.is_some_and(|t| t <= 0 || self.day.is_some())
                && !(self.approximate && self.time.is_none())
                && !(self.corrected && (self.approximate || self.empty())),
        )
    }
}

/// A register with no date represents an explicit request to restore the source.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct Manual(pub Option<Deadline>);

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub(crate) enum Status {
    #[default]
    Open,
    Done,
    Submitted,
    Cancelled,
    SourceMissing,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) struct Completion {
    pub status: Status,
    pub time: Option<i64>,
    pub basis: Option<i64>,
}
impl Completion {
    pub fn validate(self) -> Result<()> {
        check(
            !self
                .time
                .is_some_and(|t| t <= 0 || self.status == Status::Open)
                && self.basis.is_none_or(|b| b > 0),
        )
    }
    pub fn raw(self) -> Self {
        Self {
            basis: None,
            ..self
        }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub(crate) enum CourseStatus {
    Submitted,
    Rework,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct Outcome {
    pub status: CourseStatus,
    pub checked: i64,
    pub verified: bool,
}
impl Outcome {
    pub fn evidence(self) -> (bool, i64) {
        (self.verified, self.checked)
    }
    pub fn validate(self) -> Result<()> {
        check(if self.verified {
            self.checked > 0
        } else {
            self.status == CourseStatus::Submitted && self.checked >= 0
        })
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct Portable {
    pub summary: Summary,
    pub source: Option<Deadline>,
    pub manual: Option<Manual>,
    pub completion: Completion,
    pub reminder: Option<i32>,
    pub receipts: Receipts,
    pub outcome: Option<Outcome>,
}
impl Portable {
    pub fn validate(&self) -> Result<()> {
        self.summary.validate()?;
        self.completion.validate()?;
        check(self.reminder.is_none_or(|m| (0..=10_080).contains(&m)))?;
        check(
            self.receipts
                .iter()
                .all(|(k, v)| SOURCES.contains(&k.as_str()) && *v > 0),
        )?;
        if let Some(d) = self.source {
            d.validate()?;
            check(!d.corrected)?;
        }
        if let Some(Manual(Some(d))) = self.manual {
            d.validate()?;
            check(d.corrected)?;
        }
        if let Some(outcome) = self.outcome {
            outcome.validate()?;
        }
        check(
            self.summary.kind == "HOMEWORK"
                || self.outcome.is_none() && self.completion.basis.is_none(),
        )
    }
    pub fn effective(&self) -> Completion {
        match self.outcome {
            Some(Outcome {
                status: CourseStatus::Submitted,
                checked,
                ..
            }) => Completion {
                status: Status::Submitted,
                time: (checked > 0).then_some(checked),
                basis: None,
            },
            Some(o) if self.completion.basis != Some(o.checked) => Completion::default(),
            _ => self.completion.raw(),
        }
    }
    pub fn deadline(&self) -> Deadline {
        self.manual
            .and_then(|m| m.0)
            .or(self.source)
            .unwrap_or_default()
    }
    pub fn needs_registers(&self) -> bool {
        self.source
            .is_some_and(|d| d.empty() || self.manual.is_some())
            || self.manual == Some(Manual(None))
    }
    pub fn set_legacy(&mut self, deadline: Deadline) {
        self.source = (!deadline.corrected && !deadline.empty()).then_some(deadline);
        self.manual = deadline.corrected.then_some(Manual(Some(deadline)));
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct Live {
    pub summary: Field<Summary>,
    pub source: Option<Field<Deadline>>,
    pub manual: Option<Field<Manual>>,
    pub completion: Field<Completion>,
    pub outcome: Option<Field<Outcome>>,
    pub reminder: Field<Option<i32>>,
    pub receipts: Receipts,
}
impl Live {
    pub fn validate_course(&self, official: bool) -> Result<()> {
        let homework = self.summary.value.kind == "HOMEWORK";
        let c = self.completion.value;
        let submitted = c.status == Status::Submitted;
        if official && homework && submitted {
            return Err(INVALID.into());
        }
        if self.outcome.is_none() && c.basis.is_none() {
            return Ok(());
        }
        check(
            homework
                && !submitted
                && c.basis.is_none_or(|b| {
                    b > 0
                        && matches!(c.status, Status::Open | Status::Done)
                        && value(&self.outcome).is_some_and(|o| o.verified && b <= o.checked)
                }),
        )
    }
    fn item(&self, independent: bool) -> Portable {
        let mut p = Portable {
            summary: self.summary.value.clone(),
            source: value(&self.source).copied(),
            manual: value(&self.manual).copied(),
            completion: self.completion.value,
            reminder: self.reminder.value,
            receipts: self.receipts.clone(),
            outcome: value(&self.outcome).copied(),
        };
        if !independent {
            p.set_legacy(p.source.unwrap_or_default())
        }
        p
    }
    fn legacy_action(&self) -> Self {
        let mut result = self.clone();
        let stamp = self.completion.stamp;
        if self.completion.value.status == Status::Open
            && self.summary.stamp == stamp
            && self.reminder.stamp == stamp
            && self.source.as_ref().is_none_or(|f| f.stamp == stamp)
            && self.manual.as_ref().is_none_or(|f| f.stamp == stamp)
        {
            result.completion.stamp = INITIAL_OPEN;
        }
        result
    }
    fn migrate_deadline(&mut self) {
        if let Some(source) = self.source.take() {
            if source.value.corrected {
                self.manual = Some(Field::new(source.stamp, Manual(Some(source.value))));
            } else if !source.value.empty() {
                self.source = Some(source);
            }
        }
    }
    fn legacy_submission(&self) -> bool {
        self.summary.value.kind == "HOMEWORK" && self.completion.value.status == Status::Submitted
    }
    fn migrate_course(&mut self) {
        if self.legacy_submission() {
            self.outcome = Some(Field::new(
                self.completion.stamp,
                Outcome {
                    status: CourseStatus::Submitted,
                    checked: self.completion.value.time.unwrap_or_default(),
                    verified: false,
                },
            ));
            self.completion = Field::new(INITIAL_OPEN, Completion::default());
        }
    }
    fn merge_completion(a: Field<Completion>, b: Field<Completion>) -> Result<Field<Completion>> {
        let evidence = a.value.basis.cmp(&b.value.basis);
        a.pick(b, evidence)
    }
    fn merge_course(
        a: Option<Field<Outcome>>,
        b: Option<Field<Outcome>>,
    ) -> Result<Option<Field<Outcome>>> {
        match (a, b) {
            (Some(a), Some(b)) => {
                let evidence = a.value.evidence().cmp(&b.value.evidence());
                Ok(Some(a.pick(b, evidence)?))
            }
            (a, b) => Ok(a.or(b)),
        }
    }
    fn merge(mut self, other: Self) -> Result<Self> {
        self.summary = self.summary.merge(other.summary)?;
        self.source = optional_merge(self.source, other.source)?;
        self.manual = optional_merge(self.manual, other.manual)?;
        self.completion = Self::merge_completion(self.completion, other.completion)?;
        self.outcome = Self::merge_course(self.outcome, other.outcome)?;
        self.reminder = self.reminder.merge(other.reminder)?;
        merge_receipts(&mut self.receipts, &other.receipts);
        self.validate_course(false)?;
        Ok(self)
    }
    fn new(p: Portable, stamp: Stamp, independent: bool) -> Self {
        let source = if independent {
            p.source
        } else {
            Some(p.deadline())
        };
        let completion_stamp =
            if p.completion.status == Status::Open && p.completion.basis.is_none() {
                INITIAL_OPEN
            } else {
                stamp
            };
        Self {
            summary: Field::new(stamp, p.summary),
            source: source.map(|v| Field::new(stamp, v)),
            manual: p
                .manual
                .filter(|_| independent)
                .map(|v| Field::new(stamp, v)),
            completion: Field::new(completion_stamp, p.completion),
            outcome: p.outcome.map(|v| Field::new(stamp, v)),
            reminder: Field::new(stamp, p.reminder),
            receipts: p.receipts,
        }
    }
    fn edit(&self, effective: &Self, p: Portable, stamp: Stamp, independent: bool) -> Result<Self> {
        let mut next = self.clone();
        let source = if independent {
            p.source
        } else {
            Some(p.deadline())
        };
        if effective.summary.value != p.summary {
            next.summary = Field::new(stamp, p.summary)
        }
        if let Some(date) = source {
            if value(&effective.source) != Some(&date) {
                next.source = Some(Field::new(stamp, date));
            }
        }
        if let Some(manual) = p.manual.filter(|_| independent) {
            if value(&effective.manual) != Some(&manual) {
                next.manual = Some(Field::new(stamp, manual));
            }
        }
        if effective.completion.value != p.completion {
            next.completion =
                Self::merge_completion(next.completion, Field::new(stamp, p.completion))?;
        }
        if let Some(o) = p.outcome {
            if value(&self.outcome) != Some(&o) {
                next.outcome = Self::merge_course(next.outcome, Some(Field::new(stamp, o)))?;
            }
        }
        if effective.reminder.value != p.reminder {
            next.reminder = Field::new(stamp, p.reminder)
        }
        merge_receipts(&mut next.receipts, &p.receipts);
        Ok(next)
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum Row {
    Deleted(Stamp),
    Live(Box<Live>),
}
impl Row {
    pub fn live(&self) -> Option<&Live> {
        match self {
            Self::Live(v) => Some(v),
            _ => None,
        }
    }
    fn merge(self, other: Self) -> Result<Self> {
        Ok(match (self, other) {
            (Self::Deleted(a), Self::Deleted(b)) => Self::Deleted(a.max(b)),
            (Self::Deleted(a), _) | (_, Self::Deleted(a)) => Self::Deleted(a),
            (Self::Live(a), Self::Live(b)) => Self::Live(Box::new(a.merge(*b)?)),
        })
    }
    fn action(&self) -> bool {
        self.live()
            .is_none_or(|v| action_kind(&v.summary.value.kind))
    }
}
pub(crate) fn action_kind(kind: &str) -> bool {
    matches!(kind, "EVENT" | "REFERENCE" | "SCHEDULE")
}

#[derive(Clone, Default, Debug, Eq, PartialEq)]
pub(crate) struct State {
    pub clock: i64,
    pub rows: BTreeMap<Uuid, Row>,
    pub redirects: BTreeMap<Uuid, Uuid>,
    // Only redirect targets have different effective fields. Keeping these
    // separately avoids duplicating an entire inbox in memory on every pass.
    resolved: BTreeMap<Uuid, Live>,
    pub intake: Option<Field<Value>>,
    pub rules: Option<Field<Value>>,
    pub defaults: Registers,
    pub queries: Registers,
    pub sites: Registers,
    pub labels: Labels,
    pub independent: bool,
    pub official: bool,
}

#[derive(Default)]
pub(crate) struct Changes {
    pub items: BTreeMap<Uuid, Portable>,
    pub removed: BTreeSet<Uuid>,
    pub rules: Option<(Value, Value)>,
    pub defaults: Values,
    pub queries: Values,
    pub sites: Values,
}

fn update(field: &mut Option<Field<Value>>, stamp: Stamp, new: Value) -> bool {
    if value(field) == Some(&new) {
        return false;
    }
    *field = Some(Field::new(stamp, new));
    true
}
fn update_map(fields: &mut Registers, stamp: Stamp, changes: Values) -> bool {
    let mut edited = false;
    for (key, new) in changes {
        if fields.get(&key).is_none_or(|f| f.value != new) {
            fields.insert(key, Field::new(stamp, new));
            edited = true;
        }
    }
    edited
}
fn merge_map(fields: &mut Registers, incoming: Registers) -> Result<()> {
    for (key, field) in incoming {
        let merged = if let Some(local) = fields.remove(&key) {
            local.merge(field)?
        } else {
            field
        };
        fields.insert(key, merged);
    }
    Ok(())
}

impl State {
    pub fn finish(&mut self) -> Result<()> {
        check(
            (0..=MAX_CLOCK).contains(&self.clock)
                && self.rows.len() <= MAX_ITEMS
                && self.queries.len() <= MAX_QUERIES
                && self.sites.len() <= MAX_SITES,
        )?;
        self.resolved.clear();
        for (&from, &to) in &self.redirects {
            let source = self.rows.get(&from).ok_or(INVALID)?;
            let target = self.rows.get(&to).ok_or(INVALID)?;
            check(
                from.get_version_num() == 4
                    && matches!(to.get_version_num(), 3 | 5)
                    && source.action()
                    && target.action(),
            )?;
            match (source, target) {
                (_, Row::Deleted(dead)) => {
                    let tombstone = if let Row::Deleted(old) = source {
                        (*dead).max(*old)
                    } else {
                        *dead
                    };
                    self.rows.insert(from, Row::Deleted(tombstone));
                }
                (Row::Live(src), Row::Live(dst)) => {
                    check(src.summary.value.kind == dst.summary.value.kind)?;
                    let current = self.resolved.remove(&to).unwrap_or_else(|| (**dst).clone());
                    self.resolved
                        .insert(to, current.merge(src.legacy_action())?);
                }
                _ => {}
            }
        }
        Ok(())
    }
    pub fn deleted(&self, id: &Uuid) -> bool {
        !self.redirects.contains_key(id) && matches!(self.rows.get(id), Some(Row::Deleted(_)))
    }
    pub fn live(&self, id: &Uuid) -> Option<&Live> {
        if self.redirects.contains_key(id) {
            return None;
        }
        self.resolved.get(id).or_else(|| self.rows.get(id)?.live())
    }
    pub fn item(&self, id: &Uuid) -> Option<Portable> {
        self.live(id).map(|row| row.item(self.independent))
    }
    pub fn active(&self) -> impl Iterator<Item = (Uuid, Portable)> + '_ {
        self.rows
            .keys()
            .filter_map(|id| Some((*id, self.item(id)?)))
    }
    pub fn legacy_submissions(&self) -> bool {
        !self.official
            && self
                .rows
                .values()
                .filter_map(Row::live)
                .any(Live::legacy_submission)
    }
    pub fn migrate(&mut self, independent: bool, official: bool) -> Result<()> {
        let dates = (independent || official) && !self.independent;
        let courses = official && !self.official;
        if !dates && !courses {
            return Ok(());
        }
        for row in self.rows.values_mut() {
            if let Row::Live(live) = row {
                if dates {
                    live.migrate_deadline();
                }
                if courses {
                    live.migrate_course();
                }
            }
        }
        self.independent |= dates;
        self.official |= courses;
        self.finish()
    }
    pub fn redirect(&mut self, requests: Vec<(Uuid, Uuid)>) -> Result<()> {
        let count = self.redirects.len();
        for (from, to) in requests {
            if self.redirects.contains_key(&from)
                || from.get_version_num() != 4
                || !matches!(to.get_version_num(), 3 | 5)
            {
                continue;
            }
            let Some(source) = self.live(&from) else {
                continue;
            };
            if !action_kind(&source.summary.value.kind) {
                continue;
            }
            match self.rows.get(&to) {
                Some(Row::Deleted(_)) => continue,
                Some(Row::Live(target))
                    if target.summary.value.kind != source.summary.value.kind =>
                {
                    continue
                }
                None if self.rows.len() >= MAX_ITEMS => continue,
                None => {
                    self.rows
                        .insert(to, Row::Live(Box::new(source.legacy_action())));
                }
                _ => {}
            }
            self.redirects.insert(from, to);
        }
        if self.redirects.len() != count {
            self.finish()?;
        }
        Ok(())
    }
    pub fn edit(&mut self, device: Uuid, changes: Changes) -> Result<()> {
        let independent = changes.items.values().any(Portable::needs_registers);
        let official = changes
            .items
            .values()
            .any(|p| p.outcome.is_some() || p.completion.basis.is_some());
        self.migrate(independent, official)?;
        let stamp = Stamp {
            count: self.clock + 1,
            device,
        };
        let mut edited = false;
        for (id, p) in changes.items {
            check(!changes.removed.contains(&id) && !self.redirects.contains_key(&id))?;
            p.validate()?;
            let next = match self.rows.get(&id) {
                None => Live::new(p, stamp, self.independent),
                Some(Row::Deleted(_)) => {
                    return Err("已删除的事项需要新的标识才能重新加入。".into())
                }
                Some(Row::Live(live)) => {
                    live.edit(self.live(&id).ok_or(INVALID)?, p, stamp, self.independent)?
                }
            };
            next.validate_course(self.official)?;
            if self.rows.get(&id).and_then(Row::live) != Some(&next) {
                self.rows.insert(id, Row::Live(Box::new(next)));
                edited = true;
            }
        }
        for id in changes.removed {
            if self.live(&id).is_some() {
                self.rows.insert(id, Row::Deleted(stamp));
                edited = true;
            }
        }
        if let Some((intake, items)) = changes.rules {
            edited |= update(&mut self.intake, stamp, intake);
            edited |= update(&mut self.rules, stamp, items);
        }
        edited |= update_map(&mut self.defaults, stamp, changes.defaults);
        edited |= update_map(&mut self.queries, stamp, changes.queries);
        edited |= update_map(&mut self.sites, stamp, changes.sites);
        if edited {
            self.clock = stamp.count;
            self.finish()?;
        }
        Ok(())
    }
    pub fn merge(mut self, mut other: Self) -> Result<Self> {
        let official = self.official
            || other.official
            || self.legacy_submissions()
            || other.legacy_submissions();
        let independent = self.independent || other.independent;
        self.migrate(independent, official)?;
        other.migrate(independent, official)?;
        self.clock = self.clock.max(other.clock);
        for (id, row) in other.rows {
            let merged = if let Some(local) = self.rows.remove(&id) {
                local.merge(row)?
            } else {
                row
            };
            self.rows.insert(id, merged);
        }
        for (from, to) in other.redirects {
            if self.redirects.insert(from, to).is_some_and(|old| old != to) {
                return Err("旧事项的归并证据不一致。".into());
            }
        }
        self.intake = optional_merge(self.intake, other.intake)?;
        self.rules = optional_merge(self.rules, other.rules)?;
        merge_map(&mut self.defaults, other.defaults)?;
        merge_map(&mut self.queries, other.queries)?;
        merge_map(&mut self.sites, other.sites)?;
        self.labels.extend(other.labels);
        self.finish()?;
        Ok(self)
    }
}
