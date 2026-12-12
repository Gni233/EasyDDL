use super::basis::general;
use super::parser::{
    clauses, date_expression, has_calendar, merge_reading, plain, reading, unclear,
};
use super::{
    corrected, deadline, from_time, local_at, timing_value, Date, DeadlineBasis, ProofKind,
};
use chrono::Datelike;
use easyddl_domain::{Evidence, Item};
use regex::Regex;

const SECTION: &str =
    r"(?:(?:[一二三四五六七八九十0-9]+[.、)]|\([一二三四五六七八九十0-9]+\))\s*)?";
const EVENT: &str = r"(?:报名|登记|注册|申报|申请)";
const BOUND: &str = r"(?:截止(?:时间|日期|时刻|日)?|截至|期限)";
const PREVIOUS: &str = r"^(?:原定的?|原来的?|原|旧的?|之前的?|此前的?)";
const DEADLINE: &str =
    r"截止|截至|到期|最晚|报名结束|[点时分0-9]\s*前|前\s*(?:交|提交|完成|填|报名)";
const OTHER_EVENT_TIME: &str = r"^(?:发布|转发|活动(?:开始|举行|举办|时间)|会议(?:开始|时间)|开场|签到|报到|报名(?:开始|开放))";
const SIGNUP_CHANGE: &str = r"(?:报名|登记)(?:截止(?:时间)?)?\s*(?:延期|延后|调整|改为|变更)";
const UNCERTAIN: &str = r"暂定|待定|预计|拟于|以.{0,10}(?:另行通知|为准)|示例";

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct DeadlineField {
    pub date: Option<Date>,
    pub conflict: bool,
}

pub(crate) fn general_question(text: &str) -> bool {
    pattern!(
        r"请问|我想问|问一下|有人知道|是否(?:已经|还可以|能)?报名|还能报名吗|怎么报名|如何取消报名"
    )
    .is_match(text)
}

pub(crate) fn opening_notice(text: &str) -> bool {
    if general_question(text) || pattern!(r"恢复报名|重新开放报名|重新开始报名|报名重新开放|取消(?:本次|此次|本场)(?:活动|讲座|比赛|会议|论坛)").is_match(text) {
        return false;
    }
    let cancel = pattern!(
        r"(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)(?:已|已经|现已|确认|决定|将)?取消"
    );
    let excluded = pattern!(r"^(?:方式|规则|条件|报名|按钮|说明|申请|权限|吗)");
    cancel
        .find_iter(text)
        .all(|m| excluded.is_match(&text[m.end()..]))
}

fn cutoff_field() -> &'static Regex {
    pattern!(format!(
        r"^{SECTION}(?:(?:新的?|调整后的)?{EVENT}的?)?{BOUND}|^{SECTION}(?:新的?|调整后的){BOUND}"
    ))
}

fn previous_time(text: &str) -> bool {
    pattern!(format!(r"{PREVIOUS}{EVENT}(?:时间|截止|截至|期限)")).is_match(text)
}

fn label_only(value: &str) -> bool {
    value
        .trim_matches(|ch: char| ch == ':' || ch.is_whitespace())
        .is_empty()
}

fn expand_year(text: &str, observed_ms: i64) -> String {
    let Some(observed) = local_at(observed_ms) else {
        return text.into();
    };
    let century = observed.year().div_euclid(100) * 100;
    pattern!(r"(^|[^0-9])([0-9]{2})年(\s*[0-9]{1,2}月)")
        .replace_all(text, |c: &regex::Captures<'_>| {
            format!(
                "{}{}年{}",
                &c[1],
                century + c[2].parse::<i32>().unwrap_or_default(),
                &c[3]
            )
        })
        .into_owned()
}

/// An empty signup field is meaningful. It explicitly blocks borrowing the next
/// activity, meeting or check-in clock as the cutoff.
pub fn chat_signup_cutoff(body: &str, observed_ms: i64) -> Option<DeadlineField> {
    let text = plain(body);
    let mut result = DeadlineField::default();
    let mut labelled_next = false;
    let mut has_field = false;
    let date_re = pattern!(date_expression());
    for clause in clauses(&text) {
        let label = cutoff_field().find(clause);
        let marked = label.is_some();
        has_field |= marked;
        let carried = labelled_next;
        let value = label.map_or(clause, |m| clause[m.end()..].trim());
        labelled_next = marked && label_only(value);
        if !marked && !carried
            || previous_time(clause)
            || pattern!(UNCERTAIN).is_match(clause)
            || value.starts_with('后') && !value.starts_with("后天")
            || value.starts_with("之后")
            || value.starts_with("以后")
            || value.contains('?')
            || !date_re.is_match(value)
        {
            continue;
        }
        let time = pattern!(
            r"^[:=\s]*(?:调整为|延期至|延后至|推迟至|改为|改至|不晚于|不迟于|为|是|至|到)?\s*"
        )
        .replace(value, "");
        let time = pattern!(r"\s*(?:为止|以前|之前|前|止)$").replace(&time, "");
        let day = pattern!(r"\s*\((?:(?:周|星期)[一二三四五六日天]|具体(?:的)?(?:时刻|时间)(?:将)?(?:另行(?:通知|公布)|待确认))\)").replace_all(&time, "");
        let expanded = expand_year(&day, observed_ms);
        let mut date = timing_value(&expanded, observed_ms);
        if date.is_none() {
            if !date_re
                .find(&expanded)
                .is_some_and(|m| m.start() == 0 && super::parser::date_boundary(&expanded, m))
            {
                continue;
            }
            if !time.starts_with('原') {
                date = deadline(&expanded, observed_ms).and_then(|ms| from_time(ms, false));
            }
        }
        if date.is_none_or(|d| !merge_reading(&mut result.date, d)) {
            return Some(DeadlineField {
                date: None,
                conflict: true,
            });
        }
    }
    has_field.then_some(result)
}

fn changed(text: &str) -> bool {
    pattern!(r"延期|延后|改期|截止(?:时间)?(?:改为|变更|调整)").is_match(text)
        || pattern!(SIGNUP_CHANGE).is_match(text)
}

fn revised_event(text: &str, observed_ms: i64) -> Option<Date> {
    let mut result = None;
    let change = pattern!(r"(?:延期|延后|改期|变更)(?:至|到|为)|改(?:为|到|至)|调整(?:到|至|为)");
    for clause in clauses(text) {
        if pattern!(OTHER_EVENT_TIME).is_match(clause)
            || clause.contains('?')
            || !pattern!(DEADLINE).is_match(clause) && !pattern!(SIGNUP_CHANGE).is_match(clause)
        {
            continue;
        }
        let Some(target) = change.find(clause) else {
            continue;
        };
        let value = &clause[target.end()..];
        if unclear(value) {
            return None;
        }
        let date = reading(value, observed_ms)?;
        if !merge_reading(&mut result, date) {
            return None;
        }
    }
    result
}

pub fn event_deadline(body: &str, observed_ms: i64) -> Option<Date> {
    let text = plain(body);
    if general_question(&text) {
        return None;
    }
    if changed(&text) {
        return revised_event(&text, observed_ms);
    }
    if let Some(field) = chat_signup_cutoff(&text, observed_ms) {
        return field.date;
    }
    let mut result = None;
    for clause in clauses(&text) {
        if pattern!(OTHER_EVENT_TIME).is_match(clause)
            || !pattern!(DEADLINE).is_match(clause)
            || clause.contains('?')
            || unclear(clause)
        {
            continue;
        }
        let Some(candidate) = reading(clause, observed_ms) else {
            continue;
        };
        if !merge_reading(&mut result, candidate) {
            return None;
        }
    }
    result
}

/// Retain an explicit date from a chat-only event without making it an article
/// decision or manufacturing a midnight reminder.
pub(crate) fn chat_signup_day(evidence: &[Evidence]) -> DeadlineBasis {
    let mut result = DeadlineBasis::default();
    for e in evidence
        .iter()
        .filter(|e| !e.approximate && matches!(e.channel.as_str(), "QQ" | "WECHAT"))
    {
        let text = plain(&e.body);
        if !opening_notice(&text) {
            continue;
        }
        let Some(field) = chat_signup_cutoff(&text, e.time) else {
            continue;
        };
        if field.conflict {
            return DeadlineBasis::conflicting();
        }
        let Some(date) = field.date else {
            continue;
        };
        if date.time.is_some() {
            return DeadlineBasis::default();
        }
        if result.date.is_some_and(|old| old != date) {
            return DeadlineBasis::conflicting();
        }
        if result.date.is_none() {
            result = DeadlineBasis::observed(date, ProofKind::Notice, e);
        }
    }
    result
}

pub fn topic_time(body: &str, observed_ms: i64) -> Option<i64> {
    let text = plain(body);
    if general_question(&text) {
        return None;
    }
    let mut result = None;
    let marker = pattern!(
        r"截止|截至|到期|最晚|开始时间|开始于|生效时间|生效于|(?:开始|启动)(?:维护|检修)|(?:维护|检修)将?于"
    );
    for clause in clauses(&text) {
        if !marker.is_match(clause)
            || pattern!(r"暂定|待定|可能|预计|是否|示例|如果").is_match(clause)
        {
            continue;
        }
        let Some(value) = deadline(clause, observed_ms) else {
            continue;
        };
        if result.is_some_and(|prior| prior != value) {
            return None;
        }
        result = Some(value);
    }
    result
}

pub(crate) fn exact_signup_publication(body: &str, at: i64) -> Option<i64> {
    let text = plain(body);
    if !opening_notice(&text) || text.contains('?') || changed(&text) {
        return None;
    }
    let mut result = None;
    let mut next_line = false;
    let marker = pattern!(format!(
        r"^{SECTION}(?:新的?|调整后的)?{EVENT}(?:时间|截止(?:时间|日期|日)?|截至|期限)"
    ));
    for clause in clauses(&text) {
        if previous_time(clause) {
            next_line = false;
            continue;
        }
        let m = marker.find(clause);
        let carried = next_line;
        next_line = m.is_some_and(|label| label_only(&clause[label.end()..]));
        if next_line {
            continue;
        }
        if let Some(label) = m {
            let value = clause[label.end()..].trim_start();
            if value.starts_with('后') || value.starts_with("之后") || value.starts_with("以后")
            {
                continue;
            }
        }
        let due_label = m.is_some_and(|label| {
            label.as_str().contains("截止") || label.as_str().contains("截至")
        });
        let bound = pattern!(r"截止|截至|最晚|之前|以前|前|之内").is_match(clause);
        if !(due_label || bound && (m.is_some() || carried || pattern!(EVENT).is_match(clause))) {
            continue;
        }
        let value = expand_year(clause, at);
        if pattern!(UNCERTAIN).is_match(clause) || !has_calendar(&value) {
            return None;
        }
        let time = deadline(&value, at)?;
        if result.is_some_and(|previous| previous != time) {
            return None;
        }
        result = Some(time);
    }
    result
}

fn legacy_other_clock(text: &str, at: i64, saved: i64) -> bool {
    let mut empty = false;
    let mut other = false;
    let mut earlier = None;
    for field in clauses(text) {
        empty |= cutoff_field()
            .find(field)
            .is_some_and(|m| label_only(&field[m.end()..]));
        let other_field = pattern!(OTHER_EVENT_TIME).is_match(field);
        let bound = pattern!(DEADLINE).is_match(field);
        if !other_field && !bound {
            continue;
        }
        let Some(value) = deadline(field, at) else {
            continue;
        };
        other |= other_field && saved == value;
        if !bound {
            continue;
        }
        if !other_field || earlier.is_some_and(|previous| previous != value) {
            return false;
        }
        earlier = Some(value);
    }
    empty && other && earlier.or_else(|| deadline(text, at)) == Some(saved)
}

/// Repair a legacy signup record only when every local original is an
/// unambiguous opening notice and the saved clock is proven to be another field.
pub fn repair_signup_deadline(item: &mut Item, synced_web: bool) -> bool {
    let Some(due) = item.due else {
        return false;
    };
    let state = general(item);
    if item.kind != "EVENT"
        || item.sample
        || synced_web
        || item.attention
        || state.status != "OPEN"
        || state.decided_at <= 0
        || !state.publisher.is_empty()
        || !state.reference.is_empty()
        || state.article
        || state.calendar
        || state.deadline_day.is_some()
    {
        return false;
    }
    let mut matches = false;
    for e in item.evidence.iter().filter(|e| !e.approximate) {
        if !matches!(e.channel.as_str(), "QQ" | "WECHAT") {
            return false;
        }
        let text = plain(&e.body);
        if !opening_notice(&text)
            || changed(&text)
            || event_deadline(&text, e.time).is_some()
            || chat_signup_cutoff(&text, e.time)
                .is_some_and(|field| field.date.is_some() || field.conflict)
        {
            return false;
        }
        matches |= e.time == state.decided_at && legacy_other_clock(&text, e.time, due);
    }
    if !matches {
        return false;
    }
    if corrected(item).is_none() && item.reminded == Some(due) {
        item.reminded = None;
    }
    item.due = None;
    true
}
