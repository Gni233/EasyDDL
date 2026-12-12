use crate::{
    config::{loopback, validate_key, KEY_ERROR},
    endpoint, model_ids, models_endpoint, object,
    protocol::{
        completion_text, rejects_tools, stream_content, CATALOG_BYTES, CATALOG_FORMAT, FORMAT,
        REPLY_BYTES, TEST_FORMAT, TOO_LONG,
    },
    test_request, Configuration, DesktopModel, Tokens,
};
use serde_json::{json, Value};
use std::{
    fmt,
    io::{ErrorKind, Read},
    net::Ipv4Addr,
    time::Duration,
};
use ureq::{
    http::{
        header::{AUTHORIZATION, CONTENT_TYPE, RETRY_AFTER},
        HeaderValue, Request, Response,
    },
    tls::{RootCerts, TlsConfig, TlsProvider},
    Agent, AsSendBody, Body, Error,
};
use url::Url;
use zeroize::Zeroizing;

/// Only a definite rejection of tool parameters permits the harness to retry
/// with its text protocol. Authentication failures, limits and transient
/// network failures must not execute a second request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TransportError {
    ToolsUnsupported,
    Failed(String),
}

impl From<String> for TransportError {
    fn from(error: String) -> Self {
        Self::Failed(error)
    }
}

impl fmt::Display for TransportError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::ToolsUnsupported => f.write_str("模型服务不支持工具调用。"),
            Self::Failed(message) => f.write_str(message),
        }
    }
}

impl std::error::Error for TransportError {}

pub fn http_error(status: u16) -> String {
    let detail = match status {
        401 | 403 => "验证失败，请检查 API Key 及该模型的访问权限。",
        404 | 405 => "找不到此模型或 Chat Completions 接口，请核对地址和模型标识。",
        400 | 422 => "服务拒绝请求，请核对模型标识和 JSON 输出支持。",
        429 => "请求受限，请检查服务额度或稍后重试。",
        500.. => "模型服务暂时出错，请稍后重试。",
        300..400 => "服务返回了跳转，请填写最终 API 地址。",
        _ => "请检查模型服务设置。",
    };
    format!("模型接口返回 HTTP {status}。{detail}")
}

fn response_error(response: &Response<Body>, catalog: bool) -> String {
    let status = response.status().as_u16();
    if catalog {
        match status {
            404 | 405 | 501 => {
                return "此服务未提供模型列表。可以手动填写模型名称并测试连接。".into()
            }
            400 | 422 => return CATALOG_FORMAT.into(),
            _ => {}
        }
    }
    let mut message = http_error(status);
    if status == 429 {
        if let Some(delay) = response
            .headers()
            .get(RETRY_AFTER)
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.parse::<u32>().ok())
            .filter(|n| (1..=86400).contains(n))
        {
            message.push_str(&format!("服务建议 {delay} 秒后重试。"));
        }
    }
    message
}

fn tailscale(host: &str) -> bool {
    let name = host.trim_end_matches('.').to_ascii_lowercase();
    name.ends_with(".ts.net")
        || name.starts_with("[fd7a:115c:a1e0:")
        || name
            .parse::<Ipv4Addr>()
            .is_ok_and(|ip| matches!(ip.octets(), [100, 64..=127, _, _]))
}

pub(crate) fn network(host: &str, error: Error) -> String {
    let private = tailscale(host);
    let unknown = matches!(error, Error::HostNotFound)
        || matches!(&error, Error::Io(e) if matches!(e.raw_os_error(), Some(11001..=11004)));
    let timeout = matches!(error, Error::Timeout(_))
        || matches!(&error, Error::Io(e) if matches!(e.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock));
    let connect = matches!(error, Error::ConnectionFailed)
        || matches!(&error, Error::Io(e) if matches!(e.kind(), ErrorKind::ConnectionRefused | ErrorKind::HostUnreachable | ErrorKind::NetworkUnreachable));
    match error {
        Error::Tls(_) | Error::NativeTls(_) | Error::TlsRequired if private =>
            "私网模型的 HTTPS 验证失败。请使用 Tailscale Serve 显示的完整域名和端口，并核对设备时间。",
        Error::Tls(_) | Error::NativeTls(_) | Error::TlsRequired =>
            "模型服务的 HTTPS 验证失败，请检查证书和设备时间。",
        Error::RedirectFailed | Error::TooManyRedirects => "服务返回了跳转，请填写最终 API 地址。",
        _ if timeout => "模型请求超时，请检查服务是否忙碌，或稍后重试。",
        _ if unknown && private => "找不到私网模型域名。请确认设备与模型电脑连接了同一个 Tailscale 网络，且分流设置允许EasyDDL使用该网络。",
        _ if connect && private => "无法连接私网模型端口。请确认模型电脑在线，并核对 Tailscale Serve 的 HTTPS 端口。",
        _ if unknown => "找不到模型服务域名，请检查地址和网络。",
        _ if connect && loopback(host) => "当前设备无法连到本机模型端口，请启动模型服务并核对端口。",
        _ => "无法连接模型服务，请检查接口地址、网络和服务状态。",
    }.into()
}

fn bounded(reader: impl Read, limit: usize, host: &str) -> Result<Vec<u8>, String> {
    let mut data = Vec::new();
    reader
        .take((limit + 1) as u64)
        .read_to_end(&mut data)
        .map_err(|e| network(host, e.into()))?;
    if data.len() > limit {
        return Err(TOO_LONG.into());
    }
    Ok(data)
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Mode {
    Test,
    Complete,
    Tools,
}

impl DesktopModel {
    fn send(
        &self,
        url: &Url,
        request: Result<Request<impl AsSendBody>, ureq::http::Error>,
        key: &str,
        quick: bool,
    ) -> Result<Response<Body>, String> {
        let host = url.host_str().ok_or("请输入有效的模型接口地址。")?;
        let mut request = request.map_err(|_| "请输入有效的模型接口地址。")?;
        if !key.is_empty() {
            let bearer = Zeroizing::new(format!("Bearer {key}"));
            let mut header = HeaderValue::from_bytes(bearer.as_bytes()).map_err(|_| KEY_ERROR)?;
            header.set_sensitive(true);
            request.headers_mut().insert(AUTHORIZATION, header);
        }
        let agent = self.client.get_or_init(|| {
            let tls = TlsConfig::builder()
                .provider(TlsProvider::NativeTls)
                .root_certs(RootCerts::PlatformVerifier)
                .build();
            Agent::config_builder()
                .tls_config(tls)
                .max_redirects(0)
                .http_status_as_error(false)
                .build()
                .into()
        });
        let (connect, read) = if quick { (4, 10) } else { (8, 90) };
        let mut settings = agent
            .configure_request(request)
            .timeout_resolve(Some(Duration::from_secs(connect)))
            .timeout_connect(Some(Duration::from_secs(connect)))
            .timeout_per_write(Some(Duration::from_secs(read)))
            .timeout_per_read(Some(Duration::from_secs(read)))
            .timeout_global(Some(Duration::from_secs(2 * connect + 2 * read)));
        if loopback(host) {
            settings = settings.proxy(None);
        } else {
            settings = settings.https_only(true);
        }
        agent.run(settings.build()).map_err(|e| network(host, e))
    }

    /// This fixed test never includes guidance, transcript, rules or inbox data.
    pub fn test_connection(
        &self,
        address: &str,
        model: &str,
        key: &str,
        clear_key: bool,
    ) -> Result<(), String> {
        let draft = Configuration::draft(address, model, key)?;
        let secret = self.draft_secret(&draft.endpoint, key, clear_key)?;
        let response = self
            .post(
                &draft.endpoint,
                test_request(&draft.model),
                &secret,
                Mode::Test,
            )
            .map_err(|e| e.to_string())?;
        let reply = completion_text(&response)?;
        if object(&reply).is_ok_and(|value| value["ok"] == true) {
            Ok(())
        } else {
            Err(TEST_FORMAT.into())
        }
    }

    pub fn list_models(
        &self,
        address: &str,
        key: &str,
        clear_key: bool,
    ) -> Result<Vec<String>, String> {
        let target = endpoint(address)?;
        validate_key(key)?;
        let url =
            Url::parse(&models_endpoint(&target)?).map_err(|_| "请输入有效的模型接口地址。")?;
        let secret = self.draft_secret(&target, key, clear_key)?;
        let request = Request::get(url.as_str())
            .header("Accept", "application/json")
            .body(());
        let response = self.send(&url, request, &secret, true)?;
        if !response.status().is_success() {
            return Err(response_error(&response, true));
        }
        let bytes = bounded(
            response.into_body().into_reader(),
            CATALOG_BYTES,
            url.host_str().unwrap_or_default(),
        )?;
        model_ids(std::str::from_utf8(&bytes).map_err(|_| CATALOG_FORMAT)?)
    }

    pub fn complete(&self, config: &Configuration, request: Value) -> Result<String, String> {
        let (target, key) = self.connection_settings(config)?;
        let response = self
            .post(&target, request, &key, Mode::Complete)
            .map_err(|e| e.to_string())?;
        completion_text(&response)
    }

    pub fn tool_request(
        &self,
        config: &Configuration,
        request: Value,
    ) -> Result<Value, TransportError> {
        let (target, key) = self.connection_settings(config)?;
        self.post(&target, request, &key, Mode::Tools)
    }

    fn post(
        &self,
        target: &str,
        mut request: Value,
        key: &str,
        mode: Mode,
    ) -> Result<Value, TransportError> {
        let url = Url::parse(target).map_err(|_| "请输入有效的模型接口地址。".to_owned())?;
        let host = url.host_str().unwrap_or_default();
        let fields = request
            .as_object_mut()
            .ok_or_else(|| "模型请求格式无效。".to_owned())?;
        let stream = mode == Mode::Complete
            && fields
                .get("stream")
                .and_then(Value::as_bool)
                .unwrap_or(true);
        fields.insert("stream".into(), stream.into());
        if !fields.get("max_tokens").is_some_and(Value::is_u64) {
            fields.insert(
                "max_tokens".into(),
                if mode == Mode::Tools { 1200 } else { 800 }.into(),
            );
        }
        let check_tools = mode == Mode::Tools && fields.contains_key("tools");
        let payload = serde_json::to_vec(&request).map_err(|_| "模型请求格式无效。".to_owned())?;
        let wire = Request::post(url.as_str())
            .header(CONTENT_TYPE, "application/json; charset=UTF-8")
            .header(
                "Accept",
                if stream {
                    "text/event-stream, application/json"
                } else {
                    "application/json"
                },
            )
            .body(payload.as_slice());
        let mut response = self.send(&url, wire, key, mode == Mode::Test)?;
        if !response.status().is_success() {
            if check_tools && matches!(response.status().as_u16(), 400 | 422 | 501) {
                let mut prefix = Vec::new();
                if response
                    .body_mut()
                    .as_reader()
                    .take(4096)
                    .read_to_end(&mut prefix)
                    .is_ok()
                    && rejects_tools(&prefix)
                {
                    return Err(TransportError::ToolsUnsupported);
                }
            }
            return Err(response_error(&response, false).into());
        }
        let sse = mode != Mode::Tools
            && response
                .headers()
                .get(CONTENT_TYPE)
                .and_then(|value| value.to_str().ok())
                .and_then(|s| s.split(';').next())
                .is_some_and(|mime| mime.trim().eq_ignore_ascii_case("text/event-stream"));
        let mut measured = None;
        let reader = response.into_body().into_reader();
        let reply = if sse {
            stream_content(reader, &mut measured, |e| network(host, e.into()))
                .map(|text| json!({"choices":[{"message":{"content":text}}]}))
        } else {
            bounded(reader, REPLY_BYTES, host).and_then(|bytes| {
                let crate::wire::Checked(value) =
                    serde_json::from_slice(&bytes).map_err(|_| FORMAT)?;
                if !value.is_object() {
                    return Err(FORMAT.into());
                }
                measured = Tokens::from_response(&value);
                Ok(value)
            })
        };
        self.record(measured);
        reply.map_err(Into::into)
    }
}
