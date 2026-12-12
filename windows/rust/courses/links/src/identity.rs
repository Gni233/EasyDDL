use super::{auth_url, course_url, decoded_path, hash, valid_id, Url};
use std::collections::{BTreeMap, BTreeSet};

const COURSE: &[&str] = &["courseId", "clazzId", "classId"];
const WORK: &[&str] = &[
    "workId",
    "answerId",
    "workAnswerId",
    "workRelationId",
    "homeworkId",
];
const ISSUED: &[&str] = &["answerid", "workanswerid"];

fn identifier(name: &str) -> bool {
    matches!(
        name,
        "workid" | "answerid" | "workanswerid" | "workrelationid" | "homeworkid"
    )
}

fn canonical_name(name: &str) -> String {
    if name.eq_ignore_ascii_case("clazzid") {
        "classid".into()
    } else {
        name.to_ascii_lowercase()
    }
}

fn work_path(url: &Url) -> bool {
    let path = decoded_path(url);
    let mut segments = path.strip_suffix('/').unwrap_or(&path).rsplit('/');
    matches!(
        segments.next(),
        Some(
            "task"
                | "dowork"
                | "dohomework"
                | "dohomeworknew"
                | "detail"
                | "answer"
                | "read"
                | "view"
        )
    ) && matches!(segments.next(), Some("work" | "homework"))
}

pub fn requires_assignment_launch(address: &str) -> bool {
    assignment_key(address).is_some()
        && course_url(address)
            .is_some_and(|u| decoded_path(&u).trim_end_matches('/').ends_with("/task"))
}

pub fn assignment_key(address: &str) -> Option<String> {
    let url = course_url(address)?;
    let host = url.host_str()?;
    if !work_path(&url)
        || host.starts_with("passport")
        || host.starts_with("sso.")
        || host.starts_with("cas.")
    {
        return None;
    }
    let mut values = Vec::new();
    let mut unique = BTreeMap::new();
    let mut identified = false;
    for field in url.query()?.split('&') {
        let Some((name, value)) = field.split_once('=') else {
            continue;
        };
        let name = name.to_ascii_lowercase();
        if identifier(&name) {
            identified = true;
        } else if !matches!(name.as_str(), "courseid" | "clazzid" | "classid") {
            continue;
        }
        if !valid_id(value)
            || unique
                .insert(canonical_name(&name), value)
                .is_some_and(|old| old != value)
        {
            return None;
        }
        values.push(format!("{name}={value}"));
    }
    if !identified {
        return None;
    }
    values.sort_unstable();
    Some(format!("{host}|{}", values.join("&")))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Route {
    pub host: String,
    pub href: String,
    pub course_scope: String,
}

/// Produce a Java-compatible launch URI with all non-identity parameters removed.
pub fn route(address: &str, assignment: bool) -> Option<Route> {
    if address.encode_utf16().count() > 2048 {
        return None;
    }
    let url = course_url(address)?;
    let host = url.host_str()?;
    if auth_url(&url) || host.starts_with("passport") {
        return None;
    }
    if assignment {
        assignment_key(address)?;
    }
    let mut identifiers = BTreeMap::new();
    for field in url.query().unwrap_or_default().split('&') {
        if let Some((name, value)) = field.split_once('=') {
            if valid_id(value) {
                identifiers.entry(name).or_insert(value);
            }
        }
    }
    if assignment && !WORK.iter().any(|name| identifiers.contains_key(name)) {
        return None;
    }
    let mut values = Vec::new();
    let mut scopes = Vec::new();
    for key in COURSE {
        if let Some(id) = identifiers.get(key) {
            values.push(format!("{key}={id}"));
            scopes.push(*id);
        }
    }
    if assignment {
        for &key in std::iter::once(&"cpi").chain(WORK.iter()) {
            if let Some(id) = identifiers.get(key) {
                values.push(format!("{key}={id}"));
            }
        }
    }
    let mut href = format!("https://{host}{}", url.path());
    if !values.is_empty() {
        href.push('?');
        href.push_str(&values.join("&"));
    }
    Some(Route {
        host: host.to_owned(),
        href,
        course_scope: scopes.join("/"),
    })
}

pub fn assignment_address(address: &str) -> Option<String> {
    Some(route(address, true)?.href)
}

type Fields<'a> = BTreeMap<String, &'a str>;
fn fields(query: &str) -> Option<Fields<'_>> {
    let mut result = BTreeMap::new();
    for part in query.trim_end_matches('&').split('&') {
        let (key, value) = part.split_once('=')?;
        if key.is_empty()
            || result
                .insert(canonical_name(key), value)
                .is_some_and(|prior| prior != value)
        {
            return None;
        }
    }
    Some(result)
}

fn assigned(value: &str) -> bool {
    !matches!(value, "0" | "-1" | "")
        && !value.eq_ignore_ascii_case("null")
        && !value.eq_ignore_ascii_case("undefined")
}

#[derive(Debug)]
struct Identity<'a> {
    host: &'a str,
    values: Fields<'a>,
}
impl<'a> Identity<'a> {
    fn read(key: &'a str) -> Option<Self> {
        let (host, query) = key.split_once('|')?;
        if host.is_empty() {
            return None;
        }
        Some(Self {
            host,
            values: fields(query)?,
        })
    }
    fn has(&self, name: &str) -> bool {
        self.values.get(name).is_some_and(|v| assigned(v))
    }
    fn shared(&self, other: &Self, name: &str) -> bool {
        self.has(name) && self.values.get(name) == other.values.get(name)
    }
    fn compare(&self, other: &Self) -> u8 {
        if self.host != other.host {
            return 0;
        }
        if self.values == other.values {
            return 2;
        }
        if !self.values.contains_key("courseid")
            || self.values.get("courseid") != other.values.get("courseid")
        {
            return 0;
        }
        let stable = self.shared(other, "courseid")
            && self.shared(other, "classid")
            && (self.shared(other, "workid") || self.shared(other, "homeworkid"));
        for (field, value) in &self.values {
            let Some(candidate) = other.values.get(field) else {
                continue;
            };
            if candidate != value
                && (!stable
                    || !ISSUED.contains(&field.as_str())
                    || assigned(value) && assigned(candidate))
            {
                return 0;
            }
        }
        u8::from(
            stable
                || ["workrelationid", "answerid", "workanswerid"]
                    .iter()
                    .any(|k| self.shared(other, k)),
        )
    }
}

pub fn assignment_fingerprint(address: &str) -> Option<String> {
    let key = assignment_key(address)?;
    let id = Identity::read(&key)?;
    let values = id
        .values
        .iter()
        .map(|(name, value)| format!("{name}={value}"))
        .collect::<Vec<_>>()
        .join("&");
    Some(hash(&format!("{}|{values}", id.host)))
}

/// 2 means exact fields, 1 a compatible assignment variant and 0 no match.
pub fn assignment_match(left: &str, right: &str) -> u8 {
    if left.is_empty() || right.is_empty() {
        return 0;
    }
    if left == right {
        return 2;
    }
    let Some((l, r)) = Identity::read(left).zip(Identity::read(right)) else {
        return 0;
    };
    l.compare(&r)
}

pub fn issued_answer_of(reference: &str, candidate: &str) -> bool {
    let Some((before, after)) = Identity::read(reference).zip(Identity::read(candidate)) else {
        return false;
    };
    if before.compare(&after) != 1 {
        return false;
    }
    let mut issued = false;
    for &field in ISSUED {
        let Some(value) = before.values.get(field) else {
            continue;
        };
        if assigned(value) && after.values.get(field) != Some(value) {
            return false;
        }
        if !assigned(value) && after.has(field) {
            issued = true;
        }
    }
    issued
}

pub fn full_assignment_identity(key: &str) -> bool {
    Identity::read(key)
        .is_some_and(|id| id.values.contains_key("courseid") && id.values.contains_key("classid"))
}

pub fn assigned_work_identity(key: &str) -> bool {
    Identity::read(key).is_some_and(|id| {
        id.has("courseid")
            && id.has("classid")
            && id.values.keys().any(|k| identifier(k) && id.has(k))
    })
}

fn course_target(fields: &Fields<'_>) -> Option<String> {
    let course = fields.get("courseid")?;
    if !valid_id(course) {
        return None;
    }
    if let Some(class) = fields.get("classid") {
        valid_id(class).then(|| format!("{course}/{class}"))
    } else {
        Some((*course).to_owned())
    }
}

pub fn assignment_course_target(address: &str) -> Option<String> {
    let key = assignment_key(address)?;
    course_target(&Identity::read(&key)?.values)
}

pub fn list_course_target(address: &str) -> Option<String> {
    if !super::assignment_list(address) {
        return None;
    }
    course_target(&fields(course_url(address)?.query()?)?)
}

pub fn assignment_list_for(key: &str, list: &str) -> bool {
    if !full_assignment_identity(key) {
        return false;
    }
    let (Some(id), Some(url), Some(target)) = (
        Identity::read(key),
        course_url(list),
        list_course_target(list),
    ) else {
        return false;
    };
    url.host_str() == Some(id.host) && course_target(&id.values).as_deref() == Some(&target)
}

/// A broad, not-yet-issued answer may stand for either of two conflicting
/// records. Such a link may not establish the identity of either record.
pub fn ambiguous_assignment(
    reference: &str,
    known: &BTreeSet<String>,
    additional: Option<&str>,
) -> bool {
    let Some(id) = Identity::read(reference) else {
        return false;
    };
    let mut matched: Vec<_> = additional.and_then(Identity::read).into_iter().collect();
    for key in known {
        let Some(other) = Identity::read(key) else {
            continue;
        };
        if id.compare(&other) == 0 {
            continue;
        }
        if matched.iter().any(|old| old.compare(&other) == 0) {
            return true;
        }
        matched.push(other);
    }
    false
}

pub fn unambiguous_variant(key: &str, reference: &str, known: &BTreeSet<String>) -> bool {
    match assignment_match(key, reference) {
        2 => true,
        1 => !ambiguous_assignment(reference, known, Some(key)),
        _ => false,
    }
}

pub fn matches_assignment(key: &str, references: &BTreeSet<String>) -> bool {
    references.contains(key) || references.iter().any(|k| assignment_match(key, k) > 0)
}

pub fn matches_unambiguous_assignment(
    key: &str,
    references: &BTreeSet<String>,
    known: &BTreeSet<String>,
) -> bool {
    !references.is_empty()
        && !ambiguous_assignment(key, known, None)
        && references
            .iter()
            .any(|k| unambiguous_variant(key, k, known))
}

pub fn distinct_assignments(keys: &[String]) -> Vec<String> {
    if keys.len() < 2 {
        return keys.to_owned();
    }
    let records: Vec<_> = keys
        .iter()
        .filter_map(|key| {
            let id = Identity::read(key)?;
            let mut constraints = id.values.clone();
            constraints.retain(|k, v| !ISSUED.contains(&k.as_str()) || assigned(v));
            Some((key, id, constraints))
        })
        .collect();
    let specific: Vec<_> = records
        .iter()
        .filter(|(_, id, fields)| {
            !records.iter().any(|(_, other, larger)| {
                larger.len() > fields.len()
                    && fields.iter().all(|(k, v)| larger.get(k) == Some(v))
                    && id.compare(other) > 0
            })
        })
        .collect();
    let mut neighborhoods = BTreeSet::new();
    specific
        .iter()
        .filter_map(|(key, id, _)| {
            let connected: Vec<_> = specific
                .iter()
                .enumerate()
                .filter_map(|(i, (_, other, _))| (id.compare(other) > 0).then_some(i))
                .collect();
            neighborhoods.insert(connected).then(|| (*key).clone())
        })
        .collect()
}
