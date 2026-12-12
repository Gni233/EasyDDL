//! The format=1 DesktopInbox schema. Optional rule, sync, activity, history
//! and future extension payloads stay opaque at the level where they belong.
use crate::{legacy, Fields};
use easyddl_domain::{Evidence, Inbox, Item, Work};
use std::collections::{BTreeMap, HashSet};
use std::str::FromStr;

const ITEM_KEYS: &[&str] = &[
    "id",
    "kind",
    "title",
    "identity",
    "due",
    "link",
    "updated",
    "done",
    "completedAt",
    "submitted",
    "attention",
    "sample",
    "amended",
    "reminded",
    "reminderOverride",
    "general",
    "localDeadline",
    "count",
    "work.prompts",
];
const EVIDENCE_KEYS: &[&str] = &[
    "channel",
    "origin",
    "body",
    "time",
    "link",
    "key",
    "approximate",
    "provenance",
];

fn kind(s: &str) -> bool {
    matches!(s, "HOMEWORK" | "EVENT" | "REFERENCE" | "OTHER" | "SCHEDULE")
}

fn channel(s: &str) -> bool {
    matches!(s, "QQ" | "WECHAT" | "CHAOXING" | "IMPORT" | "WEB" | "APP")
}

fn count(text: &str) -> Option<usize> {
    usize::try_from(text.parse::<i32>().ok()?).ok()
}

fn index<'a>(key: &'a str, prefix: &str) -> Option<(usize, &'a str)> {
    let (n, name) = key.strip_prefix(prefix)?.split_once('.')?;
    if (n.len() > 1 && n.starts_with('0')) || !n.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    Some((n.parse().ok()?, name))
}

// Group only actual keys. Never loop over a claimed number of records or
// allocate a huge vector on the strength of an untrusted count.
fn split(fields: Fields, prefix: &str) -> (Fields, BTreeMap<usize, Fields>) {
    let mut remaining = Fields::new();
    let mut rows = BTreeMap::<usize, Fields>::new();
    for (key, value) in fields {
        match index(&key, prefix) {
            Some((n, name)) => {
                rows.entry(n).or_default().insert(name.into(), value);
            }
            None => {
                remaining.insert(key, value);
            }
        }
    }
    (remaining, rows)
}

#[derive(Default)]
pub(crate) struct Decoded {
    pub inbox: Inbox,
    pub skipped: usize,
    pub settings_reset: bool,
    pub unreadable: bool,
}

impl Decoded {
    pub fn damaged(&self) -> bool {
        self.skipped > 0 || self.settings_reset || self.unreadable
    }
}

pub(crate) fn decode(mut fields: Fields) -> Decoded {
    if fields.remove("format").as_deref() != Some("1") {
        return Decoded {
            settings_reset: true,
            unreadable: true,
            ..Decoded::default()
        };
    }
    let declared = fields.remove("items").as_deref().and_then(count);
    let next = fields
        .remove("next")
        .and_then(|text| text.parse::<i64>().ok())
        .filter(|&n| n < i64::MAX);
    let (mut fields, rows) = split(fields, "i.");
    let invalid = invalid_settings(&fields);
    let mut settings_reset = declared.is_none() || next.is_none() || !invalid.is_empty();
    // A partial recovery falls back only for the offending settings. The
    // untouched original remains authoritative until recovery is accepted.
    for key in invalid {
        fields.remove(key);
    }
    let mut items = Vec::with_capacity(rows.len());
    let mut ids = HashSet::new();
    let mut skipped = declared.unwrap_or_default();
    let mut next_id = next.unwrap_or(1).max(1);
    for (n, row) in rows {
        if declared.is_some_and(|limit| n >= limit) {
            if !row.keys().any(|k| item_key(k)) {
                // Future top-level extensions may resemble sparse rows.
                for (key, value) in row {
                    fields.insert(format!("i.{n}.{key}"), value);
                }
                continue;
            }
            settings_reset = true;
        } else {
            skipped = skipped.saturating_sub(1);
        }
        match read_item(row) {
            Ok(item) if ids.insert(item.id) => {
                next_id = next_id.max(item.id + 1);
                items.push(item);
            }
            _ => skipped += 1,
        }
    }
    restore_sequence(&mut fields, &items);
    Decoded {
        inbox: Inbox {
            items,
            fields,
            next_id,
        },
        skipped,
        settings_reset,
        unreadable: false,
    }
}

fn invalid_settings(fields: &Fields) -> Vec<&'static str> {
    let list = |key: &str, valid: fn(&str) -> bool| {
        fields
            .get(key)
            .is_none_or(|s| s.is_empty() || s.split(',').all(valid))
    };
    let mut invalid = Vec::new();
    if !list("rule.kinds", kind) {
        invalid.push("rule.kinds");
    }
    if !list("rule.sources", |s| channel(s) && s != "WEB") {
        invalid.push("rule.sources");
    }
    if fields
        .get("rule.hours")
        .is_some_and(|v| v.parse::<i32>().is_err())
    {
        invalid.push("rule.hours");
    }
    if fields
        .get("updates.sequence")
        .is_some_and(|v| v.parse::<i64>().is_err())
    {
        invalid.push("updates.sequence");
    }
    if !fields.get("feeds").is_none_or(|s| {
        count(s).is_some_and(|n| {
            n <= fields.len() && (0..n).all(|i| fields.contains_key(&format!("feed.{i}")))
        })
    }) {
        invalid.push("feeds");
    }
    invalid
}

fn restore_sequence(fields: &mut Fields, items: &[Item]) {
    let saved = fields
        .get("updates.sequence")
        .and_then(|v| v.parse::<i64>().ok())
        .unwrap_or(0);
    let highest = items
        .iter()
        .filter(|i| !i.sample && !i.done)
        .filter_map(|i| i.extra.get("update"))
        .filter_map(|s| s.split('\t').next()?.parse::<i64>().ok())
        .max()
        .unwrap_or(0);
    if highest > saved && highest > 0 {
        fields.insert("updates.sequence".into(), highest.to_string());
    }
}

fn number<T: FromStr>(row: &mut Fields, key: &str) -> Result<T, ()> {
    row.remove(key).ok_or(())?.parse().map_err(|_| ())
}

fn optional<T: FromStr>(row: &mut Fields, key: &str) -> Result<Option<T>, ()> {
    row.remove(key)
        .map(|value| value.parse().map_err(|_| ()))
        .transpose()
}

fn flag(row: &mut Fields, key: &str) -> Result<bool, ()> {
    match row.remove(key) {
        None => Ok(false),
        Some(value) if value.eq_ignore_ascii_case("true") => Ok(true),
        Some(value) if value.eq_ignore_ascii_case("false") => Ok(false),
        _ => Err(()),
    }
}

fn read_item(mut row: Fields) -> Result<Item, ()> {
    let id: i64 = number(&mut row, "id")?;
    let kind = row.remove("kind").filter(|k| kind(k)).ok_or(())?;
    if !(1..i64::MAX - 1).contains(&id) {
        return Err(());
    }
    let declared = count(&row.remove("count").ok_or(())?).ok_or(())?;
    let (mut row, sources) = split(row, "e.");
    let mut evidence = Vec::with_capacity(sources.len());
    for (n, source) in sources {
        if n >= declared && !source.keys().any(|k| EVIDENCE_KEYS.contains(&k.as_str())) {
            for (key, value) in source {
                row.insert(format!("e.{n}.{key}"), value);
            }
            continue;
        }
        if n != evidence.len() || n >= declared {
            return Err(());
        }
        evidence.push(read_evidence(source)?);
    }
    if evidence.len() != declared {
        return Err(());
    }
    // A damaged optional cached date must not hide the assignment. Preserve
    // the original date as an extension until a newer valid date replaces it.
    let work = row.remove("work.prompts").map(|prompts| {
        let deadline = row
            .get("work.deadline")
            .and_then(|s| s.parse::<i64>().ok())
            .filter(|&n| n > 0);
        if deadline.is_some() {
            row.remove("work.deadline");
        }
        Work {
            overview: row.remove("work.overview").unwrap_or_default(),
            prompts,
            attachments: row.remove("work.attachments").unwrap_or_default(),
            deadline,
        }
    });
    Ok(Item {
        id,
        kind,
        title: row.remove("title").ok_or(())?,
        identity: row.remove("identity").unwrap_or_default(),
        due: optional(&mut row, "due")?,
        link: row.remove("link").unwrap_or_default(),
        updated: number(&mut row, "updated")?,
        done: flag(&mut row, "done")?,
        completed_at: optional(&mut row, "completedAt")?,
        submitted: flag(&mut row, "submitted")?,
        attention: flag(&mut row, "attention")?,
        sample: flag(&mut row, "sample")?,
        amended: flag(&mut row, "amended")?,
        reminded: optional(&mut row, "reminded")?,
        reminder_override: optional(&mut row, "reminderOverride")?,
        local_deadline: row.remove("localDeadline").unwrap_or_default(),
        general: row.remove("general").unwrap_or_default(),
        work,
        evidence,
        extra: row,
    })
}

fn read_evidence(mut row: Fields) -> Result<Evidence, ()> {
    let mut evidence = Evidence {
        channel: row.remove("channel").filter(|c| channel(c)).ok_or(())?,
        origin: row.remove("origin").unwrap_or_default(),
        body: row.remove("body").unwrap_or_default(),
        time: number(&mut row, "time")?,
        link: row.remove("link").unwrap_or_default(),
        key: row.remove("key").unwrap_or_default(),
        approximate: flag(&mut row, "approximate")?,
        provenance: row.remove("provenance").unwrap_or_default(),
        extra: row,
    };
    legacy::restore_chat(&mut evidence);
    Ok(evidence)
}

fn item_key(name: &str) -> bool {
    ITEM_KEYS.contains(&name) || index(name, "e.").is_some_and(|(_, k)| EVIDENCE_KEYS.contains(&k))
}

pub(crate) fn encode(inbox: &Inbox, mut fields: Fields) -> Result<Fields, String> {
    if !invalid_settings(&fields).is_empty() || inbox.items.len() > i32::MAX as usize {
        return Err("事项设置或记录数量无效，原文件未替换。".into());
    }
    if fields.keys().any(|k| {
        matches!(k.as_str(), "format" | "next" | "items")
            || index(k, "i.").is_some_and(|(_, key)| item_key(key))
    }) {
        return Err("扩展字段与事项字段冲突，原文件未替换。".into());
    }
    let mut ids = HashSet::new();
    let mut next = inbox.next_id.max(1);
    restore_sequence(&mut fields, &inbox.items);
    for (i, item) in inbox.items.iter().enumerate() {
        if !(1..i64::MAX - 1).contains(&item.id)
            || !ids.insert(item.id)
            || !kind(&item.kind)
            || item.evidence.len() > i32::MAX as usize
        {
            return Err(format!(
                "第 {} 条事项的编号、类型或来源数量无效，原文件未替换。",
                i + 1
            ));
        }
        next = next.max(item.id + 1);
        write_item(&mut fields, i, item)?;
    }
    if next == i64::MAX {
        return Err("事项编号已用尽，原文件未替换。".into());
    }
    fields.insert("format".into(), "1".into());
    fields.insert("items".into(), inbox.items.len().to_string());
    fields.insert("next".into(), next.to_string());
    Ok(fields)
}

fn write_item(fields: &mut Fields, i: usize, item: &Item) -> Result<(), String> {
    let prefix = format!("i.{i}.");
    for (name, value) in &item.extra {
        if name == "work.deadline" && item.work.as_ref().is_some_and(|w| w.deadline.is_some()) {
            continue;
        }
        if item_key(name)
            || fields
                .insert(format!("{prefix}{name}"), value.clone())
                .is_some()
        {
            return Err("事项附加字段有冲突，原文件未替换。".into());
        }
    }
    let mut row = Row { fields, prefix };
    row.put("id", item.id);
    row.put("kind", &item.kind);
    row.put("title", &item.title);
    row.text("identity", &item.identity);
    row.maybe("due", item.due);
    row.text("link", &item.link);
    row.put("updated", item.updated);
    row.put("done", item.done);
    row.maybe("completedAt", item.completed_at);
    if item.submitted {
        row.put("submitted", true);
    }
    row.text("general", &item.general);
    row.put("attention", item.attention);
    row.put("sample", item.sample);
    row.put("amended", item.amended);
    row.maybe("reminded", item.reminded);
    row.maybe("reminderOverride", item.reminder_override);
    row.text("localDeadline", &item.local_deadline);
    if let Some(work) = &item.work {
        row.put("work.overview", &work.overview);
        row.put("work.prompts", &work.prompts);
        row.put("work.attachments", &work.attachments);
        row.maybe("work.deadline", work.deadline);
    }
    row.put("count", item.evidence.len());
    for (j, source) in item.evidence.iter().enumerate() {
        if !channel(&source.channel) {
            return Err(format!("第 {} 条事项的来源类型无效，原文件未替换。", i + 1));
        }
        let prefix = format!("i.{i}.e.{j}.");
        for (name, value) in &source.extra {
            if EVIDENCE_KEYS.contains(&name.as_str())
                || fields
                    .insert(format!("{prefix}{name}"), value.clone())
                    .is_some()
            {
                return Err("来源附加字段有冲突，原文件未替换。".into());
            }
        }
        let mut e = Row { fields, prefix };
        e.put("channel", &source.channel);
        e.put("origin", &source.origin);
        e.put("body", &source.body);
        e.put("time", source.time);
        e.text("link", &source.link);
        e.put("key", &source.key);
        e.text("provenance", &source.provenance);
        if source.approximate {
            e.put("approximate", true);
        }
    }
    Ok(())
}

struct Row<'a> {
    fields: &'a mut Fields,
    prefix: String,
}

impl Row<'_> {
    fn put(&mut self, name: &str, value: impl ToString) {
        self.fields
            .insert(format!("{}{name}", self.prefix), value.to_string());
    }

    fn maybe(&mut self, name: &str, value: Option<impl ToString>) {
        if let Some(value) = value {
            self.put(name, value);
        }
    }

    // DesktopInbox distinguishes a missing link or identity from a present
    // empty String when deciding whether an incoming URL can replace it.
    fn text(&mut self, name: &str, text: &str) {
        if !text.is_empty() {
            self.put(name, text);
        }
    }
}
