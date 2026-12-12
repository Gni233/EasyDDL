//! Commands have no platform-specific window callbacks. All mutations are
//! serialized by the worker. Sensitive inputs never implement Debug.
use easyddl_assignments::View;
use easyddl_conversation::{ButtonId, Context, Message, Receipt};
use easyddl_domain::Inbox;
use easyddl_reminders::{CardRow, Reminder, ReminderKey};
use easyddl_sources::{Action, Confirmation, Dashboard, Edit};
use std::{path::PathBuf, sync::Arc};

pub enum Command {
    Wake,
    RetryRecovery,
    RestoreRecovery,
    Begin(Pick),
    Edit(EditItem),
    Sample(Sample),
    ReadUpdates(i64),
    Address(bool, String),
    Source(Action, Option<Receipt>),
    CancelSource(Receipt),
    Conversation(Chat),
    Assignment(i64, Assignment),
    Acknowledge(ReminderKey, bool),
    Sync(Sync),
    CheckLeave(Leave),
    Close,
}
#[derive(Clone, Copy)]
pub struct Pick {
    pub id: Option<i64>,
    pub remember: bool,
}
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Leave {
    Selection,
    Window,
    Quit,
}
pub struct EditItem {
    pub id: i64,
    /// The UI sends the immutable record it actually showed. Reject edits
    /// if a course refresh / sync changed the target in the meantime.
    pub observed: Arc<Inbox>,
    pub action: Change,
}
pub enum Change {
    Done(bool),
    Delete,
    Correct(String),
    Remind(Option<i32>),
    Combine(i64, i32),
    Separate(i64),
}
#[derive(Clone, Copy)]
pub enum Sample {
    Load,
    Reschedule,
    Clear,
}
pub enum Chat {
    Submit(Context, String),
    Switch(Context, String),
    Mode(bool),
    Draft(String),
    Button(ButtonId),
    Reset,
    Memory,
    Rules,
    ModelChanged,
    Theme(bool),
    Manual {
        channel: String,
        origin: String,
        body: String,
        kind: String,
    },
}
pub enum Assignment {
    Save,
    SubmitRequested,
    SubmitConfirmed { revision: u64 },
    Platform,
    Inline,
    ShowArchive,
    SetText { sequence: u64, text: String },
    Add(Vec<PathBuf>),
    Remove(usize),
    Refresh,
    Review,
    RetryDraft,
    RetryImage(usize),
    PreviewFile(usize),
    PreviewImage(usize),
    Download(usize, PathBuf),
    Summary,
    Focus,
    Show(bool),
    Resize,
}
pub enum Sync {
    Connect,
    FinishSetup,
    Cancel,
    SyncNow,
    Restore(String),
    Disconnect,
    RevealKey,
}
pub struct SyncView {
    pub status: Option<easyddl_sync::Status>,
    pub busy: bool,
    pub message: String,
}
#[derive(Clone)]
pub struct Thread {
    pub context: Context,
    pub draft: String,
    pub agent: bool,
    pub configured: bool,
    pub busy: bool,
    pub messages: Vec<Message>,
    pub examples: Vec<(&'static str, &'static str)>,
}
pub struct Work {
    pub view: View,
    pub course: Option<easyddl_courses::Detail>,
    pub loading: bool,
    pub dirty: bool,
    pub text_sequence: u64,
}
pub enum Event {
    Saved(Arc<Inbox>),
    ReadOnly {
        backup: PathBuf,
        skipped: usize,
        unreadable: bool,
    },
    Recovered,
    Card(Vec<CardRow>, String),
    Offer(Reminder),
    Notice {
        title: String,
        message: String,
    },
    Status(String),
    Error(String),
    Sample(i64),
    Updated {
        message: String,
        undo: Option<EditItem>,
    },
    Detail(Box<Work>),
    SubmitConfirm {
        id: i64,
        revision: u64,
        preview: String,
    },
    Focus(bool),
    Chat(Thread),
    Dashboard(Box<Dashboard>),
    SourceConfirm(Confirmation, Option<Receipt>),
    SourceEdit {
        prompt: String,
        value: String,
        field: Edit,
    },
    Navigate(Destination),
    Sync(SyncView),
    DeviceCode(String),
    RecoveryKey(String),
    Leave {
        reason: Leave,
        unsaved: bool,
    },
    LeaveBlocked(Leave, String),
    Stopped,
    Fatal(String),
}
pub enum Destination {
    Agenda(Vec<i64>),
    Item(i64),
    Sources(String),
    ModelUsage,
    Address(bool),
    Chat(Context, String),
    Notifications,
    Theme,
}
