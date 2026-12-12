use super::basis::general;
use super::events::{exact_signup_publication, opening_notice};
use super::homework::learning_reference;
use super::notice::multiple_assignments;
use super::parser::{clauses, normalize, plain, question, urls};
use super::{
    chat_signup_cutoff, from_time, revision_cue, timing_value, Date, DeadlineBasis, ProofKind,
    DAY_MS,
};
use easyddl_course_links::{assignment_key, assignment_match, group_key, valid_hash};
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_rules::Rule;
use regex::Regex;
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use url::Url;

const MARKERS: &[&str] = &[
    "作答关门时间",
    "平台关闭时间",
    "系统关闭时间",
    "入口关闭时间",
    "提交窗口关闭时间",
    "停止接收时间",
    "收件停止时间",
    "关闭提交时间",
    "作答结束时间",
    "收卷时间",
    "上交时间",
    "交卷时间",
    "交件时间",
    "补交时间",
    "交齐时间",
    "收齐时间",
    "提交时间",
    "统一收作业",
];
const SIGNUP_MARKERS: &[&str] = &[
    "报名关门时间",
    "报名入口关闭时间",
    "报名窗口关闭",
    "登记窗口关闭",
    "停止报名时间",
    "停止登记时间",
    "报名表关闭时间",
    "报名通道关闭",
];
const LIMIT: usize = 24;
const COPY_WINDOW: i64 = 3 * DAY_MS;

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct TimingLabel {
    pub kind: String,
    pub marker: String,
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct TimingRule {
    pub kind: String,
    pub group: String,
    pub marker: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TimingSample {
    pub assignment: String,
    pub rule: TimingRule,
    pub reported: Date,
    pub reference: i64,
}

fn valid_marker(kind: &str, marker: &str) -> bool {
    match kind {
        "HOMEWORK" => MARKERS.contains(&marker),
        "EVENT" => SIGNUP_MARKERS.contains(&marker),
        _ => false,
    }
}

impl TimingRule {
    pub fn label(&self) -> TimingLabel {
        TimingLabel {
            kind: self.kind.clone(),
            marker: self.marker.clone(),
        }
    }

    fn valid(&self) -> bool {
        valid_hash(&self.group) && valid_marker(&self.kind, &self.marker)
    }
}

fn ordered(labels: &mut [TimingLabel]) {
    // Java enum order is HOMEWORK, EVENT.
    labels.sort_by(|a, b| b.kind.cmp(&a.kind).then(a.marker.cmp(&b.marker)));
}

pub fn encode_labels(labels: &[TimingLabel]) -> Result<Value, String> {
    let mut labels = labels.to_owned();
    ordered(&mut labels);
    if labels.windows(2).any(|w| w[0] == w[1])
        || labels.iter().any(|l| !valid_marker(&l.kind, &l.marker))
    {
        return Err("同步的截止标签无效。".into());
    }
    Ok(Value::Array(
        labels.iter().map(|l| json!([l.kind, l.marker])).collect(),
    ))
}

pub fn decode_labels(value: &Value) -> Result<Vec<TimingLabel>, String> {
    const INVALID: &str = "同步的截止标签无效。";
    let rows = value.as_array().ok_or(INVALID)?;
    if rows.len() > MARKERS.len() + SIGNUP_MARKERS.len() {
        return Err("同步的截止标签超出范围。".into());
    }
    let mut labels = Vec::new();
    for row in rows {
        let [Value::String(kind), Value::String(marker)] =
            row.as_array().ok_or(INVALID)?.as_slice()
        else {
            return Err(INVALID.into());
        };
        let label = TimingLabel {
            kind: kind.clone(),
            marker: marker.clone(),
        };
        if !valid_marker(kind, marker) || labels.contains(&label) {
            return Err(INVALID.into());
        }
        labels.push(label);
    }
    Ok(labels)
}

pub fn encode_timing(rules: &[TimingRule]) -> Result<Value, String> {
    if rules.len() > LIMIT || !rules.iter().all(TimingRule::valid) {
        return Err("无效的截止样式。".into());
    }
    let mut rows = Vec::new();
    for rule in rules {
        let mut row = json!({"group": rule.group, "marker": rule.marker});
        if rule.kind != "HOMEWORK" {
            row["kind"] = json!(rule.kind);
        }
        if !rows.contains(&row) {
            rows.push(row);
        }
    }
    Ok(Value::Array(rows))
}

fn document(patterns: &str) -> Option<Value> {
    if patterns.is_empty() || patterns.len() > 32_000 {
        return None;
    }
    let doc: Value = serde_json::from_str(patterns).ok()?;
    if doc.get("fingerprint")?.as_str()?.encode_utf16().count() > 4096
        || !doc.get("rules")?.is_array()
    {
        return None;
    }
    Some(doc)
}

fn stored_timing(doc: &Value) -> Vec<TimingRule> {
    let mut result = Vec::new();
    for row in doc
        .get("timing")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .take(LIMIT)
    {
        let kind = match row.get("kind") {
            None => "HOMEWORK",
            Some(Value::String(kind)) => kind,
            _ => continue,
        };
        let (Some(group), Some(marker)) = (row["group"].as_str(), row["marker"].as_str()) else {
            continue;
        };
        let rule = TimingRule {
            kind: kind.into(),
            group: group.into(),
            marker: marker.into(),
        };
        if rule.valid() && !result.contains(&rule) {
            result.push(rule);
        }
    }
    result
}

/// Read Java's homework-patterns.json. One damaged binding cannot invalidate
/// unrelated labels. Only the small, fixed marker vocabulary is permitted.
pub fn decode_timing(patterns: &str) -> Vec<TimingRule> {
    document(patterns)
        .map(|doc| stored_timing(&doc))
        .unwrap_or_default()
}

pub fn cutoff_labels(inbox: &Inbox) -> Vec<TimingLabel> {
    let Some(doc) = document(inbox.get("homework.patterns")) else {
        return vec![];
    };
    let mut labels = decode_labels(&doc["cutoffMemory"]).unwrap_or_default();
    for rule in stored_timing(&doc) {
        let label = rule.label();
        if !labels.contains(&label) {
            labels.push(label);
        }
    }
    ordered(&mut labels);
    labels
}

pub(crate) fn receipts(saved: &str, original_time: i64) -> BTreeMap<String, i64> {
    saved
        .split('\n')
        .filter_map(|line| {
            let (key, time) = match line.split_once(':') {
                Some((key, time)) => (key, time.parse().ok()?),
                None => (line, original_time),
            };
            valid_hash(key).then(|| (key.to_owned(), time))
        })
        .collect()
}

pub fn verified_group(
    source: &str,
    provenance: &str,
    observed_at: i64,
    display_group: &str,
) -> String {
    if !matches!(source, "QQ" | "WECHAT") {
        return String::new();
    }
    let receipts = receipts(provenance, observed_at);
    if receipts.len() == 1 {
        return receipts
            .into_iter()
            .find(|(_, at)| *at == observed_at)
            .map(|(key, _)| key)
            .unwrap_or_default();
    }
    if display_group.is_empty() {
        return String::new();
    }
    let named = group_key(source, display_group);
    if receipts.get(&named) != Some(&observed_at) {
        return String::new();
    }
    // The Android reader can record both the displayed name and the actual
    // conversation ID. Only a single independently confirmed ID may be used.
    let mut matching = receipts
        .into_iter()
        .filter(|(key, at)| *at == observed_at && key != &named);
    match (matching.next(), matching.next()) {
        (Some((key, _)), None) => key,
        _ => String::new(),
    }
}

fn group(e: &Evidence) -> String {
    verified_group(&e.channel, &e.provenance, e.time, &e.origin)
}

fn distinct_homework(mut notices: Vec<&Evidence>) -> Vec<(&Evidence, String)> {
    notices.sort_by_key(|e| e.time);
    let mut published = HashMap::new();
    let mut result = Vec::new();
    for e in notices {
        let group = group(e);
        if group.is_empty() {
            continue;
        }
        let key = (
            &e.channel,
            group.clone(),
            normalize(&e.body).replace("\r\n", "\n"),
        );
        if published
            .get(&key)
            .is_some_and(|&at| e.time.saturating_sub(at) <= COPY_WINDOW)
        {
            continue;
        }
        published.insert(key, e.time);
        result.push((e, group));
    }
    result
}

fn field(kind: &str) -> &'static Regex {
    if kind == "EVENT" {
        pattern!(format!(
            r"^\s*(?:[-*•·]\s*)?({})\s*(?::|为|是|到|至)\s*(.+)$",
            SIGNUP_MARKERS.join("|")
        ))
    } else {
        pattern!(format!(
            r"^\s*(?:[-*•·]\s*)?({})\s*(?::|为|是|到|至)\s*(.+)$",
            MARKERS.join("|")
        ))
    }
}

pub fn has_signup_field(body: &str) -> bool {
    clauses(&plain(body)).any(|clause| field("EVENT").is_match(clause))
}

fn fields(e: &Evidence, group: &str, kind: &str) -> Vec<(TimingRule, Date)> {
    if group.is_empty() || e.approximate {
        return Vec::new();
    }
    let text = plain(&e.body);
    let unsure = pattern!(
        r"[？?]|暂定|待定|可能|预计|是否|如果|示例|原定|已经提交|已提交|提交成功|提交记录|提交于|作答记录|(?:请勿|不要|不会|并非|不是).{0,10}(?:提交|关闭|关门)"
    );
    if unsure.is_match(&text)
        || question(&text)
        || revision_cue(&text)
        || kind == "EVENT" && (!opening_notice(&text) || signup_links(&e.body).len() > 1)
        || kind == "HOMEWORK" && multiple_assignments(&e.body, &text)
    {
        return Vec::new();
    }
    clauses(&text)
        .filter_map(|clause| {
            let values = field(kind).captures(clause)?;
            let date = timing_value(&values[2], e.time)?;
            Some((
                TimingRule {
                    kind: kind.into(),
                    group: group.into(),
                    marker: values[1].into(),
                },
                date,
            ))
        })
        .collect()
}

fn learned<'a>(
    observations: impl Iterator<Item = (&'a Evidence, String)>,
    kind: &str,
    rules: &[TimingRule],
) -> DeadlineBasis {
    let mut result = DeadlineBasis::default();
    let mut basis = None;
    let mut copies = HashMap::new();
    for (e, group) in observations {
        if !rules.iter().any(|r| r.kind == kind && r.group == group) {
            continue;
        }
        let matches: Vec<_> = fields(e, &group, kind)
            .into_iter()
            .filter(|(rule, _)| rules.contains(rule))
            .collect();
        if matches.is_empty() {
            continue;
        }
        if kind == "EVENT" {
            if chat_signup_cutoff(&e.body, e.time).is_some_and(|field| field.conflict) {
                return DeadlineBasis::disputed(e, e);
            }
            let body = normalize(&e.body).replace("\r\n", "\n");
            if copies
                .get(&body)
                .is_some_and(|&at| e.time.saturating_sub(at) <= COPY_WINDOW)
            {
                continue;
            }
            copies.entry(body).or_insert(e.time);
        }
        for (_, date) in matches {
            if result.date.is_some_and(|old| !old.compatible(date)) {
                return DeadlineBasis::disputed(basis.unwrap_or(e), e);
            }
            if result.date.is_none_or(|old| old.time.is_none()) {
                result = DeadlineBasis::observed(date, ProofKind::LearnedNotice, e);
                basis = Some(e);
            }
        }
    }
    result
}

pub(crate) fn learned_homework(notices: Vec<&Evidence>, rules: &[TimingRule]) -> DeadlineBasis {
    if !rules.iter().any(|r| r.kind == "HOMEWORK") {
        return DeadlineBasis::default();
    }
    learned(distinct_homework(notices).into_iter(), "HOMEWORK", rules)
}

pub fn signup_deadline(originals: &[Evidence], rules: &[TimingRule]) -> DeadlineBasis {
    if !rules.iter().any(|r| r.kind == "EVENT") {
        return DeadlineBasis::default();
    }
    let mut ordered: Vec<_> = originals.iter().filter(|e| !e.approximate).collect();
    ordered.sort_by_key(|e| e.time);
    learned(ordered.into_iter().map(|e| (e, group(e))), "EVENT", rules)
}

/// Only exact, authenticated course readings can teach a chat marker. Replays
/// are removed before the training window is applied.
pub fn homework_samples(
    assignment: &str,
    originals: &[Evidence],
    detail: Option<i64>,
    since: i64,
) -> Vec<TimingSample> {
    if assignment.is_empty()
        || !originals
            .iter()
            .any(|e| !e.approximate && e.time >= since && !group(e).is_empty())
    {
        return vec![];
    }
    let Some(reference) = learning_reference(originals, detail) else {
        return vec![];
    };
    let mut samples = Vec::new();
    let originals = originals.iter().filter(|e| !e.approximate).collect();
    for (e, group) in distinct_homework(originals) {
        if e.time < since {
            continue;
        }
        for (rule, reported) in fields(e, &group, "HOMEWORK") {
            samples.push(TimingSample {
                assignment: assignment.into(),
                rule,
                reported,
                reference,
            });
        }
    }
    samples
}

fn disagrees(sample: &TimingSample) -> bool {
    from_time(sample.reference, false).is_none_or(|date| !sample.reported.compatible(date))
}

fn independent(samples: &[&TimingSample]) -> bool {
    for (index, first) in samples.iter().enumerate() {
        if first.reported.exact_time().is_none() {
            continue;
        }
        if samples[index + 1..].iter().any(|other| {
            other.reported.exact_time().is_some()
                && first.reference != other.reference
                && assignment_match(&first.assignment, &other.assignment) == 0
        }) {
            return true;
        }
    }
    false
}

pub fn timing_candidates(samples: &[TimingSample]) -> Vec<TimingRule> {
    let mut groups: BTreeMap<&TimingRule, Vec<&TimingSample>> = BTreeMap::new();
    for sample in samples.iter().filter(|s| s.rule.valid()) {
        groups.entry(&sample.rule).or_default().push(sample);
    }
    let mut candidates: Vec<_> = groups
        .into_iter()
        .filter(|(_, group)| !group.iter().any(|s| disagrees(s)) && independent(group))
        .map(|(rule, _)| rule.clone())
        .collect();
    candidates.sort_by(|a, b| a.marker.cmp(&b.marker).then(a.group.cmp(&b.group)));
    candidates.truncate(LIMIT);
    candidates
}

pub fn timing_conflicts(samples: &[TimingSample]) -> Vec<TimingRule> {
    samples
        .iter()
        .filter(|s| disagrees(s))
        .map(|s| s.rule.clone())
        .collect::<BTreeSet<_>>()
        .into_iter()
        .collect()
}

fn signup_key(address: &str) -> Option<String> {
    if address.len() > 4096 {
        return None;
    }
    let mut url = Url::parse(address).ok()?;
    if url.scheme() != "https"
        || !url.has_host()
        || !url.username().is_empty()
        || url.password().is_some()
        || pattern!(r"(?i)\.(?:pdf|docx?|xlsx?|pptx?|zip|rar|png|jpe?g)$").is_match(url.path())
    {
        return None;
    }
    let tracking = pattern!(
        r"(?i)^(?:utm_(?:source|medium|campaign|term|content|id|source_platform|creative_format|marketing_tactic)|gclid|fbclid|msclkid)$"
    );
    if let Some(query) = url.query() {
        let kept = query
            .split('&')
            .filter(|pair| !tracking.is_match(pair.split('=').next().unwrap_or("")))
            .collect::<Vec<_>>()
            .join("&");
        url.set_query((!kept.is_empty()).then_some(&kept));
    }
    if url.fragment() == Some("") {
        url.set_fragment(None);
    }
    let matches = url.query().is_some()
        || url.fragment().is_some()
        || pattern!(r"/[^/]+/[^/]+/?$|[0-9]").is_match(url.path());
    matches.then(|| url.to_string())
}

fn signup_links(body: &str) -> BTreeSet<String> {
    let label = pattern!(
        r"^(?:请\s*)?(?:(?:点此|点击(?:此处|这里)?)\s*)?(?:在线|线上|本次|活动)?(?:报名|登记|注册)(?:入口|链接|表单|地址|网址|页面|表)?\s*[:：]?\s*$"
    );
    urls()
        .find_iter(body)
        .filter_map(|m| {
            let prefix = body[..m.start()].trim_end_matches(char::is_whitespace);
            let lead = prefix
                .rsplit(['\n', '\r', '。', '，', ',', '；', ';'])
                .next()?
                .trim_start();
            let boundary = body[..m.start()]
                .ends_with(|ch: char| ch == ':' || ch == '：' || ch.is_whitespace());
            if !boundary || !label.is_match(lead) {
                return None;
            }
            signup_key(
                m.as_str()
                    .trim_end_matches(|ch: char| "）)]】}>.,;!?".contains(ch)),
            )
        })
        .collect()
}

fn review_title(raw: &str) -> Option<String> {
    let text = normalize(raw);
    let title =
        pattern!(r"^(?:【(?:报名|报名通知|活动报名)】|(?:报名通知|开始报名|活动报名)\s*:)\s*")
            .replace(&text, "");
    if title.contains('?') || !opening_notice(&title) {
        return None;
    }
    let title =
        pattern!(r"[\s:!。]*(?:的?报名(?:通知|公告|已?开始|已?开放)?|开始报名|开放报名)[\s:!。]*$")
            .replace(&title, "");
    let title = title.trim();
    if title.encode_utf16().count() > 120 || title.chars().filter(|c| c.is_alphanumeric()).count() < 5
        || pattern!(r"^(?:本次|本场|此次|今日|今天|明天)?(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课|项目|活动通知)$").is_match(title) { return None; }
    Some(title.into())
}

fn same_signup_copy(e: &Evidence, title: &str, form: &str) -> bool {
    let links = signup_links(&e.body);
    if links.len() != 1 || !links.contains(form) {
        return false;
    }
    let mut lines = e.body.trim().lines().filter(|line| !line.trim().is_empty());
    let Some(mut first) = lines.next() else {
        return false;
    };
    if pattern!(r"^(?:【(?:报名|报名通知|活动报名)】|(?:报名通知|开始报名|活动报名)\s*:)$")
        .is_match(&normalize(first))
    {
        let Some(next) = lines.next() else {
            return false;
        };
        first = next;
    }
    lines.next().is_some() && review_title(first).as_deref() == Some(title)
}

fn signup_samples(item: &Item, since: i64) -> Option<Vec<TimingSample>> {
    let due = item.due?;
    let state = general(item);
    if item.attention
        || state.status != "OPEN"
        || state.reference.is_empty()
        || state.publisher.is_empty()
    {
        return None;
    }
    let latest = item
        .evidence
        .iter()
        .filter(|e| {
            e.channel == "WEB"
                && !e.approximate
                && e.time >= since
                && e.origin.ends_with(" · 公告正文")
        })
        .max_by_key(|e| e.time)?;
    let article = Url::parse(&latest.link).ok()?;
    if article.scheme() != "https"
        || !article.username().is_empty()
        || article.password().is_some()
        || state.publisher != article.origin().ascii_serialization()
        || latest.time > due
    {
        return None;
    }
    let body = latest.body.replace("\r\n", "\n");
    let mut lines = body.splitn(4, '\n');
    let title = review_title(lines.next()?)?;
    if lines.next()? != latest.link {
        return None;
    }
    let form = signup_key(lines.next()?.strip_prefix("报名入口 ")?)?;
    if form != signup_key(&item.link)?
        || exact_signup_publication(lines.next()?, latest.time)? != due
    {
        return None;
    }
    let mut samples = Vec::new();
    for e in item
        .evidence
        .iter()
        .filter(|e| !e.approximate && e.time >= since && e.time <= due)
    {
        let group = group(e);
        if group.is_empty() || !same_signup_copy(e, &title, &form) {
            continue;
        }
        for (rule, reported) in fields(e, &group, "EVENT") {
            samples.push(TimingSample {
                assignment: form.clone(),
                rule,
                reported,
                reference: due,
            });
        }
    }
    Some(samples)
}

pub fn timing_samples(inbox: &Inbox, since: i64) -> Vec<TimingSample> {
    let events = Rule::from_inbox(inbox).includes_kind("EVENT");
    let mut result = Vec::new();
    for item in inbox
        .items
        .iter()
        .filter(|item| !item.sample && item.updated >= since)
    {
        if events && item.kind == "EVENT" {
            if let Some(samples) = signup_samples(item, since) {
                result.extend(samples);
            }
        }
        if item.kind != "HOMEWORK" {
            continue;
        }
        let Some(key) = assignment_key(&item.link) else {
            continue;
        };
        let formal = item.identity.contains(":chaoxing:")
            || item.identity.starts_with("live:sync:")
                && item.evidence.iter().any(|e| {
                    e.channel == "CHAOXING"
                        && !e.approximate
                        && assignment_key(&e.link)
                            .is_some_and(|candidate| assignment_match(&key, &candidate) > 0)
                });
        if !formal {
            continue;
        }
        let state = general(item);
        let detail = item
            .work
            .as_ref()
            .and_then(|work| work.deadline)
            .filter(|&ms| {
                !state.pending()
                    && item.due.is_none_or(|due| due == ms)
                    && state
                        .deadline_day
                        .is_none_or(|day| from_time(ms, false).is_some_and(|d| d.day == day))
            });
        result.extend(homework_samples(&key, &item.evidence, detail, since));
    }
    result
}
