//! Fetch only same-origin HTTPS. Validate resolved sockets in the resolver used
//! by the actual connector so a second DNS lookup cannot change the destination.
use crate::{shorten, MAX_BYTES, TOO_BIG};
use std::net::IpAddr;
use std::time::{Duration, Instant};
use ureq::config::Config;
use ureq::tls::{RootCerts, TlsConfig, TlsProvider};
use ureq::unversioned::{
    resolver::{DefaultResolver, ResolvedSocketAddrs, Resolver},
    transport::{DefaultConnector, NextTimeout},
};
use url::{Host, Url};

const BAD_ADDRESS: &str = "请输入不含账号和锚点的 HTTPS 网页源地址。";
const NON_PUBLIC: &str = "网页源需要使用公开 HTTPS 地址。";
const TIMEOUT: &str = "读取超时。";
const NETWORK: &str = "暂时无法读取网页源。";
const CROSS_SITE: &str = "地址跳转到其他站点或非 HTTPS 页面，请填写最终的 HTTPS 地址。";
const LOOP: &str = "网页源跳转次数过多。";
const ACCEPT: &str = "application/rss+xml,application/atom+xml,application/xml,text/xml,text/calendar,text/html,application/xhtml+xml";

fn public_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => {
            let [a, b, c, _] = ip.octets();
            !matches!(
                (a, b, c),
                (0 | 10 | 127 | 224..=255, _, _)
                    | (100, 64..=127, _)
                    | (169, 254, _)
                    | (172, 16..=31, _)
                    | (192, 0, 0 | 2)
                    | (192, 88, 99)
                    | (192, 168, _)
                    | (198, 18 | 19, _)
                    | (198, 51, 100)
                    | (203, 0, 113)
            )
        }
        IpAddr::V6(ip) => {
            let [a, b, ..] = ip.segments();
            matches!(a, 0x2000..=0x3fff)
                && !matches!((a, b), (0x2001, 0..=0x1ff | 0xdb8) | (0x2002 | 0x3fff, _))
        }
    }
}

fn public_host(url: &Url) -> bool {
    match url.host() {
        Some(Host::Domain(name)) => {
            let name = name.strip_suffix('.').unwrap_or(name);
            let suffix = name.rsplit('.').next().unwrap_or_default();
            name.len() <= 253
                && name.contains('.')
                && suffix.len() >= 2
                && !matches!(
                    suffix,
                    "localhost" | "local" | "internal" | "lan" | "home" | "corp" | "onion"
                )
                && !name.ends_with(".home.arpa")
                && name.split('.').all(|part| {
                    !part.is_empty()
                        && part.len() <= 63
                        && !part.starts_with('-')
                        && !part.ends_with('-')
                        && part.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-')
                })
        }
        Some(Host::Ipv4(ip)) => public_ip(ip.into()),
        Some(Host::Ipv6(ip)) => public_ip(ip.into()),
        None => false,
    }
}

fn unsafe_literal(value: &str) -> bool {
    value.chars().any(|c| {
        c.is_whitespace()
            || c.is_control()
            || matches!(c, '\\' | '<' | '>' | '"' | '\x60' | '{' | '}' | '|' | '^')
    }) || value.match_indices('%').any(|(index, _)| {
        !value
            .as_bytes()
            .get(index + 1..index + 3)
            .is_some_and(|pair| pair.iter().all(u8::is_ascii_hexdigit))
    })
}

pub(crate) fn source_url(input: &str) -> Result<Url, String> {
    let value = input.trim();
    let Some((scheme, rest)) = value.split_once("://") else {
        return Err(BAD_ADDRESS.into());
    };
    let authority = rest.split(['/', '?', '#']).next().unwrap_or_default();
    if !scheme.eq_ignore_ascii_case("https")
        || authority.is_empty()
        || authority.contains('@')
        || authority.contains('%')
        || authority.ends_with(':')
        || value.len() > 8192
        || value.encode_utf16().count() > 2048
        || unsafe_literal(value)
    {
        return Err(BAD_ADDRESS.into());
    }
    let url = Url::parse(value).map_err(|_| BAD_ADDRESS.to_string())?;
    if !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
        || url.port() == Some(0)
    {
        return Err(BAD_ADDRESS.into());
    }
    if !public_host(&url) {
        return Err(NON_PUBLIC.into());
    }
    Ok(url)
}

/// Validate locally. Keep the spelling of existing addresses for Java evidence
/// identities and scope hashes, including a missing trailing slash.
pub fn validate(address: &str) -> Result<String, String> {
    source_url(address)?;
    Ok(address.trim().to_owned())
}

pub(crate) fn verified_url(address: &str) -> Result<Url, String> {
    let url = source_url(address)?;
    if url.domain().is_none()
        || url.port().is_some()
        || url.domain().is_some_and(|d| d.ends_with('.'))
        || fixture_domain(&url)
    {
        return Err("网页建议需要使用公开 HTTPS 域名。".into());
    }
    Ok(url)
}

// Reserved test names remain usable with offline fixtures and migrated
// subscriptions but are never sent to a resolver by the HTTPS transport.
fn fixture_domain(url: &Url) -> bool {
    url.domain().is_some_and(|name| {
        matches!(
            name.trim_end_matches('.').rsplit('.').next(),
            Some("test" | "invalid" | "example")
        )
    })
}

pub fn label(address: &str) -> String {
    let Ok(url) = source_url(address) else {
        return "网页源".into();
    };
    let host = url.host_str().unwrap_or_default();
    let port = url.port().map(|p| format!(":{p}")).unwrap_or_default();
    let path = if url.path() == "/" { "" } else { url.path() };
    shorten(&format!("{host}{port}{path}"), 72)
}

pub(crate) fn link(base: &Url, raw: &str) -> Option<Url> {
    let raw = raw.trim();
    if raw.is_empty() || raw.len() > 4096 || unsafe_literal(raw) {
        return None;
    }
    if let Some(authority) = raw
        .strip_prefix("//")
        .or_else(|| raw.split_once("://").map(|(_, v)| v))
    {
        if authority.split(['/', '?', '#']).next()?.contains('@') {
            return None;
        }
    }
    let url = base.join(raw).ok()?;
    (url.scheme() == "https"
        && url.username().is_empty()
        && url.password().is_none()
        && url.as_str().len() <= 4096
        && url.port() != Some(0)
        && public_host(&url))
    .then_some(url)
}

pub(crate) fn same_site(site: &Url, base: &Url, raw: &str) -> Option<Url> {
    let result = link(base, raw)?;
    (result.origin() == site.origin()
        && result.fragment().is_none()
        && result.as_str().len() <= 2048)
        .then_some(result)
}

#[derive(Debug, Clone)]
pub(crate) struct Failure {
    pub message: String,
    pub status: u16,
    pub retryable: bool,
}

impl Failure {
    pub(crate) fn http(status: u16) -> Self {
        Self {
            message: format!("网页源返回 HTTP {status}。"),
            status,
            retryable: matches!(status, 408 | 429 | 500..=599),
        }
    }
    pub(crate) fn gone(&self) -> bool {
        matches!(self.status, 404 | 410)
    }
    pub(crate) fn transient(message: &str) -> Self {
        Self {
            message: message.to_owned(),
            status: 0,
            retryable: true,
        }
    }
}

impl From<String> for Failure {
    fn from(message: String) -> Self {
        Self {
            message,
            status: 0,
            retryable: false,
        }
    }
}
impl From<&str> for Failure {
    fn from(message: &str) -> Self {
        message.to_owned().into()
    }
}
impl From<ureq::Error> for Failure {
    fn from(err: ureq::Error) -> Self {
        use ureq::Error::*;
        match err {
            Tls(_) | NativeTls(_) | TlsRequired => "HTTPS 校验失败。".into(),
            StatusCode(status) => Self::http(status),
            Timeout(_) => Self::transient(TIMEOUT),
            HostNotFound => Self::transient("无法解析网页源域名。"),
            BodyExceedsLimit(_) => TOO_BIG.into(),
            Io(err) if err.kind() == std::io::ErrorKind::PermissionDenied => NON_PUBLIC.into(),
            Io(err) if err.kind() == std::io::ErrorKind::TimedOut => Self::transient(TIMEOUT),
            _ => Self::transient(NETWORK),
        }
    }
}

#[derive(Debug, Default)]
struct PublicResolver(DefaultResolver);

impl Resolver for PublicResolver {
    fn resolve(
        &self,
        uri: &ureq::http::Uri,
        config: &Config,
        timeout: NextTimeout,
    ) -> Result<ResolvedSocketAddrs, ureq::Error> {
        let addresses = self.0.resolve(uri, config, timeout)?;
        if !addresses.iter().all(|socket| public_ip(socket.ip())) {
            return Err(ureq::Error::Io(std::io::ErrorKind::PermissionDenied.into()));
        }
        Ok(addresses)
    }
}

#[derive(Debug, Default)]
#[cfg_attr(test, derive(Clone))]
pub(crate) struct Reply {
    pub status: u16,
    pub location: String,
    pub mime: String,
    pub bytes: Vec<u8>,
}

impl Reply {
    pub fn html(&self) -> bool {
        self.mime.starts_with("text/html") || self.mime.starts_with("application/xhtml+xml")
    }
    pub fn looks_html(&self) -> bool {
        self.html()
            || self.bytes[..512.min(self.bytes.len())]
                .windows(4)
                .any(|p| p.eq_ignore_ascii_case(b"html"))
    }
}

pub(crate) trait Transport {
    fn read(&self, destination: &Url, remaining: Duration) -> Result<Reply, Failure>;
}

pub(crate) struct Https(ureq::Agent);

impl Default for Https {
    fn default() -> Self {
        let tls = TlsConfig::builder()
            .provider(TlsProvider::NativeTls)
            .root_certs(RootCerts::PlatformVerifier)
            .build();
        let per_op = Some(Duration::from_secs(8));
        // A proxy performing its own DNS lookup would bypass the checked sockets.
        let config = Config::builder()
            .tls_config(tls)
            .https_only(true)
            .proxy(None)
            .max_redirects(0)
            .max_redirects_will_error(false)
            .http_status_as_error(false)
            .user_agent("Qingsonghui/1.0")
            .max_response_header_size(64 * 1024)
            .timeout_resolve(per_op)
            .timeout_connect(per_op)
            .timeout_per_read(per_op)
            .timeout_per_write(per_op)
            .build();
        Self(ureq::Agent::with_parts(
            config,
            DefaultConnector::default(),
            PublicResolver::default(),
        ))
    }
}

impl Transport for Https {
    fn read(&self, destination: &Url, remaining: Duration) -> Result<Reply, Failure> {
        source_url(destination.as_str())?;
        if fixture_domain(destination) {
            return Err(NON_PUBLIC.into());
        }
        let mut response = self
            .0
            .get(destination.as_str())
            .header("Accept", ACCEPT)
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .config()
            .timeout_global(Some(remaining))
            .build()
            .call()?;
        let status = response.status().as_u16();
        let header = |name: &str| {
            response
                .headers()
                .get(name)
                .and_then(|v| v.to_str().ok())
                .unwrap_or_default()
        };
        let location = header("location").to_owned();
        let mime = header("content-type").to_ascii_lowercase();
        let bytes = if status != 200 {
            Vec::new()
        } else {
            if header("content-length")
                .parse::<u64>()
                .is_ok_and(|n| n > MAX_BYTES as u64)
            {
                return Err(TOO_BIG.into());
            }
            response
                .body_mut()
                .with_config()
                .limit(MAX_BYTES as u64 + 1)
                .read_to_vec()?
        };
        if bytes.len() > MAX_BYTES {
            return Err(TOO_BIG.into());
        }
        Ok(Reply {
            status,
            location,
            mime,
            bytes,
        })
    }
}

#[derive(Debug)]
pub(crate) struct Page {
    pub url: Url,
    pub reply: Reply,
}

pub(crate) struct Session<'a> {
    pub site: Url,
    transport: &'a dyn Transport,
    deadline: Instant,
    requests: usize,
    volume: usize,
}

impl<'a> Session<'a> {
    pub fn new(site: Url, transport: &'a dyn Transport, seconds: u64) -> Self {
        Self {
            site,
            transport,
            deadline: Instant::now() + Duration::from_secs(seconds.min(25)),
            requests: 0,
            volume: 0,
        }
    }
    pub fn expired(&self) -> bool {
        Instant::now() >= self.deadline || self.requests >= 24 || self.volume >= 8 * MAX_BYTES
    }
    fn once(&mut self, address: &Url) -> Result<Reply, Failure> {
        if self.expired() {
            return Err(Failure::transient(TIMEOUT));
        }
        if address.origin() != self.site.origin() || source_url(address.as_str()).is_err() {
            return Err(CROSS_SITE.into());
        }
        self.requests += 1;
        let remaining = self.deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() {
            return Err(Failure::transient(TIMEOUT));
        }
        let reply = self.transport.read(address, remaining)?;
        if Instant::now() >= self.deadline {
            return Err(Failure::transient(TIMEOUT));
        }
        if reply.bytes.len() > MAX_BYTES {
            return Err(TOO_BIG.into());
        }
        self.volume += reply.bytes.len();
        if self.volume > 8 * MAX_BYTES {
            return Err("本次读取网页总量已达上限。".into());
        }
        Ok(reply)
    }
    pub fn get(&mut self, address: &Url) -> Result<Page, Failure> {
        self.follow(address, |_| true)
    }
    pub fn follow(
        &mut self,
        address: &Url,
        allowed: impl Fn(&Url) -> bool,
    ) -> Result<Page, Failure> {
        let mut url = address.clone();
        let mut seen = Vec::with_capacity(4);
        loop {
            if !allowed(&url) {
                return Err("后续页跳出了原公告列表。".into());
            }
            if seen.len() >= 4 || seen.contains(&url) {
                return Err(LOOP.into());
            }
            seen.push(url.clone());
            let reply = self.once(&url)?;
            match reply.status {
                200 => return Ok(Page { url, reply }),
                301 | 302 | 303 | 307 | 308 => {
                    url = same_site(&self.site, &url, &reply.location).ok_or(CROSS_SITE)?;
                }
                status => return Err(Failure::http(status)),
            }
        }
    }

    /// Never follow redirects on article pages. They may lead to a login,
    /// consent screen or an attachment rather than publisher evidence.
    pub fn article(&mut self, address: &Url) -> Result<Page, Failure> {
        let reply = self.once(address)?;
        if reply.status != 200 {
            return Err(Failure::http(reply.status));
        }
        Ok(Page {
            url: address.clone(),
            reply,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;
    #[test]
    fn rejects_private_or_ambiguous_hosts() {
        for host in [
            "localhost",
            "127.1",
            "0",
            "0177.0.0.1",
            "0x7f000001",
            "2130706433",
            "::1",
            "[::1]",
            "[::ffff:127.0.0.1]",
            "[2001:db8::1]",
            "[2002:c0a8:0101::]",
            "[fd00::ff]",
            "[ff02::1]",
            "100.64.0.1",
            "169.254.169.254",
            "192.168.4.1",
            "10.0.0.1",
            "192.0.2.1",
            "198.18.0.2",
            "203.0.113.22",
            "172.17.33.4",
            "test.local.",
            "router.home.arpa",
            "intranet",
            "@example.com",
            "user:pass@example.com",
            "example.org:0",
            "example.org:65536",
            "example.org\\@evil.org",
            "example.org#frag",
            "example.org\r\nX-header",
            "example.org/%%",
        ] {
            assert!(validate(&format!("https://{host}/")).is_err(), "{host}");
        }
        for value in [
            "http://example.org",
            "https:example.org",
            "file:///a/b",
            "data:text/plain,hi",
            "https:////example.org",
        ] {
            assert!(validate(value).is_err());
        }
        assert!(validate("https://example.org/feed?q=ok").is_ok());
        assert!(validate("https://[2606:4700:4700::1111]/").is_ok());
        assert_eq!(
            label("https://news.example.org/feed?secret=7"),
            "news.example.org/feed"
        );
    }

    struct Redirect<'a>(Cell<usize>, &'a str);
    impl Transport for Redirect<'_> {
        fn read(&self, _: &Url, _: Duration) -> Result<Reply, Failure> {
            let n = self.0.get() + 1;
            self.0.set(n);
            Ok(Reply {
                status: 302,
                location: self.1.replace("{}", &n.to_string()),
                ..Reply::default()
            })
        }
    }

    #[test]
    fn rejects_cross_site_downgrade_and_redirect_loops() {
        let url = source_url("https://example.org/list").unwrap();
        for target in [
            "https://example.org.evil.org/list",
            "https://example.org:8443/",
            "http://example.org",
            "//evil.org",
            "//127.0.0.1",
            "/list",
            "/list#anchor",
            "//user@example.org/a",
            "/a\\b",
        ] {
            let fake = Redirect(Cell::new(0), target);
            let mut session = Session::new(url.clone(), &fake, 25);
            assert!(session.get(&url).is_err(), "{target}");
            assert_eq!(fake.0.get(), 1, "{target}");
        }
        let fake = Redirect(Cell::new(0), "/list?page={}");
        assert!(Session::new(url.clone(), &fake, 25).get(&url).is_err());
        assert_eq!(fake.0.get(), 4);
        assert!(Session::new(url.clone(), &fake, 25).article(&url).is_err());
        assert_eq!(fake.0.get(), 5);
        assert!(Session::new(url.clone(), &fake, 0).get(&url).is_err());
        assert_eq!(fake.0.get(), 5);
    }
    #[test]
    fn explicit_timeouts_and_no_implicit_redirects_or_proxy() {
        let https = Https::default();
        let cfg = https.0.config();
        assert!(cfg.https_only());
        assert_eq!(cfg.max_redirects(), 0);
        assert!(cfg.proxy().is_none());
        assert_eq!(cfg.timeout_per_read(), Some(Duration::from_secs(8)));
        assert!(!cfg.tls_config().disable_verification());
    }
}
