use super::{content, deadline, text, visible, Document, Scope};
use crate::{key, net::link, reader::Entry, selection::Selection, shorten};
use chrono::DateTime;
use easyddl_domain::{Evidence, Input};
use easyddl_ingest::{
    assignment_links, candidate, link_key, schedule_start, signup_key, signup_links, Candidate,
};
use easyddl_rules::{normalize, Exclusion};
use scraper::ElementRef;
use std::collections::BTreeMap;
use url::Url;

const BODY: &str =
    "[itemprop=articleBody],#vsb_content .v_news_content,[id^=vsb_content_] .v_news_content";
const HEADINGS: &str = "h1,h2,h3,h4,[itemprop=headline],.news_title";

#[derive(Default)]
pub(crate) struct Details {
    pub entries: Vec<Entry>,
    pub replaces: bool,
}

struct Article<'a> {
    heading: &'a str,
    address: &'a Url,
    element: ElementRef<'a>,
    original: String,
    revision: Option<i64>,
}

fn title_key(raw: &str) -> String {
    normalize(raw)
        .chars()
        .filter(|c| c.is_alphanumeric())
        .collect()
}
fn matches(expected: &str, raw: &str) -> bool {
    let actual = title_key(raw);
    expected == actual || expected.encode_utf16().count() >= 12 && actual.starts_with(expected)
}

fn find_body<'a>(doc: &'a Document, expected: &str) -> Option<ElementRef<'a>> {
    if expected.encode_utf16().count() < 4 {
        return None;
    }
    for heading in doc
        .html
        .select(css!(HEADINGS))
        .filter(|v| visible(*v, Scope::Article))
        .take(300)
    {
        if !matches(expected, &text(heading)) {
            continue;
        }
        for block in heading
            .ancestors()
            .filter_map(ElementRef::wrap)
            .take_while(|v| v.value().name() != "body")
            .take(3)
        {
            if let Some(semantic) = block
                .select(css!(BODY))
                .find(|v| visible(*v, Scope::Article))
            {
                if text(semantic).encode_utf16().count() >= 30 {
                    return Some(semantic);
                }
            }
            let paragraphs = block
                .select(css!("p,li,tr"))
                .filter(|v| visible(*v, Scope::Article))
                .take(2)
                .count();
            if paragraphs >= 2
                || css!("article,main,[role=main]").matches(&block)
                    && text(block).encode_utf16().count() >= 36
            {
                return Some(block);
            }
        }
    }
    if matches(expected, &doc.title) {
        let mut elements=doc.html.select(css!("[itemprop=articleBody],#vsb_content .v_news_content,[id^=vsb_content_] .v_news_content,article"))
            .filter(|v|visible(*v,Scope::Article));
        let one = elements.next()?;
        if elements.next().is_none() {
            return Some(one);
        }
    }
    None
}

fn paragraphs(element: ElementRef<'_>, heading: &str) -> String {
    let raw = content(element, Scope::Article, |el| {
        css!("h1,h2,[itemprop=headline]").matches(&el)
    });
    let mut lines = Vec::new();
    let mut room = 8500usize;
    for part in raw.split(['\n', '\r']) {
        let clean = part.replace('\u{a0}', " ");
        let line = re!(r"[\t ]+").replace_all(clean.trim(), " ");
        if line.is_empty() || line == heading {
            continue;
        }
        if room <= 1 {
            break;
        }
        let length = line.encode_utf16().count();
        if length > room {
            lines.push(shorten(&line, room));
            break;
        }
        room = room.saturating_sub(length + 1);
        lines.push(line.into_owned());
    }
    lines.join("\n")
}

fn revision(doc: &Document, element: ElementRef<'_>, published: i64, now: i64) -> Option<i64> {
    let meta = doc
        .html
        .select(css!("head meta[property='article:modified_time'][content]"))
        .filter_map(|v| v.attr("content"));
    let article = std::iter::once(element)
        .chain(element.ancestors().filter_map(ElementRef::wrap))
        .find(|v| v.value().name() == "article")
        .unwrap_or(element);
    let fields = article
        .select(css!(
            "[itemprop=dateModified][datetime],[itemprop=dateModified][content]"
        ))
        .filter(|v| visible(*v, Scope::Article))
        .filter_map(|v| v.attr("datetime").or_else(|| v.attr("content")));
    let mut result = None;
    for raw in meta.chain(fields) {
        let stamp = DateTime::parse_from_rfc3339(raw.trim())
            .ok()?
            .timestamp_millis();
        if stamp <= 0
            || stamp < published
            || stamp > now
            || result.is_some_and(|prior| prior != stamp)
        {
            return None;
        }
        result = Some(stamp);
    }
    result
}

impl<'a> Article<'a> {
    fn extract(doc: &'a Document, preview: &'a Entry, now: i64) -> Option<Self> {
        let heading = preview.heading();
        let address = preview.article.as_ref()?;
        if &doc.page != address {
            return None;
        }
        let element = find_body(doc, &title_key(heading))?;
        let original = paragraphs(element, heading);
        if original.encode_utf16().count() < 30 {
            return None;
        }
        let revision = revision(doc, element, preview.input.evidence.time, now);
        Some(Self {
            heading,
            address,
            element,
            original,
            revision,
        })
    }

    /// Anchor URLs can be offered as actions, but never fetched during article
    /// inspection. Ambiguous sign-up or meeting links fall back to the article.
    fn anchors(&self) -> impl Iterator<Item = (String, Url)> + '_ {
        self.element
            .select(css!("a[href]:not([download])"))
            .filter(|v| visible(*v, Scope::Article))
            .take(1500)
            .filter_map(|anchor| {
                Some((
                    normalize(&text(anchor)),
                    link(self.address, anchor.attr("href")?)?,
                ))
            })
    }
    fn signup(&self) -> Option<String> {
        let mut urls = BTreeMap::new();
        for raw in signup_links(&self.original) {
            if let Some(address) = link(self.address, &raw) {
                if let Some(key) = signup_key(address.as_str()) {
                    urls.insert(key, address.to_string());
                }
            }
        }
        let own = link_key(self.address.as_str());
        let marker = re!(
            r"^(?:请\s*)?(?:(?:点此|点击(?:此处|这里)?)\s*)?(?:在线|线上|本次|活动)?(?:报名|登记|注册)(?:入口|链接|表单|地址|网址|页面|表)?$"
        );
        for (label, address) in self.anchors().filter(|(label, _)| marker.is_match(label)) {
            let _ = label;
            if let Some(key) = signup_key(address.as_str()).filter(|key| Some(key) != own.as_ref())
            {
                urls.entry(key).or_insert_with(|| address.into());
            }
        }
        if urls.len() == 1 {
            urls.into_values().next()
        } else {
            None
        }
    }
    fn assignment(&self, preview: &Entry) -> Option<String> {
        let mut body = format!("{}\n{}", preview.input.evidence.body, self.original);
        for (_, url) in self.anchors() {
            if body.len() > 128 * 1024 {
                return None;
            }
            body.push('\n');
            body.push_str(url.as_str())
        }
        let links = assignment_links(&body);
        if links.len() == 1 {
            links.into_iter().next()
        } else {
            None
        }
    }

    fn schedule(&self, preview: &Entry) -> Option<Entry> {
        let publisher = self.address.origin().ascii_serialization();
        let from_list = preview.raw_key().starts_with("announcement:");
        let from_feed = preview.get("dated") == "true" && publisher == preview.get("publisher");
        if !from_list && !from_feed || preview.reference().is_empty() {
            return None;
        }
        let edition = self.revision.unwrap_or(preview.input.evidence.time);
        let cancelled=self.original.lines().any(|line|re!(r"^(?:本次|本场|此次)(?:会议|活动|沟通会|例会|周会|组会|讲座|研讨会|答辩)(?:已|现已|将|决定)?取消(?:举办|召开|举行)?[。!.]?$").is_match(&normalize(line)));
        let due = schedule_start(&self.original, edition);
        if due.is_none() && !cancelled {
            return None;
        }
        let marker = re!(
            r"^(?:请\s*)?(?:点击(?:此处|这里)?\s*)?(?:加入会议|进入会议|前往参会|(?:会议|参会)(?:入口|链接|地址))$"
        );
        let mut joins = BTreeMap::new();
        for (_, url) in self.anchors().filter(|(label, _)| marker.is_match(label)) {
            if let Some(key) = link_key(url.as_str()) {
                joins.entry(key).or_insert_with(|| url.to_string());
            }
        }
        let entry = if joins.len() == 1 {
            joins.into_values().next()
        } else {
            None
        };
        let join = entry.as_deref().unwrap_or(self.address.as_str());
        let line = if join == self.address.as_str() {
            String::new()
        } else {
            format!("会议入口 {join}\n")
        };
        let body = format!(
            "{}\n{}\n{line}{}",
            self.heading, self.address, self.original
        );
        let raw_key = format!(
            "schedule-article:{}\n{}\n{edition}",
            preview.reference(),
            key(&body)
        );
        let mut extra = preview.input.extra.clone();
        for (field, value) in [
            ("publisher", publisher.as_str()),
            ("dated", "true"),
            ("article", "true"),
            ("headline", self.heading),
        ] {
            extra.insert(field.into(), value.into());
        }
        let evidence = Evidence {
            origin: format!("{} · 日程正文", preview.input.evidence.origin),
            channel: "WEB".into(),
            body,
            link: join.to_string(),
            key: raw_key,
            time: edition,
            ..Evidence::default()
        };
        let input = Input {
            kind: "SCHEDULE".into(),
            title: self.heading.to_owned(),
            due,
            status: if cancelled { "CANCELLED" } else { "OPEN" }.into(),
            evidence,
            extra,
            ..Input::default()
        };
        Some(Entry {
            input,
            article: Some(self.address.clone()),
        })
    }

    fn ordinary(
        &self,
        preview: &Entry,
        base: &Candidate,
        scope: &Selection,
        followed: Option<i64>,
    ) -> Entry {
        let heading = self.heading;
        let address = self.address;
        let origin = &preview.input.evidence.origin;
        let original = &self.original;
        let evidence_body = format!("{heading}\n{address}\n{original}");
        let admission = scope
            .rule
            .admission("IMPORT", "OTHER", origin, &evidence_body, "");
        let accepted = scope.topics() && admission.included();
        let continued = followed.filter(|_| {
            scope.topics() && (accepted || admission.exclusion == Some(Exclusion::Topic))
        });
        let stronger = base.kind == "HOMEWORK"
            || matches!(base.kind.as_str(), "EVENT" | "SCHEDULE")
                && scope
                    .rule
                    .accepts("IMPORT", &base.kind, origin, &evidence_body, "");
        let topic = continued.is_some() || accepted && !stronger;
        let event = !topic && base.kind == "EVENT";
        let revision = self.revision.filter(|_| {
            (event || topic || base.kind == "REFERENCE") && !preview.reference().is_empty()
        });
        let edition = revision.unwrap_or(preview.input.evidence.time);
        let decision = deadline::read(
            original,
            base,
            edition,
            revision.is_some(),
            !preview.reference().is_empty(),
            topic,
            continued.is_some(),
        );
        let mut extra = preview.input.extra.clone();
        extra.insert("article".into(), "true".into());
        extra.insert("headline".into(), heading.into());
        extra.insert("dated".into(), decision.authoritative.to_string());
        extra.insert(
            "publisher".into(),
            if decision.authoritative {
                address.origin().ascii_serialization()
            } else {
                String::new()
            },
        );
        if let Some(day) = decision.day {
            extra.insert("deadlineDay".into(), day);
        }
        if let Some(clock) = decision.clock {
            extra.insert("retainedClock".into(), clock);
        }
        if let Some(id) = continued {
            extra.insert("continued".into(), id.to_string());
        }
        if !topic && base.is_change {
            extra.insert("isChange".into(), "true".into());
        }
        let mut additions = String::new();
        let mut version = original.clone();
        if event {
            if let Some(signup) = self.signup() {
                additions.push_str(&format!("报名入口 {signup}\n"));
                version.push('\n');
                version.push_str(&signup);
                extra.insert("signup".into(), signup);
            }
        }
        if !topic && base.kind == "HOMEWORK" {
            if let Some(assignment) = self.assignment(preview) {
                additions.push_str(&format!("作业入口 {assignment}\n"));
                version.push('\n');
                version.push_str(&assignment);
            }
        }
        let identity = if topic {
            link_key(address.as_str())
                .map(|key| format!("OTHER:link:{key}"))
                .unwrap_or_default()
        } else {
            base.key.clone()
        };
        let body = if additions.is_empty() {
            evidence_body
        } else {
            format!("{heading}\n{address}\n{additions}{original}")
        };
        let mut raw_key = format!("article:{}\n{}", preview.raw_key(), key(&version));
        if decision.revised {
            raw_key.push_str(&format!("\nrevision:{edition}"));
        }
        let evidence = Evidence {
            channel: "WEB".into(),
            origin: format!("{origin} · 公告正文"),
            body,
            time: edition,
            link: address.to_string(),
            key: raw_key,
            ..Evidence::default()
        };
        let input = Input {
            kind: if topic {
                "OTHER".into()
            } else {
                base.kind.clone()
            },
            title: base.title.clone(),
            identity,
            status: decision.status.into(),
            due: decision.due,
            evidence,
            extra,
            ..Input::default()
        };
        Entry {
            input,
            article: None,
        }
    }
}

pub(crate) fn inspect(
    doc: &Document,
    preview: &Entry,
    mut base: Candidate,
    scope: &Selection,
    followed: Option<i64>,
    check_schedule: bool,
    now: i64,
) -> Details {
    let Some(article) = Article::extract(doc, preview, now) else {
        return Details::default();
    };
    let mut result = Details::default();
    if check_schedule && scope.schedules() {
        if let Some(schedule) = article.schedule(preview) {
            result.replaces = base.kind == "SCHEDULE"
                || base.kind == "REFERENCE"
                    && !re!(r"资料|文档|讲义|纪要|下载|附件|指南|手册")
                        .is_match(&preview.input.evidence.body);
            result.entries.push(schedule)
        }
    }
    if check_schedule
        && scope.has("EVENT")
        && base.kind != "EVENT"
        && re!(r"报名|登记|注册").is_match(&article.original)
    {
        let mut detail = preview.input.clone();
        detail.evidence.body = format!("{}\n{}", article.heading, article.original);
        if let Some(event) = candidate(&detail).filter(|c| c.kind == "EVENT") {
            base = event
        }
    }
    if followed.is_some()
        || (base.kind != "REFERENCE" || !result.replaces) && scope.supports_detail(&base.kind)
    {
        let ordinary = article.ordinary(preview, &base, scope, followed);
        if scope.checks_detail(&base.kind) || ordinary.input.kind == "OTHER" {
            result.entries.push(ordinary)
        }
    }
    result
}
