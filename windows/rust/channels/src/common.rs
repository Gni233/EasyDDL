use base64::{engine::general_purpose::STANDARD, Engine};
use chrono::{DateTime, Local, NaiveDate};
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::path::Path;
use unicode_normalization::UnicodeNormalization;

pub(crate) const KINDS: [&str; 5] = ["HOMEWORK", "EVENT", "REFERENCE", "OTHER", "SCHEDULE"];
pub(crate) const CHATS: [&str; 2] = ["QQ", "WECHAT"];

pub(crate) fn chat_label(source: &str) -> &'static str {
    match source {
        "QQ" => "QQ",
        "WECHAT" => "微信",
        _ => "",
    }
}

pub(crate) fn kind_label(kind: &str) -> &'static str {
    match kind {
        "HOMEWORK" => "作业",
        "EVENT" => "报名",
        "REFERENCE" => "资料",
        "OTHER" => "其他主题",
        "SCHEDULE" => "日程",
        _ => "",
    }
}

// Java EnumSet prints declaration order. This order is part of several saved hashes.
pub(crate) fn ordered_kinds(kinds: &BTreeSet<String>) -> Vec<&'static str> {
    KINDS
        .into_iter()
        .filter(|kind| kinds.contains(*kind))
        .collect()
}

pub(crate) fn kind_set(kinds: &BTreeSet<String>) -> String {
    format!("[{}]", ordered_kinds(kinds).join(", "))
}

pub(crate) fn hash(input: &str) -> String {
    format!("{:x}", Sha256::digest(input.as_bytes()))
}

pub(crate) fn digest_valid(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

pub(crate) fn normalize(text: &str) -> String {
    text.nfkc().collect::<String>().trim().to_lowercase()
}

pub(crate) fn valid(text: &str, limit: usize) -> bool {
    !text.trim().is_empty()
        && text.encode_utf16().count() <= limit
        && !text.chars().any(char::is_control)
}

pub(crate) fn limited(value: &str, limit: usize) -> String {
    let mut total = 0;
    value
        .chars()
        .take_while(|c| {
            total += c.len_utf16();
            total <= limit
        })
        .collect()
}

pub(crate) fn encode(s: &str) -> String {
    STANDARD.encode(s.as_bytes())
}

pub(crate) fn decode(s: &str) -> Option<String> {
    String::from_utf8(STANDARD.decode(s).ok()?).ok()
}

pub(crate) fn now() -> i64 {
    Local::now().timestamp_millis()
}

pub(crate) fn day(stamp: i64) -> Option<NaiveDate> {
    Some(
        DateTime::from_timestamp_millis(stamp)?
            .with_timezone(&Local)
            .date_naive(),
    )
}

pub(crate) fn date(stamp: i64) -> String {
    DateTime::from_timestamp_millis(stamp)
        .map(|value| {
            value
                .with_timezone(&Local)
                .format("%m-%d %H:%M")
                .to_string()
        })
        .unwrap_or_default()
}

pub(crate) fn read_small(path: &Path, limit: u64) -> Option<String> {
    use std::io::Read;
    let file = std::fs::File::open(path).ok()?;
    let mut text = String::new();
    file.take(limit + 1).read_to_string(&mut text).ok()?;
    (text.len() as u64 <= limit).then_some(text)
}

pub(crate) fn unique<T: PartialEq>(values: &mut Vec<T>, value: T) {
    if !values.contains(&value) {
        values.push(value);
    }
}
