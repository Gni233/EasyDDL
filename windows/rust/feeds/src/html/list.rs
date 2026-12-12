use super::{collapse, content, own_text, text, visible, Document, Scope, UCAS_NOTICES};
use crate::{
    history::{same_list, Next},
    key,
    reader::Entry,
    shorten,
    time::Zone,
};
use chrono::{DateTime, Datelike, Days, Months, NaiveDate, NaiveTime};
use easyddl_domain::{Evidence, Fields, Input};
use easyddl_ingest::{link_key, schedule_title};
use easyddl_rules::normalize;
use ego_tree::NodeId;
use scraper::ElementRef;
use std::collections::{BTreeSet, HashMap, HashSet};
use url::Url;

const DATE_MARKERS: &str =
    "time,[itemprop=datePublished],[data-published],.date,.pub-date,.publish-date,.pubDate";
const MAX_LINKS: usize = 1500;
const MAX_ROWS: usize = 40;

struct Link<'a> {
    anchor: ElementRef<'a>,
    address: Url,
    key: String,
    title: String,
}
struct Row<'a> {
    link: &'a Link<'a>,
    published: i64,
    summary: String,
}
struct Group<'a, T> {
    parent: ElementRef<'a>,
    tag: String,
    rows: Vec<T>,
}
type GroupKey = (NodeId, String);

#[derive(Default)]
pub(crate) struct Listing {
    pub entries: Vec<Entry>,
    pub shape: String,
    pub schedules: Vec<Entry>,
}

pub(crate) fn requested_schedule(title: &str) -> bool {
    re!(r"会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试")
        .is_match(title)
}

fn heading(anchor: ElementRef<'_>) -> String {
    if let Some(value) = anchor
        .select(css!("[itemprop=headline],.title,h2,h3,h4"))
        .find(|el| visible(*el, Scope::Public))
        .map(text)
    {
        if !value.is_empty() {
            return shorten(&value, 300);
        }
    }
    let cleaned = collapse(&content(anchor, Scope::Public, |el| {
        css!(DATE_MARKERS).matches(&el) || css!(".summary,.excerpt,.description").matches(&el)
    }));
    let title = if cleaned.is_empty() {
        anchor.attr("title").unwrap_or_default().trim()
    } else {
        &cleaned
    };
    shorten(title, 300)
}

fn number(c: &regex::Captures<'_>, n: usize) -> Option<u32> {
    c.get(n)?.as_str().parse().ok()
}

fn date(value: &str, today: NaiveDate, short: bool) -> Option<i64> {
    if value.encode_utf16().count() > 56 {
        return None;
    }
    let value = re!(r"^发布(?:时间|日期)\s*[:：]?\s*").replace(value.trim(), "");
    let latest = today.checked_add_days(Days::new(2))?;
    let plausible = |day: NaiveDate| day.year() >= 1900 && day <= latest;
    if let Ok(at) = DateTime::parse_from_rfc3339(&value) {
        let millis = at.timestamp_millis();
        return plausible(Zone::System.day(millis)?).then_some(millis);
    }
    if let Some(c)=re!(r"^([0-9]{4})[-./年]([0-9]{1,2})[-./月]([0-9]{1,2})日?(?:[T ]([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?)?$").captures(&value) {
        let day=NaiveDate::from_ymd_opt(number(&c,1)? as i32,number(&c,2)?,number(&c,3)?)?;
        if !plausible(day){return None}
        return Zone::System.millis(day.and_hms_opt(number(&c,4).unwrap_or_default(),number(&c,5).unwrap_or_default(),number(&c,6).unwrap_or_default())?)
    }
    if !short {
        return None;
    }
    let c = re!(r"^([0-9]{1,2})[-./月]([0-9]{1,2})日?$").captures(&value)?;
    let tomorrow = today.succ_opt()?;
    let mut day = NaiveDate::from_ymd_opt(tomorrow.year(), number(&c, 1)?, number(&c, 2)?)?;
    if day > tomorrow {
        day = day.checked_sub_months(Months::new(12))?
    }
    if day < today.checked_sub_months(Months::new(4))? {
        return None;
    }
    Zone::System.millis(day.and_hms_opt(0, 0, 0)?)
}

fn publication(row: ElementRef<'_>, today: NaiveDate, scope: Scope) -> Option<i64> {
    for el in std::iter::once(row)
        .filter(|node| css!(DATE_MARKERS).matches(node))
        .chain(row.select(css!(DATE_MARKERS)))
        .filter(|el| visible(*el, scope))
    {
        let label = el
            .attr("datetime")
            .or_else(|| el.attr("data-published"))
            .or_else(|| el.attr("content"))
            .map(str::to_owned)
            .unwrap_or_else(|| text(el));
        if let Some(stamp) = date(&label, today, true) {
            return Some(stamp);
        }
        let year = el.select(css!(".year,.year-month")).next().map(text);
        let day = el.select(css!(".day")).next().map(text);
        if let (Some(yr), Some(day)) = (year, day) {
            if let Some(c) = re!(r"^([0-9]{4})[-./年]([0-9]{1,2})月?$").captures(&yr) {
                if re!(r"^[0-9]{1,2}$").is_match(&day) {
                    if let Some(stamp) = date(&format!("{}-{}-{}", &c[1], &c[2], day), today, false)
                    {
                        return Some(stamp);
                    }
                }
            }
        }
    }
    let mut found = None;
    for el in row
        .select(css!("span,small,td,p,div"))
        .filter(|el| el.child_elements().next().is_none() && visible(*el, scope))
    {
        if let Some(value) = date(&own_text(el), today, false) {
            if found.is_some_and(|old| old != value) {
                return None;
            }
            found = Some(value)
        }
    }
    found
}

fn advertised_day(row: ElementRef<'_>, scope: Scope) -> Option<NaiveDate> {
    let mut found = None;
    for el in row
        .select(css!("time,.date,[class$='-date'],[class^='date-']"))
        .filter(|el| visible(*el, scope))
    {
        let value = if let Some(v) = el.attr("datetime") {
            v.to_owned()
        } else if el.child_elements().count() == 2 && own_text(el).is_empty() {
            el.child_elements().map(text).collect::<Vec<_>>().join(" ")
        } else {
            text(el)
        };
        let Some(c) = re!(r"^([0-9]{4})[-./年]([0-9]{1,2})(?:[-./月]\s*|\s+)([0-9]{1,2})日?$")
            .captures(value.trim())
        else {
            continue;
        };
        let day = NaiveDate::from_ymd_opt(number(&c, 1)? as i32, number(&c, 2)?, number(&c, 3)?)?;
        if found.is_some_and(|old| old != day) {
            return None;
        }
        found = Some(day)
    }
    found
}
fn advertised_clock(row: ElementRef<'_>, scope: Scope) -> Option<(NaiveTime, NaiveTime, String)> {
    let mut found = None;
    for el in row
        .select(css!("span,td,p,div"))
        .filter(|el| el.child_elements().next().is_none() && visible(*el, scope))
    {
        let value = normalize(&own_text(el));
        if value.chars().count() > 160 || re!(r"报名|截止|签到|暂定|待定").is_match(&value)
        {
            continue;
        }
        let Some(c) =
            re!(r"^([0-9]{1,2}):([0-9]{2})\s*[-–—~至到]\s*([0-9]{1,2}):([0-9]{2})(?:$|[^\d:])")
                .captures(&value)
        else {
            continue;
        };
        let start = NaiveTime::from_hms_opt(number(&c, 1)?, number(&c, 2)?, 0)?;
        let end = NaiveTime::from_hms_opt(number(&c, 3)?, number(&c, 4)?, 0)?;
        if end <= start
            || found
                .as_ref()
                .is_some_and(|(a, b, _)| *a != start || *b != end)
        {
            return None;
        }
        found = Some((start, end, value))
    }
    found
}

fn shape<T>(group: &Group<'_, T>) -> String {
    let mut identity = group.tag.clone();
    for parent in std::iter::once(group.parent)
        .chain(group.parent.ancestors().filter_map(ElementRef::wrap))
        .take(3)
    {
        let mut classes = parent.value().classes().collect::<Vec<_>>();
        classes.sort_unstable();
        identity.push_str(&format!(
            "/{}#{}.{}",
            parent.value().name(),
            parent.attr("id").unwrap_or(""),
            classes.join(".")
        ))
    }
    key(&identity)
}

fn rows<'a>(
    anchor: ElementRef<'a>,
    container: ElementRef<'a>,
) -> impl Iterator<Item = ElementRef<'a>> {
    std::iter::once(anchor)
        .chain(anchor.ancestors().filter_map(ElementRef::wrap))
        .take(6)
        .take_while(move |el| *el != container)
}
fn group<'a, 'b, T>(
    groups: &'b mut Vec<Group<'a, T>>,
    indexes: &mut HashMap<GroupKey, usize>,
    row: ElementRef<'a>,
) -> Option<&'b mut Vec<T>> {
    let parent = row.parent().and_then(ElementRef::wrap)?;
    let tag = row.value().name().to_owned();
    let index = indexes
        .entry((parent.id(), tag.clone()))
        .or_insert_with(|| {
            groups.push(Group {
                parent,
                tag,
                rows: Vec::new(),
            });
            groups.len() - 1
        });
    Some(&mut groups[*index].rows)
}

struct Context<'a> {
    source: &'a str,
    origin: &'a str,
    scope: Scope,
    container: ElementRef<'a>,
    unique: HashMap<NodeId, String>,
    today: NaiveDate,
    now: i64,
}

impl Context<'_> {
    fn preview(&self, link: &Link<'_>, body: String, at: i64, raw_key: String) -> Entry {
        let mut extra = Fields::new();
        extra.insert("webAddress".into(), self.source.into());
        extra.insert(
            "reference".into(),
            key(&format!("announcement:{}", link.key)),
        );
        extra.insert("publisher".into(), String::new());
        extra.insert("dated".into(), "false".into());
        let evidence = Evidence {
            channel: "WEB".into(),
            origin: self.origin.into(),
            body,
            time: at,
            key: raw_key,
            link: link.address.to_string(),
            ..Evidence::default()
        };
        Entry {
            input: Input {
                evidence,
                extra,
                ..Input::default()
            },
            article: Some(link.address.clone()),
        }
    }

    fn schedules(&self, links: &[Link<'_>]) -> Vec<Entry> {
        let mut groups = Vec::new();
        let mut indexes = HashMap::new();
        let Some(last) = self.today.checked_add_months(Months::new(4)) else {
            return Vec::new();
        };
        for link in links {
            if !requested_schedule(&link.title) || schedule_title(&link.title).is_none()
                || re!(r"原定|改期|调整|推迟|提前|延期|取消|报名|截止|截至|签到|请问|是否|能否|要不要|可以吗|有空吗|暂定|待定|建议|如果|可能|[?？]").is_match(&link.title){continue}
            for row in rows(link.anchor, self.container)
                .take_while(|r| self.unique.get(&r.id()) == Some(&link.key))
            {
                let Some(day) =
                    advertised_day(row, self.scope).filter(|v| *v >= self.today && *v <= last)
                else {
                    continue;
                };
                let Some((start, end, original)) = advertised_clock(row, self.scope) else {
                    continue;
                };
                let Some(due) = Zone::System.millis(day.and_time(start)) else {
                    continue;
                };
                let timing = format!(
                    "开始时间 {day} {} 至 {}\n{original}",
                    start.format("%H:%M"),
                    end.format("%H:%M")
                );
                let body = format!("{}\n{}\n{timing}", link.title, link.address);
                let raw_key = format!("schedule-list:{}\n{}", link.key, key(&body));
                let mut entry = self.preview(link, body, self.now, raw_key);
                entry.input.evidence.origin.push_str(" · 列表日程");
                entry.input.kind = "SCHEDULE".into();
                entry.input.status = "OPEN".into();
                entry.input.title = link.title.clone();
                entry.input.due = Some(due);
                entry.input.extra.insert("article".into(), "true".into());
                entry
                    .input
                    .extra
                    .insert("headline".into(), link.title.clone());
                if let Some(values) = group(&mut groups, &mut indexes, row) {
                    values.push(entry)
                }
                break;
            }
        }
        let mut found = Vec::<Entry>::new();
        let mut seen = HashMap::<String, usize>::new();
        let mut conflicts = HashSet::new();
        for group in groups {
            if group
                .rows
                .iter()
                .filter_map(Entry::page_key)
                .collect::<HashSet<_>>()
                .len()
                < 2
            {
                continue;
            }
            for entry in group.rows {
                let Some(page) = entry.page_key() else {
                    continue;
                };
                if let Some(&index) = seen.get(&page) {
                    if found[index].raw_key() != entry.raw_key() {
                        conflicts.insert(index);
                    }
                } else {
                    seen.insert(page, found.len());
                    found.push(entry)
                }
            }
        }
        let mut kept = found
            .into_iter()
            .enumerate()
            .filter(|(i, e)| !conflicts.contains(i) && e.input.due.is_some_and(|d| d >= self.now))
            .map(|(_, v)| v)
            .collect::<Vec<_>>();
        kept.sort_by_key(|v| v.input.due);
        kept.truncate(MAX_ROWS);
        kept
    }
}

pub(crate) fn read(
    doc: &Document,
    source: &str,
    first: &Url,
    expected: Option<&str>,
    now: i64,
    identity: Option<&Url>,
    schedules: bool,
) -> Listing {
    let scope = if first.as_str() == UCAS_NOTICES {
        Scope::Ucas
    } else {
        Scope::Body
    };
    let container = doc
        .html
        .select(css!("main,[role=main]"))
        .find(|el| visible(*el, scope))
        .or_else(|| doc.html.select(css!("body")).next());
    let (Some(container), Some(today)) = (container, Zone::System.day(now)) else {
        return Listing::default();
    };
    let title = shorten(doc.title.trim(), 180);
    let origin = if title.is_empty() {
        doc.page.host_str().unwrap_or_default()
    } else {
        &title
    };
    let mut ctx = Context {
        source,
        origin,
        scope,
        container,
        unique: HashMap::new(),
        today,
        now,
    };
    let mut links = Vec::new();
    let current = link_key(doc.page.as_str());
    for anchor in container
        .select(css!("a[href]"))
        .filter(|a| visible(*a, scope))
        .take(MAX_LINKS)
    {
        let Some(address) = doc.href(anchor) else {
            continue;
        };
        let Some(key) = link_key(address.as_str()) else {
            continue;
        };
        if current.as_ref() == Some(&key) {
            continue;
        }
        let title = heading(anchor);
        if title.encode_utf16().count()<3 || !title.chars().any(char::is_alphabetic)
            || re!(r"(?i)^(?:首页|上一页|下一页|末页|更多|查看详情|查看|详情|阅读全文|read more|details|more|next|previous|page \d+)(?:[\s›»>…·.]+)?$").is_match(&title){continue}
        for row in rows(anchor, container) {
            let prior = ctx.unique.entry(row.id()).or_insert_with(|| key.clone());
            if prior != &key {
                prior.clear()
            }
        }
        links.push(Link {
            anchor,
            address,
            key,
            title,
        });
    }
    let advertised = if schedules {
        ctx.schedules(&links)
    } else {
        Vec::new()
    };
    let mut groups: Vec<Group<'_, Row<'_>>> = Vec::new();
    let mut indexes = HashMap::new();
    for link in &links {
        let mut published = None;
        for row in rows(link.anchor, container)
            .take_while(|row| ctx.unique.get(&row.id()) == Some(&link.key))
        {
            if published.is_none() {
                published = publication(row, today, scope);
            }
            let Some(at) = published else { continue };
            let Some(rows) = group(&mut groups, &mut indexes, row) else {
                continue;
            };
            if rows.iter().any(|old| old.link.key == link.key) {
                continue;
            }
            let summary = row
                .select(css!(
                    "[itemprop=description],.description,.summary,.excerpt"
                ))
                .find(|v| visible(*v, scope))
                .map(|el| shorten(&text(el), 800))
                .filter(|s| s != &link.title)
                .unwrap_or_default();
            rows.push(Row {
                link,
                published: at,
                summary,
            })
        }
    }
    let mut result = Listing {
        entries: Vec::new(),
        shape: String::new(),
        schedules: advertised,
    };
    let mut best = Vec::new();
    for group in groups {
        if group.rows.len() <= best.len() {
            continue;
        }
        let candidate = shape(&group);
        if expected.is_some_and(|s| s != candidate) {
            continue;
        }
        result.shape = candidate;
        best = group.rows
    }
    if best.len() < if expected.is_none() { 2 } else { 1 } {
        return result;
    }
    best.sort_by_key(|row| std::cmp::Reverse(row.published));
    let list_url = identity.unwrap_or(first);
    let list =
        link_key(list_url.as_str()).unwrap_or_else(|| list_url.origin().ascii_serialization());
    for row in best.into_iter().take(MAX_ROWS) {
        let link = row.link;
        let mut body = format!("{}\n{}", link.title, link.address);
        if !row.summary.is_empty() {
            body.push('\n');
            body.push_str(&row.summary);
        }
        let fingerprint = format!(
            "announcement:{list}\n{}\n{}\n{}\n{}",
            link.key, row.published, link.title, row.summary
        );
        result
            .entries
            .push(ctx.preview(link, body, row.published, fingerprint))
    }
    result
}

pub(crate) fn next(doc: &Document, first: &Url) -> Next {
    let mut declared = BTreeSet::new();
    let mut labelled = BTreeSet::new();
    let mut unavailable = false;
    for el in doc
        .html
        .select(css!("link[rel],a,button"))
        .filter(|el| visible(*el, Scope::Public))
    {
        let rel = el
            .attr("rel")
            .is_some_and(|s| s.split_whitespace().any(|v| v.eq_ignore_ascii_case("next")));
        let next = re!(r"(?i)^(?:下一[页頁]|下页|next(?: page)?)[\s»›>→]*$");
        if !rel
            && !next.is_match(&text(el))
            && !next.is_match(el.attr("title").unwrap_or_default().trim())
            && !next.is_match(el.attr("aria-label").unwrap_or_default().trim())
        {
            continue;
        }
        if std::iter::once(el)
            .chain(el.ancestors().filter_map(ElementRef::wrap))
            .any(|v| css!("[disabled],[aria-disabled=true],.disabled").matches(&v))
        {
            continue;
        }
        let Some(url) = doc.href(el).filter(|url| {
            same_list(first, url) && link_key(url.as_str()) != link_key(doc.page.as_str())
        }) else {
            unavailable = true;
            continue;
        };
        if rel {
            declared.insert(url);
        } else {
            labelled.insert(url);
        }
    }
    let choices = if declared.is_empty() {
        labelled
    } else {
        declared
    };
    if choices.len() == 1 {
        Next {
            url: choices.into_iter().next(),
            uncertain: false,
        }
    } else {
        Next {
            url: None,
            uncertain: unavailable || choices.len() > 1,
        }
    }
}
