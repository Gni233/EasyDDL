use easyddl_actions::{Connection, Snapshot};
use std::fmt;

/// public controls contain no web addresses, app identifiers or authentication material
#[derive(Clone)]
pub struct Dashboard {
    pub rows: Vec<Row>,
    pub statistics: Option<Snapshot>,
    pub summary: String,
    pub notifications: String,
    pub notification_ready: bool,
    pub checking: bool,
    pub controls: Vec<Control>,
}

#[derive(Clone)]
pub struct Row {
    pub connection: Connection,
    pub category: String,
    pub detail: String,
    /// Milliseconds since epoch. Zero means no planned automatic check.
    pub next_check: i64,
    pub controls: Vec<Control>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Control {
    pub label: String,
    pub enabled: bool,
    pub action: Action,
}

impl Control {
    pub(super) fn new(label: impl Into<String>, enabled: bool, action: impl Into<Action>) -> Self {
        Self {
            label: label.into(),
            enabled,
            action: action.into(),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    Succeeded { added: usize },
    Partial { added: usize },
    Failed,
    Cancelled,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Checked {
    pub request: u64,
    /// Fixed name (ALL, QQ, WECHAT, UCAS, NOTIFICATIONS) or opaque local source key.
    pub target: String,
    pub outcome: Outcome,
    pub text: String,
    pub ids: Vec<i64>,
}

pub enum Event {
    /// Save the entire Inbox once per poll, then call Sources::saved even on failure.
    Changed,
    Refresh,
    Status(String),
    Error(String),
    /// Inline editor messages and platform window lifetime signals.
    Course(easyddl_courses::Event),
    Notify {
        title: String,
        message: String,
    },
    Checked(Checked),
    /// UI callbacks. Opening a composer never submits anything.
    Compose(String),
    Address {
        calendar: bool,
    },
    NotificationSettings,
    Edit {
        prompt: String,
        value: String,
        field: Edit,
    },
}

/// One-use capabilities returned to the native host. Keep their fields private.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Edit(pub(super) u64);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Approval(pub(super) u64);

#[derive(Clone, PartialEq, Eq)]
pub struct Command(pub(super) Operation);

#[derive(Clone, PartialEq, Eq)]
pub(super) enum Operation {
    Compose(String),
    Address(bool),
    NotificationSettings,
    InspectHistory {
        source: String,
        index: usize,
        full: bool,
        token: String,
    },
    QqCourse,
    Replay(String),
    Unbind(String),
    RecheckWeb(String),
    AddFeed(bool),
    RemoveFeed(String),
    Correct(String),
    Retry(String),
    Forget(String),
    Suggestion {
        key: String,
        keep: bool,
    },
    Review {
        id: i64,
        key: String,
    },
}

impl From<Operation> for Action {
    fn from(op: Operation) -> Self {
        Self::Control(Command(op))
    }
}

#[derive(Clone, PartialEq, Eq)]
pub enum Action {
    LoginUcas,
    EnableNotifications,
    DisableNotifications,
    OpenChat(String),
    History {
        source: String,
        index: usize,
        full: bool,
    },
    /// Only for Agent effects whose precise route and mode the user just approved.
    HistoryConfirmed {
        source: String,
        index: usize,
        full: bool,
    },
    Recheck(String),
    CheckAll,
    CancelHistory,
    CancelCourse,
    CancelReplay,
    Edit {
        field: Edit,
        value: String,
    },
    Confirm(Approval),
    Control(Command),
}

// An incoming address or text edit can contain a private calendar token.
// Make it impossible for a casual Debug print of a queue to disclose it.
impl fmt::Debug for Action {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Self::LoginUcas => "LoginUcas",
            Self::EnableNotifications => "EnableNotifications",
            Self::DisableNotifications => "DisableNotifications",
            Self::OpenChat(_) => "OpenChat",
            Self::History { .. } => "History",
            Self::HistoryConfirmed { .. } => "HistoryConfirmed",
            Self::Recheck(_) => "Recheck",
            Self::CheckAll => "CheckAll",
            Self::CancelHistory => "CancelHistory",
            Self::CancelCourse => "CancelCourse",
            Self::CancelReplay => "CancelReplay",
            Self::Edit { .. } => "Edit",
            Self::Confirm(_) => "Confirm",
            Self::Control(_) => "Control",
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Confirmation {
    pub prompt: String,
    pub label: String,
    pub action: Action,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Response {
    pub text: String,
    pub changed: bool,
    pub confirm: Option<Confirmation>,
    /// For async work, await exactly one matching Event::Checked.
    pub request: Option<u64>,
}

impl Response {
    pub(super) fn status(text: impl Into<String>) -> Self {
        Self {
            text: text.into(),
            ..Self::default()
        }
    }

    pub(super) fn started(request: u64, text: impl Into<String>) -> Self {
        Self {
            request: Some(request),
            ..Self::status(text)
        }
    }
}
