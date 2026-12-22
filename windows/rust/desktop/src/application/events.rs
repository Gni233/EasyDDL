use super::*;
use easyddl_actions as actions;
use easyddl_engine::Destination;
use std::sync::mpsc::TryRecvError;

impl App {
    pub(super) fn receive(&mut self, e: Event) -> Result {
        self.dirty = true;
        match e {
            Event::Saved(book) => {
                let first = !self.startup_complete;
                let previous = self.agenda.selected;
                let visible = previous.is_some_and(|id| self.agenda.ids.contains(&id));
                self.settings.samples = book.items.iter().any(|i| i.sample);
                self.sources.updates = actions::updates(&book);
                self.agenda.load(book, wall());
                let out_of_view =
                    visible && !self.agenda.ids.contains(&previous.unwrap_or_default());
                let dirty = self.agenda.work.as_ref().is_some_and(|w| w.dirty);
                if first || self.agenda.current_id().is_none() || (out_of_view && !dirty) {
                    let mut id = self.agenda.first();
                    if first {
                        if let Some((key, ref stable)) = self
                            .instance
                            .saved_view()
                            .and_then(|s| s.selected_item.as_ref())
                            .cloned()
                        {
                            if let Some(r) = actions::remembered_item(
                                &self.agenda.book,
                                &actions::ItemRef {
                                    id: key,
                                    key: stable.clone(),
                                },
                            )
                            .filter(|i| self.agenda.ids.contains(&i.id))
                            {
                                id = Some(r.id);
                            }
                        }
                    }
                    if previous != id || first {
                        let show_list = self.agenda.showing_list || first;
                        self.choose(id, false, false);
                        self.agenda.showing_list = show_list;
                    }
                }
                if first {
                    #[cfg(feature = "isolated-qa")]
                    self.qa
                        .attach(self.window.hwnd(), self.agenda.book.items.len())?;
                    self.startup_complete = true;
                    if !self.offline {
                        updates::record_started(&self.dir);
                        self.updates.start();
                    }
                    self.settings.version = self.updates.screen();
                    if let Some(e) = self.initial.take() {
                        self.tray_event(e)?;
                    }
                }
                #[cfg(feature = "isolated-qa")]
                self.qa.items(self.agenda.book.items.len());
                self.guide_state()?;
            }
            Event::ReadOnly {
                backup,
                skipped,
                unreadable,
            } => {
                self.agenda.read_only = true;
                let problem = if unreadable {
                    "无法完整读取事项文件。".into()
                } else {
                    format!("有 {skipped} 条记录未能读取。")
                };
                let info = format!(
                    "{problem}当前为只读状态，已保留原文件。\n\n备份位置\n{}",
                    backup.display()
                );
                self.settings.recovery = Some((info, unreadable));
                self.pref(Pref::Recovery)?;
            }
            Event::Recovered => {
                self.agenda.read_only = false;
                self.settings.recovery = None;
            }
            Event::Card(rows, countdown) => {
                self.card_rows = rows;
                self.countdown = countdown;
                self.update_card()?;
            }
            Event::Offer(r) => {
                let sent = !self.offline && self.tray.notify(&r.title, &r.message);
                self.send(Command::Acknowledge(r.key(), sent));
            }
            Event::Notice { title, message } => {
                if self.offline || !self.tray.notify(&title, &message) {
                    self.notify(format!("{title}  {message}"));
                }
            }
            Event::Status(s) => self.notify(s),
            Event::Error(s) => {
                self.intake.awaiting = false;
                self.welcome.working = false;
                if self.closing {
                    self.closing = false;
                    self.install = None;
                    self.restore();
                }
                self.error(s);
            }
            Event::Sample(id) => self.locate(id, false)?,
            Event::Updated { message, undo } => {
                self.toast = Some(Toast::new(message, false, undo, self.clock.now()));
            }
            Event::Detail(work) => {
                let id = work.view.id;
                self.agenda.on_detail(*work);
                if self.pending_answer == Some(id)
                    && self.agenda.selected == Some(id)
                    && self.nav.page == Page::Agenda
                {
                    if self
                        .agenda
                        .work
                        .as_ref()
                        .is_some_and(|w| w.view.editor.is_some())
                    {
                        self.pending_answer = None;
                        // A late detail event must not steal the focus request
                        // of a dialog or move the reader behind a modal.
                        if !self.modal() {
                            self.focus_next = Some((answer_field(id), false));
                            if self.agenda.narrow {
                                self.input.scroll(READER).bottom();
                            }
                        }
                    } else if self.agenda.work.as_ref().is_some_and(|w| !w.loading) {
                        self.pending_answer = None;
                        if !self.offline {
                            self.work(id, Assignment::Inline);
                        }
                    }
                }
            }
            Event::SubmitConfirm {
                id,
                revision,
                preview,
            } => {
                if self.agenda.selected == Some(id) {
                    self.show(Dialog::new(
                        "提交作业",
                        format!(
                            "「{}」\n\n{preview}",
                            self.agenda.selected_title()
                        ),
                        Intent::Submit(id, revision),
                        "确认提交",
                    ));
                }
            }
            Event::Focus(back) => self.tab(back),
            Event::Chat(t) => {
                self.settings.busy = t.busy;
                self.intake.receive(t);
            }
            Event::Dashboard(mut d) => {
                // Keep the CheckAll capability for the source header. The setup
                // list hides its duplicate without changing control indices.
                if !self.welcome.notification_edition && !d.notification_ready {
                    d.controls
                        .retain(|b| !matches!(b.action, Source::EnableNotifications));
                    d.notifications = "读取 QQ 和微信的系统通知需要 Windows 11 通知版。当前版本可以补收聊天历史，截止提醒照常发送。".into();
                }
                self.agenda.busy = d.checking;
                if !d.checking {
                    self.welcome.working = false;
                }
                self.sources.refresh(d);
                self.guide_state()?;
            }
            Event::SourceConfirm(c, receipt) => {
                self.show(Dialog::new(
                    "确认操作",
                    c.prompt,
                    Intent::Source(c.action, receipt),
                    &c.label,
                ));
            }
            Event::SourceEdit {
                prompt,
                value,
                field,
            } => {
                self.show(
                    Dialog::new("编辑来源", "", Intent::SourceText(field), "保存").edit(
                        VALUE,
                        Kind::Multi,
                        &prompt,
                        &value,
                        "",
                    ),
                );
            }
            Event::Navigate(dest) => self.navigate(dest)?,
            Event::Sync(v) => self.settings.sync = Some(v),
            Event::DeviceCode(code) => {
                if self.window.visible() {
                    self.show(Dialog::new("连接 GitHub",format!("在 GitHub 的设备授权页输入以下代码。\n\n{code}\n\n仅在 github.com 上使用此代码。"),Intent::Device,"打开授权页").copyable(code));
                } else {
                    self.send(Command::Sync(Sync::Cancel));
                }
            }
            Event::RecoveryKey(k) => {
                if self.window.visible() {
                    self.show(
                        Dialog::new(
                            "恢复密钥",
                            format!(
                                "请离线保管，勿发给他人。在其他设备首次同步时需要这串密钥。\n\n{k}"
                            ),
                            Intent::SyncKey,
                            "知道了",
                        )
                        .copyable(k),
                    );
                }
            }
            Event::LeaveBlocked(reason, message) => {
                if self.next.is_some_and(|n| n.reason() == reason) {
                    self.next = None;
                    self.install = None;
                    if !self.window.visible() {
                        self.restore();
                    }
                }
                self.error(message);
            }
            Event::Leave { reason, unsaved } => {
                if self.next.is_none_or(|n| n.reason() != reason) {
                    return Ok(());
                }
                if unsaved {
                    if !self.window.visible() {
                        self.restore();
                    }
                    let quit = reason == Leave::Quit;
                    let body = if quit {
                        easyddl_assignments::EXIT_PROMPT
                    } else {
                        easyddl_assignments::LEAVE_PROMPT
                    };
                    self.show(
                        Dialog::new(
                            "作答尚未暂存",
                            body,
                            Intent::Leave(reason),
                            if quit { "退出" } else { "离开" },
                        )
                        .caution(),
                    );
                } else if let Some(next) = self.next.take() {
                    self.resume(next)?;
                }
            }
            Event::Stopped => self.done = true,
            Event::Fatal(s) => {
                self.fatal = Some(s);
                self.install = None;
                self.done = true;
            }
        }
        Ok(())
    }

    fn navigate(&mut self, dest: Destination) -> Result {
        match dest {
            Destination::Agenda(ids) => {
                self.agenda.clear_filter();
                self.agenda.result = ids;
                self.agenda.filter();
                self.input.scroll(LIST).top();
                if let Some(id) = self.agenda.first() {
                    self.request(Next::Pick(Some(id), false))?;
                } else {
                    self.go(Page::Agenda)?;
                }
            }
            Destination::Item(id) => self.locate(id, false)?,
            Destination::Sources(name) => {
                self.sources.show(&name);
                self.request(Next::Route(Page::Health))?;
            }
            Destination::ModelUsage => self.pref(Pref::Usage)?,
            Destination::Address(calendar) => {
                let title = if calendar {
                    "添加日历"
                } else {
                    "添加网页"
                };
                self.show(
                    Dialog::new(title, "", Intent::Website(calendar), "添加").edit(
                        VALUE,
                        Kind::Line,
                        "订阅地址",
                        "",
                        "https://",
                    ),
                );
            }
            Destination::Chat(context, text) => {
                self.switch_chat(context, text);
                self.request(Next::Route(Page::Intake))?;
            }
            Destination::Notifications => {
                if !self.offline {
                    frame::notification_settings(self.window.hwnd())?;
                }
            }
            Destination::Theme => self.appearance()?,
        }
        Ok(())
    }

    pub(super) fn tick(&mut self) -> Result {
        let now = self.clock.now();
        if self.trim_after.is_some_and(|when| now >= when) {
            self.trim_after = None;
            if !self.window.visible() {
                self.canvas = None;
            }
        }
        if self.toast.as_ref().is_some_and(|t| now >= t.until) {
            self.toast = None;
            self.dirty = true;
        }
        let minute = wall().div_euclid(60000);
        if self.last_minute != minute && self.agenda.ready && self.window.visible() {
            self.last_minute = minute;
            self.agenda.load(self.agenda.book.clone(), wall());
            self.dirty = true;
        }
        if let Some((tx, rx)) = &self.testing {
            let result = match rx.try_recv() {
                Ok(v) => Some(v),
                Err(TryRecvError::Disconnected) => Some(Err("连接测试未完成。".to_owned())),
                Err(TryRecvError::Empty) => None,
            };
            if let Some(result) = result {
                if let Some(d) = self.dialog.as_mut().filter(|d| d.tx == *tx) {
                    d.status = result.map_or_else(|s| s, |_| "连接成功".into());
                    d.working = false;
                    self.dirty = true;
                }
                self.testing = None;
            }
        }
        if let Some(d) = self.dialog.as_mut() {
            if let Some(f) = &d.feedback {
                let screen = f.screen();
                if screen.status != d.status {
                    d.status = screen.status;
                    self.dirty = true;
                }
            }
        }
        if self.offline || !self.startup_complete || self.closing {
            return Ok(());
        }
        let screen = self.updates.screen();
        if screen != self.settings.version {
            self.settings.version = screen;
            self.dirty = true;
        }
        if self
            .settings
            .notice
            .as_ref()
            .is_some_and(|(_, until)| now >= *until)
        {
            self.settings.notice = None;
            self.dirty = true;
        }
        if self.window.visible() && !self.modal() && self.settings.notice.is_none() {
            if let Some(release) = self.updates.take_notice() {
                self.settings.notice = Some((release.version, now + 8500));
                self.dirty = true;
            }
        }
        if self.next.is_none() && self.dialog.is_none() && self.install.is_none() {
            if let Some(action) = self.updates.take_install() {
                self.install = Some(action);
                self.request(Next::Quit)?;
            }
        }
        Ok(())
    }
}
