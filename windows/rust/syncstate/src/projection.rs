//! Convert native cards to portable fields and restore only the fields owned
//! by synchronization. A downloaded summary never fabricates local evidence.
use crate::{
    identity::{confirmed_action, prefix_units, restored, sync_only, RESTORED},
    journal::{NativeItem, Projection},
    model::*,
    settings::digest,
};
use easyddl_course_links::assignment_key;
use easyddl_dates::{
    all_day, decode_saved, from_time, Date, DeadlineEdit, DeadlineResolver, Saved,
};
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_rules::normalize;
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use uuid::Uuid;

fn copied_chat(source: &Evidence) -> bool {
    if source.channel != "WECHAT" {
        return false;
    }
    if source.key.starts_with("wechat-copy:") {
        return true;
    }
    let strip = pattern!(r"[ \t\n\r\x0b\x0c]+");
    let origin = strip.replace_all(&source.origin, "");
    let body = strip.replace_all(source.body.trim(), " ");
    source.key
        == digest(&format!(
            "live:wechat-copy:2:{origin}\n{}\n{body}",
            source.time
        ))
        || source.key
            == digest(&format!(
                "live:wechat-copy:{origin}\n{}\n{}",
                source.time,
                strip.replace_all(&source.body, "")
            ))
}

fn approved_shapes(inbox: &Inbox) -> BTreeSet<String> {
    let mut shapes = BTreeSet::new();
    if let Ok(data) = serde_json::from_str::<Value>(inbox.get("homework.patterns")) {
        if let Some(rows) = data["rules"].as_array() {
            for row in rows.iter().take(10) {
                for field in ["notice", "assignment"] {
                    if let Some(shape) = row[field]
                        .as_str()
                        .filter(|s| !s.is_empty() && s.chars().count() <= 52)
                    {
                        shapes.insert(shape.to_string());
                    }
                }
            }
        }
    }
    shapes
}
fn approved_announcement(body: &str, shapes: &BTreeSet<String>) -> bool {
    let plain = easyddl_action_links::without_links(body);
    let question=pattern!(r"请问|我想问|问一下|怎么(?:办|交|提交|补交)|什么情况|有人知道|还有什么办法|(?:能否|是否|还能|可以).{0,8}补交[吗么？?]").is_match(body);
    let explicit=pattern!(r"^\s*(?:【群公告】|群公告[：:])|作业(?:已经|现已|已)(?:发布|布置)|作业(?:要求|题目|如下|范围)[：:]|请查收.{0,20}作业").is_match(body);
    let announcement=pattern!(r"群公告|截止|截至|作业(?:要求|布置|提交|题目|如下|内容|[：:])|交作业|提交(?:到|至|前)|请.{0,20}(?:提交|完成|上交|补交)|可(?:以)?补交|开放补交|第.{1,8}次作业|必做|作业安排|作业范围|共.{1,5}题|(?:(?:课程|期末|结课)[小大]?论文|课程报告|课程设计)[\s\S]{0,48}(?:要求|布置|截止|截至|提交|上交|选题|完成)|(?:撰写|写一篇|上交|交至|交到)[\s\S]{0,24}论文|论文[\s\S]{0,32}(?:上交|交至|交到|请[^。！？]{0,15}提交)").is_match(&plain)
        || (body.contains("作业") || body.contains("实验报告")) && easyddl_dates::revision_cue(&normalize(&plain));
    if announcement && (!question || explicit) {
        return true;
    }
    if question || shapes.is_empty() {
        return false;
    }
    let normalized = normalize(&plain);
    let clean = pattern!(r"【[^】]{1,80}】").replace_all(&normalized, "");
    let tokens = pattern!(
        r"[0-9一二两三四五六七八九十零〇]{1,5}|课后练习|提交入口|提交时间|已经发布|现已发布|已发布|正式发布|已经布置|已布置|已经提交|已提交|已批改|交齐|交全|任务书|阶段作业|课程设计|课程报告|课程任务|课程练习|随堂测验|小测验|期中|中期|期末|结课|作业|论文|报告|实验|习题|练习|测验|任务|发布|布置|通知|公告|提交|截止|完成|要求|内容|附录|说明|延期|补交|请查收|请完成|第|次|章|周|节|题|份|全|[()]"
    );
    for line in clean.lines().take(8) {
        let first = line
            .split(['，', ',', '。', '；', ';', '！', '？', '!', '?', '：', ':'])
            .next()
            .unwrap_or_default();
        let shape: String = tokens
            .find_iter(prefix_units(first, 92))
            .map(|t| {
                if pattern!(r"^[0-9一二两三四五六七八九十零〇]+$").is_match(t.as_str())
                {
                    "{n}"
                } else {
                    t.as_str()
                }
            })
            .collect();
        if shapes.contains(&shape) {
            return true;
        }
    }
    false
}
fn visible(item: &Item, shapes: &BTreeSet<String>) -> bool {
    sync_only(item)
        || item.evidence.iter().any(|e| {
            !e.approximate
                && (item.kind != "HOMEWORK"
                    || !copied_chat(e)
                    || approved_announcement(&e.body, shapes))
        })
}
pub(crate) fn has_original(item: &Item) -> bool {
    item.evidence.iter().any(|e| !e.approximate && e.time > 0)
}
fn course_outcome(item: &Item) -> Option<Outcome> {
    let mut submitted = 0;
    let mut reworked = 0;
    for line in item.extra.get("activity")?.lines() {
        let parts: Vec<_> = line.split('\t').collect();
        if !matches!(parts.len(), 3 | 5) || parts[1] != "CHAOXING" {
            continue;
        }
        let Ok(at) = parts[2].parse::<i64>() else {
            continue;
        };
        match parts[0] {
            "SUBMITTED" => submitted = submitted.max(at),
            "REOPENED" => reworked = reworked.max(at),
            _ => {}
        }
    }
    let checked = submitted.max(reworked);
    (checked > 0).then_some(Outcome {
        status: if reworked > submitted {
            CourseStatus::Rework
        } else {
            CourseStatus::Submitted
        },
        checked,
        verified: true,
    })
}

fn date_value(value: Date, corrected: bool) -> Deadline {
    Deadline {
        time: value.time,
        day: value.time.is_none().then_some(value.day),
        approximate: value.time.is_some() && value.approximate,
        corrected,
    }
}
fn status(item: &Item) -> &str {
    item.general.rsplit('\t').next().unwrap_or_default()
}
fn project(
    item: &Item,
    resolver: &DeadlineResolver,
    origins: &BTreeMap<String, String>,
) -> Result<NativeItem> {
    let original = has_original(item);
    let mut receipts = Receipts::new();
    for e in item
        .evidence
        .iter()
        .filter(|e| !e.approximate && e.time > 0 && e.channel != "APP")
    {
        receipts
            .entry(e.channel.clone())
            .and_modify(|at| *at = (*at).min(e.time))
            .or_insert(e.time);
    }
    let basis = resolver.source_basis(item);
    let source = basis
        .date
        .map(|d| date_value(d, false))
        .or_else(|| {
            all_day(item).map(|day| Deadline {
                day: Some(day),
                ..Default::default()
            })
        })
        .or_else(|| {
            (original && (status(item) == "DEADLINE_PENDING" || basis.conflict()))
                .then_some(Deadline::default())
        });
    let manual = decode_saved(&item.local_deadline)
        .map(|saved| Manual(saved.edit.date().map(|d| date_value(d, true))));
    let status = match status(item) {
        "CANCELLED" => Status::Cancelled,
        "SOURCE_MISSING" => Status::SourceMissing,
        _ if item.submitted => Status::Submitted,
        _ if item.done => Status::Done,
        _ => Status::Open,
    };
    let title = if item.title.trim().is_empty() {
        "未命名事项"
    } else {
        prefix_units(&item.title, 500)
    };
    let assignment = if item.kind == "HOMEWORK" {
        assignment_key(&item.link)
    } else {
        None
    };
    let action = confirmed_action(item, origins);
    let portable = Portable {
        summary: Summary {
            kind: item.kind.clone(),
            title: title.into(),
            collected: item.updated.max(1),
        },
        source,
        manual,
        completion: Completion {
            status,
            time: item
                .completed_at
                .filter(|t| *t > 0 && status != Status::Open),
            basis: None,
        },
        reminder: item.reminder_override,
        receipts,
        outcome: assignment.as_ref().and_then(|_| course_outcome(item)),
    };
    portable.validate()?;
    Ok(NativeItem {
        item: portable,
        assignment,
        action,
        original,
    })
}

pub(crate) fn projection(
    inbox: &Inbox,
    tracked: &BTreeSet<i64>,
    origins: &BTreeMap<String, String>,
) -> Result<Projection> {
    let mut result = Projection::new();
    let mut ids = BTreeSet::new();
    let resolver = DeadlineResolver::from_inbox(inbox);
    let shapes = approved_shapes(inbox);
    for item in &inbox.items {
        check(item.id > 0 && ids.insert(item.id))?;
        if item.sample || !tracked.contains(&item.id) && !visible(item, &shapes) {
            continue;
        }
        result.insert(item.id, project(item, &resolver, origins)?);
    }
    Ok(result)
}

fn day_for(ms: i64) -> Result<chrono::NaiveDate> {
    from_time(ms, false)
        .map(|d| d.day)
        .ok_or_else(|| "同步截止时间超出可用日期范围。".into())
}
fn correction(deadline: Option<Deadline>, now: i64) -> Result<String> {
    let edit = if let Some(d) = deadline {
        let day = if let Some(day) = d.day {
            day
        } else {
            day_for(d.time.ok_or(INVALID)?)?
        };
        DeadlineEdit {
            day: Some(day),
            time: d.time,
        }
    } else {
        DeadlineEdit::default()
    };
    Ok(Saved {
        edit,
        confirmed_at: now,
    }
    .encode())
}
fn mismatch(item: &Item, p: &Portable) -> bool {
    let c = p.effective();
    p.outcome.is_some()
        && (item.done != (c.status != Status::Open)
            || item.submitted != (c.status == Status::Submitted)
            || item.completed_at != c.time)
}

// GeneralItems.State retains the original source reference and article details.
fn general(
    item: &mut Item,
    day_change: Option<Option<chrono::NaiveDate>>,
    new_status: Option<Status>,
    kind: &str,
) {
    if day_change.is_none() && new_status.is_none() {
        return;
    }
    let fields: Vec<_> = item.general.split('\t').collect();
    let (head, old_detail, old_status) = match fields.as_slice() {
        [reference, publisher, at, status] => {
            (format!("{reference}\t{publisher}\t{at}"), "", *status)
        }
        [reference, publisher, at, detail, status] => {
            (format!("{reference}\t{publisher}\t{at}"), *detail, *status)
        }
        _ => ("\t\t0".into(), "", "OPEN"),
    };
    let detail = match day_change {
        Some(Some(day)) if kind == "SCHEDULE" => format!("calendar:0:{day}"),
        Some(Some(day)) => format!("article-day:{day}"),
        Some(None) if old_detail.starts_with("article") => "article".to_string(),
        Some(None) => String::new(),
        None => old_detail.to_string(),
    };
    let status = match new_status {
        Some(Status::Cancelled) => "CANCELLED",
        Some(Status::SourceMissing) => "SOURCE_MISSING",
        Some(_) if matches!(old_status, "CANCELLED" | "SOURCE_MISSING") => "OPEN",
        _ => old_status,
    };
    item.general = if detail.is_empty() {
        if head == "\t\t0" && status == "OPEN" {
            String::new()
        } else {
            format!("{head}\t{status}")
        }
    } else {
        format!("{head}\t{detail}\t{status}")
    };
}

pub(crate) fn restore(
    item: &mut Item,
    id: Uuid,
    before: Option<&Portable>,
    next: &Portable,
    independent: bool,
    now: i64,
) -> Result<()> {
    if before == Some(next) && !mismatch(item, next) {
        return Ok(());
    }
    let summary_changed = before.is_none_or(|prev| prev.summary != next.summary);
    let deadline_changed = before.is_none_or(|prev| prev.deadline() != next.deadline());
    if summary_changed {
        if sync_only(item) {
            item.kind = next.summary.kind.clone();
            item.updated = next.summary.collected;
        }
        item.title = next.summary.title.clone();
    }
    if item.identity.starts_with(RESTORED) && before.is_none() {
        item.identity = restored(id);
    }
    if before.is_none_or(|prev| prev.reminder != next.reminder) {
        item.reminder_override = next.reminder;
    }
    let source = if independent {
        if let Some(chosen) = next
            .manual
            .filter(|_| before.is_none_or(|prev| prev.manual != next.manual))
        {
            item.local_deadline = correction(chosen.0, now)?;
        }
        next.source
            .filter(|_| summary_changed || before.is_none_or(|prev| prev.source != next.source))
    } else {
        let date = next.deadline();
        if deadline_changed {
            item.local_deadline = if date.corrected {
                correction(Some(date), now)?
            } else {
                String::new()
            };
        }
        (summary_changed || deadline_changed).then_some(date)
    };
    let mut day_change = None;
    if let Some(d) = source.filter(|d| !d.corrected && item.evidence.is_empty()) {
        item.due = if d.approximate { None } else { d.time };
        day_change = Some(if d.approximate {
            Some(day_for(d.time.ok_or(INVALID)?)?)
        } else {
            d.day
        });
    }
    let completion = next.effective();
    let mut status = None;
    if before.is_none_or(|p| p.effective() != completion) || mismatch(item, next) {
        status = Some(completion.status);
        item.done = completion.status != Status::Open;
        item.completed_at = completion.time.filter(|_| item.done);
        item.submitted = completion.status == Status::Submitted && next.summary.kind == "HOMEWORK";
    }
    general(item, day_change, status, &next.summary.kind);
    Ok(())
}
