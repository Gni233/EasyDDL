//! Homework reconciliation. Formal rows are anchors. Resolve unique matches in
//! a separate pass so inserting a later row cannot make a former choice arbitrary.
use crate::assignments::{buckets, Assignments};
use crate::capture::{insert, Delivery, Prepared};
use crate::chat::{all_linked, split_chat};
use crate::classify::course_input;
use crate::matching::{
    describe_with, notice_envelope, official, score, title_facts, Proof, TERM_WINDOW,
};
use crate::patterns::Patterns;
use crate::transfer::{blocked, separations};
use crate::util::*;
use easyddl_actions as actions;
use easyddl_course_links::{assignment_course_target, assignment_key, exact_class, Provider};
use easyddl_dates as dates;
use easyddl_domain::{Evidence, Inbox, Input, Item, Work};
use easyddl_rules::{group_key, Rule};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

pub fn verified_classes(
    item: &Item,
    checked: &BTreeMap<String, String>,
    cutoff: i64,
) -> BTreeSet<String> {
    item.evidence
        .iter()
        .filter(|e| chat(&e.channel) && !e.approximate && e.time >= cutoff)
        .filter_map(|e| {
            let key = group_key(&e.channel, &e.origin);
            if !receipts(&e.provenance, e.time).contains_key(&key) {
                return None;
            }
            checked.get(&key).filter(|s| exact_class(s)).cloned()
        })
        .collect()
}

pub(crate) fn classes(item: &Item, since: i64) -> BTreeSet<String> {
    let mut classes = BTreeSet::new();
    for e in &item.evidence {
        if e.approximate || e.time < since {
            continue;
        }
        let target = get(&e.extra, "course.target");
        if exact_class(target)
            && (e.channel == "CHAOXING"
                || chat(&e.channel)
                    && flag(&e.extra, "courseMatch")
                    && receipts(&e.provenance, e.time)
                        .contains_key(&group_key(&e.channel, &e.origin)))
        {
            classes.insert(target.to_owned());
        }
    }
    if let Some(target) = assignment_course_target(&item.link).filter(|s| exact_class(s)) {
        classes.insert(target);
    }
    classes
}

fn bind_work(item: &Item, link: &str) -> Option<Work> {
    let mut detail = item.work.clone()?;
    if detail.deadline.is_some() && !same_work_link(&item.link, link) {
        detail.deadline = None;
    }
    Some(detail)
}

fn combine_work(first: Option<Work>, other: Option<Work>) -> Option<Work> {
    match (first, other) {
        (Some(mut left), Some(right)) => {
            if left.overview.trim().is_empty() {
                left.overview = right.overview;
            }
            if left.prompts.trim().is_empty() {
                left.prompts = right.prompts;
            }
            left.attachments =
                easyddl_work::attachments::prefer(&left.attachments, &right.attachments);
            left.deadline = left.deadline.or(right.deadline);
            Some(left)
        }
        (first, other) => first.or(other),
    }
}

fn time_min(a: Option<i64>, b: Option<i64>) -> Option<i64> {
    match (a, b) {
        (Some(x), Some(y)) => Some(x.min(y)),
        _ => a.or(b),
    }
}

/// Preserve each distinct original, including previously synchronized proofs.
/// A reliable original with the same key supersedes a reconstructed copy.
pub(crate) fn add_original(item: &mut Item, original: &Evidence) -> bool {
    if let Some(existing) = item
        .evidence
        .iter_mut()
        .find(|e| !e.key.is_empty() && e.key == original.key || e.key.is_empty() && e == &original)
    {
        if existing.approximate && !original.approximate {
            existing.clone_from(original);
            return true;
        }
        let mut changed = false;
        if !original.approximate {
            for (key, time) in receipts(&original.provenance, original.time) {
                changed |= with_receipt(existing, &key, time);
            }
            for (key, value) in &original.extra {
                if !existing.extra.contains_key(key) && !value.is_empty() {
                    existing.extra.insert(key.clone(), value.clone());
                    changed = true;
                }
            }
        }
        return changed;
    }
    item.evidence.push(original.clone());
    true
}

pub fn combine(anchor: &mut Item, other: &Item) {
    let formal = official(anchor);
    let reliable = other.evidence.iter().any(|e| !e.approximate);
    let conflict = !formal
        && reliable
        && anchor.due.is_some()
        && other.due.is_some()
        && anchor.due != other.due;
    let link = if anchor.link.is_empty()
        || assignment_key(&anchor.link).is_none() && assignment_key(&other.link).is_some()
    {
        other.link.clone()
    } else {
        anchor.link.clone()
    };
    let mut work = bind_work(anchor, &link);
    if work.is_none() || same_work_link(&other.link, &link) {
        work = combine_work(work, bind_work(other, &link));
    }
    for original in &other.evidence {
        add_original(anchor, original);
    }
    anchor.evidence.sort_by_key(|e| e.time);
    if anchor.due.is_none()
        && reliable
        && !dates::awaiting_deadline(anchor)
        && dates::stored_day(anchor).is_none()
    {
        anchor.due = other.due;
    }
    let latest = dates::Saved::newer(
        dates::decode_saved(&anchor.local_deadline),
        dates::decode_saved(&other.local_deadline),
    );
    if let Some(local) = latest {
        anchor.local_deadline = local.encode();
    }
    let effective = match dates::corrected(anchor) {
        Some(date) => date.exact_time(),
        None => anchor.due,
    };
    if effective.is_some() && other.reminded == effective {
        anchor.reminded = other.reminded;
    }
    anchor.link = link;
    anchor.work = work;
    anchor.attention |= conflict;
    anchor.updated = anchor.updated.max(other.updated);
    anchor.done |= other.done;
    anchor.submitted |= other.submitted;
    anchor.done |= anchor.submitted;
    anchor.completed_at = time_min(anchor.completed_at, other.completed_at);
    anchor.amended |= other.amended;
    anchor.reminder_override = anchor.reminder_override.or(other.reminder_override);
    for event in actions::activity(other) {
        actions::record_activity(anchor, event);
    }
}

fn assignment_compatible(item: &Item, entry: &Prepared) -> bool {
    let target = get(&entry.input.extra, "course.target");
    if !exact_class(target) {
        return true;
    }
    let old = classes(item, i64::MIN);
    old.is_empty() || old.len() == 1 && old.contains(target)
}

fn direct(inbox: &Inbox, entry: &Prepared, assignments: &Assignments) -> Option<usize> {
    let candidate = &entry.candidate;
    let sample = entry.input.sample;
    let homework = candidate.kind == "HOMEWORK";
    let current = if homework {
        assignment_key(&candidate.link).map(|key| assignments.candidates(&key))
    } else {
        None
    };
    let mut highest = 0;
    let mut best = None;
    if homework
        && !sample
        && crate::matching::combined(&entry.evidence.body)
        && entry.evidence.channel != "WEB"
        && !course_input(&entry.input)
    {
        return None;
    }
    for (index, old) in inbox.items.iter().enumerate() {
        if old.kind != candidate.kind || old.sample != sample {
            continue;
        }
        let strength = if homework && !sample {
            if !entry.restored.is_empty() && entry.restored == old.identity {
                3
            } else if let (Some(known), Some(candidates)) =
                (assignments.key(old.id), current.as_ref())
            {
                candidates.get(known).copied().unwrap_or(0)
            } else if old.identity.starts_with("live:chaoxing:")
                && (old.identity == entry.identity || old.identity == entry.legacy_identity)
            {
                2
            } else if !entry.input.identity.is_empty()
                && old.identity == entry.identity
                && !entry.input.extra.contains_key("pasted")
                && !entry.identity.starts_with("live:course:")
            {
                1
            } else {
                0
            }
        } else if !entry.identity.is_empty() && entry.identity == old.identity
            || !candidate.link.is_empty()
                && candidate.link == old.link
                && link_key(&old.link).is_some()
        {
            1
        } else {
            0
        };
        if strength == 0
            || strength < highest
            || homework && (!assignment_compatible(old, entry) || notice_envelope(old))
        {
            continue;
        }
        if strength == highest {
            best = None;
        } else {
            best = Some(index);
            highest = strength;
        }
    }
    best
}

fn apply_status(item: &mut Item, entry: &Prepared, now: i64) {
    let input = &entry.input;
    if !course_input(input) || input.sample || entry.evidence.approximate {
        return;
    }
    let time = entry.evidence.time;
    // Only positive, form-bound evidence may set the submitted state. An
    // unsubmitted row alone never undoes a local completion or earlier receipt.
    if (input.submitted || get(&input.extra, "receipt") == "SUBMITTED")
        && assignment_key(&entry.candidate.link).is_some()
        && time > actions::last_reopen(item)
        && !item.submitted
        && actions::with_done(item, true, true, time.min(now))
    {
        actions::record_activity(item, actions::Activity::new("SUBMITTED", "CHAOXING", time));
    } else if get(&input.extra, "receipt") == "REOPENED"
        && item.submitted
        && same_work_link(&item.link, &entry.candidate.link)
        && time > actions::last_course_submission(item)
        && time > actions::last_reopen(item)
        && item.completed_at.is_none_or(|t| time > t)
        && actions::with_done(item, false, false, time.min(now))
    {
        actions::record_activity(item, actions::Activity::new("REOPENED", "CHAOXING", time));
    }
}

pub(crate) fn ingest(
    inbox: &mut Inbox,
    entry: &Prepared,
    known: Option<usize>,
    assignments: &Assignments,
    now: i64,
) -> Result<Delivery, String> {
    let c = &entry.candidate;
    let e = &entry.evidence;
    let course = course_input(&entry.input);
    let Some(index) = known.or_else(|| direct(inbox, entry, assignments)) else {
        let mut fresh = Item {
            kind: c.kind.clone(),
            title: c.title.clone(),
            identity: entry.identity.clone(),
            due: if c.is_change || e.approximate {
                None
            } else {
                c.due
            },
            link: c.link.clone(),
            updated: e.time,
            attention: c.is_change,
            sample: entry.input.sample,
            work: entry.input.work.clone(),
            evidence: vec![e.clone()],
            ..Default::default()
        };
        apply_status(&mut fresh, entry, now);
        let id = insert(inbox, fresh)?;
        return Ok(Delivery::added(id, &e.key, false));
    };
    let old = &mut inbox.items[index];
    let replay = known.is_some();
    let reobserved =
        replay && course && dates::reobserved_course_change(&old.evidence, &e.body, e.time);
    if replay && !reobserved {
        let mut changed = false;
        if course {
            for prior in &mut old.evidence {
                if prior.key == e.key
                    && dates::newer_countdown(&prior.body, prior.time, &e.body, e.time)
                {
                    *prior = e.clone();
                    changed = true;
                }
            }
            let previous = (old.done, old.submitted);
            apply_status(old, entry, now);
            changed |= previous != (old.done, old.submitted);
            if let Some(work) = &entry.input.work {
                let merged = combine_work(old.work.take(), Some(work.clone()));
                old.work = merged;
            }
        }
        return Ok(Delivery::existing(old.id, changed));
    }
    if reobserved {
        if let Some(previous) = old.evidence.iter_mut().find(|x| x.key == e.key) {
            *previous = e.clone();
        }
    } else {
        add_original(old, e);
    }
    if c.kind == "OTHER" && old.general.contains("\tarticle") {
        return Ok(Delivery::added(old.id, &e.key, false));
    }
    let newer = reobserved || e.time >= old.updated;
    let different = c.due.is_some() && old.due != c.due;
    let amend = !e.approximate
        && different
        && newer
        && (c.is_change && (old.sample || old.kind != "HOMEWORK") || course && old.due.is_some());
    if !e.approximate {
        if amend || old.due.is_none() && c.due.is_some() && !c.is_change {
            old.due = c.due;
            old.attention = false;
        } else if c.is_change && c.due.is_none() && (old.sample || old.kind != "HOMEWORK")
            || different && !c.is_change && newer
        {
            old.attention = true;
        }
    }
    let upgrade =
        course && !old.identity.starts_with("live:sync:") && (!official(old) || !c.link.is_empty());
    let preferred = !c.link.is_empty()
        && (course && (!official(old) || newer) || amend && assignment_key(&old.link).is_none());
    if old.link.is_empty() || preferred {
        old.work = bind_work(old, &c.link);
        old.link.clone_from(&c.link);
    }
    if course && entry.input.work.is_some() {
        old.work = combine_work(old.work.take(), entry.input.work.clone());
    }
    if course && (newer || !official(old)) && !flag(&old.extra, "titleEdited") {
        old.title.clone_from(&c.title);
    }
    if (old.identity.is_empty() || upgrade) && !entry.identity.is_empty() {
        old.identity.clone_from(&entry.identity);
    }
    old.updated = old.updated.max(e.time);
    old.amended |= amend;
    apply_status(old, entry, now);
    let mut delivery = Delivery::added(old.id, &e.key, amend);
    if reobserved {
        delivery.refs.clear();
    }
    Ok(delivery)
}

#[derive(Clone)]
struct Node {
    index: usize,
    proof: Proof,
    classes: BTreeSet<String>,
    unreliable: bool,
}

fn allows(a: &Node, b: &Node, items: &[Item]) -> bool {
    if a.classes.is_empty() {
        return true;
    }
    if !b.classes.is_empty() && (a.classes.len() != 1 || a.classes != b.classes) {
        return false;
    }
    let other = &items[b.index];
    if b.proof.course && other.link.is_empty() {
        return false;
    }
    if !Provider::Ucas.accepts(&other.link) {
        return true;
    }
    assignment_course_target(&other.link).is_some_and(|target| {
        a.classes.len() == 1 && a.classes.contains(&target) && exact_class(&target)
    })
}

fn label(text: &str) -> String {
    let raw = normalize(&without_links(text));
    let raw=re!(r"【[^】]+】|(?:课程|学科|科目|章节|标题|名称)\s*[:：]|\b(?:assignment|homework|deadline|due)\b|作业(?:标题|内容|要求|通知|发布|已发布)?|提交|要求|请完成|如下|提醒").replace_all(&raw,"");
    compact(&raw)
}

/// A precise date is only corroboration. It cannot identify a homework on its
/// own, even if the class has just one visible deadline.
fn corroborated(a: &Node, b: &Node, items: &[Item]) -> bool {
    let (left, right) = (&a.proof, &b.proof);
    if a.unreliable
        || b.unreliable
        || left.updated.abs_diff(right.updated) > TERM_WINDOW
        || left.sections != right.sections
        || left.signatures.len() > 1
        || right.signatures.len() > 1
        || !left.links.is_empty() && !right.links.is_empty()
        || !left.signatures.is_empty()
            && !right.signatures.is_empty()
            && left.signatures != right.signatures
        || left.courses.is_disjoint(&right.courses)
            && (a.classes.len() != 1 || a.classes != b.classes)
    {
        return false;
    }
    let (x, y) = (&items[a.index], &items[b.index]);
    if x.due.is_none() || x.due != y.due || x.attention || y.attention {
        return false;
    }
    let distinctive = |name: &str, other: &Item| {
        let phrase = label(name);
        if phrase.chars().count()<5||re!(r"^(?:本次|下次|本周|下周|本月)?(?:课程)?(?:实验报告|期末论文|课程设计|课程论文|实验|练习|习题|任务|报告|通知|要求|内容|细则|提醒|安排|设计|说明)$").is_match(&phrase){return false;}
        other.evidence.iter().any(|e| {
            !e.approximate
                && e.body
                    .lines()
                    .take(8)
                    .any(|line| label(line).contains(&phrase))
        })
    };
    distinctive(&x.title, y) || distinctive(&y.title, x)
}

fn match_score(a: &Node, b: &Node, items: &[Item], assignments: &Assignments) -> u8 {
    let n = score(&a.proof, &b.proof);
    if n == 101
        && a.proof
            .links
            .first()
            .zip(b.proof.links.first())
            .is_some_and(|(x, y)| !assignments.allows(x, y))
    {
        return 0;
    }
    if !allows(a, b, items) || !allows(b, a, items) {
        return 0;
    }
    if n > 0 {
        return n;
    }
    if corroborated(a, b, items) {
        30
    } else {
        0
    }
}

/// Narrow the candidate set by course/verified class/publication before scoring.
/// Assignment variants with different query fields still need comparison.
#[derive(Default)]
struct Peers {
    entries: Vec<Node>,
    by_key: HashMap<String, Vec<usize>>,
}
impl Peers {
    fn keys(node: &Node) -> impl Iterator<Item = String> + '_ {
        let p = &node.proof;
        p.courses
            .iter()
            .map(|s| format!("c{s}"))
            .chain(node.classes.iter().map(|s| format!("v{s}")))
            .chain(p.publications.iter().map(|s| format!("p{s}")))
            .chain(p.links.iter().flat_map(|link| buckets(link)))
    }
    fn push(&mut self, node: Node) {
        let index = self.entries.len();
        for key in Self::keys(&node) {
            self.by_key.entry(key).or_default().push(index);
        }
        self.entries.push(node);
    }
    fn absorb(&mut self, index: usize, notice: &Node) {
        let node = &mut self.entries[index];
        let before = Self::keys(node).collect::<HashSet<_>>();
        node.classes.extend(notice.classes.iter().cloned());
        node.proof
            .sections
            .extend(notice.proof.sections.iter().cloned());
        if node.proof.links.is_empty() {
            node.proof.links.clone_from(&notice.proof.links);
        }
        if node.proof.signatures.is_empty() {
            node.proof.signatures.clone_from(&notice.proof.signatures);
        }
        for key in Self::keys(node).filter(|key| !before.contains(key)) {
            self.by_key.entry(key).or_default().push(index);
        }
    }
    fn unique(&self, notice: &Node, items: &[Item], assignments: &Assignments) -> Option<usize> {
        let mut seen = HashSet::new();
        let mut strongest = 0;
        let mut best = None;
        for key in Self::keys(notice) {
            if let Some(indices) = self.by_key.get(&key) {
                for &index in indices {
                    if !seen.insert(index) {
                        continue;
                    }
                    let candidate = &self.entries[index];
                    let strength = match_score(notice, candidate, items, assignments);
                    if strength > strongest {
                        best = Some(index);
                        strongest = strength;
                    } else if strength > 0 && strength == strongest {
                        best = None;
                    }
                }
            }
        }
        best
    }
}

fn merge_at(items: &mut [Item], keep: usize, loose: usize) {
    if keep < loose {
        let (a, b) = items.split_at_mut(loose);
        combine(&mut a[keep], &b[0]);
    } else if keep > loose {
        let (a, b) = items.split_at_mut(keep);
        combine(&mut b[0], &a[loose]);
    }
}

fn part_source(original: &Evidence, part: &Input, link: &str) -> Evidence {
    let protocol = if original.channel == "QQ" {
        "qq-history"
    } else {
        "wechat-copy"
    };
    let saved = [false, true].into_iter().any(|legacy| {
        let key = history_key(
            protocol,
            &original.origin,
            &original.body,
            original.time,
            legacy,
        );
        digest(&format!("live:{key}")) == original.key
    });
    let body = &part.evidence.body;
    let key = if saved {
        digest(&format!(
            "live:{}",
            history_key(protocol, &original.origin, body, original.time, false)
        ))
    } else {
        digest(&format!("legacy-homework-part:{}\n{body}", original.key))
    };
    Evidence {
        body: body.clone(),
        link: link.into(),
        key,
        ..original.clone()
    }
}

fn untouched(item: &Item) -> bool {
    item.evidence.len() == 1
        && !item.evidence[0].approximate
        && !item.evidence[0].provenance.is_empty()
        && !item.closed()
        && !item.amended
        && item.due.is_none()
        && item.completed_at.is_none()
        && item.reminded.is_none()
        && item.reminder_override.is_none()
        && item.local_deadline.is_empty()
        && item.work.is_none()
        && item.general.is_empty()
        && !actions::activity(item)
            .iter()
            .any(|ev| matches!(ev.kind.as_str(), "NOTICE_SPLIT" | "NOTICE_STATUS_CHOSEN"))
}

fn attach_parts(
    items: &mut [Item],
    index: usize,
    decisions: &BTreeSet<(i64, i64)>,
    redirects: &BTreeMap<i64, i64>,
    rule: &Rule,
    since: i64,
    now: i64,
) {
    if assignment_key(&items[index].link).is_some() {
        let work = bind_work(&items[index], "");
        items[index].link.clear();
        items[index].due = None;
        items[index].work = work;
    }
    let item_id = items[index].id;
    let originals = items[index].evidence.clone();
    for original in originals {
        if original.approximate || original.time < since || !chat(&original.channel) {
            continue;
        }
        let group = group_key(&original.channel, &original.origin);
        if !receipts(&original.provenance, original.time).contains_key(&group) {
            continue;
        }
        let mut input = Input {
            evidence: original.clone(),
            extra: original.extra.clone(),
            ..Default::default()
        };
        input.extra.insert("group".into(), original.origin.clone());
        let parts = split_chat(&input);
        if !all_linked(&parts) {
            continue;
        }
        let mut all_present = true;
        for part in parts {
            let Some(link) = assignment_links(&part.evidence.body).into_iter().next() else {
                all_present = false;
                continue;
            };
            let mut candidates = items.iter().enumerate().filter(|(_, i)| {
                i.kind == "HOMEWORK"
                    && !i.sample
                    && i.id != item_id
                    && !redirects.contains_key(&i.id)
                    && same_work_link(&i.link, &link)
            });
            let Some((other, target)) = candidates.next() else {
                all_present = false;
                continue;
            };
            if candidates.next().is_some() || blocked(decisions, redirects, item_id, target.id) {
                all_present = false;
                continue;
            }
            let evidence = part_source(&original, &part, &link);
            if target.evidence.iter().any(|e| {
                e.key == evidence.key
                    || e.channel == evidence.channel
                        && e.origin == evidence.origin
                        && e.body == evidence.body
                        && e.time == evidence.time
            }) {
                continue;
            }
            if !official(target) || !rule.accepts_input(&part, "HOMEWORK", "") {
                all_present = false;
                continue;
            }
            add_original(&mut items[other], &evidence);
            items[other].evidence.sort_by_key(|e| e.time);
        }
        if all_present
            && untouched(&items[index])
            && actions::with_done(&mut items[index], true, false, now)
        {
            actions::record_activity(
                &mut items[index],
                actions::Activity::new("NOTICE_SPLIT", &original.channel, now),
            );
        }
    }
}

pub(crate) fn repair_detail(item: &mut Item) {
    if item.kind != "HOMEWORK"
        || item.sample
        || assignment_key(&item.link).is_none()
        || item.due.is_some()
    {
        return;
    }
    let Some(work) = &item.work else {
        return;
    };
    let fits = |time| dates::stored_day(item).is_none_or(|d| day(time) == Some(d));
    if let Some(time) = work.deadline {
        if !dates::awaiting_deadline(item)
            && fits(time)
            && dates::course_detail_time(&item.evidence, Some(time)).is_some()
        {
            item.attention = false;
        }
    } else if let Some(time) =
        dates::detail_time(&work.overview, item.updated).filter(|ms| fits(*ms))
    {
        item.due = Some(time);
        item.attention = false;
    }
}

fn annotate(item: &mut Item, patterns: &Patterns, groups: &BTreeMap<String, String>, since: i64) {
    for source in &mut item.evidence {
        if source.channel == "WECHAT" {
            if !patterns.keys(&source.body).is_empty() {
                source
                    .extra
                    .insert("recognizedHomework".into(), "true".into());
            } else {
                source.extra.remove("recognizedHomework");
            }
        }
        if !groups.is_empty()
            && chat(&source.channel)
            && !source.approximate
            && source.time >= since
        {
            let key = group_key(&source.channel, &source.origin);
            if let Some(target) = groups.get(&key).filter(|target| {
                exact_class(target) && receipts(&source.provenance, source.time).contains_key(&key)
            }) {
                source.extra.insert("course.target".into(), target.clone());
                source.extra.insert("courseMatch".into(), "true".into());
            }
        }
    }
    if notice_envelope(item) {
        item.extra.insert("noticeEnvelope".into(), "true".into());
    } else {
        item.extra.remove("noticeEnvelope");
    }
    let facts = title_facts(item);
    if !facts.title.is_empty() && facts.title != item.title && !flag(&item.extra, "titleEdited") {
        item.title = facts.title;
    }
}

pub(crate) fn reconcile(
    inbox: &mut Inbox,
    rule: &Rule,
    patterns: &Patterns,
    checked: &BTreeMap<String, String>,
    now: i64,
    redirects: &mut BTreeMap<i64, i64>,
) {
    let since = cutoff(now);
    let decisions = separations(inbox);
    let mut formal = Peers::default();
    let mut assignments = Assignments::default();
    let mut pending = vec![];
    let mut envelopes = vec![];
    for (index, item) in inbox.items.iter_mut().enumerate() {
        if item.sample || item.kind != "HOMEWORK" || item.evidence.is_empty() {
            continue;
        }
        annotate(item, patterns, checked, since);
        let proof = describe_with(item, patterns);
        for key in &proof.links {
            assignments.observe(key);
        }
        let node = Node {
            index,
            classes: classes(item, since),
            proof,
            unreliable: item.evidence.iter().all(|e| e.approximate),
        };
        if node.proof.course {
            formal.push(node);
        } else if node.proof.links.len() > 1
            || node.proof.links.is_empty() && node.proof.signatures.len() > 1
            || flag(&item.extra, "noticeEnvelope")
        {
            envelopes.push(index);
        } else {
            pending.push(node);
        }
    }
    // A direct observation controls the retained title over an approximate copy.
    pending.sort_by_key(|node| node.unreliable);
    let mut standing = Peers::default();
    let items = &mut inbox.items;
    for notice in pending {
        let from = items[notice.index].id;
        let allowed = |node: &Node| !blocked(&decisions, redirects, items[node.index].id, from);
        let target = formal
            .unique(&notice, items, &assignments)
            .map(|i| &formal.entries[i])
            .filter(|peer| allowed(peer));
        let target = if let Some(node) = target {
            Some(node.index)
        } else if let Some(i) = standing
            .unique(&notice, items, &assignments)
            .filter(|i| allowed(&standing.entries[*i]))
        {
            standing.absorb(i, &notice);
            Some(standing.entries[i].index)
        } else {
            None
        };
        if let Some(target) = target {
            merge_at(items, target, notice.index);
            redirects.insert(from, items[target].id);
        } else {
            standing.push(notice);
        }
    }
    for index in envelopes {
        attach_parts(items, index, &decisions, redirects, rule, since, now);
    }
    items.retain(|item| !redirects.contains_key(&item.id));
    for item in items
        .iter_mut()
        .filter(|i| i.kind == "HOMEWORK" && !i.sample)
    {
        repair_detail(item);
        dates::reconcile(item);
    }
}
