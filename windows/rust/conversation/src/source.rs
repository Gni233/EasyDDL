//! Source checks are owned by the desktop actor. The conversation stores a
//! one-time receipt for the precise progress row and optional Agent tool slot.
use crate::{
    session::Session,
    view::{Card, Operation, Suspended},
    ButtonId, ButtonKind, Effect, Receipt, ReplyKind,
};
use easyddl_agent as agent;
use easyddl_sources::{Action, Outcome};

pub(crate) struct Pending {
    receipt: Receipt,
    row: u64,
    turn: Option<u64>,
    suspended: Option<Suspended>,
    agent: Option<agent::Receipt>,
}

fn agent_outcome(outcome: Outcome) -> agent::Outcome {
    match outcome {
        Outcome::Succeeded { added } => agent::Outcome::Succeeded { added },
        Outcome::Partial { added } => agent::Outcome::Partial { added },
        Outcome::Failed => agent::Outcome::Failed,
        Outcome::Cancelled => agent::Outcome::Cancelled,
    }
}

fn status(outcome: Outcome, text: &str, now: i64) -> Card {
    let kind = match outcome {
        Outcome::Succeeded { .. } => ReplyKind::Applied,
        Outcome::Partial { .. } => ReplyKind::Answer,
        Outcome::Failed => ReplyKind::Error,
        Outcome::Cancelled => ReplyKind::Cancelled,
    };
    let message = if !text.trim().is_empty() {
        text.to_owned()
    } else {
        match outcome {
            Outcome::Succeeded { added: 0 } => "来源操作已完成。".to_owned(),
            Outcome::Succeeded { added } => format!("来源操作已完成，新增 {added} 条事项。"),
            Outcome::Partial { added } => format!("仅完成部分检查，新增 {added} 条事项。"),
            Outcome::Failed => "来源操作未完成，请在来源页查看详情。".to_owned(),
            Outcome::Cancelled => "已取消这次来源操作。".to_owned(),
        }
    };
    Card::local(kind, message, now)
}

impl Session {
    pub(super) fn detach_agent_sources(&mut self) {
        for pending in &mut self.pending {
            pending.agent = None;
        }
    }

    pub(super) fn expire_sources(&mut self) {
        self.pending.retain(|pending| self.log.has_row(pending.row));
        self.detach_agent_sources();
    }

    pub(super) fn request_source(
        &mut self,
        action: Action,
        button: Option<ButtonId>,
        agent: Option<agent::Receipt>,
        offline: bool,
        progress: &str,
        now: i64,
    ) -> Vec<Effect> {
        if offline {
            let mut card = Card::local(ReplyKind::Error, "离线模式下未执行来源操作。", now);
            if let Some(receipt) = agent {
                self.attach_result(&mut card, receipt, Outcome::Failed);
            }
            self.log.push(card);
            return Vec::new();
        }
        let receipt = Receipt::new();
        let suspended = button.and_then(|id| self.log.suspend(id));
        let turn = self.log.last_input().map(|m| m.id);
        let progress = if progress.trim().is_empty() {
            "正在等待来源操作的结果…"
        } else {
            progress
        };
        let row = self
            .log
            .push(Card::local(ReplyKind::Working, progress, now));
        self.pending.push(Pending {
            receipt,
            row,
            turn,
            suspended,
            agent,
        });
        vec![Effect::Source { action, receipt }]
    }

    /// Local source text remains visible verbatim. Only the bounded outcome
    /// enum reaches the Agent, never checked messages or browser diagnostics.
    pub(super) fn attach_result(
        &mut self,
        card: &mut Card,
        receipt: agent::Receipt,
        outcome: Outcome,
    ) {
        if let Ok(reply) = self.agent.finish(receipt, agent_outcome(outcome)) {
            if reply.changed || reply.effect.is_some() {
                return;
            }
            if card.message.text.is_empty() {
                card.message.text = reply.text;
            }
            Self::agent_buttons(card, reply.buttons);
        }
    }

    pub(super) fn finish(
        &mut self,
        receipt: Receipt,
        outcome: Outcome,
        text: &str,
        ids: &[i64],
        now: i64,
    ) -> bool {
        let Some(position) = self.pending.iter().position(|p| p.receipt == receipt) else {
            return false;
        };
        let pending = self.pending.remove(position);
        if !self.log.has_row(pending.row) {
            return true;
        }
        let mut card = status(outcome, text, now);
        if self.log.last_input().map(|m| m.id) == pending.turn {
            if let Some(hidden) = pending.suspended {
                self.log.restore(hidden);
            }
            if let Some(receipt) = pending.agent {
                self.attach_result(&mut card, receipt, outcome);
            }
            if matches!(outcome, Outcome::Succeeded { .. } | Outcome::Partial { .. })
                && !ids.is_empty()
            {
                card.message
                    .ids
                    .extend(ids.iter().copied().filter(|id| *id > 0));
                if !card.message.ids.is_empty() {
                    card.button("查看事项", ButtonKind::Navigate, Operation::View);
                }
            }
        }
        self.log.replace(pending.row, card);
        true
    }
}
