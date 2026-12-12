use crate::{
    net::{source_url, validate},
    pending::{self, Pending},
    MAX_SOURCES, TOO_MANY,
};
use easyddl_domain::Inbox;
use easyddl_rules::{requested, Rule, Scope, Target, KINDS};
use std::collections::BTreeSet;

/// Resolve literal and known public feeds locally. No model or network access.
pub fn discover(instruction: &str, inbox: &Inbox) -> Result<Vec<Target>, String> {
    let targets = requested(instruction, inbox)?;
    if targets.len() > MAX_SOURCES {
        return Err(TOO_MANY.into());
    }
    for target in &targets {
        validate(&target.address)?;
    }
    Ok(targets)
}

/// The order in the settings dialog is also the stable order in plan().
pub fn list(inbox: &Inbox) -> Vec<String> {
    let count = inbox
        .get("feeds")
        .parse::<usize>()
        .unwrap_or_default()
        .min(MAX_SOURCES);
    let mut values = Vec::new();
    for index in 0..count {
        let value = inbox.get(&format!("feed.{index}")).trim();
        if !value.is_empty() && !values.iter().any(|v| v == value) {
            values.push(value.to_owned())
        }
    }
    values
}

fn normalized(addresses: &[String]) -> Result<Vec<String>, String> {
    let mut out = Vec::new();
    let mut seen = BTreeSet::new();
    for raw in addresses {
        if raw.trim().is_empty() {
            continue;
        }
        let valid = validate(raw)?;
        if seen.insert(source_url(&valid)?.to_string()) {
            out.push(valid)
        }
        if out.len() > MAX_SOURCES {
            return Err(TOO_MANY.into());
        }
    }
    Ok(out)
}

/// Update related scope, verification and pending metadata as one operation.
pub(crate) fn commit(
    inbox: &mut Inbox,
    addresses: &[String],
    mut rule: Rule,
    waiting: &[Pending],
) -> Result<(), String> {
    if addresses.len() + waiting.len() > MAX_SOURCES {
        return Err(TOO_MANY.into());
    }
    let encoded = pending::encode(waiting)?;
    rule.web_scopes
        .retain(|address, _| addresses.contains(address));
    rule.verified_websites
        .retain(|address| addresses.contains(address));
    rule.website_names
        .retain(|address, _| addresses.contains(address));
    rule.write(inbox)?;
    inbox.fields.retain(|name, _| {
        !name
            .strip_prefix("feed.")
            .is_some_and(|suffix| suffix.parse::<usize>().is_ok())
    });
    inbox.set("feeds", addresses.len());
    for (i, source) in addresses.iter().enumerate() {
        inbox.set(&format!("feed.{i}"), source)
    }
    inbox.set("pendingWebsites", encoded);
    Ok(())
}

/// The multiline settings editor preserves pause state and per-address filters.
pub fn replace(inbox: &mut Inbox, addresses: &[String]) -> Result<(), String> {
    let active = normalized(addresses)?;
    let mut waiting = pending::decode(inbox)?;
    waiting.retain(|p| !active.iter().any(|v| pending::equivalent(v, &p.address)));
    let rule = Rule::try_from_inbox(inbox)?;
    commit(inbox, &active, rule, &waiting)
}

/// Explicitly attach a website or a calendar. A calendar has its own schedule
/// scope, independent of whether the user currently enabled general web intake.
pub fn add(inbox: &mut Inbox, address: &str, calendar: bool) -> Result<(), String> {
    let address = validate(address)?;
    let mut active = list(inbox);
    let mut rule = Rule::try_from_inbox(inbox)?;
    if let Some(saved) = active.iter().find(|v| pending::equivalent(v, &address)) {
        if rule.calendar_feed(saved) != calendar {
            return Err("此地址已有其他汇入范围，请核对网页或日历地址。".into());
        }
        return Ok(());
    }
    active.push(address.clone());
    if calendar {
        rule.web_scopes.insert(
            address.clone(),
            Scope {
                calendar: true,
                ..Scope::new(&["SCHEDULE"])
            },
        );
    } else {
        rule.sources.insert("IMPORT".into());
        if rule.for_source("IMPORT").kinds.is_empty() {
            rule.web_scopes.insert(address.clone(), Scope::new(KINDS));
        }
    }
    let mut waiting = pending::decode(inbox)?;
    waiting.retain(|p| !pending::equivalent(&p.address, &address));
    commit(inbox, &active, rule, &waiting)?;
    if calendar {
        inbox.fields.remove("calendarAddressPending");
    }
    Ok(())
}

pub fn remove(inbox: &mut Inbox, address: &str) -> Result<(), String> {
    let mut active = list(inbox);
    let saved = active.len();
    active.retain(|v| !pending::equivalent(v, address));
    if saved == active.len() {
        return Err("这条网页源已改变，请重新打开网页汇入设置。".into());
    }
    replace(inbox, &active)
}
