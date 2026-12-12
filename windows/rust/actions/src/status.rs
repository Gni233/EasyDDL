use crate::{
    activity, agenda_receipts, coverage::app_names, date, history::trim_after_edit, item_ref,
    record_activity, remembered_item, source_closed, Activity, ItemRef,
};
use easyddl_action_links::notice;
use easyddl_domain::{Inbox, Item};
use easyddl_rules::{application_key, Rule};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};

/// A status command changes the local review state only. Confirmed submission
/// and provider withdrawal have separate, source-controlled transitions.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct StatusEdit {
    pub done: bool,
    pub kind: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct StatusTarget {
    pub reference: ItemRef,
    pub kind: String,
    pub title: String,
    pub done: bool,
    pub completed_at: Option<i64>,
    pub updated: i64,
    pub due: Option<i64>,
    pub sample: bool,
}

impl StatusEdit {
    pub fn applies(&self, target: &StatusTarget) -> bool {
        self.done != target.done && self.kind.as_ref().is_none_or(|kind| *kind == target.kind)
    }
    pub fn description(&self) -> &'static str {
        if self.done {
            "标记为已处理"
        } else {
            "恢复为待办"
        }
    }
    pub fn reverse(&self) -> Self {
        Self {
            done: !self.done,
            kind: self.kind.clone(),
        }
    }
    pub fn applied(&self, count: usize) -> String {
        if self.done {
            format!("已处理 {count} 项")
        } else {
            format!("已恢复 {count} 项待办")
        }
    }
    pub fn undo_label(&self) -> &'static str {
        "撤销"
    }
    pub fn undo_description(&self) -> &'static str {
        self.reverse().description()
    }
    pub fn undo_applied(&self, count: usize) -> String {
        self.reverse().applied(count)
    }
}

fn corrected_time(local: &str) -> Option<Option<i64>> {
    let mut fields = local.split('\t');
    date(fields.next()?)?;
    let clock = fields.next()?;
    fields.next()?.parse::<i64>().ok()?;
    if fields.next().is_some() {
        return None;
    }
    if clock.is_empty() {
        Some(None)
    } else {
        Some(Some(clock.parse().ok()?))
    }
}

pub fn status_target(inbox: &Inbox, id: i64) -> Option<StatusTarget> {
    status_target_ref(inbox, &item_ref(inbox, id)?)
}

pub fn status_target_ref(inbox: &Inbox, reference: &ItemRef) -> Option<StatusTarget> {
    let item = remembered_item(inbox, reference)?;
    if item.submitted || source_closed(item) {
        return None;
    }
    let mut current_ref = reference.at(item.id);
    if reference.id != item.id && remembered_item(inbox, &current_ref).is_none() {
        // A retired sync proof belongs to the old ID only. Rebind it to
        // the survivor's own evidence for the subsequent preview check.
        current_ref = item_ref(inbox, item.id)?;
    }
    Some(StatusTarget {
        reference: current_ref,
        kind: item.kind.clone(),
        title: item.title.clone(),
        done: item.done,
        completed_at: item.completed_at,
        updated: item.updated,
        due: corrected_time(&item.local_deadline).unwrap_or(item.due),
        sample: item.sample,
    })
}

pub fn status_targets(inbox: &Inbox, refs: &[ItemRef], edit: &StatusEdit) -> Vec<StatusTarget> {
    let mut seen = HashSet::new();
    refs.iter()
        .filter_map(|r| status_target_ref(inbox, r))
        .filter(|t| edit.applies(t) && seen.insert(t.reference.id))
        .collect()
}

/// Low-level projection shared with verified course checks. Keep the source
/// timestamp, existing completion date and local corrections intact. A rework
/// clears the old reminder marker so the renewed deadline is eligible again.
pub fn with_done(item: &mut Item, done: bool, submitted: bool, now: i64) -> bool {
    if source_closed(item)
        || submitted && (!done || item.sample)
        || (done, submitted) == (item.done, item.submitted)
        || done && item.completed_at.is_none() && now <= 0
    {
        return false;
    }
    if !done && item.submitted {
        item.reminded = None;
    }
    item.done = done;
    item.completed_at = done.then_some(item.completed_at.unwrap_or(now));
    item.submitted = submitted;
    if done {
        item.extra.remove("update");
    }
    true
}

fn approval_apps(inbox: &Inbox, needed: bool) -> BTreeMap<String, String> {
    if needed {
        app_names(inbox, &Rule::from_inbox(inbox))
    } else {
        BTreeMap::new()
    }
}

/// A restored Java record may predate local ingest flags. Require the native
/// title and a matching application receipt in addition to a valid envelope.
fn approval_item(item: &Item, apps: &BTreeMap<String, String>) -> bool {
    if item.extra.get("approval").is_some_and(|v| v == "true")
        || activity(item).iter().any(Activity::protects_approval)
    {
        return true;
    }
    item.evidence.iter().any(|e| {
        if e.approximate || e.channel != "APP" {
            return false;
        }
        let Some(title) = e.body.lines().next().filter(|t| !t.trim().is_empty()) else {
            return false;
        };
        let Some(receipt) = notice(&e.body) else {
            return false;
        };
        if receipt.completed.is_some_and(|at| at <= 0 || at > e.time) {
            return false;
        }
        apps.iter().any(|(id, label)| {
            e.origin == format!("{label} · {title}")
                && agenda_receipts(e, [id.as_str()]).contains_key(&application_key(id))
        })
    })
}

fn manual(item: &mut Item, done: bool, now: i64, apps: &BTreeMap<String, String>) -> bool {
    if item.submitted || !with_done(item, done, false, now) {
        return false;
    }
    if item.sample {
        return true;
    }
    if !done && item.kind == "OTHER" && approval_item(item, apps) {
        record_activity(item, Activity::new("MANUAL_REOPENED_APPROVAL", "APP", now));
    }
    if item.kind == "HOMEWORK"
        && (item
            .extra
            .get("noticeEnvelope")
            .is_some_and(|v| v == "true")
            || item.title == "多项作业通知"
            || activity(item)
                .iter()
                .any(|e| matches!(e.kind.as_str(), "NOTICE_SPLIT" | "NOTICE_STATUS_CHOSEN")))
    {
        record_activity(item, Activity::new("NOTICE_STATUS_CHOSEN", "IMPORT", now));
    }
    true
}

/// Single-row direct action. Missing, already-set, source-closed and submitted
/// rows are harmless no-ops, including a second click.
pub fn set_done(inbox: &mut Inbox, id: i64, done: bool, now: i64) -> Result<bool, String> {
    if now <= 0 {
        return Err("无法核对处理时间。".into());
    }
    let apps = approval_apps(
        inbox,
        !done && inbox.item(id).is_some_and(|i| i.kind == "OTHER"),
    );
    let Some(item) = inbox.item_mut(id) else {
        return Ok(false);
    };
    if !manual(item, done, now, &apps) {
        return Ok(false);
    }
    if !item.sample {
        trim_after_edit(inbox, now);
    }
    Ok(true)
}

/// All-or-none compare before mutation. The caller should present the stale
/// result to the user if this returns Ok(false) after a preview.
pub fn apply_status(
    inbox: &mut Inbox,
    targets: &[StatusTarget],
    edit: &StatusEdit,
    now: i64,
) -> Result<bool, String> {
    if now <= 0 {
        return Err("无法核对处理时间。".into());
    }
    if targets.is_empty() {
        return Ok(false);
    }
    let mut ids = HashSet::new();
    for target in targets {
        if !edit.applies(target)
            || status_target_ref(inbox, &target.reference).as_ref() != Some(target)
        {
            return Ok(false);
        }
        ids.insert(target.reference.id);
    }
    let apps = approval_apps(
        inbox,
        !edit.done && targets.iter().any(|target| target.kind == "OTHER"),
    );
    let mut changed_live = false;
    for item in &mut inbox.items {
        if ids.remove(&item.id) {
            manual(item, edit.done, now, &apps);
            changed_live |= !item.sample;
        }
    }
    if changed_live {
        trim_after_edit(inbox, now);
    }
    Ok(true)
}

/// A successful edit can return a single-use inverse projected from the
/// actual result. A concurrent change invalidates the entire undo batch.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StatusUndo {
    pub targets: Vec<StatusTarget>,
    pub edit: StatusEdit,
}

impl StatusUndo {
    pub fn apply(&self, inbox: &mut Inbox, now: i64) -> Result<bool, String> {
        apply_status(inbox, &self.targets, &self.edit, now)
    }
}

pub fn apply_status_with_undo(
    inbox: &mut Inbox,
    targets: &[StatusTarget],
    edit: &StatusEdit,
    now: i64,
) -> Result<Option<StatusUndo>, String> {
    if !apply_status(inbox, targets, edit, now)? {
        return Ok(None);
    }
    let refs = targets
        .iter()
        .map(|t| t.reference.clone())
        .collect::<Vec<_>>();
    let edit = edit.reverse();
    let targets = status_targets(inbox, &refs, &edit);
    Ok(Some(StatusUndo { targets, edit }))
}
