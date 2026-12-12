//! Local-only candidate discovery for an explicitly requested application topic.
//! Neither a binding nor a rule is added by this module.

use super::events::general_question;
use super::parser::{clauses, date_expression, normalize, plain, question};
use super::{
    explain_marked, local_at, local_millis, revision_cue, timing_value, Date, DeadlineMarker,
    DeadlineResolver,
};
use chrono::Months;
use easyddl_course_links::{hash, valid_hash};
use easyddl_domain::Inbox;
use std::collections::{BTreeMap, HashMap};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppDeadlinePreview {
    pub item_id: i64,
    pub evidence_key: String,
    /// Only the matched deadline field is included, never the complete message.
    pub field: String,
    pub exact_time: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppDeadlineSuggestion {
    pub marker: String,
    pub previews: Vec<AppDeadlinePreview>,
}

const CUTOFF: &str = r"(?:截止|截至|到期|期满|失效|有效期?[至到]|最后期限|不晚于|最晚|最迟|(?:最晚|最迟)(?:签到|提交|送签|办理|完成|上传|填写|领取|登记|报名)|停止接收|作答结束|报名关闭|提交关闭|收件停止)(?:时间|时刻|日期|于|至|到)?";

struct Reading {
    preview: AppDeadlinePreview,
    observed_at: i64,
}

fn accepted(body: &str) -> bool {
    let forwarded = pattern!(
        r"(?m)^\s*(?:>+|[\[【(]?\s*(?:已转发|合并转发|转发自|转发来自|转发的|转发来|(?:转发(?:消息|内容|通知)?|引用(?:原文|消息)?|原消息|聊天记录|forwarded(?: message)?)(?:[\s:\]】)]|$)))"
    );
    let unsure = pattern!(
        r"[?？]|暂定|待定|可能|预计|是否|如果|示例|原定|待确认|仅供参考|听说|据说|拟定|原计划|不确定|尚未确定|已取消|已经取消|本次取消|取消本次"
    );
    !forwarded.is_match(body)
        && !unsure.is_match(body)
        && !general_question(body)
        && !question(body)
        && !revision_cue(body)
}

/// An absolute value can teach a field. A relative day or missing clock may
/// contradict another field, but can never be promoted to a training example.
fn cutoff_fields(body: &str, at: i64) -> BTreeMap<&str, Option<(String, i64)>> {
    let field = pattern!(format!(
        r"^(?:[-*•·]\s*)?([\p{{Han}}]{{0,22}}?{CUTOFF})\s*(?:为|是)?\s*(?:[:=]\s*(.+)|({}.*))$",
        date_expression()
    ));
    let misleading = pattern!(
        r"开始|发送|发布|转发|生效|创建|收录|提醒|倒计时|前的|之后|请勿|并非|不是|取消|原截止|原有效|历史"
    );
    let mut result = BTreeMap::new();
    for clause in clauses(body) {
        let Some(m) = field.captures(clause) else {
            continue;
        };
        let (Some(marker), Some(value)) = (m.get(1), m.get(2).or(m.get(3))) else {
            continue;
        };
        let marker = marker.as_str();
        if marker.encode_utf16().count() > 24 || misleading.is_match(marker) {
            continue;
        }
        let value = value.as_str().trim();
        let entry = result.entry(marker).or_insert(None);
        if entry.is_some() || !value.starts_with(|ch: char| ch.is_ascii_digit()) {
            continue;
        }
        let trimmed = pattern!(r"(?:以前|之前|前)$").replace(value, "");
        if let Some(ms) = timing_value(&trimmed, at).and_then(Date::exact_time) {
            let visible = value.split_whitespace().collect::<Vec<_>>().join(" ");
            *entry = Some((format!("{marker}：{visible}"), ms));
        }
    }
    result
}

fn changed<K: Eq + std::hash::Hash>(seen: &mut HashMap<K, Date>, key: K, date: Date) -> bool {
    let previous = seen.entry(key).or_insert(date);
    if !previous.compatible(date) {
        return true;
    }
    if previous.exact_time().is_none() && date.exact_time().is_some() {
        *previous = date;
    }
    false
}

fn independent_pair(mut readings: Vec<Reading>) -> Option<Vec<AppDeadlinePreview>> {
    if readings.len() < 2 {
        return None;
    }
    readings.sort_by_cached_key(|r| {
        (
            std::cmp::Reverse(r.observed_at),
            r.preview.item_id.to_string(),
            r.preview.evidence_key.clone(),
        )
    });
    let first = readings.first()?;
    let (mut different_date, mut different_observation) = (None, None);
    for next in readings.iter().skip(1) {
        if next.preview.exact_time != first.preview.exact_time {
            if next.observed_at != first.observed_at {
                return Some(vec![first.preview.clone(), next.preview.clone()]);
            }
            different_date = Some(next);
        } else if next.observed_at != first.observed_at {
            different_observation = Some(next);
        }
    }
    Some(vec![
        different_observation?.preview.clone(),
        different_date?.preview.clone(),
    ])
}

pub fn learning_since(now: i64) -> Option<i64> {
    let day = local_at(now)?.date().checked_sub_months(Months::new(4))?;
    local_millis(day.and_hms_opt(0, 0, 0)?)
}

/// The caller identifies a single currently bound application and topic and
/// must recheck both the suggestion and its rule preview before confirmation.
pub fn suggest_application_deadline(
    inbox: &Inbox,
    application_key: &str,
    topic: &str,
    now: i64,
) -> Option<AppDeadlineSuggestion> {
    let keyword = normalize(topic);
    if !valid_hash(application_key) || keyword.is_empty() || now <= 0 {
        return None;
    }
    let since = learning_since(now)?;
    let resolver = DeadlineResolver::build(inbox, true);
    let mut selected = None;
    let (mut by_item, mut by_key, mut by_body) = (HashMap::new(), HashMap::new(), HashMap::new());
    let mut readings = Vec::new();
    for item in inbox
        .items
        .iter()
        .filter(|i| i.kind == "OTHER" && i.id > 0 && !i.sample && i.updated >= since)
    {
        for e in item.evidence.iter().filter(|e| {
            e.channel == "APP"
                && !e.approximate
                && !e.key.trim().is_empty()
                && e.time > 0
                && (since..=now).contains(&e.time)
        }) {
            if !resolver
                .application_receipts(e)
                .iter()
                .any(|key| key == application_key)
            {
                continue;
            }
            let body = plain(&e.body);
            if !body.contains(&keyword) || !accepted(&body) {
                continue;
            }
            for (marker, example) in cutoff_fields(&body, e.time) {
                let scope = DeadlineMarker {
                    source: Some("APP".into()),
                    text: marker.into(),
                };
                let basis = explain_marked(std::slice::from_ref(e), &[scope]);
                if basis.conflict() {
                    return None;
                }
                let Some(date) = basis.date else {
                    continue;
                };
                if selected.as_deref().is_some_and(|s| s != marker) {
                    return None;
                }
                selected = Some(marker.to_owned());
                let copy = hash(&body.split_whitespace().collect::<Vec<_>>().join(" "));
                if changed(&mut by_item, item.id, date)
                    || changed(&mut by_key, &e.key, date)
                    || changed(&mut by_body, copy, date)
                {
                    return None;
                }
                let Some((field, exact_time)) = example else {
                    continue;
                };
                if date.exact_time() != Some(exact_time) {
                    continue;
                }
                let preview = AppDeadlinePreview {
                    item_id: item.id,
                    evidence_key: e.key.clone(),
                    field,
                    exact_time,
                };
                readings.push(Reading {
                    preview,
                    observed_at: e.time,
                });
            }
        }
    }
    Some(AppDeadlineSuggestion {
        marker: selected?,
        previews: independent_pair(readings)?,
    })
}
