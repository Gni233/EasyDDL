use crate::transport::{Reply, Request, Transport, DEVICE, LOGIN, TOKEN};
use crate::{check, Clock, Failure, SyncResult};
use serde::{Deserialize, Serialize};
use std::sync::atomic::AtomicBool;
use url::{form_urlencoded, Url};
use zeroize::Zeroizing;

pub const VERIFY: &str = "https://github.com/login/device";
const MAX_RESPONSE: usize = 16_384;
const CONFIG: &str = include_str!("../../../../core/src/main/resources/github-sync.properties");
const INVALID_APP: &str = "GitHub 同步应用配置无效。";
const INVALID_CHALLENGE: &str = "GitHub 返回的设备授权信息无效。";
const INCOMPLETE_CHALLENGE: &str = "GitHub 返回的设备授权信息不完整。";
const INVALID_DURATION: &str = "GitHub 授权有效期无效。";
const INVALID_TOKEN: &str = "GitHub 未提供可更新的授权，请联系应用发布者核对授权配置。";

pub(super) struct App {
    pub client: &'static str,
    slug: &'static str,
}

impl App {
    fn registration(client: &'static str, slug: &'static str) -> Result<Self, String> {
        if !(8..=120).contains(&client.len())
            || !client
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"._-".contains(&c))
            || !(1..=100).contains(&slug.len())
            || slug.starts_with('-')
            || !slug
                .bytes()
                .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'-')
        {
            return Err(INVALID_APP.into());
        }
        Ok(Self { client, slug })
    }

    pub fn configured() -> Result<Self, String> {
        let client = option_env!("EASYDDL_GITHUB_APP_CLIENT_ID").unwrap_or_default();
        let slug = option_env!("EASYDDL_GITHUB_APP_SLUG").unwrap_or_default();
        if !client.is_empty() || !slug.is_empty() {
            return Self::registration(client, slug);
        }
        let property = |name: &str| {
            CONFIG
                .lines()
                .filter_map(|line| line.split_once('='))
                .find_map(|(k, v)| (k.trim() == name).then(|| v.trim()))
                .unwrap_or_default()
        };
        Self::registration(property("client"), property("slug"))
    }
}

pub fn install_page() -> String {
    App::configured()
        .map(|app| format!("{LOGIN}/apps/{}/installations/new", app.slug))
        .unwrap_or_else(|_| format!("{LOGIN}/settings/installations"))
}

// Deliberately no Debug implementation on credentials, challenges or replies.
#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct Token {
    pub client: String,
    pub access: Zeroizing<String>,
    refresh: Zeroizing<String>,
    pub expires: i64,
    refresh_expires: i64,
}

impl Token {
    pub fn valid(&self) -> bool {
        fn valid_part(text: &str, prefix: &str) -> bool {
            text.strip_prefix(prefix).is_some_and(|value| {
                (20..=252).contains(&value.len())
                    && value
                        .bytes()
                        .all(|c| c.is_ascii_alphanumeric() || c == b'_')
            })
        }
        valid_part(&self.access, "ghu_")
            && valid_part(&self.refresh, "ghr_")
            && self.expires > 0
            && self.refresh_expires >= self.expires
    }
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct AuthReply {
    error: Option<String>,
    user_code: Option<Zeroizing<String>>,
    device_code: Option<Zeroizing<String>>,
    verification_uri: Option<String>,
    interval: Option<i64>,
    expires_in: Option<i64>,
    token_type: Option<String>,
    access_token: Option<Zeroizing<String>>,
    refresh_token: Option<Zeroizing<String>>,
    refresh_token_expires_in: Option<i64>,
}

impl AuthReply {
    fn parse(reply: Reply) -> SyncResult<Self> {
        if (300..400).contains(&reply.status) {
            return Err("GitHub 授权地址发生跳转。".into());
        }
        if reply.body.is_empty() {
            return Err("GitHub 授权服务暂不可用。".into());
        }
        if reply.body.len() > MAX_RESPONSE {
            return Err("GitHub 授权响应过大。".into());
        }
        let data: Self =
            serde_json::from_slice(&reply.body).map_err(|_| "GitHub 授权响应无法读取。")?;
        if reply.status >= 400 && data.error.as_deref().is_none_or(str::is_empty) {
            return Err("GitHub 授权请求未获接受。".into());
        }
        Ok(data)
    }
}

fn failure(reason: &str) -> Failure {
    match reason {
        "bad_refresh_token" | "invalid_grant" => Failure::SignIn,
        "access_denied" => "GitHub 授权已取消。".into(),
        "expired_token" | "token_expired" | "bad_verification_code" | "incorrect_device_code" => {
            "GitHub 验证码已失效，请重新连接。".into()
        }
        "device_flow_disabled" | "incorrect_client_credentials" => {
            "此版本的 GitHub 授权尚未启用。".into()
        }
        "unverified_user_email" => "请先在 GitHub 验证账号的邮箱。".into(),
        _ => "GitHub 暂时无法完成授权。".into(),
    }
}

fn expiry(now: i64, seconds: i64, max: i64) -> SyncResult<i64> {
    if !(1..=max).contains(&seconds) {
        return Err(INVALID_DURATION.into());
    }
    now.checked_add(seconds * 1000)
        .ok_or_else(|| INVALID_DURATION.into())
}

pub(super) struct Authorization<'a> {
    pub client: &'a str,
    pub transport: &'a dyn Transport,
    pub clock: &'a dyn Clock,
}

impl Authorization<'_> {
    fn post(&self, endpoint: &str, fields: &[(&str, &str)]) -> SyncResult<AuthReply> {
        let url = Url::parse(&format!("{LOGIN}{endpoint}")).map_err(|_| INVALID_APP)?;
        let body = Zeroizing::new(
            form_urlencoded::Serializer::new(String::with_capacity(640))
                .extend_pairs(fields)
                .append_pair("client_id", self.client)
                .finish(),
        );
        let reply = self.transport.send(Request {
            method: "POST",
            url: &url,
            bearer: None,
            accept: "application/json",
            body: Some(body.as_bytes()),
            limit: MAX_RESPONSE,
        })?;
        AuthReply::parse(reply)
    }

    fn token(&self, reply: AuthReply) -> SyncResult<Token> {
        if !reply
            .token_type
            .is_some_and(|t| t.eq_ignore_ascii_case("bearer"))
        {
            return Err(INVALID_TOKEN.into());
        }
        let now = self.clock.now();
        let token = Token {
            client: self.client.into(),
            access: reply.access_token.ok_or(INVALID_TOKEN)?,
            refresh: reply.refresh_token.ok_or(INVALID_TOKEN)?,
            expires: expiry(now, reply.expires_in.ok_or(INVALID_TOKEN)?, 86_400)?,
            refresh_expires: expiry(
                now,
                reply.refresh_token_expires_in.ok_or(INVALID_TOKEN)?,
                31_536_000,
            )?,
        };
        if !token.valid() {
            return Err(INVALID_TOKEN.into());
        }
        Ok(token)
    }

    pub fn refresh(&self, token: &Token) -> SyncResult<Token> {
        if self.clock.now() >= token.refresh_expires {
            return Err(Failure::SignIn);
        }
        let reply = self.post(
            TOKEN,
            &[
                ("grant_type", "refresh_token"),
                ("refresh_token", &token.refresh),
            ],
        )?;
        if let Some(reason) = &reply.error {
            return Err(failure(reason));
        }
        self.token(reply)
    }

    pub fn login(
        &self,
        cancelled: &AtomicBool,
        mut on_code: impl FnMut(&str),
    ) -> SyncResult<Token> {
        check(cancelled)?;
        let reply = self.post(DEVICE, &[("scope", "offline_access")])?;
        check(cancelled)?;
        if let Some(reason) = &reply.error {
            return Err(failure(reason));
        }
        let device = reply.device_code.ok_or(INCOMPLETE_CHALLENGE)?;
        let user = reply.user_code.ok_or(INCOMPLETE_CHALLENGE)?;
        let interval = reply.interval.ok_or(INCOMPLETE_CHALLENGE)?;
        if !(20..=400).contains(&device.len())
            || !device
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || c == b'-' || c == b'_')
            || user.len() != 9
            || !user.bytes().enumerate().all(|(i, c)| {
                if i == 4 {
                    c == b'-'
                } else {
                    c.is_ascii_uppercase() || c.is_ascii_digit()
                }
            })
            || reply.verification_uri.as_deref() != Some(VERIFY)
            || !(1..=60).contains(&interval)
        {
            return Err(INVALID_CHALLENGE.into());
        }
        let expires = expiry(
            self.clock.now(),
            reply.expires_in.ok_or(INCOMPLETE_CHALLENGE)?,
            3600,
        )?;
        on_code(&user);
        self.poll(cancelled, &device, expires, interval * 1000)
    }

    fn poll(
        &self,
        cancelled: &AtomicBool,
        device: &str,
        expires: i64,
        mut minimum: i64,
    ) -> SyncResult<Token> {
        let mut delay = minimum;
        while self.clock.now().saturating_add(delay) < expires {
            check(cancelled)?;
            self.clock.pause(delay, cancelled)?;
            check(cancelled)?;
            if self.clock.now() >= expires {
                break;
            }
            let result = self.post(
                TOKEN,
                &[
                    ("device_code", device),
                    ("grant_type", "urn:ietf:params:oauth:grant-type:device_code"),
                ],
            );
            check(cancelled)?;
            let reply = match result {
                Err(Failure::Network) => {
                    delay = (delay + 5000).max((delay * 2).min(60_000));
                    continue;
                }
                result => result?,
            };
            match reply.error.as_deref() {
                None | Some("") => return self.token(reply),
                Some("slow_down") => {
                    minimum =
                        (minimum + 5000).max(reply.interval.unwrap_or(0).clamp(0, 3600) * 1000);
                    delay = minimum.max(delay);
                }
                Some("authorization_pending") => delay = minimum,
                Some(reason) => return Err(failure(reason)),
            }
        }
        check(cancelled)?;
        Err(failure("expired_token"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn registration_restricts_installation_url_and_accepts_shared_defaults() {
        assert!(App::registration("test-client", "easyddl-test").is_ok());
        assert!(App::registration("test-client", "-test").is_err());
        assert!(App::registration("test-client", "app/../../foo").is_err());
        assert!(App::registration("x", "test").is_err());
        assert!(App::configured().is_ok());
        assert!(install_page().starts_with("https://github.com/apps/"));
        assert!(install_page().ends_with("/installations/new"));
    }
}
