//! One composer context, retained while a different item or page is open.
mod assistant;
mod local;

use crate::{
    source::Pending,
    view::{Card, Log, Operation},
    worker::{Arrival, Prompt, Worker},
    ButtonId, ButtonKind, Context, Effect, Environment, ReplyKind,
};
use easyddl_actions::{item_ref, remembered_item, ItemRef};
use easyddl_agent as agent;
use easyddl_domain::Inbox;
use easyddl_intake as intake;
use easyddl_sources::Outcome;

const SAVE_FAILED: &str = "未能保存，这次更改没有生效。";
pub(super) const UNAVAILABLE: &str = "这条事项已变化或已移除，请重新打开事项后再试。";

enum Origin {
    Model,
    Press(intake::ActionKind),
    Saved,
}

enum Save {
    Local {
        prior: Box<intake::Conversation>,
        reply: intake::Reply,
        added: usize,
    },
    Agent(Box<agent::Reply>),
}

struct Lecture {
    receipt: agent::Receipt,
    lookup: Option<Outcome>,
}

pub(super) struct Session {
    pub context: Context,
    pub draft: String,
    pub log: Log,
    pub local: intake::Conversation,
    pub agent: agent::Conversation,
    pub pending: Vec<Pending>,
    suggestions: Vec<easyddl_sources::Action>,
    target: Option<ItemRef>,
    worker: Option<(u64, Worker)>,
    save: Option<Save>,
    lecture: Option<Lecture>,
    can_refine: bool,
}

impl Drop for Session {
    fn drop(&mut self) {
        // A model worker shares the cancellation flag with this session.
        self.agent.reset();
    }
}

impl Session {
    pub fn restrict_to_history(&mut self) {
        self.local.restrict_to_history();
        self.agent.restrict_to_history();
    }

    pub fn configure(&mut self, env: &Environment) {
        if env.history_only {
            self.restrict_to_history();
        }
        self.local.set_connections(env.connections.clone());
        self.agent.set_connections(&env.connections);
        self.agent.set_system_dark(env.dark);
    }

    pub fn new(context: Context) -> Self {
        Self {
            context,
            draft: String::new(),
            log: Log::default(),
            local: intake::Conversation::default(),
            agent: agent::Conversation::default(),
            pending: Vec::new(),
            suggestions: Vec::new(),
            target: None,
            worker: None,
            save: None,
            lecture: None,
            can_refine: false,
        }
    }

    pub fn busy(&self) -> bool {
        self.worker.is_some() || self.saving()
    }
    pub fn saving(&self) -> bool {
        self.save.is_some()
    }

    pub fn can_cancel(&self, op: Operation) -> bool {
        self.worker.is_some()
            && matches!(
                op,
                Operation::Cancel
                    | Operation::Local(intake::Action {
                        kind: intake::ActionKind::Cancel,
                        ..
                    })
            )
    }

    fn stop_worker(&mut self) {
        if let Some((row, _)) = self.worker.take() {
            self.log.remove(row);
        }
    }

    pub fn invalidate_agent(&mut self) {
        let running = matches!(
            self.worker,
            Some((_, Worker::Agent(_) | Worker::Scopes { .. }))
        );
        if running || self.lecture.is_some() {
            self.stop_worker();
            self.lecture = None;
            self.log.retire();
            if let Some(request) = self.log.last_input() {
                if self.draft.is_empty() {
                    self.draft.clone_from(&request.text);
                }
            }
        }
        if self.log.has_agent_actions() {
            self.log.retire();
        }
        self.detach_agent_sources();
        self.agent.reset();
    }

    pub fn switch_mode(&mut self) {
        if self.log.editable() && self.draft.is_empty() {
            if let Some(original) = self.log.last_input() {
                self.draft.clone_from(&original.text);
            }
        }
        self.invalidate_agent();
        self.log.retire();
    }

    /// Never silently re-use an item ID for a different piece of evidence
    /// following a sync, merge, split or delete while the composer was hidden.
    pub(super) fn valid_target(&mut self, inbox: &Inbox) -> bool {
        let (Context::Item(id) | Context::Deadline(id)) = self.context else {
            return true;
        };
        if self.target.is_none() {
            self.target = item_ref(inbox, id);
        }
        self.target
            .as_ref()
            .and_then(|reference| remembered_item(inbox, reference))
            .is_some_and(|item| item.id == id)
    }

    fn begin(&mut self, text: &str, editable: bool, now: i64) {
        self.lecture = None;
        self.suggestions.clear();
        self.can_refine = editable;
        self.log.send(text, now);
        self.expire_sources();
    }

    fn error(&mut self, text: impl Into<String>, now: i64) -> Vec<Effect> {
        let mut card = Card::local(ReplyKind::Error, text, now);
        if self.can_refine {
            card.refine();
        }
        self.log.show(card);
        Vec::new()
    }

    pub fn submit(
        &mut self,
        env: &Environment,
        inbox: &mut Inbox,
        text: &str,
        now: i64,
    ) -> Vec<Effect> {
        let instruction = text.trim();
        let general = self.context == Context::General;
        let limit = if matches!(self.context, Context::Deadline(_)) {
            200
        } else {
            1000
        };
        let length = instruction.encode_utf16().take(12_017).count();
        let pasted = (length <= 12_016)
            .then(|| intake::pasted_body(instruction))
            .flatten();
        let memory = intake::memory_request(instruction);
        let invalid = if instruction.contains('\0') {
            Some("要求中包含无法显示的字符，请检查原文。".to_owned())
        } else if !general && (pasted.is_some() || memory) {
            // An item-specific request must never send a memory instruction
            // or a pasted export to the model as an ordinary follow-up.
            self.begin(text, false, now);
            self.draft.clear();
            let mut card = Card::local(
                ReplyKind::Choice,
                "请切换到普通汇入，再处理原文或记忆。",
                now,
            );
            card.button("切换到普通汇入", ButtonKind::Navigate, Operation::General);
            self.log.show(card);
            return Vec::new();
        } else if length == 0 || length > limit && pasted.is_none() {
            Some(format!("请输入 1 至 {limit} 字的要求。"))
        } else if !self.valid_target(inbox) {
            Some(UNAVAILABLE.to_owned())
        } else {
            None
        };
        if let Some(message) = invalid {
            self.draft = text.to_owned();
            self.log.push(Card::local(ReplyKind::Error, message, now));
            return Vec::new();
        }
        // Keep the exact request, including pasted line breaks, in the UI.
        // Only interpretation is allowed to trim surrounding whitespace.
        self.begin(text, true, now);
        self.draft.clear();
        if pasted.is_none() && easyddl_model::requests_report(instruction) {
            let report = env.model.usage().describe();
            self.log.show(Card::local(ReplyKind::Answer, report, now));
            return Vec::new();
        }
        let local_only = pasted.is_some()
            || general
                && (memory
                    || easyddl_channels::app_requests(instruction)
                        .iter()
                        .any(|r| !r.dedicated()));
        if env.enabled && !local_only {
            return self.start_agent(env, inbox, Prompt::Text(text.to_owned(), self.context), now);
        }
        if !local_only && general && easyddl_appearance::requested(instruction) {
            let text = if env.configuration.is_some() {
                "启用 Agent 后，可以在这里预览外观调整。"
            } else {
                "请先配置模型并启用 Agent，再预览外观调整。"
            };
            let mut card = Card::local(ReplyKind::Answer, text, now);
            card.refine();
            self.log.show(card);
            return Vec::new();
        }
        self.local_input(env, inbox, text, now)
    }

    pub fn press(
        &mut self,
        env: &Environment,
        inbox: &mut Inbox,
        id: ButtonId,
        op: Operation,
        now: i64,
    ) -> Vec<Effect> {
        match op {
            Operation::Local(action) => {
                if self.can_cancel(op) {
                    self.stop_worker();
                }
                self.local_press(env, inbox, id, action, now)
            }
            Operation::Agent(action) => self.agent_press(env, inbox, action, now),
            Operation::General => {
                let Some(original) = self.log.last_input() else {
                    return Vec::new();
                };
                vec![Effect::Compose {
                    context: Context::General,
                    text: original.text.clone(),
                }]
            }
            Operation::View => self
                .log
                .button_items(id)
                .map(Effect::Items)
                .into_iter()
                .collect(),
            Operation::Suggestion(index) => {
                let Some(action) = self.suggestions.get(index).cloned() else {
                    return Vec::new();
                };
                self.suggestions.clear();
                self.log.dismiss_group(id);
                self.request_source(action, None, None, env.offline, "正在核对汇入范围…", now)
            }
            Operation::Refine => {
                let Some(original) = self.log.last_input() else {
                    return Vec::new();
                };
                self.draft.clone_from(&original.text);
                self.log.retire();
                self.lecture = None;
                self.detach_agent_sources();
                vec![Effect::Compose {
                    context: self.context,
                    text: self.draft.clone(),
                }]
            }
            Operation::Cancel => {
                if matches!(self.worker, Some((_, Worker::Agent(_)))) {
                    self.agent.reset();
                }
                self.stop_worker();
                let mut card = Card::local(ReplyKind::Cancelled, "已取消这次处理。", now);
                if let Some(lecture) = self.lecture.take() {
                    self.attach_result(&mut card, lecture.receipt, Outcome::Cancelled);
                }
                if self.can_refine {
                    card.refine();
                }
                self.log.show(card);
                Vec::new()
            }
        }
    }

    fn start_worker(&mut self, worker: Worker, mut progress: Card) {
        if !progress
            .message
            .buttons
            .iter()
            .any(|b| b.kind == ButtonKind::Cancel)
        {
            progress.button("取消", ButtonKind::Cancel, Operation::Cancel);
        }
        let row = self.log.show(progress);
        self.worker = Some((row, worker));
    }

    pub fn poll(&mut self, env: &Environment, inbox: &Inbox, now: i64) -> Option<Vec<Effect>> {
        let arrival = self.worker.as_ref()?.1.poll()?;
        self.stop_worker();
        if !self.valid_target(inbox) {
            self.invalidate_agent();
            return Some(self.error(UNAVAILABLE, now));
        }
        let reply = match arrival {
            Arrival::Agent(answer) => return Some(self.agent_arrival(env, answer, now)),
            Arrival::Catalog(turn, Ok(apps)) if env.enabled => {
                let requests = self
                    .log
                    .last_input()
                    .map(|m| easyddl_channels::app_requests(&m.text))
                    .unwrap_or_default();
                if !requests.is_empty()
                    && easyddl_channels::prepare_apps(inbox, &apps, &requests).is_err()
                {
                    let Some(config) = env.configuration.as_ref().filter(|_| env.authorized())
                    else {
                        return Some(self.error(crate::worker::SETTINGS, now));
                    };
                    let task =
                        Worker::scopes(turn, apps, requests, inbox.clone(), env, config.clone());
                    return Some(match task {
                        Ok(worker) => {
                            self.start_worker(
                                worker,
                                Card::local(ReplyKind::Working, "正在核对应用通知范围…", now),
                            );
                            Vec::new()
                        }
                        Err(message) => self.error(message, now),
                    });
                }
                self.local.catalog(inbox, turn, Ok(apps))
            }
            Arrival::Catalog(turn, apps) => self.local.catalog(inbox, turn, apps),
            Arrival::Scopes(turn, Ok((apps, changes))) if env.authorized() => {
                self.local.catalog_with_changes(inbox, turn, apps, changes)
            }
            Arrival::Scopes(_, Ok(_)) => return Some(self.error(crate::worker::SETTINGS, now)),
            Arrival::Scopes(_, Err(message)) => return Some(self.error(message, now)),
            Arrival::Lectures(turn, check, result) => {
                if let (Some(task), Ok(easyddl_lectures::Outcome::Preview(preview))) =
                    (&mut self.lecture, &result)
                {
                    task.lookup = Some(if !preview.listings_available {
                        Outcome::Failed
                    } else if check && (!preview.timetable_available || preview.unverified > 0) {
                        Outcome::Partial { added: 0 }
                    } else {
                        Outcome::Succeeded { added: 0 }
                    });
                }
                self.local.lectures(turn, result)
            }
        };
        Some(match reply {
            Some(reply) if !reply.changed => self.present_local(env, reply, 0, now),
            _ => self.error("本次查询已失效，请重新发送要求。", now),
        })
    }

    pub fn saved(&mut self, env: &Environment, success: bool, now: i64) -> Vec<Effect> {
        let Some(pending) = self.save.take() else {
            return Vec::new();
        };
        match pending {
            Save::Local {
                prior,
                reply,
                added,
            } => {
                if success {
                    return self.present_local(env, reply, added, now);
                }
                self.local = *prior;
                self.log.refresh_handles();
                let mut card = Card::local(ReplyKind::Error, SAVE_FAILED, now);
                if self.can_refine && !self.log.has_actions() {
                    card.refine();
                }
                self.log.push(card);
                Vec::new()
            }
            Save::Agent(reply) => {
                if success {
                    return self.present_agent(env, *reply, Origin::Saved, now);
                }
                // Agent snapshots share a one-use approval flag. On failure
                // invalidate the claimed approval and its unsaved tool result.
                self.agent.reset();
                self.error(SAVE_FAILED, now)
            }
        }
    }
}
