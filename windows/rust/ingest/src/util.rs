use chrono::{DateTime, Local, Months, NaiveDate};
pub(crate) use easyddl_action_links::{cleaned_url, https, links, origin, urls, without_links};
pub use easyddl_action_links::{link_key, signup_key, signup_links};
use easyddl_course_links::{assignment_key, assignment_match, distinct_assignments};
use easyddl_domain::{Evidence, Fields, Input};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use unicode_normalization::UnicodeNormalization;

pub(crate) const ARTICLE_SUFFIX: &str = " · 公告正文";
pub(crate) const SCHEDULE_SUFFIX: &str = " · 日程正文";

pub(crate) fn chat(channel: &str) -> bool {
    matches!(channel, "QQ" | "WECHAT")
}

pub(crate) fn normalize(s: &str) -> String {
    s.trim().nfkc().flat_map(char::to_lowercase).collect()
}

pub(crate) fn compact(s: &str) -> String {
    normalize(s)
        .chars()
        .filter(|c| c.is_alphanumeric())
        .collect()
}

pub(crate) fn digest(s: &str) -> String {
    hex::encode(Sha256::digest(s.as_bytes()))
}

pub(crate) fn valid_hex(key: &str) -> bool {
    key.len() == 64
        && key
            .bytes()
            .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

/// Limit by Java UTF-16 length without splitting a surrogate pair.
pub(crate) fn limited(s: &str, limit: usize) -> &str {
    let mut remaining = limit;
    for (i, c) in s.char_indices() {
        if c.len_utf16() > remaining {
            return &s[..i];
        }
        remaining -= c.len_utf16();
    }
    s
}

pub(crate) fn title_limit(s: &str) -> String {
    let short = limited(s.trim(), 72);
    if short == s.trim() {
        short.to_owned()
    } else {
        format!("{}…", limited(short, 71))
    }
}

pub(crate) fn day(at: i64) -> Option<NaiveDate> {
    Some(
        DateTime::from_timestamp_millis(at)?
            .with_timezone(&Local)
            .date_naive(),
    )
}

pub(crate) fn cutoff(now: i64) -> i64 {
    day(now)
        .and_then(|d| d.checked_sub_months(Months::new(4)))
        .and_then(|d| d.and_hms_opt(0, 0, 0))
        .and_then(|d| d.and_local_timezone(Local).earliest())
        .map(|d| d.timestamp_millis())
        .unwrap_or(i64::MIN)
}

pub(crate) fn get<'a>(fields: &'a Fields, name: &str) -> &'a str {
    fields.get(name).map(String::as_str).unwrap_or_default()
}

pub(crate) fn flag(fields: &Fields, name: &str) -> bool {
    get(fields, name).eq_ignore_ascii_case("true")
}

pub fn assignment_links(body: &str) -> Vec<String> {
    let mut keys = vec![];
    let mut originals = BTreeMap::new();
    for url in links(body) {
        if let Some(key) = assignment_key(url) {
            if !originals.contains_key(&key) {
                originals.insert(key.clone(), url);
                keys.push(key);
            }
        }
    }
    distinct_assignments(&keys)
        .iter()
        .filter_map(|k| originals.get(k).map(|s| s.to_string()))
        .collect()
}

pub fn same_work_link(a: &str, b: &str) -> bool {
    match (assignment_key(a), assignment_key(b)) {
        (Some(a), Some(b)) => assignment_match(&a, &b) == 2,
        _ => false,
    }
}

pub fn receipts(provenance: &str, time: i64) -> BTreeMap<String, i64> {
    provenance
        .lines()
        .filter_map(|line| {
            let (key, at) = match line.split_once(':') {
                Some((key, stamp)) => (key, stamp.parse::<i64>().ok()?),
                None => (line, time),
            };
            valid_hex(key).then(|| (key.to_owned(), at))
        })
        .collect()
}

pub(crate) fn with_receipt(evidence: &mut Evidence, key: &str, time: i64) -> bool {
    if !valid_hex(key) || evidence.approximate {
        return false;
    }
    let mut prior = receipts(&evidence.provenance, evidence.time);
    if prior.contains_key(key) {
        return false;
    }
    prior.insert(key.into(), time);
    evidence.provenance = prior
        .into_iter()
        .map(|(k, t)| format!("{k}:{t}"))
        .collect::<Vec<_>>()
        .join("\n");
    true
}

pub(crate) fn evidence_key(input: &Input) -> String {
    let e = &input.evidence;
    let scope = if input.sample { "sample:" } else { "live:" };
    if !e.key.is_empty() {
        return digest(&format!("{scope}{}", e.key));
    }
    let date = day(e.time).map(|d| d.to_string()).unwrap_or_default();
    digest(&format!(
        "{scope}{}\n{}\n{date}\n{}",
        e.channel,
        limited(e.origin.trim(), 240),
        limited(e.body.trim(), 12000)
    ))
}

pub(crate) fn history_key(
    protocol: &str,
    origin: &str,
    body: &str,
    time: i64,
    legacy: bool,
) -> String {
    // Java's default \s in ChatHistory covers only ASCII whitespace.
    let whitespace = re!(r"[ \t\n\x0b\x0c\r]+");
    let group = whitespace.replace_all(origin, "");
    if legacy {
        format!(
            "{protocol}:{group}\n{time}\n{}",
            whitespace.replace_all(body, "")
        )
    } else {
        format!(
            "{protocol}:2:{group}\n{time}\n{}",
            whitespace.replace_all(body.trim(), " ")
        )
    }
}

pub(crate) fn history(key: &str) -> Option<&'static str> {
    ["qq-history", "wechat-copy"]
        .into_iter()
        .find(|prefix| key.strip_prefix(prefix).is_some_and(|p| p.starts_with(':')))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn action_keys_keep_meaning_and_exclude_ambiguous_links() {
        assert_eq!(
            link_key("https://EXAMPLE.com:443/app?a=1&utm_source=a&b=2#section").as_deref(),
            Some("https://example.com/app?a=1&b=2#section")
        );
        for address in [
            "http://a.test/z",
            "file:///system",
            "https://a.test",
            "https://a.test/?fbclid=2",
            "https://user@a.test/id",
            "https://@a.test/id",
            "https://a.test/\\user",
        ] {
            assert!(link_key(address).is_none(), "{address}");
        }
        assert!(signup_key("https://example.com/submit").is_none());
        assert!(signup_key("https://example.com/reg/4.pdf").is_none());
        assert!(signup_key("https://example.com/reg/4").is_some());
        assert_eq!(
            links("报名入口：https://example.com/reg/4）。").next(),
            Some("https://example.com/reg/4")
        );
    }

    #[test]
    fn provenance_retains_first_receipt_and_skips_malformed_rows() {
        let a = digest("a");
        let b = digest("b");
        let mut evidence = Evidence {
            time: 13,
            provenance: format!("junk:4\n{a}\n{b}:x"),
            ..Default::default()
        };
        assert!(!with_receipt(&mut evidence, &a, 15));
        assert!(with_receipt(&mut evidence, &b, 16));
        assert_eq!(
            receipts(&evidence.provenance, 13),
            BTreeMap::from([(a, 13), (b, 16)])
        );
    }

    #[test]
    fn never_split_utf8_or_surrogate_pairs() {
        assert_eq!(limited("甲🙂乙", 2), "甲");
        assert_eq!(limited("甲🙂乙", 3), "甲🙂");
        assert_eq!(normalize(" ＡＢＣ（１２） "), "abc(12)");
    }
}
