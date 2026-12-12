use super::{Save, Session};
use crate::{
    view::{Card, Operation},
    worker::Worker,
    ButtonId, ButtonKind, Effect, Environment, ReplyKind,
};
use easyddl_domain::Inbox;
use easyddl_intake::{self as intake, Effect as Request, Reply};
use easyddl_sources::{Action, Outcome};

impl Session {
    pub(super) fn local_input(
        &mut self,
        env: &Environment,
        inbox: &mut Inbox,
        text: &str,
        now: i64,
    ) -> Vec<Effect> {
        let prior = self.local.clone();
        let count = inbox.items.len();
        let reply = self.local.submit(inbox, text, self.context, now);
        self.after_local(
            env,
            prior,
            reply,
            inbox.items.len().saturating_sub(count),
            now,
        )
    }

    pub fn memory(&mut self, env: &Environment, inbox: &Inbox, now: i64) -> Vec<Effect> {
        self.begin("查看记忆", false, now);
        let reply = self.local.memory(inbox, now);
        self.present_local(env, reply, 0, now)
    }

    pub fn rules(&mut self, env: &Environment, inbox: &mut Inbox, now: i64) -> Vec<Effect> {
        const INSTRUCTION: &str = "查看汇入规则";
        self.begin(INSTRUCTION, false, now);
        let effects = self.local_input(env, inbox, INSTRUCTION, now);
        if !env.offline && effects.is_empty() && !self.busy() {
            if let Some((text, controls)) =
                easyddl_sources::suggestions(env.model.directory(), inbox, now)
            {
                let mut card = Card::local(ReplyKind::Choice, text, now);
                for control in controls.into_iter().filter(|c| c.enabled) {
                    let index = self.suggestions.len();
                    self.suggestions.push(control.action);
                    card.button(
                        control.label,
                        ButtonKind::Inspect,
                        Operation::Suggestion(index),
                    );
                }
                self.log.push(card);
            }
        }
        effects
    }

    pub fn manual(
        &mut self,
        env: &Environment,
        inbox: &mut Inbox,
        input: (&str, &str, &str, &str),
        now: i64,
    ) -> Vec<Effect> {
        let (channel, origin, body, kind) = input;
        if body.encode_utf16().take(12_001).count() > 12_000 || body.contains('\0') {
            self.log.push(Card::local(
                ReplyKind::Error,
                "请检查原文，单次导入不超过 12,000 字。",
                now,
            ));
            return Vec::new();
        }
        if body.trim().is_empty() {
            self.log
                .push(Card::local(ReplyKind::Error, "先填写一段文字或链接。", now));
            return Vec::new();
        }
        // A dedicated local import must never become a retryable Agent prompt.
        self.begin(body, false, now);
        let prior = self.local.clone();
        let count = inbox.items.len();
        let reply = self.local.manual(inbox, channel, origin, body, kind, now);
        self.after_local(
            env,
            prior,
            reply,
            inbox.items.len().saturating_sub(count),
            now,
        )
    }

    pub(super) fn local_press(
        &mut self,
        env: &Environment,
        inbox: &mut Inbox,
        id: ButtonId,
        action: intake::Action,
        now: i64,
    ) -> Vec<Effect> {
        let prior = self.local.clone();
        let count = inbox.items.len();
        let mut reply = self.local.press(inbox, action, now);
        // Reusable navigation returns the same reply plus an effect. Preserve
        // its neighboring controls and avoid appending a duplicate preview.
        if !reply.changed
            && self
                .local
                .current()
                .buttons
                .iter()
                .any(|b| b.action == action)
        {
            if let Some(effect) = reply.effect.take() {
                return self.local_effect(env, effect, Some(id), now);
            }
        }
        self.after_local(
            env,
            prior,
            reply,
            inbox.items.len().saturating_sub(count),
            now,
        )
    }

    fn after_local(
        &mut self,
        env: &Environment,
        prior: intake::Conversation,
        reply: Reply,
        added: usize,
        now: i64,
    ) -> Vec<Effect> {
        if reply.changed {
            self.save = Some(Save::Local {
                prior: Box::new(prior),
                reply,
                added,
            });
            return vec![Effect::Changed];
        }
        self.present_local(env, reply, added, now)
    }

    pub(super) fn present_local(
        &mut self,
        env: &Environment,
        reply: Reply,
        added: usize,
        now: i64,
    ) -> Vec<Effect> {
        let mut card = Card::local(reply.kind, reply.text, now);
        card.message.ids = reply.ids;
        for button in reply.buttons {
            if self.can_refine
                && reply.kind == ReplyKind::Preview
                && matches!(self.local.effect_for(button.action),Some(Request::Compose{context,text})
                    if *context == self.context && self.log.last_input().is_some_and(|m|m.text.trim()==text.trim()))
            {
                // Keep the original bytes and line endings, even though the
                // intent parser works on a whitespace-trimmed instruction.
                card.button(button.label, ButtonKind::Refine, Operation::Refine);
                continue;
            }
            card.button(
                button.label,
                button.action.kind.into(),
                Operation::Local(button.action),
            );
        }
        if reply.kind == ReplyKind::Working {
            let task = match reply.effect {
                Some(Request::Lectures {
                    turn,
                    request,
                    interactive,
                }) => {
                    if env.offline {
                        Err("离线模式下未查询学校讲座页面。".into())
                    } else {
                        Worker::lectures(env.clients.clone(), turn, request, interactive)
                    }
                }
                Some(Request::AppCatalog { turn }) => {
                    if env.offline {
                        Err("离线模式下未读取本机应用列表。".into())
                    } else {
                        Worker::catalog(turn, env.clients.clone())
                    }
                }
                _ => Err("未收到可执行的查询请求。".into()),
            };
            match task {
                Ok(worker) => self.start_worker(worker, card),
                Err(error) => {
                    let mut failure = Card::local(ReplyKind::Error, error, now);
                    self.complete_lecture(&mut failure, 0);
                    if self.can_refine {
                        failure.refine();
                    }
                    self.log.show(failure);
                }
            }
            return Vec::new();
        }
        self.complete_lecture(&mut card, added);
        if self.can_refine && matches!(reply.kind, ReplyKind::Preview | ReplyKind::Error) {
            card.refine();
        }
        if !card.message.text.is_empty() || !card.message.buttons.is_empty() {
            self.log.show(card);
        }
        if let Some(effect) = reply.effect {
            return self.local_effect(env, effect, None, now);
        }
        Vec::new()
    }

    /// A successful page read can still require a separate import approval.
    /// Keep the local check and Agent tool slot paired through login, filtering
    /// and save. Only actual inserted items count towards the receipt.
    fn complete_lecture(&mut self, card: &mut Card, added: usize) {
        let Some(task) = &self.lecture else {
            return;
        };
        let outcome = match card.message.kind {
            ReplyKind::Answer => task.lookup,
            ReplyKind::Applied => Some(match task.lookup {
                Some(Outcome::Partial { .. }) => Outcome::Partial { added },
                Some(Outcome::Succeeded { .. }) => Outcome::Succeeded { added },
                _ => Outcome::Failed,
            }),
            ReplyKind::Cancelled => Some(Outcome::Cancelled),
            ReplyKind::Error => Some(Outcome::Failed),
            _ => return,
        };
        if let Some(outcome) = outcome {
            let receipt = task.receipt;
            self.lecture = None;
            self.attach_result(card, receipt, outcome);
        } else {
            // Login is optional. Declining must resolve the open tool slot.
            card.button("取消查询", ButtonKind::Cancel, Operation::Cancel);
        }
    }

    fn local_effect(
        &mut self,
        env: &Environment,
        effect: Request,
        button: Option<ButtonId>,
        now: i64,
    ) -> Vec<Effect> {
        let (action, progress) = match effect {
            Request::Items(ids) => return vec![Effect::Items(ids)],
            Request::OpenItem(id) => return vec![Effect::OpenItem(id)],
            Request::Compose { context, text } => {
                if context == self.context && !text.is_empty() {
                    self.draft.clone_from(&text);
                }
                return vec![Effect::Compose { context, text }];
            }
            Request::Sources => {
                return vec![Effect::Sources {
                    source: String::new(),
                }]
            }
            Request::ModelUsage => return vec![Effect::ModelUsage],
            Request::SourceAddress { calendar } => return vec![Effect::SourceAddress { calendar }],
            Request::LoginUcas => (Action::LoginUcas, "请在国科大在线完成登录。"),
            Request::Notifications => (Action::EnableNotifications, "请按系统提示授权通知访问。"),
            Request::OpenChat(source) => (Action::OpenChat(source), "正在等待聊天客户端响应…"),
            Request::ChatHistory {
                source,
                index,
                full,
            } => (
                Action::History {
                    source,
                    index,
                    full,
                },
                "正在等待确认和历史检查结果…",
            ),
            Request::Recheck(source) if source == "ALL" => {
                (Action::CheckAll, "正在等待全部来源的检查结果…")
            }
            Request::Recheck(source) => (Action::Recheck(source), "正在等待来源检查结果…"),
            Request::Lectures { .. } | Request::AppCatalog { .. } => {
                return self.error("请重新发送查询要求。", now)
            }
        };
        self.request_source(action, button, None, env.offline, progress, now)
    }
}
