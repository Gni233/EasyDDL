//! Dedicated, locally verified application approval receipts. A notice can
//! settle a matching pending row only from the original, authorized app.
//! This module only inspects text. It never opens a link or invokes a service.
use crate::capture::{insert, Delivery, Prepared};
use crate::homework::add_original;
use crate::transfer::{blocked, separations};
use crate::util::*;
use easyddl_action_links::{approval_instance as instance, notice, Notice};
use easyddl_actions as actions;
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_rules::Rule;
use std::collections::{BTreeMap, BTreeSet};

fn trusted(e: &Evidence, key: &str, label: &str) -> bool {
    e.channel == "APP"
        && !e.approximate
        && e.time > 0
        && !label.is_empty()
        && valid_hex(key)
        && receipts(&e.provenance, e.time).contains_key(key)
        && e.body.lines().next().is_some_and(|title| {
            !title.trim().is_empty() && e.origin == format!("{label} · {title}")
        })
}

fn protected(item: &Item) -> bool {
    actions::activity(item).iter().any(|a| {
        matches!(
            a.kind.as_str(),
            "APPROVAL_CONFIRMED" | "MANUAL_REOPENED_APPROVAL"
        )
    })
}

pub(crate) fn annotate(item: &mut Item, rule: &Rule) {
    if item.kind != "OTHER" || item.sample {
        return;
    }
    if protected(item)
        || item.evidence.iter().any(|e| {
            e.channel == "APP"
                && notice(&e.body)
                    .is_some_and(|n| n.completed.is_none_or(|at| at > 0 && at <= e.time))
                && rule
                    .applications
                    .iter()
                    .any(|(k, app)| trusted(e, k, &app.label))
        })
    {
        item.extra.insert("approval".into(), "true".into());
    }
}

#[derive(Default)]
struct Role {
    index: usize,
    pending: i64,
    completed: Option<i64>,
    last: i64,
    loose: bool,
    other: bool,
}

fn roles(inbox: &Inbox, key: &str, label: &str, wanted: &str) -> Vec<Role> {
    let mut found = vec![];
    for (index, item) in inbox.items.iter().enumerate() {
        if item.sample || item.kind != "OTHER" || actions::source_closed(item) {
            continue;
        }
        let mut side = Role {
            index,
            ..Default::default()
        };
        for original in &item.evidence {
            if !trusted(original, key, label) {
                side.loose = true;
                continue;
            }
            let identities: BTreeSet<_> = links(&original.body).filter_map(instance).collect();
            if identities.is_empty() {
                side.loose = true;
                continue;
            }
            if identities.len() != 1 || !identities.contains(wanted) {
                side.other = true;
            }
            if !identities.contains(wanted) {
                continue;
            }
            side.last = side.last.max(original.time);
            let Some(row) = notice(&original.body).filter(|v| v.id == wanted) else {
                side.loose = true;
                continue;
            };
            if let Some(at) = row.completed {
                if at <= 0 || at > original.time || side.completed.is_some_and(|t| t != at) {
                    side.loose = true;
                }
                side.completed = Some(at);
            } else {
                side.pending = side.pending.max(original.time);
            }
        }
        if side.last > 0 {
            if side.other || found.len() == 2 {
                return vec![];
            }
            found.push(side);
        }
    }
    found
}

fn untouched(item: &Item) -> bool {
    !item.closed()
        && item.completed_at.is_none()
        && item.local_deadline.is_empty()
        && item.reminder_override.is_none()
        && item.reminded.is_none()
        && item.due.is_none()
        && !item.attention
        && !item.amended
        && item.work.is_none()
        && !item.identity.starts_with("live:sync:")
        && item.general.is_empty()
        && actions::activity(item).is_empty()
}

fn settle(item: &mut Item, at: i64) {
    actions::with_done(item, true, item.submitted, at);
    actions::record_activity(
        item,
        actions::Activity::new("APPROVAL_CONFIRMED", "APP", at),
    );
    item.extra.insert("approval".into(), "true".into());
}

fn join_receipt(
    inbox: &mut Inbox,
    sides: &[Role],
    entry: &Prepared,
    current: &Notice,
    known: bool,
    changes: &mut BTreeMap<i64, i64>,
) -> Option<Delivery> {
    let pending = sides
        .iter()
        .find(|r| !r.loose && r.pending > 0 && r.completed.is_none())?;
    let receipt = sides
        .iter()
        .find(|r| !r.loose && r.pending == 0 && r.completed.is_some())?;
    let finished = receipt.completed?;
    if finished <= pending.pending
        || current
            .completed
            .map_or(entry.evidence.time >= finished, |at| at != finished)
    {
        return None;
    }
    let anchor = &inbox.items[pending.index];
    let loose = &inbox.items[receipt.index];
    if protected(anchor)
        || !untouched(loose)
        || blocked(&separations(inbox), changes, anchor.id, loose.id)
    {
        return None;
    }
    let id = anchor.id;
    let from = loose.id;
    let sources = loose.evidence.clone();
    let target = &mut inbox.items[pending.index];
    for e in &sources {
        add_original(target, e);
    }
    let mut result = if known {
        Delivery::existing(id, true)
    } else {
        add_original(target, &entry.evidence);
        Delivery::added(id, &entry.evidence.key, false)
    };
    result.evidence_changed = true;
    settle(target, finished);
    inbox.items.remove(receipt.index);
    changes.insert(from, id);
    Some(result)
}

pub(crate) fn ingest(
    inbox: &mut Inbox,
    entry: &Prepared,
    known: Option<usize>,
    now: i64,
    changes: &mut BTreeMap<i64, i64>,
) -> Result<Option<Delivery>, String> {
    let key = &entry.source;
    let label = get(&entry.input.extra, "applicationLabel");
    let e = &entry.evidence;
    if !trusted(e, key, label) {
        return Ok(None);
    }
    let Some(current) = notice(&e.body) else {
        return Ok(None);
    };
    if current
        .completed
        .is_some_and(|at| at <= 0 || at > e.time || at > now)
    {
        return Ok(None);
    }
    let sides = roles(inbox, key, label, &current.id);
    if sides.len() == 2 {
        if let Some(result) = join_receipt(inbox, &sides, entry, &current, known.is_some(), changes)
        {
            return Ok(Some(result));
        }
    }
    if let Some(at) = known {
        return Ok(Some(Delivery::existing(inbox.items[at].id, false)));
    }
    if sides.len() == 1 {
        let prior = &sides[0];
        let item = &mut inbox.items[prior.index];
        if let Some(when) = current.completed {
            if prior.pending > 0 {
                if prior.completed.is_some() || when <= prior.last || protected(item) {
                    return Ok(Some(Delivery::existing(item.id, false)));
                }
                add_original(item, e);
                settle(item, when);
                return Ok(Some(Delivery::added(item.id, &e.key, false)));
            }
        } else if let Some(when) = prior.completed {
            if !prior.loose && when > prior.pending.max(e.time) {
                add_original(item, e);
                if !protected(item) {
                    settle(item, when);
                }
                return Ok(Some(Delivery::added(item.id, &e.key, false)));
            }
        } else if prior.pending > 0 {
            add_original(item, e);
            return Ok(Some(Delivery::added(item.id, &e.key, false)));
        }
    }
    // An isolated receipt is informational until a matching pending original
    // is found. Never borrow another application's identical-looking action.
    let c = &entry.candidate;
    let fresh = Item {
        kind: "OTHER".into(),
        title: c.title.clone(),
        identity: entry.identity.clone(),
        link: c.link.clone(),
        updated: e.time,
        extra: BTreeMap::from([("approval".into(), "true".into())]),
        evidence: vec![e.clone()],
        ..Default::default()
    };
    let id = insert(inbox, fresh)?;
    Ok(Some(Delivery::added(id, &e.key, false)))
}
