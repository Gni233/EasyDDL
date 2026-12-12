//! Android/Java-compatible agenda selections. Item IDs alone are insufficient
//! after a synchronization merge. The evidence key must still resolve.
use crate::{syntax::*, AgendaQuery, Field, MISSING, UNAVAILABLE};
use easyddl_actions::{item_ref, remembered_item, ItemRef};
use easyddl_dates::AgendaReference;
use easyddl_domain::{Inbox, Item};
use serde_json::{json, Value};
use std::collections::HashSet;

const OPENED: &str = "agenda.opened";
const DISCUSSION: &str = "agenda.discussed";
const RESULTS: &str = "agenda.results";
const QUERY: &str = "agenda.query";
const RECENT: i64 = 24 * 60 * 60 * 1000;
pub(crate) const MEMORY_KEYS: [&str; 5] = ["rule.memory", QUERY, RESULTS, OPENED, DISCUSSION];

/// Clear conversational references such as "the second one" without
/// forgetting stable rules, personal preferences, or saved items.
pub fn forget_context(inbox: &mut Inbox) -> bool {
    let mut changed = false;
    for name in [QUERY, RESULTS, OPENED, DISCUSSION] {
        changed |= inbox.fields.remove(name).is_some();
    }
    changed
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct Entry {
    pub reference: ItemRef,
    pub activity: Option<String>,
}

impl From<ItemRef> for Entry {
    fn from(reference: ItemRef) -> Self {
        Self {
            reference,
            activity: None,
        }
    }
}

#[derive(Clone, Debug)]
pub(crate) struct Opened {
    pub entry: Entry,
    pub at: i64,
}

#[derive(Default)]
pub(crate) struct Selection {
    pub refs: Vec<Entry>,
    pub template: Option<AgendaQuery>,
    pub departure: Option<Opened>,
}

pub(crate) fn resolve<'a>(inbox: &'a Inbox, reference: &ItemRef) -> Result<&'a Item, String> {
    remembered_item(inbox, reference).ok_or_else(|| UNAVAILABLE.into())
}

pub(crate) fn checked_ref(inbox: &Inbox, id: i64) -> Result<ItemRef, String> {
    item_ref(inbox, id).ok_or_else(|| UNAVAILABLE.into())
}

pub(crate) fn hex_key(key: &str) -> bool {
    key.len() == 64
        && key
            .bytes()
            .all(|x| x.is_ascii_digit() || matches!(x, b'a'..=b'f'))
}

fn valid_activity(raw: &str) -> bool {
    let mut parts = raw.split(':');
    matches!(
        parts.next(),
        Some(
            "RECEIVED"
                | "RESCHEDULED"
                | "CANCELLED"
                | "REOPENED"
                | "SOURCE_MISSING"
                | "SUBMITTED"
                | "APPROVAL_CONFIRMED"
                | "MANUAL_REOPENED_APPROVAL"
                | "NOTICE_SPLIT"
                | "NOTICE_STATUS_CHOSEN"
        )
    ) && matches!(
        parts.next(),
        Some("QQ" | "WECHAT" | "WEB" | "IMPORT" | "APP" | "CHAOXING")
    ) && parts
        .next()
        .and_then(|n| n.parse::<i64>().ok())
        .is_some_and(|n| n > 0)
        && parts.next().is_none()
}

impl Opened {
    fn read(raw: &str) -> Option<Self> {
        if raw.len() > 280 {
            return None;
        }
        let mut columns = raw.split('\t');
        let id = columns.next()?.parse::<i64>().ok()?;
        let key = columns.next()?;
        let at = columns.next()?.parse::<i64>().ok()?;
        let activity = columns.next();
        if id <= 0
            || at <= 0
            || !hex_key(key)
            || activity.is_some_and(|x| !valid_activity(x))
            || columns.next().is_some()
        {
            return None;
        }
        Some(Self {
            entry: Entry {
                reference: ItemRef {
                    id,
                    key: key.into(),
                },
                activity: activity.map(str::to_owned),
            },
            at,
        })
    }
    fn encode(&self) -> String {
        let mut text = format!(
            "{}\t{}\t{}",
            self.entry.reference.id, self.entry.reference.key, self.at
        );
        if let Some(activity) = &self.entry.activity {
            text.push('\t');
            text.push_str(activity);
        }
        text
    }
    fn recent(&self, now: i64) -> bool {
        self.at > 0 && now >= self.at && now - self.at < RECENT
    }
    fn repeated(&self, reference: &Entry, now: i64) -> bool {
        self.recent(now) && now - self.at < 60_000 && &self.entry == reference
    }
}

impl Selection {
    fn read(raw: &str) -> Option<Self> {
        if raw.is_empty() || raw.len() > 16 * 1024 * 1024 {
            return None;
        }
        let document = serde_json::from_str::<Value>(raw).ok()?;
        let rows = document.get("refs").unwrap_or(&document).as_array()?;
        let mut ids = HashSet::new();
        let mut refs = Vec::new();
        for value in rows {
            let parts = value.as_array()?;
            if !(2..=3).contains(&parts.len()) {
                return None;
            }
            let id = parts[0].as_i64()?;
            let key = parts[1].as_str()?;
            if id <= 0 || !ids.insert(id) || !hex_key(key) {
                return None;
            }
            let activity = if parts.len() == 3 {
                let text = parts[2].as_str()?;
                if !valid_activity(text) {
                    return None;
                }
                Some(text.to_string())
            } else {
                None
            };
            refs.push(Entry {
                reference: ItemRef {
                    id,
                    key: key.into(),
                },
                activity,
            });
        }
        let template = document
            .get("query")
            .and_then(|q| AgendaQuery::from_json(q).ok());
        let departure = document
            .get("departure")
            .and_then(Value::as_str)
            .and_then(Opened::read)
            .filter(|o| template.is_some() && refs.contains(&o.entry));
        Some(Self {
            refs,
            template,
            departure,
        })
    }
    fn encode(&self) -> String {
        let refs: Vec<Value> = self
            .refs
            .iter()
            .map(|e| {
                if let Some(activity) = &e.activity {
                    json!([e.reference.id, e.reference.key, activity])
                } else {
                    json!([e.reference.id, e.reference.key])
                }
            })
            .collect();
        let Some(template) = &self.template else {
            return json!(refs).to_string();
        };
        let mut value = json!({"refs":refs,"query":template.json()});
        if let Some(departure) = &self.departure {
            value["departure"] = json!(departure.encode());
        }
        value.to_string()
    }
    pub fn return_index(&self, inbox: &Inbox, ids: &[i64], now: i64) -> usize {
        let Some(departure) = self.departure.as_ref().filter(|o| o.recent(now)) else {
            return 0;
        };
        let Some(index) = self.refs.iter().position(|r| *r == departure.entry) else {
            return 0;
        };
        let ranks: std::collections::HashMap<_, _> = ids
            .iter()
            .enumerate()
            .map(|(index, id)| (*id, index))
            .collect();
        self.refs[index..]
            .iter()
            .chain(self.refs[..index].iter().rev())
            .find_map(|entry| {
                remembered_item(inbox, &entry.reference).and_then(|i| ranks.get(&i.id).copied())
            })
            .unwrap_or(0)
    }
}

pub(crate) fn recent_query(inbox: &Inbox) -> Option<AgendaQuery> {
    AgendaQuery::stored(inbox.get(QUERY))
}

pub(crate) fn selection(inbox: &Inbox) -> Option<Selection> {
    recent_query(inbox)?;
    Selection::read(inbox.get(RESULTS))
}

/// Current surviving item IDs in query order, including transferred items.
pub fn recent_selection(inbox: &Inbox) -> Vec<i64> {
    let mut seen = HashSet::new();
    selection(inbox)
        .into_iter()
        .flat_map(|s| s.refs)
        .filter_map(|e| remembered_item(inbox, &e.reference).map(|i| i.id))
        .filter(|id| seen.insert(*id))
        .collect()
}

pub(crate) fn save_selection(
    inbox: &mut Inbox,
    query: &AgendaQuery,
    template: &AgendaQuery,
    refs: Vec<Entry>,
) -> bool {
    let value = Selection {
        refs,
        template: Some(template.clone()),
        departure: None,
    }
    .encode();
    let query = query.json().to_string();
    if inbox.get(RESULTS) == value && inbox.get(QUERY) == query {
        return false;
    }
    inbox.set(QUERY, query);
    inbox.set(RESULTS, value);
    true
}

pub(crate) fn opened(inbox: &Inbox, now: i64) -> Option<Entry> {
    Opened::read(inbox.get(OPENED))
        .filter(|o| o.recent(now))
        .map(|o| o.entry)
}

pub fn remember_opened(inbox: &mut Inbox, id: i64, now: i64) -> bool {
    let Some(reference) = item_ref(inbox, id).filter(|r| hex_key(&r.key) && now > 0) else {
        return false;
    };
    let mut changed = false;
    let mut entry = Entry::from(reference);
    if let Some(mut selection) = selection(inbox).filter(|s| s.template.is_some()) {
        if let Some(row) = selection
            .refs
            .iter()
            .find(|e| e.reference.key == entry.reference.key)
        {
            entry.activity.clone_from(&row.activity);
            if !selection
                .departure
                .as_ref()
                .is_some_and(|o| o.repeated(row, now))
            {
                selection.departure = Some(Opened {
                    entry: row.clone(),
                    at: now,
                });
                inbox.set(RESULTS, selection.encode());
                changed = true;
            }
        }
    }
    if !Opened::read(inbox.get(OPENED)).is_some_and(|o| o.repeated(&entry, now)) {
        inbox.set(OPENED, Opened { entry, at: now }.encode());
        changed = true;
    }
    changed
}

fn discussion(raw: &str) -> Option<(Opened, Vec<Field>)> {
    if let Some(opened) = Opened::read(raw) {
        return Some((opened, vec![]));
    }
    if raw.len() > 900 {
        return None;
    }
    let document = serde_json::from_str::<Value>(raw).ok()?;
    let opened = Opened::read(document.get("item")?.as_str()?)?;
    let fields =
        serde_json::from_value::<Vec<Field>>(document.get("fields")?.clone()).unwrap_or_default();
    Some((opened, fields))
}

pub(crate) fn discussed(inbox: &Inbox, now: i64) -> Option<(Entry, Vec<Field>)> {
    let (opened, fields) = discussion(inbox.get(DISCUSSION))?;
    if !opened.recent(now) {
        return None;
    }
    remembered_item(inbox, &opened.entry.reference)?;
    Some((opened.entry, fields))
}

pub fn recently_discussed(inbox: &Inbox, now: i64) -> Option<i64> {
    let (entry, _) = discussed(inbox, now)?;
    remembered_item(inbox, &entry.reference).map(|item| item.id)
}

pub(crate) fn remember_discussion(
    inbox: &mut Inbox,
    entry: Entry,
    fields: &[Field],
    now: i64,
) -> bool {
    if !hex_key(&entry.reference.key)
        || now <= 0
        || discussion(inbox.get(DISCUSSION))
            .is_some_and(|(o, f)| o.repeated(&entry, now) && f == fields)
    {
        return false;
    }
    let encoded = Opened { entry, at: now }.encode();
    inbox.set(
        DISCUSSION,
        json!({"item":encoded,"fields":fields}).to_string(),
    );
    true
}

pub(crate) fn choice(
    inbox: &Inbox,
    reference: &AgendaReference,
    scope: Option<i64>,
    now: i64,
) -> Result<Vec<(usize, Entry)>, String> {
    let valid = |entry: &Entry| {
        remembered_item(inbox, &entry.reference)
            .filter(|i| reference.kind.as_ref().is_none_or(|kind| &i.kind == kind))
            .map(|i| i.id)
    };
    let one = |index, entry: Entry| {
        valid(&entry)
            .map(|_| vec![(index, entry)])
            .ok_or_else(|| UNAVAILABLE.to_string())
    };
    if reference.current {
        let id = scope.ok_or(UNAVAILABLE)?;
        let entry = discussed(inbox, now)
            .map(|(e, _)| e)
            .filter(|e| valid(e) == Some(id))
            .unwrap_or(Entry::from(checked_ref(inbox, id)?));
        return one(0, entry);
    }
    if !reference.query {
        let entry = opened(inbox, now).ok_or("请先打开要操作的事项，再回到「汇入」。")?;
        return one(0, entry);
    }
    let refs = selection(inbox)
        .filter(|s| !s.refs.is_empty())
        .ok_or(MISSING)?
        .refs;
    if reference.ordinal != 0 || refs.len() == 1 {
        let ordinal = reference.ordinal.max(1);
        let entry = refs
            .get(ordinal - 1)
            .ok_or_else(|| format!("上次查询只有 {} 项，请核对序号。", refs.len()))?;
        return one(ordinal, entry.clone());
    }
    let mut seen = HashSet::new();
    let matches = refs
        .into_iter()
        .enumerate()
        .filter_map(|(i, e)| valid(&e).filter(|id| seen.insert(*id)).map(|_| (i + 1, e)))
        .collect::<Vec<_>>();
    if matches.is_empty() {
        return Err(UNAVAILABLE.into());
    }
    Ok(matches)
}

pub(crate) fn memory_summary(inbox: &Inbox, now: i64) -> String {
    let memory = easyddl_rules::InstructionMemory::from_inbox(inbox);
    let mut parts = vec![memory.summary()];
    if let Some(query) = recent_query(inbox) {
        parts.push(format!("最近查询\n{}", query.summary()));
    }
    if let Some(entry) = opened(inbox, now) {
        if let Some(item) = remembered_item(inbox, &entry.reference) {
            parts.push(format!("最近打开\n{}", one_line(&item.title, 100)));
        }
    }
    if let Some((entry, fields)) = discussed(inbox, now) {
        if let Some(item) = remembered_item(inbox, &entry.reference) {
            let labels = fields
                .iter()
                .map(Field::label)
                .collect::<Vec<_>>()
                .join("、");
            let extra = if labels.is_empty() {
                String::new()
            } else {
                format!("\n问过 · {labels}")
            };
            parts.push(format!("最近问答\n{}{extra}", one_line(&item.title, 100)));
        }
    }
    parts.retain(|p| !p.is_empty());
    if parts.is_empty() {
        "还没有长期记忆。试试说「以后我说程设，就是 C 语言程序设计课」。".into()
    } else {
        parts.join("\n\n")
    }
}
