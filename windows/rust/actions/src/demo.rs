//! The opt-in demo is deterministic and entirely offline. Its six original
//! notices include two independent sources for the same mathematics task.
use crate::{digest, local_time, transfers::normalize_references};
use chrono::{Datelike, Days, Local, NaiveDate, TimeZone, Timelike};
use easyddl_domain::{Evidence, Inbox, Item};
use std::collections::HashSet;

const MATH_ID: &str = "sample:course:高数:work:6";
const MATH_TITLE: &str = "第 6 次作业 多元函数微分";
const DATE_ERROR: &str = "无法生成示例日期。";

pub fn sample_status(completion: &str) -> String {
    if completion.is_empty() {
        "示例 · 不发送通知".into()
    } else {
        format!("{completion} · 示例")
    }
}

pub fn sample_instructions(item: &Item) -> String {
    if !item.sample {
        return String::new();
    }
    let mut seen = HashSet::new();
    item.evidence
        .iter()
        .filter_map(|e| Some(e.body.split_once('\n')?.1.trim()))
        .filter(|body| !body.is_empty() && seen.insert(*body))
        .collect::<Vec<_>>()
        .join("\n")
}

pub fn sample_can_change(item: &Item) -> bool {
    item.sample
        && item.kind == "HOMEWORK"
        && (item.identity == MATH_ID
            || item.title == MATH_TITLE && item.evidence.iter().any(|e| e.origin == "高数班群"))
}

fn label(date: NaiveDate) -> String {
    format!("{}月{}日", date.month(), date.day())
}

fn plus(day: NaiveDate, count: u64) -> Result<NaiveDate, String> {
    day.checked_add_days(Days::new(count))
        .ok_or_else(|| DATE_ERROR.into())
}

fn deadline(day: NaiveDate, hour: u32, minute: u32) -> Result<i64, String> {
    day.and_hms_opt(hour, minute, 0)
        .and_then(|dt| Local.from_local_datetime(&dt).earliest())
        .map(|dt| dt.timestamp_millis())
        .ok_or_else(|| DATE_ERROR.into())
}

fn notice(channel: &str, origin: &str, body: String, time: i64) -> Evidence {
    Evidence {
        channel: channel.into(),
        origin: origin.into(),
        body,
        time,
        key: digest(&format!("sample:demo-{time}")),
        ..Evidence::default()
    }
}

fn homework(title: &str, identity: &str, due: i64, evidence: Vec<Evidence>) -> Item {
    Item {
        kind: "HOMEWORK".into(),
        title: title.into(),
        identity: identity.into(),
        due: Some(due),
        updated: evidence.iter().map(|e| e.time).max().unwrap_or_default(),
        sample: true,
        evidence,
        ..Item::default()
    }
}

/// Return the merged mathematics item ID for selection in the agenda. Build
/// all rows before publishing so invalid timestamps or ID exhaustion cannot
/// leave a partially loaded sample.
pub fn load_sample(inbox: &mut Inbox, now: i64) -> Result<i64, String> {
    if let Some(existing) = inbox
        .items
        .iter()
        .find(|i| i.sample && i.kind == "HOMEWORK")
    {
        return Ok(existing.id);
    }
    let local = local_time(now)
        .filter(|_| now > 5_000)
        .ok_or_else(|| DATE_ERROR.to_owned())?;
    let first = plus(local.date_naive(), u64::from(local.hour() >= 21))?;
    let tomorrow = plus(first, 1)?;
    let later = plus(first, 3)?;
    let day = label(first);
    let next = label(tomorrow);
    let rows = [
        homework(MATH_TITLE,MATH_ID,deadline(first,22,0)?,vec![
            notice("QQ","高数班群",format!("【高数】第 6 次作业 多元函数微分，{day}晚上10点前提交。\n完成第 6 章第 3、5、8 题，写出求偏导的过程。"),now-5_000),
            notice("WECHAT","高等数学",format!("【高等数学】作业 06 多元函数微分，{day} 22:00 截止。\n第 3、5、8 题请合并成一个 PDF。"),now-4_000),
        ]),
        homework("小组作业 英文摘要","",deadline(first,23,59)?,vec![
            notice("WECHAT","大学英语 IV",format!("【大学英语】小组作业 英文摘要，{day} 23:59 截止。\n用 150 个英文单词概括研究方法和结果，每组交一份。"),now-3_000),
        ]),
        homework("第 4 次作业 指针与数组","sample:course:c 语言:work:4",deadline(tomorrow,18,0)?,vec![
            notice("QQ","C 语言课程群",format!("【C 语言】第 4 次作业 指针与数组，{next} 18:00 截止。\n用指针实现数组逆序，附上两组测试结果。"),now-2_000),
        ]),
        homework("驻波实验报告","",deadline(tomorrow,21,0)?,vec![
            notice("WECHAT","基础物理实验",format!("【物理实验】驻波实验报告，{next} 21:00 截止。\n画出共振频率与波长的关系图，附原始数据。"),now-1_000),
        ]),
        homework("第 8 次作业 图与树","sample:course:离散数学:work:8",deadline(later,23,0)?,vec![
            notice("QQ","离散数学",format!("【离散数学】第 8 次作业 图与树，{} 23:00 截止。\n完成习题 8.2 第 2、4 题，标明最小生成树的总权重。",label(later)),now),
        ]),
    ];
    let first_id = inbox
        .items
        .iter()
        .map(|i| i.id)
        .max()
        .unwrap_or_default()
        .saturating_add(1)
        .max(inbox.next_id)
        .max(1);
    let next_id = first_id
        .checked_add(rows.len() as i64)
        .ok_or_else(|| "事项编号不足，无法加载示例。".to_owned())?;
    inbox
        .items
        .extend(rows.into_iter().enumerate().map(|(index, mut row)| {
            row.id = first_id + index as i64;
            row
        }));
    inbox.next_id = next_id;
    Ok(first_id)
}

pub fn sample_change(inbox: &mut Inbox, now: i64) -> Result<i64, String> {
    let current = local_time(now)
        .filter(|_| now > 0)
        .ok_or_else(|| DATE_ERROR.to_owned())?;
    let day = plus(current.date_naive(), 5)?;
    let due = deadline(day, 22, 0)?;
    let mut extension = notice(
        "QQ",
        "高数班群",
        format!("【高数】第 6 次作业延期到 {}晚上10点。", label(day)),
        now,
    );
    // A frozen demo clock may give the extension exactly the timestamp of
    // another notice. Keep both proofs distinct and replay-safe.
    if inbox
        .items
        .iter()
        .filter(|i| i.sample)
        .flat_map(|i| &i.evidence)
        .any(|e| e.key == extension.key && e.body != extension.body)
    {
        extension.key = digest(&format!("sample:demo-{now}-extension"));
    }
    let item = inbox
        .items
        .iter_mut()
        .find(|i| sample_can_change(i))
        .ok_or_else(|| "请先载入高数作业示例。".to_owned())?;
    if item.evidence.iter().any(|e| e.key == extension.key) {
        return Ok(item.id);
    }
    if now >= item.updated && item.due != Some(due) {
        item.due = Some(due);
        item.amended = true;
        item.attention = false;
    }
    item.updated = item.updated.max(now);
    item.evidence.push(extension);
    Ok(item.id)
}

pub fn clear_samples(inbox: &mut Inbox, _now: i64) -> usize {
    let before = inbox.items.len();
    inbox.items.retain(|item| !item.sample);
    let count = before - inbox.items.len();
    if count > 0 {
        normalize_references(None, inbox);
    }
    count
}
