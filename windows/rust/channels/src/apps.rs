//! Confirmed application scopes live in the inbox. Local query aliases and
//! the Windows applications catalog never leave this device.
use crate::{
    commands::{local_scope, AppRequest},
    common::*,
};
use easyddl_domain::Inbox;
use easyddl_rules::{Rule, Scope};
use easyddl_store::atomic_write;
use serde_json::{json, Value};
use std::{
    collections::{BTreeMap, BTreeSet},
    path::Path,
};

const BINDINGS: &str = "application.bindings";
const NAMES: &str = "application.names";
const LINKS: &str = "application-query-links.json";
const INVALID: &str = "应用通知范围无效。";
const CHANGED: &str = "应用范围已变化，请重新核对。";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct App {
    pub identity: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Binding {
    pub identity: String,
    pub label: String,
    pub scope: Scope,
}

impl Binding {
    fn validate(&self) -> Result<(), String> {
        if !valid_identity(&self.identity)
            || !valid(&self.label, 120)
            || self.scope.calendar
            || self.scope.require_all_keywords && self.scope.keywords.is_empty()
        {
            return Err(INVALID.into());
        }
        self.scope.validate()
    }
    pub(crate) fn route(&self, rule: &Rule) -> Rule {
        Rule::from_scope("APP", self.scope.clone(), rule.excluded_keywords.clone())
            .for_source("APP")
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Change {
    pub before: Option<Binding>,
    pub after: Option<Binding>,
}

impl Change {
    pub fn summary(&self) -> String {
        match (&self.before, &self.after) {
            (Some(old), Some(next)) => format!(
                "目前 · {}\n拟用 · {}",
                old.scope.summary(),
                next.scope.summary()
            ),
            (Some(before), None) => {
                format!("停止汇入「{}」 · {}", before.label, before.scope.summary())
            }
            (None, Some(next)) => next.scope.summary(),
            (None, None) => String::new(),
        }
    }
}

pub fn valid_identity(identity: &str) -> bool {
    valid(identity, 512)
}

pub fn built_in(label: &str) -> bool {
    matches!(
        normalize(label).as_str(),
        "easyddl"
            | "轻松汇"
            | "qq"
            | "tim"
            | "微信"
            | "wechat"
            | "weixin"
            | "学习通"
            | "超星"
            | "超星学习通"
            | "国科大在线"
    )
}

pub fn installed(rows: Vec<(String, String)>) -> Vec<App> {
    let mut seen = BTreeSet::new();
    rows.into_iter()
        .filter_map(|(id, label)| {
            let identity = id.to_lowercase();
            let name = label.trim().to_owned();
            if !valid_identity(&identity)
                || identity.starts_with("easyddl.workbench_")
                || !valid(&name, 120)
                || built_in(&name)
                || !seen.insert(identity.clone())
            {
                return None;
            }
            Some(App { identity, name })
        })
        .collect()
}

/// Enumerates the local Start menu on the caller's worker thread.
pub fn catalog() -> Result<Vec<App>, String> {
    easyddl_osbridge::installed_apps().map(installed)
}

pub fn matching(apps: &[App], requested: &str) -> Vec<App> {
    let id = requested.trim().to_lowercase();
    if let Some(app) = apps.iter().find(|app| app.identity == id) {
        return vec![app.clone()];
    }
    let name = normalize(requested);
    apps.iter()
        .filter(|a| normalize(&a.name) == name)
        .cloned()
        .collect()
}

pub fn bindings(inbox: &Inbox) -> Result<BTreeMap<String, Binding>, String> {
    let stored = inbox.get(BINDINGS);
    if stored.trim().is_empty() {
        return Ok(BTreeMap::new());
    }
    if stored.len() > 512_000 {
        return Err("无法读取应用通知范围。".into());
    }
    let json: Value = serde_json::from_str(stored).map_err(|_| "无法读取应用通知范围。")?;
    let mut out = BTreeMap::new();
    for (identity, entry) in json.as_object().ok_or(INVALID)? {
        let label = entry
            .get("label")
            .and_then(Value::as_str)
            .ok_or(INVALID)?
            .to_owned();
        let binding = Binding {
            identity: identity.clone(),
            label,
            scope: Scope::from_json(entry.get("scope").ok_or(INVALID)?)?,
        };
        binding.validate()?;
        out.insert(identity.clone(), binding);
    }
    Ok(out)
}

pub fn known_names(inbox: &Inbox) -> BTreeMap<String, String> {
    let mut names = BTreeMap::new();
    if let Ok(Value::Object(values)) = serde_json::from_str(inbox.get(NAMES)) {
        for (key, value) in values {
            if let Some(label) = value
                .as_str()
                .filter(|label| valid_identity(&key) && valid(label, 120))
            {
                names.insert(key, label.to_owned());
            }
        }
    }
    if let Ok(loaded) = bindings(inbox) {
        names.extend(loaded.into_iter().map(|(id, b)| (id, b.label)));
    }
    names
}

/// Applies all confirmed changes to the in-memory inbox or none if any
/// previous binding is stale. The owner commits the inbox once.
pub fn change_bindings(inbox: &mut Inbox, changes: &[Change]) -> Result<(), String> {
    if changes.is_empty() {
        return Ok(());
    }
    let mut active = bindings(inbox)?;
    let mut names = known_names(inbox);
    let mut seen = BTreeSet::new();
    for change in changes {
        let id = &change
            .after
            .as_ref()
            .or(change.before.as_ref())
            .ok_or(CHANGED)?
            .identity;
        if !seen.insert(id.to_lowercase()) || active.get(id) != change.before.as_ref() {
            return Err(CHANGED.into());
        }
        if let Some(binding) = &change.after {
            binding.validate()?;
            if binding.identity != binding.identity.to_lowercase()
                || built_in(&binding.label)
                || id.starts_with("easyddl.workbench_")
            {
                return Err(INVALID.into());
            }
            names.insert(id.clone(), binding.label.clone());
            active.insert(id.clone(), binding.clone());
        } else {
            active.remove(id);
        }
    }
    let mut stored = serde_json::Map::new();
    for (identity, binding) in active {
        stored.insert(
            identity,
            json!({"label":binding.label,"scope":binding.scope.json()}),
        );
    }
    let json = Value::Object(stored).to_string();
    if json.len() > 512_000 {
        return Err("应用通知范围过多，请减少应用数量。".into());
    }
    inbox.set(BINDINGS, json);
    inbox.set(NAMES, json!(names).to_string());
    Ok(())
}

pub fn query_links(dir: &Path) -> BTreeMap<String, String> {
    let mut links = BTreeMap::new();
    if let Some(Value::Object(entries)) =
        read_small(&dir.join(LINKS), 512_000).and_then(|raw| serde_json::from_str(&raw).ok())
    {
        for (key, id) in entries {
            if let Some(value) = id
                .as_str()
                .filter(|s| digest_valid(&key) && valid_identity(s))
            {
                links.insert(key, value.to_owned());
            }
        }
    }
    links
}

/// A blank identity restores automatic matching by name.
pub fn link_query(
    dir: &Path,
    inbox: &Inbox,
    intent_key: &str,
    identity: &str,
) -> Result<(), String> {
    if !digest_valid(intent_key)
        || !identity.is_empty() && !known_names(inbox).contains_key(identity)
    {
        return Err("请从本机已确认的应用中选择。".into());
    }
    let mut updated = query_links(dir);
    if identity.is_empty() {
        updated.remove(intent_key);
    } else {
        updated.insert(intent_key.to_owned(), identity.to_owned());
    }
    atomic_write(&dir.join(LINKS), json!(updated).to_string().as_bytes())
}

pub fn prepare_apps(
    inbox: &Inbox,
    apps: &[App],
    requests: &[AppRequest],
) -> Result<Vec<Change>, String> {
    prepare_apps_with(inbox, apps, requests, |request, _| {
        Err(format!(
            "「{}」 · 请说明要收录的类别或主题，例如「报名通知」或「审批通知」。",
            request.name
        ))
    })
}

/// The optional model callback receives only an unresolved source's request
/// and existing scope. It cannot supply an application identity.
pub fn prepare_apps_with(
    inbox: &Inbox,
    apps: &[App],
    requests: &[AppRequest],
    mut resolve: impl FnMut(&AppRequest, Option<&Scope>) -> Result<Scope, String>,
) -> Result<Vec<Change>, String> {
    let active = bindings(inbox)?;
    let mut selected = Vec::new();
    let mut identities = BTreeSet::new();
    let requests: Vec<_> = requests.iter().filter(|r| !r.dedicated()).collect();
    let candidates: Vec<_> = requests.iter().map(|r| matching(apps, &r.name)).collect();
    if !requests.iter().any(|r| r.explicit) && candidates.iter().all(Vec::is_empty) {
        return Ok(vec![]);
    }
    for (request, choices) in requests.into_iter().zip(&candidates) {
        match choices.as_slice() {
            [] => return Err(format!("开始菜单里找不到应用「{}」。", request.name)),
            [app] => {
                if !identities.insert(&app.identity) {
                    return Err(format!("请把「{}」的条件写在同一段。", app.name));
                }
                selected.push((request, app));
            }
            _ => {
                return Err(format!(
                    "「{}」有同名应用，请用应用标识指定。{}",
                    request.name,
                    choices
                        .iter()
                        .map(|a| a.identity.as_str())
                        .collect::<Vec<_>>()
                        .join("、")
                ))
            }
        }
    }
    selected
        .into_iter()
        .map(|(request, app)| {
            let before = active.get(&app.identity).cloned();
            let existing = before.as_ref().map(|b| &b.scope);
            let scope = if let Some(local) = local_scope(&request.filters, existing) {
                local
            } else {
                let proposed = resolve(request, existing)?;
                if proposed.kinds.contains("OTHER")
                    && proposed.keywords.is_empty()
                    && proposed.topic_keywords.is_empty()
                    && !["全部通知", "所有通知", "不限关键词"]
                        .iter()
                        .any(|s| request.filters.contains(s))
                {
                    return Err("请给出要收录的主题或关键词。".into());
                }
                proposed
            };
            let after = Binding {
                identity: app.identity.clone(),
                label: app.name.clone(),
                scope,
            };
            after.validate()?;
            Ok(Change {
                before,
                after: Some(after),
            })
        })
        .collect()
}

/// Worker-only fallback. The caller decides when a remote model is allowed.
/// Only clauses that cannot be understood locally are sent for scope editing.
pub fn prepare_apps_model(
    inbox: &Inbox,
    apps: &[App],
    requests: &[AppRequest],
    model: &easyddl_model::DesktopModel,
    config: &easyddl_model::Configuration,
) -> Result<Vec<Change>, String> {
    let memory = easyddl_rules::InstructionMemory::from_inbox(inbox);
    prepare_apps_with(inbox, apps, requests, |request, scope| {
        model.app_notice_scope(config, &request.filters, scope, &memory)
    })
}

impl From<easyddl_model::AppRequest> for AppRequest {
    fn from(r: easyddl_model::AppRequest) -> Self {
        Self {
            name: r.name,
            filters: r.filters,
            explicit: r.explicit,
            clause: r.clause,
        }
    }
}

#[cfg(test)]
mod tests;
