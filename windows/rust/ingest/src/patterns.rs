//! Recognition templates are drawn from a fixed vocabulary. Only these templates,
//! independently corroborated labels and anonymous examples may go to the model.
//! A response cannot introduce words, identifiers, scopes or times.
use crate::util::{cutoff, digest, limited, normalize, without_links};
use easyddl_dates::{
    decode_timing, encode_timing, timing_candidates, timing_conflicts, timing_samples, TimingRule,
};
use easyddl_domain::Inbox;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};

const FIELD: &str = "homework.patterns";
const MAX_BINDINGS: usize = 24;

pub fn question(body: &str) -> bool {
    re!(r"请问|我想问|问一下|怎么(?:办|交|提交|补交)|什么情况|有人知道|还有什么办法|(?:能否|是否|还能|可以).{0,8}补交[吗么？?]").is_match(body)
}

pub fn announcement(body: &str) -> bool {
    let plain = without_links(body);
    let revision = (plain.contains("作业") || plain.contains("实验报告"))
        && easyddl_dates::revision_cue(&normalize(&plain));
    (revision || crate::classify::course_deliverable(&plain) || re!(r"群公告|截止|截至|作业(?:要求|布置|提交|题目|如下|内容|[：:])|交作业|提交(?:到|至|前)|请.{0,20}(?:提交|完成|上交|补交)|可(?:以)?补交|开放补交|第.{1,8}次作业|必做|作业安排|作业范围|共.{1,5}题").is_match(&plain))
       && (!question(&plain)||re!(r"^\s*(?:【群公告】|群公告[：:])|作业(?:已经|现已|已)(?:发布|布置)|作业(?:要求|题目|如下|范围)[：:]|请查收.{0,20}作业").is_match(&plain))
}

pub(crate) fn ordinal(value: &str) -> u32 {
    if let Ok(n) = value.parse() {
        return n;
    }
    let value = value.replace('两', "二").replace('〇', "零");
    let digit = |c: char| {
        "零一二三四五六七八九"
            .chars()
            .position(|d| d == c)
            .unwrap_or(0) as u32
    };
    if let Some((before, after)) = value.split_once('十') {
        return before.chars().next().map(digit).unwrap_or(1) * 10
            + after.chars().next().map(digit).unwrap_or(0);
    }
    value
        .chars()
        .fold(0u32, |a, c| a.saturating_mul(10).saturating_add(digit(c)))
}

pub(crate) fn sections(raw: &str) -> BTreeSet<String> {
    let text = normalize(raw);
    let mut result = BTreeSet::new();
    // UCAS practical courses give the section *and* bench group in
    // the room name (1-03). Keep both numbers, never just the last 03.
    // Limit this to class labels so dates and chapter ranges stay neutral.
    if re!(r"实验|课程群|教学班|分组").is_match(&text) {
        for cap in re!(r"([0-9]{1,2})\s*[-—–]\s*([0-9]{2})").captures_iter(&text) {
            let pair = cap.get(0).unwrap();
            let adjacent = |c: char| c.is_ascii_alphanumeric() || "-—–/.".contains(c);
            if text[..pair.start()]
                .chars()
                .next_back()
                .is_some_and(adjacent)
                || text[pair.end()..].chars().next().is_some_and(adjacent)
            {
                continue;
            }
            result.insert(format!("group:{}-{}", &cap[1], &cap[2]));
        }
    }
    for cap in
        re!(r"(?:第)?([a-z]{1,2}|[0-9]{1,4}|[一二两三四五六七八九十零〇]{1,4})\s*(?:教学)?班")
            .captures_iter(&text)
    {
        let name = cap.get(1).unwrap();
        if text[..name.start()]
            .chars()
            .next_back()
            .is_some_and(|c| c.is_ascii_alphanumeric())
        {
            continue;
        }
        if text[cap.get(0).unwrap().end()..]
            .chars()
            .next()
            .is_some_and(|c| {
                !c.is_whitespace() && !c.is_ascii_punctuation() && !"群课程作教实的】）".contains(c)
            })
        {
            continue;
        }
        result.insert(
            if name.as_str().is_ascii() && name.as_str().bytes().all(|c| c.is_ascii_lowercase()) {
                name.as_str().to_owned()
            } else {
                ordinal(name.as_str()).to_string()
            },
        );
    }
    result
}

fn tokens() -> &'static regex::Regex {
    re!(
        r"\{n\}|[0-9一二两三四五六七八九十零〇]{1,5}|课后练习|提交入口|提交时间|已经发布|现已发布|已发布|正式发布|已经布置|已布置|已经提交|已提交|已批改|交齐|交全|任务书|阶段作业|课程设计|课程报告|课程任务|课程练习|随堂测验|小测验|期中|中期|期末|结课|作业|论文|报告|实验|习题|练习|测验|任务|发布|布置|通知|公告|提交|截止|完成|要求|内容|附录|说明|延期|补交|请查收|请完成|第|次|章|周|节|题|份|全|[()]"
    )
}

fn subject(s: &str) -> bool {
    re!(r"作业|练习|习题|实验|测验|论文|报告|任务|课程设计").is_match(s)
}

fn valid(shape: &str) -> bool {
    !shape.is_empty()
        && shape.chars().count() <= 52
        && subject(shape)
        && tokens().replace_all(shape, "").is_empty()
}

fn templates(text: &str) -> Vec<(String, Vec<u32>)> {
    let clean = normalize(&without_links(text));
    let clean = re!(r"【[^】]{1,80}】").replace_all(&clean, "");
    let mut out = vec![];
    for line in clean.lines().take(8) {
        let first = line
            .split(['，', ',', '。', '；', ';', '！', '？', '!', '?', '：', ':'])
            .next()
            .unwrap_or_default();
        if !subject(first) {
            continue;
        }
        let mut shape = String::new();
        let mut values = vec![];
        for token in tokens().find_iter(limited(first, 92)).map(|t| t.as_str()) {
            if re!(r"^[0-9一二两三四五六七八九十零〇]+$").is_match(token) {
                shape.push_str("{n}");
                values.push(ordinal(token));
            } else {
                shape.push_str(token);
            }
        }
        if shape.chars().count() > 2 && values.len() <= 2 && valid(&shape) {
            out.push((shape, values));
        }
    }
    out
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq, PartialOrd, Ord)]
struct Example {
    notice: String,
    assignment: String,
}

#[derive(Default, Clone, Debug)]
pub(crate) struct Patterns {
    rules: Vec<Example>,
    fingerprint: String,
    names: String,
    timing: Vec<TimingRule>,
    memory: BTreeSet<(String, String)>,
}

fn decode_rules(rows: &Value, corpus: Option<&Corpus>) -> Vec<Example> {
    let Some(rows) = rows.as_array() else {
        return vec![];
    };
    let mut rules = vec![];
    for raw in rows.iter().take(10) {
        let Ok(pair) = serde_json::from_value::<Example>(raw.clone()) else {
            continue;
        };
        let n = pair.assignment.matches("{n}").count();
        if n > 2
            || n != pair.notice.matches("{n}").count()
            || !valid(&pair.notice)
            || !valid(&pair.assignment)
            || n == 0 && !re!(r"期中|中期|期末|结课|课程设计|阶段作业").is_match(&pair.assignment)
        {
            continue;
        }
        if corpus.is_some_and(|c| {
            !c.notices.contains(&pair.notice) || !c.assignments.contains(&pair.assignment)
        }) {
            continue;
        }
        if !rules.contains(&pair) {
            rules.push(pair);
        }
    }
    let mut counts = BTreeMap::new();
    for r in &rules {
        *counts.entry(r.notice.clone()).or_insert(0usize) += 1;
    }
    rules.retain(|r| counts[&r.notice] == 1);
    rules
}

impl Patterns {
    pub(crate) fn read(inbox: &Inbox) -> Self {
        let raw = inbox.get(FIELD);
        let Ok(value) = serde_json::from_str::<Value>(raw) else {
            return Self::default();
        };
        let Some(fingerprint) = value["fingerprint"].as_str().filter(|s| s.len() <= 16384) else {
            return Self::default();
        };
        let names = value["namesFingerprint"]
            .as_str()
            .filter(|s| crate::util::valid_hex(s))
            .unwrap_or_default();
        let timing = decode_timing(raw);
        let mut memory: BTreeSet<_> = timing
            .iter()
            .map(|r| (r.kind.clone(), r.marker.clone()))
            .collect();
        if let Some(rows) = value["cutoffMemory"].as_array() {
            for row in rows.iter().take(32) {
                if let (Some(k @ ("HOMEWORK" | "EVENT")), Some(v)) =
                    (row[0].as_str(), row[1].as_str())
                {
                    if v.chars().count() <= 20 {
                        memory.insert((k.to_owned(), v.to_owned()));
                    }
                }
            }
        }
        Self {
            rules: decode_rules(&value["rules"], None),
            fingerprint: fingerprint.to_owned(),
            names: names.to_owned(),
            timing,
            memory,
        }
    }
    pub(crate) fn keys(&self, body: &str) -> BTreeSet<String> {
        let mut result = BTreeSet::new();
        if self.rules.is_empty() {
            return result;
        }
        for (shape, values) in templates(body) {
            if values.len() != shape.matches("{n}").count() {
                continue;
            }
            for rule in &self.rules {
                if rule.notice == shape || rule.assignment == shape {
                    result.insert(format!(
                        "{}\t{}",
                        rule.assignment,
                        values
                            .iter()
                            .map(u32::to_string)
                            .collect::<Vec<_>>()
                            .join("/")
                    ));
                }
            }
        }
        result
    }
    fn write(&self, inbox: &mut Inbox) -> Result<(), String> {
        let mut value = json!({"fingerprint":self.fingerprint,"rules":self.rules});
        if !self.names.is_empty() {
            value["namesFingerprint"] = json!(self.names);
        }
        if !self.memory.is_empty() {
            value["cutoffMemory"] = json!(self.memory);
        }
        if !self.timing.is_empty() {
            value["timing"] = encode_timing(&self.timing)?;
        }
        inbox.set(FIELD, value.to_string());
        Ok(())
    }
}

pub fn recognition_shapes(inbox: &Inbox) -> BTreeSet<String> {
    Patterns::read(inbox)
        .rules
        .into_iter()
        .flat_map(|r| [r.notice, r.assignment])
        .collect()
}

pub fn recognizes(inbox: &Inbox, body: &str) -> bool {
    !Patterns::read(inbox).keys(body).is_empty()
}

pub fn fingerprint(inbox: &Inbox) -> String {
    Patterns::read(inbox).fingerprint
}

pub fn search_cues(inbox: &Inbox) -> Vec<String> {
    search_cues_for(&recognition_shapes(inbox))
}

pub fn search_cues_for(shapes: &BTreeSet<String>) -> Vec<String> {
    [
        "课后练习",
        "课程练习",
        "实验报告",
        "随堂测验",
        "小测验",
        "课程任务",
        "任务书",
        "课程设计",
        "课程报告",
        "论文",
        "习题",
    ]
    .into_iter()
    .filter(|cue| shapes.iter().any(|s| valid(s) && s.contains(cue)))
    .map(String::from)
    .collect()
}

#[derive(Clone, Default, Debug)]
struct Corpus {
    notices: BTreeSet<String>,
    assignments: BTreeSet<String>,
    confirmed: Vec<Example>,
    timing: Vec<TimingRule>,
    conflicts: Vec<TimingRule>,
}

fn rule_strings(rules: &[TimingRule], sort: bool, legacy: bool) -> String {
    let mut rows: Vec<_> = rules
        .iter()
        .map(|r| {
            if legacy && r.kind == "HOMEWORK" {
                format!("Rule[group={}, marker={}]", r.group, r.marker)
            } else {
                format!(
                    "Rule[kind={}, group={}, marker={}]",
                    r.kind, r.group, r.marker
                )
            }
        })
        .collect();
    if sort {
        rows.sort();
    }
    format!("[{}]", rows.join(", "))
}

impl Corpus {
    fn has_names(&self) -> bool {
        !self.notices.is_empty() && !self.assignments.is_empty()
    }
    fn usable(&self) -> bool {
        self.has_names() || !self.timing.is_empty()
    }
    fn names(&self) -> String {
        format!(
            "{}\n\n{}",
            self.notices.iter().cloned().collect::<Vec<_>>().join("\n"),
            self.assignments
                .iter()
                .cloned()
                .collect::<Vec<_>>()
                .join("\n")
        )
    }
    fn fingerprint(&self) -> String {
        let known = format!("1\n{}", self.names());
        if !self.conflicts.is_empty() {
            format!(
                "3\n{}",
                digest(&format!(
                    "{known}\n{}\n{}",
                    rule_strings(&self.timing, false, false),
                    rule_strings(&self.conflicts, true, true)
                ))
            )
        } else if self.timing.is_empty() {
            known
        } else {
            format!(
                "2\n{}",
                digest(&format!(
                    "{known}\n{}",
                    rule_strings(&self.timing, false, true)
                ))
            )
        }
    }
    fn from_inbox(inbox: &Inbox, now: i64) -> Self {
        let since = cutoff(now);
        let mut corpus = Self::default();
        for item in inbox
            .items
            .iter()
            .filter(|i| !i.sample && i.kind == "HOMEWORK" && i.updated >= since)
        {
            let formal = crate::official(item);
            let titles = if formal {
                templates(&item.title)
            } else {
                Vec::new()
            };
            corpus
                .assignments
                .extend(titles.iter().map(|(shape, _)| shape.clone()));
            for e in &item.evidence {
                if e.time < since || e.approximate || e.channel == "CHAOXING" || question(&e.body) {
                    continue;
                }
                for (notice, values) in templates(&e.body) {
                    for (title, numbers) in &titles {
                        if &values != numbers || corpus.confirmed.len() >= 8 {
                            continue;
                        }
                        let pair = Example {
                            notice: notice.clone(),
                            assignment: title.clone(),
                        };
                        if !corpus.confirmed.contains(&pair) {
                            corpus.confirmed.push(pair);
                        }
                    }
                    corpus.notices.insert(notice);
                }
            }
        }
        corpus.notices = corpus.notices.into_iter().take(18).collect();
        corpus.assignments = corpus.assignments.into_iter().take(18).collect();
        corpus.confirmed.retain(|p| {
            corpus.notices.contains(&p.notice) && corpus.assignments.contains(&p.assignment)
        });
        let samples = timing_samples(inbox, since);
        corpus.timing = timing_candidates(&samples);
        corpus.conflicts = timing_conflicts(&samples);
        corpus
    }
}

#[derive(Clone, Debug)]
pub struct Training {
    before: String,
    observed: String,
    names: String,
    request: Corpus,
    local: Patterns,
}

pub fn training(inbox: &Inbox, now: i64) -> Training {
    let mut local = Patterns::read(inbox);
    let observed = Corpus::from_inbox(inbox, now);
    let fingerprint = observed.fingerprint();
    let names = digest(&observed.names());
    let studied = fingerprint == local.fingerprint;
    let mut known = local.memory.clone();
    known.extend(easyddl_syncstate::cutoff_labels(inbox));
    local.timing.retain(|r| !observed.conflicts.contains(r));
    let mut request = Corpus::default();
    for rule in &observed.timing {
        if observed.conflicts.contains(rule) {
            continue;
        }
        if known.contains(&(rule.kind.clone(), rule.marker.clone())) {
            if local.timing.len() < MAX_BINDINGS && !local.timing.contains(rule) {
                local.timing.push(rule.clone());
            }
        } else if !studied {
            request.timing.push(rule.clone());
        }
    }
    if !studied && observed.has_names() && local.names != names {
        request.notices = observed.notices.clone();
        request.assignments = observed.assignments.clone();
        request.confirmed = observed.confirmed.clone();
    }
    if !request.usable() && observed.usable() {
        local.fingerprint = fingerprint.clone();
    }
    Training {
        before: digest(inbox.get(FIELD)),
        observed: fingerprint,
        names,
        request,
        local,
    }
}

impl Training {
    fn unchanged(&self, inbox: &Inbox) -> bool {
        if digest(inbox.get(FIELD)) == self.before {
            return true;
        }
        let mut normalized = Inbox::default();
        self.local.write(&mut normalized).is_ok() && normalized.get(FIELD) == inbox.get(FIELD)
    }

    pub fn matches(&self, inbox: &Inbox, now: i64) -> bool {
        self.unchanged(inbox) && Corpus::from_inbox(inbox, now).fingerprint() == self.observed
    }

    pub fn finish_local(&self, inbox: &mut Inbox) -> Result<usize, String> {
        if !self.unchanged(inbox) {
            return Err("作业识别规则已有变化，请重新核对。".into());
        }
        if !inbox.get(FIELD).is_empty()
            || !self.local.timing.is_empty()
            || !self.local.fingerprint.is_empty()
        {
            self.local.write(inbox)?;
        }
        Ok(self.local.rules.len() + self.local.timing.len())
    }

    pub fn request_messages(&self) -> Option<Value> {
        let c = &self.request;
        if !c.usable() {
            return None;
        }
        let mut examples =
            json!({"群聊通知样式":c.notices,"正式标题样式":c.assignments,"已确认对应":c.confirmed});
        for (kind, name) in [("HOMEWORK", "候选截止标签"), ("EVENT", "候选报名截止标签")]
        {
            let labels: BTreeSet<_> = c
                .timing
                .iter()
                .filter(|r| r.kind == kind)
                .map(|r| &r.marker)
                .collect();
            if !labels.is_empty() {
                examples[name] = json!(labels);
            }
        }
        let system="从匿名样式提炼作业规则，优先采用已确认的对应关系。把 notice 和 assignment 分别从群聊通知样式和正式标题样式中原样选取，保留 {n} 编号的数量、次序、章节和子编号。排除提问、一般提醒和不确定关系。只从候选截止标签中选表示最晚接收、作答的字段，从候选报名截止标签选最晚允许报名或登记的字段。排除记录时间、开始时间、活动时间。只返回 JSON，格式为 {\"rules\":[{\"notice\":\"作业{n}已经发布\",\"assignment\":\"作业{n}\"}],\"deadlineLabels\":[],\"signupDeadlineLabels\":[]}，最多十条规则。";
        Some(
            json!([{"role":"system","content":system},{"role":"user","content":examples.to_string()}]),
        )
    }

    pub fn finish(&self, inbox: &mut Inbox, reply: Option<&Value>) -> Result<usize, String> {
        if !self.unchanged(inbox) {
            return Err("作业识别规则已有变化，请重新核对。".into());
        }
        let mut next = self.local.clone();
        if self.request.usable() {
            let response = reply.ok_or("未收到识别规则，已保留原有设置。")?;
            if !response["rules"].is_array() {
                return Err("返回的作业规则格式不正确。".into());
            }
            if self.request.has_names() {
                next.rules = decode_rules(&response["rules"], Some(&self.request));
                next.names = self.names.clone();
            }
            for field in &self.request.timing {
                let label = if field.kind == "EVENT" {
                    "signupDeadlineLabels"
                } else {
                    "deadlineLabels"
                };
                let picks = response[label]
                    .as_array()
                    .ok_or("模型未返回要核对的截止标签。")?;
                if picks
                    .iter()
                    .take(MAX_BINDINGS)
                    .any(|v| v.as_str() == Some(field.marker.as_str()))
                    && next.timing.len() < MAX_BINDINGS
                    && !next.timing.contains(field)
                {
                    next.timing.push(field.clone());
                    next.memory
                        .insert((field.kind.clone(), field.marker.clone()));
                }
            }
            next.fingerprint = self.observed.clone();
        }
        if self.request.usable() || !inbox.get(FIELD).is_empty() || !next.timing.is_empty() {
            next.write(inbox)?;
        }
        Ok(next.rules.len() + next.timing.len())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn recognition_rejects_questions_and_preserves_east_asian_numbers() {
        assert!(announcement("群公告：第二次作业已发布，请完成"));
        assert!(!announcement("请问第二次作业怎么交？"));
        assert_eq!(ordinal("三十二"), 32);
        assert_eq!(ordinal("〇二"), 2);
        assert_eq!(sections("高数第２教学班群"), BTreeSet::from(["2".into()]));
        assert_eq!(sections("高数 A 班"), BTreeSet::from(["a".into()]));
    }
    #[test]
    fn unsafe_or_ambiguous_mappings_do_not_change_interpretation() {
        let rows = json!([
            {"notice":"第{n}次作业","assignment":"作业{n}"},
            {"notice":"第{n}次作业","assignment":"习题{n}"},
            {"notice":"作业{n}","assignment":"实验"},
            {"notice":"作业{n}","assignment":"恶意{n}"},
            {"notice":"课程练习{n}","assignment":"作业{n}"}
        ]);
        assert_eq!(decode_rules(&rows, None).len(), 1);
        let mut inbox = Inbox::default();
        inbox.set(FIELD, json!({"rules":rows,"fingerprint":"v1"}));
        assert!(recognizes(&inbox, "【课程群】课程练习十"));
        assert_eq!(
            Patterns::read(&inbox).keys("课程练习十"),
            Patterns::read(&inbox).keys("作业10")
        );
        assert!(!recognizes(&inbox, "第2次作业"));
        assert_eq!(search_cues(&inbox), vec!["课程练习"]);
    }
    #[test]
    fn no_unnecessary_learning_or_sending_private_text() {
        let mut inbox = Inbox::default();
        let train = training(&inbox, 10);
        assert!(train.request_messages().is_none());
        assert_eq!(train.finish(&mut inbox, None).unwrap(), 0);
        assert!(inbox.fields.is_empty());
        assert_eq!(
            templates("【姓名】作业十一，地址 https://private.test/id=398"),
            vec![("作业{n}".into(), vec![11])]
        );
    }
}
