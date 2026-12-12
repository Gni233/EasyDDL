use crate::urls::{is_campus, is_official, secure_target, valid_id, HOME};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde::Serialize;
use serde_json::json;
use sha2::{Digest, Sha256};
use std::{
    collections::BTreeSet,
    io::{self, Write},
    path::PathBuf,
};

pub(crate) const COURSE_LIMIT: usize = 120;
pub(crate) const PREVIEW_LIMIT: usize = 3;
pub(crate) const PAGE_LIMIT: usize = 10;
pub(crate) const FRAME_LIMIT: usize = 24;
pub(crate) const READY: &str = "CHAO_READY";
pub(crate) const LOGIN: &str = "CHAO_LOGIN";
pub(crate) const HANDOFF: &str = "CHAO_HANDOFF";
pub(crate) const SCANNING: &str = "CHAO_SCANNING";
pub(crate) const ERROR: &str = "CHAO_ERROR";
pub(crate) const TIMEOUT: &str = "CHAO_TIMEOUT";
pub(crate) const CATALOG_UNKNOWN: &str = "CHAO_CATALOG_UNKNOWN";
pub(crate) const NAVIGATION_ERROR: &str = "CHAO_NAVIGATION_ERROR";

pub(crate) fn send(line: &str) -> bool {
    let mut out = io::stdout().lock();
    writeln!(out, "{line}").and_then(|()| out.flush()).is_ok()
}

pub(crate) fn encode(data: &impl Serialize) -> String {
    // All callers provide JSON values or serializable structs with string keys.
    serde_json::to_vec(data)
        .map(|v| STANDARD.encode(v))
        .unwrap_or_default()
}

pub(crate) fn hash(text: &str) -> String {
    format!("{:x}", Sha256::digest(text.as_bytes()))
}

pub(crate) fn scope(value: &str) -> bool {
    valid_id(value) || exact_class(value)
}

fn exact_class(value: &str) -> bool {
    value
        .split_once('/')
        .is_some_and(|(course, class)| valid_id(course) && valid_id(class))
}

fn review_scope(value: &str) -> bool {
    value
        .strip_prefix('@')
        .map_or_else(|| scope(value), exact_class)
}

fn csv(input: &str, valid: fn(&str) -> bool) -> Option<Vec<String>> {
    let mut entries = Vec::new();
    for field in input.split(',') {
        if entries.len() == COURSE_LIMIT || !valid(field) {
            return None;
        }
        entries.push(field.to_owned());
    }
    Some(entries)
}

fn valid_hash(key: &str) -> bool {
    key.len() == 64
        && key
            .bytes()
            .all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
}

#[derive(Default)]
struct Checkpoint {
    catalog: String,
    checked: BTreeSet<String>,
}

impl Checkpoint {
    fn decode(encoded: &str) -> Result<Self, ArgumentError> {
        if encoded.is_empty() || encoded.len() > 12_000 {
            return Ok(Self::default());
        }
        let raw = STANDARD
            .decode(encoded)
            .map_err(|_| ArgumentError::InvalidData)?;
        let Ok(wire) = String::from_utf8(raw) else {
            return Ok(Self::default());
        };
        let fields: Vec<_> = wire.split('\n').collect();
        if fields.len() > COURSE_LIMIT + 1 || !fields.iter().all(|s| valid_hash(s)) {
            return Ok(Self::default());
        }
        Ok(Self {
            catalog: fields[0].to_owned(),
            checked: fields.into_iter().skip(1).map(ToOwned::to_owned).collect(),
        })
    }
}

#[derive(PartialEq, Eq, Copy, Clone, Debug)]
pub(crate) enum Goal {
    Homework,
    Catalog,
    Review,
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) enum ArgumentError {
    Usage,
    InvalidData,
}

pub(crate) struct Request {
    pub parent: u32,
    pub profile: PathBuf,
    pub initial: String,
    pub campus: bool,
    pub background: bool,
    pub goal: Goal,
    pub tracked: BTreeSet<String>,
    pub priority: Vec<String>,
    resume: Checkpoint,
}

impl Request {
    pub(crate) fn parse(args: &[String]) -> Result<Self, ArgumentError> {
        use ArgumentError::{InvalidData, Usage};
        if !(5..=9).contains(&args.len()) || args[0] != "chaoxing" || args[2].is_empty() {
            return Err(Usage);
        }
        let background = match args[4].as_str() {
            "background" => true,
            "interactive" => false,
            _ => return Err(Usage),
        };
        let goal = match (args.get(6).map(String::as_str), args.len()) {
            (None, 5 | 6) | (Some("homework"), 7..=9) => Goal::Homework,
            (Some("catalog"), 7) => Goal::Catalog,
            (Some("review"), 8) => Goal::Review,
            _ => return Err(Usage),
        };
        let tracked = match args.get(7) {
            Some(t) if t.is_empty() && args.len() == 9 => BTreeSet::new(),
            Some(t) => csv(t, review_scope).ok_or(Usage)?.into_iter().collect(),
            None => BTreeSet::new(),
        };
        let priority = match args.get(8) {
            Some(t) => csv(t, exact_class).ok_or(Usage)?,
            None => Vec::new(),
        };
        let parent = args[1]
            .parse::<u32>()
            .ok()
            .filter(|pid| *pid > 0)
            .ok_or(InvalidData)?;
        let resume = if background {
            Checkpoint::decode(args.get(5).map(String::as_str).unwrap_or_default())?
        } else {
            Checkpoint::default()
        };
        let mut initial = secure_target(&args[3]).unwrap_or_else(|| args[3].clone());
        if !is_official(&initial, true) {
            if url::Url::parse(&initial).is_err() {
                return Err(InvalidData);
            }
            initial = HOME.to_owned();
        }
        Ok(Self {
            parent,
            profile: PathBuf::from(&args[2]),
            campus: is_campus(&initial),
            initial,
            background,
            goal,
            tracked,
            priority,
            resume,
        })
    }

    pub(crate) fn provider(&self) -> &'static str {
        if self.campus {
            "UCAS"
        } else {
            "CHAOXING"
        }
    }

    pub(crate) fn can_resume(&self, catalog: Option<&str>, course: &str) -> bool {
        catalog == Some(&self.resume.catalog) && self.resume.checked.contains(course)
    }
}

pub(crate) fn report(
    provider: &str,
    term: &str,
    scanned: usize,
    total: usize,
    partial: bool,
    failures: &[String],
) -> String {
    let names: Vec<String> = failures
        .iter()
        .filter(|name| !name.trim().is_empty())
        .take(12)
        .map(|name| {
            let mut length = 0;
            name.chars()
                .take_while(|ch| {
                    length += ch.len_utf16();
                    length <= 48
                })
                .collect()
        })
        .collect();
    let payload = json!({
        "provider":provider, "term":term, "scanned":scanned, "total":total,
        "partial":partial, "unverified":names,
    });
    format!("CHAO_REPORT\t{}", encode(&payload))
}

pub(crate) fn preview_reply(expected: u32, line: &str) -> Option<Vec<String>> {
    let mut fields = line.split('\t');
    if fields.next()? != "CHAO_PREVIEW_ALLOW" || fields.next()? != expected.to_string() {
        return None;
    }
    let encoded = fields.next()?;
    if encoded.len() > 12_000 || fields.next().is_some() {
        return None;
    }
    Some(
        STANDARD
            .decode(encoded)
            .ok()
            .and_then(|bytes| serde_json::from_slice(&bytes).ok())
            .unwrap_or_default(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::urls::{UCAS_COURSES, UCAS_LOGIN};

    fn args(tail: &[&str]) -> Vec<String> {
        [
            "chaoxing",
            "12",
            "sample-profile",
            UCAS_COURSES,
            "background",
            "",
        ]
        .into_iter()
        .chain(tail.iter().copied())
        .map(ToOwned::to_owned)
        .collect()
    }

    #[test]
    fn legacy_modes_keep_exact_scope_rules() {
        for tail in [
            &[][..],
            &["catalog"],
            &["review", "C,@A/B,Z/Y"],
            &["homework", "C,A/B"],
            &["homework", "", "A/B,C/D"],
        ] {
            assert!(Request::parse(&args(tail)).is_ok());
        }
        for tail in [
            &["review"][..],
            &["review", ""],
            &["review", "@A"],
            &["review", "A/B/C"],
            &["review", "C", "C/A"],
            &["homework", "A,"],
            &["homework", "", "@C/B"],
            &["homework", "", "C"],
            &["catalog", "C"],
            &["unsupported"],
        ] {
            assert!(matches!(
                Request::parse(&args(tail)),
                Err(ArgumentError::Usage)
            ));
        }
        let mut request = args(&["homework", "C"]);
        request[7] = vec!["a"; 120].join(",");
        assert!(Request::parse(&request).is_ok());
        request[7].push_str(",a");
        assert!(Request::parse(&request).is_err());
        request[7] = "a".repeat(101);
        assert!(Request::parse(&request).is_err());
    }

    #[test]
    fn checkpoint_reuse_is_background_only_with_the_same_plan() {
        let catalog = hash("catalog");
        let checked = hash("course");
        let mut a = args(&["homework"]);
        a[5] = STANDARD.encode(format!("{catalog}\n{checked}"));
        let request = Request::parse(&a).unwrap();
        assert!(request.can_resume(Some(&catalog), &checked));
        assert!(!request.can_resume(Some(&hash("other")), &checked));
        assert!(!request.can_resume(None, &checked));
        a[4] = "interactive".to_owned();
        a[3] = UCAS_LOGIN.to_owned();
        let request = Request::parse(&a).unwrap();
        assert!(request.campus);
        assert!(!request.can_resume(Some(&catalog), &checked));
        a[4] = "background".to_owned();
        a[5] = STANDARD.encode(format!("{catalog}\n{checked}\nBAD"));
        assert!(!Request::parse(&a)
            .unwrap()
            .can_resume(Some(&catalog), &checked));
        a[5] = "!".to_owned();
        assert!(matches!(
            Request::parse(&a),
            Err(ArgumentError::InvalidData)
        ));
    }

    #[test]
    fn preview_responses_are_bound_to_a_single_round() {
        let line = format!(
            "CHAO_PREVIEW_ALLOW\t2\t{}",
            encode(&vec!["first", "second"])
        );
        assert!(preview_reply(1, &line).is_none());
        assert_eq!(preview_reply(2, &line).unwrap(), ["first", "second"]);
        assert!(preview_reply(2, &format!("{line}\textra")).is_none());
        assert_eq!(
            preview_reply(2, "CHAO_PREVIEW_ALLOW\t2\t!"),
            Some(Vec::new())
        );
        assert!(
            preview_reply(2, &format!("CHAO_PREVIEW_ALLOW\t2\t{}", "a".repeat(12001))).is_none()
        );
    }

    #[test]
    fn reports_keep_the_line_protocol_and_utf16_name_limits() {
        let mut failures = vec![" ".to_owned(), "🧪".repeat(25)];
        failures.extend(vec!["课程".to_owned(); 15]);
        let line = report("UCAS", "秋季学期", 1, 3, true, &failures);
        let payload = STANDARD
            .decode(line.strip_prefix("CHAO_REPORT\t").unwrap())
            .unwrap();
        let value: serde_json::Value = serde_json::from_slice(&payload).unwrap();
        assert_eq!(value["provider"], "UCAS");
        assert_eq!(value["term"], "秋季学期");
        assert_eq!(value["unverified"].as_array().unwrap().len(), 12);
        assert_eq!(value["unverified"][0], "🧪".repeat(24));
    }
}
