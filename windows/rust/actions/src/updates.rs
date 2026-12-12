use crate::{
    activity,
    activity::{inferred, Activity, ActivityKey},
    activity_answer,
    history::maintain_history,
    transfers::normalize_references,
};
use easyddl_domain::{Inbox, Item};
use regex::Regex;
use serde::{Deserialize, Serialize};
use std::{
    cmp::Reverse,
    collections::{BTreeMap, HashMap, HashSet},
    sync::LazyLock,
};

const SEQUENCE: &str = "updates.sequence";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Update {
    pub item_id: i64,
    pub sequence: i64,
    pub change: Option<ActivityKey>,
}

impl Update {
    pub fn stored(item_id: i64, raw: &str) -> Option<Self> {
        let mut parts = raw.splitn(2, '\t');
        let sequence = parts.next()?.parse().ok()?;
        let change = match parts.next() {
            Some(key) => Some(ActivityKey::stored(key)?),
            None => None,
        };
        (sequence > 0 && item_id > 0).then_some(Self {
            item_id,
            sequence,
            change,
        })
    }
    pub fn encode(&self) -> String {
        match &self.change {
            Some(key) => format!("{}\t{}", self.sequence, key.encode()),
            None => self.sequence.to_string(),
        }
    }
    pub fn label(&self) -> &'static str {
        self.change
            .as_ref()
            .map(ActivityKey::label)
            .unwrap_or("新收录")
    }
    pub fn event(&self, item: &Item) -> Option<Activity> {
        if item.id != self.item_id {
            return None;
        }
        activity_answer(item, Some(self.change.as_ref()?))
    }
    pub fn caption(&self, item: &Item, focused: bool) -> String {
        let detail = self
            .event(item)
            .map(|event| event.change())
            .unwrap_or_default();
        let mut result = if focused {
            format!("关注 · {}", self.label())
        } else {
            self.label().into()
        };
        if !detail.is_empty() {
            result.push_str(" · ");
            result.push_str(&detail);
        }
        result
    }
}

fn mark(item: &Item) -> Option<Update> {
    if item.sample || item.closed() {
        return None;
    }
    Update::stored(item.id, item.extra.get("update")?)
}

pub fn updates(inbox: &Inbox) -> Vec<Update> {
    let mut result = inbox.items.iter().filter_map(mark).collect::<Vec<_>>();
    result.sort_by_key(|m| Reverse(m.sequence));
    result
}

pub fn update_count(inbox: &Inbox) -> usize {
    inbox.items.iter().filter_map(mark).count()
}

pub fn focused_updates(inbox: &Inbox, focused: impl Fn(&Item) -> bool) -> Vec<Update> {
    let mut result = inbox
        .items
        .iter()
        .filter_map(|i| mark(i).map(|entry| (focused(i), entry)))
        .collect::<Vec<_>>();
    result.sort_by_key(|(focus, m)| (!focus, Reverse(m.sequence)));
    result.into_iter().map(|(_, m)| m).collect()
}

pub fn update_position(rows: &[Update], id: i64, index: usize) -> Option<usize> {
    if rows.is_empty() {
        return None;
    }
    Some(
        rows.iter()
            .position(|m| m.item_id == id)
            .unwrap_or(index.min(rows.len() - 1)),
    )
}

/// Acknowledge only entries shown by the view. A newer event on the same
/// item survives even if the user clicks "read" in an older snapshot.
pub fn review_updates(inbox: &mut Inbox, through: i64) -> usize {
    if through <= 0 {
        return 0;
    }
    let mut count = 0;
    let sequence = high_water(inbox);
    for item in &mut inbox.items {
        if mark(item).is_some_and(|m| m.sequence <= through) {
            item.extra.remove("update");
            count += 1;
        }
    }
    if count != 0 {
        inbox.set(SEQUENCE, sequence);
    }
    count
}

fn high_water(inbox: &Inbox) -> i64 {
    let saved = inbox.get(SEQUENCE).parse::<i64>().unwrap_or_default();
    saved.max(
        inbox
            .items
            .iter()
            .filter_map(mark)
            .map(|m| m.sequence)
            .max()
            .unwrap_or_default(),
    )
}

pub(crate) fn publish_event(inbox: &mut Inbox, id: i64, event: ActivityKey) {
    let next = high_water(inbox).saturating_add(1);
    let Some(item) = inbox.item_mut(id).filter(|i| !i.closed() && !i.sample) else {
        return;
    };
    let entry = Update {
        item_id: id,
        sequence: next,
        change: Some(event),
    };
    item.extra.insert("update".into(), entry.encode());
    inbox.set(SEQUENCE, next);
}

/// A focused view is an ordering preference, never an intake rule. The
/// caller must still resolve the name against the current saved queries.
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum FocusRequest {
    ByTime,
    Follow(String),
}

pub fn focus_request(raw: &str) -> Option<FocusRequest> {
    static FOLLOW: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(concat!(
        r"^(?:请(?:帮我)?|帮我|我想)?\s*(?:优先(?:显示|看)\s*(?:常用查询\s*[:：]?\s*)?(.+?)\s*的?更新",
        r"|(?:把|将)\s*(?:常用查询\s*[:：]?\s*)?(.+?)\s*(?:设为|设成)关注(?:清单)?)\s*[。！!？?]*$"
    )).expect("saved query focus pattern")
    });
    static RESET: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"^(?:请(?:帮我)?|帮我|我想)?\s*(?:取消(?:更新关注|关注清单)|更新恢复按时间(?:排列)?|更新按时间(?:排列)?)\s*[。！!？?]*$"
    ).expect("clear focus pattern")
    });
    let text = raw.trim();
    if RESET.is_match(text) {
        return Some(FocusRequest::ByTime);
    }
    let captures = FOLLOW.captures(text)?;
    let mut name = captures.get(1).or_else(|| captures.get(2))?.as_str().trim();
    for (left, right) in [('「', '」'), ('『', '』'), ('“', '”'), ('"', '"')] {
        if let Some(inner) = name.strip_prefix(left).and_then(|n| n.strip_suffix(right)) {
            name = inner.trim();
            break;
        }
    }
    (!name.is_empty()).then(|| FocusRequest::Follow(name.to_owned()))
}

fn merge_mark(marks: &mut HashMap<i64, Update>, new: Update) {
    // A real change is more informative than a later "new" marker.
    let existing = marks.entry(new.item_id).or_insert_with(|| new.clone());
    if (new.change.is_some(), new.sequence) > (existing.change.is_some(), existing.sequence) {
        *existing = new;
    }
}

#[derive(Default)]
struct History {
    events: Vec<Activity>,
    seen: HashSet<ActivityKey>,
}

impl History {
    fn append(&mut self, event: Activity) -> bool {
        if !self.seen.insert(event.key()) {
            return false;
        }
        self.events.push(event);
        true
    }
}

fn previous_history(
    before: &Inbox,
    transfers: &BTreeMap<i64, i64>,
) -> (HashMap<i64, History>, HashMap<i64, Update>) {
    let mut history: HashMap<i64, History> = HashMap::new();
    let mut marks = HashMap::new();
    // The survivor's own event wins a key collision, even when its local ID
    // follows the retired ID in the storage order.
    for item in before
        .items
        .iter()
        .filter(|i| !transfers.contains_key(&i.id))
    {
        if let Some(previous) = mark(item) {
            merge_mark(&mut marks, previous);
        }
        for event in activity(item) {
            history.entry(item.id).or_default().append(event);
        }
    }
    for item in &before.items {
        let Some(&target) = transfers.get(&item.id) else {
            continue;
        };
        if let Some(previous) = mark(item) {
            if previous
                .change
                .as_ref()
                .is_some_and(|key| !history.get(&target).is_some_and(|h| h.seen.contains(key)))
            {
                merge_mark(
                    &mut marks,
                    Update {
                        item_id: target,
                        ..previous
                    },
                );
            }
        }
    }
    for item in &before.items {
        let Some(&target) = transfers.get(&item.id) else {
            continue;
        };
        for event in activity(item) {
            history.entry(target).or_default().append(event);
        }
    }
    (history, marks)
}

fn save_events(item: &mut Item, events: &[Activity]) {
    let current = activity(item);
    if current == events {
        return;
    }
    // Keep unrecognized lines for forward compatibility when the record also
    // contains events from a newer release.
    let mut saved = events.iter().map(Activity::encode).collect::<Vec<_>>();
    if let Some(raw) = item.extra.get("activity") {
        saved.extend(
            raw.lines()
                .filter(|line| !line.is_empty() && Activity::stored(line).is_none())
                .map(String::from),
        );
    }
    if saved.is_empty() {
        item.extra.remove("activity");
    } else {
        item.extra.insert("activity".into(), saved.join("\n"));
    }
}

fn observe(before: &Inbox, inbox: &mut Inbox, now: i64, capture: bool) {
    // Keep IDs monotonically increasing, including after all rows are gone.
    let largest = inbox
        .items
        .iter()
        .chain(&before.items)
        .map(|i| i.id)
        .max()
        .unwrap_or(0);
    inbox.next_id = inbox
        .next_id
        .max(before.next_id)
        .max(largest.saturating_add(1))
        .max(1);
    let transfers = normalize_references(Some(before), inbox);
    let previous = before
        .items
        .iter()
        .map(|i| (i.id, i))
        .collect::<HashMap<_, _>>();
    let (mut history, mut marks) = previous_history(before, &transfers);
    let previous_sequence = high_water(before);
    let mut sequence = previous_sequence.max(high_water(inbox));
    for item in &mut inbox.items {
        let old = previous.get(&item.id).copied();
        let mut known = history.remove(&item.id).unwrap_or_default();
        let saved = activity(item);
        let mut added = saved
            .into_iter()
            .filter(|e| !known.seen.contains(&e.key()))
            .collect::<Vec<_>>();
        if let Some(prior) = old.filter(|_| capture) {
            added.extend(inferred(prior, item, now, &added));
        }
        let mut changes = Vec::new();
        for event in added {
            let fresh = event.appears_in_updates().then(|| event.key());
            if known.append(event) {
                if let Some(key) = fresh {
                    changes.push(key);
                }
            }
        }
        save_events(item, &known.events);
        if item.sample || item.closed() {
            item.extra.remove("update");
            continue;
        }
        let mut next = marks.remove(&item.id);
        let already_recorded = mark(item).filter(|m| m.sequence > previous_sequence);
        let fresh_item = old.is_none() && item.id >= before.next_id;
        if already_recorded
            .as_ref()
            .is_some_and(|m| m.change.as_ref() == changes.last())
        {
            next = already_recorded;
        } else {
            if fresh_item {
                sequence = sequence.saturating_add(1);
                next = Some(Update {
                    sequence,
                    item_id: item.id,
                    change: None,
                });
            }
            for change in changes {
                sequence = sequence.saturating_add(1);
                next = Some(Update {
                    sequence,
                    item_id: item.id,
                    change: Some(change),
                });
            }
        }
        if let Some(entry) = next {
            item.extra.insert("update".into(), entry.encode());
        } else {
            item.extra.remove("update");
        }
    }
    if sequence > 0 {
        inbox.set(SEQUENCE, sequence);
    }
    let current_transfers = transfers
        .into_iter()
        .filter(|(from, _)| previous.contains_key(from))
        .collect();
    maintain_history(Some(before), inbox, &current_transfers, now, capture);
}

/// Complete a capture transaction, once, after merges, repairs and explicit
/// record_activity calls. Relative comparisons use the caller's prior snapshot.
pub fn mark_changes(before: &Inbox, inbox: &mut Inbox, now: i64) {
    observe(before, inbox, now, true);
}

/// Finish a merge, repair or sync transaction. New local IDs receive a pending
/// marker but imported data is not counted as verified local intake.
pub fn mark_sync_changes(before: &Inbox, inbox: &mut Inbox, now: i64) {
    observe(before, inbox, now, false);
}
