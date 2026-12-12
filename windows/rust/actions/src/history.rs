//! The Java source-intake wire format holds only opaque original keys,
//! canonical local IDs, source keys and device write times. Sender timestamps,
//! message bodies and query text never enter the analytics record.
use crate::{day_start, digest, is_key, local_time, visible};
use chrono::Days;
use easyddl_course_links::Provider;
use easyddl_domain::{Evidence, Inbox};
use std::collections::{BTreeMap, BTreeSet, HashSet};

const START: &str = "intakeStatistics.startedAt";
const ORIGINALS: &str = "intakeStatistics.originals";
const ITEMS: &str = "intakeStatistics.items";
const RETAINED_DAYS: u64 = 14;

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct Original {
    pub identity: String,
    pub source_key: String,
    pub intake_at: i64,
}

#[derive(Debug, Clone, Eq, PartialEq)]
pub struct NewItem {
    pub canonical_identity: String,
    pub intake_at: i64,
}

#[derive(Debug, Clone, Default, Eq, PartialEq)]
pub struct IntakeHistory {
    pub started_at: i64,
    pub originals: Vec<Original>,
    pub items: Vec<NewItem>,
}

#[derive(Default)]
struct History {
    started_at: i64,
    originals: BTreeMap<String, (i64, BTreeSet<String>)>,
    items: BTreeMap<i64, i64>,
}

pub fn receipts(provenance: &str, original_time: i64) -> BTreeMap<String, i64> {
    provenance
        .lines()
        .filter_map(|line| {
            let (key, at) = match line.split_once(':') {
                Some((key, at)) => (key, at.parse().ok()?),
                None => (line, original_time),
            };
            is_key(key).then(|| (key.to_owned(), at))
        })
        .collect()
}

fn sources(e: &Evidence) -> BTreeSet<String> {
    let key = match e.channel.as_str() {
        "QQ" | "WECHAT" => format!("notification:{}", e.channel),
        "APP" | "WEB" => {
            let known = receipts(&e.provenance, e.time);
            if !known.is_empty() {
                return known.into_keys().collect();
            }
            format!("original:{}", e.channel)
        }
        "CHAOXING" => Provider::for_assignment(&e.link)
            .map(|provider| format!("course:{}", provider.name()))
            .unwrap_or_else(|| "original:CHAOXING".into()),
        "IMPORT" => "original:IMPORT".to_owned(),
        _ => "original:OTHER".to_owned(),
    };
    BTreeSet::from([key])
}

impl History {
    fn read(inbox: &Inbox) -> Option<Self> {
        let started_at = inbox.get(START).parse().ok()?;
        if started_at <= 0 {
            return None;
        }
        let mut result = Self {
            started_at,
            ..Self::default()
        };
        if let Some(raw) = inbox.fields.get(ORIGINALS) {
            let rows: Vec<(String, i64, BTreeSet<String>)> = serde_json::from_str(raw).ok()?;
            for (key, at, sources) in rows {
                if !is_key(&key)
                    || at < started_at
                    || sources.is_empty()
                    || sources.iter().any(|s| s.trim().is_empty())
                {
                    return None;
                }
                result.originals.insert(key, (at, sources));
            }
        }
        if let Some(raw) = inbox.fields.get(ITEMS) {
            let rows: Vec<(i64, i64)> = serde_json::from_str(raw).ok()?;
            for (id, at) in rows {
                if id <= 0 || at < started_at {
                    return None;
                }
                result.items.insert(id, at);
            }
        }
        Some(result)
    }

    fn observe(&mut self, before: &Inbox, after: &Inbox, transfers: &BTreeMap<i64, i64>, now: i64) {
        let mut known_originals = HashSet::new();
        let mut known_items = HashSet::new();
        for item in before.items.iter().filter(|i| !i.sample) {
            known_items.insert(*transfers.get(&item.id).unwrap_or(&item.id));
            known_originals.extend(
                item.evidence
                    .iter()
                    .filter(|e| !e.approximate)
                    .map(|e| &e.key),
            );
        }
        for item in after.items.iter().filter(|i| !i.sample && visible(i)) {
            let mut has_original = false;
            for evidence in item
                .evidence
                .iter()
                .filter(|e| !e.approximate && !e.key.is_empty())
            {
                has_original = true;
                if !known_originals.contains(&evidence.key) {
                    // Legacy applications always persisted SHA-256, even for a
                    // manually pasted message. Never retain a raw delivery key.
                    let key = if is_key(&evidence.key) {
                        evidence.key.clone()
                    } else {
                        digest(&evidence.key)
                    };
                    self.originals
                        .entry(key)
                        .or_insert_with(|| (now, sources(evidence)));
                }
            }
            if has_original && item.id > 0 && !known_items.contains(&item.id) {
                self.items.entry(item.id).or_insert(now);
            }
        }
    }

    fn retain(
        &mut self,
        previous: Option<&Inbox>,
        transfers: &BTreeMap<i64, i64>,
        now: i64,
        boundary: i64,
    ) {
        self.originals.retain(|_, (at, _)| *at >= boundary);
        if transfers.is_empty() {
            self.items.retain(|_, at| *at >= boundary);
        } else {
            let mut retained = BTreeMap::new();
            for (&id, &at) in &self.items {
                if at < boundary {
                    continue;
                }
                let to = *transfers.get(&id).unwrap_or(&id);
                let entry = retained.entry(to).or_insert(at);
                *entry = (*entry).min(at);
            }
            // A merge into an item predating local tracking must not turn that
            // item into a new one just because the other half was received now.
            if let Some(before) = previous {
                let joined = transfers.values().copied().collect::<HashSet<_>>();
                for item in before.items.iter().filter(|i| !i.sample) {
                    let target = *transfers.get(&item.id).unwrap_or(&item.id);
                    if joined.contains(&target) && !self.items.contains_key(&item.id) {
                        retained.remove(&target);
                    }
                }
            }
            self.items = retained;
        }
        self.started_at = if self.started_at == 0 {
            now
        } else {
            self.started_at.min(now).max(boundary)
        };
    }

    fn write(&self, inbox: &mut Inbox) {
        let originals = self
            .originals
            .iter()
            .map(|(key, (at, sources))| (key, at, sources))
            .collect::<Vec<_>>();
        let items = self.items.iter().collect::<Vec<_>>();
        if let (Ok(originals), Ok(items)) = (
            serde_json::to_string(&originals),
            serde_json::to_string(&items),
        ) {
            inbox.set(START, self.started_at);
            inbox.set(ORIGINALS, originals);
            inbox.set(ITEMS, items);
        }
    }

    fn snapshot(self) -> IntakeHistory {
        let mut originals = Vec::new();
        for (identity, (intake_at, sources)) in self.originals {
            for source_key in sources {
                originals.push(Original {
                    identity: identity.clone(),
                    source_key,
                    intake_at,
                });
            }
        }
        let items = self
            .items
            .into_iter()
            .map(|(id, intake_at)| NewItem {
                canonical_identity: id.to_string(),
                intake_at,
            })
            .collect();
        IntakeHistory {
            started_at: self.started_at,
            originals,
            items,
        }
    }
}

pub fn source_history(inbox: &Inbox) -> IntakeHistory {
    History::read(inbox).unwrap_or_default().snapshot()
}

fn boundary(now: i64) -> Option<i64> {
    let today = local_time(now)?.date_naive();
    day_start(today.checked_sub_days(Days::new(RETAINED_DAYS - 1))?)
}

fn in_window(inbox: &Inbox, now: i64, boundary: i64) -> bool {
    inbox
        .get(START)
        .parse::<i64>()
        .is_ok_and(|started| started > 0 && (boundary..=now).contains(&started))
        && inbox.fields.contains_key(ORIGINALS)
        && inbox.fields.contains_key(ITEMS)
}

/// Every retained time is at least startedAt. A local edit does not insert
/// originals or change their ownership, so avoid reading the full fortnight
/// on each click or provider receipt while the window is still current.
pub(crate) fn trim_after_edit(inbox: &mut Inbox, now: i64) {
    if now > 0 && boundary(now).is_some_and(|date| !in_window(inbox, now, date)) {
        retain_history(inbox, now);
    }
}

pub(crate) fn maintain_history(
    before: Option<&Inbox>,
    inbox: &mut Inbox,
    transfers: &BTreeMap<i64, i64>,
    now: i64,
    observed: bool,
) {
    if now <= 0 {
        return;
    }
    let Some(boundary) = boundary(now) else {
        return;
    };
    // An empty capture or a change limited to local fields cannot introduce
    // a new identity. Redirects must still combine the affected birth times.
    if let Some(previous) = before {
        if transfers.is_empty()
            && in_window(inbox, now, boundary)
            && [START, ORIGINALS, ITEMS]
                .iter()
                .all(|key| previous.get(key) == inbox.get(key))
            && (!observed
                || previous.items.len() == inbox.items.len()
                    && previous.items.iter().zip(&inbox.items).all(|(a, b)| {
                        a.id == b.id && a.sample == b.sample && a.evidence == b.evidence
                    }))
        {
            return;
        }
    }
    let mut history = History::read(inbox)
        .or_else(|| before.and_then(History::read))
        .unwrap_or_default();
    if let Some(previous) = before.filter(|_| observed) {
        history.observe(previous, inbox, transfers, now);
    }
    history.retain(before, transfers, now, boundary);
    history.write(inbox);
}

/// Trim the rolling history for a non-capture transaction. No new originals
/// are inferred from pre-existing, synced, or manually edited rows.
pub fn retain_history(inbox: &mut Inbox, now: i64) {
    maintain_history(None, inbox, &BTreeMap::new(), now, false);
}
