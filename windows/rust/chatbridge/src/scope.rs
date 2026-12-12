use base64::{engine::general_purpose::STANDARD, Engine};
use regex::Regex;
use unicode_normalization::UnicodeNormalization;

use crate::protocol::{utf16_len, State};

#[derive(Debug)]
pub(crate) struct Request {
    pub name: String,
    pub previous_title: String,
    course_matcher: Option<Regex>,
}

impl Request {
    pub fn query(&self) -> &str {
        if self.previous_title.is_empty() {
            &self.name
        } else {
            &self.previous_title
        }
    }

    /// Keep duplicate rows. Two identical titles may be unrelated groups.
    pub fn candidates<'a>(
        &self,
        titles: impl IntoIterator<Item = &'a str>,
        allow_qualified: bool,
    ) -> Vec<&'a str> {
        let expected = key(self.query());
        let mut exact = Vec::new();
        let mut qualified = Vec::new();
        for title in titles.into_iter().filter(|title| valid_title(title, 200)) {
            let normalized = key(title);
            if normalized == expected {
                exact.push(title);
                if exact.len() == 2 {
                    break;
                }
            } else if allow_qualified
                && self.previous_title.is_empty()
                && qualified.len() < 2
                && normalized.contains(&expected)
            {
                qualified.push(title);
            }
        }
        if exact.is_empty() {
            qualified
        } else {
            exact
        }
    }

    pub fn course_candidates<'a>(&self, titles: impl IntoIterator<Item = &'a str>) -> Vec<&'a str> {
        let Some(expected) = &self.course_matcher else {
            return vec![];
        };
        titles
            .into_iter()
            .filter(|title| valid_title(title, 200) && expected.is_match(&key(title)))
            .take(2)
            .collect()
    }
}

#[derive(Debug, Default)]
pub(crate) struct Scope {
    pub requests: Vec<Request>,
    pub course_scoped: bool,
}

impl Scope {
    pub fn restricted(&self) -> bool {
        !self.requests.is_empty()
    }

    pub fn parse(encoded: &str) -> Result<Self, State> {
        if encoded.is_empty() {
            return Ok(Self::default());
        }
        if utf16_len(encoded) > 160_000 {
            return Err(State::Error);
        }
        let cleaned: String = encoded
            .chars()
            .filter(|c| !matches!(c, ' ' | '\r' | '\n' | '\t'))
            .collect();
        let bytes = STANDARD.decode(cleaned).map_err(|_| State::Error)?;
        let payload = std::str::from_utf8(&bytes).map_err(|_| State::Error)?;
        let mut entries = payload.split('\n');
        let term = entries
            .clone()
            .next()
            .and_then(|line| line.strip_prefix("current:"));
        if term.is_some() {
            entries.next();
        }
        let academic = match term {
            Some("") | None => None,
            Some(term) => Some(academic_pattern(term).ok_or(State::Error)?),
        };
        let mut requests = Vec::new();
        while let Some(name) = entries.next() {
            let previous = entries.next().ok_or(State::Error)?;
            if requests.len() >= if term.is_some() { 120 } else { 8 }
                || !valid_title(name, 60)
                || (!previous.is_empty() && !valid_title(previous, 200))
            {
                return Err(State::Error);
            }
            let course_matcher = academic
                .as_deref()
                .map(|term| course_pattern(name, term))
                .transpose()
                .map_err(|_| State::Error)?;
            requests.push(Request {
                name: name.to_owned(),
                previous_title: previous.to_owned(),
                course_matcher,
            });
        }
        Ok(Self {
            requests,
            course_scoped: term.is_some(),
        })
    }
}

pub(crate) fn valid_title(title: &str, maximum: usize) -> bool {
    (2..=maximum).contains(&utf16_len(title))
        && !title.chars().any(char::is_control)
        && !title.trim().is_empty()
}

pub(crate) fn compact(text: &str) -> String {
    text.nfkc().filter(|ch| !ch.is_whitespace()).collect()
}

pub(crate) fn key(text: &str) -> String {
    compact(text).to_lowercase()
}

fn academic_pattern(term: &str) -> Option<String> {
    let parts = pattern!(r"^(20[0-9]{2})-(20[0-9]{2})([秋春夏冬])季学期$").captures(term)?;
    let season = &parts[3];
    let year = if matches!(season, "春" | "夏") {
        &parts[2]
    } else {
        &parts[1]
    };
    Some(format!(
        r"(?:{term}|(?:{year}|{})年?{season}(?:季|季学期)?)",
        &year[2..]
    ))
}

fn course_pattern(course: &str, academic: &str) -> Result<Regex, regex::Error> {
    let name = match key(course).as_str() {
        "c语言" => {
            r"(?:c(?:语言(?:程序设计(?:基础)?)?|程序设计(?:基础)?)|程序设计基础与实验\(c语言\))"
                .to_owned()
        }
        literal => regex::escape(literal),
    };
    let group = "(?:教学群|课程群|作业群|班级群|群)?";
    let punctuation = r"[-_·:()【】\[\]]*";
    let prefix = format!("{academic}{punctuation}");
    let suffix = format!(r"{punctuation}{academic}\)?");
    let section = format!("(?:[0-9]{{1,2}}班)?{group}");
    Regex::new(&format!(
        r"^(?:{name}{group}|{prefix}{name}{section}(?:{suffix})?|{name}{section}{suffix})$"
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(text: &str) -> Result<Scope, State> {
        Scope::parse(&STANDARD.encode(text))
    }

    #[test]
    fn scope_validation_and_limits_fail_closed() {
        assert!(!Scope::parse("").unwrap().restricted());
        assert!(parse("current:").unwrap().course_scoped);
        for bad in [
            "current:2026夏",
            "群\n",
            "单独一行",
            "班级\nx",
            "课程\n标题\r",
            " \u{3000}\n",
        ] {
            assert!(parse(bad).is_err(), "{bad}");
        }
        assert!(Scope::parse("not_base64").is_err());
        assert!(Scope::parse(&"Z".repeat(160_001)).is_err());
        assert!(parse(&["群名\n"; 8].join("\n")).is_ok());
        assert!(parse(&["群名\n"; 9].join("\n")).is_err());
        assert!(parse(&format!("current:\n{}", ["群名\n"; 120].join("\n"))).is_ok());
        assert!(parse(&format!("current:\n{}", ["群名\n"; 121].join("\n"))).is_err());
        assert!(parse(&format!("{}\n", "🎓".repeat(31))).is_err());
    }

    #[test]
    fn title_priority_duplicates_and_prior_binding() {
        let scope = parse("Ａ班\n\nB班\nB班作业群").unwrap();
        let a = &scope.requests[0];
        let b = &scope.requests[1];
        assert_eq!(
            a.candidates(["a班课程群", "大二a班", "A　班"], true),
            ["A　班"]
        );
        assert_eq!(a.candidates(["a班", "A 班", "a班"], false), ["a班", "A 班"]);
        assert_eq!(a.candidates(["a班课程群"], true), ["a班课程群"]);
        assert!(a.candidates(["a班课程群"], false).is_empty());
        assert!(b.candidates(["B班", "B班作业群二群"], true).is_empty());
        assert_eq!(b.candidates(["b班作业群"], true), ["b班作业群"]);
    }

    #[test]
    fn semester_uses_correct_academic_year_and_literal_course_name() {
        let scope = parse("current:2025-2026春季学期\nC语言\n\n物理(A)+\n").unwrap();
        let c = &scope.requests[0];
        for title in [
            "C语言",
            "2026春-C程序设计基础1班作业群",
            "程序设计基础与实验（C语言）",
            "C语言课程群(26春季)",
            "2025-2026春季学期·C语言程序设计",
        ] {
            assert_eq!(c.course_candidates([title]), [title]);
        }
        for title in [
            "2025春C语言",
            "26秋C语言",
            "C语言推广群",
            "C语言学习小组",
            "26春C语言999班",
        ] {
            assert!(c.course_candidates([title]).is_empty(), "{title}");
        }
        assert_eq!(
            scope.requests[1].course_candidates(["物理Ａ", "物理(A)+群"]),
            ["物理(A)+群"]
        );
        let autumn = parse("current:2025-2026秋季学期\n计算机基础\n").unwrap();
        assert_eq!(
            autumn.requests[0].course_candidates(["25秋计算机基础", "26秋计算机基础"]),
            ["25秋计算机基础"]
        );
    }
}
