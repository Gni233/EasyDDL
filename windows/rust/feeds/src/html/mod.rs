//! Parse publisher markup without executing scripts, forms or embedded resources.
use crate::{
    net::{link, same_site, Page},
    reader::decode,
};
use ego_tree::iter::Edge;
use scraper::{ElementRef, Html, Node};
use url::Url;

macro_rules! css {
    ($selector:expr) => {{
        static SELECTOR: std::sync::LazyLock<scraper::Selector> = std::sync::LazyLock::new(|| {
            scraper::Selector::parse($selector).expect("valid static CSS selector")
        });
        &*SELECTOR
    }};
}

mod deadline;
pub(crate) mod details;
pub(crate) mod list;
pub(crate) mod verify;

const COMPLEX: &str = "网页结构过于复杂，暂时无法读取。";
const UCAS_NOTICES: &str = "https://www.ucas.ac.cn/tz/index.htm";

pub(crate) struct Document {
    pub html: Html,
    pub page: Url,
    pub base: Url,
    pub title: String,
}

impl Document {
    pub fn read(page: &Page) -> Result<Self, String> {
        let raw = decode(&page.reply.bytes, &page.reply.mime, true)?;
        // Bound work before DOM construction, especially for abusive tag soups.
        if raw
            .as_bytes()
            .iter()
            .filter(|&&v| v == b'<')
            .take(60_001)
            .count()
            > 60_000
        {
            return Err(COMPLEX.into());
        }
        let html = Html::parse_document(&raw);
        let mut depth = 0usize;
        for edge in html.root_element().traverse() {
            match edge {
                Edge::Open(_) => {
                    depth += 1;
                    if depth > 256 {
                        return Err(COMPLEX.into());
                    }
                }
                Edge::Close(_) => depth = depth.saturating_sub(1),
            }
        }
        let title = html
            .select(css!("head title"))
            .next()
            .map(text)
            .unwrap_or_default();
        let base = html
            .select(css!("head base[href]"))
            .next()
            .and_then(|el| link(&page.url, el.attr("href")?))
            .unwrap_or_else(|| page.url.clone());
        Ok(Self {
            html,
            page: page.url.clone(),
            base,
            title,
        })
    }

    pub fn href(&self, element: ElementRef<'_>) -> Option<Url> {
        same_site(&self.page, &self.base, element.attr("href")?)
    }

    pub fn declared_feed(&self) -> Option<Url> {
        self.html
            .select(css!("link[rel][type][href]"))
            .filter(|el| {
                visible(*el, Scope::Public)
                    && el.attr("rel").is_some_and(|r| {
                        r.split_whitespace()
                            .any(|v| v.eq_ignore_ascii_case("alternate"))
                    })
                    && el.attr("type").is_some_and(|t| {
                        matches!(
                            t.trim().to_ascii_lowercase().as_str(),
                            "application/rss+xml" | "application/atom+xml"
                        )
                    })
            })
            .filter_map(|el| self.href(el))
            .find(|url| url != &self.page)
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Scope {
    Public,
    Body,
    Ucas,
    Article,
}

fn hidden(el: ElementRef<'_>) -> bool {
    matches!(el.value().name(),"template"|"script"|"style"|"noscript")
        || el.attr("hidden").is_some() || el.attr("aria-hidden").is_some_and(|v|v.eq_ignore_ascii_case("true"))
        || el.attr("style").is_some_and(|s|re!(r"(?i)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)(?:\s*!important)?\s*(?:;|$)").is_match(s))
}

fn ignored(el: ElementRef<'_>, scope: Scope) -> bool {
    if hidden(el) {
        return true;
    }
    if scope == Scope::Public {
        return false;
    }
    if matches!(el.value().name(), "nav" | "footer")
        || el
            .attr("role")
            .is_some_and(|r| matches!(r, "banner" | "navigation" | "contentinfo"))
    {
        return true;
    }
    if el.value().name() == "aside" {
        return scope != Scope::Ucas || !el.value().classes().any(|c| c == "gp-subRight");
    }
    if scope == Scope::Article {
        match el.value().name() {
            "input" | "select" | "textarea" | "button" => return true,
            "form" => {
                // Some university CMS software wraps articles in a read-only
                // form. Require that exact shape and no submission endpoint.
                return el.attr("name") != Some("_newscontent_fromname")
                    || el.attr("action").is_some()
                    || el.attr("method").is_some()
                    || el
                        .select(css!("h1,h2,h3,h4,[itemprop=headline],.news_title"))
                        .next()
                        .is_none()
                    || el
                        .select(css!(
                            "#vsb_content .v_news_content, [id^=vsb_content_] .v_news_content"
                        ))
                        .take(2)
                        .count()
                        != 1;
            }
            _ => {}
        }
    }
    false
}

fn visible(el: ElementRef<'_>, scope: Scope) -> bool {
    std::iter::once(el)
        .chain(el.ancestors().filter_map(ElementRef::wrap))
        .all(|v| !ignored(v, scope))
}

fn block(el: ElementRef<'_>) -> bool {
    matches!(
        el.value().name(),
        "p" | "div"
            | "li"
            | "tr"
            | "section"
            | "h1"
            | "h2"
            | "h3"
            | "h4"
            | "h5"
            | "h6"
            | "br"
            | "article"
            | "main"
            | "table"
    )
}

/// Joins text on both sides of inline markup, skips whole hidden subtrees and
/// observes block boundaries (important for deadline labels on their own line).
fn content(el: ElementRef<'_>, scope: Scope, skip: impl Fn(ElementRef<'_>) -> bool) -> String {
    let mut raw = String::new();
    let mut ignored_id = None;
    for edge in el.traverse() {
        match edge {
            Edge::Open(node) if ignored_id.is_none() => {
                if let Some(child) = ElementRef::wrap(node) {
                    if ignored(child, scope) || skip(child) {
                        ignored_id = Some(node.id());
                    }
                } else if let Node::Text(value) = node.value() {
                    raw.push_str(value)
                }
            }
            Edge::Close(node) if ignored_id == Some(node.id()) => ignored_id = None,
            Edge::Close(node)
                if ignored_id.is_none() && ElementRef::wrap(node).is_some_and(block) =>
            {
                raw.push('\n')
            }
            _ => {}
        }
        if raw.len() > 128 * 1024 {
            break;
        }
    }
    raw
}

fn collapse(input: &str) -> String {
    input.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn text(el: ElementRef<'_>) -> String {
    collapse(&content(el, Scope::Public, |_| false))
}

fn own_text(el: ElementRef<'_>) -> String {
    collapse(
        &el.children()
            .filter_map(|node| node.value().as_text().map(|v| v.to_string()))
            .collect::<String>(),
    )
}
