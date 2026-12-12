//! Namespace-aware RSS/Atom and RDF. The XML parser never resolves entities,
//! and neither item links nor HTML embedded in descriptions initiate requests.
use crate::{
    cut, key,
    net::{link, same_site},
    MAX_BYTES, TOO_BIG, TWO_DAYS,
};
use chrono::DateTime;
use easyddl_domain::{Evidence, Fields, Input};
use easyddl_ingest::link_key;
use encoding_rs::{Encoding, UTF_8};
use roxmltree::{Document, Node, ParsingOptions};
use std::borrow::Cow;
use url::Url;

#[derive(Debug)]
pub(crate) struct Entry {
    pub input: Input,
    /// Only a dated, same-site preview may authorize a detail request.
    pub article: Option<Url>,
}

impl Entry {
    pub fn get(&self, key: &str) -> &str {
        self.input
            .extra
            .get(key)
            .map(String::as_str)
            .unwrap_or_default()
    }
    pub fn reference(&self) -> &str {
        self.get("reference")
    }
    pub fn raw_key(&self) -> &str {
        &self.input.evidence.key
    }
    pub fn heading(&self) -> &str {
        self.input.evidence.body.lines().next().unwrap_or_default()
    }
    pub fn page_key(&self) -> Option<String> {
        link_key(self.article.as_ref()?.as_str())
    }
    pub fn detail(&self) -> bool {
        self.get("article") == "true"
    }
    pub fn schedule(&self) -> bool {
        self.input.kind == "SCHEDULE"
            && self.detail()
            && self.get("dated") == "true"
            && !self.reference().is_empty()
            && !self.get("publisher").is_empty()
    }
}

pub(crate) struct Feed {
    pub address: Url,
    pub title: String,
    pub entries: Vec<Entry>,
}

/// Decode old university sites as well as UTF-8. The response header wins over
/// in-page declarations. A byte order mark takes precedence over both.
pub(crate) fn decode<'a>(bytes: &'a [u8], mime: &str, html: bool) -> Result<Cow<'a, str>, String> {
    if bytes.len() > MAX_BYTES {
        return Err(TOO_BIG.into());
    }
    let prefix = String::from_utf8_lossy(&bytes[..bytes.len().min(2048)]);
    let charset = |s: &str| {
        re!(r#"(?i)(?:^|;)\s*charset\s*=\s*['"]?([^\s'";]+)"#)
            .captures(s)
            .and_then(|c| Encoding::for_label(c[1].as_bytes()))
    };
    let declared = if html {
        re!(r#"(?i)<meta\b[^>]{0,512}\bcharset\s*=\s*['"]?([^\s'";/>]+)"#)
            .captures(&prefix)
            .and_then(|c| Encoding::for_label(c[1].as_bytes()))
    } else {
        re!(r#"(?i)^\s*<\?xml\b[^>]*\bencoding\s*=\s*['"]([^'"]+)['"]"#)
            .captures(&prefix)
            .and_then(|c| Encoding::for_label(c[1].as_bytes()))
    };
    let encoding = charset(mime).or(declared).unwrap_or(UTF_8);
    let (text, _, invalid) = encoding.decode(bytes);
    if !html && invalid {
        return Err("该地址没有返回可读取的 RSS 或 Atom。".into());
    }
    Ok(text)
}

fn text(node: Node<'_, '_>) -> String {
    node.descendants()
        .filter(Node::is_text)
        .filter_map(|v| v.text())
        .collect::<String>()
        .trim()
        .to_owned()
}

fn child<'a, 'b>(node: Node<'a, 'b>, name: &str) -> Option<Node<'a, 'b>> {
    node.children()
        .find(|n| n.is_element() && n.tag_name().name() == name)
}

fn first(node: Node<'_, '_>, keys: &[&str]) -> String {
    keys.iter()
        .filter_map(|key| child(node, key))
        .map(text)
        .find(|v| !v.is_empty())
        .unwrap_or_default()
}

fn plain(input: &str, limit: usize) -> String {
    let safe = re!(r"(?is)<script\b[^>]*>.*?</script\s*>|<style\b[^>]*>.*?</style\s*>")
        .replace_all(input, "");
    let lines = re!(r"(?i)<(?:br|/p|/div)\s*/?>").replace_all(&safe, "\n");
    let body = re!(r"<[^>]*>").replace_all(&lines, "");
    let result = body
        .replace("&nbsp;", " ")
        .replace("&#160;", " ")
        .replace('\r', "");
    cut(result.trim(), limit).into()
}

fn timestamp(raw: &str) -> i64 {
    DateTime::parse_from_rfc3339(raw)
        .or_else(|_| DateTime::parse_from_rfc2822(raw))
        .map(|v| v.timestamp_millis())
        .unwrap_or(i64::MIN)
}

fn feed_links<'a, 'b>(node: Node<'a, 'b>) -> impl Iterator<Item = Node<'a, 'b>> {
    node.children()
        .filter(|n| n.is_element() && n.tag_name().name() == "link")
}

pub(crate) fn feed(
    address: &Url,
    source: &str,
    data: &[u8],
    mime: &str,
    now: i64,
    honor_self: bool,
    previous: Option<&Url>,
) -> Result<Feed, String> {
    let raw = decode(data, mime, false)?;
    let document = Document::parse_with_options(
        &raw,
        ParsingOptions {
            allow_dtd: false,
            nodes_limit: 100_000,
            ..ParsingOptions::default()
        },
    )
    .map_err(|_| "该地址没有返回可读取的 RSS 或 Atom。".to_string())?;
    let root = document.root_element();
    let entry_name = match root.tag_name().name() {
        "feed" => "entry",
        "rss" | "RDF" => "item",
        _ => return Err("该地址没有返回 RSS 或 Atom。".into()),
    };
    let channel = child(root, "channel").unwrap_or(root);
    let resolved = honor_self
        .then(|| {
            feed_links(channel)
                .find(|v| v.attribute("rel") == Some("self"))
                .and_then(|n| same_site(address, address, n.attribute("href")?))
        })
        .flatten()
        .unwrap_or_else(|| address.clone());
    let identity = previous.unwrap_or(&resolved);
    let title = plain(&first(channel, &["title"]), 240);
    let origin = if title.is_empty() {
        address.host_str().unwrap_or_default()
    } else {
        &title
    };
    let mut entries = Vec::new();
    for element in root
        .descendants()
        .filter(|n| n.is_element() && n.tag_name().name() == entry_name)
        .take(40)
    {
        let headline = plain(&first(element, &["title"]), 1000);
        let summary = plain(
            &first(element, &["description", "summary", "content"]),
            11000,
        );
        let target = feed_links(element)
            .filter(|n| matches!(n.attribute("rel"), None | Some("" | "alternate")))
            .find_map(|n| {
                let value = n
                    .attribute("href")
                    .filter(|s| !s.trim().is_empty())
                    .map(str::to_owned)
                    .unwrap_or_else(|| text(n));
                link(address, &value)
            });
        let url = target.as_ref().map(Url::as_str).unwrap_or_default();
        if headline.is_empty() && summary.is_empty() && url.is_empty() {
            continue;
        }
        let explicit_id = first(element, &["guid", "id"]);
        let stable = if !explicit_id.is_empty() {
            explicit_id.as_str()
        } else if !url.is_empty() {
            url
        } else {
            &headline
        };
        let published = timestamp(&first(element, &["pubDate", "published", "date"]));
        let revised = timestamp(&first(element, &["updated", "modified"]));
        let latest = now.saturating_add(TWO_DAYS);
        let stamp = if revised <= latest && revised >= published {
            revised
        } else {
            published
        };
        let dated = stamp > 0 && stamp <= latest;
        let canonical = link_key(url);
        let publisher = if canonical.is_some()
            && target
                .as_ref()
                .is_some_and(|v| v.origin() == resolved.origin())
        {
            resolved.origin().ascii_serialization()
        } else {
            String::new()
        };
        let reference = if explicit_id.is_empty() {
            canonical.unwrap_or_default()
        } else {
            explicit_id.clone()
        };
        let reference = if reference.is_empty() {
            reference
        } else {
            key(&format!("{identity}\n{reference}"))
        };
        let mut body = format!("{headline}\n{summary}");
        if !url.is_empty() {
            body.push('\n');
            body.push_str(url)
        }
        let mut raw_key = format!("feed:{identity}\n{stable}\n{body}");
        if dated && stamp == revised && revised != published {
            raw_key.push_str(&format!("\nrevision:{stamp}"))
        }
        let extra = Fields::from([
            ("webAddress".into(), source.into()),
            ("reference".into(), reference),
            ("publisher".into(), publisher.clone()),
            ("dated".into(), dated.to_string()),
        ]);
        let evidence = Evidence {
            channel: "WEB".into(),
            origin: origin.into(),
            body,
            time: if dated { stamp } else { now },
            link: url.to_owned(),
            key: raw_key,
            ..Evidence::default()
        };
        let article = target.filter(|v| {
            dated
                && !publisher.is_empty()
                && !headline.is_empty()
                && v.fragment().is_none()
                && v.as_str().len() <= 2048
        });
        entries.push(Entry {
            input: Input {
                evidence,
                extra,
                ..Input::default()
            },
            article,
        });
    }
    Ok(Feed {
        address: resolved,
        title,
        entries,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    const ADDRESS: &str = "https://university.example.org/news/feed";
    const NOW: i64 = 1_800_000_000_000;
    fn parse(raw: &str) -> Feed {
        feed(
            &Url::parse(ADDRESS).unwrap(),
            ADDRESS,
            raw.as_bytes(),
            "",
            NOW,
            true,
            None,
        )
        .unwrap()
    }
    #[test]
    fn atom_updates_preserve_id_and_article_authority() {
        let xml = r#"<feed xmlns="http://www.w3.org/2005/Atom"><title>校报</title>
        <link rel="self" href="/rss"/><entry><id>published-17</id><title>通知</title>
        <link rel="related" href="/bad"/><link href="/a?utm_source=feed"/>
        <published>2026-12-01T00:00:00Z</published><updated>2026-12-03T00:00:00Z</updated>
        <summary type="html">&lt;p&gt;第一行&lt;br/&gt;第二行&lt;/p&gt;</summary></entry></feed>"#;
        let data = parse(xml);
        assert_eq!(data.address.as_str(), "https://university.example.org/rss");
        let e = &data.entries[0];
        assert_eq!(
            e.reference(),
            key("https://university.example.org/rss\npublished-17")
        );
        assert_eq!(e.get("dated"), "true");
        assert_eq!(e.input.evidence.origin, "校报");
        assert_eq!(e.page_key().unwrap(), "https://university.example.org/a");
        assert!(e.raw_key().contains("\nrevision:"));
        assert_eq!(
            e.input.evidence.body,
            "通知\n第一行\n第二行\nhttps://university.example.org/a?utm_source=feed"
        );
    }
    #[test]
    fn rss_rejects_untrusted_self_or_unusable_links() {
        let data = parse(
            r#"<rss><channel><title>  Notices </title><link rel="self" href="https://else.example.net/rss"/>
            <item><guid>id</guid><title>报名</title><description><![CDATA[<p>Hello&nbsp;there</p><script>skip()</script>]]></description>
            <link>https://else.example.net/events/5</link><pubDate>Fri, 04 Dec 2026 00:00:00 GMT</pubDate></item>
            <item><title>未标注日期</title><link>/post</link></item>
            <item><link>javascript:alert(1)</link></item><item><title>数据</title><link>http://example.org/a</link></item>
            </channel></rss>"#,
        );
        assert_eq!(data.address.as_str(), ADDRESS);
        assert_eq!(data.entries.len(), 3);
        let e = &data.entries[0];
        assert!(e.article.is_none());
        assert_eq!(e.get("publisher"), "");
        assert_eq!(e.get("dated"), "true");
        assert_eq!(
            e.input.evidence.body,
            "报名\nHello there\nhttps://else.example.net/events/5"
        );
        assert_eq!(data.entries[1].get("dated"), "false");
        assert_eq!(data.entries[1].input.evidence.time, NOW);
        assert!(data.entries[2].input.evidence.link.is_empty());
    }
    #[test]
    fn rejects_doctype_external_entities_and_caps_entries() {
        let attack = r#"<!DOCTYPE rss [<!ENTITY x SYSTEM "file:///fixture">]><rss><channel><title>&x;</title></channel></rss>"#;
        assert!(feed(
            &Url::parse(ADDRESS).unwrap(),
            ADDRESS,
            attack.as_bytes(),
            "",
            NOW,
            true,
            None
        )
        .is_err());
        let xml = format!(
            "<rss><channel>{}</channel></rss>",
            "<item><title>Example</title></item>".repeat(80)
        );
        assert_eq!(parse(&xml).entries.len(), 40);
    }
    #[test]
    fn rdf_and_legacy_encoding() {
        let raw = r#"<?xml version="1.0" encoding="GBK"?><rdf:RDF xmlns:rdf="urn:rdf"><channel><title>课程</title></channel><item><title>详细公告</title></item></rdf:RDF>"#;
        let (bytes, _, _) = encoding_rs::GBK.encode(raw);
        let data = feed(
            &Url::parse(ADDRESS).unwrap(),
            ADDRESS,
            &bytes,
            "",
            NOW,
            true,
            None,
        )
        .unwrap();
        assert_eq!(data.title, "课程");
        assert_eq!(data.entries[0].heading(), "详细公告");
    }
}
