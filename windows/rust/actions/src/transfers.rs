use crate::{digest, history::trim_after_edit, is_key};
use easyddl_domain::Inbox;
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

fn positive(value: &str) -> Option<i64> {
    value.parse::<i64>().ok().filter(|v| *v > 0)
}

fn merged_id(raw: &str) -> Option<i64> {
    positive(raw.strip_prefix("merged.")?)
}

fn moved_id(raw: &str) -> Option<(i64, &str)> {
    let (id, key) = raw.strip_prefix("movedOriginal.")?.split_once('.')?;
    let id = positive(id)?;
    is_key(key).then_some((id, key))
}

/// Collapse redirect chains and drop broken paths (including cycles). Each
/// traversed node is memoized, including a failed lookup.
fn normalized(raw: &BTreeMap<i64, i64>, live: &HashSet<i64>) -> BTreeMap<i64, i64> {
    let mut resolved = BTreeMap::new();
    for &source in raw.keys() {
        if resolved.contains_key(&source) || live.contains(&source) {
            continue;
        }
        let mut current = source;
        let mut path = Vec::new();
        let target = loop {
            if live.contains(&current) {
                break current;
            }
            if let Some(&id) = resolved.get(&current) {
                break id;
            }
            let Some(&next) = raw.get(&current) else {
                break 0;
            };
            resolved.insert(current, 0);
            path.push(current);
            current = next;
        };
        for id in path {
            resolved.insert(id, target);
        }
    }
    resolved.retain(|_, target| *target != 0);
    resolved
}

fn pair(raw: &str) -> Option<(i64, i64)> {
    let (first, other) = raw.split_once(':')?;
    Some((positive(first)?, positive(other)?))
}

/// Redirects are proof-bound, so an old action cannot accidentally address a
/// different item. Keep the durable sync journal untouched: its baseline is
/// how LocalSync observes deletion of a previously synchronized item.
pub fn normalize_references(before: Option<&Inbox>, inbox: &mut Inbox) -> BTreeMap<i64, i64> {
    let live = inbox.items.iter().map(|i| i.id).collect::<HashSet<_>>();
    let raw: BTreeMap<_, _> = inbox
        .fields
        .iter()
        .filter_map(|(key, value)| Some((merged_id(key)?, positive(value)?)))
        .filter(|(id, _)| *id < inbox.next_id)
        .collect();
    let merges = normalized(&raw, &live);
    let mut proofs: BTreeMap<_, _> = inbox
        .fields
        .iter()
        .filter_map(|(key, value)| {
            let id = positive(key.strip_prefix("mergedProof.")?)?;
            (merges.contains_key(&id) && is_key(value)).then(|| (id, value.clone()))
        })
        .collect();
    if let Some(previous) = before {
        for item in &previous.items {
            if merges.contains_key(&item.id) && item.identity.starts_with("live:sync:") {
                proofs
                    .entry(item.id)
                    .or_insert_with(|| digest(&item.identity));
            }
        }
    }

    let moved: HashMap<_, _> = inbox
        .fields
        .iter()
        .filter_map(|(key, value)| {
            let (id, proof) = moved_id(key)?;
            if id >= inbox.next_id {
                return None;
            }
            Some(((id, proof), positive(value)?))
        })
        .collect();
    let mut retained = BTreeMap::new();
    if !moved.is_empty() {
        let destinations: HashMap<_, _> = inbox.items.iter().map(|i| (i.id, i)).collect();
        for (&(from, key), &to) in &moved {
            let mut owner = to;
            // A separated original can later move independently a second time.
            let mut visits = HashSet::new();
            while visits.insert(owner) {
                if let Some(&next) = moved.get(&(owner, key)).or_else(|| merges.get(&owner)) {
                    owner = next;
                    continue;
                }
                if owner != from
                    && destinations
                        .get(&owner)
                        .is_some_and(|i| i.evidence.iter().any(|e| e.key == key))
                {
                    retained.insert(format!("movedOriginal.{from}.{key}"), owner.to_string());
                }
                break;
            }
        }
    }

    let mut kept = BTreeSet::new();
    for (a, b) in inbox.get("duplicate.separate").lines().filter_map(pair) {
        let a = *merges.get(&a).unwrap_or(&a);
        let b = *merges.get(&b).unwrap_or(&b);
        if a != b && live.contains(&a) && live.contains(&b) {
            kept.insert(format!("{}:{}", a.min(b), a.max(b)));
        }
    }
    inbox.fields.retain(|k, _| {
        !k.starts_with("merged.")
            && !k.starts_with("mergedProof.")
            && !k.starts_with("movedOriginal.")
            && k != "duplicate.separate"
    });
    inbox.fields.extend(retained);
    for (&from, &to) in &merges {
        inbox.set(&format!("merged.{from}"), to);
    }
    for (from, proof) in proofs {
        inbox.set(&format!("mergedProof.{from}"), proof);
    }
    if !kept.is_empty() {
        inbox.set(
            "duplicate.separate",
            kept.into_iter().collect::<Vec<_>>().join("\n"),
        );
    }
    merges
}

pub fn delete(inbox: &mut Inbox, id: i64, now: i64) -> bool {
    if id <= 0 {
        return false;
    }
    let Some(index) = inbox.items.iter().position(|i| i.id == id) else {
        return false;
    };
    let old = inbox.items.remove(index);
    inbox.next_id = inbox.next_id.max(old.id.saturating_add(1));
    normalize_references(None, inbox);
    if !old.sample {
        trim_after_edit(inbox, now);
    }
    true
}
