use crate::matching::{combined, explicit_title, signatures};
use crate::patterns::{self, Patterns};
use crate::util::*;
use easyddl_dates as dates;
use easyddl_domain::{Inbox, Input};
use easyddl_rules::{Exclusion, Rule};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Default, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Candidate {
    pub kind: String,
    pub title: String,
    pub key: String,
    pub link: String,
    pub due: Option<i64>,
    pub is_change: bool,
}

#[derive(Clone, Default, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Probe {
    pub candidate: Option<Candidate>,
    pub included: bool,
    pub cause: String,
    pub word: String,
}

impl Probe {
    fn new(candidate: Option<Candidate>, cause: &str) -> Self {
        Self {
            candidate,
            included: cause == "INCLUDED",
            cause: cause.into(),
            word: String::new(),
        }
    }
    pub fn explanation(&self) -> String {
        match self.cause.as_str() {
            "INCLUDED" => "原文符合当前汇入规则",
            "SOURCE" => "这个来源未纳入当前汇入规则",
            "KIND" => "识别出的事项类型未纳入当前范围",
            "EXCLUDED_WORD" => return format!("命中排除词「{}」", self.word),
            "REQUIRED_WORD" if !self.word.is_empty() => {
                return format!("缺少关键词「{}」", self.word)
            }
            "REQUIRED_WORD" => "原文和来源名称未命中当前关键词",
            "TOPIC" => "原文未命中当前主题词",
            "GROUP_REQUIRED" => "当前范围需要可核对的群聊名称",
            "GROUP_OUTSIDE" => "这个群名未匹配当前汇入范围",
            "COURSE_GROUP" => "缺少能确认本学期课程群的记录",
            "HOMEWORK_DATE" => "发送日期早于作业的四个月范围",
            "NOT_ANNOUNCEMENT" => "原文尚未识别为作业布置或明确变更",
            "FEED_ADDRESS" => "这个地址尚未作为网页源接入",
            _ => "原文尚未识别为可汇入事项",
        }
        .into()
    }
}

pub(crate) fn course_deliverable(body: &str) -> bool {
    re!(r"(?s)(?:(?:课程|期末|结课)[小大]?论文|课程报告|课程设计).{0,48}(?:要求|布置|截止|截至|提交|上交|选题|完成)|(?:撰写|写一篇|上交|交至|交到).{0,24}论文|论文.{0,32}(?:上交|交至|交到|请[^。！？]{0,15}提交)").is_match(body)
}

pub(crate) fn signup_question(text: &str) -> bool {
    re!(r"请问|我想问|问一下|有人知道|是否(?:已经|还可以|能)?报名|还能报名吗|怎么报名|如何取消报名")
        .is_match(text)
}

pub(crate) fn cancelled(text: &str) -> bool {
    re!(r"取消(?:本次|此次|本场)(?:活动|讲座|比赛|会议|论坛)").is_match(text) ||
    re!(r"(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)(?:已|已经|现已|确认|决定|将)?取消").find_iter(text)
        .any(|m|!re!(r"^(?:方式|规则|条件|报名|按钮|说明|申请|权限|吗)").is_match(&text[m.end()..]))
}

pub(crate) fn reopened(text: &str) -> bool {
    re!(r"恢复报名|重新开放报名|重新开始报名|报名重新开放").is_match(text)
}

pub(crate) fn opening(text: &str) -> bool {
    !signup_question(text) && !cancelled(text) && !reopened(text)
}

fn event(text: &str, link: &str, import: bool) -> bool {
    if signup_question(text) {
        return false;
    }
    cancelled(text)||reopened(text)
        ||re!(r"报名(?:已|现已)?(?:开放|开始|启动|入口|链接|截止|时间)|请.{0,12}报名|招募|名额|注册截止").is_match(text)
        ||re!(r"报名|报满|招募|名额|注册截止").is_match(text)&&(import||!link.is_empty()||text.contains("截止")||text.contains("截至"))
        ||re!(r"活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课").is_match(text)&&(text.contains("改期")||text.contains("延期"))
}

fn meeting(text: &str) -> bool {
    re!(r"会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试")
        .is_match(text)
}

fn generic_schedule(text: &str) -> bool {
    re!(r"^(?:本次|近期|下次|本周|每周)?(?:会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试|活动|日程)(?:通知|安排)?$").is_match(text)
}

pub fn schedule_title(text: &str) -> Option<String> {
    let name = compact(text);
    let name = name.strip_prefix("关于").unwrap_or(&name);
    let name = re!(r"(?:的通知|通知|安排)$").replace(name, "");
    (name.chars().count() >= 4 && !generic_schedule(&name)).then(|| name.into_owned())
}

fn uncertain(text: &str) -> bool {
    re!(r"请问|是否|能否|要不要|可以吗|有空吗|暂定|待定|建议|如果|可能|[?？]").is_match(text)
}

fn other_clock(text: &str) -> bool {
    re!(r"原定|改期|调整|推迟|提前|延期|取消|报名|截止|截至|签到").is_match(text)
}

pub fn schedule_start(raw: &str, time: i64) -> Option<i64> {
    let mut result = None;
    let text = normalize(&without_links(raw));
    for line in text.split(['\r', '\n', ',', '，', '。', '；', ';']) {
        let Some(cap)=re!(r"^(?:(?:(?:会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试|活动)(?:的)?)?(?:(?:开始|召开|举办|举行)(?:时间|时刻)?|时间))[:\s]+(.+)$").captures(line.trim())else{continue;};
        let raw = &cap[1];
        if other_clock(raw) || uncertain(raw) {
            continue;
        }
        let first = raw.split(['至', '到', '~', '—', '–']).next()?;
        let first = if let Some(range) = re!(r":[0-9]{2}-[0-9]").find(first) {
            &first[..range.start() + 3]
        } else {
            first
        };
        let at = dates::deadline(first, time)?;
        if result.is_some_and(|other| other != at) {
            return None;
        }
        result = Some(at);
    }
    result
}

pub(crate) fn item_title(text: &str) -> String {
    let text = urls().replace_all(text, "");
    let text = re!(r"^\s*【[^】]+】\s*").replace(&text, "");
    let first = text
        .trim()
        .split(['\n', '\r', '，', ',', '。', '；', ';'])
        .next()
        .unwrap_or_default()
        .trim();
    title_limit(if first.is_empty() {
        "分享的链接"
    } else {
        first
    })
}

fn identity(kind: &str, text: &str, title: &str, context: &str, link: &str) -> String {
    if kind == "HOMEWORK" {
        let tagged = re!(r"【([^】]{1,24})】|《([^》]{1,24})》\s*(?:第|作业|实验)")
            .captures(text)
            .and_then(|c| c.get(1).or_else(|| c.get(2)))
            .map(|m| m.as_str());
        let course = tagged.or_else(|| {
            re!(r"高等数学|高数|计组|计算机组成原理|大学英语")
                .is_match(&normalize(context))
                .then_some(context)
        });
        if let Some(course) = course {
            if let Some(signature) = signatures(text)
                .into_iter()
                .find(|s| s.starts_with("work:") || s.starts_with("lab:"))
            {
                let label = normalize(course)
                    .replace("高等数学", "高数")
                    .replace("计算机组成原理", "计组");
                let label = re!(r"(?:班)?群$").replace(&label, "");
                return format!("course:{label}:{signature}");
            }
        }
    }
    if !link.is_empty() {
        if matches!(kind, "EVENT" | "REFERENCE" | "SCHEDULE") {
            return link_key(link)
                .map(|k| format!("{kind}:link:{k}"))
                .unwrap_or_default();
        }
        if let Some(parsed) = https(link) {
            if kind != "HOMEWORK" || !matches!(parsed.path(), "" | "/") || parsed.query().is_some()
            {
                return format!("{kind}:link:{}", link.split('#').next().unwrap_or_default());
            }
        }
    }
    let title_key = normalize(title);
    let title_key = re!(r"[\s:：·【】《》]+").replace_all(&title_key, "");
    if matches!(kind, "EVENT" | "REFERENCE")
        && !change(title)
        && title_key.encode_utf16().count() >= 9
    {
        format!("{kind}:title:{title_key}")
    } else {
        String::new()
    }
}

fn change(s: &str) -> bool {
    re!(r"延期|延后|改期|截止(?:时间)?(?:改为|变更|调整)").is_match(s)
}

pub(crate) fn course_input(input: &Input) -> bool {
    input.evidence.channel == "CHAOXING"
        && (!input.identity.is_empty()
            || input.extra.contains_key("provider")
            || !input.status.is_empty()
            || !input.deadline.is_empty())
}

pub(crate) fn valid_kind(kind: &str) -> bool {
    matches!(
        kind,
        "HOMEWORK" | "EVENT" | "REFERENCE" | "OTHER" | "SCHEDULE"
    )
}

pub(crate) fn automatic(input: &Input) -> bool {
    !input.sample && !input.evidence.key.is_empty()
}

pub(crate) fn parse(input: &Input, force: &str) -> Option<Candidate> {
    let e = &input.evidence;
    let body = e.body.trim();
    if body.is_empty() || !force.is_empty() && !valid_kind(force) {
        return None;
    }
    let raw = urls().replace_all(body, "");
    let text = raw.trim().nfkc().collect::<String>();
    let mut title = if input.title.trim().is_empty() {
        item_title(&text)
    } else {
        title_limit(&input.title)
    };
    let supplied = https(&e.link).is_some();
    let mut link = if supplied {
        e.link.clone()
    } else {
        links(body).next().unwrap_or_default().to_string()
    };
    if course_input(input) {
        let due = input.due.or_else(|| {
            dates::list_time(
                &format!("{}\n截止时间 {}", input.status, input.deadline),
                e.time,
            )
        });
        return Some(Candidate {
            kind: "HOMEWORK".into(),
            title,
            key: input.identity.clone(),
            link,
            due,
            is_change: false,
        });
    }
    let schedule_title = re!(r"^【([^】]{4,72})】")
        .captures(text.trim_start())
        .and_then(|m| m.get(1))
        .map(|m| m.as_str())
        .filter(|s| meeting(s) && !generic_schedule(s))
        .unwrap_or(&title);
    let start = if meeting(schedule_title) && !other_clock(schedule_title) && !uncertain(&text) {
        schedule_start(&text, e.time)
    } else {
        None
    };
    let import = matches!(e.channel.as_str(), "IMPORT" | "WEB");
    let kind = if !force.is_empty() {
        force
    } else if event(&text, &link, import) {
        "EVENT"
    } else if re!(r"作业|课后练习|习题|实验报告|提交实验|交实验").is_match(&text)
        || course_deliverable(&text)
    {
        "HOMEWORK"
    } else if start.is_some() {
        "SCHEDULE"
    } else if re!(r"资料|文档|附件|讲义|指南|手册|教程").is_match(&text)
        || import && !link.is_empty()
    {
        "REFERENCE"
    } else if import {
        "OTHER"
    } else {
        return None;
    };
    let article = e.channel == "WEB" && flag(&input.extra, "article");
    let mut changed = if article {
        input.status == "RESCHEDULED" || flag(&input.extra, "isChange")
    } else {
        kind != "REFERENCE" && change(&text)
            || kind == "EVENT"
                && re!(r"(?:报名|登记)(?:截止(?:时间)?)?\s*(?:延期|延后|调整|改为|变更)")
                    .is_match(&text)
    };
    let mut due = input.due;
    match kind {
        "HOMEWORK" => {
            if chat(&e.channel) && combined(body) {
                return Some(Candidate {
                    kind: kind.into(),
                    title: "多项作业通知".into(),
                    ..Default::default()
                });
            }
            if chat(&e.channel) && input.title.is_empty() {
                let explicit = explicit_title(body);
                if !explicit.is_empty() {
                    title = explicit;
                }
            }
            let actions = assignment_links(body);
            if actions.len() > 1 {
                link.clear();
            } else if let Some(address) = actions.first() {
                link.clone_from(address);
            }
            if !article {
                let revision = dates::revision(body, e.time);
                changed = revision.is_some();
                if let Some(date) = revision {
                    due = date.exact_time();
                } else if due.is_none() && !dates::revision_cue(&text) {
                    if chat(&e.channel){due=dates::notice_deadline(body,e.time).and_then(|d|d.exact_time());}
                    else if re!(r"截止|截至|到期|最晚|报名结束|[点时分\d]\s*前|前\s*(?:交|提交|完成|填|报名)").is_match(&text){
                        let plain=re!(r"第[ \t]*\d{1,3}(?:\.\d{1,3}){1,3}[ \t]*[章节题]|(?:习题|§)[ \t]*\d{1,3}(?:\.\d{1,3}){1,3}[ \t]*第[ \t]*\d").replace_all(&text," ");
                        due=dates::deadline(&plain,e.time);
                    }
                }
            }
        }
        "EVENT" if !article && !signup_question(&text) => {
            let signups = signup_links(body);
            if signups.len() > 1 {
                link.clear();
            } else if let Some(url) = signups.first() {
                link.clone_from(url);
            }
            if due.is_none() {
                due = dates::event_deadline(body, e.time).and_then(|d| d.exact_time());
            }
        }
        "SCHEDULE" => {
            if input.title.trim().is_empty() {
                title = schedule_title.to_owned();
            }
            if !article {
                due = due.or(start);
            }
            changed = false;
        }
        _ => {}
    }
    let key = if !input.identity.is_empty() {
        input.identity.clone()
    } else if kind == "SCHEDULE" {
        String::new()
    } else {
        identity(kind, &text, &title, &e.origin, &link)
    };
    Some(Candidate {
        kind: kind.into(),
        title,
        key,
        link,
        due,
        is_change: changed,
    })
}

/// Parse content only. Rule filtering and learned mappings are applied by probe.
pub fn candidate(input: &Input) -> Option<Candidate> {
    parse(input, &input.kind)
}

pub(crate) fn classified(input: &Input, rule: &Rule, patterns: &Patterns) -> Option<Candidate> {
    let e = &input.evidence;
    let mut found = candidate(input);
    if input.kind.is_empty()
        && found.as_ref().is_none_or(|c| c.kind == "OTHER")
        && !patterns::question(&e.body)
        && !patterns.keys(&e.body).is_empty()
    {
        found = parse(input, "HOMEWORK");
    }
    if !input.sample
        && !course_input(input)
        && !flag(&input.extra, "article")
        && !input.extra.contains_key("calendar")
        && (input.kind.is_empty() || input.kind == "OTHER")
        && e.channel != "APP"
        && rule.accepts_topic(input)
        && !found.as_ref().is_some_and(|c| {
            c.kind == "HOMEWORK"
                || matches!(c.kind.as_str(), "EVENT" | "SCHEDULE")
                    && rule.accepts_input(input, &c.kind, "")
        })
    {
        let address = links(&e.body).next().unwrap_or_default();
        let keys: BTreeSet<_> = links(&e.body).filter_map(link_key).collect();
        let link = if keys.len() > 1 {
            String::new()
        } else {
            address.to_string()
        };
        let key = link_key(&link)
            .map(|k| format!("OTHER:link:{k}"))
            .unwrap_or_default();
        found = Some(Candidate {
            kind: "OTHER".into(),
            title: found
                .map(|c| c.title)
                .unwrap_or_else(|| item_title(&e.body)),
            key,
            link,
            due: dates::topic_time(&e.body, e.time),
            is_change: false,
        });
    }
    found
}

pub(crate) fn history_rejection(
    input: &Input,
    candidate: &Candidate,
    now: i64,
    patterns: &Patterns,
) -> Option<&'static str> {
    let e = &input.evidence;
    if candidate.kind != "HOMEWORK" {
        return None;
    }
    if (e.channel == "WEB" || chat(&e.channel)) && e.time < cutoff(now) {
        return Some("HOMEWORK_DATE");
    }
    if history(&e.key).is_some()
        && !patterns::announcement(&e.body)
        && (patterns::question(&e.body) || patterns.keys(&e.body).is_empty())
    {
        return Some("NOT_ANNOUNCEMENT");
    }
    None
}

fn refusal(rule: &Rule, input: &Input, kind: &str) -> (&'static str, String) {
    let e = &input.evidence;
    let source = if e.channel == "WEB" {
        "IMPORT"
    } else {
        e.channel.as_str()
    };
    if !rule.uses_source(source) && source != "APP" {
        return ("SOURCE", String::new());
    }
    let group = input.extra.get("group").unwrap_or(&e.origin);
    let routes = if chat(source) {
        let routes = rule.chat_routes_for_group(source, group);
        if routes.is_empty() {
            return (
                if group.is_empty() {
                    "GROUP_REQUIRED"
                } else {
                    "GROUP_OUTSIDE"
                },
                String::new(),
            );
        }
        if kind == "HOMEWORK"
            && !flag(&input.extra, "courseMatch")
            && routes.iter().all(|r| r.current_qq_courses)
        {
            return ("COURSE_GROUP", String::new());
        }
        routes
    } else if e.channel == "WEB" {
        if !rule.authorizes(input) {
            return ("FEED_ADDRESS", String::new());
        }
        vec![rule.for_web(get(&input.extra, "webAddress"))]
    } else {
        vec![rule.for_source(source)]
    };
    let mut strongest = ("KIND", String::new());
    for route in routes {
        let admission = route.admission(source, kind, &e.origin, &e.body, "");
        let code = match admission.exclusion {
            Some(Exclusion::Source) => "SOURCE",
            Some(Exclusion::Kind) => "KIND",
            Some(Exclusion::ExcludedWord) => "EXCLUDED_WORD",
            Some(Exclusion::RequiredWord) => "REQUIRED_WORD",
            Some(Exclusion::Topic) => "TOPIC",
            None => "SOURCE",
        };
        strongest = (code, admission.word);
        if !matches!(code, "KIND" | "SOURCE") {
            break;
        }
    }
    strongest
}

/// Inspect an automatic source against currently active scopes without modifying it.
pub fn probe(inbox: &Inbox, input: &Input, now: i64) -> Probe {
    let rule = Rule::from_inbox(inbox);
    let patterns = Patterns::read(inbox);
    let parsed = classified(input, &rule, &patterns);
    let Some(ref item) = parsed else {
        return Probe::new(None, "UNRECOGNIZED");
    };
    if !rule.accepts_input(input, &item.kind, "") {
        let (code, word) = refusal(&rule, input, &item.kind);
        return Probe {
            word,
            ..Probe::new(parsed, code)
        };
    }
    if let Some(rejected) = history_rejection(input, item, now, &patterns) {
        return Probe::new(parsed, rejected);
    }
    Probe::new(parsed, "INCLUDED")
}

#[cfg(test)]
mod tests {
    use super::*;
    use easyddl_domain::Evidence;
    fn row(channel: &str, body: &str) -> Input {
        Input {
            evidence: Evidence {
                channel: channel.into(),
                body: body.into(),
                time: 1_796_169_600_000,
                ..Default::default()
            },
            ..Default::default()
        }
    }
    #[test]
    fn date_fields_do_not_confuse_meeting_cutoff_and_question() {
        let e = candidate(&row(
            "QQ",
            "【机器学习讨论会】\n时间：明天 15:00-17:00\n会议号：123",
        ))
        .unwrap();
        assert_eq!(e.kind, "SCHEDULE");
        assert!(e.due.is_some());
        assert!(candidate(&row("QQ", "机器学习讨论会\n时间：明天 15:00，可以吗？")).is_none());
        assert!(candidate(&row("WECHAT", "请问讲座还能报名吗？")).is_none());
        let a = candidate(&row(
            "QQ",
            "读书会活动报名\n报名截止：\n活动时间：明天 10:00",
        ))
        .unwrap();
        assert_eq!(a.kind, "EVENT");
        assert_eq!(a.due, None);
    }
    #[test]
    fn identify_chat_and_course_work_without_metadata_title() {
        let typed=candidate(&row("QQ","课程：离散数学\n章节：第八章\n作业标题：关系与函数，证明题\n提交截止时间：2026-12-06 20:00")).unwrap();
        assert_eq!(typed.title, "关系与函数，证明题");
        let paper = candidate(&row("WECHAT", "提交课程报告，请在明天 18:00 截止前上交")).unwrap();
        assert_eq!(paper.kind, "HOMEWORK");
        let dated = candidate(&row(
            "IMPORT",
            "离散数学作业，12月15日 23:00 截止。\n完成习题 8.2 第 2、4 题",
        ))
        .unwrap();
        assert!(dated.due.is_some());
        let multi = candidate(&row("IMPORT", "作业 8.2 23:00 截止，或 8.3 23:00 截止")).unwrap();
        assert!(multi.due.is_none());
    }
    #[test]
    fn form_should_outrank_unrelated_article_address() {
        let c = candidate(&row(
            "QQ",
            "开放报名\n公告 https://else.test/summary\n报名链接：https://signup.test/form/60",
        ))
        .unwrap();
        assert_eq!(c.link, "https://signup.test/form/60");
        let both=candidate(&row("QQ","开放报名\n报名链接：https://signup.test/form/60\n报名链接：https://signup.test/form/70")).unwrap();
        assert!(both.link.is_empty());
    }
}
