use crate::{date, digest, is_key};
use chrono::NaiveDate;
use easyddl_domain::{Evidence, Inbox, Item};
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{cmp::Reverse, sync::LazyLock};

#[derive(Clone, Debug, Eq, PartialEq, Ord, PartialOrd, Hash, Serialize, Deserialize)]
pub struct ItemRef {
    pub id: i64,
    pub key: String,
}

impl ItemRef {
    pub fn at(&self, id: i64) -> Self {
        Self {
            id,
            key: self.key.clone(),
        }
    }
}

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub(crate) struct General {
    pub status: &'static str,
    pub decided_at: i64,
    pub calendar: bool,
    pub all_day: Option<NaiveDate>,
    pub deadline_day: Option<NaiveDate>,
}

impl General {
    const EMPTY: Self = Self {
        status: "OPEN",
        decided_at: 0,
        calendar: false,
        all_day: None,
        deadline_day: None,
    };

    // GeneralItems.State.encode is tab-separated, including empty reference
    // and publisher fields. An optional damaged value cannot close an item.
    fn decode(saved: &str) -> Option<Self> {
        let mut fields = saved.split('\t');
        let _reference = fields.next()?;
        let _publisher = fields.next()?;
        let decided_at = fields.next()?.parse().ok()?;
        let fourth = fields.next()?;
        let mut state = Self {
            decided_at,
            ..Self::EMPTY
        };
        let wire = match fields.next() {
            None => fourth,
            Some(status) => {
                if fields.next().is_some() {
                    return None;
                }
                if let Some(day) = fourth.strip_prefix("article-day:") {
                    state.deadline_day = Some(date(day)?);
                } else if let Some(calendar) = fourth.strip_prefix("calendar:") {
                    let mut parts = calendar.split(':');
                    parts.next()?.parse::<i32>().ok()?;
                    let day = parts.next()?;
                    if !day.is_empty() {
                        state.all_day = Some(date(day)?);
                    }
                    if parts.next().is_some() {
                        parts.next()?;
                        parts.next()?.parse::<i64>().ok()?;
                        if parts.next().is_some() {
                            return None;
                        }
                    }
                    state.calendar = true;
                } else if fourth != "article" {
                    return None;
                }
                status
            }
        };
        state.status = match wire {
            "OPEN" => "OPEN",
            "RESCHEDULED" => "RESCHEDULED",
            "REOPENED" => "REOPENED",
            "CANCELLED" => "CANCELLED",
            "SOURCE_MISSING" => "SOURCE_MISSING",
            "DEADLINE_PENDING" => "DEADLINE_PENDING",
            _ => return None,
        };
        Some(state)
    }

    pub(crate) fn read(item: &Item) -> Self {
        Self::decode(&item.general).unwrap_or(Self::EMPTY)
    }
}

pub fn status(item: &Item) -> String {
    General::read(item).status.to_owned()
}

pub fn source_closed(item: &Item) -> bool {
    matches!(General::read(item).status, "CANCELLED" | "SOURCE_MISSING")
}

pub fn state(item: &Item) -> String {
    let status = General::read(item).status;
    match status {
        "CANCELLED" => "已取消",
        "SOURCE_MISSING" => "日历未显示",
        "RESCHEDULED" if !item.done => "已改期",
        "REOPENED" if !item.done && item.kind == "SCHEDULE" => "已恢复",
        "REOPENED" if !item.done => "已恢复报名",
        "DEADLINE_PENDING" if !item.done => "新截止待公布",
        _ if item.submitted => "已提交",
        _ if item.done => "已处理",
        _ => "",
    }
    .to_owned()
}

fn wechat_copy(e: &Evidence) -> bool {
    if e.channel != "WECHAT" || !is_key(&e.key) {
        return false;
    }
    // Both legacy and v2 digest inputs use java.util.regex's ASCII \s.
    let compact = |text: &str| {
        text.chars()
            .filter(|c| !c.is_ascii_whitespace() && *c != '\u{b}')
            .collect::<String>()
    };
    let origin = compact(&e.origin);
    let body = e
        .body
        .trim()
        .split(|c: char| c.is_ascii_whitespace() || c == '\u{b}')
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ");
    let time = e.time;
    digest(&format!("live:wechat-copy:2:{origin}\n{time}\n{body}")) == e.key
        || digest(&format!(
            "live:wechat-copy:{origin}\n{time}\n{}",
            compact(&e.body)
        )) == e.key
}

fn announcement(e: &Evidence, recognizes: &impl Fn(&str) -> bool) -> bool {
    static QUESTION: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"请问|我想问|问一下|怎么(?:办|交|提交|补交)|什么情况|有人知道|还有什么办法|(?:能否|是否|还能|可以).{0,8}补交[吗么？?]").expect("question pattern")
    });
    static EXPLICIT: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"^\s*(?:【群公告】|群公告[：:])|作业(?:已经|现已|已)(?:发布|布置)|作业(?:要求|题目|如下|范围)[：:]|请查收.{0,20}作业").expect("assignment pattern")
    });
    static NOTICE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(concat!(
        r"群公告|截止|截至|作业(?:要求|布置|提交|题目|如下|内容|[：:])|交作业|提交(?:到|至|前)|请.{0,20}(?:提交|完成|上交|补交)|可(?:以)?补交|开放补交|第.{1,8}次作业|必做|作业安排|作业范围|共.{1,5}题",
        r"|(?:(?:课程|期末|结课)[小大]?论文|课程报告|课程设计)[\s\S]{0,48}(?:要求|布置|截止|截至|提交|上交|选题|完成)",
        r"|(?:撰写|写一篇|上交|交至|交到)[\s\S]{0,24}论文|论文[\s\S]{0,32}(?:上交|交至|交到|请[^。！？]{0,15}提交)",
    )).expect("announcement pattern")
    });
    let body = &e.body;
    let question = QUESTION.is_match(body);
    if question && !EXPLICIT.is_match(body) {
        return false;
    }
    NOTICE.is_match(body)
        || (body.contains("作业") || body.contains("实验报告"))
            && [
                "延期", "延后", "推迟", "改期", "顺延", "延长", "延到", "延至", "延为", "延成",
            ]
            .iter()
            .any(|s| body.contains(s))
        || !question
            && (e
                .extra
                .get("recognizedHomework")
                .is_some_and(|v| v == "true")
                || recognizes(body))
}

fn sync_only(item: &Item) -> bool {
    item.identity.starts_with("live:sync:") && item.evidence.is_empty()
}

/// Approximate backfill alone is never shown. An imported WeChat question
/// cannot create a task without a real announcement or another original.
pub fn visible(item: &Item) -> bool {
    visible_with(item, |_| false)
}

pub fn visible_with(item: &Item, recognizes: impl Fn(&str) -> bool) -> bool {
    sync_only(item)
        || item.evidence.iter().any(|e| {
            !e.approximate
                && (item.kind != "HOMEWORK"
                    || item.sample
                    || !wechat_copy(e)
                    || announcement(e, &recognizes))
        })
}

pub fn items(inbox: &Inbox) -> Vec<&Item> {
    let mut rows = inbox
        .items
        .iter()
        .filter(|i| visible(i))
        .collect::<Vec<_>>();
    rows.sort_by_key(|i| (i.done, i.due.is_none(), i.due, Reverse(i.updated)));
    rows
}

pub fn item_ref(inbox: &Inbox, id: i64) -> Option<ItemRef> {
    let item = inbox.item(id).filter(|i| visible(i))?;
    let key = if sync_only(item) {
        digest(&item.identity)
    } else {
        item.evidence
            .iter()
            .find(|e| !e.approximate && !e.key.is_empty())?
            .key
            .clone()
    };
    Some(ItemRef { id, key })
}

fn sync_alias(inbox: &Inbox, id: i64, key: &str) -> bool {
    // Parse only for the rare reference whose evidence no longer resides on
    // the item. Journal redirects hold UUIDs, not local IDs.
    let raw = inbox.get("sync.journal");
    if !is_key(key) || !raw.contains("actionRedirects") {
        return false;
    }
    let Ok(journal) = serde_json::from_str::<Value>(raw) else {
        return false;
    };
    let Some(links) = journal["links"].as_array() else {
        return false;
    };
    let Some(aliases) = journal["state"]["actionRedirects"].as_array() else {
        return false;
    };
    let Some(uuid) = links
        .iter()
        .find(|row| row[0].as_i64() == Some(id))
        .and_then(|row| row[1].as_str())
    else {
        return false;
    };
    aliases.iter().any(|row| {
        row[1].as_str() == Some(uuid)
            && row[0]
                .as_str()
                .is_some_and(|from| digest(&format!("live:sync:{from}")) == key)
    })
}

/// A reference is valid only while its original proof still resolves. Do not
/// fall back to a positional index after a merge, deletion or split.
pub fn remembered_item<'a>(inbox: &'a Inbox, reference: &ItemRef) -> Option<&'a Item> {
    if reference.id <= 0 || reference.key.is_empty() {
        return None;
    }
    let original = reference.id;
    let key = &reference.key;
    let mut owner = original;
    if let Some(destination) = inbox.fields.get(&format!("movedOriginal.{original}.{key}")) {
        owner = destination.parse().ok()?;
    }
    for _ in 0..=inbox.fields.len() {
        let Some(next) = inbox.fields.get(&format!("merged.{owner}")) else {
            let item = inbox.item(owner).filter(|i| visible(i))?;
            let proof = item.evidence.iter().any(|e| e.key == *key)
                || item.identity.starts_with("live:sync:") && digest(&item.identity) == *key
                || owner != original && inbox.get(&format!("mergedProof.{original}")) == key
                || sync_alias(inbox, owner, key);
            return proof.then_some(item);
        };
        owner = next.parse().ok()?;
        if owner <= 0 || owner == original {
            return None;
        }
    }
    None
}
