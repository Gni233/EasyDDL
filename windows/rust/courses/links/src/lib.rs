//! Course identities shared with the Android records and the Windows bridge.
//!
//! A URL can contain expiring, private query parameters. Only the structural
//! identifiers below survive in a saved work link. Assignment keys intentionally
//! retain the original "clazzid" spelling for compatibility with saved hashes.

mod identity;
mod roster;

pub use identity::*;
pub use roster::{compact, group_key, Card, Roster};

use percent_encoding::percent_decode_str;
use sha2::{Digest, Sha256};
use url::Url;

pub const CHAOXING: &str = "https://i.chaoxing.com/";
pub const UCAS: &str = "https://sep.ucas.ac.cn/d_index/Z2tkenhfbG9jYWw=/";
pub const UCAS_CATALOG: &str = "https://mooc.ucas.edu.cn/courselist/mycourse";
pub const ACTIVE_PROVIDERS: &[Provider] = &[Provider::Ucas];

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Provider {
    Ucas,
    Chaoxing,
}

impl Provider {
    pub const ALL: [Self; 2] = [Self::Ucas, Self::Chaoxing];

    pub fn parse(value: &str) -> Option<Self> {
        match value {
            "UCAS" => Some(Self::Ucas),
            "CHAOXING" => Some(Self::Chaoxing),
            _ => None,
        }
    }
    pub fn name(self) -> &'static str {
        match self {
            Self::Ucas => "UCAS",
            Self::Chaoxing => "CHAOXING",
        }
    }
    pub fn label(self) -> &'static str {
        match self {
            Self::Ucas => "国科大在线",
            Self::Chaoxing => "学习通",
        }
    }
    pub fn login(self) -> &'static str {
        match self {
            Self::Ucas => UCAS,
            Self::Chaoxing => CHAOXING,
        }
    }
    pub fn catalog(self) -> &'static str {
        match self {
            Self::Ucas => UCAS_CATALOG,
            Self::Chaoxing => CHAOXING,
        }
    }
    pub fn active(self) -> bool {
        ACTIVE_PROVIDERS.contains(&self)
    }
    pub fn accepts(self, address: &str) -> bool {
        course_url(address).is_some_and(|url| provider(&url) == self)
    }
    pub fn for_assignment(address: &str) -> Option<Self> {
        assignment_address(address)?;
        Some(provider(&course_url(address)?))
    }
}

fn provider(url: &Url) -> Provider {
    let host = url.host_str().unwrap_or_default();
    if sep_host(host) || host.ends_with(".ucas.edu.cn") {
        Provider::Ucas
    } else {
        Provider::Chaoxing
    }
}

pub fn hash(value: &str) -> String {
    format!("{:x}", Sha256::digest(value.as_bytes()))
}

pub fn valid_hash(key: &str) -> bool {
    key.len() == 64
        && key
            .bytes()
            .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

pub fn valid_id(value: &str) -> bool {
    (1..=100).contains(&value.len())
        && value
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'-' | b'_'))
}

pub fn exact_class(target: &str) -> bool {
    target
        .split_once('/')
        .is_some_and(|(course, class)| valid_id(course) && valid_id(class))
}

pub fn matches_class(target: &str, observed: &str) -> bool {
    if let Some(current) = target.strip_prefix('@') {
        return current == observed;
    }
    !target.is_empty()
        && !observed.is_empty()
        && (target == observed
            || target
                .split_once('/')
                .is_some_and(|(course, _)| course == observed)
            || observed
                .split_once('/')
                .is_some_and(|(course, _)| course == target))
}

fn sep_host(host: &str) -> bool {
    matches!(host, "sep.ucas.ac.cn" | "sep.ucas.edu.cn")
}

fn course_host(host: &str) -> bool {
    matches!(
        host,
        "chaoxing.com" | "mooc.ucas.edu.cn" | "mooc.mooc.ucas.edu.cn" | "passport.mooc.ucas.edu.cn"
    ) || host.ends_with(".chaoxing.com")
        || sep_host(host)
}

/// Strict HTTP/HTTPS URL parser. Callers still check the scheme and host.
pub fn parse_url(address: &str) -> Option<Url> {
    // url::Url accepts and normalizes malformed authority syntax, whitespace,
    // backslashes and embedded credentials. Require the original authority too.
    if address.len() > 16_384
        || address.encode_utf16().count() > 4096
        || address.chars().any(|ch| {
            ch.is_control()
                || ch.is_whitespace()
                || matches!(
                    ch,
                    '\\' | '<' | '>' | '"' | '{' | '}' | '|' | '^' | '\u{60}'
                )
        })
    {
        return None;
    }
    let (_, tail) = address.split_once("://")?;
    let authority = tail.split(['/', '?', '#']).next()?;
    if authority.is_empty()
        || !authority
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'-' | b':'))
    {
        return None;
    }
    let url = Url::parse(address).ok()?;
    if !matches!(url.scheme(), "http" | "https")
        || url.port().is_some()
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return None;
    }
    let host = url.host_str()?;
    if host
        .split('.')
        .any(|label| label.is_empty() || label.starts_with('-') || label.ends_with('-'))
        || !authority.split(':').next()?.eq_ignore_ascii_case(host)
    {
        return None;
    }
    let bytes = address.as_bytes();
    for (i, b) in bytes.iter().enumerate() {
        if *b == b'%'
            && !(bytes.get(i + 1).is_some_and(u8::is_ascii_hexdigit)
                && bytes.get(i + 2).is_some_and(u8::is_ascii_hexdigit))
        {
            return None;
        }
    }
    Some(url)
}

fn course_url(address: &str) -> Option<Url> {
    let url = parse_url(address)?;
    (url.scheme() == "https" && course_host(url.host_str()?)).then_some(url)
}

fn decoded_path(url: &Url) -> String {
    percent_decode_str(url.path())
        .decode_utf8_lossy()
        .to_ascii_lowercase()
}

fn auth_url(url: &Url) -> bool {
    let host = url.host_str().unwrap_or_default();
    let prefix = host.split('.').next().unwrap_or_default();
    if sep_host(host)
        || matches!(prefix, "sso" | "cas")
        || prefix
            .strip_prefix("passport")
            .is_some_and(|s| s.bytes().all(|c| c.is_ascii_digit()))
    {
        return true;
    }
    let path = decoded_path(url);
    ["login", "signin", "passport", "captcha"]
        .iter()
        .any(|s| path.contains(s))
}

pub fn course_page(address: &str) -> bool {
    course_url(address).is_some()
}
pub fn authentication_page(address: &str) -> bool {
    course_url(address).is_some_and(|u| auth_url(&u))
}
pub fn study_page(address: &str) -> bool {
    course_url(address).is_some_and(|u| !auth_url(&u))
}
pub fn campus_portal(address: &str) -> bool {
    course_url(address).is_some_and(|u| u.host_str().is_some_and(sep_host))
}

pub fn secure_course_target(address: &str) -> Option<String> {
    if course_page(address) {
        return Some(address.into());
    }
    let mut url = parse_url(address)?;
    if url.host_str()? == "ecourse.ucas.ac.cn" {
        url.set_host(Some("mooc.ucas.edu.cn")).ok()?;
    }
    url.set_scheme("https").ok()?;
    course_host(url.host_str()?).then(|| url.to_string())
}

pub fn campus_handoff(current: &str, address: &str) -> Option<String> {
    let target = secure_course_target(address)?;
    (campus_portal(current) && Provider::Ucas.accepts(&target) && !campus_portal(&target))
        .then_some(target)
}

fn path_matches(url: &Url, dirs: &[&str], pages: &[&str]) -> bool {
    if auth_url(url) {
        return false;
    }
    let path = decoded_path(url);
    let mut it = path.split('/').peekable();
    while let Some(part) = it.next() {
        if dirs.contains(&part)
            && it
                .peek()
                .is_some_and(|next| pages.contains(&next.split('.').next().unwrap_or_default()))
        {
            return true;
        }
    }
    false
}

pub fn assignment_list(address: &str) -> bool {
    course_url(address).is_some_and(|u| {
        path_matches(
            &u,
            &["work", "homework"],
            &[
                "studentworklist",
                "worklist",
                "work-list",
                "getworklist",
                "listwork",
                "list",
            ],
        )
    })
}

pub fn same_assignment_list(reference: &str, observed: &str) -> bool {
    if !assignment_list(reference) || !assignment_list(observed) {
        return false;
    }
    course_url(reference)
        .zip(course_url(observed))
        .is_some_and(|(l, r)| l.host_str() == r.host_str() && l.path() == r.path())
}

pub fn catalog_page(address: &str) -> bool {
    course_url(address)
        .is_some_and(|u| path_matches(&u, &["courselist"], &["mycourse", "courselist"]))
}

pub fn ucas_course_home(address: &str) -> bool {
    course_url(address).is_some_and(|u| {
        u.host_str() == Some("mooc.ucas.edu.cn") && matches!(u.path(), "/portal" | "/portal/")
    })
}
