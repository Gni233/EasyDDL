//! Updater requests are public and unauthenticated. Every redirect goes back
//! through the origin check. Feedback is a single HTTPS POST, never redirected.
use crate::check_running;
use std::{io::Read, sync::atomic::AtomicBool, time::Duration};
use ureq::tls::{RootCerts, TlsConfig, TlsProvider};
use url::Url;

#[cfg(test)]
mod tests;

pub(crate) const CATALOG: &str = "https://api.github.com/repos/Gni233/EasyDDL/releases?per_page=20";
const DOWNLOAD_HOSTS: &[&str] = &[
    "github.com",
    "release-assets.githubusercontent.com",
    "objects.githubusercontent.com",
    "github-releases.githubusercontent.com",
];
const BAD_ADDRESS: &str = "更新下载地址不受信任。";
const NETWORK_ERROR: &str = "暂时无法连接更新服务。";
const FEEDBACK_NETWORK_ERROR: &str = "暂时无法发送，请检查网络或重新选择图片。";

pub(crate) enum Request<'a> {
    Catalog(&'a Url),
    Download(&'a Url),
    Feedback(&'a Url, &'a [u8]),
}

pub(crate) struct Response {
    pub status: u16,
    pub location: Option<String>,
    pub body: Box<dyn Read>,
}

pub(crate) trait Transport: Send + Sync {
    fn request(&self, request: Request<'_>) -> Result<Response, String>;
}

pub(crate) struct Https;

impl Transport for Https {
    fn request(&self, request: Request<'_>) -> Result<Response, String> {
        let (connect, read, total, error) = match request {
            Request::Feedback(_, _) => (12, 25, 90, FEEDBACK_NETWORK_ERROR),
            Request::Catalog(_) => (10, 15, 45, NETWORK_ERROR),
            Request::Download(_) => (10, 15, 30 * 60, NETWORK_ERROR),
        };
        let tls = TlsConfig::builder()
            .provider(TlsProvider::NativeTls)
            .root_certs(RootCerts::PlatformVerifier)
            .build();
        let client = ureq::Agent::config_builder()
            .tls_config(tls)
            .https_only(true)
            .http_status_as_error(false)
            .max_redirects(0)
            .timeout_resolve(Some(Duration::from_secs(connect)))
            .timeout_connect(Some(Duration::from_secs(connect)))
            .timeout_per_read(Some(Duration::from_secs(read)))
            .timeout_per_write(Some(Duration::from_secs(read)))
            .timeout_global(Some(Duration::from_secs(total)))
            .build()
            .new_agent();
        let response = match request {
            Request::Catalog(url) | Request::Download(url) => {
                let accept = if matches!(request, Request::Catalog(_)) {
                    "application/vnd.github+json"
                } else {
                    "application/octet-stream"
                };
                client
                    .get(url.as_str())
                    .header("Accept", accept)
                    .header("User-Agent", "EasyDDL-Updater")
                    .header("Accept-Encoding", "identity")
                    .call()
            }
            Request::Feedback(url, bytes) => client
                .post(url.as_str())
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .header("Accept-Encoding", "identity")
                .send(bytes),
        }
        .map_err(|_| error)?;
        let status = response.status().as_u16();
        let location = response
            .headers()
            .get("Location")
            .and_then(|value| value.to_str().ok())
            .map(str::to_owned);
        Ok(Response {
            status,
            location,
            body: Box::new(response.into_body().into_reader()),
        })
    }
}

pub(crate) fn clean_address(raw: &str) -> bool {
    // Reject parser repairs, including an empty authority userinfo delimiter.
    !raw.is_empty()
        && !raw
            .chars()
            .any(|c| c == '\\' || c.is_control() || c.is_whitespace())
        && !raw
            .split(['?', '#'])
            .next()
            .is_some_and(|s| s.contains('@'))
}

fn trusted(url: &Url, catalog: bool) -> bool {
    url.scheme() == "https"
        && url.username().is_empty()
        && url.password().is_none()
        && url.port_or_known_default() == Some(443)
        && url.fragment().is_none()
        && url.host_str().is_some_and(|host| {
            if catalog {
                host == "api.github.com"
            } else {
                DOWNLOAD_HOSTS.contains(&host)
            }
        })
}

pub(crate) fn get(
    client: &dyn Transport,
    address: &str,
    cancelled: &AtomicBool,
) -> Result<Box<dyn Read>, String> {
    let catalog = address == CATALOG;
    if !clean_address(address) {
        return Err(BAD_ADDRESS.into());
    }
    let mut url = Url::parse(address).map_err(|_| BAD_ADDRESS)?;
    for _ in 0..6 {
        check_running(cancelled)?;
        if !trusted(&url, catalog) {
            return Err(BAD_ADDRESS.into());
        }
        let response = client.request(if catalog {
            Request::Catalog(&url)
        } else {
            Request::Download(&url)
        })?;
        match response.status {
            200 => return Ok(response.body),
            301 | 302 | 303 | 307 | 308 => {
                let target = response
                    .location
                    .as_deref()
                    .filter(|s| clean_address(s))
                    .ok_or(BAD_ADDRESS)?;
                url = url.join(target).map_err(|_| BAD_ADDRESS)?;
            }
            status => return Err(format!("更新服务暂不可用（{status}）。")),
        }
    }
    Err("更新下载跳转次数过多。".into())
}
