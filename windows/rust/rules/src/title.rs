use crate::{
    kind_label, links, normalize, ordered, source_label, without_links, CourseRoster, Display,
    ItemRules, Rule, ITEM_SOURCES,
};
use chrono::{DateTime, Local, NaiveDate};
use easyddl_course_links::{assignment_key, valid_hash};
use easyddl_domain::{Inbox, Item};
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Facts {
    pub kind: String,
    pub title: String,
    pub course: String,
    pub sources: BTreeSet<String>,
    pub date: Option<NaiveDate>,
    pub application_texts: BTreeMap<String, Vec<String>>,
    pub chapter: String,
}

pub fn course(raw: &str) -> String {
    let name = raw.trim();
    if crate::checked_text(name, 1, 80)
        && !pattern!(r"^(?:学习通(?:作业页)?|国科大在线|课程\s*[\d·\s]+)$").is_match(name)
    {
        name.to_string()
    } else {
        String::new()
    }
}

fn chapter_match() -> &'static regex::Regex {
    pattern!(
        r"第[ \t\p{Zs}]*[0-9０-９〇零一二两三四五六七八九十百]+[ \t\p{Zs}]*(?:章(?:[ \t\p{Zs}]*第[ \t\p{Zs}]*[0-9０-９〇零一二两三四五六七八九十百]+[ \t\p{Zs}]*节)?|节|单元)"
    )
}

fn metadata(title: &str) -> bool {
    pattern!(r"^(?:课程(?:名称)?|学科|科目|章次|章节|所在章节|作业(?:标题|名称))[ \t\p{Zs}]*[:：]")
        .is_match(title)
}

fn combined(body: &str) -> bool {
    let heading = pattern!(
        r"(?m)(?:^|[；;])[ \t]*(?:[0-9０-９一二两三四五六七八九十零〇]{1,4}[.．、）)][ \t]*)?(第[0-9０-９一二两三四五六七八九十零〇]{1,4}(?:次|份)?作业|作业[ \t]*[0-9０-９一二两三四五六七八九十零〇]{1,4}|第[0-9０-９一二两三四五六七八九十零〇]{1,4}(?:次)?实验报告|实验[ \t]*[0-9０-９一二两三四五六七八九十零〇]{1,4}报告|期中作业)(?:[：:，,。；;、\s]|$)"
    );
    let mut seen = BTreeSet::new();
    for label in heading.captures_iter(body) {
        seen.insert(normalize(&label[1]));
        if seen.len() > 1 {
            return true;
        }
    }
    let mut assignments = BTreeSet::new();
    for key in links()
        .find_iter(body)
        .filter_map(|s| assignment_key(s.as_str()))
    {
        assignments.insert(key);
        if assignments.len() > 1 {
            return true;
        }
    }
    false
}

#[derive(Default)]
struct Choices(BTreeMap<String, String>);
impl Choices {
    fn add(&mut self, value: String) {
        if !value.trim().is_empty() {
            self.0.entry(normalize(&value)).or_insert(value);
        }
    }
    fn one(self) -> String {
        if self.0.len() == 1 {
            self.0.into_values().next().unwrap_or_default()
        } else {
            String::new()
        }
    }
}

#[derive(Default)]
struct HomeworkFields {
    declared: Choices,
    titles: Choices,
    chapters: Choices,
}

impl HomeworkFields {
    fn collect(&mut self, body: &str) {
        let fields = pattern!(
            r"(?m)^[ \t\p{Zs}]*(课程(?:名称)?|学科|科目|章次|章节|所在章节|作业(?:标题|名称))[ \t\p{Zs}]*[:：][ \t\p{Zs}]*([^\r\n]{1,160})\r?$"
        );
        if body.len() > 48_000
            || crate::width(body) > 12_000
            || !fields.is_match(body)
            || combined(body)
        {
            return;
        }
        for field in fields.captures_iter(body) {
            let name = &field[1];
            let mut text = without_links(&field[2]).trim().to_string();
            if !crate::checked_text(&text, 1, 160) {
                continue;
            }
            if name.starts_with("作业") {
                if crate::width(&text) > 72 {
                    let mut len = 0;
                    text = text
                        .chars()
                        .take_while(|c| {
                            len += c.len_utf16();
                            len <= 71
                        })
                        .collect();
                    text.push('…');
                }
                self.titles.add(text);
            } else if name.contains('章') {
                if chapter_match()
                    .find(&text)
                    .is_some_and(|m| m.as_str() == text)
                {
                    self.chapters.add(text);
                }
            } else {
                self.declared.add(course(&text));
            }
        }
    }
}

/// Only a unique explicitly labelled title is suitable as a replacement.
pub fn explicit_homework_title(body: &str) -> String {
    let mut fields = HomeworkFields::default();
    fields.collect(body);
    fields.titles.one()
}

pub fn item_date(item: &Item) -> Option<NaiveDate> {
    let mut saved = item.local_deadline.split('\t');
    if let (Some(day), Some(time), Some(at), None) =
        (saved.next(), saved.next(), saved.next(), saved.next())
    {
        if at.parse::<i64>().is_ok() && (time.is_empty() || time.parse::<i64>().is_ok()) {
            if let Ok(day) = NaiveDate::parse_from_str(day, "%Y-%m-%d") {
                return Some(day);
            }
        }
    }
    item.due
        .and_then(DateTime::from_timestamp_millis)
        .map(|t| t.with_timezone(&Local).date_naive())
}

impl Facts {
    pub fn from_item(item: &Item) -> Self {
        Self::resolve(item, item_date(item), None)
    }

    /// Build only from non-approximate originals. Prefer course-platform
    /// evidence, then an unambiguous declared course, then verified group
    /// matches. Never use an unverified group label as a subject.
    pub fn resolve(item: &Item, date: Option<NaiveDate>, roster: Option<&CourseRoster>) -> Self {
        let mut facts = Self {
            kind: item.kind.clone(),
            title: item.title.clone(),
            date,
            ..Self::default()
        };
        let homework = item.kind == "HOMEWORK";
        let mut platform = Choices::default();
        let mut groups = Choices::default();
        let mut fields = HomeworkFields::default();
        for e in item.evidence.iter().filter(|e| !e.approximate) {
            if ITEM_SOURCES.contains(&e.channel.as_str()) {
                facts.sources.insert(e.channel.clone());
            }
            if e.channel == "APP" {
                let mut keys = BTreeSet::new();
                for line in e.provenance.lines() {
                    let key = match line.split_once(':') {
                        Some((key, time)) if time.parse::<i64>().is_ok() => key,
                        Some(_) => continue,
                        None => line,
                    };
                    if valid_hash(key) {
                        keys.insert(key);
                    }
                }
                if keys.is_empty() {
                    if let Some(key) = e.extra.get("applicationKey").filter(|key| valid_hash(key)) {
                        keys.insert(key);
                    }
                }
                for key in keys {
                    facts
                        .application_texts
                        .entry(key.to_owned())
                        .or_default()
                        .push(e.body.clone());
                }
            }
            match e.channel.as_str() {
                "CHAOXING" => {
                    let explicit = e.extra.get("course").map(|s| course(s)).unwrap_or_default();
                    let name = if explicit.is_empty() {
                        course(&e.origin)
                    } else {
                        explicit
                    };
                    if homework || platform.0.is_empty() {
                        platform.add(name);
                    }
                }
                "QQ" | "WECHAT" => {
                    if homework || e.channel == "QQ" && groups.0.is_empty() {
                        if let Some(name) = roster
                            .and_then(|r| r.course_for_group(&e.origin))
                            .or_else(|| e.extra.get("course").map(String::as_str))
                        {
                            groups.add(course(name));
                        }
                    }
                }
                _ => continue,
            }
            if homework {
                fields.collect(&e.body);
            }
        }
        if let Some(name) = item.extra.get("course") {
            groups.add(course(name));
        }
        facts.course = if !platform.0.is_empty() {
            platform.one()
        } else if !fields.declared.0.is_empty() {
            fields.declared.one()
        } else {
            groups.one()
        };
        if homework {
            facts.chapter = fields.chapters.one();
            let supplied = fields.titles.one();
            if metadata(&facts.title) && !supplied.is_empty() {
                facts.title = supplied;
            }
        }
        facts
    }
}

pub(crate) fn slots() -> &'static regex::Regex {
    pattern!(r"\{(course|title|source|date|kind|chapter|content)\}")
}

pub fn title_description(template: &str) -> String {
    template
        .replace("{course}", "学科")
        .replace("{chapter}", "章次")
        .replace("{content}", "内容")
        .replace("{title}", "原始标题")
        .replace("{source}", "来源")
        .replace("{date}", "日期")
        .replace("{kind}", "类别")
}

/// A missing mandatory slot leaves the previous display title intact.
pub fn format_title(item: &Facts, template: &str) -> Option<String> {
    if item.kind == "HOMEWORK" && template.contains("{course}") && metadata(&item.title) {
        return None;
    }
    let mut title = item.title.as_str();
    if template.contains("{course}") && !item.course.is_empty() {
        if let Some(uncoupled) = title.strip_prefix(&item.course) {
            let stripped = uncoupled
                .trim_start_matches(|c: char| c.is_whitespace() || ":：·-".contains(c))
                .trim();
            if !stripped.is_empty() {
                title = stripped;
            }
        }
    }
    let mut chapter = "";
    let mut content = title.to_owned();
    let mut template = template.to_owned();
    if template.contains("{chapter}") || template.contains("{content}") {
        let mut matches = chapter_match().find_iter(title);
        if let Some(hit) = matches.next() {
            if matches.next().is_none() {
                let rest = format!("{}{}", &title[..hit.start()], &title[hit.end()..]);
                let rest =
                    rest.trim_matches(|c: char| c.is_whitespace() || ":：·/\\()（）-".contains(c));
                if !rest.is_empty() {
                    chapter = hit.as_str();
                    content = rest.into();
                }
            }
        } else {
            chapter = &item.chapter;
        }
        if chapter.is_empty() {
            template = template
                .replace("{chapter}\\", "")
                .replace("{chapter}/", "");
        }
    }
    let mut result = String::new();
    let mut copied = 0;
    for slot in slots().find_iter(&template) {
        result.push_str(&template[copied..slot.start()]);
        let value = match slot.as_str() {
            "{course}" => item.course.clone(),
            "{source}" => ordered(&item.sources, ITEM_SOURCES)
                .into_iter()
                .map(source_label)
                .collect::<Vec<_>>()
                .join("、"),
            "{date}" => item.date?.to_string(),
            "{kind}" => kind_label(&item.kind).to_string(),
            "{chapter}" => chapter.to_owned(),
            "{content}" => content.clone(),
            _ => title.to_owned(),
        };
        if value.trim().is_empty() {
            return None;
        }
        result.push_str(&value);
        copied = slot.end();
    }
    result.push_str(&template[copied..]);
    Some(result.trim().to_string())
}

pub fn display_on(inbox: &Inbox, item: &Item, date: Option<NaiveDate>) -> Display {
    let defaults = Rule::from_inbox(inbox);
    ItemRules::from_inbox(inbox).display_on_with_default(item, date, defaults.reminder_hours * 60)
}
pub fn display(inbox: &Inbox, item: &Item) -> Display {
    display_on(inbox, item, item_date(item))
}
pub fn formatted_title(inbox: &Inbox, item: &Item) -> String {
    ItemRules::from_inbox(inbox).display(item).title
}
pub fn reminder_leads(inbox: &Inbox, item: &Item) -> Vec<i32> {
    display(inbox, item).reminders
}
pub fn reminder_leads_on(inbox: &Inbox, item: &Item, date: Option<NaiveDate>) -> Vec<i32> {
    display_on(inbox, item, date).reminders
}
