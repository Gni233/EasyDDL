//! Atomic in-memory counterpart of the native inbox transaction.
use crate::{
    identity::{assignment_id, restored, RESTORED},
    journal::{self, redirected, Journal, Pairs, Transfers},
    model::*,
    projection::{has_original, projection, restore},
    settings::{self, Capture},
    wire::id,
};
use easyddl_course_links::{assignment_key, assignment_match};
use easyddl_dates::{decode_saved, Saved};
use easyddl_domain::{Inbox, Item, Work};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use uuid::Uuid;

fn observe(inbox: &Inbox, workspace: Uuid) -> Result<(Journal, State)> {
    let mut local = Journal::open(inbox.get(journal::KEY), workspace)?;
    for label in easyddl_dates::cutoff_labels(inbox) {
        local.state.labels.insert((label.kind, label.marker));
    }
    let settings = Capture::new(inbox)?;
    let current = projection(
        inbox,
        &local.links.keys().copied().collect(),
        &settings.websites.origins,
    )?;
    let outgoing = local.prepare(
        current,
        &journal::transfers(inbox),
        settings,
        &journal::separation(inbox),
    )?;
    Ok((local, outgoing))
}

/// Capture this revision before the network request. Persist the inbox through
/// the normal single writer before sending the returned snapshot.
pub fn prepare(inbox: &mut Inbox, workspace: &str) -> Result<Value> {
    let (local, outgoing) = observe(inbox, id(workspace)?)?;
    let state = outgoing.write()?;
    let journal = local.write()?.to_string();
    if inbox.get(journal::KEY) != journal {
        inbox.set(journal::KEY, journal);
    }
    Ok(state)
}

/// Validate a proposed conditional write against the latest local decisions.
pub fn verify(inbox: &Inbox, workspace: &str, incoming: &Value) -> Result<()> {
    let local = Journal::open(inbox.get(journal::KEY), id(workspace)?)?;
    let state = State::read(incoming)?;
    local.layout(&state).verify(&journal::separation(inbox))
}
/// Re-observe after the network request. The user may have edited or deleted
/// cards while a GitHub conditional write was being retried.
pub fn apply(inbox: &mut Inbox, workspace: &str, incoming: &Value) -> Result<Value> {
    apply_at(
        inbox,
        workspace,
        incoming,
        chrono::Utc::now().timestamp_millis(),
    )
}
pub(crate) fn apply_at(
    inbox: &mut Inbox,
    workspace: &str,
    incoming: &Value,
    now: i64,
) -> Result<Value> {
    let workspace = id(workspace)?;
    let remote = State::read(incoming)?;
    let (mut local, outgoing) = observe(inbox, workspace)?;
    let merged = outgoing.merge(remote)?;
    let mut layout = local.layout(&merged);
    let separated = journal::separation(inbox);
    layout.verify(&separated)?;
    // All subsequent errors leave both the native inbox and its journal intact.
    let mut updated = inbox.clone();
    let indexes: BTreeMap<_, _> = updated
        .items
        .iter()
        .enumerate()
        .map(|(i, row)| (row.id, i))
        .collect();
    let mut removed = BTreeSet::new();
    for (from, to) in &layout.transfers {
        let duplicate = updated
            .items
            .get(*indexes.get(from).ok_or(INVALID)?)
            .ok_or(INVALID)?
            .clone();
        let survivor = updated
            .items
            .get_mut(*indexes.get(to).ok_or(INVALID)?)
            .ok_or(INVALID)?;
        merge_action(survivor, &duplicate);
        removed.insert(*from);
    }
    for (&portable, &local_id) in &layout.locations {
        if !merged.deleted(&portable) {
            continue;
        }
        let item = updated
            .items
            .get(*indexes.get(&local_id).ok_or(INVALID)?)
            .ok_or(INVALID)?;
        let canonical = assignment_key(&item.link).map(|s| assignment_id(workspace, &s));
        let attach = item.kind == "HOMEWORK"
            && !item.identity.starts_with(RESTORED)
            && item.evidence.iter().any(|e| !e.approximate)
            && canonical.is_some_and(|to| {
                to != portable
                    && merged
                        .live(&to)
                        .is_some_and(|p| p.summary.value.kind == "HOMEWORK")
                    && layout.locations.get(&to).is_none_or(|id| {
                        indexes
                            .get(id)
                            .and_then(|i| updated.items.get(*i))
                            .is_some_and(|row| row.identity.starts_with(RESTORED))
                    })
            });
        if !attach {
            removed.insert(local_id);
        }
    }
    layout.locations.retain(|id, _| !merged.deleted(id));
    let highest = indexes.keys().next_back().copied().unwrap_or(0);
    updated.next_id = updated
        .next_id
        .max(highest.checked_add(1).ok_or(INVALID)?)
        .max(1);
    for (portable, next) in merged.active() {
        let before = if layout.changed.contains(&portable) {
            None
        } else {
            local.state.item(&portable)
        };
        let item = if let Some(local_id) = layout.locations.get(&portable) {
            updated
                .items
                .get_mut(*indexes.get(local_id).ok_or(INVALID)?)
                .ok_or(INVALID)?
        } else {
            let local_id = updated.next_id;
            updated.next_id = local_id.checked_add(1).ok_or("本机事项编号超出范围。")?;
            layout.locations.insert(portable, local_id);
            updated.items.push(Item {
                id: local_id,
                identity: restored(portable),
                ..Default::default()
            });
            updated.items.last_mut().ok_or(INVALID)?
        };
        restore(
            item,
            portable,
            before.as_ref(),
            &next,
            merged.independent,
            now,
        )?;
    }
    updated.items.retain(|item| !removed.contains(&item.id));
    settings::restore(&mut updated, &merged)?;
    let settings = Capture::new(&updated)?;
    let tracked = layout.locations.values().copied().collect();
    let current = projection(&updated, &tracked, &settings.websites.origins)?;
    local.applied(merged, &layout.locations, &current, settings)?;
    drop(current);

    let attached = attach(&mut updated, workspace, &separated);
    if !attached.is_empty() {
        let targets: BTreeSet<_> = attached.values().copied().collect();
        for item in updated
            .items
            .iter_mut()
            .filter(|item| targets.contains(&item.id))
        {
            easyddl_dates::reconcile(item);
        }
        let settings = Capture::new(&updated)?;
        let current = projection(&updated, &tracked, &settings.websites.origins)?;
        local.observe(&current, &attached, settings)?;
    }
    layout.transfers.extend(attached);
    for (from, to) in layout.transfers {
        updated.set(&format!("merged.{from}"), to);
    }
    let state = local.state.write()?;
    updated.set(journal::KEY, local.write()?.to_string());
    if *inbox != updated {
        easyddl_actions::mark_sync_changes(inbox, &mut updated, now);
        *inbox = updated;
    }
    Ok(state)
}

fn same_work(left: &str, right: &str) -> bool {
    assignment_key(left)
        .zip(assignment_key(right))
        .is_some_and(|(a, b)| assignment_match(&a, &b) == 2)
}
fn bound_work(item: &Item, link: &str) -> Option<Work> {
    let mut work = item.work.clone()?;
    if work.deadline.is_some() && !same_work(&item.link, link) {
        work.deadline = None;
    }
    Some(work)
}
fn combine_work(a: Option<Work>, b: Option<Work>) -> Option<Work> {
    match (a, b) {
        (Some(mut a), Some(b)) => {
            if a.overview.is_empty() {
                a.overview = b.overview;
            }
            if a.prompts.is_empty() {
                a.prompts = b.prompts;
            }
            a.attachments = easyddl_work::attachments::prefer(&a.attachments, &b.attachments);
            a.deadline = a.deadline.or(b.deadline);
            Some(a)
        }
        (a, b) => a.or(b),
    }
}
fn merge_evidence(target: &mut Item, other: &Item) {
    let mut keys: BTreeSet<_> = target
        .evidence
        .iter()
        .filter(|e| !e.key.is_empty())
        .map(|e| e.key.clone())
        .collect();
    for e in &other.evidence {
        if if e.key.is_empty() {
            !target.evidence.contains(e)
        } else {
            keys.insert(e.key.clone())
        } {
            target.evidence.push(e.clone());
        }
    }
}
fn decided_at(item: &Item) -> i64 {
    item.general
        .split('\t')
        .nth(2)
        .and_then(|at| at.parse().ok())
        .unwrap_or_default()
}
fn merge_action(survivor: &mut Item, other: &Item) {
    let second = !other.link.is_empty()
        && (survivor.link.is_empty() || decided_at(other) > decided_at(survivor));
    let link = if second {
        other.link.clone()
    } else {
        survivor.link.clone()
    };
    match (has_original(survivor), has_original(other)) {
        (false, true) => {
            survivor.due = other.due;
            survivor.general = other.general.clone();
        }
        (true, false) => {}
        _ => {
            survivor.due = survivor.due.or(other.due);
            if second {
                survivor.general = other.general.clone();
            }
        }
    }
    let mut work = bound_work(survivor, &link);
    if same_work(&other.link, &link) {
        work = combine_work(work, other.work.clone());
    }
    survivor.work = work;
    survivor.link = link;
    survivor.attention |= other.attention;
    merge_evidence(survivor, other);
}
fn official(item: &Item) -> bool {
    if item.identity.contains(":chaoxing:") {
        return true;
    }
    item.identity.starts_with(RESTORED)
        && assignment_key(&item.link).is_some_and(|key| {
            item.evidence.iter().any(|e| {
                e.channel == "CHAOXING"
                    && !e.approximate
                    && assignment_key(&e.link)
                        .is_some_and(|other| assignment_match(&key, &other) > 0)
            })
        })
}
fn envelope(item: &Item) -> bool {
    !official(item)
        && item
            .evidence
            .iter()
            .any(|e| e.channel != "CHAOXING" && easyddl_dates::combined_notice(&e.body))
        && !item.evidence.iter().any(|e| {
            !e.approximate
                && !easyddl_dates::combined_notice(&e.body)
                && easyddl_action_links::links(&e.body).any(|link| same_work(&item.link, link))
        })
}
fn merge_homework(anchor: &mut Item, other: &Item) {
    let conflict =
        !official(anchor) && anchor.due.is_some() && other.due.is_some() && anchor.due != other.due;
    let due = anchor.due.or(other.due);
    let saved = Saved::newer(
        decode_saved(&anchor.local_deadline),
        decode_saved(&other.local_deadline),
    );
    let effective = saved
        .and_then(|s| s.edit.date())
        .map_or(due, |d| d.exact_time());
    if effective.is_some() && effective == other.reminded {
        anchor.reminded = other.reminded;
    }
    let link = if anchor.link.is_empty()
        || assignment_key(&anchor.link).is_none() && assignment_key(&other.link).is_some()
    {
        other.link.clone()
    } else {
        anchor.link.clone()
    };
    let mut work = bound_work(anchor, &link);
    if work.is_none() || same_work(&other.link, &link) {
        work = combine_work(work, bound_work(other, &link));
    }
    anchor.work = work;
    anchor.link = link;
    anchor.due = due;
    anchor.updated = anchor.updated.max(other.updated);
    anchor.done |= other.done;
    anchor.attention |= conflict;
    anchor.amended |= other.amended;
    anchor.submitted |= other.submitted;
    if let Some(at) = other.completed_at {
        anchor.completed_at = Some(anchor.completed_at.map_or(at, |t| t.min(at)));
    }
    anchor.reminder_override = anchor.reminder_override.or(other.reminder_override);
    anchor.local_deadline = saved.map(Saved::encode).unwrap_or_default();
    merge_evidence(anchor, other);
    anchor.evidence.sort_by_key(|e| e.time);
}

fn attach(inbox: &mut Inbox, workspace: Uuid, separated: &Pairs) -> Transfers {
    let mut redirects = Transfers::new();
    let mut anchors = BTreeMap::new();
    for (index, item) in inbox.items.iter().enumerate() {
        if !item.sample && item.kind == "HOMEWORK" && item.identity.starts_with(RESTORED) {
            anchors.insert(item.identity.clone(), index);
        }
    }
    if anchors.is_empty() {
        return redirects;
    }
    for index in 0..inbox.items.len() {
        let item = &inbox.items[index];
        if item.sample
            || item.kind != "HOMEWORK"
            || item.identity.starts_with(RESTORED)
            || item.evidence.iter().all(|e| e.approximate)
        {
            continue;
        }
        let Some(key) = assignment_key(&item.link) else {
            continue;
        };
        let Some(&target) = anchors.get(&restored(assignment_id(workspace, &key))) else {
            continue;
        };
        let id = inbox.items[target].id;
        if envelope(item)
            || separated.iter().any(|&(a, b)| {
                let (a, b) = (redirected(a, &redirects), redirected(b, &redirects));
                (a == id && b == item.id) || (b == id && a == item.id)
            })
        {
            continue;
        }
        redirects.insert(item.id, id);
        let other = item.clone();
        merge_homework(&mut inbox.items[target], &other);
    }
    inbox.items.retain(|item| !redirects.contains_key(&item.id));
    redirects
}

/// Attach a local assignment to its earlier restored card. The caller owns
/// the returned transfers and the surrounding transaction's update history.
pub fn attach_restored(inbox: &mut Inbox, workspace: &str) -> BTreeMap<i64, i64> {
    let Ok(workspace) = id(workspace) else {
        return Transfers::new();
    };
    let separated = journal::separation(inbox);
    attach(inbox, workspace, &separated)
}
