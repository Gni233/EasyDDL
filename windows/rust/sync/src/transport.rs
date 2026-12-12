//! All credential-bearing HTTP goes through this adapter. The network boundary
//! is injectable so the complete session can be exercised without a connection.

use crate::{Failure, SyncResult};
use std::io::Read;
use std::time::Duration;
use ureq::http::{request::Builder, HeaderValue, Request as HttpRequest};
use ureq::tls::{RootCerts, TlsConfig, TlsProvider};
use ureq::{Agent, Proxy};
use url::Url;
use zeroize::Zeroizing;

pub(super) const API: &str = "https://api.github.com";
pub(super) const LOGIN: &str = "https://github.com";
pub(super) const DEVICE: &str = "/login/device/code";
pub(super) const TOKEN: &str = "/login/oauth/access_token";
const API_VERSION: &str = "2026-03-10";
const MAX_ERROR: usize = 4096;
const BAD_TARGET: &str = "GitHub 请求目标无法验证。";
const BAD_REQUEST: &str = "无法生成 GitHub 请求。";

pub(super) struct Request<'a> {
    pub method: &'static str,
    pub url: &'a Url,
    pub bearer: Option<&'a str>,
    pub accept: &'static str,
    pub body: Option<&'a [u8]>,
    pub limit: usize,
}

pub(super) struct Reply {
    pub status: u16,
    pub body: Zeroizing<Vec<u8>>,
    pub location: Option<String>,
}

pub(super) trait Transport: Send + Sync {
    fn send(&self, request: Request<'_>) -> SyncResult<Reply>;
}

pub(super) struct Https {
    login: Agent,
    api: Agent,
}

impl Https {
    pub fn new() -> Self {
        Self {
            login: agent("github.com", 10),
            api: agent("api.github.com", 8),
        }
    }
}

// Match the desktop's HTTPS_PROXY behavior, including domain suffix exclusions.
// Do not pick up an unrelated HTTP proxy or credentials from a proxy URI.
fn configured_proxy(host: &str, address: &str, skip: &str) -> Option<Proxy> {
    for value in skip.split(',') {
        let value = value.trim().to_ascii_lowercase();
        let pattern = value
            .strip_prefix("*.")
            .or_else(|| value.strip_prefix('.'))
            .unwrap_or(&value);
        if pattern == "*"
            || pattern == host
            || pattern == format!("{host}:443")
            || (!pattern.is_empty() && host.ends_with(&format!(".{pattern}")))
        {
            return None;
        }
    }
    let address = address.trim();
    if address.is_empty() {
        return None;
    }
    let parsed = if address.contains("://") {
        Url::parse(address)
    } else {
        Url::parse(&format!("http://{address}"))
    }
    .ok()?;
    if parsed.scheme() != "http" || !parsed.username().is_empty() || parsed.password().is_some() {
        return None;
    }
    Proxy::new(&format!(
        "http://{}:{}",
        parsed.host_str()?,
        parsed.port().unwrap_or(80)
    ))
    .ok()
}

fn agent(host: &str, connect_secs: u64) -> Agent {
    let proxy = configured_proxy(
        host,
        &std::env::var("HTTPS_PROXY").unwrap_or_default(),
        &std::env::var("NO_PROXY").unwrap_or_default(),
    );
    Agent::config_builder()
        .tls_config(
            TlsConfig::builder()
                .provider(TlsProvider::NativeTls)
                .root_certs(RootCerts::PlatformVerifier)
                .build(),
        )
        .proxy(proxy)
        .https_only(true)
        .max_redirects(0)
        .http_status_as_error(false)
        .timeout_resolve(Some(Duration::from_secs(connect_secs)))
        .timeout_connect(Some(Duration::from_secs(connect_secs)))
        .timeout_per_read(Some(Duration::from_secs(12)))
        .timeout_per_write(Some(Duration::from_secs(12)))
        .timeout_global(Some(Duration::from_secs(if host == "github.com" {
            30
        } else {
            90
        })))
        .build()
        .into()
}

pub(super) fn verify_target(url: &Url, api: bool) -> SyncResult<()> {
    let host = if api { "api.github.com" } else { "github.com" };
    if url.scheme() != "https"
        || url.host_str() != Some(host)
        || url.port_or_known_default() != Some(443)
        || !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
        || (!api && (!matches!(url.path(), DEVICE | TOKEN) || url.query().is_some()))
    {
        return Err(BAD_TARGET.into());
    }
    Ok(())
}

fn builder(request: &Request<'_>) -> SyncResult<Builder> {
    verify_target(request.url, request.bearer.is_some())?;
    let mut builder = HttpRequest::builder()
        .method(request.method)
        .uri(request.url.as_str())
        .header("Accept", request.accept)
        .header("User-Agent", "Qingsonghui-Sync");
    if let Some(token) = request.bearer {
        let value = Zeroizing::new(format!("Bearer {token}"));
        let mut auth = HeaderValue::from_str(&value).map_err(|_| BAD_REQUEST)?;
        auth.set_sensitive(true);
        builder = builder
            .header("Authorization", auth)
            .header("X-GitHub-Api-Version", API_VERSION);
        if request.body.is_some() {
            builder = builder.header("Content-Type", "application/json; charset=utf-8");
        }
    } else {
        builder = builder.header("Content-Type", "application/x-www-form-urlencoded");
    }
    Ok(builder)
}

fn network_failure(error: ureq::Error) -> Failure {
    match error {
        ureq::Error::Io(_)
        | ureq::Error::HostNotFound
        | ureq::Error::ConnectionFailed
        | ureq::Error::Timeout(_) => Failure::Network,
        _ => "暂时无法完成同步，请检查网络后重试。".into(),
    }
}

fn read_limited(
    body: impl Read,
    declared: Option<u64>,
    limit: usize,
    login: bool,
) -> SyncResult<Zeroizing<Vec<u8>>> {
    let oversized = if login {
        "GitHub 授权响应过大。"
    } else {
        "GitHub 同步响应超出大小限制。"
    };
    if declared.is_some_and(|v| v > limit as u64) {
        return Err(oversized.into());
    }
    let capacity = if login {
        limit + 1
    } else {
        declared.unwrap_or(0) as usize
    };
    let mut bytes = Zeroizing::new(Vec::with_capacity(capacity));
    body.take(limit as u64 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| Failure::Network)?;
    if bytes.len() > limit {
        return Err(oversized.into());
    }
    Ok(bytes)
}

impl Transport for Https {
    fn send(&self, request: Request<'_>) -> SyncResult<Reply> {
        let login = request.bearer.is_none();
        let agent = if login { &self.login } else { &self.api };
        let builder = builder(&request)?;
        let mut response = match request.body {
            None => agent.run(builder.body(()).map_err(|_| BAD_REQUEST)?),
            Some(body) => agent.run(builder.body(body).map_err(|_| BAD_REQUEST)?),
        }
        .map_err(network_failure)?;
        let status = response.status().as_u16();
        let location = response
            .headers()
            .get("Location")
            .and_then(|v| v.to_str().ok())
            .map(str::to_owned);
        let body = response.body_mut();
        let declared = body.content_length();
        let bytes = match status {
            300..=399 => Zeroizing::default(),
            200..=299 => read_limited(body.as_reader(), declared, request.limit, login)?,
            _ if login => read_limited(body.as_reader(), declared, request.limit, true)?,
            403 => read_limited(body.as_reader(), declared, MAX_ERROR, false).unwrap_or_default(),
            _ => Zeroizing::default(),
        };
        Ok(Reply {
            status,
            body: bytes,
            location,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_configured_hosts_can_receive_credentials() {
        for url in [
            "https://api.github.com.example.org/repos",
            "http://api.github.com/repos",
            "https://user@api.github.com/",
            "https://api.github.com:444/",
            "https://api.github.com/#fragment",
            "https://github.com/login/device/code",
        ] {
            assert!(verify_target(&Url::parse(url).unwrap(), true).is_err());
        }
        assert!(verify_target(
            &Url::parse("https://github.com/login/device/code").unwrap(),
            false
        )
        .is_ok());
        assert!(verify_target(
            &Url::parse("https://github.com/login/device/code?code=1").unwrap(),
            false
        )
        .is_err());
        let url = Url::parse("https://api.github.com/user").unwrap();
        let request = Request {
            method: "GET",
            url: &url,
            bearer: Some("fixture-access"),
            accept: "application/json",
            body: None,
            limit: 1024,
        };
        let http = builder(&request).unwrap().body(()).unwrap();
        assert!(http.headers()["authorization"].is_sensitive());
        assert!(!format!("{http:?}").contains("fixture-access"));
        assert_eq!(http.headers()["x-github-api-version"], API_VERSION);
    }

    #[test]
    fn replies_are_bounded_even_without_content_length() {
        assert!(read_limited(&b"12345"[..], None, 4, false).is_err());
        assert!(read_limited(&b""[..], Some(5), 4, true).is_err());
        assert_eq!(
            &**read_limited(&b"1234"[..], Some(4), 4, false).unwrap(),
            b"1234"
        );
    }

    #[test]
    fn proxy_and_exclusions_match_desktop_connections() {
        let host = "api.github.com";
        let proxy = "127.0.0.1:1234";
        for skip in [
            "github.com",
            ".github.com",
            "*.github.com",
            "API.GitHub.com:443",
            "*",
        ] {
            assert!(configured_proxy(host, proxy, skip).is_none());
        }
        assert_eq!(
            configured_proxy(host, proxy, "notgithub.com")
                .unwrap()
                .port(),
            1234
        );
        assert!(configured_proxy(host, "http://user:pass@example.com", "").is_none());
        assert!(configured_proxy(host, "https://example.com", "").is_none());
    }
}
