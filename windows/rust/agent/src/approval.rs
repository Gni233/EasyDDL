//! The only code path where a model proposal can be applied. Every value was
//! reconstructed from a typed local target, not from mutable transcript text.

use crate::answer::Facts;
use crate::coverage::{self, label};
use crate::run::Session;
use crate::tools::{self, Proposal};
use crate::wire::Slot;
use crate::{
    Conversation, Effect, Operation, Options, Outcome, Pending, Receipt, Reply, ReplyKind, STALE,
};
use easyddl_courses::{coverage as course_coverage, Provider};
use easyddl_domain::Inbox;
use easyddl_rules::{InstructionPlan, Rule};
use serde_json::json;

impl Conversation {
    pub(super) fn preview(
        &mut self,
        action: Box<Proposal>,
        slot: Option<Slot>,
    ) -> Result<Reply, String> {
        let mut reply = Reply {
            ids: action.ids(),
            ..Reply::new(ReplyKind::Preview, action.summary())
        };
        let name = action.name();
        let button = match action.as_ref() {
            Proposal::Plan => return Err("规则计划需要先生成预览。".into()),
            Proposal::Effort(effort) => {
                return Ok(self.present(
                    reply,
                    vec![
                        (
                            format!("用 {} 继续", effort.parameter()),
                            Operation::Effort(Some(*effort)),
                        ),
                        ("保持当前".into(), Operation::Effort(None)),
                    ],
                    slot,
                ));
            }
            Proposal::Lectures(request) => {
                // This permits the previously requested official lookup only.
                // Login, timetable access and any import use the host workflow.
                return Ok(self.start_service(Effect::Lectures(request.clone()), slot));
            }
            Proposal::Appearance(change) => {
                reply.text = change.preview();
                reply.appearance = Some(change.as_ref().clone());
                "应用外观"
            }
            Proposal::Chat(chat) => {
                reply.text = format!("{}\n\n{}", reply.text, chat.prompt);
                "确认补收"
            }
            Proposal::Deadline(..) => "确认校正",
            Proposal::Reminder(..) => "确认提醒",
            Proposal::Status(..) => "确认更改",
        };
        Ok(self.present(
            reply,
            vec![
                (button.into(), Operation::Approve(action)),
                ("取消预览".into(), Operation::Decline(name)),
            ],
            slot,
        ))
    }

    pub(super) fn approve(
        &mut self,
        inbox: &mut Inbox,
        proposal: Proposal,
        slot: Option<Slot>,
        now: i64,
    ) -> Result<Reply, String> {
        let session = self.session.as_mut().ok_or(STALE)?;
        let dir = &session.profile.directory;
        let name = proposal.name();
        let ids = proposal.ids();
        let summary = proposal.summary();
        let (text, details, changed) = match proposal {
            Proposal::Chat(chat) => {
                chat.validate(dir, inbox, &session.instruction, now)?;
                return Ok(self.start_service(
                    Effect::ChatCheck {
                        source: chat.source,
                        index: chat.index,
                        full: chat.full,
                    },
                    slot,
                ));
            }
            Proposal::Appearance(change) => {
                change.approve(dir, self.system_dark)?;
                ("外观已应用。".into(), json!({"status":"applied"}), false)
            }
            Proposal::Deadline(target, edit) => {
                if !easyddl_dates::apply_deadline(inbox, &target, edit, now)? {
                    return Err("事项或来源时间已变化，请重新核对截止时间。".into());
                }
                let date = edit.date().or(target.source);
                let title = crate::records::text(&target.title, 180);
                let label = if edit.day.is_some() {
                    "已校正截止时间"
                } else {
                    "已恢复来源时间"
                };
                let text = format!("「{title}」{label} · {}", easyddl_dates::display(date));
                (
                    text,
                    json!({"status":"applied","id":target.id,"day":date.map(|d|d.day.to_string()),
                    "due":date.and_then(|d|d.exact_time()).and_then(crate::records::when)}),
                    true,
                )
            }
            Proposal::Reminder(target, edit) => {
                if !easyddl_reminders::apply_reminder(
                    inbox,
                    std::slice::from_ref(&target),
                    &edit,
                    now,
                )? {
                    return Err("事项或提醒已变化，请重新核对。".into());
                }
                (
                    format!("已{summary}。"),
                    json!({"status":"applied","id":target.id,"minutes":edit.minutes}),
                    true,
                )
            }
            Proposal::Status(target, edit) => {
                let undo = easyddl_actions::apply_status_with_undo(
                    inbox,
                    std::slice::from_ref(&target),
                    &edit,
                    now,
                )?
                .ok_or("事项状态已变化，请重新核对。")?;
                session.status_undo = Some(undo);
                (
                    format!("已{summary}。"),
                    json!({"status":"applied","id":target.reference.id,"done":edit.done}),
                    true,
                )
            }
            _ => return Err(STALE.into()),
        };
        session.resolve(slot.as_ref(), name, details);
        self.record(Reply {
            changed,
            ids,
            ..Reply::new(ReplyKind::Applied, text)
        })
    }

    pub(super) fn apply_rules(
        &mut self,
        inbox: &mut Inbox,
        plan: &InstructionPlan,
        slot: Option<Slot>,
        now: i64,
    ) -> Result<Reply, String> {
        let session = self.session.as_mut().ok_or(STALE)?;
        let previous = easyddl_rules::undo_token(inbox);
        let mut updated = inbox.clone();
        let text = easyddl_rules::apply(&mut updated, plan)?;
        let changed = updated != *inbox;
        if changed {
            *inbox = updated;
        }
        session.undo =
            easyddl_rules::undo_token(inbox).filter(|value| Some(value) != previous.as_ref());
        session.resolve(
            slot.as_ref(),
            tools::RULE,
            json!({
                "status":if changed {"applied"} else {"unchanged"},
                "calendarAddressPending":plan.calendar_address_pending,
                "pendingWebAddresses":plan.pending_web_addresses.len()
            }),
        );
        self.update_services(inbox, now, true);
        let mut reply = Reply::new(
            if changed {
                ReplyKind::Applied
            } else {
                ReplyKind::Answer
            },
            text,
        );
        reply.changed = changed;
        self.record(reply)
    }

    pub(super) fn undo_rules(&mut self, inbox: &mut Inbox, now: i64) -> Result<Reply, String> {
        let session = self.session.as_mut().ok_or(STALE)?;
        let token = session.undo.take().ok_or(STALE)?;
        let mut updated = inbox.clone();
        let text = easyddl_rules::undo_confirmed(&mut updated, &token)?;
        *inbox = updated;
        session.resolve(
            None,
            tools::RULE,
            json!({"tool":tools::RULE,"status":"undone"}),
        );
        self.update_services(inbox, now, true);
        self.record(Reply {
            changed: true,
            ..Reply::new(ReplyKind::Applied, text)
        })
    }

    pub(super) fn undo_status(&mut self, inbox: &mut Inbox, now: i64) -> Result<Reply, String> {
        let session = self.session.as_mut().ok_or(STALE)?;
        let undo = session.status_undo.take().ok_or(STALE)?;
        let [item] = undo.targets.as_slice() else {
            return Err(STALE.into());
        };
        if !undo.apply(inbox, now)? {
            return Err("事项状态已变化，请重新核对。".into());
        }
        session.resolve(
            None,
            tools::STATUS,
            json!({
                "tool":tools::STATUS,"status":"undone","id":item.reference.id,"done":undo.edit.done
            }),
        );
        self.record(Reply {
            changed: true,
            ids: vec![item.reference.id],
            ..Reply::new(
                ReplyKind::Applied,
                format!(
                    "已撤销「{}」的状态更改。",
                    crate::records::text(&item.title, 180)
                ),
            )
        })
    }

    fn record(&mut self, reply: Reply) -> Result<Reply, String> {
        let session = self.session.as_mut().ok_or(STALE)?;
        // A changed item can invalidate every row of a prior filtered query.
        // A continuation must read again before using any of those facts.
        session.facts = Facts::default();
        session.facts.receipt = Some(reply.text.clone());
        let options = self.next_options(true);
        Ok(self.present(reply, options, None))
    }

    pub(super) fn start_service(&mut self, effect: Effect, slot: Option<Slot>) -> Reply {
        let pending = Pending::new(slot, Vec::new(), Some(effect.clone()));
        let receipt = Receipt(pending.turn);
        self.pending = Some(pending);
        self.services.retain(|(_, option)| option != &effect);
        let text = match &effect {
            Effect::Lectures(request) => format!("正在查询{}…", request.label()),
            Effect::ChatCheck { source, .. } => format!("正在准备补查{}历史…", label(source)),
            Effect::ConnectUcas => "请在国科大在线完成登录。".into(),
            Effect::EnableNotifications => "请按系统提示授权通知访问。".into(),
            Effect::Sources { .. } => "请核对来源设置。".into(),
        };
        Reply {
            effect: Some(effect),
            receipt: Some(receipt),
            ..Reply::new(ReplyKind::Working, text)
        }
    }

    /// Call once the host has an actual result, not when an operation is merely
    /// queued or started. The model cannot fabricate a Receipt or send a raw
    /// string into the conversation via this route.
    pub fn finish(&mut self, receipt: Receipt, outcome: Outcome) -> Result<Reply, String> {
        let pending = self
            .pending
            .as_ref()
            .filter(|p| p.turn == receipt.0 && p.waiting.is_some())
            .ok_or(STALE)?;
        pending.claim()?;
        let pending = self.pending.take().ok_or(STALE)?;
        let effect = pending.waiting.ok_or(STALE)?;
        let session = self.session.as_mut().ok_or(STALE)?;
        let (name, activity) = match &effect {
            Effect::ChatCheck { source, .. } => (tools::CHAT, format!("{}历史补查", label(source))),
            Effect::Lectures(request) => (
                easyddl_lectures::TOOL_NAME,
                format!("{}查询", request.label()),
            ),
            Effect::ConnectUcas => ("connect_ucas", "国科大在线接入".into()),
            Effect::EnableNotifications => ("enable_notifications", "系统通知接入".into()),
            Effect::Sources { .. } => return Err(STALE.into()),
        };
        let (kind, status, added, text) = match outcome {
            Outcome::Succeeded { added } => {
                let suffix = if added > 0 {
                    format!("，新增 {added} 条事项")
                } else {
                    String::new()
                };
                (
                    ReplyKind::Answer,
                    "succeeded",
                    Some(added),
                    format!("{activity}已完成{suffix}。"),
                )
            }
            Outcome::Partial { added } => (
                ReplyKind::Answer,
                "partial",
                Some(added),
                format!("{activity}仅完成一部分，新增 {added} 条事项，仍有内容待核对。"),
            ),
            Outcome::Cancelled => (
                ReplyKind::Cancelled,
                "cancelled",
                None,
                format!("已取消{activity}。"),
            ),
            Outcome::Failed => (
                ReplyKind::Error,
                "failed",
                None,
                format!("{activity}未完成，可检查连接后重试。"),
            ),
        };
        session.resolve(
            pending.slot.as_ref(),
            name,
            json!({"operation":name,"status":status,"added":added}),
        );
        if matches!(outcome, Outcome::Failed | Outcome::Partial { .. }) {
            match effect {
                Effect::ConnectUcas | Effect::EnableNotifications => {
                    self.services.insert(0, (format!("重试{activity}"), effect));
                }
                _ if !self
                    .services
                    .iter()
                    .any(|(_, effect)| matches!(effect, Effect::Sources { .. })) =>
                {
                    self.services.push((
                        "查看来源".into(),
                        Effect::Sources {
                            source: String::new(),
                        },
                    ));
                }
                _ => {}
            }
        }
        self.record(Reply::new(kind, text))
    }

    pub(super) fn update_services(&mut self, inbox: &Inbox, now: i64, after_rules: bool) {
        self.services.clear();
        self.chat_offer = None;
        let Some(session) = &self.session else {
            return;
        };
        let instruction = &session.instruction;
        let dir = &session.profile.directory;
        let missed = coverage::missing_dated_chat_notice(instruction);
        let query = easyddl_actions::coverage_query(instruction);
        let coverage = session.facts.has_coverage();
        if !after_rules && !coverage && query.is_none() && missed.is_none() {
            return;
        }
        let rules = Rule::from_inbox(inbox);
        if let Some(source) = missed {
            if !resolved(session, tools::CHAT)
                && coverage::Chat::proposal(dir, inbox, &json!({"source":source}), instruction, now)
                    .is_ok()
            {
                self.chat_offer = Some(source.into());
            }
        }
        let wants = |key: &str| after_rules || query.as_ref().map_or(coverage, |q| q.shows(key));
        if wants("UCAS") || wants("COURSES") {
            let campus = course_coverage(dir, inbox, Provider::Ucas, now);
            if campus.needs_login
                && !self.course_checking
                && (campus.configured
                    || rules.uses_automatic_qq_courses()
                    || instruction.contains("国科大在线"))
                && !resolved(session, "connect_ucas")
            {
                self.services
                    .push(("登录国科大在线".into(), Effect::ConnectUcas));
            }
        }
        let notifications = wants("NOTIFICATIONS") || wants("QQ") || wants("WECHAT");
        let configured = easyddl_channels::toast_scope(&rules, "QQ")
            || easyddl_channels::toast_scope(&rules, "WECHAT")
            || rules.uses_source("APP")
            || !rules.applications.is_empty();
        let needs_access = !easyddl_channels::enabled(dir)
            || ["QQ", "WECHAT"].iter().any(|channel| {
                easyddl_channels::toast_scope(&rules, channel)
                    && self
                        .disconnected
                        .contains(&format!("notification:{channel}"))
            })
            || rules.applications.keys().any(|key| {
                self.disconnected
                    .contains(&easyddl_rules::application_key(key))
            });
        if !self.history_only
            && notifications
            && configured
            && needs_access
            && !resolved(session, "enable_notifications")
        {
            self.services.push((
                "接入系统通知并补查留存通知".into(),
                Effect::EnableNotifications,
            ));
        }
        let caption = if let Some(source) = missed {
            if rules.chat_routes(source).is_empty() {
                format!("设置{}汇入", label(source))
            } else {
                format!("查看{}来源", label(source))
            }
        } else {
            "查看来源".into()
        };
        self.services.push((
            caption,
            Effect::Sources {
                source: missed.unwrap_or_default().into(),
            },
        ));
    }

    pub(super) fn next_options(&self, allow_continue: bool) -> Options {
        let Some(session) = &self.session else {
            return vec![];
        };
        let mut options = Vec::new();
        if !allow_continue {
            if let Some(source) = self.chat_offer.as_deref() {
                options.push((
                    format!("核对{}近 4 个月历史", label(source)),
                    Operation::OfferChat(source.into()),
                ));
            }
        }
        options.extend(
            self.services
                .iter()
                .map(|(label, service)| (label.clone(), Operation::Service(service.clone()))),
        );
        if allow_continue && session.transcript.limit().is_none() {
            options.push(("继续处理".into(), Operation::Continue));
        }
        if session.undo.is_some() {
            options.push(("撤销这次规则调整".into(), Operation::UndoRules));
        }
        if session.status_undo.is_some() {
            options.push(("撤销状态更改".into(), Operation::UndoStatus));
        }
        options
    }
}

fn resolved(session: &Session, name: &str) -> bool {
    session.resolved.iter().any(|value| value == name)
}
