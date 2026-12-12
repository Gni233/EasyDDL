//! Keyword feedback stores only digests and timestamps. A suggestion requires
//! three distinct items in one scope and never changes a rule by itself.
use crate::{
    apps::{bindings, change_bindings, Binding, Change},
    common::*,
};
use easyddl_course_links::compact;
use easyddl_domain::{Inbox, Input};
use easyddl_ingest::{Candidate, Probe};
use easyddl_rules::{Exclusion, Rule};
use easyddl_store::atomic_write;
use serde_json::json;
use std::{
    collections::{BTreeMap, BTreeSet},
    path::Path,
    sync::Mutex,
};

const WINDOW: i64 = 7 * 24 * 60 * 60 * 1000;
const MAX_EVENTS: usize = 256;
const MAX_KEPT: usize = 128;
const FILE: &str = "intake-feedback.txt";
const CHANGED: &str = "原有汇入范围已变化，请重新核对。";
static LOCK: Mutex<()> = Mutex::new(());

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Suggestion {
    pub source: String,
    pub identity: String,
    pub kind: String,
    pub message: String,
    pub preview: String,
    signature: String,
    binding: Option<Binding>,
}

#[derive(Clone)]
struct Target {
    source: String,
    identity: String,
    kind: String,
    label: String,
    rule: Rule,
    binding: Option<Binding>,
}

impl Target {
    fn signature(&self) -> String {
        let name = if self.source == "APP" {
            self.identity.clone()
        } else {
            compact(&self.identity)
        };
        let s = &self.rule;
        let serialized = json!([
            self.source,
            name,
            self.kind,
            ordered_kinds(&s.kinds),
            s.keywords,
            s.excluded_keywords,
            s.topic_keywords,
            s.require_all_keywords
        ]);
        hash(&serialized.to_string())
    }

    fn app(binding: &Binding, rule: &Rule, kind: &str) -> Self {
        Self {
            source: "APP".into(),
            identity: binding.identity.clone(),
            kind: kind.to_owned(),
            label: binding.label.clone(),
            rule: binding.route(rule),
            binding: Some(binding.clone()),
        }
    }

    fn chat(full: &Rule, source: &str, group: &str, kind: &str) -> Option<Self> {
        if !CHATS.contains(&source) || group.trim().is_empty() || kind == "HOMEWORK" {
            return None;
        }
        let mut routes = full
            .chat_routes_for_group(source, group)
            .into_iter()
            .filter(|r| r.kinds.contains(kind));
        let rule = routes.next()?;
        if routes.next().is_some()
            || !rule.require_all_keywords
            || !rule
                .groups(source)
                .iter()
                .any(|s| compact(s) == compact(group))
        {
            return None;
        }
        Some(Self {
            source: source.into(),
            identity: group.to_owned(),
            kind: kind.into(),
            label: format!("{}群「{group}」", chat_label(source)),
            rule,
            binding: None,
        })
    }

    fn suggest(self, missing: &str) -> Option<Suggestion> {
        let word = self
            .rule
            .keywords
            .iter()
            .find(|w| hash(&normalize(w)) == missing)?;
        let mut scope = self
            .binding
            .as_ref()
            .map_or_else(|| self.rule.filter_scope(), |b| b.scope.clone());
        let before = scope.summary();
        scope.require_all_keywords = false;
        let after = scope.summary();
        let name = kind_label(&self.kind);
        Some(Suggestion {
            message: format!(
                "{} · 近期三条{name}都缺少「{word}」，按当前规则跳过。",
                self.label
            ),
            preview: format!("{} · {name}\n目前 · {before}\n拟用 · {after}", self.label),
            signature: self.signature(),
            source: self.source,
            identity: self.identity,
            kind: self.kind,
            binding: self.binding,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Signal {
    scope: String,
    item: String,
    missing: String,
    at: i64,
}

fn signal(target: Target, candidate: &Candidate, input: &Input, included: bool) -> Option<Signal> {
    let rule = &target.rule;
    if candidate.is_change || !rule.require_all_keywords || rule.keywords.len() < 2 {
        return None;
    }
    let original = &input.evidence;
    let missing = if included {
        String::new()
    } else {
        let decision = rule.admission(
            &target.source,
            &candidate.kind,
            &original.origin,
            &original.body,
            "",
        );
        if decision.exclusion != Some(Exclusion::RequiredWord) {
            return None;
        }
        let searchable = normalize(&format!("{}\n{}", original.origin, original.body));
        let mut absent = rule
            .keywords
            .iter()
            .filter(|w| !searchable.contains(&normalize(w)));
        let first = absent.next()?;
        if absent.next().is_some() {
            return None;
        }
        hash(&normalize(first))
    };
    let identity = if candidate.key.is_empty() {
        &candidate.title
    } else {
        &candidate.key
    };
    if identity.trim().is_empty() {
        return None;
    }
    Some(Signal {
        scope: target.signature(),
        item: hash(&normalize(identity)),
        missing,
        at: original.time,
    })
}

pub(crate) fn chat(full: &Rule, input: &Input, result: &Probe) -> Option<Signal> {
    let candidate = result.candidate.as_ref()?;
    let original = &input.evidence;
    let target = Target::chat(full, &original.channel, &original.origin, &candidate.kind)?;
    signal(target, candidate, input, result.included)
}

pub(crate) fn application(
    binding: &Binding,
    full: &Rule,
    input: &Input,
    candidate: &Candidate,
    included: bool,
) -> Option<Signal> {
    signal(
        Target::app(binding, full, &candidate.kind),
        candidate,
        input,
        included,
    )
}

#[derive(Default)]
struct Observations {
    events: Vec<Signal>,
    kept: BTreeMap<String, i64>,
}

fn recent(at: i64, stamp: i64) -> bool {
    at > 0 && at <= stamp && at >= stamp.saturating_sub(WINDOW)
}

impl Observations {
    fn read(dir: &Path, stamp: i64) -> Self {
        let mut state = Self::default();
        let Some(raw) = read_small(&dir.join(FILE), 80_000) else {
            return state;
        };
        for line in raw.lines() {
            let values = line.splitn(5, '\t').collect::<Vec<_>>();
            let Some(at) = values
                .last()
                .and_then(|s| s.parse::<i64>().ok())
                .filter(|&at| recent(at, stamp))
            else {
                continue;
            };
            match values.as_slice() {
                ["keep", scope, _] if digest_valid(scope) => {
                    let previous = state.kept.entry((*scope).to_owned()).or_default();
                    *previous = (*previous).max(at);
                }
                [scope, item, missing, _]
                    if digest_valid(scope)
                        && digest_valid(item)
                        && (missing.is_empty() || digest_valid(missing))
                        && !state
                            .events
                            .iter()
                            .any(|r| r.scope == *scope && r.item == *item) =>
                {
                    state.events.push(Signal {
                        scope: (*scope).to_owned(),
                        item: (*item).to_owned(),
                        missing: (*missing).to_owned(),
                        at,
                    });
                }
                _ => {}
            }
        }
        state
    }

    fn write(mut self, dir: &Path) -> Result<(), String> {
        if !dir.is_dir() {
            return Err("无法保存范围核对记录。".into());
        }
        self.events.sort_by_key(|row| std::cmp::Reverse(row.at));
        let mut kept = self.kept.into_iter().collect::<Vec<_>>();
        kept.sort_by_key(|row| std::cmp::Reverse(row.1));
        let mut text = String::new();
        for row in self.events.into_iter().take(MAX_EVENTS) {
            text.push_str(&format!(
                "{}\t{}\t{}\t{}\n",
                row.scope, row.item, row.missing, row.at
            ));
        }
        for (scope, at) in kept.into_iter().take(MAX_KEPT) {
            text.push_str(&format!("keep\t{scope}\t{at}\n"));
        }
        atomic_write(&dir.join(FILE), text.as_bytes())
    }

    fn include(&mut self, signal: Signal, stamp: i64) -> bool {
        let kept_at = *self.kept.get(&signal.scope).unwrap_or(&0);
        if !recent(signal.at, stamp) || signal.at <= kept_at {
            return false;
        }
        if let Some(previous) = self
            .events
            .iter_mut()
            .find(|old| old.scope == signal.scope && old.item == signal.item)
        {
            if previous.at >= signal.at
                || previous.missing == signal.missing
                || previous.at <= kept_at && !signal.missing.is_empty()
            {
                return false;
            }
            *previous = signal;
        } else {
            self.events.push(signal);
        }
        true
    }
}

pub(crate) fn observe(dir: &Path, incoming: Vec<Signal>, stamp: i64) -> Result<(), String> {
    if incoming.is_empty() {
        return Ok(());
    }
    let _lock = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut state = Observations::read(dir, stamp);
    let mut changed = false;
    for event in incoming {
        changed |= state.include(event, stamp);
    }
    if changed {
        state.write(dir)?;
    }
    Ok(())
}

pub fn keep(dir: &Path, suggestion: &Suggestion, stamp: i64) -> Result<(), String> {
    let _lock = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let mut state = Observations::read(dir, stamp);
    let kept = state.kept.entry(suggestion.signature.clone()).or_default();
    *kept = stamp.max(*kept);
    state.write(dir)
}

pub fn suggestion(dir: &Path, inbox: &Inbox, stamp: i64) -> Option<Suggestion> {
    suggestion_for(dir, inbox, "", "", "", stamp)
}

pub fn suggestion_for(
    dir: &Path,
    inbox: &Inbox,
    source: &str,
    identity: &str,
    kind: &str,
    stamp: i64,
) -> Option<Suggestion> {
    let mut state = Observations::read(dir, stamp);
    state
        .events
        .retain(|row| row.at > *state.kept.get(&row.scope).unwrap_or(&0));
    if state.events.len() < 3 {
        return None;
    }
    state.events.sort_by_key(|row| std::cmp::Reverse(row.at));
    let full = Rule::try_from_inbox(inbox).ok()?;
    let mut targets = Vec::new();
    if source.is_empty() || source == "APP" {
        for binding in bindings(inbox)
            .unwrap_or_default()
            .values()
            .filter(|b| b.scope.require_all_keywords)
        {
            for typed in ordered_kinds(&binding.scope.kinds) {
                targets.push(Target::app(binding, &full, typed));
            }
        }
    }
    for channel in CHATS
        .into_iter()
        .filter(|s| source.is_empty() || source == *s)
    {
        let groups: BTreeSet<_> = full
            .chat_routes(channel)
            .into_iter()
            .flat_map(|r| r.groups(channel).to_vec())
            .collect();
        for group in groups {
            for category in KINDS {
                if let Some(target) = Target::chat(&full, channel, &group, category) {
                    targets.push(target);
                }
            }
        }
    }
    let mut best = None;
    let mut latest = 0;
    for target in targets {
        if !kind.is_empty() && kind != target.kind {
            continue;
        }
        if !identity.is_empty()
            && (if target.source == "APP" {
                identity != target.identity
            } else {
                compact(identity) != compact(&target.identity)
            })
        {
            continue;
        }
        let signature = target.signature();
        let mut recent = state.events.iter().filter(|r| r.scope == signature).take(3);
        let Some(first) = recent
            .next()
            .filter(|r| r.at > latest && !r.missing.is_empty())
        else {
            continue;
        };
        if recent.filter(|r| r.missing == first.missing).count() != 2 {
            continue;
        }
        if let Some(suggestion) = target.suggest(&first.missing) {
            best = Some(suggestion);
            latest = first.at;
        }
    }
    best
}

/// Call only after showing the preview. The same route must still be active.
pub fn apply_suggestion(inbox: &mut Inbox, suggestion: &Suggestion) -> Result<(), String> {
    let mut rule = Rule::try_from_inbox(inbox)?;
    let kind = &suggestion.kind;
    if let Some(old) = &suggestion.binding {
        if Target::app(old, &rule, kind).signature() != suggestion.signature {
            return Err(CHANGED.into());
        }
        let mut after = old.clone();
        after.scope.require_all_keywords = false;
        change_bindings(
            inbox,
            &[Change {
                before: Some(old.clone()),
                after: Some(after),
            }],
        )
    } else {
        let target = Target::chat(&rule, &suggestion.source, &suggestion.identity, kind)
            .filter(|t| t.signature() == suggestion.signature)
            .ok_or(CHANGED)?;
        rule.filter_group(
            &target.source,
            &target.identity,
            &BTreeSet::from([kind.clone()]),
            Some(&target.rule.keywords),
            false,
            &[],
        )?;
        rule.write(inbox)
    }
}

#[cfg(test)]
mod tests;
