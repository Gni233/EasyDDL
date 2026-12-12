//! One bounded read. Recheck the first page every time, resume compatible
//! history cursors, and inspect at most three detail pages per pass.
use crate::{
    calendar,
    checks::{Metadata, Record, MAX_ARTICLES},
    history::{homework_cutoff, Walk},
    html::{details, list, verify, Document},
    key,
    net::{same_site, source_url, verified_url, Failure, Page, Reply, Session, Transport},
    reader::{feed, Entry, Feed},
    selection::Selection,
    time::Zone,
    MAX_BYTES, TOO_BIG, TWO_DAYS,
};
use easyddl_domain::Input;
use easyddl_ingest::candidate;
use std::collections::BTreeSet;
use url::Url;

const NO_LIST: &str = "该网页未提供可读取的更新源或公告列表。";
const ARTICLE_LIMIT: usize = 3;
const HOUR: i64 = 3_600_000;

pub(crate) fn offline_mime(bytes: &[u8]) -> String {
    let prefix = String::from_utf8_lossy(&bytes[..bytes.len().min(512)]);
    if calendar::looks_like(bytes){"text/calendar".into()}
    else if re!(r"(?i)^\s*(?:\u{feff})?\s*(?:<!doctype\s+html|<(?:html|head|body|main|ul|ol|article|div|section|table)\b)").is_match(&prefix){"text/html".into()}
    else{"application/xml".into()}
}

/// Parse a supplied document without reading any alternate feed, pagination
/// link, enclosure or article. For full offline routing use from_bytes().
pub fn parse(address: &str, body: &[u8], now: i64) -> Result<Vec<Input>, String> {
    if body.len() > MAX_BYTES {
        return Err(TOO_BIG.into());
    }
    let url = source_url(address)?;
    let source = address.trim();
    if calendar::looks_like(body) {
        return Ok(calendar::read(source, &url, body, now, Zone::System, false)?.entries);
    }
    let mime = offline_mime(body);
    let entries = if mime == "text/html" {
        let page = Page {
            url: url.clone(),
            reply: Reply {
                status: 200,
                bytes: body.to_vec(),
                mime,
                ..Reply::default()
            },
        };
        let doc = Document::read(&page)?;
        let listing = list::read(&doc, source, &url, None, now, None, true);
        let found = with_schedules(listing.entries, listing.schedules);
        if found.is_empty() {
            return Err(NO_LIST.into());
        }
        found
    } else {
        feed(&url, source, body, &mime, now, false, None)?.entries
    };
    Ok(entries.into_iter().map(|e| e.input).collect())
}

pub(crate) struct Loaded {
    pub entries: Vec<Input>,
    pub metadata: Metadata,
}

#[derive(Clone)]
pub(crate) struct Request {
    pub address: String,
    pub selection: Selection,
    pub previous: Record,
}

struct Loader<'a> {
    request: &'a Request,
    now: i64,
    identity: Option<Url>,
    session: Session<'a>,
}

impl Request {
    pub fn load(&self, transport: &dyn Transport, now: i64) -> Result<Loaded, Failure> {
        let site = if self.selection.verified || self.selection.name.is_some() {
            verified_url(&self.address)?
        } else {
            source_url(&self.address)?
        };
        let saved = same_site(&site, &site, &self.previous.resolved).filter(|url| url != &site);
        let identity = self
            .selection
            .name
            .as_ref()
            .and_then(|_| same_site(&site, &site, &self.previous.identity));
        let mut loader = Loader {
            request: self,
            now,
            identity,
            session: Session::new(site.clone(), transport, 25),
        };
        if self.selection.calendar {
            let page = loader.session.get(&site)?;
            return loader.calendar(&page);
        }
        match loader.current(&site, saved.as_ref()) {
            Err(error) if error.gone() && self.selection.name.is_some() => {
                let Some(name) = &self.selection.name else {
                    return Err(error);
                };
                let root = site.join("/").map_err(|_| "网页入口地址无效。")?;
                let seed = same_site(&site, &site, &name.discovery_address)
                    .filter(|url| url != &site && Some(url) != saved.as_ref())
                    .unwrap_or_else(|| root.clone());
                if seed == site {
                    return Err(error);
                }
                let replacement = match verify::verify(
                    &mut loader.session,
                    &seed,
                    &name.publisher,
                    &name.section,
                    now,
                ) {
                    Err(missing) if missing.gone() && seed != root => verify::verify(
                        &mut loader.session,
                        &root,
                        &name.publisher,
                        &name.section,
                        now,
                    )?,
                    other => other?,
                };
                loader.page(replacement)
            }
            result => result,
        }
    }
}

impl Loader<'_> {
    fn current(&mut self, site: &Url, saved: Option<&Url>) -> Result<Loaded, Failure> {
        if let Some(target) = saved {
            match self.session.get(target) {
                Ok(page) if page.reply.html() && self.request.selection.name.is_some() => {
                    match self.page(page) {
                        Ok(data) => return Ok(data),
                        Err(e) if e.status != 0 && !e.gone() => return Err(e),
                        Err(_) => {}
                    }
                }
                Ok(page) if !page.reply.html() => {
                    if let Ok(data) = self.direct(&page) {
                        return Ok(data);
                    }
                }
                Ok(_) => {}
                Err(error) if !error.gone() => return Err(error),
                Err(_) => {}
            }
        }
        let page = self.session.get(site)?;
        self.page(page)
    }

    fn calendar(&self, page: &Page) -> Result<Loaded, Failure> {
        let full = !re!(r"(?i)(?:^|;)\s*method\s*=").is_match(&page.reply.mime);
        let parsed = calendar::read(
            &self.request.address,
            &page.url,
            &page.reply.bytes,
            self.now,
            Zone::System,
            full,
        )?;
        let mut metadata = Metadata::new(page.url.to_string());
        metadata.calendar = Some(parsed.coverage);
        Ok(Loaded {
            entries: parsed.entries,
            metadata,
        })
    }

    fn direct(&mut self, page: &Page) -> Result<Loaded, Failure> {
        let named = self.request.selection.name.is_some();
        if !named && calendar::looks_like(&page.reply.bytes) {
            return self.calendar(page);
        }
        let parsed = feed(
            &page.url,
            &self.request.address,
            &page.reply.bytes,
            &page.reply.mime,
            self.now,
            !named,
            self.identity.as_ref(),
        )?;
        Ok(self.enrich_feed(parsed))
    }

    fn enrich_feed(&mut self, parsed: Feed) -> Loaded {
        let mut metadata = Metadata::new(parsed.address.to_string());
        let mut details = Articles::new(self.request, self.now);
        details.enrich(&mut self.session, &parsed.entries);
        let entries = details.finish(parsed.entries, &mut metadata);
        Loaded {
            entries: entries.into_iter().map(|v| v.input).collect(),
            metadata,
        }
    }

    fn page(&mut self, page: Page) -> Result<Loaded, Failure> {
        if !page.reply.html() {
            match self.direct(&page) {
                Ok(data) => return Ok(data),
                Err(error) if !page.reply.looks_html() => return Err(error),
                Err(_) => {}
            }
        }
        let doc = Document::read(&page)?;
        let mut broken_feed = None;
        if let Some(target) = doc.declared_feed() {
            let result = self.session.get(&target).and_then(|p| self.direct(&p));
            match result {
                Ok(data) => return Ok(data),
                Err(error) if error.gone() || error.status == 0 && !error.retryable => {
                    broken_feed = Some(error)
                }
                Err(error) => return Err(error),
            }
        }
        let request = self.request;
        let scope = &request.selection;
        let identity = self.identity.as_ref();
        let mut listing = list::read(
            &doc,
            &request.address,
            &page.url,
            None,
            self.now,
            identity,
            scope.schedules(),
        );
        let mut metadata = Metadata::new(page.url.to_string());
        if listing.entries.is_empty() {
            if listing.schedules.is_empty() {
                return Err(broken_feed.unwrap_or_else(|| NO_LIST.into()));
            }
            metadata.articles.clone_from(&request.previous.articles);
            return Ok(Loaded {
                entries: listing.schedules.into_iter().map(|v| v.input).collect(),
                metadata,
            });
        }
        let mut details = Articles::new(request, self.now);
        details.enrich(&mut self.session, &listing.entries);
        let head_count = listing.entries.len();
        metadata.history = Some(
            Walk {
                source: &request.address,
                first: &doc,
                shape: &listing.shape,
                scope: &scope.key,
                homework_only: scope.rule.kinds.len() == 1 && scope.has("HOMEWORK"),
                previous: request.previous.history.as_ref(),
                now: self.now,
                identity,
            }
            .run(&mut self.session, &mut listing.entries),
        );
        details.enrich(&mut self.session, &listing.entries[head_count..]);
        let entries = details.finish(listing.entries, &mut metadata);
        let entries = with_schedules(entries, listing.schedules);
        metadata.announcements = entries.iter().filter(|e| e.article.is_some()).count() as i32;
        Ok(Loaded {
            entries: entries.into_iter().map(|v| v.input).collect(),
            metadata,
        })
    }
}

fn with_schedules(mut entries: Vec<Entry>, mut schedules: Vec<Entry>) -> Vec<Entry> {
    if schedules.is_empty() {
        return entries;
    }
    let confirmed = entries
        .iter()
        .filter(|v| v.schedule())
        .filter_map(Entry::page_key)
        .collect::<BTreeSet<_>>();
    schedules.retain(|v| v.page_key().is_none_or(|key| !confirmed.contains(&key)));
    let typed = schedules
        .iter()
        .filter_map(Entry::page_key)
        .collect::<BTreeSet<_>>();
    entries.retain(|v| v.detail() || v.page_key().is_none_or(|key| !typed.contains(&key)));
    schedules.extend(entries);
    schedules
}

struct Articles<'a> {
    scope: &'a Selection,
    entries: Vec<Entry>,
    checks: Vec<(String, i64)>,
    now: i64,
    cutoff: i64,
    attempts: usize,
}

impl<'a> Articles<'a> {
    fn new(request: &'a Request, now: i64) -> Self {
        let checks = request
            .previous
            .articles
            .iter()
            .filter(|(_, until)| *until > now && *until <= now.saturating_add(TWO_DAYS))
            .cloned()
            .collect();
        Self {
            scope: &request.selection,
            entries: Vec::new(),
            checks,
            now,
            cutoff: homework_cutoff(now),
            attempts: 0,
        }
    }
    fn cached(&self, id: &str) -> bool {
        self.checks.iter().any(|(k, _)| k == id)
    }
    fn replaced(&self, entry: &Entry) -> String {
        key(&format!(
            "{}\nresolved-schedule-preview\n{}",
            self.scope.key,
            entry.raw_key()
        ))
    }
    fn remember(&mut self, id: String, until: i64) {
        self.checks.retain(|(key, _)| *key != id);
        self.checks.push((id, until));
        if self.checks.len() > MAX_ARTICLES {
            self.checks.remove(0);
        }
    }
    fn finish(mut self, mut entries: Vec<Entry>, metadata: &mut Metadata) -> Vec<Entry> {
        entries.retain(|entry| {
            self.scope.follows(entry).is_none() && !self.cached(&self.replaced(entry))
        });
        entries.append(&mut self.entries);
        metadata.articles = self.checks;
        entries
    }

    fn enrich(&mut self, session: &mut Session<'_>, previews: &[Entry]) {
        let scope = self.scope;
        for preview in previews {
            if self.attempts >= ARTICLE_LIMIT || session.expired() {
                break;
            }
            let Some(address) = preview
                .article
                .as_ref()
                .filter(|url| url.origin() == session.site.origin())
            else {
                continue;
            };
            if re!(r"(?i)\.(?:pdf|docx?|xlsx?|pptx?|zip|rar)$").is_match(address.path()) {
                continue;
            }
            let Some(base) = candidate(&preview.input) else {
                continue;
            };
            let followed = scope.follows(preview);
            let recent = preview.input.evidence.time >= self.cutoff;
            let schedule = recent
                && (scope.schedules() || scope.has("EVENT"))
                && list::requested_schedule(preview.heading());
            if followed.is_none()
                && (!schedule && !scope.supports_detail(&base.kind)
                    || base.kind == "HOMEWORK" && !recent)
            {
                continue;
            }
            let event = base.kind == "EVENT" && scope.has("EVENT");
            let tag = if followed.is_some() {
                "followed-topic-article\n"
            } else if schedule {
                "meeting-article\n"
            } else if event {
                "event-article\n"
            } else if base.kind == "REFERENCE" && scope.has("REFERENCE") {
                "reference-article\n"
            } else if base.kind == "HOMEWORK" {
                "homework-article\n"
            } else if scope.topics() {
                "topic-article\n"
            } else {
                ""
            };
            let cache_key = key(&format!("{}\n{tag}{}", scope.key, preview.raw_key()));
            if self.cached(&cache_key) {
                continue;
            }
            self.attempts += 1;
            // A failed detail request should not erase a useful listing.
            let read = session
                .article(address)
                .ok()
                .filter(|page| page.reply.looks_html())
                .and_then(|page| Document::read(&page).ok())
                .map(|doc| {
                    details::inspect(&doc, preview, base, scope, followed, schedule, self.now)
                })
                .unwrap_or_default();
            let has_time = read.entries.iter().any(|e| {
                e.input.due.is_some()
                    || e.input.extra.contains_key("deadlineDay")
                    || e.input.extra.contains_key("retainedClock")
                    || e.input.status == "DEADLINE_PENDING"
            });
            let hours = if read.entries.is_empty() {
                3
            } else if followed.is_some() || event || schedule || has_time {
                1
            } else {
                24
            };
            let until = self.now.saturating_add(hours * HOUR);
            self.remember(cache_key, until);
            if read.replaces {
                self.remember(self.replaced(preview), until)
            }
            self.entries.extend(read.entries);
        }
    }
}
