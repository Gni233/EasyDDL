//! Address identity is sufficient for a direct reference. Broader comparisons
//! use timestamped evidence, never a fuzzy URL or a shared homepage.
use super::state::{Feed, State};
use crate::capture::Prepared;
use crate::classify::{item_title, opening, schedule_start, schedule_title, signup_question};
use crate::patterns;
use crate::util::*;
use easyddl_domain::{Evidence, Item};
use std::collections::BTreeSet;
use unicode_normalization::UnicodeNormalization;

pub(crate) const COPY_WINDOW: u64 = 3 * 86_400_000;
pub(crate) const SIGNUP_WINDOW: u64 = 30 * 86_400_000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct CopyProof {
    pub key: String,
    pub time: i64,
    pub page: Option<String>,
    source: String,
    relative: bool,
    due: Option<i64>,
}
impl CopyProof {
    fn new(e: &Evidence, due: Option<i64>, verified: bool) -> Option<Self> {
        if e.approximate || e.time <= 0 || e.body.encode_utf16().count() > 11000 {
            return None;
        }
        let page = if e.channel == "WEB" {
            if !verified {
                return None;
            }
            Some(link_key(&e.link)?)
        } else {
            if !e.link.is_empty() || e.channel == "CHAOXING" {
                return None;
            }
            None
        };
        let mut lines = vec![];
        let mut removed = false;
        for line in e.body.lines().map(str::trim).filter(|s| !s.is_empty()) {
            if re!(r"(?i)[a-z][a-z0-9+.-]*://|\bwww\.").is_match(line) {
                if page.is_none() || removed || link_key(line) != page {
                    return None;
                }
                removed = true;
                continue;
            }
            let normalized = line.nfkc().collect::<String>();
            lines.push(normalized.split_whitespace().collect::<Vec<_>>().join(" "));
        }
        if page.is_some() && !removed || lines.len() < 2 || compact(&lines[0]).chars().count() < 8 {
            return None;
        }
        let content = lines[1..].join(" ");
        if compact(&content).chars().count() < 45 {
            return None;
        }
        let text = format!("{}\n{content}", lines[0]);
        if text.ends_with('…')
            || text.ends_with("...")
            || text.contains('?')
            || signup_question(&text)
            || patterns::question(&text)
        {
            return None;
        }
        let relative=re!(r"今天|今晚|今早|今日|当日|明天|明晚|明日|翌日|后天|昨天|昨日|[本上下这]周|(?:周|星期)[一二三四五六日天]|(?:[0-9一二三四五六七八九十]+|几)[天日周](?:前|后|内)").is_match(&text);
        Some(Self {
            key: digest(&text),
            time: e.time,
            page,
            source: e.channel.clone(),
            relative,
            due,
        })
    }
    pub(super) fn incoming(entry: &Prepared, feed: &Feed) -> Option<Self> {
        let c = &entry.candidate;
        if entry.input.sample || c.is_change || !matches!(c.kind.as_str(), "REFERENCE" | "OTHER") {
            return None;
        }
        let verified = feed.web
            && !feed.reference.is_empty()
            && (feed.topic
                || c.kind == "REFERENCE"
                    && feed.dated
                    && !feed.publisher.is_empty()
                    && origin(&c.link) == feed.publisher);
        Self::new(&entry.evidence, c.due, verified)
    }
    pub(crate) fn originals(item: &Item) -> Vec<Self> {
        let state = State::of(item);
        item.evidence
            .iter()
            .filter_map(|e| {
                let verified = !state.reference.is_empty()
                    && (e.origin.ends_with(ARTICLE_SUFFIX)
                        || !state.publisher.is_empty() && state.publisher == origin(&e.link));
                Self::new(e, item.due, verified)
            })
            .collect()
    }
    pub(crate) fn near(&self, other: &Self) -> bool {
        self.key == other.key
            && self.time.abs_diff(other.time) <= COPY_WINDOW
            && (!self.relative || day(self.time) == day(other.time))
    }
    fn latest(item: &Item) -> Option<Self> {
        let state = State::of(item);
        let page = link_key(&item.link)?;
        let mut latest = 0;
        let mut current = None;
        let mut conflict = false;
        for e in &item.evidence {
            if e.approximate
                || e.time < latest
                || e.channel != "WEB"
                || link_key(&e.link).as_deref() != Some(&page)
                || state.reference.is_empty()
                || !(e.origin.ends_with(ARTICLE_SUFFIX)
                    || !state.publisher.is_empty() && state.publisher == origin(&e.link))
            {
                continue;
            }
            let next = Self::new(e, item.due, true);
            if e.time > latest {
                current = next;
                latest = e.time;
                conflict = false;
            } else if current != next {
                conflict = true;
            }
        }
        current.filter(|_| !conflict)
    }
    fn accepts(&self, item: &Item) -> bool {
        let state = State::of(item);
        !item.attention
            && state.status == "OPEN"
            && (self.due.is_none() || item.due.is_none() || self.due == item.due)
            && (self.page.is_none()
                || item.link.is_empty()
                    && state.reference.is_empty()
                    && (item.due.is_none() || self.due.is_some()))
    }
    pub(crate) fn matches(&self, item: &Item) -> bool {
        if !self.accepts(item) {
            return false;
        }
        if !item.link.is_empty() {
            return Self::latest(item).is_some_and(|c| self.near(&c));
        }
        Self::originals(item)
            .iter()
            .any(|e| e.source != self.source && self.near(e))
    }
    pub(super) fn confirmed(&self, item: &Item, feed: &Feed) -> bool {
        let state = State::of(item);
        self.page.is_some()
            && !item.attention
            && state.status == "OPEN"
            && state.same(feed)
            && self.due == item.due
            && Self::latest(item).as_ref() == Some(self)
    }
    pub(super) fn candidates(
        &self,
        items: &[Item],
        entry: &Prepared,
        refresh: Option<usize>,
    ) -> Vec<usize> {
        let mut count = 0;
        let mut result = vec![];
        for (i, item) in items.iter().enumerate() {
            if item.sample
                || item.kind != entry.candidate.kind
                || item.title != entry.candidate.title
                || Some(i) == refresh
                || !item
                    .evidence
                    .iter()
                    .any(|e| e.time.abs_diff(self.time) <= COPY_WINDOW)
            {
                continue;
            }
            count += 1;
            if count > 120 {
                return vec![];
            }
            if self.page.is_some()
                && self.page != link_key(&item.link)
                && Self::latest(item).is_some_and(|p| self.near(&p))
            {
                return vec![];
            }
            let matches = if refresh.is_some() {
                let mut originals = item.evidence.iter().filter(|e| !e.approximate).peekable();
                self.page.is_some()
                    && self.accepts(item)
                    && originals.peek().is_some()
                    && originals.all(|e| {
                        e.channel != "WEB"
                            && Self::new(e, item.due, false).is_some_and(|p| self.near(&p))
                    })
            } else {
                self.matches(item)
            };
            if matches {
                result.push(i);
            }
        }
        if refresh.is_none() && result.len() != 1 {
            return vec![];
        }
        result
    }
}

pub(crate) fn schedule_key(
    title: &str,
    link: &str,
    due: Option<i64>,
) -> Option<(String, String, i64)> {
    Some((schedule_title(title)?, link_key(link)?, due?))
}

fn publication(body: &str, link: &str, confirmed: bool) -> Option<(String, String)> {
    let mut lines = body.lines().filter(|line| !line.is_empty());
    let heading = normalize(lines.next()?);
    let page = if confirmed { lines.next()? } else { link };
    Some((link_key(page)?, heading))
}

pub(super) fn schedule_peer(items: &[Item], entry: &Prepared, feed: &Feed) -> Option<usize> {
    let c = &entry.candidate;
    let key = schedule_key(&c.title, &c.link, c.due);
    let page = if feed.web && feed.slot.is_none() {
        publication(&entry.evidence.body, &c.link, feed.schedule_publication)
    } else {
        None
    };
    if key.is_none() && page.is_none() {
        return None;
    }
    let mut found = None;
    for (i, item) in items.iter().enumerate() {
        if item.sample || item.kind != "SCHEDULE" {
            continue;
        }
        let exact = key.is_some() && key == schedule_key(&item.title, &item.link, item.due);
        let previous = item.evidence.iter().any(|e| {
            if e.approximate {
                return false;
            }
            if e.channel == "WEB" && page.is_some() {
                let confirmed = e.origin.ends_with(SCHEDULE_SUFFIX);
                if (confirmed || feed.schedule_publication)
                    && page == publication(&e.body, &e.link, confirmed)
                {
                    return true;
                }
            }
            if key.is_none() {
                return false;
            }
            let title = re!(r"^【([^】]{4,72})】")
                .captures(e.body.trim_start())
                .and_then(|m| m.get(1))
                .map(|m| m.as_str().to_owned())
                .filter(|s| schedule_title(s).is_some())
                .unwrap_or_else(|| item_title(&e.body));
            key == schedule_key(&title, &e.link, schedule_start(&e.body, e.time))
        });
        if exact || previous {
            if found.is_some() || feed.slot.is_some() && State::of(item).calendar() {
                return None;
            }
            found = Some(i);
        }
    }
    found
}

pub(super) fn shares_action(item: &Item, key: &str) -> bool {
    !key.is_empty()
        && (link_key(&item.link).as_deref() == Some(key)
            || item
                .evidence
                .iter()
                .any(|e| !e.approximate && link_key(&e.link).as_deref() == Some(key)))
}

pub(crate) fn signup_title(raw: &str) -> Option<String> {
    let raw = normalize(raw);
    let title = re!(r"^(?:【(?:报名|报名通知|活动报名)】|(?:报名通知|开始报名|活动报名)\s*:)\s*")
        .replace(&raw, "");
    if title.contains('?') {
        return None;
    }
    let title =
        re!(r"[\s:!。]*(?:的?报名(?:通知|公告|已?开始|已?开放)?|开始报名|开放报名)[\s:!。]*$")
            .replace(&title, "");
    let title = title.trim();
    if title.encode_utf16().count()>120||compact(title).chars().count()<5||re!(r"^(?:本次|本场|此次|今日|今天|明天)?(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课|项目|活动通知)$").is_match(title){return None;}
    Some(title.into())
}

pub(crate) fn forms(item: &Item) -> BTreeSet<String> {
    let mut result = BTreeSet::new();
    for e in item.evidence.iter().filter(|e| !e.approximate) {
        result.extend(signup_links(&e.body).iter().filter_map(|s| signup_key(s)));
        if e.channel == "WEB" && e.origin.ends_with(ARTICLE_SUFFIX) {
            if let Some(form) = e
                .body
                .lines()
                .nth(2)
                .and_then(|s| s.strip_prefix("报名入口 "))
                .and_then(signup_key)
            {
                result.insert(form);
            }
        }
    }
    result
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Signup {
    title: String,
    deadline: i64,
    pub form: Option<String>,
}

impl Signup {
    fn key(title: &str, content: &str, observed: i64, due: Option<i64>) -> Option<Self> {
        let deadline = due.filter(|t| *t >= observed)?;
        if !opening(title) || !opening(content) || content.contains(['?', '？']) {
            return None;
        }
        let title = signup_title(title)?;
        let raw = normalize(&without_links(content));
        // Relative or inferred dates do not prove a linkless forward is the same publication.
        if !re!(r"(?m)(?:报名|登记|注册|申报|申请)?(?:截止|截至|期限)[^\r\n]{0,22}(?:\r?\n)?\s*(?:[0-9]{4}[年/.-])?[0-9]{1,2}[月/.-][0-9]{1,2}").is_match(&raw){return None;}
        let time = easyddl_dates::event_deadline(content, observed)?.exact_time()?;
        (time == deadline).then_some(Self {
            title,
            deadline,
            form: None,
        })
    }

    fn forwarded(e: &Evidence, due: Option<i64>) -> Option<Self> {
        if e.approximate
            || !matches!(e.channel.as_str(), "QQ" | "WECHAT" | "IMPORT")
            || !e.link.is_empty()
            || re!(r"(?i)[a-z][a-z0-9+.-]*://|\bwww\.").is_match(&e.body)
        {
            return None;
        }
        let mut text = e.body.trim();
        if let Some((first, after)) = text.split_once('\n') {
            if re!(r"^(?:【(?:报名|报名通知|活动报名)】|(?:报名通知|开始报名|活动报名)\s*:)\s*$")
                .is_match(&normalize(first))
            {
                text = after.trim();
            }
        }
        let split =
            re!(r"[\r\n]+|[，,。；;！!]\s*(?:报名|登记|注册|申报|申请)(?:截止|截至|时间|期限)")
                .find(text)?;
        let (title, content) = text.split_at(split.start());
        Self::key(
            title,
            content
                .trim_start_matches(['，', ',', '。', '；', ';', '！', '!'])
                .trim(),
            e.time,
            due,
        )
    }

    fn publication(e: &Evidence, due: Option<i64>) -> Option<Self> {
        if e.approximate
            || e.channel != "WEB"
            || !e.origin.ends_with(ARTICLE_SUFFIX)
            || link_key(&e.link).is_none()
        {
            return None;
        }
        let mut lines = e.body.lines();
        let title = lines.next()?;
        if lines.next()? != e.link {
            return None;
        }
        let mut content = lines.collect::<Vec<_>>();
        let form = content
            .first()
            .and_then(|s| s.strip_prefix("报名入口 "))
            .and_then(signup_key);
        if form.is_some() {
            content.remove(0);
        }
        let mut found = Self::key(title, &content.join("\n"), e.time, due)?;
        found.form = form;
        Some(found)
    }

    pub fn incoming(entry: &Prepared, feed: &Feed) -> Option<Self> {
        if entry.input.sample || entry.candidate.kind != "EVENT" || entry.candidate.is_change {
            return None;
        }
        if !feed.web {
            return Self::forwarded(&entry.evidence, entry.candidate.due);
        }
        if feed.reference.is_empty()
            || !feed.article
            || !matches!(feed.status.as_str(), "" | "OPEN")
        {
            return None;
        }
        let article = Self::publication(&entry.evidence, entry.candidate.due)?;
        (article.form.is_some() && article.form == signup_key(&feed.signup)).then_some(article)
    }

    fn stored(item: &Item) -> Option<Self> {
        let state = State::of(item);
        if item.sample
            || item.kind != "EVENT"
            || state.reference.is_empty()
            || state.status != "OPEN"
            || item.attention
        {
            return None;
        }
        let latest = item
            .evidence
            .iter()
            .filter(|e| !e.approximate && e.channel == "WEB" && e.origin.ends_with(ARTICLE_SUFFIX))
            .max_by_key(|e| e.time)?;
        Self::publication(latest, item.due)
    }
    fn same(&self, other: &Self) -> bool {
        self.title == other.title && self.deadline == other.deadline
    }

    pub fn replay(&self, item: &Item, feed: &Feed) -> bool {
        self.form.is_some()
            && State::of(item).same(feed)
            && Self::stored(item).as_ref() == Some(self)
            && self.form == link_key(&item.link)
    }

    fn linkless(&self, item: &Item) -> bool {
        item.link.is_empty()
            && !item.attention
            && joinable(item, Some(self.deadline))
            && !item.evidence.is_empty()
            && item
                .evidence
                .iter()
                .all(|e| Self::forwarded(e, item.due).is_some_and(|copy| self.same(&copy)))
    }

    pub fn peers(&self, items: &[Item], parent: Option<usize>, feed: &Feed) -> Vec<usize> {
        let mut peers = Vec::new();
        let mut count = 0;
        if let Some(existing) = parent.map(|i| &items[i]) {
            let state = State::of(existing);
            if existing.attention
                || state.status != "OPEN"
                || !state.reference.is_empty() && !state.same(feed)
                || existing.due.is_some_and(|d| d != self.deadline)
            {
                return vec![];
            }
        }
        for (i, item) in items.iter().enumerate() {
            if item.sample || item.kind != "EVENT" || item.due != Some(self.deadline) {
                continue;
            }
            count += 1;
            if count > 200 {
                return vec![];
            }
            if let Some(published) = Self::stored(item).filter(|p| self.same(p)) {
                if self.form.is_some() {
                    if !State::of(item).same(feed) {
                        return vec![];
                    }
                } else if !peers.is_empty()
                    || published.form.is_none()
                    || published.form != link_key(&item.link)
                {
                    return vec![];
                } else {
                    peers.push(i);
                }
            }
            if self.form.is_some() && parent != Some(i) && self.linkless(item) {
                peers.push(i);
            }
        }
        peers
    }
}

pub(crate) fn published_pair(a: &Item, b: &Item) -> bool {
    Signup::stored(a)
        .is_some_and(|p| p.form.is_some() && p.form == link_key(&a.link) && p.linkless(b))
}

fn joinable(item: &Item, due: Option<i64>) -> bool {
    let state = State::of(item);
    state.publisher.is_empty()
        && state.reference.is_empty()
        && (item.due.is_none() || due.is_none() || due == item.due)
}

fn name_of(body: &str) -> Option<String> {
    let name = normalize(body.trim().lines().next()?);
    let name = re!(r"^(?:【(?:报名通知|报名延期通知|活动报名)】|(?:报名通知|报名延期通知)\s*:)\s*")
        .replace(&name, "");
    let name=re!(r"\s*(?:报名(?:截止时间)?(?:延期|延后|调整|变更|改期)(?:通知|公告)?|报名(?:通知|公告|已?开放|已?开始)?|开始报名|开放报名)\s*[。!:！：]?$").replace(&name,"");
    let name = name.trim();
    if name.encode_utf16().count() > 120
        || name.contains("http")
        || re!(r"^(?:本次|本场|此次|本活动|原活动|该活动|同一活动)").is_match(name)
    {
        return None;
    }
    let name = re!(r"[\s《》〈〉「」『』【】“”]+").replace_all(name, "");
    (name.chars().count() >= 6).then(|| name.into_owned())
}

fn form_of(body: &str) -> Option<String> {
    let links = signup_links(body);
    if links.len() != 1 {
        return None;
    }
    signup_key(&links[0])
}

fn opening_original(e: &Evidence, name: &str, form: &str) -> bool {
    !e.approximate
        && name_of(&e.body).as_deref() == Some(name)
        && form_of(&e.body).as_deref() == Some(form)
        && opening(&normalize(&e.body))
        && !re!(r"延期|延后|改期|截止(?:时间)?(?:改为|变更|调整)").is_match(&e.body)
}

/// None indicates no evidence of identity. Some(false) retains a matching but
/// unverified copy, without changing the current cutoff.
pub(super) fn chat_change(item: &mut Item, entry: &Prepared, now: i64) -> Option<bool> {
    let e = &entry.evidence;
    let c = &entry.candidate;
    if entry.input.sample || !chat(&e.channel) || e.approximate || c.kind != "EVENT" || !c.is_change
    {
        return None;
    }
    let name = name_of(&e.body)?;
    let form = form_of(&e.body)?;
    if signup_key(&c.link).as_ref() != Some(&form) || signup_key(&item.link).as_ref() != Some(&form)
    {
        return None;
    }
    let plain = normalize(&without_links(&e.body));
    if plain.contains('?') || !opening(&plain) {
        return None;
    }
    let mut value = None;
    for line in plain.lines().map(str::trim) {
        let Some(cutoff)=re!(r"^(?:现)?(?:将)?(?:报名|登记)(?:的)?截止(?:时间|时刻)?\s*(?:延期|延后|调整|变更|改)\s*(?:至|到|为)\s*(.+?)\s*(?:止|截止)?[。!！]?$").captures(line)else{continue;};
        if value.is_some() {
            return None;
        }
        let deadline = easyddl_dates::timing_value(&cutoff[1], e.time)?.exact_time()?;
        if deadline <= e.time {
            return None;
        }
        value = Some(deadline);
    }
    let deadline = value.filter(|_| value == c.due)?;
    let mut identified = false;
    let mut confirmed = false;
    for original in &item.evidence {
        if opening_original(original, &name, &form) {
            identified = true;
            if original.channel == e.channel
                && original.time < e.time
                && original.time.abs_diff(e.time) <= SIGNUP_WINDOW
                && !entry.source.is_empty()
                && receipts(&original.provenance, original.time).contains_key(&entry.source)
            {
                confirmed = true;
            }
        }
    }
    if !identified {
        return None;
    }
    let mut state = State::of(item);
    if !confirmed
        || !state.reference.is_empty()
        || !state.publisher.is_empty()
        || state.closed()
        || e.time <= state.decided
        || e.time > now
        || item
            .due
            .is_some_and(|due| e.time.saturating_sub(due) > SIGNUP_WINDOW as i64)
        || item.due == Some(deadline)
    {
        return Some(false);
    }
    state.status = "RESCHEDULED".into();
    state.decided = e.time;
    item.general = state.encoded();
    item.due = Some(deadline);
    item.attention = false;
    Some(!item.closed() && deadline > now)
}

fn adoption(item: &Item, entry: &Prepared, feed: &Feed) -> bool {
    let state = State::of(item);
    let edition = entry.evidence.time;
    if !state.unbound_revision()
        || !feed.article
        || !matches!(feed.status.as_str(), "" | "OPEN")
        || feed.reference.is_empty()
        || edition <= 0
    {
        return false;
    }
    let Some(name) = name_of(&feed.headline) else {
        return false;
    };
    let Some(form) = signup_key(&feed.signup) else {
        return false;
    };
    if signup_key(&item.link).as_ref() != Some(&form) {
        return false;
    }
    let publisher = origin(&entry.candidate.link);
    if publisher.is_empty() || feed.dated && publisher != feed.publisher {
        return false;
    }
    item.evidence.iter().any(|e| {
        if !chat(&e.channel)
            || e.time >= state.decided
            || state.decided.abs_diff(e.time) > SIGNUP_WINDOW
            || edition.abs_diff(e.time) > SIGNUP_WINDOW
            || !opening_original(e, &name, &form)
        {
            return false;
        }
        let opening = easyddl_dates::event_deadline(&e.body, e.time).and_then(|d| d.exact_time());
        let due = entry.candidate.due;
        feed.dated && edition > state.decided
            || due.is_none()
            || opening.is_none()
            || opening == due
            || item.due == due
    })
}

pub(super) fn signup_target(
    items: &[Item],
    parent: Option<usize>,
    entry: &Prepared,
    feed: &Feed,
    replay: bool,
) -> Option<(usize, bool)> {
    let key = link_key(&feed.signup)?;
    let due = entry
        .candidate
        .due
        .or_else(|| parent.and_then(|i| items[i].due));
    let mut found = None;
    for (i, item) in items.iter().enumerate() {
        if item.sample != entry.input.sample || item.kind != "EVENT" || !shares_action(item, &key) {
            continue;
        }
        let adopt = adoption(item, entry, feed);
        if parent == Some(i) && !adopt {
            continue;
        }
        if found.is_some()
            || !adopt && (replay || State::of(item).unbound_revision() || !joinable(item, due))
        {
            return None;
        }
        found = Some((i, adopt));
    }
    found
}

pub(super) fn adopt(item: &mut Item, group: &Item, entry: &Prepared, feed: &Feed) {
    let previous = State::of(item);
    let publisher = origin(&entry.candidate.link);
    let changed = State::of(group).decided;
    if previous.closed()
        || !previous.publisher.is_empty()
            && (previous.decided > changed || previous.publisher != publisher)
        || !previous.reference.is_empty() && !previous.same(feed)
    {
        return;
    }
    if !(previous.article
        && previous.decided > entry.evidence.time
        && signup_key(&item.link).is_some()
        && link_key(&item.link) != link_key(&entry.candidate.link))
    {
        item.link.clone_from(&feed.signup);
    }
    item.due = group.due;
    item.attention = group.attention;
    item.general = State {
        reference: feed.reference.clone(),
        publisher,
        decided: changed,
        status: "RESCHEDULED".into(),
        article: true,
        ..Default::default()
    }
    .encoded();
}
