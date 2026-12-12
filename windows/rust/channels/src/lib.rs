//! User-authorized Windows chat history, application filters and notification replay.
//!
//! A Channels instance owns its bridge tasks. Constructing it performs no I/O.
//! Poll on the application's owning thread. Import each Batch via the normal
//! inbox pipeline, persist the changed inbox, then acknowledge that batch.
//! If import or persistence fails, drop the batch to retain the previous cursor.
mod apps;
mod bridge;
mod commands;
mod common;
mod feedback;
mod history;
mod notifications;

pub use apps::{
    bindings, built_in, catalog, change_bindings, installed, known_names, link_query, matching,
    prepare_apps, prepare_apps_model, prepare_apps_with, query_links, valid_identity, App, Binding,
    Change,
};
pub use commands::{app_requests, dedicated_instruction, local_scope, AppRequest};
pub use easyddl_course_links::group_key;
pub use feedback::{apply_suggestion, keep, suggestion, suggestion_for, Suggestion};
pub use history::{
    evidence_key, history, homework_start, legacy_evidence_key, verified_course_groups,
    verified_course_groups_for, verified_course_groups_with, HistoryMode, HistoryStatus,
};
pub use notifications::{
    enabled, notification_scope, toast_scope, NotificationStatus, SourceStatus,
    NOTIFICATION_SETTINGS,
};

use easyddl_domain::{Inbox, Input};
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Origin {
    History { source: String, index: usize },
    Replay { target: String },
    Live,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Completion {
    pub origin: Origin,
    pub cancelled: bool,
    pub text: String,
}

pub enum Event {
    Status(String),
    Error(String),
    Batch(Batch),
}

enum Receipt {
    History(Box<history::Checked>),
    Notice(Box<notifications::Notice>),
}

/// A consumable receipt. Take messages using std::mem::take so the owner can
/// acknowledge even a complete scan that produced no new inbox entries.
pub struct Batch {
    pub source: String,
    pub messages: Vec<Input>,
    signals: Vec<feedback::Signal>,
    receipt: Receipt,
}

impl Batch {
    pub fn origin(&self) -> Origin {
        match &self.receipt {
            Receipt::History(check) => check.origin(),
            Receipt::Notice(notice) => notice.origin(),
        }
    }
    pub fn partial(&self) -> bool {
        match &self.receipt {
            Receipt::History(check) => check.partial(),
            Receipt::Notice(notice) => notice.partial(),
        }
    }
    pub fn successful(&self) -> bool {
        match &self.receipt {
            Receipt::History(check) => check.successful(),
            Receipt::Notice(notice) => notice.successful(),
        }
    }
}

pub const MANUAL_CHAT: &str = "读取其他应用的系统通知需要 Windows 11 通知版。当前版本可以补收 QQ 和微信的聊天历史，截止提醒照常发送。";

pub struct Channels {
    dir: PathBuf,
    bridge: PathBuf,
    history: history::History,
    notices: notifications::Notifications,
    history_only: bool,
    completed: Vec<Completion>,
}

impl Channels {
    pub fn new(dir: &Path, bridge: &Path) -> Self {
        Self {
            dir: dir.to_owned(),
            bridge: bridge.to_owned(),
            history: history::History::default(),
            notices: notifications::Notifications::default(),
            history_only: false,
            completed: vec![],
        }
    }

    /// The EXE and ZIP have no package identity. Preserve the MSIX preference on disk.
    pub fn restrict_to_history(&mut self) {
        self.history_only = true;
    }

    pub fn busy(&self) -> bool {
        self.history_running()
            || self.opening()
            || self.notices.running()
            || self.notices.replaying()
    }

    /// Quietly resume a previously enabled listener. No permission or chat UI.
    pub fn resume(&mut self, inbox: &Inbox) -> Result<(), String> {
        if !self.history_only && enabled(&self.dir) {
            self.start_notifications(inbox, false, true)
        } else {
            Ok(())
        }
    }

    pub fn start_notifications(
        &mut self,
        inbox: &Inbox,
        ask: bool,
        include_retained: bool,
    ) -> Result<(), String> {
        if self.history_only {
            return Err(MANUAL_CHAT.into());
        }
        self.notices
            .start(&self.dir, &self.bridge, inbox, ask, include_retained)
    }

    pub fn stop_notifications(&mut self) -> Result<(), String> {
        self.notices.stop(&self.dir)
    }
    pub fn listening(&self) -> bool {
        self.notices.listening()
    }
    pub fn notification_code(&self) -> &str {
        self.notices.code()
    }
    pub fn notifications(&self, inbox: &Inbox) -> NotificationStatus {
        if self.history_only {
            return NotificationStatus {
                code: "NO_PACKAGE".into(),
                text: MANUAL_CHAT.into(),
                ..NotificationStatus::default()
            };
        }
        self.notices.status(&self.dir, inbox)
    }

    /// Call after a confirmed change to rules, applications or learned shapes.
    pub fn refresh(&mut self, inbox: &Inbox) -> Result<(), String> {
        self.history.refresh(&self.dir, inbox);
        if self.history_only {
            return Ok(());
        }
        self.notices.refresh(&self.dir, &self.bridge, inbox)
    }

    /// Queue one platform (QQ/WECHAT) or a confirmed application's identity.
    pub fn replay(&mut self, inbox: &Inbox, target: &str) -> Result<(), String> {
        self.replay_kind(inbox, target, "")
    }

    /// A category-specific app read does not replace the whole-app checkpoint.
    pub fn replay_kind(&mut self, inbox: &Inbox, target: &str, kind: &str) -> Result<(), String> {
        if self.history_only {
            return Err(MANUAL_CHAT.into());
        }
        self.notices.replay(&self.dir, inbox, target, kind)
    }

    pub fn cancel_replay(&mut self) {
        self.notices.cancel_replay();
    }
    pub fn history(&self, inbox: &Inbox, source: &str) -> Vec<HistoryStatus> {
        self.history.list(&self.dir, inbox, source)
    }

    /// One-shot authorization for search-term lookup in the next explicitly
    /// approved Agent chat scan. Local scans bypass both credentials and model
    /// terms. Passing false also revokes a pending lookup, but cannot retract
    /// a request already sent to the provider.
    pub fn set_model_enabled(&mut self, enabled: bool) {
        self.history.set_model_enabled(enabled);
    }

    /// Start only after confirmation of the currently displayed group range.
    pub fn start_history(
        &mut self,
        inbox: &Inbox,
        source: &str,
        index: usize,
        mode: HistoryMode,
    ) -> Result<(), String> {
        self.history.start(
            &self.dir,
            &self.bridge,
            inbox,
            history::Choice::Index(source, index),
            mode,
        )
    }

    /// Reject a confirmation if its date range, learning or route changed.
    pub fn start_checked_history(
        &mut self,
        inbox: &Inbox,
        selected: &HistoryStatus,
        mode: HistoryMode,
    ) -> Result<(), String> {
        self.history.start(
            &self.dir,
            &self.bridge,
            inbox,
            history::Choice::Checked(selected),
            mode,
        )
    }

    pub fn cancel_history(&mut self) {
        self.history.cancel();
    }
    pub fn history_running(&self) -> bool {
        self.history.is_running()
    }
    pub fn open_chat(&mut self, source: &str) -> Result<(), String> {
        self.history.open(&self.bridge, source)
    }
    pub fn opening(&self) -> bool {
        self.history.opening()
    }
    pub fn take_opened(&mut self) -> Option<Result<(), String>> {
        self.history.take_opened()
    }
    pub fn qq_course(&self) -> String {
        history::qq_course(&self.dir)
    }
    pub fn set_qq_course(&mut self, value: &str) -> Result<(), String> {
        history::set_qq_course(&self.dir, value)
    }

    /// Nonblocking with respect to the bridge processes. The caller should
    /// process returned batches in order, including empty batches.
    pub fn poll(&mut self, inbox: &Inbox) -> Vec<Event> {
        let mut events = Vec::new();
        self.history
            .poll(&self.dir, inbox, &mut events, &mut self.completed);
        self.notices
            .poll(&self.dir, &self.bridge, inbox, &mut events);
        self.completed.extend(self.notices.take_completed());
        if self.completed.len() > 512 {
            self.completed.drain(..self.completed.len() - 512);
        }
        events
    }

    /// Terminal outcomes for stopped, stale or failed jobs without a batch.
    pub fn take_completed(&mut self) -> Vec<Completion> {
        self.completed.extend(self.notices.take_completed());
        std::mem::take(&mut self.completed)
    }

    /// Persist progress only after importing the messages transactionally.
    pub fn acknowledge(
        &mut self,
        inbox: &Inbox,
        batch: Batch,
        added: usize,
    ) -> Result<String, String> {
        let mut status = match batch.receipt {
            Receipt::History(check) => check.save(&self.dir, inbox, added)?,
            Receipt::Notice(notice) => {
                self.notices.acknowledge(&self.dir, inbox, *notice, added)?
            }
        };
        if feedback::observe(&self.dir, batch.signals, common::now()).is_err() {
            if !status.is_empty() {
                status.push('\n');
            }
            status.push_str("未能保存关键词核对记录。");
        }
        Ok(status)
    }
}

#[cfg(test)]
mod lifecycle;
#[cfg(test)]
mod test_support;
