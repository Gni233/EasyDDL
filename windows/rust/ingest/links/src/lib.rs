//! Shared pure validators for action links and local approval originals.
//! Parsing does not launch a browser or communicate with an app.
use chrono::{DateTime, Local, NaiveDateTime};
use std::borrow::Cow;
use std::collections::{BTreeMap, BTreeSet};
use url::Url;

macro_rules! re {
    ($pattern:expr) => {{
        static PATTERN: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
            regex::Regex::new($pattern).expect("literal regular expression")
        });
        &*PATTERN
    }};
}

pub fn urls() -> &'static regex::Regex {
    re!(r#"(?i)https://[^\s\p{Z}<>“”"，。；、！？]+"#)
}

pub fn without_links(body: &str) -> Cow<'_, str> {
    urls().replace_all(body, " ")
}

pub fn cleaned_url(raw: &str) -> &str {
    raw.trim_end_matches(['）', ')', ']', '】', '}', '>', '.', ',', ';', '!', '?'])
}

pub fn https(link: &str) -> Option<Url> {
    if link.len() < 9
        || link.encode_utf16().count() > 4096
        || link.chars().any(|c| {
            c.is_whitespace()
                || c.is_control()
                || matches!(
                    c,
                    '\\' | '<' | '>' | '"' | '{' | '}' | '|' | '\u{0060}' | '^'
                )
        })
    {
        return None;
    }
    let raw = link.get(..8)?;
    if !raw.eq_ignore_ascii_case("https://") {
        return None;
    }
    let host = link[8..].split(['/', '#', '?']).next()?;
    if host.is_empty() || !host.is_ascii() || host.contains(['@', '_', '%']) {
        return None;
    }
    if link.match_indices('%').any(|(at, _)| {
        !link
            .as_bytes()
            .get(at + 1..at + 3)
            .is_some_and(|pair| pair.iter().all(u8::is_ascii_hexdigit))
    }) || link.matches('#').count() > 1
    {
        return None;
    }
    let parsed = Url::parse(link).ok()?;
    if parsed.host_str().is_none() || !parsed.username().is_empty() || parsed.password().is_some() {
        return None;
    }
    Some(parsed)
}

pub fn origin(link: &str) -> String {
    https(link)
        .map(|u| u.origin().ascii_serialization())
        .unwrap_or_default()
}

/// Canonical action identity. Keep query order, duplicate parameters and fragments.
/// A bare homepage cannot establish that two notices describe the same action.
pub fn link_key(link: &str) -> Option<String> {
    let parsed = https(link)?;
    // Url parses and validates the authority. Preserve Java URI.getRawPath,
    // getRawQuery and getRawFragment verbatim for cross-device action keys.
    let (path, raw_query, fragment) = raw_fields(link)?;
    let query = raw_query.split('&').filter(|v| {
        let name = v.split('=').next().unwrap_or_default();
        !re!(r"(?i)^(?:utm_(?:source|medium|campaign|term|content|id|source_platform|creative_format|marketing_tactic)|gclid|fbclid|msclkid)$").is_match(name)
    }).collect::<Vec<_>>().join("&");
    if matches!(path, "" | "/") && query.is_empty() && fragment.is_empty() {
        return None;
    }
    let mut key = parsed.origin().ascii_serialization();
    key.push_str(if path.is_empty() { "/" } else { path });
    if !query.is_empty() {
        key.push('?');
        key.push_str(&query);
    }
    if !fragment.is_empty() {
        key.push('#');
        key.push_str(fragment);
    }
    Some(key)
}

fn raw_fields(link: &str) -> Option<(&str, &str, &str)> {
    let raw = link.split_once("://")?.1;
    let rest = &raw[raw.find(['/', '?', '#']).unwrap_or(raw.len())..];
    let (rest, fragment) = rest.split_once('#').unwrap_or((rest, ""));
    let (path, query) = rest.split_once('?').unwrap_or((rest, ""));
    Some((path, query, fragment))
}

pub fn signup_key(link: &str) -> Option<String> {
    let (path, _, _) = raw_fields(link)?;
    if re!(r"(?i)\.(?:pdf|docx?|xlsx?|pptx?|zip|rar|png|jpe?g)$").is_match(path) {
        return None;
    }
    let key = link_key(link)?;
    (key.contains(['?', '#']) || re!(r"/[^/]+/[^/]+/?$|[0-9]").is_match(path)).then_some(key)
}

pub fn links(body: &str) -> impl Iterator<Item = &str> {
    urls()
        .find_iter(body)
        .map(|m| cleaned_url(m.as_str()))
        .filter(|s| https(s).is_some())
}

pub fn signup_links(body: &str) -> Vec<String> {
    let mut found = BTreeSet::new();
    let mut addresses = Vec::new();
    for pair in re!(r#"(?i)(?:^|[\r\n。；;，,])\s*(?:请\s*)?(?:(?:点此|点击(?:此处|这里)?)\s*)?(?:在线|线上|本次|活动)?(?:报名|登记|注册)(?:入口|链接|表单|地址|网址|页面|表)?\s*(?:[:：]\s*|[\r\n]+\s*|[ \t]+)(https://[^\s\p{Z}<>“”"，。；、！？]+)"#).captures_iter(body) {
        let address = cleaned_url(&pair[1]);
        if signup_key(address).is_some_and(|k|found.insert(k)) {
            addresses.push(address.to_owned());
        }
    }
    addresses
}

const FEISHU: &str = "cli_9cb844403dbb9108";
const LARK: &str = "cli_9c7cc8a9a9edd105";
const ROUTE: &str = "/client/mini_program/open";

pub fn approval_instance(address: &str) -> Option<String> {
    if address.len() > 2048 {
        return None;
    }
    let url = https(address)?;
    if url.host_str() != Some("applink.feishu.cn")
        || url.path() != ROUTE
        || url.port_or_known_default() != Some(443)
        || url.fragment().is_some()
    {
        return None;
    }
    let query = url.query()?;
    let raw = address.split_once('?')?.0;
    if !raw.ends_with(ROUTE) || raw.get(8..)?.split_once('/')?.1 != &ROUTE[1..] {
        return None;
    }
    let mut fields = BTreeMap::new();
    for part in query.split('&') {
        let (key, _) = part.split_once('=')?;
        if !matches!(key, "appId" | "path" | "mode" | "width" | "height") {
            return None;
        }
    }
    for (k, v) in url.query_pairs() {
        if fields.insert(k.into_owned(), v.into_owned()).is_some() {
            return None;
        }
    }
    let brand = fields.get("appId")?.as_str();
    if !matches!(brand, FEISHU | LARK) {
        return None;
    }
    if fields
        .get("mode")
        .is_some_and(|s| !matches!(s.as_str(), "appCenter" | "sidebar-semi"))
    {
        return None;
    }
    for field in ["width", "height"] {
        if fields
            .get(field)
            .is_some_and(|v| !re!(r"^[1-9][0-9]{0,3}$").is_match(v))
        {
            return None;
        }
    }
    let path = fields.get("path")?;
    let cap=re!(r"^(?:pages/detail/index|pc/pages/in-process/index)\?instanceId=([1-9][0-9]{0,19}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})$").captures(path)?;
    Some(format!("{brand}/{}", cap[1].to_ascii_lowercase()))
}

fn completion(value: &str) -> Option<i64> {
    if re!(r"^[1-9][0-9]{12}$").is_match(value) {
        return value.parse().ok();
    }
    if value.contains('T') {
        return DateTime::parse_from_rfc3339(value)
            .ok()
            .map(|d| d.timestamp_millis());
    }
    if !re!(r"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}(?::\d{2})?$").is_match(value) {
        return None;
    }
    NaiveDateTime::parse_from_str(
        value,
        if value.len() == 16 {
            "%Y-%m-%d %H:%M"
        } else {
            "%Y-%m-%d %H:%M:%S"
        },
    )
    .ok()?
    .and_local_timezone(Local)
    .single()
    .map(|t| t.timestamp_millis())
}

#[derive(Debug, PartialEq, Eq)]
pub struct Notice {
    pub id: String,
    pub completed: Option<i64>,
}

pub fn notice(body: &str) -> Option<Notice> {
    if body.encode_utf16().count() > 12000 {
        return None;
    }
    let lines: Vec<_> = body
        .split(['\r', '\n'])
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .take(6)
        .collect();
    if !(3..=5).contains(&lines.len()) {
        return None;
    }
    let brand = match lines[0] {
        "飞书审批通知" => FEISHU,
        "Lark 审批通知" => LARK,
        _ => return None,
    };
    let mut fields = BTreeMap::new();
    for line in &lines[1..] {
        let (name, value) = line.split_once([':', '：'])?;
        let key = name.trim();
        let value = value.trim();
        if value.is_empty()
            || !matches!(
                key,
                "审批实例状态" | "审批详情" | "审批完成时间" | "审批事项"
            )
            || fields.insert(key, value).is_some()
        {
            return None;
        }
    }
    if fields.get("审批事项").is_some_and(|s| {
        s.encode_utf16().count() > 120
            || s.contains("://")
            || re!(r"(?i)转发|转述|引用|聊天记录|群聊|转寄|转载|forwarded|[\p{Cc}\p{Cf}]")
                .is_match(s)
    }) {
        return None;
    }
    let id = approval_instance(fields.get("审批详情")?)?;
    if !id.starts_with(brand) {
        return None;
    }
    let completed = match *fields.get("审批实例状态")? {
        "PENDING" | "待审批" | "审批中" if !fields.contains_key("审批完成时间") => None,
        "APPROVED" | "已通过" | "审批通过" => Some(completion(fields.get("审批完成时间")?)?),
        _ => return None,
    };
    Some(Notice { id, completed })
}

/// Identity only, without authorizing the status. Consumers must independently
/// check source and observation time before accepting a completion.
pub fn approval_identity(body: &str) -> Option<String> {
    let parsed = notice(body)?;
    if parsed.completed.is_some_and(|at| at <= 0) {
        return None;
    }
    Some(parsed.id)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identity_preserves_java_raw_components() {
        assert_eq!(
            link_key("https://Example.edu:443/a/../讲座/%2f?utm_campaign=a&主题=实验&f=%2F#片段")
                .as_deref(),
            Some("https://example.edu/a/../讲座/%2f?主题=实验&f=%2F#片段")
        );
        assert_eq!(
            link_key("https://a.test?uid=22").as_deref(),
            Some("https://a.test/?uid=22")
        );
        for invalid in [
            "https://foo_bar.test/id",
            "https://a.test/%2",
            "https://a.test/%%",
            "https://名.test/abc",
            "https://a.test/a#b#c",
        ] {
            assert!(link_key(invalid).is_none());
        }
    }
    const LINK:&str="https://applink.feishu.cn/client/mini_program/open?appId=cli_9cb844403dbb9108&path=pages%2Fdetail%2Findex%3FinstanceId%3D234";
    #[test]
    fn strict_single_instance_and_status() {
        let text = format!("飞书审批通知\n审批实例状态：待审批\n审批详情：{LINK}");
        assert_eq!(notice(&text).unwrap().id, format!("{FEISHU}/234"));
        assert_eq!(
            approval_instance(LINK),
            approval_instance(&LINK.replace("pages%2Fdetail", "pc%2Fpages%2Fin-process"))
        );
        for invalid in [
            text.replace("待审批", "审批通过"),
            text.replace("飞书审批通知", "同事转发"),
            format!("{text}\n审批事项：转发给大家"),
            format!("{text}&appId={FEISHU}"),
            text.replace(".cn/", ".cn.test/"),
            text.replace("234", "0"),
            format!("{text}\n审批详情：{LINK}"),
        ] {
            assert!(notice(&invalid).is_none(), "{invalid}");
        }
        assert_eq!(
            completion("2026-12-01T09:00:00+08:00"),
            completion("2026-12-01T01:00:00Z")
        );
    }
}
