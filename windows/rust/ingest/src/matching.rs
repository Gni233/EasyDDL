//! Evidence is deliberately asymmetric. Formal course identity must never come
//! from a chat message already attached to the same assignment.
use crate::chat::distinct_headings;
use crate::patterns::{ordinal, sections, Patterns};
use crate::util::*;
use easyddl_course_links::{
    ambiguous_assignment, assignment_key, assignment_match, distinct_assignments,
};
use easyddl_domain::{Evidence, Inbox, Item};
use std::collections::{BTreeMap, BTreeSet};

pub(crate) const TERM_WINDOW: u64 = 135 * 86_400_000;

#[derive(Clone, Default, Debug, PartialEq, Eq)]
pub struct Proof {
    pub updated: i64,
    pub course: bool,
    pub title: String,
    pub courses: BTreeSet<String>,
    pub sections: BTreeSet<String>,
    pub signatures: BTreeSet<String>,
    pub links: BTreeSet<String>,
    pub learned: BTreeSet<String>,
    pub publications: BTreeSet<String>,
}

impl Proof {
    pub fn single_signature(&self, signature: &str) -> Self {
        Self {
            title: String::new(),
            signatures: BTreeSet::from([signature.to_owned()]),
            learned: BTreeSet::new(),
            publications: BTreeSet::new(),
            ..self.clone()
        }
    }
    pub fn identifies_work(&self) -> bool {
        self.signatures.len() == 1 || self.signatures.is_empty() && distinct_title(&self.title)
    }
}

#[derive(Clone, Default, Debug, PartialEq, Eq)]
pub struct TitleFacts {
    pub course: String,
    pub title: String,
    pub chapter: String,
}

fn add(choices: &mut BTreeMap<String, String>, value: &str) {
    if !value.trim().is_empty() {
        choices
            .entry(normalize(value))
            .or_insert_with(|| value.trim().to_string());
    }
}

fn single(choices: &BTreeMap<String, String>) -> String {
    if choices.len() == 1 {
        choices.values().next().cloned().unwrap_or_default()
    } else {
        String::new()
    }
}

fn course_name(raw: &str) -> &str {
    let s = raw.trim();
    if s.encode_utf16().count() > 80
        || s.chars().any(char::is_control)
        || re!(r"^(?:学习通(?:作业页)?|国科大在线|课程\s*[\d·\s]+)$").is_match(s)
    {
        ""
    } else {
        s
    }
}

fn fields(body: &str) -> Vec<(String, String)> {
    if body.encode_utf16().count() > 12000
        || !body.contains([':', '：'])
        || distinct_headings(body)
        || assignment_links(body).len() > 1
    {
        return vec![];
    }
    re!(r"(?m)^[ \t　]*(课程(?:名称)?|学科|科目|章次|章节|所在章节|作业(?:标题|名称))[ \t　]*[:：][ \t　]*([^\r\n]{1,160})\r?$")
        .captures_iter(body).filter_map(|c|{
            let value=without_links(&c[2]);
            let text=value.trim();
            if text.is_empty()||text.chars().any(char::is_control){return None;}
            Some((c[1].to_string(),if c[1].starts_with("作业"){title_limit(text)}else{text.to_string()}))
        }).collect()
}

pub(crate) fn explicit_title(body: &str) -> String {
    let mut titles = BTreeMap::new();
    for (label, value) in fields(body) {
        if label.starts_with("作业") {
            add(&mut titles, &value);
        }
    }
    single(&titles)
}

/// Explicit course caption for task surfaces; never repeat a leading course.
pub fn course_caption(item: &Item, display_title: &str) -> String {
    if item.kind != "HOMEWORK" {
        return String::new();
    }
    let facts = title_facts(item);
    let course = facts.course.trim();
    if course.is_empty() || display_title.starts_with(course) {
        return String::new();
    }
    course.to_owned()
}

pub fn title_facts(item: &Item) -> TitleFacts {
    let (mut platform, mut declared, mut groups, mut titles, mut chapters) = (
        BTreeMap::new(),
        BTreeMap::new(),
        BTreeMap::new(),
        BTreeMap::new(),
        BTreeMap::new(),
    );
    for e in &item.evidence {
        if e.approximate {
            continue;
        }
        if e.channel == "CHAOXING" {
            add(&mut platform, course_name(&e.origin));
        } else if chat(&e.channel) {
            add(&mut groups, course_name(get(&e.extra, "course")));
        } else {
            continue;
        }
        for (name, value) in fields(&e.body) {
            if name.starts_with("作业") {
                add(&mut titles, &value);
            } else if name.contains('章') {
                if re!(r"^第[ \t　]*[0-9０-９〇零一二两三四五六七八九十百]+[ \t　]*(?:章(?:[ \t　]*第[ \t　]*[0-9０-９〇零一二两三四五六七八九十百]+[ \t　]*节)?|节|单元)$").is_match(&value){
                    add(&mut chapters,&value);
                }
            } else {
                add(&mut declared, course_name(&value));
            }
        }
    }
    let course = single(if !platform.is_empty() {
        &platform
    } else if !declared.is_empty() {
        &declared
    } else {
        &groups
    });
    let named = single(&titles);
    let metadata =
        re!(r"^(?:课程(?:名称)?|学科|科目|章次|章节|所在章节|作业(?:标题|名称))\s*[:：]")
            .is_match(&item.title);
    TitleFacts {
        course,
        title: if metadata && !named.is_empty() {
            named
        } else {
            item.title.clone()
        },
        chapter: single(&chapters),
    }
}

pub fn official(item: &Item) -> bool {
    if item.identity.contains(":chaoxing:") {
        return true;
    }
    if !item.identity.starts_with("live:sync:") {
        return false;
    }
    let Some(key) = assignment_key(&item.link) else {
        return false;
    };
    item.evidence.iter().any(|e| {
        e.channel == "CHAOXING"
            && !e.approximate
            && assignment_key(&e.link).is_some_and(|other| assignment_match(&key, &other) > 0)
    })
}

pub(crate) fn combined(body: &str) -> bool {
    distinct_headings(body) || assignment_links(body).len() > 1
}

fn envelope(e: &Evidence) -> bool {
    e.channel != "WEB" && combined(&e.body)
}

pub fn notice_envelope(item: &Item) -> bool {
    if item.kind != "HOMEWORK" || official(item) || !item.evidence.iter().any(envelope) {
        return false;
    }
    let Some(key) = assignment_key(&item.link) else {
        return true;
    };
    let mut independent = false;
    for e in &item.evidence {
        if envelope(e) {
            let keys = links(&e.body).filter_map(assignment_key).collect();
            if ambiguous_assignment(&key, &keys, None) {
                return true;
            }
        } else if !e.approximate {
            let addresses = assignment_links(&e.body);
            independent |= addresses.len() == 1 && same_work_link(&item.link, &addresses[0]);
        }
    }
    !independent
}

fn course_label(v: &str, formal: bool) -> String {
    let label = compact(v)
        .replace("高等数学", "高数")
        .replace("计算机组成原理", "计组");
    if formal {
        label
    } else {
        re!(r"(?:课程交流群|课程群|班级群|作业群|教学群|交流群|群聊|群)$")
            .replace(&label, "")
            .into_owned()
    }
}

fn add_course(courses: &mut BTreeSet<String>, value: &str, formal: bool) {
    let v = normalize(value);
    let mut put = |s: &str, formal| {
        let label = course_label(s, formal);
        if label.chars().count()>=2 && !label.bytes().all(|c|c.is_ascii_digit()) &&
            !re!(r"^(?:微信|qq|学习通(?:作业页)?|国科大在线|手动导入|网页(?:订阅|汇入)|群公告|班级|[a-z0-9一二三四五六七八九甲乙丙丁]+班|课程[0-9]*|课程通知|作业|实验|通知)$").is_match(&label) {
            courses.insert(label);
        }
    };
    put(&v, formal);
    if formal {
        for cap in re!(r"\(([^()]{2,28})\)").captures_iter(&v) {
            put(&cap[1], true);
        }
    }
}

fn invalid_after(text: &str, end: usize, suffix: &str) -> bool {
    text[end..]
        .chars()
        .next()
        .is_some_and(|c| c.is_ascii_digit() || suffix.contains(c))
}

/// Number, chapter, exercise part and lab are separate identity dimensions.
/// OCR confusions are used only for matching, never to change the saved original.
pub fn signatures(value: &str) -> BTreeSet<String> {
    let text: String = normalize(value)
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect();
    let mut out = BTreeSet::new();
    for cap in re!(r"(?:第)?([0-9一二两三四五六七八九十零〇]{1,5})章(?:作业|乍业|亻乍业)")
        .captures_iter(&text)
    {
        out.insert(format!("chapter:{}", ordinal(&cap[1])));
    }
    for cap in re!(r"第([0-9一二两三四五六七八九十零〇]{1,5})(?:\(([0-9一二两三四五六七八九十零〇]{1,5})\))?(?:次|份)?(?:作业|乍业|亻乍业)(?:\(([0-9一二两三四五六七八九十零〇]{1,5})\))?|(?:作业|乍业|亻乍业)(?:第)?([0-9一二两三四五六七八九十零〇]{1,5})(?:\(([0-9一二两三四五六七八九十零〇]{1,5})\))?").captures_iter(&text){
        let prefix=cap.get(1).is_some();
        if !prefix&&invalid_after(&text,cap.get(0).unwrap().end(),"一二两三四五六七八九十零〇月日点题"){continue;}
        let base=format!("work:{}",ordinal(&cap[if prefix{1}else{4}]));
        if let Some(part)=cap.get(2).or_else(||cap.get(3)).or_else(||cap.get(5)){
            out.insert(format!("{base}.{}",ordinal(part.as_str())));
            if prefix&&cap.get(2).is_some()&&cap.get(3).is_some(){out.insert(format!("{base}.{}",ordinal(&cap[3])));}
        }else{out.insert(base);}
    }
    for cap in re!(r"第([0-9一二两三四五六七八九十零〇]{1,5})(?:次)?实验(?:报告)?|实验([0-9一二两三四五六七八九十零〇]{1,5})").captures_iter(&text){
        if cap.get(1).is_none()&&invalid_after(&text,cap.get(0).unwrap().end(),"月日点"){continue;}
        out.insert(format!("lab:{}",ordinal(&cap[if cap.get(1).is_some(){1}else{2}])));
    }
    if re!(r"(?:期中|中期)(?:作业|乍业|亻乍业)").is_match(&text) {
        out.insert("midterm".into());
    }
    out
}

fn distinct_title(title: &str) -> bool {
    title.chars().count()>=3 && !re!(r"^(?:本周|本次|本章|当前|今日|今天|这周|下周|每周)?(?:课后|随堂|课程)?(?:作业|练习|习题|实验(?:报告)?|通知)(?:通知|安排|要求|说明|提醒|更新|汇总)?$").is_match(title)
}

pub fn describe(item: &Item, inbox: &Inbox) -> Proof {
    describe_with(item, &Patterns::read(inbox))
}

pub(crate) fn describe_with(item: &Item, patterns: &Patterns) -> Proof {
    let mut proof = Proof {
        updated: item.updated,
        ..Default::default()
    };
    if notice_envelope(item) {
        return proof;
    }
    let formal = official(item)
        && item
            .evidence
            .iter()
            .any(|e| e.channel == "CHAOXING" && !e.approximate);
    proof.course = formal;
    proof.learned = patterns.keys(&item.title);
    proof.title =
        compact(&re!(r"(?:已经|现已|已)?(?:发布|布置)$").replace(&normalize(&item.title), ""));
    let named = signatures(&item.title);
    let mut ids: Vec<_> = assignment_key(&item.link).into_iter().collect();
    for e in &item.evidence {
        if !formal && envelope(e) {
            continue;
        }
        let mut lines = e.body.lines().filter(|line| !line.is_empty());
        let heading = lines.next().unwrap_or_default();
        if e.channel == "WEB" && !e.approximate {
            if let Some(page) = lines.next() {
                let page = if e.origin.ends_with(ARTICLE_SUFFIX) {
                    page
                } else {
                    &e.link
                };
                let heading = compact(heading);
                if assignment_key(page).is_none() && distinct_title(&heading) {
                    if let Some(key) = link_key(page) {
                        proof.publications.insert(format!("{key}\n{heading}"));
                    }
                }
            }
        }
        if formal && (e.channel != "CHAOXING" || e.approximate) {
            continue;
        }
        add_course(&mut proof.courses, &e.origin, formal);
        proof.sections.extend(sections(&e.origin));
        if !formal && !e.approximate && chat(&e.channel) {
            let course = get(&e.extra, "course");
            if !course.is_empty() {
                add_course(&mut proof.courses, course, true);
                proof.sections.extend(sections(course));
            }
            for (key, value) in fields(&e.body) {
                if !key.contains('章') && !key.starts_with("作业") {
                    add_course(&mut proof.courses, course_name(&value), false);
                    proof.sections.extend(sections(&value));
                }
            }
        }
        for label in
            re!(r"【([^】]{2,80})】|《([^》]{2,80})》\s*(?:第|作业|实验)").captures_iter(heading)
        {
            let course = &label[if label.get(1).is_some() { 1 } else { 2 }];
            add_course(&mut proof.courses, course, formal);
            proof.sections.extend(sections(course));
        }
        if named.is_empty() {
            proof.signatures.extend(signatures(&without_links(&e.body)));
        }
        if !formal && !e.approximate {
            proof.learned.extend(patterns.keys(&e.body));
        }
        ids.extend(assignment_key(&e.link));
        ids.extend(links(&e.body).filter_map(assignment_key));
    }
    if !named.is_empty() {
        proof.signatures = named;
    }
    proof.links = distinct_assignments(&ids).into_iter().collect();
    proof
}

pub(crate) fn different_sections(a: &Proof, b: &Proof) -> bool {
    !a.sections.is_empty() && !b.sections.is_empty() && a.sections.is_disjoint(&b.sections)
}

pub(crate) fn same_publication(a: &Proof, b: &Proof) -> bool {
    a.updated.abs_diff(b.updated) <= TERM_WINDOW
        && !different_sections(a, b)
        && !a.publications.is_disjoint(&b.publications)
}

pub(crate) fn exact_title(a: &Proof, b: &Proof) -> bool {
    a.title == b.title && distinct_title(&a.title)
}

pub fn same_work(left: &Proof, right: &Proof) -> bool {
    if left.signatures.len() > 1 || right.signatures.len() > 1 {
        return false;
    }
    if !left.signatures.is_empty() && !right.signatures.is_empty() {
        left.signatures == right.signatures
    } else {
        exact_title(left, right)
    }
}

pub fn identifies_work(proof: &Proof) -> bool {
    proof.identifies_work()
}

pub fn score(a: &Proof, b: &Proof) -> u8 {
    if a.links.len() > 1 || b.links.len() > 1 {
        return 0;
    }
    if let (Some(a), Some(b)) = (a.links.first(), b.links.first()) {
        return match assignment_match(a, b) {
            0 => 0,
            n => 100 + n,
        };
    }
    if a.updated.abs_diff(b.updated) > TERM_WINDOW {
        return 0;
    }
    if same_publication(a, b) {
        return 85;
    }
    if different_sections(a, b)
        || a.sections.is_empty() != b.sections.is_empty()
        || a.signatures.len() > 1
        || b.signatures.len() > 1
        || a.courses.is_disjoint(&b.courses)
    {
        return 0;
    }
    let same = !a.signatures.is_disjoint(&b.signatures);
    if !same && !a.signatures.is_empty() && !b.signatures.is_empty() {
        return 0;
    }
    let title = exact_title(a, b);
    if a.course && b.course {
        return if a.links.is_empty() && b.links.is_empty() && title {
            60
        } else {
            0
        };
    }
    if title {
        60
    } else if same {
        45
    } else if !a.learned.is_disjoint(&b.learned) {
        35
    } else {
        0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn separate_ordinals_subparts_and_clock_numbers() {
        for (raw, key) in [
            ("第十二次作业", "work:12"),
            ("作业二（3）", "work:2.3"),
            ("第四章作业", "chapter:4"),
            ("实验二报告", "lab:2"),
            ("中期作业", "midterm"),
            ("第２次亻乍业", "work:2"),
        ] {
            assert_eq!(signatures(raw), BTreeSet::from([key.to_string()]));
        }
        assert!(signatures("作业 8月2日 截止，实验 9点").is_empty());
        assert_eq!(signatures("第2（1）次作业（2）").len(), 2);
    }

    #[test]
    fn official_does_not_inherit_chat_context() {
        let course = Evidence {
            channel: "CHAOXING".into(),
            origin: "高等数学（高数）".into(),
            body: "第五次作业".into(),
            ..Default::default()
        };
        let ch = Evidence {
            channel: "QQ".into(),
            origin: "大学英语教学群".into(),
            body: "第五次作业".into(),
            ..Default::default()
        };
        let mut item = Item {
            kind: "HOMEWORK".into(),
            title: "第五次作业".into(),
            identity: "live:chaoxing:work:1".into(),
            evidence: vec![course, ch.clone()],
            ..Default::default()
        };
        let a = describe(&item, &Inbox::default());
        item.identity.clear();
        item.evidence = vec![ch];
        assert_eq!(score(&a, &describe(&item, &Inbox::default())), 0);
        item.evidence[0].origin = "高数教学群".into();
        assert_eq!(score(&a, &describe(&item, &Inbox::default())), 60);
        item.evidence[0].origin = "高数一班教学群".into();
        assert_eq!(score(&a, &describe(&item, &Inbox::default())), 0);
    }

    #[test]
    fn explicit_metadata_conflicts_do_not_choose_first() {
        let mut item=Item{title:"课程:离散数学".into(),evidence:vec![Evidence{channel:"QQ".into(),body:"课程：离散数学\n章节：第八章\n作业标题：关系与函数，证明题\n提交截止时间：2026-12-06 20:00".into(),..Default::default()}],..Default::default()};
        assert_eq!(
            title_facts(&item),
            TitleFacts {
                course: "离散数学".into(),
                chapter: "第八章".into(),
                title: "关系与函数，证明题".into()
            }
        );
        item.evidence.push(Evidence {
            channel: "WECHAT".into(),
            body: "学科：计算机组成原理\n章次：第二章".into(),
            ..Default::default()
        });
        assert_eq!(title_facts(&item).course, "");
        assert_eq!(title_facts(&item).chapter, "");
        item.evidence.push(Evidence {
            channel: "CHAOXING".into(),
            origin: "离散数学".into(),
            ..Default::default()
        });
        assert_eq!(title_facts(&item).course, "离散数学");
    }
}
