//! File and inline-image representations used by EasyDDL's course records.
//! Stored v1 through v3 data is revalidated on read, including synced records.

use crate::LINE;
use easyddl_course_links::{parse_url, study_page};
use regex::Regex;
use serde_json::{json, Value};
use std::{borrow::Cow, sync::LazyLock};

pub const LIMIT: usize = 16_000;
const PREFIX: &str = "easyddl-files:3\n";
const EMBED_PREFIX: &str = "easyddl-files:2\n";
const OLD_PREFIX: &str = "easyddl-files:1\n";
const MAX_ROWS: usize = 48;
const MAX_ENTRIES: usize = 24;

static CONTROL: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"[\x00-\x1f\x7f\p{Cf}]").expect("filename controls"));
static SIZE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^[0-9]{1,14}(?:\.[0-9]{1,3})?\s*(?:bytes?|[KMGT]i?B|B)$").expect("file size")
});

#[derive(Clone, Default, Debug, PartialEq, Eq)]
pub struct File {
    pub name: String,
    pub size: String,
    pub href: String,
    pub embed_id: String,
}

impl File {
    pub fn metadata(&self) -> String {
        let ext = self
            .name
            .rsplit_once('.')
            .map(|(_, ext)| ext)
            .unwrap_or_default();
        if !(1..=8).contains(&ext.len()) || !ext.bytes().all(|b| b.is_ascii_alphanumeric()) {
            return self.size.clone();
        }
        let kind = ext.to_ascii_uppercase();
        if self.size.is_empty() {
            kind
        } else {
            format!("{kind} · {}", self.size)
        }
    }
}

#[derive(Clone, Default, Debug, PartialEq, Eq)]
pub struct Image {
    pub href: String,
    pub caption: String,
}

pub fn scanned(stored: &str) -> bool {
    stored.starts_with(PREFIX)
}

/// Keep a completed scan and its illustrations when the only cached filenames
/// came from an older client or a different course page.
pub fn prefer(first: &str, fallback: &str) -> String {
    if first.trim().is_empty() {
        return fallback.into();
    }
    if fallback.trim().is_empty() {
        return first.into();
    }
    if scanned(first) && (!read(first).is_empty() || read(fallback).is_empty()) {
        return first.into();
    }
    if scanned(fallback) {
        return if read(fallback).is_empty() {
            encode(&read(first), &images(fallback), PREFIX)
        } else {
            fallback.into()
        };
    }
    if scanned(first) {
        return encode(&read(fallback), &images(first), PREFIX);
    }
    if payload(first).is_none() && payload(fallback).is_some() {
        fallback.into()
    } else {
        first.into()
    }
}

fn payload(stored: &str) -> Option<&str> {
    [PREFIX, EMBED_PREFIX, OLD_PREFIX]
        .into_iter()
        .find_map(|prefix| stored.strip_prefix(prefix))
}

fn rows(data: &str) -> Vec<Value> {
    // Malformed structured records must never be shown as legacy filenames.
    serde_json::from_str(data).unwrap_or_default()
}

pub fn read(stored: &str) -> Vec<File> {
    if let Some(data) = payload(stored) {
        return records(&rows(data));
    }
    let mut files = Vec::<File>::new();
    for name in LINE.split(stored).map(str::trim).filter(|s| !s.is_empty()) {
        if !files.iter().any(|file| file.name == name) {
            files.push(File {
                name: name.into(),
                ..File::default()
            });
            if files.len() == MAX_ENTRIES {
                break;
            }
        }
    }
    files
}

pub fn images(stored: &str) -> Vec<Image> {
    payload(stored)
        .map(|data| graphics(&rows(data)))
        .unwrap_or_default()
}

pub fn read_all(stored: &str) -> (Vec<File>, Vec<Image>) {
    if let Some(data) = payload(stored) {
        let data = rows(data);
        (records(&data), graphics(&data))
    } else {
        (read(stored), Vec::new())
    }
}

pub fn from_page(page: &Value, legacy: &str) -> String {
    let Some(files) = page.get("files").and_then(Value::as_array) else {
        return legacy.into();
    };
    let validated = records(files);
    let illustrations = page
        .get("images")
        .and_then(Value::as_array)
        .map(|data| graphics(data))
        .unwrap_or_default();
    let scanned = page.get("attachmentsScanned").is_some_and(|v| {
        v.as_bool() == Some(true) || v.as_str().is_some_and(|s| s.eq_ignore_ascii_case("true"))
    });
    if scanned {
        encode(&validated, &illustrations, PREFIX)
    } else if validated.is_empty() && illustrations.is_empty() {
        legacy.into()
    } else {
        encode(&validated, &illustrations, EMBED_PREFIX)
    }
}

fn encode(files: &[File], images: &[Image], prefix: &str) -> String {
    // Android counts UTF-16 code units, including JSON escapes and punctuation.
    let mut used = prefix.len() + 2;
    let mut out = Vec::new();
    let mut push = |row: Value| {
        let row = row.to_string();
        let cost = row.encode_utf16().count() + 1;
        if used + cost > LIMIT {
            return false;
        }
        used += cost;
        out.push(row);
        true
    };
    for file in files {
        if !push(json!({
            "name": file.name, "size": file.size, "href": file.href, "embedId": file.embed_id
        })) {
            break;
        }
    }
    for image in images {
        if !push(json!({ "image": image.href, "caption": image.caption })) {
            break;
        }
    }
    format!("{prefix}[{}]", out.join(","))
}

fn field<'a>(row: &'a Value, key: &str) -> Cow<'a, str> {
    // org.json's optString also accepts numeric object IDs. Keep older
    // records readable while still validating values before using them.
    match row.get(key) {
        Some(Value::String(value)) => Cow::Borrowed(value),
        Some(Value::Number(value)) => Cow::Owned(value.to_string()),
        Some(Value::Bool(value)) => Cow::Borrowed(if *value { "true" } else { "false" }),
        _ => Cow::Borrowed(""),
    }
}

fn records(raw: &[Value]) -> Vec<File> {
    let mut files = Vec::<File>::new();
    for row in raw.iter().take(MAX_ROWS) {
        let raw_name = field(row, "name");
        let cleaned = CONTROL.replace_all(&raw_name, " ");
        let name = cleaned.trim();
        if name.is_empty() || name.encode_utf16().count() > 240 {
            continue;
        }
        let size = field(row, "size");
        let size = size.trim();
        let id = field(row, "embedId");
        let next = File {
            name: name.into(),
            size: if SIZE.is_match(size) {
                size.into()
            } else {
                String::new()
            },
            href: safe_url(&field(row, "href")),
            embed_id: if valid_embed_id(&id) {
                id.into_owned()
            } else {
                String::new()
            },
        };
        if let Some(first) = files.iter_mut().find(|file| file.name == next.name) {
            if first.href.is_empty() && first.embed_id.is_empty() {
                *first = next;
            }
        } else {
            files.push(next);
            if files.len() == MAX_ENTRIES {
                break;
            }
        }
    }
    files
}

fn graphics(raw: &[Value]) -> Vec<Image> {
    let mut images = Vec::<Image>::new();
    for row in raw.iter().take(MAX_ROWS) {
        let href = safe_url(&field(row, "image"));
        if !href.is_empty() && !images.iter().any(|image| image.href == href) {
            images.push(Image {
                href,
                caption: field(row, "caption").trim().into(),
            });
            if images.len() == MAX_ENTRIES {
                break;
            }
        }
    }
    images
}

pub fn valid_embed_id(value: &str) -> bool {
    (8..=96).contains(&value.len())
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
}

pub(crate) fn official(value: &str, allow_pan: bool) -> bool {
    if value.is_empty() || value.len() > 8192 || value.encode_utf16().count() > 2048 {
        return false;
    }
    if study_page(value) {
        return true;
    }
    parse_url(value).is_some_and(|url| {
        url.scheme() == "https"
            && (url.host_str() == Some("cs.mooc.ucas.edu.cn")
                || allow_pan && url.host_str() == Some("pan.mooc.ucas.edu.cn"))
    })
}

pub fn safe_url(value: &str) -> String {
    if official(value, false) {
        value.into()
    } else {
        String::new()
    }
}
