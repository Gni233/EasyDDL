//! Local admission rules, display rules and confirmation-only instruction plans.
//!
//! Parsing never opens a source or starts a listener. Changes are made only to
//! the caller's in-memory inbox, so it can save the whole operation atomically.

macro_rules! pattern {
    ($pattern:literal) => {{
        static RE: std::sync::LazyLock<regex::Regex> =
            std::sync::LazyLock::new(|| regex::Regex::new($pattern).expect("static rule pattern"));
        &*RE
    }};
}

mod actions;
mod address;
mod chat;
mod codec;
mod compiler;
mod grammar;
mod intake;
mod items;
mod memory;
mod plan;
mod processing;
mod title;
mod web;

pub use actions::{ActionRemoval, ActionType, PreviewItem};
pub use chat::RememberedGroup;
pub use compiler::{intake_targets, preview};
pub use easyddl_course_links::{compact, group_key, Roster as CourseRoster};
pub use grammar::adjust_scope;
pub use intake::*;
pub use items::*;
pub use memory::*;
pub use plan::*;
pub use processing::{app_scope, parse_reminder_leads};
pub use title::*;
pub use web::*;

use easyddl_course_links::hash;
use std::collections::BTreeSet;
use unicode_normalization::UnicodeNormalization;

/// Same NFKC case-insensitive comparison used by the Android client.
pub fn normalize(text: &str) -> String {
    text.nfkc().collect::<String>().trim().to_lowercase()
}

pub fn conversation_key(source: &str, identity: &str) -> String {
    if !matches!(source, "WECHAT" | "QQ") || identity.trim().is_empty() {
        return String::new();
    }
    hash(&format!("agenda-conversation\n{source}\n{identity}"))
}

pub fn website_key(address: &str) -> String {
    if address.trim().is_empty() {
        String::new()
    } else {
        hash(&format!("web-source\n{address}"))
    }
}

pub fn application_key(identity: &str) -> String {
    if identity.is_empty() {
        String::new()
    } else {
        hash(&format!("agenda-application\n{identity}"))
    }
}

fn width(s: &str) -> usize {
    s.encode_utf16().count()
}

fn checked_text(text: &str, min: usize, max: usize) -> bool {
    !text.trim().is_empty()
        && (min..=max).contains(&width(text))
        && !text.chars().any(char::is_control)
}

fn unique_push<T: PartialEq>(values: &mut Vec<T>, value: T) {
    if !values.contains(&value) {
        values.push(value);
    }
}

fn merge_words(existing: &[String], more: &[String]) -> Vec<String> {
    let mut result = existing.to_vec();
    let mut seen: BTreeSet<_> = result.iter().map(|s| normalize(s)).collect();
    for word in more {
        if seen.insert(normalize(word)) {
            result.push(word.clone());
        }
    }
    result
}

fn set(names: &[&str]) -> BTreeSet<String> {
    names.iter().map(|s| s.to_string()).collect()
}

fn ordered<'a>(names: &BTreeSet<String>, order: &'a [&'a str]) -> Vec<&'a str> {
    order
        .iter()
        .copied()
        .filter(|s| names.contains(*s))
        .collect()
}

fn extra<'a>(input: &'a easyddl_domain::Input, key: &str) -> &'a str {
    input
        .extra
        .get(key)
        .or_else(|| input.evidence.extra.get(key))
        .map(String::as_str)
        .unwrap_or_default()
}

pub(crate) fn links() -> &'static regex::Regex {
    pattern!(r#"(?i)https?://[^\s<>「」『』“”"，。；、！？]+"#)
}

pub(crate) fn without_links(raw: &str) -> String {
    links().replace_all(raw, " ").into_owned()
}
