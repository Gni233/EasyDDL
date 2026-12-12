use crate::{exact_class, hash};
use easyddl_store::{read_properties, write_properties};
use regex::Regex;
use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

const FILE: &str = "current-course-roster.properties";
const MAX_AGE: i64 = 7 * 24 * 60 * 60 * 1000;
static TERM: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^(20[0-9]{2})-(20[0-9]{2})([春夏秋冬])季学期$").expect("term pattern")
});
static C_NAME: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^(?:c(?:语言)?程序设计(?:基础)?|程序设计基础与实验\(c语言\))$")
        .expect("C course pattern")
});
static NUMBERED_CLASS: LazyLock<Regex> =
    LazyLock::new(|| Regex::new("[0-9]{1,2}班$").expect("class pattern"));

pub fn compact(value: &str) -> String {
    value
        .nfkc()
        .collect::<String>()
        .to_lowercase()
        .chars()
        .filter(|c| !c.is_whitespace() && !matches!(*c, '\u{001c}'..='\u{001f}'))
        .collect()
}

pub fn group_key(channel: &str, group: &str) -> String {
    if !matches!(channel, "QQ" | "WECHAT") || group.trim().is_empty() {
        return String::new();
    }
    hash(&format!("agenda-group\n{channel}\n{}", compact(group)))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Card {
    pub title: String,
    pub target: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Roster {
    pub term: String,
    pub names: Vec<String>,
    pub verified_at: i64,
    pub targets: BTreeMap<String, String>,
}

impl Roster {
    pub fn verified(term: &str, titles: &[String], now: i64) -> Option<Self> {
        if titles.len() > 120 {
            return None;
        }
        let cards = titles
            .iter()
            .map(|title| Card {
                title: title.clone(),
                target: String::new(),
            })
            .collect::<Vec<_>>();
        Self::from_catalog(term, &cards, now)
    }

    pub fn from_catalog(term: &str, cards: &[Card], now: i64) -> Option<Self> {
        let term = compact(term).replace(['–', '—'], "-");
        if !TERM.is_match(&term) || cards.len() > 120 {
            return None;
        }
        let mut names = BTreeMap::new();
        let mut targets = BTreeMap::new();
        let mut ambiguous = BTreeSet::new();
        for card in cards {
            let mut title = card.title.trim();
            let mut key = compact(title);
            if key.encode_utf16().count() < 2
                || title.encode_utf16().count() > 60
                || title.chars().any(char::is_control)
            {
                continue;
            }
            if C_NAME.is_match(&key) {
                title = "C语言";
                key = "c语言".into();
            }
            match names.entry(key) {
                std::collections::btree_map::Entry::Occupied(entry) => {
                    ambiguous.insert(entry.key().clone());
                }
                std::collections::btree_map::Entry::Vacant(entry) => {
                    entry.insert(title.to_owned());
                    if exact_class(&card.target) {
                        targets.insert(title.to_owned(), card.target.clone());
                    }
                }
            }
        }
        // A title used for more than one section cannot identify a chat class.
        for key in ambiguous {
            if let Some(title) = names.remove(&key) {
                targets.remove(&title);
            }
        }
        Some(Self {
            term,
            names: names.into_values().collect(),
            verified_at: now,
            targets,
        })
    }

    pub fn scope(&self) -> String {
        format!("{}\n{}", self.term, self.names.join("\n"))
    }

    pub fn course_for_group(&self, title: &str) -> Option<&str> {
        if title.is_empty()
            || title.encode_utf16().count() > 200
            || title.chars().any(char::is_control)
        {
            return None;
        }
        let terms = TERM.captures(&self.term)?;
        let season = terms.get(3)?.as_str();
        let year = terms
            .get(if matches!(season, "春" | "夏") {
                2
            } else {
                1
            })?
            .as_str();
        let group = compact(title);
        let mut labels = vec![self.term.clone()];
        for year in [year, &year[2..]] {
            for suffix in ["年", ""] {
                for qualifier in ["季学期", "季", ""] {
                    labels.push(format!("{year}{suffix}{season}{qualifier}"));
                }
            }
        }
        let punctuation = |c: char| "-_·:()【】[]".contains(c);
        let mut name = group.as_str();
        if let Some(tail) = labels.iter().find_map(|label| name.strip_prefix(label)) {
            name = tail.trim_start_matches(punctuation);
        }
        let suffix = name.strip_suffix(')').unwrap_or(name);
        if let Some(prefix) = labels.iter().find_map(|label| suffix.strip_suffix(label)) {
            name = prefix.trim_end_matches(punctuation);
        }
        let dated = name != group;
        for ending in ["教学群", "课程群", "作业群", "班级群", "群"] {
            if let Some(prefix) = name.strip_suffix(ending) {
                name = prefix;
                break;
            }
        }
        let qualified = if dated {
            NUMBERED_CLASS.replace(name, "")
        } else {
            name.into()
        };
        let basic = if C_NAME.is_match(name) {
            "c语言"
        } else {
            name
        };
        let qualified = if C_NAME.is_match(&qualified) {
            "c语言"
        } else {
            qualified.as_ref()
        };
        let mut candidates = self.names.iter().filter(|course| {
            let key = compact(course);
            key == basic || key == qualified
        });
        let name = candidates.next()?;
        candidates.next().is_none().then_some(name.as_str())
    }

    pub fn read(directory: &Path, now: i64) -> Option<Self> {
        let file = directory.join(FILE);
        let metadata = std::fs::symlink_metadata(&file).ok()?;
        if !metadata.is_file() || metadata.len() > 512 * 1024 {
            return None;
        }
        let data = read_properties(&file).ok()?;
        let at = data.get("at")?.parse().ok()?;
        if at <= 0 || now < at || now - at > MAX_AGE {
            return None;
        }
        let cards = data
            .get("names")
            .map(String::as_str)
            .unwrap_or_default()
            .split('\n')
            .take(121)
            .map(|title| Card {
                title: title.into(),
                target: data
                    .get(&format!("target.{title}"))
                    .cloned()
                    .unwrap_or_default(),
            })
            .collect::<Vec<_>>();
        Self::from_catalog(data.get("term")?, &cards, at)
    }

    pub fn save(&self, directory: &Path) -> Result<(), String> {
        let mut data = BTreeMap::from([
            ("term".into(), self.term.clone()),
            ("at".into(), self.verified_at.to_string()),
            ("names".into(), self.names.join("\n")),
        ]);
        for (name, target) in &self.targets {
            data.insert(format!("target.{name}"), target.clone());
        }
        write_properties(&directory.join(FILE), &data).map_err(|_| "课程名册暂时无法保存。".into())
    }
}
