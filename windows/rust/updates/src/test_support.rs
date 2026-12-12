//! The test transport never opens a socket. An exhausted queue simulates an
//! unavailable network, so no test can silently fall back to a real service.
use crate::{
    lock,
    net::{Request, Response, Transport},
    Kind, Release,
};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{
    collections::VecDeque,
    io::Cursor,
    sync::Mutex,
    thread,
    time::{Duration, Instant},
};

enum Reply {
    Body(u16, Vec<u8>),
    Redirect(u16, String),
    Receipt(u16),
}

#[derive(Default)]
pub(crate) struct Offline {
    queue: Mutex<VecDeque<Reply>>,
    urls: Mutex<Vec<String>>,
    messages: Mutex<Vec<Value>>,
}

impl Offline {
    pub fn respond(&self, status: u16, body: impl AsRef<[u8]>) {
        lock(&self.queue).push_back(Reply::Body(status, body.as_ref().to_owned()));
    }

    pub fn redirect(&self, status: u16, location: &str) {
        lock(&self.queue).push_back(Reply::Redirect(status, location.into()));
    }

    pub fn confirm(&self, status: u16) {
        lock(&self.queue).push_back(Reply::Receipt(status));
    }

    pub fn requests(&self) -> Vec<String> {
        lock(&self.urls).clone()
    }
    pub fn messages(&self) -> Vec<Value> {
        lock(&self.messages).clone()
    }
}

impl Transport for Offline {
    fn request(&self, request: Request<'_>) -> Result<Response, String> {
        let url = match request {
            Request::Catalog(url) | Request::Download(url) => url,
            Request::Feedback(url, bytes) => {
                lock(&self.messages).push(serde_json::from_slice(bytes).unwrap());
                url
            }
        };
        lock(&self.urls).push(url.to_string());
        let reply = lock(&self.queue).pop_front().ok_or("offline")?;
        let (status, location, bytes) = match reply {
            Reply::Body(status, bytes) => (status, None, bytes),
            Reply::Redirect(status, location) => (status, Some(location), Vec::new()),
            Reply::Receipt(status) => {
                let messages = lock(&self.messages);
                let id = &messages.last().unwrap()["id"];
                let body = json!({"id":id, "received":true}).to_string();
                (status, None, body.into_bytes())
            }
        };
        Ok(Response {
            status,
            location,
            body: Box::new(Cursor::new(bytes)),
        })
    }
}

pub(crate) fn release(kind: Kind, version: &str, bytes: &[u8]) -> Release {
    Release {
        version: version.into(),
        kind,
        bytes: bytes.len() as u64,
        digest: format!("sha256:{:x}", Sha256::digest(bytes)),
    }
}

pub(crate) fn record(release: &Release) -> Value {
    let name = release.file_name();
    json!({
        "tag_name": format!("v{}",release.version),
        "draft":false, "prerelease":false,
        "assets":[ {
            "name":name, "state":"uploaded",
            "size":release.bytes, "digest":release.digest,
            "browser_download_url":format!(
                "https://github.com/Gni233/EasyDDL/releases/download/v{}/{name}",release.version),
        }]
    })
}

pub(crate) fn wait_until(mut condition: impl FnMut() -> bool) {
    let deadline = Instant::now() + Duration::from_secs(5);
    while !condition() {
        assert!(
            Instant::now() < deadline,
            "worker did not reach expected state"
        );
        thread::park_timeout(Duration::from_millis(5));
    }
}
