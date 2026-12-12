//! Canonical provider receipts. All writes are batched and acknowledged with
//! the enclosing inbox commit. A late response cannot replace newer proof.
use super::links::{
    ambiguous_assignment, assignment_key, assignment_match, full_assignment_identity,
    issued_answer_of, unambiguous_variant, Provider,
};
use super::scan::{disposition, Disposition, Keys, Row, Scan};
use super::state::{cutoff, target, Plan};
use easyddl_actions::{
    apply_course_receipt, last_course_reopen, last_course_submission, CourseReceipt,
};
use easyddl_domain::{Fields, Inbox};
use easyddl_store::{read_properties, write_properties};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

const UNCONFIRMED: &str = "unconfirmed:";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Status {
    Submitted,
    Pending,
    Makeup,
    Retry,
    Closed,
}

impl Status {
    pub fn label(self) -> &'static str {
        match self {
            Self::Submitted => "已提交",
            Self::Pending => "待提交",
            Self::Makeup => "可补交",
            Self::Retry => "待重做",
            Self::Closed => "已截止",
        }
    }
    pub fn name(self) -> &'static str {
        match self {
            Self::Submitted => "SUBMITTED",
            Self::Pending => "PENDING",
            Self::Makeup => "MAKEUP",
            Self::Retry => "RETRY",
            Self::Closed => "CLOSED",
        }
    }
    fn parse(value: &str) -> Option<Self> {
        match value {
            "SUBMITTED" => Some(Self::Submitted),
            "PENDING" => Some(Self::Pending),
            "MAKEUP" => Some(Self::Makeup),
            "RETRY" => Some(Self::Retry),
            "CLOSED" => Some(Self::Closed),
            _ => None,
        }
    }
    pub(crate) fn strict(label: &str) -> Option<Self> {
        match label {
            "已提交" => Some(Self::Submitted),
            "待提交" => Some(Self::Pending),
            "可补交" => Some(Self::Makeup),
            "待重做" => Some(Self::Retry),
            "已截止" => Some(Self::Closed),
            _ => None,
        }
    }
    pub(crate) fn open(label: &str) -> Option<Self> {
        if disposition(label) != Disposition::Open {
            return None;
        }
        Some(match label {
            "待重做" => Self::Retry,
            "可补交" | "补交" => Self::Makeup,
            _ => Self::Pending,
        })
    }
    fn from_row(row: &Row) -> Option<Self> {
        match row.disposition() {
            Disposition::Open => Self::open(&row.status),
            Disposition::Submitted => Some(Self::Submitted),
            Disposition::Closed => Some(Self::Closed),
            Disposition::Unknown => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Receipt {
    pub status: Status,
    pub checked_at: i64,
}
impl Receipt {
    pub fn reopens(self) -> bool {
        matches!(self.status, Status::Makeup | Status::Retry)
    }
    pub(crate) fn recently_open(self, sent_at: i64) -> bool {
        self.checked_at <= sent_at
            && sent_at.saturating_sub(self.checked_at) <= 300_000
            && (self.status == Status::Pending || self.reopens())
    }
}

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct Verification {
    pub receipt: Option<Receipt>,
    pub unconfirmed_at: i64,
}

fn path(root: &Path, provider: Provider) -> PathBuf {
    root.join(format!(
        "course-checks-{}.properties",
        provider.name().to_ascii_lowercase()
    ))
}

pub(crate) fn plausible(key: &str) -> bool {
    // The list identity, without document paths, tokens, cookies or signatures.
    if key.len() > 1024 {
        return false;
    }
    let Some((host, query)) = key.split_once('|') else {
        return false;
    };
    if !(matches!(
        host,
        "mooc.ucas.edu.cn" | "mooc.mooc.ucas.edu.cn" | "chaoxing.com"
    ) || host.ends_with(".chaoxing.com"))
    {
        return false;
    }
    query.split('&').all(|id| {
        id.split_once('=').is_some_and(|(name, value)| {
            matches!(
                name,
                "courseid"
                    | "classid"
                    | "clazzid"
                    | "workid"
                    | "homeworkid"
                    | "workrelationid"
                    | "answerid"
                    | "workanswerid"
            ) && crate::links::valid_id(value)
        })
    })
}

#[derive(Clone, Debug)]
pub(crate) struct Checks {
    provider: Provider,
    receipts: BTreeMap<String, Receipt>,
    unconfirmed: BTreeMap<String, i64>,
    dirty: bool,
}

impl Checks {
    pub fn read(root: &Path, provider: Provider, now: i64) -> Result<Self, String> {
        let data = read_properties(&path(root, provider)).map_err(|_| "课程回执暂时无法读取。")?;
        let mut saved = Self {
            provider,
            receipts: BTreeMap::new(),
            unconfirmed: BTreeMap::new(),
            dirty: false,
        };
        let since = cutoff(now);
        let recent = |at: i64| at > 0 && at >= since && at <= now;
        for (key, value) in data {
            if let Some(key) = key.strip_prefix(UNCONFIRMED) {
                if plausible(key) && full_assignment_identity(key) {
                    if let Some(at) = value.parse().ok().filter(|at| recent(*at)) {
                        saved.unconfirmed.insert(key.into(), at);
                    }
                }
            } else if plausible(&key) {
                let Some((status, at)) = value.split_once('\t') else {
                    continue;
                };
                if let (Some(status), Some(checked_at)) = (
                    Status::parse(status),
                    at.parse().ok().filter(|at| recent(*at)),
                ) {
                    saved.receipts.insert(key, Receipt { status, checked_at });
                }
            }
        }
        Ok(saved)
    }

    pub fn save(self, root: &Path) -> Result<(), String> {
        if !self.dirty {
            return Ok(());
        }
        let mut data = Fields::new();
        for (key, receipt) in self.receipts {
            data.insert(
                key,
                format!("{}\t{}", receipt.status.name(), receipt.checked_at),
            );
        }
        for (key, at) in self.unconfirmed {
            data.insert(format!("{UNCONFIRMED}{key}"), at.to_string());
        }
        write_properties(&path(root, self.provider), &data)
            .map_err(|_| "课程回执暂时无法保存。".into())
    }
    pub fn dirty(&self) -> bool {
        self.dirty
    }
    pub fn exact(&self, key: &str) -> Option<Receipt> {
        self.receipts.get(key).copied().filter(|r| {
            self.unconfirmed
                .get(key)
                .is_none_or(|at| *at <= r.checked_at)
        })
    }

    pub fn detail(&self, key: &str) -> Verification {
        let known = self.receipts.keys().cloned().collect();
        if ambiguous_assignment(key, &known, None) {
            return Verification::default();
        }
        let mut receipt = self.receipts.get(key).copied();
        if receipt.is_none() {
            for (saved, observed) in &self.receipts {
                if !unambiguous_variant(key, saved, &known) {
                    continue;
                }
                if receipt.is_some_and(|old| old.status != observed.status) {
                    return Verification::default();
                }
                if receipt.is_none_or(|old| old.checked_at < observed.checked_at) {
                    receipt = Some(*observed);
                }
            }
        }
        let unconfirmed_at = self
            .unconfirmed
            .get(key)
            .copied()
            .filter(|at| receipt.is_none_or(|r| *at > r.checked_at))
            .unwrap_or_default();
        Verification {
            receipt,
            unconfirmed_at,
        }
    }

    pub fn record(&mut self, key: &str, receipt: Receipt, now: i64) -> bool {
        if !plausible(key)
            || receipt.checked_at > now
            || receipt.checked_at < cutoff(now)
            || receipt.checked_at <= 0
        {
            return false;
        }
        let mut known: Keys = self.receipts.keys().cloned().collect();
        known.insert(key.to_string());
        if ambiguous_assignment(key, &known, None) {
            return false;
        }
        let mut aliases = Vec::new();
        for (saved, old) in &self.receipts {
            if !unambiguous_variant(key, saved, &known) {
                continue;
            }
            if old.checked_at > receipt.checked_at
                || old.checked_at == receipt.checked_at && old.status != receipt.status
            {
                return false;
            }
            if *old != receipt {
                aliases.push(saved.clone());
            }
        }
        for alias in aliases {
            self.receipts.insert(alias, receipt);
            self.dirty = true;
        }
        if self.receipts.insert(key.to_owned(), receipt) != Some(receipt) {
            self.dirty = true;
        }
        true
    }
    pub fn record_unconfirmed(&mut self, key: &str, at: i64, now: i64) -> bool {
        if !plausible(key)
            || !full_assignment_identity(key)
            || at > now
            || at < cutoff(now)
            || at <= 0
            || self.unconfirmed.get(key).is_some_and(|old| *old >= at)
        {
            return false;
        }
        self.unconfirmed.insert(key.to_string(), at);
        self.dirty = true;
        true
    }
    /// Return None when the proof was rejected, Some(changed) otherwise.
    pub fn apply(
        &mut self,
        inbox: &mut Inbox,
        id: i64,
        receipt: Receipt,
        now: i64,
    ) -> Result<Option<bool>, String> {
        let Some(item) = inbox.item(id).filter(|i| {
            !i.sample
                && i.kind == "HOMEWORK"
                && self.provider.accepts(&i.link)
                && !easyddl_actions::source_closed(i)
        }) else {
            return Ok(None);
        };
        let Some(key) = assignment_key(&item.link) else {
            return Ok(None);
        };
        let prior = self
            .detail(&key)
            .receipt
            .filter(|r| r.status == Status::Submitted)
            .map(|r| r.checked_at);
        let reopened = last_course_reopen(item);
        let submitted_at = last_course_submission(item).max(prior.unwrap_or(0));
        let submitted_at = if submitted_at <= reopened {
            item.completed_at.unwrap_or(0).max(submitted_at)
        } else {
            submitted_at
        };
        if receipt.reopens()
            && (!full_assignment_identity(&key)
                || item.submitted && receipt.checked_at <= submitted_at.max(reopened))
            || !item.submitted
                && receipt.status == Status::Submitted
                && receipt.checked_at <= reopened
            || !self.record(&key, receipt, now)
        {
            return Ok(None);
        }
        let proof = CourseReceipt::new(receipt.status.name(), receipt.checked_at, prior);
        apply_course_receipt(inbox, id, &proof, now).map(Some)
    }

    /// Apply only keys already present in the latest inbox. A fresh platform
    /// assignment outside a configured import is never created by a review.
    pub fn reconcile(
        &mut self,
        inbox: &mut Inbox,
        scan: &Scan,
        plan: &Plan,
        now: i64,
    ) -> Result<bool, String> {
        let mut changed = false;
        let since = cutoff(now);
        let rows = if !scan.partial && scan.covered {
            scan.backfill.as_deref().unwrap_or_default()
        } else {
            &[]
        };
        if rows.is_empty() && scan.completed.is_empty() {
            return Ok(false);
        }
        let review = scan.status_only || !plan.reviewed.is_empty();
        let items: Vec<_> = inbox
            .items
            .iter()
            .filter(|i| {
                if i.sample || i.kind != "HOMEWORK" || !plan.provider.accepts(&i.link) {
                    return false;
                }
                !review
                    || target(i, plan.provider, since).is_some_and(|class| {
                        plan.tracked
                            .iter()
                            .any(|t| crate::links::matches_class(t, &class))
                    })
            })
            .filter_map(|item| {
                assignment_key(&item.link)
                    .map(|key| (item.id, key, item.submitted, last_course_reopen(item)))
            })
            .collect();
        let known: Keys = rows
            .iter()
            .map(|r| r.key.clone())
            .chain(items.iter().map(|(_, k, _, _)| k.clone()))
            .chain(self.receipts.keys().cloned())
            .collect();
        for (id, key, submitted, reopened) in items {
            if ambiguous_assignment(&key, &known, None) {
                continue;
            }
            let mut proof = row_receipt_known(plan.provider, &key, rows, &known);
            if let Some(open) = proof.filter(|proof| proof.reopens()) {
                proof = exact_reopen(plan.provider, &key, rows, open);
                if scan.completed.reported(&key, &scan.reported_completed) {
                    proof = None;
                }
            }
            if !submitted
                && scan.completed.matches(&key)
                && proof.is_none()
                && reopened == 0
                && !rows.iter().any(|row| assignment_match(&key, &row.key) > 0)
            {
                proof = Some(Receipt {
                    status: Status::Submitted,
                    checked_at: now,
                });
            }
            if let Some(receipt) = proof {
                if receipt.status == Status::Submitted
                    && !submitted
                    && !scan.completed.matches(&key)
                {
                    continue;
                }
                if receipt.status != Status::Submitted
                    && !receipt.reopens()
                    && inbox
                        .item(id)
                        .and_then(|i| target(i, plan.provider, since))
                        .is_none()
                {
                    continue;
                }
                changed |= self.apply(inbox, id, receipt, now)?.unwrap_or(false);
            }
        }
        Ok(changed)
    }

    pub fn record_rows(
        &mut self,
        inbox: &mut Inbox,
        rows: &[Row],
        now: i64,
    ) -> Result<bool, String> {
        if rows.is_empty() {
            return Ok(false);
        }
        let since = cutoff(now);
        let items: Vec<_> = inbox
            .items
            .iter()
            .filter(|item| target(item, self.provider, since).is_some())
            .filter_map(|item| assignment_key(&item.link).map(|key| (item.id, key)))
            .collect();
        let known: Keys = self
            .receipts
            .keys()
            .chain(items.iter().map(|(_, key)| key))
            .chain(rows.iter().map(|r| &r.key))
            .cloned()
            .collect();
        let mut changed = false;
        for (id, key) in items {
            let Some(mut receipt) = row_receipt_known(self.provider, &key, rows, &known) else {
                continue;
            };
            if receipt.reopens() {
                let Some(exact) = exact_reopen(self.provider, &key, rows, receipt) else {
                    continue;
                };
                receipt = exact;
            }
            changed |= self.apply(inbox, id, receipt, now)?.unwrap_or(false);
        }
        Ok(changed)
    }
}

pub fn verification(root: &Path, address: &str, now: i64) -> Verification {
    let Some(provider) = Provider::for_assignment(address) else {
        return Verification::default();
    };
    let Some(key) = assignment_key(address) else {
        return Verification::default();
    };
    Checks::read(root, provider, now)
        .map(|s| s.detail(&key))
        .unwrap_or_default()
}

pub fn open_actions(root: &Path, now: i64) -> BTreeMap<String, String> {
    let mut result = BTreeMap::new();
    for provider in Provider::ALL {
        let Ok(saved) = Checks::read(root, provider, now) else {
            continue;
        };
        let known = saved.receipts.keys().cloned().collect();
        for (key, receipt) in &saved.receipts {
            if !receipt.reopens()
                || !full_assignment_identity(key)
                || saved.exact(key).is_none()
                || ambiguous_assignment(key, &known, None)
            {
                continue;
            }
            let prefix = if now.saturating_sub(receipt.checked_at) > 86_400_000 {
                "上次核对"
            } else {
                ""
            };
            result.insert(key.clone(), format!("{prefix}{}", receipt.status.label()));
        }
    }
    result
}

pub fn row_receipt(provider: Provider, key: &str, rows: &[Row]) -> Option<Receipt> {
    let known = rows.iter().map(|row| row.key.clone()).collect();
    row_receipt_known(provider, key, rows, &known)
}

fn row_receipt_known(provider: Provider, key: &str, rows: &[Row], known: &Keys) -> Option<Receipt> {
    if ambiguous_assignment(key, known, None) {
        return None;
    }
    let mut status = None;
    let mut latest = 0;
    for row in rows {
        if !unambiguous_variant(key, &row.key, known) || !provider.accepts(&row.address) {
            continue;
        }
        let current = Status::from_row(row)?;
        if status.is_some_and(|s| s != current) {
            return None;
        }
        status = Some(current);
        latest = latest.max(row.observed_at);
    }
    Some(Receipt {
        status: status?,
        checked_at: latest,
    })
}

fn exact_reopen(provider: Provider, key: &str, rows: &[Row], proof: Receipt) -> Option<Receipt> {
    if !proof.reopens() || !full_assignment_identity(key) {
        return None;
    }
    let at = rows
        .iter()
        .filter(|row| provider.accepts(&row.address) && assignment_match(key, &row.key) == 2)
        .map(|r| r.observed_at)
        .max()?;
    (at > 0).then_some(Receipt {
        status: proof.status,
        checked_at: at,
    })
}

pub fn reopen_receipt(provider: Provider, key: &str, rows: &[Row]) -> Option<Receipt> {
    exact_reopen(provider, key, rows, row_receipt(provider, key, rows)?)
}

pub fn submitted_row_receipt(provider: Provider, key: &str, rows: &[Row]) -> Option<Receipt> {
    let proof = row_receipt(provider, key, rows)?;
    if proof.status != Status::Submitted {
        return None;
    }
    let at = rows
        .iter()
        .filter(|row| {
            row.submitted()
                && provider.accepts(&row.address)
                && (assignment_match(key, &row.key) == 2 || issued_answer_of(key, &row.key))
        })
        .map(|r| r.observed_at)
        .max()?;
    (at > 0).then_some(Receipt {
        status: Status::Submitted,
        checked_at: at,
    })
}

pub fn unconfirmed_at(provider: Provider, key: &str, rows: &[Row]) -> i64 {
    if !full_assignment_identity(key) {
        return 0;
    }
    let mut latest = 0;
    for row in rows {
        if !provider.accepts(&row.address) {
            continue;
        }
        let score = assignment_match(key, &row.key);
        if score == 0 {
            continue;
        }
        if !row.identity_only() {
            return 0;
        }
        if score == 2 {
            latest = latest.max(row.observed_at);
        }
    }
    latest
}
