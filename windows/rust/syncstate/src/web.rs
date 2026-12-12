//! Public discovery recipes are separate from the user's active addresses.
//! An incoming recipe is offered for local verification, never promoted to
//! an active feed or attributed to a publisher solely because it was synced.
use crate::{
    model::*,
    wire::{array, string},
};
use easyddl_domain::Inbox;
use easyddl_rules::{normalize, website_key, Rule, Scope};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use url::Url;
use uuid::Uuid;

const UCAS: &str = "https://bkjy.ucas.edu.cn/";
const NOTICES: &str = "https://www.ucas.ac.cn/tz/index.htm";
const LIMIT: usize = 12;
type Set = BTreeSet<String>;
type Confirmed = BTreeMap<String, Vec<(String, Value)>>;

fn public_url(address: &str) -> Option<Url> {
    if address.len() > 4096 || address.contains(['\\', '\t', '\n', '\r']) {
        return None;
    }
    let u = Url::parse(address).ok()?;
    let host = u.domain()?;
    if u.scheme() != "https"
        || u.port().is_some()
        || u.query().is_some()
        || u.fragment().is_some()
        || !u.username().is_empty()
        || u.password().is_some()
        || !pattern!(
            r"^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})$"
        )
        .is_match(host)
        || pattern!(r"\.(?:localhost|local|internal|lan|home|corp|invalid|test|example|onion)$")
            .is_match(host)
    {
        return None;
    }
    Some(u)
}
fn public_address(raw: &str) -> Option<String> {
    let u = public_url(raw)?;
    let path = u.path();
    if path.contains("//") {
        return None;
    }
    if u.as_str()==NOTICES ||
        pattern!(r"^/(?:(?:blog|news|notice|notices|announcements|updates|release|releases|changelog|rss|atom|feed|feeds)/){0,3}(?:blog|news|notice|notices|announcements|updates|release|releases|changelog|rss|atom|feed|feeds|index)?(?:\.(?:atom|rss|xml|html?))?/?$").is_match(path) ||
        u.domain()==Some("github.com") && pattern!(r"^/[A-Za-z0-9_.-]{1,80}/[A-Za-z0-9_.-]{1,100}/releases(?:\.atom)?/?$").is_match(path){
        Some(u.to_string())
    }else{None}
}
fn valid_key(raw: &str) -> bool {
    public_address(raw).as_deref() == Some(raw)
}
fn publisher(name: &str) -> bool {
    pattern!(r"^[\p{L}\p{N}][\p{L}\p{N} .+&_-]{1,47}$").is_match(name) &&
    !pattern!(r"^(?:官网|官方网站|官方网页|官方博客|官方公告|公开网页|公开公告|网页|网站|博客|版本发布|版本更新|新版本|rss|atom|blog|releases|changelog)$").is_match(name)
}
fn read_scope(v: &Value) -> Result<Scope> {
    let scope: Scope = serde_json::from_value(v.clone()).map_err(|_| INVALID)?;
    scope.validate()?;
    check(!scope.calendar && !scope.kinds.is_empty())?;
    Ok(scope)
}
fn scope_value(scope: &Scope) -> Value {
    let mut v = json!(scope);
    v["kinds"] = json!(KINDS
        .into_iter()
        .filter(|k| scope.kinds.contains(*k))
        .collect::<Vec<_>>());
    v
}
pub(crate) fn candidate(key: &str, v: &Value) -> Result<Value> {
    check(valid_key(key))?;
    if v.is_null() {
        return Ok(Value::Null);
    }
    let name = string(&v["publisher"])?;
    let section = string(&v["section"])?;
    check(publisher(name) && matches!(section, "ANY" | "NEWS" | "BLOG" | "RELEASES" | "NOTICES"))?;
    let scope = read_scope(&v["scope"])?;
    Ok(json!({"publisher":name,"section":section,"scope":scope_value(&scope)}))
}
fn recorded(rule: &Rule, address: &str) -> Option<(String, Value)> {
    let scope = rule.web_scopes.get(address)?;
    if scope.calendar || scope.kinds.is_empty() {
        return None;
    }
    let url = public_url(address)?;
    let named = rule.website_names.get(address);
    if named.is_none() && url.as_str() == UCAS {
        return Some((
            UCAS.into(),
            json!({"publisher":"中国科学院大学本科教育网","section":"ANY","scope":scope_value(scope)}),
        ));
    }
    let named = named?;
    if !rule.verified_websites.contains(address)
        || public_url(&named.discovery_address)?.domain() != url.domain()
    {
        return None;
    }
    let key = public_address(&named.discovery_address)?;
    let value = candidate(
        &key,
        &json!({"publisher":named.publisher,"section":named.section,"scope":scope_value(scope)}),
    )
    .ok()?;
    Some((key, value))
}
fn confirmed(rule: &Rule, feeds: &[String]) -> Confirmed {
    let mut entries = Confirmed::new();
    for address in feeds {
        if let Some((key, recipe)) = recorded(rule, address) {
            entries
                .entry(key)
                .or_default()
                .push((address.clone(), recipe));
        }
    }
    entries
}
fn feeds(inbox: &Inbox) -> Result<Vec<String>> {
    let n = match inbox.get("feeds") {
        "" => 0,
        n => n.parse::<usize>().map_err(|_| INVALID)?,
    };
    check(n <= LIMIT)?;
    (0..n)
        .map(|i| {
            let addr = inbox.get(&format!("feed.{i}"));
            check(!addr.is_empty())?;
            Ok(addr.to_owned())
        })
        .collect()
}
fn waiting(inbox: &Inbox) -> Result<Vec<Value>> {
    if inbox.get("pendingWebsites").is_empty() {
        return Ok(Vec::new());
    }
    let data: Value =
        serde_json::from_str(inbox.get("pendingWebsites")).map_err(|_| "无法读取待接入网页。")?;
    let rows = array(&data)?;
    for row in rows {
        string(&row["address"])?;
    }
    Ok(rows.to_vec())
}
fn remembered(inbox: &Inbox) -> Set {
    inbox
        .get("rememberedPublicWebsites")
        .lines()
        .filter(|s| valid_key(s))
        .take(MAX_SITES)
        .map(str::to_owned)
        .collect()
}
pub(crate) struct Observation {
    pub confirmed: Values,
    present: Set,
    remembered: Set,
    pub origins: BTreeMap<String, String>,
}
impl Observation {
    pub fn changes(&self, known: &Registers, previous: Option<&Values>) -> Values {
        let mut changes = Values::new();
        for (key, recipe) in &self.confirmed {
            if previous.and_then(|p| p.get(key)) != Some(recipe)
                && known.get(key).map(|f| &f.value) != Some(recipe)
            {
                changes.insert(key.clone(), recipe.clone());
            }
        }
        for (key, f) in known {
            if !f.value.is_null()
                && !self.present.contains(key)
                && (self.remembered.contains(key) || previous.is_some_and(|p| p.contains_key(key)))
            {
                changes.insert(key.clone(), Value::Null);
            }
        }
        changes
    }
}
pub(crate) fn capture(inbox: &Inbox, rule: &Rule) -> Result<Observation> {
    let feeds = feeds(inbox)?;
    let active = confirmed(rule, &feeds);
    let remembered = remembered(inbox);
    let mut present: Set = active.keys().cloned().collect();
    let mut confirmed = Values::new();
    let mut origins = BTreeMap::new();
    for (key, rows) in &active {
        if let [(_, recipe)] = rows.as_slice() {
            confirmed.insert(key.clone(), recipe.clone());
        }
        for (address, _) in rows {
            if let Some(url) = public_url(address) {
                origins.insert(website_key(address), url.origin().ascii_serialization());
            }
        }
    }
    for address in &feeds {
        if let Some(key) = public_address(address) {
            present.insert(key);
        }
        if let Some(key) = rule
            .website_names
            .get(address)
            .and_then(|n| public_address(&n.discovery_address))
        {
            present.insert(key);
        }
    }
    for site in waiting(inbox)? {
        let key = string(&site["address"])?;
        present.insert(key.to_string());
        if remembered.contains(key) && !active.contains_key(key) {
            if let Ok(value) = candidate(key, &site) {
                confirmed.entry(key.into()).or_insert(value);
            }
        }
    }
    Ok(Observation {
        confirmed,
        present,
        remembered,
        origins,
    })
}

fn same_publisher(a: &Value, b: &Value) -> bool {
    a["section"] == b["section"]
        && normalize(a["publisher"].as_str().unwrap_or_default())
            == normalize(b["publisher"].as_str().unwrap_or_default())
}

pub(crate) fn restore(inbox: &mut Inbox, rule: &mut Rule, sites: &Registers) -> Result<()> {
    if sites.is_empty() {
        return Ok(());
    }
    let previous = feeds(inbox)?;
    let old_pending = waiting(inbox)?;
    let remembered = remembered(inbox);
    let mut offered = remembered.clone();
    let mut pending = old_pending.clone();
    let mut sources = previous.clone();
    let active = confirmed(rule, &previous);
    for (key, field) in sites {
        if !field.value.is_null() || !offered.contains(key) {
            continue;
        }
        if let Some([(address, _)]) = active.get(key).map(Vec::as_slice) {
            sources.retain(|a| a != address);
            rule.web_scopes.remove(address);
            rule.website_names.remove(address);
            rule.verified_websites.remove(address);
        }
        pending.retain(|site| site["address"] != key.as_str());
    }
    for (key, field) in sites {
        let recipe = &field.value;
        if recipe.is_null() {
            continue;
        }
        if let Some(matches) = active.get(key) {
            if let [(address, local)] = matches.as_slice() {
                if same_publisher(local, recipe) {
                    rule.web_scopes
                        .insert(address.clone(), read_scope(&recipe["scope"])?);
                    offered.insert(key.clone());
                }
            }
            continue;
        }
        if sources
            .iter()
            .any(|a| public_address(a).as_ref() == Some(key))
        {
            continue;
        }
        let pos = pending
            .iter()
            .position(|site| site["address"] == key.as_str());
        if let Some(index) = pos {
            let local = &pending[index];
            if !offered.contains(key)
                || !same_publisher(local, recipe)
                || candidate(key, local).as_ref() == Ok(recipe)
            {
                continue;
            }
        } else if offered.contains(key)
            || !rule.sources.contains("IMPORT")
            || offered.len() >= MAX_SITES
            || sources.len() + pending.len() >= LIMIT
        {
            continue;
        }
        let mut next = recipe.clone();
        next["address"] = json!(key);
        next["id"] = json!(Uuid::new_v4());
        next["attempts"] = json!(0);
        next["next"] = json!(0);
        next["problem"] = json!("");
        if let Some(index) = pos {
            pending[index] = next;
        } else {
            pending.push(next);
        }
        offered.insert(key.clone());
    }
    if sources != previous {
        inbox.set("feeds", sources.len());
        for (i, s) in sources.iter().enumerate() {
            inbox.set(&format!("feed.{i}"), s);
        }
        for i in sources.len()..previous.len() {
            inbox.fields.remove(&format!("feed.{i}"));
        }
    }
    if pending != old_pending {
        inbox.set(
            "pendingWebsites",
            if pending.is_empty() {
                String::new()
            } else {
                Value::Array(pending).to_string()
            },
        );
    }
    if offered != remembered {
        inbox.set(
            "rememberedPublicWebsites",
            offered.into_iter().collect::<Vec<_>>().join("\n"),
        );
    }
    Ok(())
}
