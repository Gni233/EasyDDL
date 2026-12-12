//! A confirmation is bound to the exact two records and their current settings.
//! Reviewing a possible duplicate never mutates the inbox.
use crate::general::{
    forms, published_pair, schedule_key, signup_title, CopyProof, State, COPY_WINDOW, SIGNUP_WINDOW,
};
use crate::homework::{classes, combine};
use crate::matching::{
    describe_with, different_sections, exact_title, notice_envelope, official, same_publication,
    score, TERM_WINDOW,
};
use crate::patterns::Patterns;
use crate::transfer::{kept_apart, pair, separations, transfer};
use crate::util::{compact, cutoff, day, digest, link_key, links, receipts};
use easyddl_actions as actions;
use easyddl_course_links::{assignment_key, assignment_match};
use easyddl_dates::{self as dates, Date, DeadlineEdit, DeadlineResolver, Saved};
use easyddl_domain::{Inbox, Item};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

const CHANGED: &str = "两条事项的原文或设置已有变化，请重新核对后再操作。";
const DUPLICATE: &str = "两处引用已指向同一事项";
const COURSE: &str = "课程一致";
const NUMBER: &str = "作业编号一致";
const TITLE: &str = "标题一致";
const FORM: &str = "报名入口一致";
const DOCUMENT: &str = "资料文件一致";
const CONTENT: &str = "可核对的正文一致";
const ASSIGNMENT: &str = "正式作业标识一致";
const LEARNED: &str = "通知符合相同的作业样式";
const SOURCE_MATCH: &str = "来源时间一致";
const SOURCE_TIME: &str = "原文给出的时间不同";
const CORRECTION: &str = "两条事项的手动校正不同";
const REMINDER: &str = "各自设置的提醒不同";
const COMPLETION: &str = "处理或提交状态不同";
const MISSING: &str = "至少一条事项缺少可核对的本机原文";
const DISTANT: &str = "两条记录的更新时间相隔较远";

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Preview {
    pub first: i64,
    pub other: i64,
    pub can_merge: bool,
    pub choose: bool,
    pub separate: bool,
    pub summary: String,
    pub agreements: Vec<String>,
    pub differences: Vec<String>,
    pub conflicts: Vec<String>,
    pub fingerprint: String,
}

#[derive(Default)]
struct Reasons {
    agreements: Vec<&'static str>,
    differences: Vec<&'static str>,
    conflicts: Vec<&'static str>,
    supported: bool,
}

fn originals(item: &Item) -> impl Iterator<Item = &easyddl_domain::Evidence> {
    item.evidence.iter().filter(|e| !e.approximate)
}

fn across(a: &Item, b: &Item) -> bool {
    originals(a).any(|left| {
        originals(b).any(|right| {
            if left.channel != right.channel {
                return true;
            }
            if !matches!(left.channel.as_str(), "QQ" | "WECHAT" | "WEB" | "APP") {
                return false;
            }
            let first = receipts(&left.provenance, left.time);
            let second = receipts(&right.provenance, right.time);
            !first.is_empty()
                && !second.is_empty()
                && first.keys().all(|key| !second.contains_key(key))
        })
    })
}

fn reliable_proof(item: &Item, patterns: &Patterns) -> crate::Proof {
    if !item.evidence.iter().any(|e| e.approximate) {
        return describe_with(item, patterns);
    }
    let mut local = item.clone();
    local.evidence.retain(|e| !e.approximate);
    describe_with(&local, patterns)
}

fn homework(a: &Item, b: &Item, patterns: &Patterns, why: &mut Reasons) {
    let x = reliable_proof(a, patterns);
    let y = reliable_proof(b, patterns);
    if exact_title(&x, &y) {
        why.agreements.push(TITLE);
    }
    if same_publication(&x, &y) {
        why.agreements.push("来自同一篇公告");
    }
    if !x.courses.is_disjoint(&y.courses) {
        why.agreements.push(COURSE);
    } else if !x.courses.is_empty() && !y.courses.is_empty() && x.course && y.course {
        why.conflicts.push("属于不同课程");
    } else {
        why.differences.push("课程对应关系待核对");
    }
    let ca = classes(a, i64::MIN);
    let cb = classes(b, i64::MIN);
    if different_sections(&x, &y) || !ca.is_empty() && !cb.is_empty() && (ca.len() != 1 || ca != cb)
    {
        why.conflicts.push("属于不同班级");
    } else if x.sections.is_empty() != y.sections.is_empty() {
        why.differences.push("只有一条记录有班级信息");
    }
    if x.signatures.len() > 1
        || y.signatures.len() > 1
        || x.links.len() > 1
        || y.links.len() > 1
        || notice_envelope(a)
        || notice_envelope(b)
    {
        why.conflicts.push("原文涉及多份作业");
    } else if !x.signatures.is_disjoint(&y.signatures) {
        why.agreements.push(NUMBER);
    } else if !x.signatures.is_empty() && !y.signatures.is_empty() {
        why.conflicts.push("作业编号不同");
    }
    if let (Some(first), Some(other)) = (x.links.first(), y.links.first()) {
        if assignment_match(first, other) > 0 {
            why.agreements.push(ASSIGNMENT);
        } else {
            why.conflicts.push("正式作业标识无法对应");
        }
    }
    if !x.learned.is_disjoint(&y.learned) {
        why.agreements.push(LEARNED);
    }
    why.supported = score(&x, &y) > 0;
}

fn event_names(item: &Item) -> BTreeSet<String> {
    std::iter::once(item.title.as_str())
        .chain(originals(item).filter_map(|e| e.body.lines().next()))
        .filter_map(signup_title)
        .map(|n| compact(&n))
        .collect()
}

fn event(a: &Item, b: &Item, why: &mut Reasons) {
    if !event_names(a).is_disjoint(&event_names(b)) {
        why.agreements.push(TITLE);
    }
    let left = forms(a);
    let right = forms(b);
    if left.len() > 1 || right.len() > 1 {
        why.conflicts.push("涉及多个报名入口");
    } else if !left.is_disjoint(&right) {
        why.agreements.push(FORM);
    } else if !left.is_empty() && !right.is_empty() {
        why.conflicts.push("报名入口不同");
    }
    why.supported = published_pair(a, b)
        || published_pair(b, a)
        || why.agreements.contains(&TITLE)
            && why.agreements.contains(&FORM)
            && a.due.is_some()
            && a.due == b.due
            && State::of(a).status == "OPEN"
            && State::of(b).status == "OPEN"
            && !a.attention
            && !b.attention;
}

fn document(item: &Item) -> Option<String> {
    let key = link_key(&item.link)?;
    if !re!(r"(?i)\.(?:pdf|docx?|xlsx?|pptx?|txt|csv|zip|rar|7z|epub)(?:[?#]|$)").is_match(&key) {
        return None;
    }
    originals(item)
        .any(|e| {
            links(&e.body).any(|url| link_key(url).as_ref() == Some(&key))
                && link_key(&e.link).as_ref() == Some(&key)
        })
        .then_some(key)
}

fn notice(a: &Item, b: &Item, why: &mut Reasons) {
    let title = compact(&a.title);
    if title.chars().count() >= 8
        && !a.title.ends_with('…')
        && !b.title.ends_with('…')
        && title == compact(&b.title)
    {
        why.agreements.push(TITLE);
    }
    let left = CopyProof::originals(a);
    let right = CopyProof::originals(b);
    let mut content = false;
    let mut relative = false;
    for x in &left {
        for y in &right {
            if x.key == y.key && x.time.abs_diff(y.time) <= COPY_WINDOW {
                content = true;
                relative |= !x.near(y);
            }
        }
    }
    if content {
        why.agreements.push(CONTENT);
    }
    if relative {
        why.conflicts.push("相对日期分别指向不同的日子");
    }
    if a.kind == "REFERENCE" && document(a).is_some_and(|k| document(b).as_ref() == Some(&k)) {
        why.agreements.push(DOCUMENT);
    }
    why.supported = why.agreements.contains(&DOCUMENT)
        || left.iter().any(|x| x.matches(b))
        || right.iter().any(|x| x.matches(a));
}

fn schedule(a: &Item, b: &Item, why: &mut Reasons) {
    let left = crate::schedule_title(&a.title);
    if left.is_some() && left == crate::schedule_title(&b.title) {
        why.agreements.push(TITLE);
    }
    let key = schedule_key(&a.title, &a.link, a.due);
    why.supported = key.is_some() && key == schedule_key(&b.title, &b.link, b.due);
    if !why.supported && why.agreements.contains(&TITLE) {
        let first = dates::all_day(a).or_else(|| a.due.and_then(day));
        let other = dates::all_day(b).or_else(|| b.due.and_then(day));
        if first.is_some() && other.is_some() && first != other {
            why.conflicts.push("明确的活动开始日期不同");
        }
    }
}

fn describe_date(item: &Item, date: Option<Date>) -> String {
    let mut labels = vec![];
    if let Some(date) = dates::corrected(item).or(date) {
        labels.push(dates::display(Some(date)));
    }
    labels.push(
        if item.submitted {
            "已提交"
        } else if item.done {
            "已处理"
        } else {
            "待处理"
        }
        .to_owned(),
    );
    if let Some(lead) = item.reminder_override {
        labels.push(if lead == 0 {
            "无提醒".into()
        } else {
            format!("提前 {lead} 分钟提醒")
        });
    }
    labels.join(" · ")
}

fn requested(a: &Item, b: &Item, patterns: &Patterns, dates: &DeadlineResolver) -> Reasons {
    let mut why = Reasons::default();
    if a.id == b.id {
        why.agreements.push(DUPLICATE);
        return why;
    }
    if a.kind != b.kind {
        why.conflicts.push("事项类型不同");
    } else {
        let window = match a.kind.as_str() {
            "HOMEWORK" => TERM_WINDOW,
            "SCHEDULE" | "EVENT" => SIGNUP_WINDOW,
            _ => COPY_WINDOW,
        };
        if a.updated.abs_diff(b.updated) > window {
            why.differences.push(DISTANT);
        }
        match a.kind.as_str() {
            "HOMEWORK" => homework(a, b, patterns, &mut why),
            "EVENT" => event(a, b, &mut why),
            "REFERENCE" | "OTHER" => notice(a, b, &mut why),
            "SCHEDULE" => schedule(a, b, &mut why),
            _ => {}
        }
    }
    if let (Some(x), Some(y)) = (
        dates.source(a).filter(|d| !d.approximate),
        dates.source(b).filter(|d| !d.approximate),
    ) {
        if !x.compatible(y) {
            why.differences.push(SOURCE_TIME);
        } else if x == y {
            why.agreements.push(SOURCE_MATCH);
        }
    }
    if matches!((dates::corrected(a),dates::corrected(b)),(Some(x),Some(y)) if x!=y) {
        why.differences.push(CORRECTION);
    }
    if a.done != b.done || a.submitted != b.submitted {
        why.differences.push(COMPLETION);
    }
    if State::of(a).status != State::of(b).status {
        why.differences.push("来源状态不同");
    }
    if matches!((a.reminder_override,b.reminder_override),(Some(x),Some(y)) if x!=y) {
        why.differences.push(REMINDER);
    }
    if originals(a).next().is_none() || originals(b).next().is_none() {
        why.differences.push(MISSING);
    }
    why.supported &= why.conflicts.is_empty() && !why.differences.contains(&MISSING);
    why
}

fn preview_of(
    inbox: &Inbox,
    a: &Item,
    b: &Item,
    why: Reasons,
    dates: &DeadlineResolver,
) -> Preview {
    let matched = &why.agreements;
    let separate = kept_apart(inbox, a.id, b.id);
    let state_a = State::of(a);
    let state_b = State::of(b);
    let supported = why.supported
        || matched.contains(&COURSE) && matched.contains(&NUMBER)
        || matched
            .iter()
            .any(|&reason| !matches!(reason, SOURCE_MATCH | COURSE | NUMBER | LEARNED | DUPLICATE));
    let can_merge = a.id != b.id
        && why.conflicts.is_empty()
        && !why.differences.contains(&MISSING)
        && (state_a.status == state_b.status || !state_a.closed() && !state_b.closed())
        && supported;
    let choose = why
        .differences
        .iter()
        .any(|&reason| matches!(reason, CORRECTION | SOURCE_TIME | COMPLETION | REMINDER));
    let mut lines = vec![];
    if separate {
        lines.push("你已确认这两条分别保留。".to_owned());
    }
    for (name, reasons) in [
        ("相同", &why.agreements),
        ("冲突", &why.conflicts),
        ("差异", &why.differences),
    ] {
        if !reasons.is_empty() {
            lines.push(format!("{name} · {}", reasons.join("、")));
        }
    }
    if matched.is_empty() && why.conflicts.is_empty() {
        lines.push("本机没有足够的依据确认两条记录相同。".into());
    }
    if choose {
        lines.push(format!("第一条 · {}", describe_date(a, dates.source(a))));
        lines.push(format!("第二条 · {}", describe_date(b, dates.source(b))));
    }
    let fingerprint = digest(&serde_json::to_string(&(a, b, separate)).unwrap_or_default());
    let to_strings = |rows: Vec<&str>| rows.into_iter().map(String::from).collect();
    Preview {
        first: a.id,
        other: b.id,
        separate,
        can_merge,
        choose,
        summary: lines.join("\n"),
        fingerprint,
        agreements: to_strings(why.agreements),
        differences: to_strings(why.differences),
        conflicts: to_strings(why.conflicts),
    }
}

fn local(inbox: &Inbox, id: i64) -> Result<&Item, String> {
    inbox
        .item(id)
        .filter(|item| !item.sample && id > 0)
        .ok_or_else(|| "事项已移除或仅用于演示，请重新选择。".to_string())
}

pub fn preview(inbox: &Inbox, first: i64, other: i64) -> Result<Preview, String> {
    let a = local(inbox, first)?;
    let b = local(inbox, other)?;
    let dates = DeadlineResolver::from_inbox(inbox);
    let patterns = Patterns::read(inbox);
    Ok(preview_of(
        inbox,
        a,
        b,
        requested(a, b, &patterns, &dates),
        &dates,
    ))
}

pub fn duplicates(inbox: &Inbox, id: i64) -> Vec<Preview> {
    let Some(item) = inbox.item(id) else {
        return vec![];
    };
    duplicates_at(inbox, id, item.updated)
}

pub fn duplicates_at(inbox: &Inbox, id: i64, now: i64) -> Vec<Preview> {
    let Ok(item) = local(inbox, id) else {
        return vec![];
    };
    let since = match item.kind.as_str() {
        "HOMEWORK" => cutoff(now),
        "EVENT" | "SCHEDULE" => now.saturating_sub(SIGNUP_WINDOW as i64),
        _ => now.saturating_sub(COPY_WINDOW as i64),
    };
    let separate = separations(inbox);
    let mut peers: Vec<_> = inbox
        .items
        .iter()
        .filter(|other| {
            !other.sample
                && other.id != id
                && other.kind == item.kind
                && !separate.contains(&pair(id, other.id))
                && (other.updated >= since || other.due.is_some_and(|d| d >= since))
                && !other.evidence.is_empty()
                && actions::visible(other)
        })
        .collect();
    peers.sort_by_key(|other| (std::cmp::Reverse(other.updated), other.id));
    let dates = DeadlineResolver::from_inbox(inbox);
    let patterns = Patterns::read(inbox);
    let mut result = vec![];
    for b in peers.into_iter().take(240) {
        if !across(item, b) {
            continue;
        }
        let why = requested(item, b, &patterns, &dates);
        if why
            .differences
            .iter()
            .any(|&d| matches!(d, DISTANT | MISSING))
        {
            continue;
        }
        let relevant = why.supported
            || why
                .agreements
                .iter()
                .any(|&s| matches!(s, TITLE | CONTENT | FORM | ASSIGNMENT))
            || why.agreements.contains(&COURSE) && why.agreements.contains(&NUMBER);
        if !relevant {
            continue;
        }
        let order = (
            !why.supported,
            !why.conflicts.is_empty(),
            std::cmp::Reverse(why.agreements.len()),
            b.id,
        );
        result.push((order, preview_of(inbox, item, b, why, &dates)));
    }
    result.sort_by_key(|(order, _)| *order);
    result.into_iter().take(5).map(|(_, v)| v).collect()
}

fn authority(item: &Item) -> (u8, i64) {
    let state = State::of(item);
    let rank = if official(item) && originals(item).any(|e| e.channel == "CHAOXING") {
        5
    } else if state.calendar() || state.article {
        4
    } else if !state.publisher.is_empty() {
        3
    } else if assignment_key(&item.link).is_some() {
        2
    } else {
        u8::from(!item.link.is_empty())
    };
    (rank, state.decided)
}

pub fn separate(inbox: &mut Inbox, first: i64, second: i64) -> Result<(), String> {
    local(inbox, first)?;
    local(inbox, second)?;
    if first == second {
        return Err(DUPLICATE.into());
    }
    let mut pairs = separations(inbox);
    pairs.insert(pair(first, second));
    inbox.set(
        "duplicate.separate",
        pairs
            .into_iter()
            .map(|(a, b)| format!("{a}:{b}"))
            .collect::<Vec<_>>()
            .join("\n"),
    );
    Ok(())
}

/// Confirm the selected settings. The most authoritative source keeps its
/// platform identity even when settings were explicitly taken from the other.
pub fn resolve(
    inbox: &mut Inbox,
    shown: &Preview,
    preference: i32,
    now: i64,
) -> Result<i64, String> {
    let current = preview(inbox, shown.first, shown.other)?;
    if &current != shown {
        return Err(CHANGED.into());
    }
    if preference == -1 {
        separate(inbox, shown.first, shown.other)?;
        return Ok(shown.first);
    }
    if !shown.can_merge {
        return Err("这两条事项缺少一致的依据或存在冲突，已分别保留。".into());
    }
    if !(0..=2).contains(&preference) || preference == 0 && shown.choose {
        return Err("请选择要沿用的截止时间、处理状态和提醒设置。".into());
    }
    let a = local(inbox, shown.first)?;
    let b = local(inbox, shown.other)?;
    let (anchor, loose) = if authority(a) >= authority(b) {
        (a, b)
    } else {
        (b, a)
    };
    let preferred = match preference {
        1 => a,
        2 => b,
        _ => anchor,
    };
    let mut saved = anchor.clone();
    combine(&mut saved, loose);
    let choose_time = shown
        .differences
        .iter()
        .any(|s| s == CORRECTION || s == SOURCE_TIME);
    if choose_time {
        saved.local_deadline.clone_from(&preferred.local_deadline);
        if dates::corrected(&saved).is_none() {
            if let Some(date) = dates::source_in(inbox, preferred).filter(|d| !d.approximate) {
                let edit = DeadlineEdit {
                    day: Some(date.day),
                    time: date.exact_time(),
                };
                if let Some(local) = edit.confirm(dates::decode_saved(&saved.local_deadline), now) {
                    saved.local_deadline = local.encode();
                }
            }
        }
    } else if let Some(local) = Saved::newer(
        dates::decode_saved(&a.local_deadline),
        dates::decode_saved(&b.local_deadline),
    ) {
        saved.local_deadline = local.encode();
    }
    saved.done = saved.submitted || preferred.done;
    saved.completed_at = if saved.done {
        preferred.completed_at.or(saved.completed_at).or(Some(now))
    } else {
        None
    };
    saved.reminder_override = if shown.differences.iter().any(|s| s == REMINDER) {
        preferred.reminder_override
    } else {
        a.reminder_override.or(b.reminder_override)
    };
    saved.reminded = dates::effective_in(inbox, &saved)
        .and_then(|d| d.exact_time())
        .filter(|&t| Some(t) == a.reminded || Some(t) == b.reminded);
    let target = anchor.id;
    let removed = loose.id;
    let mut next = inbox.clone();
    *next.item_mut(target).ok_or(CHANGED)? = saved;
    next.items.retain(|i| i.id != removed);
    transfer(&mut next, &BTreeMap::from([(removed, target)]));
    actions::mark_sync_changes(inbox, &mut next, now);
    *inbox = next;
    Ok(target)
}

/// Explicit selection of the first record's settings. Use resolve() for a
/// persisted confirmation preview so a changing item cannot evade a fresh check.
pub fn merge(inbox: &mut Inbox, keep: i64, other: i64, now: i64) -> Result<i64, String> {
    let shown = preview(inbox, keep, other)?;
    resolve(inbox, &shown, 1, now)
}
