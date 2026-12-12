//! In-memory course protocol for isolated desktop UI tests.
//!
//! Add this crate only as a dev-dependency. Start with a temporary directory,
//! a synthetic Inbox and Assignments::set_offline(true). The adapter has no
//! transport and only retains opaque request ids and counts. Nothing can mark
//! a handoff confirmed until the test explicitly supplies a matching reply.

#![forbid(unsafe_code)]

use base64::{engine::general_purpose::STANDARD, Engine};
use easyddl_assignments::{Assignments, CourseHost};
use easyddl_courses::Event;
use easyddl_domain::Inbox;
use serde::Deserialize;
use std::{cell::RefCell, collections::HashMap};

const UNKNOWN: &str = "模拟作答窗口不存在。";
const INVALID: &str = "模拟作答指令格式无效。";
const NO_PENDING: &str = "模拟作答区没有待确认的草稿。";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Action {
    Transfer,
    Save,
    Submit,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Reply {
    Confirmed,
    Unavailable,
    Manual,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Handoff {
    pub token: u64,
    pub id: String,
    pub action: Action,
    /// Unicode code points. The fixture never retains answer text or paths.
    pub text_len: usize,
    pub file_count: usize,
}

impl Handoff {
    fn decode(token: u64, encoded: &str) -> Result<Self, String> {
        #[derive(Deserialize)]
        struct Payload {
            id: String,
            text: String,
            files: Vec<String>,
            action: Option<String>,
        }
        let bytes = STANDARD.decode(encoded).map_err(|_| INVALID)?;
        let payload: Payload = serde_json::from_slice(&bytes).map_err(|_| INVALID)?;
        let action = match payload.action.as_deref() {
            Some("save") => Action::Save,
            Some("submit") => Action::Submit,
            Some("") | None => Action::Transfer,
            _ => return Err(INVALID.into()),
        };
        if payload.id.len() != 36
            || !payload.id.bytes().enumerate().all(|(i, b)| match i {
                8 | 13 | 18 | 23 => b == b'-',
                _ => b.is_ascii_hexdigit(),
            })
        {
            return Err(INVALID.into());
        }
        Ok(Self {
            token,
            id: payload.id,
            action,
            text_len: payload.text.chars().count(),
            file_count: payload.files.len(),
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Operation {
    Inline(i64),
    Platform(i64),
    Preview,
    Show,
    Hide,
    Resize,
    Focus,
    Draft(Action),
    Close,
}

#[derive(Default)]
struct State {
    next: u64,
    sessions: HashMap<u64, Operation>,
    pending: HashMap<u64, Handoff>,
    latest: Option<Handoff>,
    log: Vec<(u64, Operation)>,
    events: Vec<Event>,
}

#[derive(Default)]
pub struct Host {
    state: RefCell<State>,
}

impl Host {
    pub fn new() -> Self {
        Self::default()
    }

    fn start(&mut self, window: Operation) -> u64 {
        let state = self.state.get_mut();
        state.next += 1;
        let token = state.next;
        state.sessions.insert(token, window);
        state.log.push((token, window));
        let ready = if window == Operation::Preview {
            "MEDIA_READY"
        } else {
            "WORK_READY"
        };
        state.events.push(Event::Work(token, ready.into()));
        token
    }

    pub fn latest(&self) -> Option<Handoff> {
        self.state.borrow().latest.clone()
    }

    pub fn log(&self) -> Vec<(u64, Operation)> {
        self.state.borrow().log.clone()
    }

    pub fn respond(&self, reply: Reply) -> Result<(), String> {
        let token = self.latest().ok_or(NO_PENDING)?.token;
        self.respond_to(token, reply)
    }

    pub fn respond_to(&self, token: u64, reply: Reply) -> Result<(), String> {
        let mut state = self.state.borrow_mut();
        let handoff = state.pending.get(&token).ok_or(NO_PENDING)?;
        let kind = match reply {
            Reply::Confirmed => "WORK_NATIVE_DRAFT_CONFIRMED",
            Reply::Unavailable => "WORK_NATIVE_DRAFT_UNAVAILABLE",
            Reply::Manual => "WORK_NATIVE_DRAFT_ACTION_UNAVAILABLE",
        };
        let line = format!("{kind}\t{}", handoff.id);
        if reply != Reply::Manual {
            state.pending.remove(&token);
        }
        state.events.push(Event::Work(token, line));
        Ok(())
    }

    /// Stage a non-receipt notification. Confirmation can only be requested
    /// through respond / respond_to for a recorded handoff.
    pub fn emit(&self, token: u64, line: &str) -> Result<(), String> {
        let mut state = self.state.borrow_mut();
        if !state.sessions.contains_key(&token) {
            return Err(UNKNOWN.into());
        }
        if !matches!(
            line,
            "WORK_LOGIN"
                | "WORK_READY"
                | "WORK_RETURN"
                | "WORK_DRAFT_DIRTY"
                | "WORK_DRAFT_CLEAN"
                | "WORK_EDITOR_BACKED_UP"
                | "WORK_EDITOR_UNSAVED"
                | "WORK_EDITOR_SAVE_FAILED"
                | "WORK_EDITOR_UNMATCHED"
                | "WORK_EDITOR_ATTACHMENT_UNAVAILABLE"
                | "WORK_FOCUS_NEXT"
                | "WORK_FOCUS_PREVIOUS"
                | "WORK_STALE"
                | "WORK_ERROR"
                | "WORK_INTERRUPTED"
                | "MEDIA_READY"
        ) {
            return Err(INVALID.into());
        }
        state.events.push(Event::Work(token, line.into()));
        if matches!(line, "WORK_STALE" | "WORK_ERROR" | "WORK_INTERRUPTED") {
            state.sessions.remove(&token);
            state.pending.remove(&token);
            state.events.push(Event::Closed(token));
        }
        Ok(())
    }

    pub fn poll(&self) -> Vec<Event> {
        std::mem::take(&mut self.state.borrow_mut().events)
    }

    pub fn deliver(&self, assignments: &mut Assignments) {
        for event in self.poll() {
            assignments.on_course(&event);
        }
    }
}

impl CourseHost for Host {
    fn synthetic(&self) -> bool {
        true
    }

    fn assignment(&mut self, _: &Inbox, id: i64, hwnd: isize, _: &str) -> Result<u64, String> {
        Ok(self.start(if hwnd == 0 {
            Operation::Platform(id)
        } else {
            Operation::Inline(id)
        }))
    }

    fn preview(&mut self, _: &str, hwnd: isize) -> Result<u64, String> {
        if hwnd == 0 {
            return Err(INVALID.into());
        }
        Ok(self.start(Operation::Preview))
    }

    fn command(&self, token: u64, command: &str) -> Result<(), String> {
        let mut state = self.state.borrow_mut();
        let session = *state.sessions.get(&token).ok_or(UNKNOWN)?;
        let op = match command {
            "show" => Operation::Show,
            "hide" => Operation::Hide,
            "focus" => Operation::Focus,
            "resize" => Operation::Resize,
            other if matches!(session, Operation::Inline(_)) => {
                if state.pending.contains_key(&token) {
                    return Err("模拟草稿仍在等待确认。".into());
                }
                let handoff = Handoff::decode(token, other.strip_prefix("draft ").ok_or(INVALID)?)?;
                let action = handoff.action;
                state.latest = Some(handoff.clone());
                state.pending.insert(token, handoff);
                Operation::Draft(action)
            }
            _ => return Err(INVALID.into()),
        };
        state.log.push((token, op));
        Ok(())
    }

    fn close(&mut self, token: u64) {
        let state = self.state.get_mut();
        if state.sessions.remove(&token).is_some() {
            state.pending.remove(&token);
            state.log.push((token, Operation::Close));
            state.events.push(Event::Closed(token));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use easyddl_assignments::Open;
    use easyddl_domain::Item;

    #[test]
    fn host_only_runs_offline_and_never_acks_without_an_explicit_response() {
        let directory = tempfile::tempdir().unwrap();
        let mut ui = Assignments::new(directory.path());
        let mut host = Host::new();
        let mut inbox = Inbox::default();
        let id = inbox.insert(Item {
            kind: "HOMEWORK".into(),
            title: "模拟练习".into(),
            link: "https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId=8".into(),
            ..Default::default()
        });
        ui.follow(&mut host, inbox.item(id));
        ui.set_text("本地".into()).unwrap();
        assert!(ui.open(&mut host, &inbox, 1, Open::Save).is_err());
        assert!(host.log().is_empty());
        ui.set_offline(true);
        ui.open(&mut host, &inbox, 1, Open::Save).unwrap();
        host.deliver(&mut ui);
        let handoff = host.latest().unwrap();
        assert_eq!(handoff.action, Action::Save);
        assert_eq!(handoff.text_len, 2);
        assert_eq!(handoff.file_count, 0);
        assert!(host
            .emit(handoff.token, "WORK_NATIVE_DRAFT_CONFIRMED")
            .is_err());
        host.respond(Reply::Manual).unwrap();
        host.deliver(&mut ui);
        ui.flush().unwrap();
        assert!(ui.needs_exit_confirmation());
        host.respond(Reply::Confirmed).unwrap();
        host.deliver(&mut ui);
        ui.flush().unwrap();
        assert!(!ui.needs_exit_confirmation());
        assert!(host.respond(Reply::Confirmed).is_err());
        host.emit(handoff.token, "WORK_STALE").unwrap();
        host.deliver(&mut ui);
        assert!(ui.view().inline_title.is_none());
        assert!(host.emit(handoff.token, "WORK_DRAFT_DIRTY").is_err());
    }
}
