use super::parser::{
    clauses, date_expression, merge_reading, normalize, notice_value, number, optional_clock,
    plain, question, reading, unclear, urls, CALENDAR,
};
use super::{timing_value, Date, DeadlineBasis, DeadlineMarker, ProofKind};
use easyddl_course_links::{assignment_key, distinct_assignments};
use easyddl_domain::Evidence;
use regex::Regex;
use std::collections::BTreeSet;

const NOTICE_PREFIX: &str = r"\s*(?:是|为|在|至|到)?\s*:?\s*";
const ORDINAL: &str = r"[0-9一二两三四五六七八九十零〇]{1,5}";
const HOMEWORK: &str = r"(?:作业|乍业|亻乍业)";

fn signatures(value: &str) -> BTreeSet<String> {
    let mut found = BTreeSet::new();
    let text: String = normalize(value)
        .chars()
        .filter(|ch| !ch.is_whitespace())
        .collect();
    let ordinal = |s: &str| {
        number(s)
            .map(|n| n.to_string())
            .unwrap_or_else(|| s.to_owned())
    };
    for c in pattern!(format!(r"(?:第)?({ORDINAL})章{HOMEWORK}")).captures_iter(&text) {
        found.insert(format!("chapter:{}", ordinal(&c[1])));
    }
    let work = pattern!(format!(
        r"第({ORDINAL})(?:\(({ORDINAL})\))?(?:次|份)?{HOMEWORK}(?:\(({ORDINAL})\))?|{HOMEWORK}(?:第)?({ORDINAL})(?:\(({ORDINAL})\))?"
    ));
    for c in work.captures_iter(&text) {
        if c.get(4).is_some()
            && c.get(0).is_some_and(|m| {
                text[m.end()..].starts_with(|ch: char| {
                    "0123456789一二两三四五六七八九十零〇月日点题".contains(ch)
                })
            })
        {
            continue;
        }
        let Some(n) = c.get(1).or(c.get(4)) else {
            continue;
        };
        let base = format!("work:{}", ordinal(n.as_str()));
        if c.get(2).or(c.get(3)).or(c.get(5)).is_none() {
            found.insert(base.clone());
        }
        for part in [c.get(2), c.get(3), c.get(5)].into_iter().flatten() {
            found.insert(format!("{base}.{}", ordinal(part.as_str())));
        }
    }
    for c in pattern!(format!(
        r"第({ORDINAL})(?:次)?实验(?:报告)?|实验({ORDINAL})"
    ))
    .captures_iter(&text)
    {
        if c.get(2).is_some()
            && c.get(0).is_some_and(|m| {
                text[m.end()..].starts_with(|ch: char| "0123456789月日点".contains(ch))
            })
        {
            continue;
        }
        if let Some(n) = c.get(1).or(c.get(2)) {
            found.insert(format!("lab:{}", ordinal(n.as_str())));
        }
    }
    if pattern!(format!("(?:期中|中期){HOMEWORK}")).is_match(&text) {
        found.insert("midterm".into());
    }
    found
}

fn multiple_links(body: &str) -> bool {
    let keys: Vec<_> = urls()
        .find_iter(body)
        .filter_map(|m| {
            assignment_key(
                m.as_str()
                    .trim_end_matches(|ch: char| "）)]】}>.,;!?".contains(ch)),
            )
        })
        .collect();
    keys.len() > 1 && distinct_assignments(&keys).len() > 1
}

pub(crate) fn multiple_assignments(body: &str, plain: &str) -> bool {
    signatures(plain).len() > 1 || multiple_links(body)
}

/// An unsplit message with multiple headings cannot supply a deadline for one item.
pub fn combined_notice(body: &str) -> bool {
    if multiple_links(body) {
        return true;
    }
    let text = normalize(body);
    let heading = pattern!(format!(
        r"^(?:{ORDINAL}[.、)]\s*)?(第{ORDINAL}(?:次|份)?作业|作业\s*{ORDINAL}|第{ORDINAL}(?:次)?实验报告|实验\s*{ORDINAL}报告|期中作业)(?:[:，,。；;、\s]|$)"
    ));
    let mut distinct = BTreeSet::new();
    for line in text.split(['\r', '\n', ';']) {
        if let Some(m) = heading.captures(line.trim_start()) {
            let tags = signatures(&m[1]);
            if tags.len() == 1 {
                distinct.extend(tags);
            }
            if distinct.len() > 1 {
                return true;
            }
        }
    }
    false
}

pub(crate) fn combined_chat(e: &Evidence) -> bool {
    matches!(e.channel.as_str(), "QQ" | "WECHAT") && combined_notice(&e.body)
}

fn revision_prefix() -> String {
    let cutoff = r"(?:截止|截至|到期|提交时间|上交时间|补交时间)(?:时间|日期)?";
    let verb = r"(?:延期|延后|推迟|延长|顺延|改期|改|调整|变更|提前|修改)";
    let previous = format!(
        r"(?:\s*(?:由|从|原定为?|原为)\s*{}{}\s*[,，]?)?",
        date_expression(),
        optional_clock()
    );
    format!(
        r"(?:(?:延期|延后|推迟|延长|顺延|改期|延)[ \t]*(?:至|到|为|成)|{cutoff}{previous}\s*(?:现已|现在|现|已|将)?\s*{verb}[ \t]*(?:至|到|为|成)|(?:新的?|更新后的)截止(?:时间|日期)?(?:为|是)?)"
    )
}

pub fn revision_cue(text: &str) -> bool {
    pattern!(format!(
        r"{}|延期|延后|推迟|改期|顺延|延长",
        revision_prefix()
    ))
    .is_match(text)
}

pub fn revision(body: &str, observed_ms: i64) -> Option<Date> {
    let text = plain(body);
    let tentative = pattern!(format!(
        r"[?？]|请问|是否|能否|可否|能不能|会不会|或许|可能|预计|暂定|待定|如果|假如|建议|申请|希望|据说|听说|示例|或者|二选一|或\s*{}|(?:不|未|没有|并非)(?:再|会)?(?:延期|延后|延长|改期|推迟|调整)|以.*为准.*另行",
        date_expression()
    ));
    if !revision_cue(&text)
        || tentative.is_match(&text)
        || question(&text)
        || multiple_assignments(body, &text)
    {
        return None;
    }
    let syntax = pattern!(format!(r"{}\s*:?\s*{}", revision_prefix(), notice_value()));
    read_patterns(&[syntax], &text, observed_ms).date
}

fn stamp() -> String {
    format!("{CALENDAR}{}", optional_clock())
}

fn cutoff() -> &'static Regex {
    pattern!(format!(
        r"(?:截止|截至|结束)(?:时间|日期)?\s*(?:为|至|到)?\s*:?\s*({})",
        stamp()
    ))
}

fn notices() -> [&'static Regex; 3] {
    let notice = pattern!(format!(
        r"(?:截止|截至|到期|最晚)(?:时间|日期)?{NOTICE_PREFIX}{}",
        notice_value()
    ));
    let submit = pattern!(format!(
        r"{}[ \t]*(?:之前|以前|前)[ \t]*(?:请|须|要)?[ \t]*(?:提交|上交|上传|补交|发送至|发送到|发送给|发至|发给|交作业|交(?:[。；，！？,;!?\s]|$))",
        notice_value()
    ));
    let trailing = pattern!(format!(
        r"{}[ \t]*(?:截止|到期)(?:[。；，！？,;!?\s]|$)",
        notice_value()
    ));
    [notice, submit, trailing]
}

#[derive(Default)]
pub(crate) struct Notice {
    pub(crate) date: Option<Date>,
    pub(crate) unresolved: bool,
}

impl Notice {
    fn add(&mut self, next: Option<Date>) -> bool {
        let Some(next) = next else {
            self.unresolved = self.date.is_none();
            return true;
        };
        if !merge_reading(&mut self.date, next) {
            self.date = None;
            self.unresolved = true;
            return false;
        }
        self.unresolved = false;
        true
    }
}

fn captured(text: &str, value: regex::Match<'_>, at: i64) -> Option<Date> {
    let next = &text[value.end()..];
    // The Java grammar uses negative lookahead to reject truncated calendar
    // numbers and clocks. Rust regex is linear-time and checks the boundary here.
    if value.as_str().contains(':') && next.starts_with(|c: char| c.is_ascii_digit() || c == ':') {
        // An explicit cutoff still establishes a day when the following clock
        // has a partial seconds field. Never turn that prefix into a reminder.
        return super::parser::parse_day(value.as_str(), at).map(Date::date_only);
    }
    if next.starts_with(|c: char| c.is_ascii_digit()) {
        return None;
    }
    reading(value.as_str(), at)
}

fn read_patterns(formats: &[&Regex], text: &str, at: i64) -> Notice {
    let mut result = Notice::default();
    for re in formats {
        for c in re.captures_iter(text) {
            if !result.add(c.get(1).and_then(|m| captured(text, m, at))) {
                return result;
            }
        }
    }
    result
}

pub fn notice_deadline(body: &str, observed_ms: i64) -> Option<Date> {
    let text = plain(body);
    if question(body) || unclear(&text) || revision_cue(&text) || combined_notice(body) {
        return None;
    }
    let [notice, submit, trailing] = notices();
    read_patterns(&[cutoff(), notice, submit, trailing], &text, observed_ms).date
}

pub(crate) fn notice_date(source: &Evidence, markers: &[DeadlineMarker]) -> Notice {
    let text = plain(&source.body);
    let mut result = read_patterns(&notices(), &text, source.time);
    if result.unresolved {
        return result;
    }
    let syntax = pattern!(format!("^{NOTICE_PREFIX}{}", notice_value()));
    for marker in markers {
        if marker.source.as_ref().is_some_and(|s| s != &source.channel) {
            continue;
        }
        let label = normalize(&marker.text);
        if label.is_empty() {
            continue;
        }
        for (start, _) in text.match_indices(&label) {
            let remainder = &text[start + label.len()..];
            let Some(c) = syntax.captures(remainder) else {
                continue;
            };
            if !result.add(c.get(1).and_then(|m| captured(remainder, m, source.time))) {
                return result;
            }
        }
    }
    result
}

pub fn list_date(body: &str, observed_ms: i64) -> Option<Date> {
    let text = normalize(body);
    // First line identifies the task, even if a date appears in its title.
    let (_, fields) = text.split_once('\n')?;
    let list = pattern!(format!(r"(?m)^\s*截止时间\s+({})\s*$", stamp()));
    read_patterns(&[list], fields, observed_ms).date
}

pub fn list_time(body: &str, observed_ms: i64) -> Option<i64> {
    list_date(body, observed_ms)?.exact_time()
}

pub fn detail_date(overview: &str, observed_ms: i64) -> Option<Date> {
    if overview.trim().is_empty() {
        return None;
    }
    let text = normalize(overview);
    let window = pattern!(format!(
        r"(?:作答|提交|开放)(?:时间|日期)\s*:?\s*{}\s*(?:至|到|[~～–—])\s*({})",
        stamp(),
        stamp()
    ));
    read_patterns(&[cutoff()], &text, observed_ms)
        .date
        .or_else(|| read_patterns(&[window], &text, observed_ms).date)
}

pub fn detail_time(overview: &str, observed_ms: i64) -> Option<i64> {
    detail_date(overview, observed_ms)?.exact_time()
}

pub fn explain_marked(originals: &[Evidence], markers: &[DeadlineMarker]) -> DeadlineBasis {
    let originals = originals.iter().filter(|e| !e.approximate);
    marked(originals, markers)
}

pub(crate) fn marked<'a>(
    originals: impl Iterator<Item = &'a Evidence>,
    markers: &[DeadlineMarker],
) -> DeadlineBasis {
    if markers.is_empty() {
        return DeadlineBasis::default();
    }
    let labels: Vec<_> = markers
        .iter()
        .filter_map(|m| {
            let text = normalize(&m.text);
            let label = text.strip_suffix(':').unwrap_or(&text).trim_end();
            (!label.is_empty()).then(|| (m.source.as_deref(), label.to_owned()))
        })
        .collect();
    let mut result = DeadlineBasis::default();
    for source in originals {
        let body = plain(&source.body);
        if super::events::general_question(&body) || question(&body) {
            continue;
        }
        for clause in clauses(&body) {
            let field = clause
                .strip_prefix(['-', '*', '•', '·'])
                .unwrap_or(clause)
                .trim_start();
            for (channel, label) in &labels {
                if channel.is_some_and(|s| s != source.channel) {
                    continue;
                }
                let Some(value) = field.strip_prefix(label).map(str::trim_start) else {
                    continue;
                };
                let value = value
                    .strip_prefix([':', '=', '为', '是', '至', '到'])
                    .unwrap_or(value);
                let value = pattern!(r"(?:以前|之前|前)$").replace(value, "");
                let Some(date) = timing_value(&value, source.time) else {
                    continue;
                };
                if result.date.is_some_and(|old| !old.compatible(date)) {
                    return DeadlineBasis::conflicting();
                }
                if result.date.is_none_or(|old| old.time.is_none()) {
                    result = DeadlineBasis::observed(date, ProofKind::Rule, source);
                }
            }
        }
    }
    result
}
