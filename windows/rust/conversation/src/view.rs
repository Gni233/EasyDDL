//! The UI gets display data and opaque handles. It never sends the contents
//! of a card, a row index or editable button text back for execution.
use crate::{Context, ReplyKind};
use easyddl_intake::ActionKind;
use std::{
    fmt,
    sync::atomic::{AtomicU64, Ordering},
};

fn next_id() -> u64 {
    static NEXT: AtomicU64 = AtomicU64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct ButtonId(u64);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Receipt(u64);

impl Receipt {
    pub(crate) fn new() -> Self {
        Self(next_id())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Role {
    User,
    Local,
    Agent,
}

impl Role {
    pub fn label(self) -> &'static str {
        match self {
            Self::User => "你",
            Self::Local => "本机",
            Self::Agent => "Agent",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ButtonKind {
    Confirm,
    Cancel,
    Undo,
    Select,
    Navigate,
    Inspect,
    Retry,
    Continue,
    Refine,
}

impl From<ActionKind> for ButtonKind {
    fn from(kind: ActionKind) -> Self {
        match kind {
            ActionKind::Confirm => Self::Confirm,
            ActionKind::Cancel => Self::Cancel,
            ActionKind::Undo => Self::Undo,
            ActionKind::Select => Self::Select,
            ActionKind::Navigate => Self::Navigate,
            ActionKind::Inspect => Self::Inspect,
            ActionKind::Retry => Self::Retry,
        }
    }
}

#[derive(Clone, PartialEq, Eq)]
pub struct Button {
    pub id: ButtonId,
    pub label: String,
    pub kind: ButtonKind,
}

#[derive(Clone, PartialEq, Eq)]
pub struct Message {
    pub id: u64,
    pub role: Role,
    pub text: String,
    pub at: i64,
    pub kind: ReplyKind,
    pub buttons: Vec<Button>,
    pub ids: Vec<i64>,
    pub appearance: Option<easyddl_appearance::Change>,
}

impl fmt::Debug for Message {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Message")
            .field("id", &self.id)
            .field("role", &self.role)
            .field("kind", &self.kind)
            .field("buttons", &self.buttons.len())
            .finish_non_exhaustive()
    }
}

impl fmt::Debug for Button {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Button")
            .field("id", &self.id)
            .field("kind", &self.kind)
            .finish_non_exhaustive()
    }
}

#[derive(Clone, PartialEq, Eq)]
pub enum Effect {
    /// Persist the mutated Inbox, then immediately report the result to saved().
    Changed,
    AppearanceChanged,
    Items(Vec<i64>),
    OpenItem(i64),
    Compose {
        context: Context,
        text: String,
    },
    Sources {
        source: String,
    },
    ModelUsage,
    SourceAddress {
        calendar: bool,
    },
    Source {
        action: easyddl_sources::Action,
        receipt: Receipt,
    },
}

impl fmt::Debug for Effect {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        // A draft may contain a private link or a pasted chat export.
        f.write_str(match self {
            Self::Changed => "Changed",
            Self::AppearanceChanged => "AppearanceChanged",
            Self::Items(_) => "Items",
            Self::OpenItem(_) => "OpenItem",
            Self::Compose { .. } => "Compose",
            Self::Sources { .. } => "Sources",
            Self::ModelUsage => "ModelUsage",
            Self::SourceAddress { .. } => "SourceAddress",
            Self::Source { .. } => "Source",
        })
    }
}

#[derive(Clone, Copy)]
pub(crate) enum Operation {
    Local(easyddl_intake::Action),
    Agent(easyddl_agent::Action),
    Refine,
    Cancel,
    View,
    General,
    Suggestion(usize),
}

/// A card has two halves. Only the public message crosses the UI boundary.
pub(crate) struct Card {
    pub message: Message,
    commands: Vec<(ButtonId, Operation)>,
}

impl Card {
    pub fn new(role: Role, kind: ReplyKind, text: impl Into<String>, at: i64) -> Self {
        Self {
            message: Message {
                id: next_id(),
                role,
                kind,
                text: text.into(),
                at,
                buttons: Vec::new(),
                ids: Vec::new(),
                appearance: None,
            },
            commands: Vec::new(),
        }
    }

    pub fn local(kind: ReplyKind, text: impl Into<String>, at: i64) -> Self {
        Self::new(Role::Local, kind, text, at)
    }

    pub fn button(&mut self, label: impl Into<String>, kind: ButtonKind, op: Operation) {
        let id = ButtonId(next_id());
        self.message.buttons.push(Button {
            id,
            label: label.into(),
            kind,
        });
        self.commands.push((id, op));
    }

    pub fn refine(&mut self) {
        if !self
            .message
            .buttons
            .iter()
            .any(|b| b.kind == ButtonKind::Refine)
        {
            self.button("修改要求", ButtonKind::Refine, Operation::Refine);
        }
    }
}

pub(crate) struct Suspended {
    epoch: u64,
    row: u64,
    position: usize,
    button: Button,
    action: Operation,
}

#[derive(Default)]
pub(crate) struct Log {
    pub rows: Vec<Message>,
    commands: Vec<(ButtonId, Operation)>,
    epoch: u64,
}

impl Log {
    /// Moving the UI back to the top of an older transcript must never make
    /// the buttons on an old preview executable again.
    pub fn retire(&mut self) {
        for row in &mut self.rows {
            row.buttons.clear();
        }
        self.commands.clear();
        self.epoch = next_id();
    }

    pub fn action(&self, id: ButtonId) -> Option<Operation> {
        self.commands
            .iter()
            .find(|(key, _)| *key == id)
            .map(|(_, op)| *op)
    }

    pub fn button_items(&self, id: ButtonId) -> Option<Vec<i64>> {
        self.rows
            .iter()
            .find(|m| m.buttons.iter().any(|b| b.id == id))
            .map(|m| m.ids.clone())
            .filter(|ids| !ids.is_empty())
    }

    pub fn dismiss_group(&mut self, id: ButtonId) {
        if let Some(row) = self
            .rows
            .iter_mut()
            .find(|m| m.buttons.iter().any(|b| b.id == id))
        {
            self.commands
                .retain(|(key, _)| row.buttons.iter().all(|b| b.id != *key));
            row.buttons.clear();
        }
    }

    pub fn has_agent_actions(&self) -> bool {
        self.commands
            .iter()
            .any(|(_, op)| matches!(op, Operation::Agent(_)))
    }

    pub fn editable(&self) -> bool {
        self.commands
            .iter()
            .any(|(_, op)| matches!(op, Operation::Refine))
    }

    pub fn has_actions(&self) -> bool {
        !self.commands.is_empty()
    }

    /// Preserve the restored capability, invalidate any queued duplicate click.
    pub fn refresh_handles(&mut self) {
        for button in self.rows.iter_mut().flat_map(|row| &mut row.buttons) {
            if let Some((key, _)) = self.commands.iter_mut().find(|(key, _)| *key == button.id) {
                let id = ButtonId(next_id());
                *key = id;
                button.id = id;
            }
        }
    }

    pub fn last_input(&self) -> Option<&Message> {
        self.rows.iter().rev().find(|m| m.role == Role::User)
    }

    pub fn has_row(&self, id: u64) -> bool {
        self.rows.iter().any(|m| m.id == id)
    }

    pub fn send(&mut self, text: &str, now: i64) {
        self.retire();
        self.push(Card::new(Role::User, ReplyKind::Answer, text, now));
        // Keep the Java inbox's twelve conversation turns. Never trim the
        // contents of an individual request or its approval preview.
        if let Some((first, _)) = self
            .rows
            .iter()
            .enumerate()
            .rev()
            .filter(|(_, row)| row.role == Role::User)
            .nth(11)
        {
            self.rows.drain(..first);
        }
    }

    /// Adds a new primary card, retiring any earlier capabilities.
    pub fn show(&mut self, card: Card) -> u64 {
        self.retire();
        self.push(card)
    }

    /// Adds a notice, progress row or receipt without hiding unrelated actions.
    pub fn push(&mut self, card: Card) -> u64 {
        let id = card.message.id;
        self.commands.extend(card.commands);
        self.rows.push(card.message);
        // Repeated navigation, paging or check receipts can otherwise grow a
        // single turn without bound. Leave its request, active controls,
        // pending work and most recent preview intact.
        if self.rows.len() > 96 {
            let second = self
                .rows
                .iter()
                .enumerate()
                .filter(|(_, m)| m.role == Role::User)
                .nth(1);
            if let Some((index, _)) = second {
                if self.rows[..index]
                    .iter()
                    .all(|m| m.kind != ReplyKind::Working && m.buttons.is_empty())
                {
                    self.rows.drain(..index);
                    return id;
                }
            }
            let input = self.last_input().map(|m| m.id);
            let preview = self
                .rows
                .iter()
                .rev()
                .find(|m| m.kind == ReplyKind::Preview)
                .map(|m| m.id);
            if let Some(pos) = self.rows.iter().position(|m| {
                m.buttons.is_empty()
                    && m.kind != ReplyKind::Working
                    && Some(m.id) != input
                    && Some(m.id) != preview
                    && m.id != id
            }) {
                self.rows.remove(pos);
            }
        }
        id
    }

    /// Resolve a particular progress row, possibly in a background context.
    pub fn replace(&mut self, id: u64, mut card: Card) {
        if let Some(row) = self.rows.iter_mut().find(|row| row.id == id) {
            self.commands
                .retain(|(key, _)| row.buttons.iter().all(|b| b.id != *key));
            self.commands.extend(card.commands);
            card.message.id = id;
            *row = card.message;
        }
    }

    pub fn remove(&mut self, id: u64) {
        if let Some(pos) = self.rows.iter().position(|m| m.id == id) {
            let row = self.rows.remove(pos);
            self.commands
                .retain(|(key, _)| row.buttons.iter().all(|b| b.id != *key));
        }
    }

    /// A source setup page can offer several independent checks. Disable the
    /// clicked check only while it runs, then restore it with a fresh handle.
    pub fn suspend(&mut self, id: ButtonId) -> Option<Suspended> {
        let command = self.commands.iter().position(|(key, _)| *key == id)?;
        let row = self
            .rows
            .iter_mut()
            .find(|m| m.buttons.iter().any(|b| b.id == id))?;
        let position = row.buttons.iter().position(|b| b.id == id)?;
        Some(Suspended {
            epoch: self.epoch,
            row: row.id,
            position,
            button: row.buttons.remove(position),
            action: self.commands.remove(command).1,
        })
    }

    pub fn restore(&mut self, mut hidden: Suspended) {
        if self.epoch != hidden.epoch {
            return;
        }
        if let Some(row) = self.rows.iter_mut().find(|row| row.id == hidden.row) {
            let id = ButtonId(next_id());
            self.commands.push((id, hidden.action));
            hidden.button.id = id;
            row.buttons
                .insert(hidden.position.min(row.buttons.len()), hidden.button);
        }
    }
}
