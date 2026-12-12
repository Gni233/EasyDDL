use std::{
    io::{self, Write},
    path::Path,
};

use base64::{engine::general_purpose::STANDARD, Engine};
use serde::Deserialize;
use serde_json::{json, Value};
use zeroize::Zeroizing;

use crate::store::attachment_path;

pub(crate) const SAVE_FAILED: &str = "WORK_EDITOR_SAVE_FAILED";
pub(crate) const UNMATCHED: &str = "WORK_EDITOR_UNMATCHED";
pub(crate) const ATTACHMENT_UNAVAILABLE: &str = "WORK_EDITOR_ATTACHMENT_UNAVAILABLE";
pub(crate) const UNAVAILABLE: &str = "WORK_NATIVE_DRAFT_UNAVAILABLE";
pub(crate) const CONFIRMED: &str = "WORK_NATIVE_DRAFT_CONFIRMED";
pub(crate) const ACTION_UNAVAILABLE: &str = "WORK_NATIVE_DRAFT_ACTION_UNAVAILABLE";
pub(crate) const CLEAN: &str = "WORK_DRAFT_CLEAN";

pub(crate) fn emit(event: impl AsRef<str>) {
    let mut stdout = io::stdout().lock();
    let _ = writeln!(stdout, "{}", event.as_ref()).and_then(|_| stdout.flush());
}

pub(crate) fn evidence(kind: &str, payload: &Value) -> Option<String> {
    let contents = payload.to_string();
    (contents.len() <= 370_000).then(|| format!("{kind}\t{}", STANDARD.encode(contents)))
}

pub(crate) fn send_status(pages: &[Value]) {
    if let Some(event) = evidence("WORK_STATUS", &json!({"pages": pages})) {
        emit(event);
    }
}

pub(crate) fn detail_event(raw: &str) -> String {
    format!("WORK_DETAIL\t{}", STANDARD.encode(raw))
}

pub(crate) fn valid_attempt(id: &str) -> bool {
    id.len() == 32
        && id
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

fn valid_summary(id: &str) -> bool {
    id.len() == 36
        && id.bytes().enumerate().all(|(index, b)| match index {
            8 | 13 | 18 | 23 => b == b'-',
            _ => b.is_ascii_hexdigit(),
        })
}

#[derive(Debug, Deserialize)]
pub(crate) struct NativeDraft {
    pub id: String,
    pub text: String,
    pub files: Vec<String>,
    action: Option<String>,
}

impl NativeDraft {
    pub fn decode(encoded: &str) -> Option<Self> {
        let raw = Zeroizing::new(STANDARD.decode(encoded).ok()?);
        let draft: Self = serde_json::from_slice(&raw).ok()?;
        (valid_summary(&draft.id)
            && (!draft.text.is_empty() || !draft.files.is_empty())
            && draft
                .files
                .iter()
                .all(|path| attachment_path(Path::new(path))))
        .then_some(draft)
    }

    pub fn requested_action(&self) -> Option<&str> {
        self.action
            .as_deref()
            .filter(|a| matches!(*a, "save" | "submit"))
    }
}
