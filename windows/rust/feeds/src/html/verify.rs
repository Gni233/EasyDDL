//! A proposed site remains pending until its publisher, section and a dated
//! update can be corroborated by the public site itself.
use super::{list, text, visible, Document, Scope, UCAS_NOTICES};
use crate::pending::{matches_section, names_publisher, requested_section, Verified};
use crate::{
    net::{Failure, Page, Session},
    reader::{feed, Feed},
};
use url::Url;

fn publisher_matches(doc: &Document, publisher: &str) -> bool {
    names_publisher(&doc.title, publisher)
        || doc
            .html
            .select(css!(
                "head meta[property='og:site_name'],head meta[name=application-name]"
            ))
            .any(|el| names_publisher(el.attr("content").unwrap_or_default(), publisher))
        || doc
            .html
            .select(css!("h1"))
            .filter(|el| visible(*el, Scope::Body))
            .any(|el| names_publisher(&text(el), publisher))
}

fn site_canonical(doc: &Document) -> bool {
    doc.html
        .select(css!("head link[rel=canonical][href]"))
        .all(|el| doc.href(el).is_some())
}

fn update_sections(doc: &Document, requested: &str) -> Vec<Url> {
    let mut sections = Vec::new();
    for el in doc
        .html
        .select(css!("a[href]"))
        .filter(|v| visible(*v, Scope::Public))
        .take(1500)
    {
        let label = text(el);
        if label.is_empty() || label.encode_utf16().count() > 48 {
            continue;
        }
        if if requested == "ANY" {
            requested_section(&label) == "ANY"
        } else {
            !matches_section(&label, requested)
        } {
            continue;
        }
        let Some(address) = doc.href(el) else {
            continue;
        };
        if address == doc.page
            || address.query().is_some()
            || address.path().len() > 160
            || address.path().split('/').count() > 5
            || sections.contains(&address)
        {
            continue;
        }
        sections.push(address);
    }
    sections.sort_by_key(|url| url.path().split('/').count());
    sections.truncate(2);
    sections
}

fn as_feed(page: &Page, now: i64) -> Result<Option<Feed>, Failure> {
    if page.reply.html() {
        return Ok(None);
    }
    match feed(
        &page.url,
        page.url.as_str(),
        &page.reply.bytes,
        &page.reply.mime,
        now,
        true,
        None,
    ) {
        Ok(feed) => Ok(Some(feed)),
        Err(_) if page.reply.looks_html() => Ok(None),
        Err(e) => Err(e.into()),
    }
}

fn dated_from_site(feed: &Feed, site: &Url) -> bool {
    let publisher = site.origin().ascii_serialization();
    feed.entries
        .iter()
        .any(|row| row.get("dated") == "true" && row.get("publisher") == publisher)
}

fn has_updates(session: &mut Session<'_>, doc: &Document, now: i64) -> Result<bool, Failure> {
    let mut transient = None;
    if let Some(target) = doc.declared_feed() {
        match session.get(&target).and_then(|page| as_feed(&page, now)) {
            Ok(Some(parsed)) if dated_from_site(&parsed, &doc.page) => return Ok(true),
            Err(error) if error.retryable => transient = Some(error),
            _ => {}
        }
    }
    let listing = list::read(doc, doc.page.as_str(), &doc.page, None, now, None, false);
    if !listing.entries.is_empty() {
        return Ok(true);
    }
    if let Some(error) = transient {
        return Err(error);
    }
    Ok(false)
}

pub(crate) fn verify(
    session: &mut Session<'_>,
    source: &Url,
    publisher: &str,
    section: &str,
    now: i64,
) -> Result<Page, Failure> {
    let mut first = session.get(source)?;
    if let Some(direct) = as_feed(&first, now)? {
        if !names_publisher(&direct.title, publisher) || !dated_from_site(&direct, source) {
            return Err("更新源标题或带日期的原文与发布方无法核对。".into());
        }
        if matches_section(first.url.path(), section) || matches_section(&direct.title, section) {
            return Ok(first);
        }
        let root = source.join("/").map_err(|_| "未找到要求中的公开栏目。")?;
        if root == first.url {
            return Err("未找到要求中的公开栏目。".into());
        }
        first = session.get(&root)?;
        if !first.reply.looks_html() {
            return Err("未找到要求中的公开栏目。".into());
        }
    }
    let home = Document::read(&first)?;
    if !publisher_matches(&home, publisher) || !site_canonical(&home) {
        return Err("网页信息与发布方名称不匹配。".into());
    }
    let target = matches_section(home.page.path(), section)
        || matches_section(&home.title, section)
        || home
            .html
            .select(css!("main h1,[role=main] h1"))
            .filter(|el| visible(*el, Scope::Body))
            .any(|el| matches_section(&text(el), section));
    let mut transient = None;
    if target {
        match has_updates(session, &home, now) {
            Ok(true) => return Ok(first),
            Err(e) if e.retryable => transient = Some(e),
            _ => {}
        }
    }
    for target in update_sections(&home, section) {
        let fetch = |session: &mut Session<'_>| -> Result<Option<Page>, Failure> {
            let page = session.get(&target)?;
            if let Some(parsed) = as_feed(&page, now)? {
                return Ok(dated_from_site(&parsed, source).then_some(page));
            }
            let updates = Document::read(&page)?;
            Ok((site_canonical(&updates) && has_updates(session, &updates, now)?).then_some(page))
        };
        match fetch(session) {
            Ok(Some(page)) => return Ok(page),
            Err(e) if e.retryable => transient = Some(e),
            _ => {}
        }
    }
    Err(transient.unwrap_or_else(|| "未找到可读的同站更新源或带日期的公告列表。".into()))
}

fn portable(address: &Url) -> bool {
    if address.query().is_some() {
        return false;
    }
    address.as_str()==UCAS_NOTICES ||
        re!(r"^/(?:(?:blog|news|notice|notices|announcements|updates|release|releases|changelog|rss|atom|feed|feeds)/){0,3}(?:blog|news|notice|notices|announcements|updates|release|releases|changelog|rss|atom|feed|feeds|index)?(?:\.(?:atom|rss|xml|html?))?/?$").is_match(address.path()) ||
        address.domain()==Some("github.com") && re!(r"^/[A-Za-z0-9_.-]{1,80}/[A-Za-z0-9_.-]{1,100}/releases(?:\.atom)?/?$").is_match(address.path())
}

pub(crate) fn confirm(
    session: &mut Session<'_>,
    publisher: &str,
    section: &str,
    now: i64,
) -> Result<Verified, Failure> {
    let seed = session.site.clone();
    let verified = verify(session, &seed, publisher, section, now)?;
    let mut discovery = seed.clone();
    if seed == verified.url && !portable(&seed) {
        if let Ok(root) = seed.join("/") {
            if verify(session, &root, publisher, section, now).is_ok_and(|page| page.url == seed) {
                discovery = root
            }
        }
    }
    Ok(Verified {
        address: verified.url.into(),
        discovery: discovery.into(),
    })
}
