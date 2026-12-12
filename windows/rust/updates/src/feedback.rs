use crate::{
    files, lock,
    net::{clean_address, Https, Request, Transport},
};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
    thread,
};
use url::Url;
use uuid::Uuid;

#[cfg(test)]
mod tests;

const DEFAULT_URL: &str = "https://easyddl-feedback.feedback-repo.workers.dev/feedback";
pub const INVITATION: &str = "遇到问题？欢迎反馈";
pub const MAX_TEXT: usize = 4000;
pub const MAX_IMAGES: usize = 3;
pub const MAX_IMAGE_BYTES: usize = 2 * 1024 * 1024;
pub const IMAGE_LIMIT: &str = "最多 3 张图片，每张不超过 2 MB。";
const DISABLED: &str = "反馈通道暂未开通。";
const FAILURE: &str = "反馈暂未送达，请稍后重试。";
const NO_RECEIPT: &str = "暂未收到反馈回执，请重试。";
const BAD_FILE: &str = "无法读取图片。";
const LARGE_FILE: &str = "单张图片不能超过 2 MB。";
const BAD_FORMAT: &str = "请选择 PNG、JPEG、WebP 或 GIF 图片。";

fn endpoint(configured: &str) -> Option<Url> {
    let raw = configured.trim();
    if !clean_address(raw)
        || !raw.get(..8)?.eq_ignore_ascii_case("https://")
        || raw[8..].starts_with('/')
    {
        return None;
    }
    let url = Url::parse(raw).ok()?;
    (url.scheme() == "https"
        && url.host_str().is_some()
        && url.username().is_empty()
        && url.password().is_none()
        && url.query().is_none()
        && url.fragment().is_none())
    .then_some(url)
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FeedbackScreen {
    pub enabled: bool,
    pub sending: bool,
    pub delivered: bool,
    pub status: String,
}

struct State {
    screen: FeedbackScreen,
    // Keep only the idempotency key and a digest, never the previous message,
    // file paths, or attachment contents.
    last: Option<([u8; 32], Uuid)>,
}

pub struct FeedbackSession {
    endpoint: Option<Url>,
    client: Arc<dyn Transport>,
    state: Arc<Mutex<State>>,
}

impl Default for FeedbackSession {
    fn default() -> Self {
        Self::with_client(
            option_env!("EASYDDL_FEEDBACK_URL").unwrap_or(DEFAULT_URL),
            Arc::new(Https),
        )
    }
}

impl FeedbackSession {
    fn with_client(configured: &str, client: Arc<dyn Transport>) -> Self {
        let endpoint = endpoint(configured);
        let enabled = endpoint.is_some();
        let screen = FeedbackScreen {
            enabled,
            sending: false,
            delivered: false,
            status: if enabled { IMAGE_LIMIT } else { DISABLED }.to_owned(),
        };
        Self {
            endpoint,
            client,
            state: Arc::new(Mutex::new(State { screen, last: None })),
        }
    }

    pub fn screen(&self) -> FeedbackScreen {
        lock(&self.state).screen.clone()
    }

    /// Call only from a user-initiated send. File reads and the HTTPS POST
    /// happen on a worker, in picker order, and only a matching receipt counts.
    pub fn send(&self, message: &str, selected: &[PathBuf]) -> Result<(), String> {
        let endpoint = self.endpoint.clone().ok_or(DISABLED)?;
        let mut state = lock(&self.state);
        if !state.screen.enabled {
            return Err(state.screen.status.clone());
        }
        let text = message.trim();
        let paths = validate(text, selected).inspect_err(|reason| {
            state.screen.status.clone_from(reason);
        })?;
        let text = text.to_owned();
        let client = Arc::clone(&self.client);
        let shared = Arc::clone(&self.state);
        state.screen.sending = true;
        state.screen.enabled = false;
        state.screen.status = "正在发送…".into();
        let spawned = thread::Builder::new()
            .name("easyddl-feedback".into())
            .spawn(move || {
                let result = submit(client.as_ref(), &endpoint, &text, &paths, &shared);
                let mut state = lock(&shared);
                state.screen.sending = false;
                state.screen.delivered = result.is_ok();
                state.screen.enabled = result.is_err();
                state.screen.status = result.err().unwrap_or_else(|| "反馈已送达".into());
            });
        if spawned.is_err() {
            state.screen.sending = false;
            state.screen.enabled = true;
            state.screen.status = FAILURE.into();
            return Err(FAILURE.into());
        }
        Ok(())
    }
}

fn validate(text: &str, selected: &[PathBuf]) -> Result<Vec<PathBuf>, String> {
    if text.is_empty() && selected.is_empty() {
        return Err("请填写反馈或添加图片。".into());
    }
    if text.encode_utf16().count() > MAX_TEXT {
        return Err("反馈文字不能超过 4000 字。".into());
    }
    let mut unique: Vec<PathBuf> = Vec::new();
    for path in selected {
        if !unique
            .iter()
            .any(|prior| prior.as_os_str().eq_ignore_ascii_case(path.as_os_str()))
        {
            if unique.len() == MAX_IMAGES {
                return Err(IMAGE_LIMIT.into());
            }
            unique.push(path.clone());
        }
    }
    Ok(unique)
}

fn image_format(bytes: &[u8]) -> Option<&'static str> {
    if bytes.len() < 12 {
        return None;
    }
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        Some("png")
    } else if bytes.starts_with(b"\xff\xd8\xff") {
        Some("jpg")
    } else if bytes.starts_with(b"RIFF") && &bytes[8..12] == b"WEBP" {
        Some("webp")
    } else if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        Some("gif")
    } else {
        None
    }
}

fn read_image(path: &Path) -> Result<(Vec<u8>, &'static str), String> {
    // The user may pick a cloud-backed Windows photo. Unlike executable
    // update data, this explicitly selected input can be a file placeholder.
    let file = std::fs::File::open(path).map_err(|_| BAD_FILE)?;
    let metadata = file.metadata().map_err(|_| BAD_FILE)?;
    if !metadata.is_file() {
        return Err(BAD_FILE.into());
    }
    if metadata.len() > MAX_IMAGE_BYTES as u64 {
        return Err(LARGE_FILE.into());
    }
    let bytes = files::read_limited(file, MAX_IMAGE_BYTES).map_err(|_| BAD_FILE)?;
    let format = image_format(&bytes).ok_or(BAD_FORMAT)?;
    Ok((bytes, format))
}

fn request_id(state: &Mutex<State>, fingerprint: [u8; 32]) -> Result<Uuid, String> {
    let mut state = lock(state);
    if let Some((digest, id)) = state.last {
        if digest == fingerprint {
            return Ok(id);
        }
    }
    let mut random = [0u8; 16];
    getrandom::fill(&mut random).map_err(|_| FAILURE)?;
    let id = uuid::Builder::from_random_bytes(random).into_uuid();
    state.last = Some((fingerprint, id));
    Ok(id)
}

fn submit(
    client: &dyn Transport,
    endpoint: &Url,
    text: &str,
    paths: &[PathBuf],
    state: &Mutex<State>,
) -> Result<(), String> {
    let mut body = String::from("{\"text\":");
    body.push_str(&serde_json::to_string(text).map_err(|_| "无法整理反馈。")?);
    body.push_str(",\"images\":[");
    for (i, path) in paths.iter().enumerate() {
        let (bytes, format) = read_image(path)?;
        if i > 0 {
            body.push(',');
        }
        // Format names and base64 are both closed alphabets, independent of
        // the local filename. Append in place to avoid duplicating 8 MB.
        body.push_str("{\"format\":\"");
        body.push_str(format);
        body.push_str("\",\"data\":\"");
        STANDARD.encode_string(bytes, &mut body);
        body.push_str("\"}");
    }
    let id = request_id(state, Sha256::digest(body.as_bytes()).into())?.to_string();
    body.push_str("],\"id\":\"");
    body.push_str(&id);
    body.push_str("\"}");
    let response = client.request(Request::Feedback(endpoint, body.as_bytes()))?;
    match response.status {
        200 | 201 => (),
        429 => return Err("发送过于频繁，请稍后再试。".into()),
        _ => return Err(FAILURE.into()),
    }
    let bytes = files::read_limited(response.body, 512).map_err(|_| NO_RECEIPT)?;
    let receipt: Value = serde_json::from_slice(&bytes).map_err(|_| NO_RECEIPT)?;
    if receipt["received"] == true && receipt["id"] == id {
        Ok(())
    } else {
        Err(NO_RECEIPT.into())
    }
}
