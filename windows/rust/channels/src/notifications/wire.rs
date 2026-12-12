//! Strict framing for retained snapshots. A body alone is not evidence of a
//! successful snapshot: access must be granted before and after the records.
use super::Target;
use crate::{
    apps::valid_identity,
    bridge::{self, Cancel, Mode},
    common::*,
};
use easyddl_domain::{Evidence, Input};
use std::{collections::BTreeSet, path::Path, sync::mpsc::SyncSender};

const LIMIT: usize = 100;

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Toast {
    pub(super) target: String,
    pub(super) title: String,
    pub(super) body: String,
    pub(super) time: i64,
    key: String,
}

impl Toast {
    pub(super) fn decode(line: &str) -> Option<Self> {
        if line.len() > 75_000 {
            return None;
        }
        let mut fields = line.split('\t');
        let tag = fields.next()?;
        let chat = match tag {
            "TOAST" => Some(fields.next()?),
            "APPTOAST" => None,
            _ => return None,
        };
        let time = fields.next()?.parse::<i64>().ok()?;
        if time <= 0 || day(time).is_none() {
            return None;
        }
        let target = if let Some(source) = chat {
            if !matches!(source, "QQ" | "WECHAT" | "CHAOXING") {
                return None;
            }
            source.to_owned()
        } else {
            let identity = decode(fields.next()?)?.to_lowercase();
            if !valid_identity(&identity) {
                return None;
            }
            identity
        };
        let title = decode(fields.next()?)?;
        let body = decode(fields.next()?)?;
        if body.trim().is_empty()
            || body.encode_utf16().count() > 12_000
            || title.encode_utf16().count() > 240
        {
            return None;
        }
        let key = if chat.is_some() {
            let id = decode(fields.next()?)?;
            if id.trim().is_empty() || id.encode_utf16().count() > 12_500 {
                return None;
            }
            format!("windows-notification:{id}")
        } else {
            String::new()
        };
        if fields.next().is_some() {
            return None;
        }
        Some(Self {
            target,
            title,
            body,
            time,
            key,
        })
    }
    pub(super) fn chat_input(self) -> Input {
        Input {
            evidence: Evidence {
                channel: self.target,
                origin: self.title,
                body: self.body,
                time: self.time,
                key: self.key,
                ..Evidence::default()
            },
            ..Input::default()
        }
    }
}

pub(super) enum Record {
    State(String),
    Message(Toast),
}

pub(super) fn watch(
    bridge: &Path,
    targets: &BTreeSet<String>,
    ask: bool,
    retained: bool,
    tx: SyncSender<Record>,
    cancel: &Cancel,
) -> Result<(), String> {
    let permission = match (ask, retained) {
        (true, true) => "ask",
        (false, true) => "quiet",
        (true, false) => "ask-live",
        (false, false) => "quiet-live",
    };
    let mut args = vec![
        "watch".to_owned(),
        std::process::id().to_string(),
        permission.to_owned(),
    ];
    let mut request = String::new();
    for id in targets.iter().filter(|id| !CHATS.contains(&id.as_str())) {
        request.push_str(&encode(id));
        request.push('\n');
    }
    if !request.is_empty() {
        args.push("apps".to_owned());
    }
    let mut allowed = false;
    let code = bridge::run(bridge, &args, &request, Mode::Watch, cancel, |line| {
        if let Some(state) = line.strip_prefix("STATE\t") {
            let code = state.split_once('\t').map_or("ERROR", |(code, _)| code);
            allowed = code == "ALLOWED";
            tx.send(Record::State(code.to_owned()))
                .map_err(|_| bridge::CANCELLED)?;
        } else if allowed {
            if let Some(toast) = Toast::decode(line).filter(|t| targets.contains(&t.target)) {
                tx.send(Record::Message(toast))
                    .map_err(|_| bridge::CANCELLED)?;
            }
        }
        Ok(())
    })?;
    if code != 0 {
        return Err("通知接入失败，可重试。".into());
    }
    Ok(())
}

#[derive(Debug, Default)]
pub(super) struct Snapshot {
    pub(super) messages: Vec<Toast>,
    pub(super) partial: bool,
    pub(super) available: bool,
}

#[derive(Default)]
struct Reader {
    messages: Vec<Toast>,
    partial: bool,
    allowed: bool,
    done: bool,
    invalid: bool,
}

impl Reader {
    fn line(&mut self, target: &Target, line: &str) {
        if self.done || self.invalid {
            self.invalid = true;
            return;
        }
        if line == "STATE\tALLOWED\t" && !self.allowed {
            self.allowed = true;
            return;
        }
        if !self.allowed {
            self.invalid = true;
            return;
        }
        if let Some(rest) = line.strip_prefix("STATE\tDONE\t") {
            if !rest.is_empty() && rest != target.source() {
                self.invalid = true;
                return;
            }
            self.partial |= !rest.is_empty();
            self.done = true;
            return;
        }
        let prefix = if target.app.is_some() {
            "APPTOAST\t"
        } else {
            "TOAST\t"
        };
        if !line.starts_with(prefix) {
            self.invalid = true;
            return;
        }
        let Some(toast) = Toast::decode(line) else {
            self.partial = true;
            return;
        };
        if toast.target != target.id {
            self.partial = true;
            return;
        }
        if self.messages.contains(&toast) {
            return;
        }
        if self.messages.len() >= LIMIT {
            self.partial = true;
            return;
        }
        self.messages.push(toast);
    }
    fn finish(mut self) -> Snapshot {
        if self.invalid || !self.done {
            return Snapshot::default();
        }
        self.messages.sort_by_key(|m| m.time);
        Snapshot {
            messages: self.messages,
            partial: self.partial,
            available: true,
        }
    }
}

pub(super) fn snapshot(
    bridge: &Path,
    target: &Target,
    cancel: &Cancel,
) -> Result<Snapshot, String> {
    let (args, request) = if target.app.is_some() {
        (
            vec!["notification-app-snapshot".to_owned()],
            format!("{}\n", encode(&target.id)),
        )
    } else {
        (
            vec!["notification-snapshot".to_owned(), target.id.clone()],
            String::new(),
        )
    };
    let mut reader = Reader::default();
    let code = bridge::run(bridge, &args, &request, Mode::Snapshot, cancel, |line| {
        reader.line(target, line);
        Ok(())
    });
    cancel.check()?;
    Ok(if matches!(code, Ok(0)) {
        reader.finish()
    } else {
        Snapshot::default()
    })
}

#[cfg(test)]
mod tests;
