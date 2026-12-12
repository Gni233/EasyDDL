//! Only the portable part of rules and saved queries crosses device boundaries.
//! Device bindings, habits, app identifiers, private feeds and notes stay local.
use crate::{
    model::*,
    web,
    wire::{array, date, number, object, string},
};
use easyddl_dates::{decode_labels, encode_labels, TimingLabel};
use easyddl_domain::Inbox;
use easyddl_rules::{normalize, InstructionMemory, ItemRules, Rule};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;

pub(crate) fn digest(text: &str) -> String {
    format!("{:x}", Sha256::digest(text.as_bytes()))
}

pub(crate) fn read_labels(v: &Value) -> Result<Labels> {
    let labels = decode_labels(v)?;
    let n = labels.len();
    let result: Labels = labels.into_iter().map(|l| (l.kind, l.marker)).collect();
    check(n == result.len() && n == array(v)?.len())?;
    Ok(result)
}
pub(crate) fn write_labels(labels: &Labels) -> Result<Value> {
    encode_labels(
        &labels
            .iter()
            .map(|(kind, marker)| TimingLabel {
                kind: kind.clone(),
                marker: marker.clone(),
            })
            .collect::<Vec<_>>(),
    )
}
pub(crate) fn intake(v: &Value) -> Result<Value> {
    check((0..=168).contains(&number(&v["reminderHours"])?))?;
    for name in ["keywords", "exclude", "topics"] {
        let words = array(&v[name])?;
        check(words.len() <= 8)?;
        for word in words {
            let word = string(word)?;
            check(!word.trim().is_empty() && word.encode_utf16().count() <= 40)?;
        }
    }
    for name in ["sources", "kinds", "courseProviders"] {
        let entries = array(&v[name])?;
        let mut distinct = BTreeSet::new();
        for entry in entries {
            check(distinct.insert(string(entry)?))?;
        }
    }
    let rule = Rule::decode_intake(v)?;
    Ok(rule.encode_intake())
}
pub(crate) fn items(v: &Value) -> Result<Value> {
    array(&v["rules"])?;
    Ok(ItemRules::stored(&v.to_string())?.json())
}
pub(crate) fn intake_format(v: &Value) -> i64 {
    let nested = |key: &str| {
        v[key]
            .as_str()
            .and_then(|s| serde_json::from_str::<Value>(s).ok())
    };
    let scopes = nested("scopes");
    let chats = nested("chatAdditions");
    if v["requireAllKeywords"] == true
        || scopes
            .as_ref()
            .and_then(Value::as_object)
            .is_some_and(|m| m.values().any(|s| s["requireAllKeywords"] == true))
        || chats
            .as_ref()
            .and_then(Value::as_array)
            .is_some_and(|m| m.iter().any(|s| s["requireAllKeywords"] == true))
    {
        return 8;
    }
    if chats
        .as_ref()
        .and_then(Value::as_array)
        .is_some_and(|m| m.iter().any(|s| s["requiresCourseMatch"] == true))
    {
        7
    } else {
        1
    }
}
pub(crate) fn rule_format(v: Option<&Value>) -> i64 {
    let Some(rules) = v.and_then(|r| r["rules"].as_array()) else {
        return 1;
    };
    let mut version = 1;
    for rule in rules {
        let title = rule["title"].as_str().unwrap_or_default();
        if title.contains("{chapter}")
            || title.contains("{content}")
            || rule["reminderOffsets"]
                .as_array()
                .is_some_and(|a| !a.is_empty())
        {
            return 18;
        }
        if rule["application"].is_object() {
            version = version.max(
                if rule["deadlineMarker"]
                    .as_str()
                    .is_some_and(|s| !s.is_empty())
                {
                    15
                } else {
                    13
                },
            );
        }
        if rule["originalText"].is_object() {
            version = version.max(14);
        }
    }
    version
}

const ACTIVITIES: [&str; 10] = [
    "RECEIVED",
    "RESCHEDULED",
    "CANCELLED",
    "REOPENED",
    "SOURCE_MISSING",
    "SUBMITTED",
    "APPROVAL_CONFIRMED",
    "MANUAL_REOPENED_APPROVAL",
    "NOTICE_SPLIT",
    "NOTICE_STATUS_CHOSEN",
];
const QUERY_LIMIT: usize = 12;
fn filters(query: &Value) -> &[Value] {
    query["anyOf"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_else(|| std::slice::from_ref(query))
}
pub(crate) fn has_target(query: &Value) -> bool {
    filters(query)
        .iter()
        .any(|filter| filter.get("target").is_some())
}
fn portable(query: &Value) -> bool {
    filters(query).iter().all(|f| {
        f.get("target")
            .is_none_or(|t| t["applicationIntent"] == true && t["platform"] == "APP")
    })
}
fn key(name: &str) -> String {
    normalize(name)
        .split(' ')
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ")
}
fn names(value: &Value, choices: &[&str]) -> Result<Vec<String>> {
    let parts = array(value)?;
    check(parts.len() <= choices.len())?;
    let mut seen = BTreeSet::new();
    for p in parts {
        let name = string(p)?.to_ascii_uppercase();
        check(choices.contains(&name.as_str()))?;
        seen.insert(name);
    }
    Ok(choices
        .iter()
        .filter(|&&s| seen.contains(s))
        .map(|s| s.to_string())
        .collect())
}
fn read_filter(v: &Value, kind: Option<&str>) -> Result<Value> {
    check(object(v)?.keys().all(|k| {
        matches!(
            k.as_str(),
            "kinds"
                | "sources"
                | "keywords"
                | "status"
                | "period"
                | "dateBy"
                | "from"
                | "through"
                | "activityTypes"
                | "target"
        )
    }))?;
    let kinds = names(&v["kinds"], &KINDS)?;
    let sources = names(&v["sources"], &SOURCES)?;
    if let Some(k) = kind {
        check(kinds.len() == 1 && kinds[0] == k)?;
    }
    let words = array(&v["keywords"])?;
    check(words.len() <= 8)?;
    let mut keywords = Vec::new();
    for word in words {
        let word = string(word)?.trim();
        check(
            !word.is_empty()
                && word.encode_utf16().count() <= 60
                && !word.chars().any(char::is_control),
        )?;
        keywords.push(word);
    }
    let status = string(&v["status"])?;
    let period = string(&v["period"])?;
    let basis = string(&v["dateBy"])?;
    check(
        matches!(
            status,
            "OPEN" | "DONE" | "SUBMITTED" | "CANCELLED" | "SOURCE_MISSING" | "ALL"
        ) && matches!(
            period,
            "ANY"
                | "TODAY"
                | "YESTERDAY"
                | "TOMORROW"
                | "THIS_WEEK"
                | "NEXT_WEEK"
                | "NEXT_7_DAYS"
                | "LAST_7_DAYS"
                | "OVERDUE"
                | "NO_DATE"
                | "RANGE"
        ) && matches!(basis, "DEADLINE" | "COMPLETED" | "RECEIVED" | "ACTIVITY"),
    )?;
    check(period != "OVERDUE" || status == "OPEN" && basis == "DEADLINE")?;
    let mut filter = json!({"kinds":kinds,"sources":sources,"keywords":keywords,"status":status,"period":period,"dateBy":basis});
    if period == "RANGE" {
        check(date(&v["from"])? <= date(&v["through"])?)?;
        filter["from"] = v["from"].clone();
        filter["through"] = v["through"].clone();
    }
    if let Some(types) = v.get("activityTypes") {
        let list = names(types, &ACTIVITIES)?;
        if !list.is_empty() {
            check(basis == "ACTIVITY")?;
            filter["activityTypes"] = json!(list);
        }
    }
    if let Some(target) = v.get("target") {
        let label = string(&target["label"])?;
        check(
            kind.is_none()
                && target["platform"] == "APP"
                && target["applicationIntent"] == true
                && (sources.is_empty() || sources == ["APP"])
                && !label.trim().is_empty()
                && label.encode_utf16().count() <= 260
                && !label.chars().any(char::is_control),
        )?;
        let expected = digest(&format!("agenda-application-intent\n{}", normalize(label)));
        check(string(&target["key"])? == expected)?;
        filter["target"] =
            json!({"platform":"APP","key":expected,"label":label,"applicationIntent":true});
    }
    Ok(filter)
}
fn query(v: &Value, kind: Option<&str>) -> Result<Value> {
    check(v.to_string().encode_utf16().count() <= 16_384)?;
    if let Some(parts) = v.get("anyOf") {
        let parts = array(parts)?;
        check(object(v)?.len() == 1 && (2..=4).contains(&parts.len()))?;
        let mut distinct = Vec::new();
        for part in parts {
            let filter = read_filter(part, kind)?;
            if !distinct.contains(&filter) {
                distinct.push(filter);
            }
        }
        if distinct.len() == 1 {
            return distinct.pop().ok_or_else(|| INVALID.into());
        }
        Ok(json!({"anyOf":distinct}))
    } else {
        read_filter(v, kind)
    }
}
pub(crate) fn agenda_default(kind: &str, v: &Value) -> Result<Value> {
    check(KINDS.contains(&kind) && kind != "OTHER")?;
    if v.is_null() {
        return Ok(Value::Null);
    }
    query(v, Some(kind))
}
pub(crate) fn saved_query(k: &str, v: &Value) -> Result<Value> {
    check(!k.trim().is_empty() && k.encode_utf16().count() <= 512 && k == key(k))?;
    if v.is_null() {
        return Ok(Value::Null);
    }
    let name = string(&v["name"])?;
    check(key(name) == k)?;
    let name = pattern!(r"[\p{Zs} ]+").replace_all(name, " ");
    let name = name.trim();
    check(
        name.chars().count() <= 24
            && pattern!(r"^[\p{L}\p{N}][\p{L}\p{M}\p{N} -]*$").is_match(name),
    )?;
    Ok(json!({"name":name,"query":query(&v["query"],None)?}))
}

#[derive(Default, Clone, PartialEq, Eq, Debug)]
pub(crate) struct Agenda {
    pub defaults: Values,
    pub queries: Values,
}
pub(crate) fn baseline(
    v: Option<&Value>,
    limit: usize,
    read: impl Fn(&str, &Value) -> Result<Value>,
) -> Result<Values> {
    let mut result = Values::new();
    if let Some(v) = v {
        let map = object(v)?;
        check(map.len() <= limit)?;
        for (key, val) in map {
            check(!val.is_null())?;
            result.insert(key.clone(), read(key, val)?);
        }
    }
    Ok(result)
}
impl Agenda {
    pub fn read(defaults: Option<&Value>, queries: Option<&Value>) -> Result<Self> {
        Ok(Self {
            defaults: baseline(defaults, 4, agenda_default)?,
            queries: baseline(queries, QUERY_LIMIT, saved_query)?,
        })
    }
    fn capture(memory: &InstructionMemory) -> Result<Self> {
        let mut result = Self::default();
        if let Some(defaults) = memory.agenda_defaults.as_object() {
            for (kind, q) in defaults {
                if !has_target(q) {
                    result
                        .defaults
                        .insert(kind.clone(), agenda_default(kind, q)?);
                }
            }
        }
        for row in &memory.saved_queries {
            if portable(&row["query"]) {
                let k = key(string(&row["name"])?);
                result.queries.insert(k.clone(), saved_query(&k, row)?);
            }
        }
        check(result.queries.len() <= QUERY_LIMIT)?;
        Ok(result)
    }
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub(crate) struct NativeRules {
    pub intake: Value,
    pub items: Value,
    pub confirmed: Values,
}
pub(crate) struct Capture {
    pub rules: NativeRules,
    pub agenda: Agenda,
    pub websites: web::Observation,
    all_queries: BTreeSet<String>,
}
impl Capture {
    pub fn new(inbox: &Inbox) -> Result<Self> {
        let rule = Rule::try_from_inbox(inbox)?;
        let processing = ItemRules::try_from_inbox(inbox)?;
        let memory = InstructionMemory::try_from_inbox(inbox)?;
        let agenda = Agenda::capture(&memory)?;
        let websites = web::capture(inbox, &rule)?;
        let rules = NativeRules {
            intake: rule.encode_intake(),
            items: processing.json(),
            confirmed: websites.confirmed.clone(),
        };
        let all_queries = memory
            .saved_queries
            .iter()
            .filter_map(|q| q["name"].as_str())
            .map(key)
            .collect();
        Ok(Self {
            rules,
            agenda,
            websites,
            all_queries,
        })
    }
    pub fn changes(
        &self,
        state: &State,
        previous: Option<&NativeRules>,
        agenda: &Agenda,
    ) -> Changes {
        let mut changes = Changes::default();
        let now = &self.rules;
        // A fresh install must not replace a remote rule set with local defaults.
        let untouched = state.intake.is_none()
            && now.intake == Rule::default().encode_intake()
            && now.items == ItemRules::default().json();
        if !untouched {
            changes.rules = Some(match (previous, &state.intake, &state.rules) {
                (Some(prev), Some(known), Some(items)) => (
                    if prev.intake == now.intake {
                        known.value.clone()
                    } else {
                        now.intake.clone()
                    },
                    if prev.items == now.items {
                        items.value.clone()
                    } else {
                        now.items.clone()
                    },
                ),
                _ => (now.intake.clone(), now.items.clone()),
            });
        }
        for kind in KINDS {
            let old = agenda.defaults.get(kind);
            let next = self.agenda.defaults.get(kind);
            if old != next {
                changes
                    .defaults
                    .insert(kind.into(), next.cloned().unwrap_or(Value::Null));
            }
        }
        for k in agenda.queries.keys() {
            if !self.all_queries.contains(k) {
                changes.queries.insert(k.clone(), Value::Null);
            }
        }
        for (k, q) in &self.agenda.queries {
            if agenda.queries.get(k) != Some(q) {
                changes.queries.insert(k.clone(), q.clone());
            }
        }
        changes.sites = self
            .websites
            .changes(&state.sites, previous.map(|r| &r.confirmed));
        changes
    }
}

fn restore_memory(memory: &mut InstructionMemory, state: &State) {
    for (kind, field) in &state.defaults {
        let current = memory.agenda_defaults.get(kind);
        if current.is_some_and(has_target) || current.unwrap_or(&Value::Null) == &field.value {
            continue;
        }
        if !memory.agenda_defaults.is_object() {
            memory.agenda_defaults = json!({});
        }
        if let Some(defaults) = memory.agenda_defaults.as_object_mut() {
            if field.value.is_null() {
                defaults.remove(kind);
            } else {
                defaults.insert(kind.clone(), field.value.clone());
            }
            memory
                .agenda_habits
                .retain(|habit| habit["kind"] != kind.as_str());
        }
    }
    // Keep local-only target queries in their existing positions, even when a
    // remote portable query has the same normalized name or was removed.
    memory.saved_queries.retain_mut(|query| {
        if !portable(&query["query"]) {
            return true;
        }
        let k = key(query["name"].as_str().unwrap_or_default());
        if let Some(change) = state.queries.get(&k) {
            if change.value.is_null() {
                return false;
            }
            *query = change.value.clone();
        }
        true
    });
    let mut ordered: Vec<_> = state.queries.iter().collect();
    ordered.sort_unstable_by(|a, b| a.0.encode_utf16().cmp(b.0.encode_utf16()));
    for (k, field) in ordered {
        if memory.saved_queries.len() >= QUERY_LIMIT {
            break;
        }
        if !field.value.is_null()
            && !memory
                .saved_queries
                .iter()
                .any(|q| key(q["name"].as_str().unwrap_or_default()) == *k)
        {
            memory.saved_queries.push(field.value.clone());
        }
    }
    if !memory
        .saved_queries
        .iter()
        .any(|q| key(q["name"].as_str().unwrap_or_default()) == memory.update_focus)
    {
        memory.update_focus.clear();
    }
}

pub(crate) fn restore(inbox: &mut Inbox, state: &State) -> Result<()> {
    let local = Rule::try_from_inbox(inbox)?;
    let mut rule = if let Some(f) = &state.intake {
        Rule::decode_intake(&f.value)?.restore_intake(&local)
    } else {
        local.clone()
    };
    web::restore(inbox, &mut rule, &state.sites)?;
    if rule != local {
        rule.write(inbox)?;
    }
    if let Some(f) = &state.rules {
        let items = ItemRules::stored(&f.value.to_string())?;
        if items != ItemRules::try_from_inbox(inbox)? {
            items.write(inbox)?;
        }
    }
    if !state.defaults.is_empty() || !state.queries.is_empty() {
        let before = InstructionMemory::try_from_inbox(inbox)?;
        let mut updated = before.clone();
        restore_memory(&mut updated, state);
        if updated != before {
            updated.write(inbox)?;
        }
    }
    Ok(())
}
