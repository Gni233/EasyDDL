//! Projections for read tools. Raw evidence, course work, links, addresses and
//! keys never enter an observation. A calendar day without a clock stays a day.

use crate::wire::{clip, over};
use chrono::{DateTime, Datelike, Local, NaiveDate};
use easyddl_dates::{effective_in, Date, DeadlineResolver};
use easyddl_domain::{Inbox, Item};
use easyddl_intake::Context;
use easyddl_rules::{compact, InstructionMemory};
use regex::Regex;
use serde_json::{json, Value};
use std::path::Path;
use std::sync::LazyLock;

const KINDS: &[(&str, &str)] = &[
    ("HOMEWORK", "作业"),
    ("EVENT", "报名"),
    ("REFERENCE", "资料"),
    ("OTHER", "其他主题"),
    ("SCHEDULE", "日程"),
];

pub(crate) fn when(ms: i64) -> Option<String> {
    let t = local(ms).ok()?;
    Some(t.format("%Y-%m-%dT%H:%M:%S").to_string())
}

pub(crate) fn local(ms: i64) -> Result<DateTime<Local>, String> {
    let utc = DateTime::from_timestamp_millis(ms)
        .filter(|t| (1..=9999).contains(&t.year()))
        .ok_or("请核对本机日期和时区。")?;
    Ok(utc.with_timezone(&Local))
}

pub(crate) fn focused_id(context: Context) -> Option<i64> {
    match context {
        Context::Item(id) | Context::Deadline(id) => Some(id),
        Context::General => None,
    }
}

pub(crate) fn find(inbox: &Inbox, id: i64) -> Result<&Item, String> {
    inbox
        .item(id)
        .filter(|i| easyddl_actions::visible(i) && id > 0)
        .ok_or_else(|| "找不到这条事项，请重新打开或查询。".into())
}

pub(crate) fn id(args: &Value) -> Result<i64, String> {
    args["id"]
        .as_i64()
        .filter(|id| *id > 0)
        .ok_or_else(|| "请提供有效的事项 id。".into())
}

pub(crate) fn string<'a>(args: &'a Value, key: &str, default: &'a str) -> Result<&'a str, String> {
    match args.get(key) {
        None | Some(Value::Null) => Ok(default),
        Some(Value::String(value)) => Ok(value.trim()),
        _ => Err("请核对工具参数的文字格式。".into()),
    }
}

pub(crate) fn text(raw: &str, max: usize) -> String {
    static PRIVATE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"(?i)(?:[a-z][a-z0-9+.-]*://\S+|www\.\S+|[\w.+-]+@[\w.-]+\.\w+|bearer\s+\S+|(?:wbk_|sk[-_])[\w-]{12,}|(?:password|secret|api[_-]?key|token|密码|密钥)\s*[:=：]\s*\S+)"
    ).expect("private fields")
    });
    let stripped = PRIVATE.replace_all(raw, " ");
    let cleaned:String = stripped.chars().map(|ch| {
        if ch.is_control() || matches!(ch,'\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}' | '\u{feff}') {
            ' '
        } else { ch }
    }).collect();
    let result = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    clip(&result, max).trim().into()
}

pub(crate) fn context(
    inbox: &Inbox,
    directory: &Path,
    system_dark: bool,
    now: i64,
    focus: Context,
    instruction: &str,
) -> Result<Value, String> {
    let current = local(now)?;
    let mut context = json!({
        "today":current.date_naive().to_string(),
        "zone":format!("UTC{}",current.format("%:z")),
        "interface":easyddl_appearance::context(directory, system_dark),
        "homeworkMerge":"应用会按可靠证据自动合并同一份作业，保留各来源。"
    });
    if let Some(id) = focused_id(focus) {
        let item = find(inbox, id)?;
        context["focusedItem"] = json!({"id":id,"title":text(&item.title,180)});
    }

    let memory = InstructionMemory::from_inbox(inbox);
    let notes: Vec<_> = memory
        .notes
        .iter()
        .take(16)
        .map(|n| text(n, 240))
        .filter(|s| !s.is_empty())
        .collect();
    if !notes.is_empty() {
        context["userMemory"] = json!(notes);
    }
    // Recent rule history is only relevant to a rule request. Keep local keys,
    // web addresses, stored searches and observations out of the prompt.
    if easyddl_rules::requests_rule_plan(instruction) && !memory.turns.is_empty() {
        let entries:Vec<_> = memory.turns.iter().rev().take(4).rev().map(|entry| {
            json!({"requirement":text(&entry.requirement,240),"applied":text(&entry.applied,240)})
        }).collect();
        context["confirmedHistory"] = json!(entries);
    }
    Ok(context)
}

fn summary(item: &Item, date: Option<Date>) -> Value {
    let mut sources = Vec::new();
    for evidence in &item.evidence {
        let name = match evidence.channel.as_str() {
            "WECHAT" => "微信",
            "QQ" => "QQ",
            "CHAOXING" => "学习通",
            "WEB" => "网页汇入",
            "IMPORT" => "手动导入",
            "APP" => "应用通知",
            _ => continue,
        };
        if !sources.contains(&name) {
            sources.push(name);
        }
    }
    let (kind, label) = KINDS
        .iter()
        .copied()
        .find(|(kind, _)| *kind == item.kind)
        .unwrap_or(("OTHER", "其他主题"));
    json!({
        "id":item.id, "title":text(&item.title,180), "kind":kind, "kindLabel":label,
        "day":date.map(|d| d.day.to_string()), "due":date.and_then(Date::exact_time).and_then(when),
        "done":item.done, "submitted":item.submitted, "sources":sources
    })
}

pub(crate) fn read(inbox: &Inbox, args: &Value) -> Result<Value, String> {
    let item = find(inbox, id(args)?)?;
    Ok(summary(item, effective_in(inbox, item)))
}

fn day(args: &Value, name: &str) -> Result<Option<NaiveDate>, String> {
    match args.get(name) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(value)) if value.len() == 10 => {
            NaiveDate::parse_from_str(value, "%Y-%m-%d")
                .ok()
                .filter(|day| day.to_string() == *value)
                .map(Some)
                .ok_or_else(|| "请核对日期，格式为 YYYY-MM-DD。".into())
        }
        _ => Err("请核对日期，格式为 YYYY-MM-DD。".into()),
    }
}

pub(crate) fn list(inbox: &Inbox, args: &Value) -> Result<Value, String> {
    let status = string(args, "status", "todo")?.to_ascii_lowercase();
    let keyword = string(args, "keyword", "")?;
    if over(keyword, 240) {
        return Err("查询关键词过长。".into());
    }
    let keyword = compact(keyword);
    let kind = match string(args, "kind", "")? {
        "" => None,
        value => Some(
            KINDS
                .iter()
                .find(|(key, label)| key.eq_ignore_ascii_case(value) || value == *label)
                .ok_or("无法识别的事项类型。")?
                .0,
        ),
    };
    let from = day(args, "from")?;
    let to = day(args, "to")?;
    let limit = match args.get("limit") {
        Some(amount) => amount.as_i64().ok_or("请输入整数条数。")?.clamp(1, 50) as usize,
        None => 20,
    };
    if !matches!(status.as_str(), "todo" | "done" | "all")
        || from.zip(to).is_some_and(|(a, b)| a > b)
    {
        return Err("请核对处理状态或日期范围。".into());
    }
    let resolver = DeadlineResolver::from_inbox(inbox);
    let mut candidates = Vec::new();
    for item in &inbox.items {
        if item.id <= 0
            || !easyddl_actions::visible(item)
            || (status == "todo" && item.done)
            || (status == "done" && !item.done)
            || kind.is_some_and(|k| k != item.kind)
            || (!keyword.is_empty() && !compact(&text(&item.title, 180)).contains(&keyword))
        {
            continue;
        }
        let date = resolver.effective(item);
        if from.is_some_and(|start| date.is_none_or(|d| d.day < start))
            || to.is_some_and(|end| date.is_none_or(|d| d.day > end))
        {
            continue;
        }
        candidates.push((item, date));
    }
    candidates.sort_by_key(|(_, date)| date.map(Date::order).unwrap_or(i64::MAX));
    let count = candidates.len();
    let items: Vec<_> = candidates
        .into_iter()
        .take(limit)
        .map(|(item, date)| summary(item, date))
        .collect();
    Ok(json!({
        "count":count,"returned":items.len(),"truncated":count>items.len(),"items":items
    }))
}
