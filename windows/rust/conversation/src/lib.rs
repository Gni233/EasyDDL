//! Conversation coordinator for the native desktop actor.
//!
//! The owner serializes commands, saves Inbox transactions, and executes
//! explicitly returned UI/source effects. This crate retains the transient
//! transcript, previews, approvals, and request receipts only in memory.
#![forbid(unsafe_code)]

mod session;
mod source;
mod view;
mod worker;

pub use easyddl_intake::{Context, ReplyKind, INTAKE_EXAMPLE, PASTE_EXAMPLE, PASTE_PLACEHOLDER};
pub use view::{Button, ButtonId, ButtonKind, Effect, Message, Receipt, Role};

use easyddl_actions::Connection;
use easyddl_domain::Inbox;
use easyddl_model::{Configuration, DesktopModel};
use easyddl_sources::{Checked, Outcome};
use session::Session;
use std::{collections::VecDeque, path::Path, sync::Arc};

const BUSY: &str = "上一条要求仍在处理中。";
const EMPTY_MODEL: &str = "请先配置模型，再启用 Agent。";
const OFFLINE_MODEL: &str = "离线模式下不能启用 Agent。";
const DRAFT_LIMIT: usize = 8;

struct Environment {
    model: DesktopModel,
    clients: Arc<dyn worker::Clients>,
    connections: Vec<Connection>,
    configuration: Option<Configuration>,
    enabled: bool,
    offline: bool,
    history_only: bool,
    dark: bool,
}

impl Environment {
    fn configuration(&self) -> Option<Configuration> {
        if self.offline {
            return None;
        }
        self.model.configuration().ok().filter(|config| {
            config.configured() && easyddl_model::endpoint(&config.endpoint).is_ok()
        })
    }

    fn authorized(&self) -> bool {
        self.enabled
            && !self.offline
            && self
                .configuration
                .as_ref()
                .is_some_and(|c| self.model.matches_configuration(c))
    }
}

pub struct Conversation {
    env: Environment,
    current: Session,
    drafts: VecDeque<Session>,
    revision: u64,
}

impl Conversation {
    /// Pass the inbox directory. An offline instance cannot start a model,
    /// browser, installed-app lookup or source request.
    pub fn new(root: &Path, offline: bool) -> Self {
        let model = DesktopModel::new(root);
        let mut env = Environment {
            clients: Arc::new(model.clone()),
            connections: Vec::new(),
            model,
            configuration: None,
            enabled: false,
            offline,
            history_only: false,
            dark: false,
        };
        env.configuration = env.configuration();
        let mut current = Session::new(Context::General);
        current.draft = INTAKE_EXAMPLE.to_owned();
        Self {
            env,
            current,
            drafts: VecDeque::new(),
            revision: 1,
        }
    }

    /// Set once at startup before opening a conversation.
    pub fn restrict_to_history(&mut self) {
        self.env.history_only = true;
        self.current.restrict_to_history();
    }

    pub fn set_connections(&mut self, connections: Vec<Connection>) {
        self.current.agent.set_connections(&connections);
        self.current.local.set_connections(connections.clone());
        self.env.connections = connections;
    }

    pub fn set_system_dark(&mut self, dark: bool) {
        self.env.dark = dark;
        self.current.agent.set_system_dark(dark);
        for draft in &mut self.drafts {
            draft.agent.set_system_dark(dark);
        }
    }

    pub fn configured(&self) -> bool {
        self.env.configuration.is_some()
    }

    pub fn agent(&self) -> bool {
        self.env.enabled
    }

    pub fn set_agent(&mut self, enabled: bool) -> Result<(), String> {
        if self.busy() {
            return Err(BUSY.into());
        }
        if enabled {
            if self.env.offline {
                return Err(OFFLINE_MODEL.into());
            }
            if self.env.configuration != self.env.configuration() {
                self.refresh_model();
            }
            if !self.configured() {
                return Err(EMPTY_MODEL.into());
            }
        }
        if self.env.enabled != enabled {
            self.env.enabled = enabled;
            self.current.switch_mode();
            for draft in &mut self.drafts {
                draft.switch_mode();
            }
            self.bump();
        }
        Ok(())
    }

    /// Call after changes to the model, credential, prompt or tone, even when
    /// the endpoint did not change. A different endpoint needs a fresh opt-in.
    pub fn refresh_model(&mut self) {
        let next = self.env.configuration();
        if self.env.configuration != next || next.is_none() {
            self.env.enabled = false;
        }
        self.env.configuration = next;
        self.current.invalidate_agent();
        for draft in &mut self.drafts {
            draft.invalidate_agent();
        }
        self.bump();
    }

    pub fn busy(&self) -> bool {
        self.current.busy() || self.drafts.iter().any(Session::busy)
    }

    /// An outstanding external receipt is independent of the model worker.
    /// This lets the user finish configuring other sources in the same card.
    pub fn pending_sources(&self) -> usize {
        self.current.pending.len() + self.drafts.iter().map(|s| s.pending.len()).sum::<usize>()
    }

    pub fn context(&self) -> Context {
        self.current.context
    }
    pub fn draft(&self) -> &str {
        &self.current.draft
    }
    pub fn transcript(&self) -> &[Message] {
        &self.current.log.rows
    }
    pub fn revision(&self) -> u64 {
        self.revision
    }

    fn bump(&mut self) {
        self.revision = self.revision.wrapping_add(1);
    }

    pub fn set_draft(&mut self, text: &str) {
        if self.current.draft != text {
            self.current.draft = text.to_owned();
            self.bump();
        }
    }

    /// Reopening the same page with no initial text is intentionally a no-op.
    /// Minimize, tray and focus transitions must not consume pending approvals.
    pub fn open(&mut self, context: Context, initial: &str) {
        if self.current.saving() {
            return;
        }
        if context != self.context() {
            let mut incoming = self
                .drafts
                .iter()
                .position(|s| s.context == context)
                .and_then(|index| self.drafts.remove(index))
                .unwrap_or_else(|| Session::new(context));
            incoming.configure(&self.env);
            let outgoing = std::mem::replace(&mut self.current, incoming);
            self.drafts.push_back(outgoing);
            if self.drafts.len() > DRAFT_LIMIT {
                // Prefer a dormant draft over an in-progress worker.
                if let Some(index) = self
                    .drafts
                    .iter()
                    .position(|s| !s.busy() && s.pending.is_empty())
                    .or_else(|| self.drafts.iter().position(|s| !s.busy()))
                {
                    self.drafts.remove(index);
                }
            }
            self.bump();
        }
        if !initial.is_empty() {
            self.set_draft(initial);
        }
    }

    /// Bind a focused draft to its evidence as soon as the item is opened.
    /// A synchronized replacement can legitimately reuse the same numeric ID.
    pub fn open_in(
        &mut self,
        inbox: &Inbox,
        context: Context,
        initial: &str,
    ) -> Result<(), String> {
        if self.current.saving() {
            return Err(BUSY.into());
        }
        if let Context::Item(id) | Context::Deadline(id) = context {
            if easyddl_actions::item_ref(inbox, id).is_none() {
                return Err(session::UNAVAILABLE.into());
            }
        }
        self.open(context, "");
        if !self.current.valid_target(inbox) {
            let mut replacement = Session::new(context);
            if !replacement.valid_target(inbox) {
                return Err(session::UNAVAILABLE.into());
            }
            replacement.configure(&self.env);
            self.current = replacement;
            self.bump();
        }
        if !initial.is_empty() {
            self.set_draft(initial);
        }
        Ok(())
    }

    pub fn examples(&self) -> Vec<(&'static str, &'static str)> {
        if self.context() == Context::General {
            easyddl_intake::examples(self.agent())
        } else {
            Vec::new()
        }
    }

    /// Starts a new conversation. No saved agenda, rule or memory is erased.
    pub fn reset(&mut self) {
        if self.current.saving() {
            return;
        }
        self.current = Session::new(Context::General);
        self.current.configure(&self.env);
        self.drafts.clear();
        self.bump();
    }

    pub fn submit(
        &mut self,
        inbox: &mut Inbox,
        text: &str,
        context: Context,
        now: i64,
    ) -> Vec<Effect> {
        if self.busy() {
            return Vec::new();
        }
        self.open(context, "");
        self.bump();
        self.current.submit(&self.env, inbox, text, now)
    }

    pub fn press(&mut self, inbox: &mut Inbox, id: ButtonId, now: i64) -> Vec<Effect> {
        if self.current.saving() {
            return Vec::new();
        }
        let Some(op) = self.current.log.action(id) else {
            return Vec::new();
        };
        if self.busy() && !self.current.can_cancel(op) {
            return Vec::new();
        }
        self.bump();
        self.current.press(&self.env, inbox, id, op, now)
    }

    /// Nonblocking. Keep polling while the window is hidden so a finished
    /// lookup is ready on return. Late work on discarded sessions has no receiver.
    pub fn poll(&mut self, inbox: &mut Inbox, now: i64) -> Vec<Effect> {
        if self.current.saving() {
            return Vec::new();
        }
        let mut effects = Vec::new();
        let mut changed = false;
        for session in std::iter::once(&mut self.current).chain(self.drafts.iter_mut()) {
            if let Some(result) = session.poll(&self.env, inbox, now) {
                changed = true;
                effects.extend(result);
            }
        }
        if changed {
            self.bump();
        }
        effects
    }

    /// The actor owns persistence and restores the pre-command inbox on
    /// failure. A successful receipt and follow-up effects only appear here.
    pub fn saved(&mut self, success: bool, now: i64) -> Vec<Effect> {
        if !self.current.saving() {
            return Vec::new();
        }
        self.bump();
        self.current.saved(&self.env, success, now)
    }

    pub fn finish(
        &mut self,
        receipt: Receipt,
        outcome: Outcome,
        text: &str,
        now: i64,
    ) -> Vec<Effect> {
        self.finish_source(receipt, outcome, text, &[], now)
    }

    /// As finish(), with a "查看事项" action for verified source item IDs.
    pub fn finish_checked(&mut self, receipt: Receipt, checked: &Checked, now: i64) -> Vec<Effect> {
        self.finish_source(receipt, checked.outcome, &checked.text, &checked.ids, now)
    }

    fn finish_source(
        &mut self,
        receipt: Receipt,
        outcome: Outcome,
        text: &str,
        ids: &[i64],
        now: i64,
    ) -> Vec<Effect> {
        let delivered = std::iter::once(&mut self.current)
            .chain(self.drafts.iter_mut())
            .any(|session| session.finish(receipt, outcome, text, ids, now));
        if delivered {
            self.bump();
        }
        Vec::new()
    }

    pub fn memory(&mut self, inbox: &Inbox, now: i64) -> Vec<Effect> {
        if self.busy() {
            return Vec::new();
        }
        self.open(Context::General, "");
        self.bump();
        self.current.memory(&self.env, inbox, now)
    }

    pub fn rules(&mut self, inbox: &mut Inbox, now: i64) -> Vec<Effect> {
        if self.busy() {
            return Vec::new();
        }
        self.open(Context::General, "");
        self.bump();
        self.current.rules(&self.env, inbox, now)
    }

    pub fn manual(
        &mut self,
        inbox: &mut Inbox,
        channel: &str,
        origin: &str,
        body: &str,
        kind: &str,
        now: i64,
    ) -> Vec<Effect> {
        if self.busy() {
            return Vec::new();
        }
        self.open(Context::General, "");
        self.bump();
        self.current
            .manual(&self.env, inbox, (channel, origin, body, kind), now)
    }
}

#[cfg(test)]
mod tests;
