use super::{
    api::Operation,
    capture::notice_key,
    requests::{Report, Slot, State},
    settings, Action, Approval, Command, Confirmation, Control, Edit, Event, Response, Sources,
    STALE,
};
use easyddl_channels::{self as channels, HistoryMode, HistoryStatus};
use easyddl_courses::{self as courses, Provider};
use easyddl_domain::{Fields, Inbox};
use easyddl_feeds as feeds;
use easyddl_rules::{application_key, website_key};
use std::sync::atomic::{AtomicU64, Ordering};

enum Approved {
    History {
        source: String,
        index: usize,
        full: bool,
        token: String,
    },
    Replay(String),
    Login,
    Remove(String),
    Unbind(String),
    Forget(String),
    Suggestion(Box<channels::Suggestion>),
}

enum Field {
    Course(String),
    Add(bool),
    Correct(String),
}

#[derive(Default)]
pub(super) struct Prompts {
    approve: Option<(Approval, Fields, Approved)>,
    edit: Option<(Edit, Fields, Field)>,
}

fn ticket() -> u64 {
    static NEXT: AtomicU64 = AtomicU64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

fn suggestion_key(s: &channels::Suggestion) -> String {
    courses::links::hash(&format!(
        "{}\n{}\n{}\n{}\n{}",
        s.source, s.identity, s.kind, s.message, s.preview
    ))
}

pub(super) fn suggested(s: channels::Suggestion) -> (String, Vec<Control>) {
    let key = suggestion_key(&s);
    let controls = vec![
        Control::new(
            "核对范围",
            true,
            Operation::Suggestion {
                key: key.clone(),
                keep: false,
            },
        ),
        Control::new(
            "保留当前规则",
            true,
            Operation::Suggestion { key, keep: true },
        ),
    ];
    (s.message, controls)
}

/// Optional recent keyword feedback, shared with the conversation's rules page.
pub fn suggestions(
    root: &std::path::Path,
    inbox: &Inbox,
    now: i64,
) -> Option<(String, Vec<Control>)> {
    channels::suggestion(root, inbox, now).map(suggested)
}

fn update(
    inbox: &mut Inbox,
    text: &str,
    apply: impl FnOnce(&mut Inbox) -> Result<(), String>,
) -> Result<Response, String> {
    let mut after = inbox.clone();
    apply(&mut after)?;
    let changed = after != *inbox;
    if changed {
        *inbox = after;
    }
    Ok(Response {
        changed,
        ..Response::status(text)
    })
}

fn feed(inbox: &Inbox, key: &str) -> Result<String, String> {
    feeds::list(inbox)
        .into_iter()
        .find(|address| website_key(address) == key)
        .ok_or_else(|| STALE.into())
}

fn bound(inbox: &Inbox, key: &str) -> Result<channels::Binding, String> {
    channels::bindings(inbox)?
        .into_values()
        .find(|b| application_key(&b.identity) == key)
        .ok_or_else(|| STALE.into())
}

fn pending(inbox: &Inbox, id: &str) -> Result<feeds::Pending, String> {
    feeds::pending(inbox)
        .into_iter()
        .find(|row| row.id == id)
        .ok_or_else(|| STALE.into())
}

impl Sources {
    /// Submit only present controls. History prompts and local edits are
    /// one-use and tied to the exact set of rules shown to the user.
    pub fn run(&mut self, inbox: &mut Inbox, action: Action, now: i64) -> Result<Response, String> {
        if self.stopped {
            return Err("来源服务已停止。".into());
        }
        if self.pending.is_some() {
            return Err("正在保存检查结果，请稍候。".into());
        }
        let prompts = std::mem::take(&mut self.prompts);
        let result = match action {
            Action::Confirm(token) => {
                let Some((expected, scope, approved)) = prompts.approve else {
                    return Err(STALE.into());
                };
                if token != expected || scope != settings(inbox) {
                    return Err(STALE.into());
                }
                self.approve(inbox, approved, now)
            }
            Action::Edit { field, value } => {
                let Some((expected, scope, edit)) = prompts.edit else {
                    return Err(STALE.into());
                };
                if field != expected || scope != settings(inbox) {
                    return Err(STALE.into());
                }
                self.edit(inbox, edit, value.trim())
            }
            Action::Control(Command(op)) => self.control(inbox, op, now),
            Action::LoginUcas => self.start_course(inbox, false, now),
            Action::CheckAll => self.check_all(inbox, now),
            Action::Recheck(target) => self.recheck(inbox, &target, now),
            Action::OpenChat(source) => {
                if !matches!(source.as_str(), "QQ" | "WECHAT") {
                    return Err("请选择 QQ 或微信。".into());
                }
                self.channels_mut()?.open_chat(&source)?;
                let id = self.requests.begin(source, [Slot::Open]);
                Ok(Response::started(id, "正在打开客户端…"))
            }
            Action::History {
                source,
                index,
                full,
            } => self.history_prompt(inbox, &source, index, full, None),
            Action::HistoryConfirmed { .. } if !self.training.enabled() => {
                self.active()?;
                Err("智能模式已关闭，请重新核对补查范围。".into())
            }
            Action::HistoryConfirmed {
                source,
                index,
                full,
            } => self.start_history(inbox, &source, index, full, None),
            Action::CancelHistory => {
                let channels = self.channels_mut()?;
                if !channels.history_running() {
                    return Err("当前没有正在补查的聊天历史。".into());
                }
                channels.cancel_history();
                Ok(Response::status("正在停止补查并恢复客户端…"))
            }
            Action::CancelCourse => {
                self.active()?;
                if !self.courses.running() {
                    return Err("当前没有正在检查的课程。".into());
                }
                self.courses.cancel();
                Ok(Response::status("正在取消课程检查…"))
            }
            Action::CancelReplay => {
                self.channels_mut()?.cancel_replay();
                self.drain_cancelled();
                Ok(Response::status("已请求取消留存通知补查。"))
            }
            Action::EnableNotifications => {
                if self.channels()?.listening() {
                    return Ok(Response::status("系统通知已接入。"));
                }
                if self.channels()?.notifications(inbox).running {
                    return Err("正在核对通知权限，请稍候。".into());
                }
                self.channels_mut()?
                    .start_notifications(inbox, true, true)?;
                let id = self.requests.begin("NOTIFICATIONS", [Slot::Permission]);
                Ok(Response::started(id, "正在检查 Windows 通知权限…"))
            }
            Action::DisableNotifications => {
                let stopped = self.channels_mut()?.stop_notifications();
                self.drain_cancelled();
                self.requests.complete(
                    &Slot::Permission,
                    Report::new(State::Cancelled, "已取消系统通知授权。"),
                    &mut self.queued,
                );
                stopped.map(|()| Response::status("系统通知已暂停。"))
            }
        };
        if let Ok(reply) = &result {
            if reply.changed {
                self.pending = Some(super::Commit::at(now));
            } else if reply.confirm.is_none() {
                self.queued.push(Event::Refresh);
            }
        }
        result
    }

    fn drain_cancelled(&mut self) {
        if let Some(channels) = &mut self.channels {
            for done in channels.take_completed() {
                self.requests.discard(done, &mut self.queued);
            }
        }
    }

    fn ask(&mut self, inbox: &Inbox, prompt: String, label: &str, approved: Approved) -> Response {
        let id = Approval(ticket());
        self.prompts.approve = Some((id, settings(inbox), approved));
        Response {
            confirm: Some(Confirmation {
                prompt,
                label: label.into(),
                action: Action::Confirm(id),
            }),
            ..Response::default()
        }
    }

    pub(super) fn ask_notification(&mut self, inbox: &Inbox, key: &str, label: &str) -> Response {
        self.ask(
            inbox,
            format!(
                "允许 EasyDDL 按已确认的汇入范围接收 Windows 通知，并补查「{label}」的留存通知？"
            ),
            "接入通知并补查",
            Approved::Replay(key.into()),
        )
    }

    fn ask_edit(
        &mut self,
        inbox: &Inbox,
        prompt: impl Into<String>,
        value: String,
        edit: Field,
    ) -> Response {
        let field = Edit(ticket());
        self.prompts.edit = Some((field, settings(inbox), edit));
        self.queued.push(Event::Edit {
            prompt: prompt.into(),
            value,
            field,
        });
        Response::default()
    }

    fn selected(
        &self,
        inbox: &Inbox,
        source: &str,
        index: usize,
        token: Option<&str>,
    ) -> Result<HistoryStatus, String> {
        let channels = self.channels()?;
        if !self.configured(inbox) {
            return Err("请先在汇入中选择群聊和事项范围。".into());
        }
        if channels.history_running() {
            return Err("已有群聊正在补查，请稍后重试。".into());
        }
        let row = channels
            .history(inbox, source)
            .into_iter()
            .find(|row| row.index == index)
            .ok_or(STALE)?;
        if token.is_some_and(|t| t != row.token) {
            return Err(STALE.into());
        }
        Ok(row)
    }

    fn history_prompt(
        &mut self,
        inbox: &Inbox,
        source: &str,
        index: usize,
        full: bool,
        token: Option<&str>,
    ) -> Result<Response, String> {
        let row = self.selected(inbox, source, index, token)?;
        let prompt = if full { row.full_prompt } else { row.prompt };
        Ok(self.ask(
            inbox,
            prompt,
            "开始补收",
            Approved::History {
                source: row.source,
                index,
                full,
                token: row.token,
            },
        ))
    }

    fn start_history(
        &mut self,
        inbox: &Inbox,
        source: &str,
        index: usize,
        full: bool,
        token: Option<&str>,
    ) -> Result<Response, String> {
        let selected = self.selected(inbox, source, index, token)?;
        let mode = if full {
            HistoryMode::Full
        } else {
            HistoryMode::Append
        };
        // Local history always goes through the token-bearing native prompt.
        // Only an Agent-confirmed route may ask for optional search terms.
        let allow_model = token.is_none() && self.training.enabled();
        let channels = self.channels_mut()?;
        channels.set_model_enabled(allow_model);
        if let Err(message) = channels.start_checked_history(inbox, &selected, mode) {
            channels.set_model_enabled(false);
            return Err(message);
        }
        let id = self
            .requests
            .begin(source, [Slot::History(source.into(), index)]);
        Ok(Response::started(id, "正在补收聊天历史…"))
    }

    fn recheck(&mut self, inbox: &Inbox, target: &str, now: i64) -> Result<Response, String> {
        self.active()?;
        match target {
            "ALL" => return self.check_all(inbox, now),
            "UCAS" | "course:UCAS" => {
                if !courses::coverage(&self.root, inbox, Provider::Ucas, now).can_resume {
                    return Ok(self.ask(
                        inbox,
                        "需要先登录国科大在线才能继续检查课程。".into(),
                        "登录国科大在线",
                        Approved::Login,
                    ));
                }
                return self.start_course(inbox, true, now);
            }
            _ => {}
        }
        let chat = target.strip_prefix("notification:").unwrap_or(target);
        if self.configured(inbox) {
            let status = self.channels()?.notifications(inbox);
            if let Some(row) = status
                .sources
                .into_iter()
                .find(|s| s.target == target || notice_key(&s.target) == chat)
            {
                return self.replay(inbox, &notice_key(&row.target), false);
            }
            if matches!(chat, "QQ" | "WECHAT") {
                let routes = self.channels()?.history(inbox, chat);
                if let [route] = routes.as_slice() {
                    return self.history_prompt(
                        inbox,
                        chat,
                        route.index,
                        false,
                        Some(&route.token),
                    );
                }
                if routes.len() > 1 {
                    return Err("请在来源页选择要补查的群聊范围。".into());
                }
            }
        }
        if let Some(address) = feeds::list(inbox)
            .into_iter()
            .find(|a| a == target || website_key(a) == target)
        {
            return self.check_web(inbox, &website_key(&address), now);
        }
        Err("这个来源尚未接入，或汇入范围已经变化。".into())
    }

    fn approve(&mut self, inbox: &mut Inbox, op: Approved, now: i64) -> Result<Response, String> {
        match op {
            Approved::History {
                source,
                index,
                full,
                token,
            } => self.start_history(inbox, &source, index, full, Some(&token)),
            Approved::Replay(key) => self.replay(inbox, &key, true),
            Approved::Login => self.start_course(inbox, false, now),
            Approved::Suggestion(shown) => {
                self.active()?;
                let fresh = channels::suggestion_for(
                    &self.root,
                    inbox,
                    &shown.source,
                    &shown.identity,
                    &shown.kind,
                    now,
                );
                if fresh.as_ref() != Some(&shown) {
                    return Err(STALE.into());
                }
                update(inbox, "汇入范围已更新。", |inbox| {
                    channels::apply_suggestion(inbox, &shown)
                })
            }
            Approved::Remove(key) => {
                let address = feed(inbox, &key)?;
                update(
                    inbox,
                    "已移除来源，原有事项已保留。",
                    |inbox| feeds::remove(inbox, &address),
                )
            }
            Approved::Unbind(key) => {
                let before = bound(inbox, &key)?;
                update(inbox, "已停止汇入该应用的通知。", |inbox| {
                    channels::change_bindings(
                        inbox,
                        &[channels::Change {
                            before: Some(before),
                            after: None,
                        }],
                    )
                })
            }
            Approved::Forget(id) => {
                pending(inbox, &id)?;
                update(inbox, "已移除待接入网页。", |inbox| {
                    feeds::edit_pending(inbox, &id, false)
                })
            }
        }
    }

    fn edit(&mut self, inbox: &mut Inbox, field: Field, value: &str) -> Result<Response, String> {
        match field {
            Field::Course(previous) => {
                let channels = self.channels_mut()?;
                if previous != channels.qq_course() {
                    return Err(STALE.into());
                }
                channels.set_qq_course(value)?;
                channels.refresh(inbox)?;
                Ok(Response::status("QQ 作业课程范围已保存。"))
            }
            Field::Add(calendar) => update(inbox, "已保存来源。", |inbox| {
                feeds::add(inbox, value, calendar)
            }),
            Field::Correct(id) => {
                pending(inbox, &id)?;
                update(inbox, "已更新地址，等待核对。", |inbox| {
                    feeds::correct(inbox, &id, value)
                })
            }
        }
    }

    fn control(&mut self, inbox: &mut Inbox, op: Operation, now: i64) -> Result<Response, String> {
        match op {
            Operation::Compose(text) => self.queued.push(Event::Compose(text)),
            Operation::Address(calendar) => {
                if !(if calendar {
                    easyddl_rules::calendar_pending(inbox)
                } else {
                    !easyddl_rules::pending_addresses(inbox).is_empty()
                }) {
                    return Err(STALE.into());
                }
                self.queued.push(Event::Address { calendar });
            }
            Operation::NotificationSettings => {
                self.active()?;
                self.queued.push(Event::NotificationSettings);
            }
            Operation::InspectHistory {
                source,
                index,
                full,
                token,
            } => return self.history_prompt(inbox, &source, index, full, Some(&token)),
            Operation::Review { id, key } => return self.review(inbox, id, &key, now),
            Operation::Replay(key) => return self.replay(inbox, &key, false),
            Operation::RecheckWeb(key) => return self.check_web(inbox, &key, now),
            Operation::Suggestion { key, keep } => {
                self.active()?;
                let hint = channels::suggestion(&self.root, inbox, now)
                    .filter(|s| suggestion_key(s) == key)
                    .ok_or(STALE)?;
                if keep {
                    channels::keep(&self.root, &hint, now)?;
                    return Ok(Response::status("已保留当前汇入规则。"));
                }
                let text = format!("{}\n{}", hint.message, hint.preview);
                return Ok(self.ask(
                    inbox,
                    text,
                    "应用新范围",
                    Approved::Suggestion(Box::new(hint)),
                ));
            }
            Operation::QqCourse => {
                let old = self.channels()?.qq_course();
                return Ok(self.ask_edit(
                    inbox,
                    "填写课程或 QQ 群名的一部分。留空可从所有符合规则的 QQ 群补收作业。",
                    old.clone(),
                    Field::Course(old),
                ));
            }
            Operation::Unbind(key) => {
                let label = bound(inbox, &key)?.label;
                return Ok(self.ask(
                    inbox,
                    format!("停止汇入「{label}」的通知？已收录的事项会保留。"),
                    "停止汇入",
                    Approved::Unbind(key),
                ));
            }
            Operation::AddFeed(calendar) => {
                let prompt = if calendar {
                    "填写日历提供的 HTTPS 地址。"
                } else {
                    "填写网页、RSS 或 Atom 的 HTTPS 地址。"
                };
                return Ok(self.ask_edit(inbox, prompt, String::new(), Field::Add(calendar)));
            }
            Operation::RemoveFeed(key) => {
                let label = self
                    .web
                    .display(inbox)
                    .into_iter()
                    .find(|row| website_key(&row.address) == key)
                    .ok_or(STALE)?
                    .label;
                return Ok(self.ask(
                    inbox,
                    format!("移除「{label}」？已收录的事项会保留。"),
                    "移除来源",
                    Approved::Remove(key),
                ));
            }
            Operation::Correct(id) => {
                let site = pending(inbox, &id)?;
                let prompt = format!(
                    "{} · {}\n填写公开官网或栏目的 HTTPS 地址。",
                    site.publisher,
                    site.scope.summary()
                );
                return Ok(self.ask_edit(inbox, prompt, String::new(), Field::Correct(id)));
            }
            Operation::Retry(id) => {
                pending(inbox, &id)?;
                return update(inbox, "已安排重新核对网页。", |inbox| {
                    feeds::edit_pending(inbox, &id, true)
                });
            }
            Operation::Forget(id) => {
                let label = pending(inbox, &id)?.publisher;
                return Ok(self.ask(
                    inbox,
                    format!("移除待接入网页「{label}」？"),
                    "移除",
                    Approved::Forget(id),
                ));
            }
        }
        Ok(Response::default())
    }
}
