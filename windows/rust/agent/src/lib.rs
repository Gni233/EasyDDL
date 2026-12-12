//! Windows Agent conversation and tool harness.
//!
//! The model only sees bounded, read-only projections of the inbox. A tool
//! proposal is inert until the user presses the corresponding one-use button.
//! The host runs model work off the UI thread, persists an accepted inbox, and
//! reports actual service results with the matching receipt.

#![forbid(unsafe_code)]

mod answer;
mod approval;
mod coverage;
mod records;
mod run;
mod tools;
mod wire;

pub use coverage::{missing_dated_chat_notice, requests_chat_check};
pub use easyddl_intake::{ActionKind, Context, ReplyKind};
pub use easyddl_model::TransportError;
pub use run::Profile;

use easyddl_appearance::Change;
use easyddl_domain::Inbox;
use easyddl_intake as intake;
use easyddl_model::{AgentEffort, DesktopModel};
use easyddl_rules::InstructionPlan;
use run::{Complete, Driver, Session, Step};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::path::PathBuf;
use std::sync::{
    atomic::{AtomicBool, AtomicU64, Ordering},
    Arc,
};
use tools::Proposal;
use wire::Slot;

const STALE: &str = "这次预览或请求已失效，请重新发送要求。";
const CONFIG_CHANGED: &str = "模型或对话设置已变化，请重新发送要求。";

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Effect {
    ChatCheck {
        source: String,
        index: usize,
        full: bool,
    },
    Lectures(easyddl_lectures::Request),
    ConnectUcas,
    EnableNotifications,
    Sources {
        source: String,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    Succeeded { added: usize },
    Partial { added: usize },
    Failed,
    Cancelled,
}

#[derive(Clone, Copy, Debug, Hash, PartialEq, Eq)]
pub struct Receipt(u64);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Action {
    turn: u64,
    index: usize,
    kind: ActionKind,
    remote: bool,
    appearance: bool,
}

impl Action {
    pub fn kind(&self) -> ActionKind {
        self.kind
    }
    /// Only continuations and reasoning-effort choices contact the model.
    pub fn needs_model(&self) -> bool {
        self.remote
    }
    /// Reload the theme after a successful Applied reply to this action.
    pub fn applies_appearance(&self) -> bool {
        self.appearance
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Button {
    pub label: String,
    pub action: Action,
}

#[derive(Clone, Default, Debug)]
pub struct Reply {
    pub kind: ReplyKind,
    pub text: String,
    pub buttons: Vec<Button>,
    pub ids: Vec<i64>,
    pub changed: bool,
    pub effect: Option<Effect>,
    pub receipt: Option<Receipt>,
    pub appearance: Option<Change>,
}

impl Reply {
    fn new(kind: ReplyKind, text: impl Into<String>) -> Self {
        Self {
            kind,
            text: text.into(),
            ..Self::default()
        }
    }
}

#[derive(Clone)]
enum Operation {
    Approve(Box<Proposal>),
    ApplyRules(Box<InstructionPlan>),
    UndoRules,
    UndoStatus,
    Decline(&'static str),
    Effort(Option<AgentEffort>),
    Continue,
    Service(Effect),
    OfferChat(String),
    Local(Arc<intake::Conversation>, intake::Action, PathBuf),
}

type Options = Vec<(String, Operation)>;

impl Operation {
    fn action(&self, turn: u64, index: usize) -> Action {
        let kind = match self {
            Self::Approve(_) | Self::ApplyRules(_) | Self::Effort(Some(_)) => ActionKind::Confirm,
            Self::Decline(_) | Self::Effort(None) => ActionKind::Cancel,
            Self::UndoRules | Self::UndoStatus => ActionKind::Undo,
            Self::Continue => ActionKind::Select,
            Self::Service(_) => ActionKind::Navigate,
            Self::OfferChat(_) => ActionKind::Inspect,
            Self::Local(_, action, _) => action.kind,
        };
        Action {
            turn,
            index,
            kind,
            remote: matches!(self, Self::Continue | Self::Effort(_)),
            appearance: matches!(self,Self::Approve(action) if matches!(action.as_ref(),Proposal::Appearance(_))),
        }
    }
}

#[derive(Clone)]
struct Pending {
    turn: u64,
    slot: Option<Slot>,
    options: Options,
    waiting: Option<Effect>,
    // Cloned workers share the one-use claim, so even two live snapshots
    // cannot apply a single approval or finish a receipt twice.
    used: Arc<AtomicBool>,
}

impl Pending {
    fn new(slot: Option<Slot>, options: Options, waiting: Option<Effect>) -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(1);
        Self {
            turn: NEXT.fetch_add(1, Ordering::Relaxed),
            slot,
            options,
            waiting,
            used: Arc::default(),
        }
    }
    fn claim(&self) -> Result<(), String> {
        if self.used.swap(true, Ordering::AcqRel) {
            Err(STALE.into())
        } else {
            Ok(())
        }
    }
    fn buttons(&self) -> Vec<Button> {
        self.options
            .iter()
            .enumerate()
            .map(|(index, (label, op))| Button {
                label: label.clone(),
                action: op.action(self.turn, index),
            })
            .collect()
    }
}

#[derive(Clone, Default)]
pub struct Conversation {
    session: Option<Session>,
    pending: Option<Pending>,
    services: Vec<(String, Effect)>,
    history_only: bool,
    chat_offer: Option<String>,
    system_dark: bool,
    disconnected: BTreeSet<String>,
    course_checking: bool,
    cancelled: Arc<AtomicBool>,
}

impl Conversation {
    pub fn restrict_to_history(&mut self) {
        self.history_only = true;
    }

    pub fn set_system_dark(&mut self, dark: bool) {
        self.system_dark = dark;
    }

    /// A runtime denial can supersede the saved notification preference.
    /// Retain only keys and a busy bit. Connection labels and histories must
    /// never become model input through this API.
    pub fn set_connections(&mut self, connections: &[easyddl_actions::Connection]) {
        use easyddl_actions::Health;
        self.course_checking = connections
            .iter()
            .any(|c| c.key == "course:UCAS" && c.recent_health == Health::Checking);
        self.disconnected = connections
            .iter()
            .filter(|c| {
                c.configured && c.automatic && !c.connected && c.recent_health != Health::Checking
            })
            .map(|c| c.key.clone())
            .collect();
    }

    /// An in-flight worker observes this flag before accepting a response or
    /// issuing another request. Host revision checks still own UI delivery.
    pub fn reset(&mut self) {
        self.cancelled.store(true, Ordering::Release);
        if let Some(pending) = &self.pending {
            pending.used.store(true, Ordering::Release);
        }
        *self = Self {
            system_dark: self.system_dark,
            history_only: self.history_only,
            disconnected: std::mem::take(&mut self.disconnected),
            course_checking: self.course_checking,
            ..Self::default()
        };
    }

    fn invalidate(&mut self) {
        self.services.clear();
        self.chat_offer = None;
        if let Some(pending) = self.pending.take() {
            pending.used.store(true, Ordering::Release);
            if let (Some(slot), Some(session)) = (pending.slot, &mut self.session) {
                session
                    .transcript
                    .resolve(Some(&slot), &json!({"status":"superseded"}));
            }
        }
    }

    pub fn submit(
        &mut self,
        inbox: &Inbox,
        model: &DesktopModel,
        text: &str,
        context: Context,
        now: i64,
    ) -> Result<Reply, String> {
        let profile = Profile::from_model(model)?;
        self.submit_with(inbox, &profile, text, context, now, |request| {
            model.tool_request(&profile.configuration, request)
        })
    }

    /// Synchronous injection point for offline tests and the desktop transport.
    /// The callback receives only a Chat Completions JSON body, never a key.
    pub fn submit_with(
        &mut self,
        inbox: &Inbox,
        profile: &Profile,
        text: &str,
        context: Context,
        now: i64,
        mut complete: impl FnMut(Value) -> Result<Value, TransportError>,
    ) -> Result<Reply, String> {
        if self.cancelled.load(Ordering::Acquire) {
            return Err(STALE.into());
        }
        let text = text.trim();
        let limit = if matches!(context, Context::Deadline(_)) {
            200
        } else {
            1000
        };
        if text.is_empty() || wire::over(text, limit) {
            return Err(format!("请输入 1 至 {limit} 字的要求。"));
        }
        self.invalidate();
        if intake::pasted_body(text).is_some() {
            return Err("请通过原文收录处理粘贴内容。".into());
        }
        if easyddl_model::requests_report(text) {
            let report = DesktopModel::new(&profile.directory).usage().describe();
            return Ok(Reply::new(ReplyKind::Answer, report));
        }
        if intake::memory_request(text) {
            // Never send memory-management instructions or the notes page to
            // the endpoint. Local intake owns its own preview/stale checks.
            self.session = None;
            let mut local = intake::Conversation::default();
            let mut scratch = inbox.clone();
            let answer = local.submit(&mut scratch, text, Context::General, now);
            if answer.changed {
                return Err("请先预览记忆变更。".into());
            }
            return self.local_answer(local, answer, profile.directory.clone());
        }
        if !profile.configuration.configured() {
            self.session = None;
            return Err("请先配置模型，再发送 Agent 要求。".into());
        }
        if easyddl_rules::redact(text).contains("〈凭据〉")
            || easyddl_rules::redact(&profile.guidance).contains("〈凭据〉")
        {
            return Err("请先从要求或 Agent 提示词中移除凭据。".into());
        }
        if wire::over(&profile.guidance, 9_000) {
            return Err("Agent 提示词过长，请在设置中调整。".into());
        }
        records::local(now)?;
        if let Some(id) = records::focused_id(context) {
            records::find(inbox, id)?;
        }
        if self
            .session
            .as_ref()
            .is_none_or(|s| s.profile != *profile || s.focus != context)
        {
            self.session = Some(Session::new(profile.clone(), context, inbox));
        }
        let session = self.session.as_mut().ok_or(STALE)?;
        // Only a successfully validated turn is committed to later history.
        let prior = session.clone();
        session.begin(text);
        let result = self.drive(inbox, now, &mut complete);
        if result.is_err() {
            self.session = Some(prior);
        }
        result
    }

    pub fn press(
        &mut self,
        inbox: &mut Inbox,
        model: &DesktopModel,
        action: Action,
        now: i64,
    ) -> Result<Reply, String> {
        let profile = Profile::from_model(model)?;
        self.press_with(inbox, &profile, action, now, |request| {
            model.tool_request(&profile.configuration, request)
        })
    }

    pub fn press_with(
        &mut self,
        inbox: &mut Inbox,
        profile: &Profile,
        action: Action,
        now: i64,
        mut complete: impl FnMut(Value) -> Result<Value, TransportError>,
    ) -> Result<Reply, String> {
        if self.cancelled.load(Ordering::Acquire) {
            return Err(STALE.into());
        }
        let current = self
            .pending
            .as_ref()
            .filter(|p| p.turn == action.turn && !p.used.load(Ordering::Acquire))
            .ok_or(STALE)?;
        let (_, op) = current
            .options
            .get(action.index)
            .filter(|(_, op)| op.action(current.turn, action.index) == action)
            .ok_or(STALE)?;
        if let Operation::Local(_, _, directory) = op {
            if directory != &profile.directory {
                return Err(STALE.into());
            }
        } else if self.session.as_ref().is_none_or(|s| s.profile != *profile) {
            self.invalidate();
            self.session = None;
            return Err(CONFIG_CHANGED.into());
        }
        if let Operation::Service(effect @ Effect::Sources { .. }) = op {
            return Ok(Reply {
                effect: Some(effect.clone()),
                buttons: current.buttons(),
                ..Reply::new(ReplyKind::Answer, "可在来源页核对已配置的范围。")
            });
        }
        current.claim()?;
        let mut pending = self.pending.take().ok_or(STALE)?;
        let (_, op) = pending.options.swap_remove(action.index);
        let slot = pending.slot;
        let approving = matches!(op, Operation::Approve(_) | Operation::ApplyRules(_));
        let failed = slot.clone();
        let result = match op {
            Operation::Local(local, action, directory) => {
                let mut local = Arc::unwrap_or_clone(local);
                let mut scratch = inbox.clone();
                let answer = local.press(&mut scratch, action, now);
                let reply = self.local_answer(local, answer, directory)?;
                if reply.changed {
                    *inbox = scratch;
                }
                Ok(reply)
            }
            Operation::Decline(name) => {
                let session = self.session.as_mut().ok_or(STALE)?;
                session.resolve(slot.as_ref(), name, json!({"status":"declined"}));
                Ok(Reply::new(
                    ReplyKind::Cancelled,
                    "已取消，没有执行这项操作。",
                ))
            }
            Operation::Effort(level) => {
                let session = self.session.as_mut().ok_or(STALE)?;
                session.effort = level;
                session.resolve(
                    slot.as_ref(),
                    tools::EFFORT,
                    json!({
                        "status":if level.is_some() {"approved"} else {"declined"},
                        "effort":level.map(AgentEffort::parameter)
                    }),
                );
                self.drive(inbox, now, &mut complete)
            }
            Operation::Continue => self.drive(inbox, now, &mut complete),
            Operation::Service(effect) => Ok(self.start_service(effect, slot)),
            Operation::OfferChat(source) => {
                let session = self.session.as_ref().ok_or(STALE)?;
                let chat = coverage::Chat::proposal(
                    &profile.directory,
                    inbox,
                    &json!({"source":source}),
                    &session.instruction,
                    now,
                )?;
                self.preview(Box::new(Proposal::Chat(Box::new(chat))), slot)
            }
            Operation::Approve(proposal) => self.approve(inbox, *proposal, slot, now),
            Operation::ApplyRules(plan) => self.apply_rules(inbox, &plan, slot, now),
            Operation::UndoRules => self.undo_rules(inbox, now),
            Operation::UndoStatus => self.undo_status(inbox, now),
        };
        // The one-use claim has already been spent. Never leave its tool
        // result as pending when a stale-target check or persistence failed.
        if approving && result.is_err() {
            if let Some(session) = &mut self.session {
                session
                    .transcript
                    .resolve(failed.as_ref(), &json!({"status":"failed"}));
            }
        }
        result
    }

    fn local_answer(
        &mut self,
        local: intake::Conversation,
        answer: intake::Reply,
        directory: PathBuf,
    ) -> Result<Reply, String> {
        if answer.effect.is_some() {
            return Err("请在本地汇入页完成这项操作。".into());
        }
        let local = Arc::new(local);
        let options = answer
            .buttons
            .into_iter()
            .map(|button| {
                (
                    button.label,
                    Operation::Local(local.clone(), button.action, directory.clone()),
                )
            })
            .collect();
        let reply = Reply {
            kind: answer.kind,
            text: answer.text,
            ids: answer.ids,
            changed: answer.changed,
            ..Reply::default()
        };
        Ok(self.present(reply, options, None))
    }

    fn present(&mut self, mut reply: Reply, options: Options, slot: Option<Slot>) -> Reply {
        self.pending = if options.is_empty() {
            None
        } else {
            let pending = Pending::new(slot, options, None);
            reply.buttons = pending.buttons();
            Some(pending)
        };
        reply
    }

    fn drive(
        &mut self,
        inbox: &Inbox,
        now: i64,
        complete: &mut Complete<'_>,
    ) -> Result<Reply, String> {
        let session = self.session.as_mut().ok_or(STALE)?;
        let mut driver = Driver {
            inbox,
            now,
            complete,
            system_dark: self.system_dark,
            history_only: self.history_only,
            cancelled: &self.cancelled,
        };
        let step = session.run(&mut driver)?;
        match step {
            Step::Limit(text) => Ok(Reply::new(ReplyKind::Error, text)),
            Step::Answer(answer) => {
                let ids = session.facts.ids.clone();
                self.update_services(inbox, now, false);
                let options = self.next_options(false);
                Ok(self.present(
                    Reply {
                        ids,
                        ..Reply::new(ReplyKind::Answer, answer)
                    },
                    options,
                    None,
                ))
            }
            Step::Preview(action, slot) => self.preview(action, slot),
            Step::Plan(plan, slot) => {
                let reply = Reply::new(ReplyKind::Preview, plan.preview.clone());
                Ok(self.present(
                    reply,
                    vec![
                        ("确认应用规则".into(), Operation::ApplyRules(plan)),
                        ("取消预览".into(), Operation::Decline(tools::RULE)),
                    ],
                    slot,
                ))
            }
        }
    }
}

#[cfg(test)]
mod tests;
