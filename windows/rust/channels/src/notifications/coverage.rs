use super::Target;
use crate::{apps::Binding, common::*};
use easyddl_rules::{application_key, Rule};
use easyddl_store::atomic_write;
use std::{
    path::{Path, PathBuf},
    sync::Mutex,
};

static LOCK: Mutex<()> = Mutex::new(());

/// System notifications contain a display label, not verified group evidence.
/// A group-specific capture must use the targeted reader instead.
pub fn toast_scope(rule: &Rule, source: &str) -> bool {
    if !CHATS.contains(&source) {
        return false;
    }
    let range = rule.for_source(source);
    range.sources.contains(source)
        && !range.kinds.is_empty()
        && rule.groups(source).is_empty()
        && !rule.has_exclusive_chat_scope(source)
        && !(source == "QQ"
            && rule.current_qq_courses
            && range.kinds.len() == 1
            && range.kinds.contains("HOMEWORK"))
}

fn append(scope: &mut String, route: &Rule, source: &str) {
    let sources = if route.sources.contains(source) {
        source
    } else {
        ""
    };
    scope.push_str(&format!(
        "\n[{sources}]\n{}\n{}\n{}\n{}\n{}\n{}",
        kind_set(&route.kinds),
        route.keywords.join("\t"),
        route.excluded_keywords.join("\t"),
        route.topic_keywords.join("\t"),
        route.groups(source).join("\t"),
        route.current_qq_courses
    ));
    if route.require_all_keywords {
        scope.push_str("\nall-keywords");
    }
}

/// Wire-compatible NotificationReplay.scope for persisted Java coverage.
pub fn notification_scope(rule: &Rule, source: &str) -> String {
    if !CHATS.contains(&source) || !rule.uses_source(source) {
        return String::new();
    }
    let mut text = source.to_owned();
    append(&mut text, &rule.for_source(source), source);
    for addition in rule.chat_additions.iter().filter(|a| a.source == source) {
        let filter = &addition.scope;
        text.push_str(&format!(
            "\n{}\n{}\n{}\n{}\n{}\n{}",
            addition.exclusive,
            addition.groups.join("\t"),
            kind_set(&filter.kinds),
            filter.keywords.join("\t"),
            filter.excluded_keywords.join("\t"),
            filter.topic_keywords.join("\t")
        ));
        if addition.requires_course_match {
            text.push_str("\ncurrent-course");
        }
        if filter.require_all_keywords {
            text.push_str("\nall-keywords");
        }
    }
    text.push('\n');
    text.push_str(&rule.excluded_keywords.join("\t"));
    hash(&text)
}

pub(super) fn application_scope(rule: &Rule, binding: &Binding, kind: &str) -> String {
    let kind = if kind.is_empty() { "null" } else { kind };
    let mut text = format!(
        "{}\n{}\n{}\n{}",
        application_key(&binding.identity),
        kind,
        rule.excluded_keywords.join("\t"),
        binding.label
    );
    append(&mut text, &binding.route(rule), "APP");
    hash(&text)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Outcome {
    Checked,
    Partial,
    Unavailable,
}

impl Outcome {
    fn name(self) -> &'static str {
        match self {
            Self::Checked => "CHECKED",
            Self::Partial => "PARTIAL",
            Self::Unavailable => "UNAVAILABLE",
        }
    }
    fn parse(name: &str) -> Option<Self> {
        match name {
            "CHECKED" => Some(Self::Checked),
            "PARTIAL" => Some(Self::Partial),
            "UNAVAILABLE" => Some(Self::Unavailable),
            _ => None,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Check {
    pub(super) at: i64,
    pub(super) outcome: Outcome,
    pub(super) readable: usize,
    pub(super) added: usize,
}

impl Check {
    fn body_time(&self) -> i64 {
        if self.outcome == Outcome::Unavailable || self.readable == 0 {
            0
        } else {
            self.at
        }
    }
    pub(super) fn describe(&self) -> String {
        let at = date(self.at);
        let line = match self.outcome {
            Outcome::Checked => "重读系统保留通知",
            Outcome::Partial => "已重读部分系统通知",
            Outcome::Unavailable => return format!("上次暂未能读取系统保留的通知 · {at}"),
        };
        format!(
            "{line} · {at} · 有正文 {} 条 · 新增来源 {} 条",
            self.readable, self.added
        )
    }
}

#[derive(Default, Clone, Debug, PartialEq, Eq)]
pub(super) struct Coverage {
    pub(super) latest: Option<Check>,
    pub(super) last_body: i64,
}

impl Coverage {
    fn parse(raw: &str, scope: &str) -> Option<Self> {
        let mut lines = raw.lines();
        let fields: Vec<_> = lines.next()?.split('\t').collect();
        if fields.first().copied() != Some(scope) || scope.is_empty() {
            return None;
        }
        let body = |s: &str| s.parse::<i64>().unwrap_or(0).max(0);
        if fields.len() == 2 {
            let last_body = body(fields[1]);
            return (last_body > 0).then_some(Self {
                latest: None,
                last_body,
            });
        }
        if !matches!(fields.len(), 5 | 6) {
            return None;
        }
        let check = Check {
            at: fields[1].parse().ok()?,
            outcome: Outcome::parse(fields[2])?,
            readable: fields[3].parse().ok()?,
            added: fields[4].parse().ok()?,
        };
        if check.at <= 0 || check.added > check.readable {
            return None;
        }
        let last_body = body(
            fields
                .get(5)
                .copied()
                .or_else(|| lines.next())
                .unwrap_or_default(),
        )
        .max(check.body_time());
        Some(Self {
            latest: Some(check),
            last_body,
        })
    }

    fn serialize(&self, scope: &str) -> String {
        if let Some(check) = &self.latest {
            format!(
                "{scope}\t{}\t{}\t{}\t{}\n{}",
                check.at,
                check.outcome.name(),
                check.readable,
                check.added,
                self.last_body
            )
        } else {
            format!("{scope}\t{}", self.last_body)
        }
    }

    fn file(dir: &Path, target: &Target) -> PathBuf {
        if target.app.is_some() {
            dir.join(format!(
                "application-notification-replay-{}.txt",
                application_key(&target.id)
            ))
        } else {
            dir.join(format!(
                "notification-replay-{}.txt",
                target.id.to_ascii_lowercase()
            ))
        }
    }

    pub(super) fn read(dir: &Path, target: &Target) -> Self {
        if !target.kind.is_empty() {
            return Self::default();
        }
        read_small(&Self::file(dir, target), 4096)
            .and_then(|s| Self::parse(&s, &target.scope))
            .unwrap_or_default()
    }

    pub(super) fn remember(
        dir: &Path,
        target: &Target,
        check: Option<Check>,
        body: i64,
    ) -> Result<(), String> {
        if !target.kind.is_empty() || target.scope.is_empty() {
            return Ok(());
        }
        let _guard = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let mut coverage = Self::read(dir, target);
        let mut changed = false;
        let mut latest_body = body;
        if let Some(check) = check.filter(|c| c.at > 0 && c.added <= c.readable) {
            latest_body = latest_body.max(check.body_time());
            if coverage
                .latest
                .as_ref()
                .is_none_or(|previous| previous.at <= check.at)
            {
                coverage.latest = Some(check);
                changed = true;
            }
        }
        if coverage.last_body < latest_body {
            coverage.last_body = latest_body;
            changed = true;
        }
        if changed {
            atomic_write(
                &Self::file(dir, target),
                coverage.serialize(&target.scope).as_bytes(),
            )
            .map_err(|_| "无法保存通知补查记录。")?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests;
