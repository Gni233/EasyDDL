//! The stable public contract between the inbox, services and presentation.
//! Milliseconds since Unix epoch and Java's wire names retain Android compatibility.
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
pub type Fields = BTreeMap<String, String>;

#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash, Serialize, Deserialize)]
pub enum DeadlineStatus {
    Past,
    Undated,
    Completed,
    Future,
    Urgent,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Evidence {
    pub channel: String, // QQ, WECHAT, CHAOXING, IMPORT, WEB, APP
    pub origin: String,
    pub body: String,
    pub time: i64,
    pub link: String,
    pub key: String,
    pub approximate: bool,
    pub provenance: String,
    pub extra: Fields,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Work {
    pub overview: String,
    pub prompts: String,
    pub attachments: String,
    pub deadline: Option<i64>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Item {
    pub id: i64,
    pub kind: String, // HOMEWORK, EVENT, REFERENCE, OTHER, SCHEDULE
    pub title: String,
    pub identity: String,
    pub due: Option<i64>,
    pub link: String,
    pub updated: i64,
    pub done: bool,
    pub completed_at: Option<i64>,
    pub submitted: bool,
    pub attention: bool,
    pub sample: bool,
    pub amended: bool,
    pub reminded: Option<i64>,
    pub reminder_override: Option<i32>,
    pub local_deadline: String,
    pub general: String,
    pub work: Option<Work>,
    pub evidence: Vec<Evidence>,
    /// Non-structural properties at i.N.*, including "activity" and "update".
    pub extra: Fields,
}

impl Item {
    pub fn closed(&self) -> bool {
        self.done || self.submitted
    }
    pub fn from_channel(&self, channel: &str) -> bool {
        self.evidence.iter().any(|e| e.channel == channel)
    }
    pub fn source(&self, channel: &str) -> Option<&Evidence> {
        self.evidence
            .iter()
            .filter(|e| e.channel == channel)
            .max_by_key(|e| e.time)
    }
    pub fn latest(&self) -> Option<&Evidence> {
        self.evidence.iter().max_by_key(|e| e.time)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Inbox {
    pub items: Vec<Item>,
    pub next_id: i64,
    /// All top-level properties except format, items, nextId and i.N.*.
    /// Includes rule.*, feeds, feed.N, sync.*, agenda.*, updates.sequence.
    pub fields: Fields,
}
impl Default for Inbox {
    fn default() -> Self {
        Self {
            items: vec![],
            next_id: 1,
            fields: Fields::new(),
        }
    }
}
impl Inbox {
    pub fn item(&self, id: i64) -> Option<&Item> {
        self.items.iter().find(|i| i.id == id)
    }
    pub fn item_mut(&mut self, id: i64) -> Option<&mut Item> {
        self.items.iter_mut().find(|i| i.id == id)
    }
    pub fn get(&self, key: &str) -> &str {
        self.fields.get(key).map(String::as_str).unwrap_or("")
    }
    pub fn set(&mut self, key: &str, value: impl ToString) {
        self.fields.insert(key.into(), value.to_string());
    }
    pub fn insert(&mut self, mut item: Item) -> i64 {
        let id = self.next_id;
        self.next_id += 1;
        item.id = id;
        self.items.push(item);
        id
    }
}

/// Unified input path. A blank kind means infer from content.
/// 'identity' is the platform's stable key if available, 'title' is unformatted.
/// 'status' and 'deadline' preserve the original platform text.
/// 'due' is an optional precise timestamp, keeping time provenance on Evidence.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Input {
    pub evidence: Evidence,
    pub kind: String,
    pub title: String,
    pub identity: String,
    pub legacy_identity: String,
    pub status: String,
    pub deadline: String,
    pub due: Option<i64>,
    pub sample: bool,
    pub submitted: bool,
    pub work: Option<Work>,
    pub extra: Fields,
}
