//! On-device instruction processing for EasyDDL. This crate never calls an LLM,
//! the network, a browser or Windows notification/history APIs. External work is
//! represented by named effects. Mutations bind to what the user previewed.
use easyddl_actions::{Connection, ItemRef};
use easyddl_domain::Inbox;
use easyddl_lectures::Request;
use std::sync::{
    atomic::{AtomicU64, Ordering},
    Arc,
};

#[macro_use]
mod syntax;
mod detail;
mod edit;
mod imports;
mod memory;
mod query;
mod route;
mod saved;
mod sources;
mod target;
#[cfg(test)]
mod tests;

pub use detail::{AgendaItemQuery, Field};
pub use easyddl_rules::INTAKE_EXAMPLE;
pub use imports::{pasted_body, PASTE_EXAMPLE, PASTE_PLACEHOLDER};
pub use memory::{forget_context, recent_selection, recently_discussed, remember_opened};
pub use query::AgendaQuery;
pub use saved::memory_request;
pub use sources::application_request;
pub use syntax::{ActionType, AgendaItemAction};

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum Context {
    #[default]
    General,
    Item(i64),
    Deadline(i64),
}

/// Service requests returned to the host. A chat history request leads to the
/// channel's scope and permission dialog. It never authorizes a scan by itself.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Effect {
    Items(Vec<i64>),
    OpenItem(i64),
    Compose {
        context: Context,
        text: String,
    },
    Sources,
    ModelUsage,
    LoginUcas,
    Notifications,
    OpenChat(String),
    ChatHistory {
        source: String,
        index: usize,
        full: bool,
    },
    Recheck(String),
    SourceAddress {
        calendar: bool,
    },
    Lectures {
        turn: u64,
        request: Request,
        interactive: bool,
    },
    AppCatalog {
        turn: u64,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum ReplyKind {
    #[default]
    Answer,
    Preview,
    Choice,
    Applied,
    Cancelled,
    Error,
    Working,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ActionKind {
    Confirm,
    Cancel,
    Undo,
    Select,
    Navigate,
    Inspect,
    Retry,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Action {
    pub kind: ActionKind,
    turn: u64,
    index: usize,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Button {
    pub label: String,
    pub action: Action,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Reply {
    pub kind: ReplyKind,
    pub text: String,
    pub buttons: Vec<Button>,
    pub ids: Vec<i64>,
    /// True when the caller should persist the in-memory inbox, including
    /// updates to conversation memory and the last query.
    pub changed: bool,
    pub effect: Option<Effect>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Turn {
    pub message: String,
    pub reply: String,
}

/// The actual mutation is held only in the current conversation, never in
/// user-editable display text or persisted history.
#[derive(Clone)]
enum Op {
    Effect(Effect),
    History {
        source: String,
        index: usize,
        full: bool,
        route: Arc<easyddl_rules::Rule>,
    },
    Cancel(String),
    Open(ItemRef),
    Compose(ItemRef, bool),
    Search(AgendaQuery),
    Results(Arc<query::Results>, usize),
    Return,
    Discussion(memory::Entry, Vec<Field>),
    Proof(
        memory::Entry,
        easyddl_dates::DeadlineBasis,
        String,
        Vec<Field>,
    ),
    Edit(Arc<edit::Edit>),
    Save(Arc<saved::Operation>),
    Source(Arc<sources::Operation>),
    Import(Arc<imports::Operation>),
    Page(Arc<Draft>, usize),
}

#[derive(Clone)]
enum Waiting {
    Lectures(Request),
    Catalog(String, i64),
}

#[derive(Clone, Default)]
struct Draft {
    reply: Reply,
    options: Vec<(String, ActionKind, Op)>,
    waiting: Option<Waiting>,
}
type Response = Result<Draft, String>;
const STALE: &str = "这次预览已失效，请重新发送要求。";
const UNAVAILABLE: &str = "这条事项已变化或已移除，请重新打开事项或查询后再试。";
const MISSING: &str = "请先查出要操作的事项，再点「继续问」。";
const NO_CHANGE: &str = "这次要求与选定事项的当前设置一致。";

impl Draft {
    fn new(kind: ReplyKind, text: impl Into<String>) -> Self {
        Self {
            reply: Reply {
                kind,
                text: text.into(),
                ..Reply::default()
            },
            ..Self::default()
        }
    }
    fn answer(text: impl Into<String>) -> Self {
        Self::new(ReplyKind::Answer, text)
    }
    fn applied(text: impl Into<String>) -> Self {
        Self::new(ReplyKind::Applied, text).changed(true)
    }
    fn changed(mut self, value: bool) -> Self {
        self.reply.changed = value;
        self
    }
    fn ids(mut self, ids: Vec<i64>) -> Self {
        self.reply.ids = ids;
        self
    }
    fn effect(mut self, effect: Effect) -> Self {
        self.reply.effect = Some(effect);
        self
    }
    fn with(mut self, label: impl Into<String>, kind: ActionKind, op: Op) -> Self {
        self.options.push((label.into(), kind, op));
        self
    }
    fn host(self, label: impl Into<String>, effect: Effect) -> Self {
        self.with(label, ActionKind::Navigate, Op::Effect(effect))
    }
    fn cancel(self, label: &str, text: &str) -> Self {
        self.with(label, ActionKind::Cancel, Op::Cancel(text.into()))
    }
    fn page(self, start: usize) -> Self {
        const COUNT: usize = 6;
        if self.options.len() <= COUNT + 1 {
            return self;
        }
        let original = Arc::new(self);
        let mut result = Draft {
            reply: original.reply.clone(),
            ..Default::default()
        };
        result
            .options
            .extend(original.options.iter().skip(start).take(COUNT).cloned());
        if start > 0 {
            result = result.with(
                "上一页",
                ActionKind::Inspect,
                Op::Page(original.clone(), start.saturating_sub(COUNT)),
            );
        }
        if start + COUNT < original.options.len() {
            result = result.with(
                "下一页",
                ActionKind::Inspect,
                Op::Page(original, start + COUNT),
            );
        }
        result
    }
}

pub fn examples(agent: bool) -> Vec<(&'static str, &'static str)> {
    let mut examples = vec![
        ("看看汇入状态", "看看汇入状态"),
        ("不撞课的科沿三讲座", easyddl_lectures::LECTURE_EXAMPLE),
        ("粘贴内容自动处理", PASTE_EXAMPLE),
    ];
    if agent {
        examples.push(("改成黄绿色系", "界面改成黄绿色系层级色"));
    }
    examples
}

#[derive(Clone, Default)]
pub struct Conversation {
    turn: u64,
    current: Reply,
    options: Vec<Op>,
    waiting: Option<Waiting>,
    history: Vec<Turn>,
    connections: Vec<Connection>,
    history_only: bool,
}

fn next_turn() -> u64 {
    static NEXT: AtomicU64 = AtomicU64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

impl Conversation {
    pub fn restrict_to_history(&mut self) {
        self.history_only = true;
    }

    pub fn reset(&mut self) {
        self.turn = next_turn();
        self.current = Reply::default();
        self.options.clear();
        self.history.clear();
        self.waiting = None;
    }
    pub fn set_connections(&mut self, connections: Vec<Connection>) {
        self.connections = connections;
    }
    pub fn turns(&self) -> &[Turn] {
        &self.history
    }
    pub fn current(&self) -> &Reply {
        &self.current
    }

    /// Inspect a current direct navigation button without executing it.
    /// Never exposes a mutation or an authorization-sensitive chat history operation.
    pub fn effect_for(&self, action: Action) -> Option<&Effect> {
        if action.turn != self.turn || self.current.buttons.get(action.index)?.action != action {
            return None;
        }
        match self.options.get(action.index)? {
            Op::Effect(effect) => Some(effect),
            _ => None,
        }
    }

    pub fn submit(&mut self, inbox: &mut Inbox, text: &str, context: Context, now: i64) -> Reply {
        let message = text.trim();
        let response = self.route(inbox, message, context, now);
        self.publish(response, Some(message))
    }

    pub fn press(&mut self, inbox: &mut Inbox, action: Action, now: i64) -> Reply {
        if action.turn != self.turn
            || self
                .current
                .buttons
                .get(action.index)
                .is_none_or(|b| b.action != action)
        {
            return Reply {
                kind: ReplyKind::Error,
                text: STALE.into(),
                ..Default::default()
            };
        }
        let Some(op) = self.options.get(action.index).cloned() else {
            return Reply {
                kind: ReplyKind::Error,
                text: STALE.into(),
                ..Default::default()
            };
        };
        // Host navigation can be repeated, e.g. connecting one of three sources
        // must leave the other two buttons available when the user returns.
        if let Op::Effect(effect) = op {
            return Reply {
                effect: Some(effect),
                changed: false,
                ..self.current.clone()
            };
        }
        if let Op::History {
            source,
            index,
            full,
            route,
        } = op
        {
            if easyddl_rules::Rule::from_inbox(inbox)
                .chat_routes(&source)
                .get(index)
                != Some(route.as_ref())
            {
                return Reply {
                    kind: ReplyKind::Error,
                    text: "群聊汇入范围已变化，请重新核对。".into(),
                    ..Default::default()
                };
            }
            return Reply {
                effect: Some(Effect::ChatHistory {
                    source,
                    index,
                    full,
                }),
                changed: false,
                ..self.current.clone()
            };
        }
        let result = self.dispatch(inbox, op, now);
        self.publish(result, None)
    }

    fn publish(&mut self, result: Response, message: Option<&str>) -> Reply {
        let draft = result.unwrap_or_else(|s| Draft::new(ReplyKind::Error, s));
        self.turn = next_turn();
        self.waiting = draft.waiting;
        let mut reply = draft.reply;
        if let Some(Effect::Lectures { turn, .. } | Effect::AppCatalog { turn }) = &mut reply.effect
        {
            *turn = self.turn;
        }
        self.options.clear();
        for (index, (label, kind, op)) in draft.options.into_iter().enumerate() {
            self.options.push(op);
            reply.buttons.push(Button {
                label,
                action: Action {
                    turn: self.turn,
                    index,
                    kind,
                },
            });
        }
        if let Some(message) = message {
            if self.history.len() >= 12 {
                self.history.remove(0);
            }
            self.history.push(Turn {
                message: syntax::short(message, 12_000),
                reply: String::new(),
            });
        }
        if let Some(last) = self.history.last_mut() {
            last.reply.clone_from(&reply.text);
        }
        // Effects and persistence indications belong to this delivery only.
        self.current = Reply {
            changed: false,
            effect: None,
            ..reply.clone()
        };
        reply
    }

    fn dispatch(&self, inbox: &mut Inbox, op: Op, now: i64) -> Response {
        match op {
            Op::Effect(effect) => Ok(Draft::answer("").effect(effect)),
            Op::History { .. } => Err(STALE.into()),
            Op::Cancel(text) => Ok(Draft::new(ReplyKind::Cancelled, text)),
            Op::Open(reference) => {
                let id = memory::resolve(inbox, &reference)?.id;
                let changed = remember_opened(inbox, id, now);
                Ok(Draft::answer("已打开事项。")
                    .changed(changed)
                    .effect(Effect::OpenItem(id)))
            }
            Op::Compose(reference, deadline) => {
                let id = memory::resolve(inbox, &reference)?.id;
                let context = if deadline {
                    Context::Deadline(id)
                } else {
                    Context::Item(id)
                };
                Ok(
                    Draft::answer("可以继续问这条事项。").effect(Effect::Compose {
                        context,
                        text: String::new(),
                    }),
                )
            }
            Op::Search(query) => query.present(inbox, now, false),
            Op::Results(rows, index) => Ok(rows.page(index)),
            Op::Return => query::return_to_query(inbox, now),
            Op::Discussion(reference, fields) => detail::answer(inbox, &reference, fields, now),
            Op::Proof(entry, basis, key, fields) => {
                detail::proof(inbox, entry, basis, &key, fields)
            }
            Op::Edit(operation) => operation.execute(inbox, now),
            Op::Save(operation) => operation.execute(inbox, now),
            Op::Source(operation) => operation.execute(self, inbox, now),
            Op::Import(operation) => operation.execute(inbox, now),
            Op::Page(draft, start) => Ok((*draft).clone().changed(false).page(start)),
        }
    }
}
