use super::*;

impl App {
    pub(super) fn request(&mut self, next: Next) -> Result {
        if self.closing {
            return Ok(());
        }
        if let Some(waiting) = self.next.as_mut() {
            // The in-flight leave check is for the current item, not its
            // destination. Keep one check/prompt, but honor the newest pick.
            if self.dialog.is_none() {
                waiting.replace_waiting_pick(next);
            }
            return Ok(());
        }
        if matches!(next, Next::Quit | Next::Hide)
            || (self.nav.page == Page::Agenda
                && self.agenda.selected.is_some()
                && !matches!(next, Next::Route(Page::Agenda))
                && !matches!(next,Next::Pick(id,_) if self.agenda.selected==id))
        {
            self.next = Some(next);
            self.send(Command::CheckLeave(next.reason()));
            Ok(())
        } else {
            self.resume(next)
        }
    }

    pub(super) fn resume(&mut self, next: Next) -> Result {
        self.dirty = true;
        match next {
            Next::Hide => {
                if !self.can_hide() {
                    return self.request(Next::Quit);
                }
                self.window.hide();
                self.release_surface();
            }
            Next::Quit => {
                self.closing = true;
                self.updates.close();
                self.send(Command::Close);
            }
            Next::Route(p) => self.go(p)?,
            Next::List => {
                self.detail_arrival.clear();
                self.agenda.showing_list = true;
                self.agenda.reveal = true;
                self.input.reset_focus();
            }
            Next::Pick(id, answer) => {
                self.go(Page::Agenda)?;
                let id = id.filter(|id| self.agenda.book.item(*id).is_some());
                if let Some(id) = id {
                    let opening = self.agenda.selected != Some(id) || self.agenda.showing_list;
                    self.choose(Some(id), true, answer);
                    if opening && self.motion && self.theme.style.motion {
                        self.detail_arrival.start(id, self.clock.now());
                    }
                }
            }
            Next::Summary => {
                if let Some(id) = self.agenda.selected {
                    self.work(id, Assignment::Summary);
                }
            }
            Next::Context(id) => {
                self.switch_chat(Context::Item(id), String::new());
                self.go(Page::Intake)?;
            }
            Next::Inbox(Act::Demo(action)) => {
                self.settings.section = None;
                self.go(Page::Agenda)?;
                self.send(Command::Sample(action.command()));
            }
            Next::Inbox(Act::Item(id, action)) => self.edit(id, action)?,
            Next::Inbox(_) => {}
            Next::Replay => {
                self.settings.section = None;
                self.go(Page::Agenda)?;
                self.welcome.entered = false;
                self.welcome.working = false;
                self.welcome.state.replay();
                self.guide_state()?;
            }
        }
        Ok(())
    }

    pub(super) fn go(&mut self, page: Page) -> Result {
        if self.nav.page != page {
            self.detail_arrival.clear();
            if self.nav.page == Page::Intake && self.intake.edited {
                self.chat(Chat::Draft(self.intake.text.clone()));
            }
            self.nav.set(page, self.clock.now());
        }
        self.settings.section = None;
        self.menu = None;
        self.input.reset_focus();
        self.window.focus();
        self.dirty = true;
        self.guide_state()
    }

    pub(super) fn choose(&mut self, id: Option<i64>, remember: bool, answer: bool) {
        if self.agenda.selected != id {
            self.input.scroll(READER).top();
            self.input.scroll(ANSWER_PANE).top();
        }
        if remember && id.is_some_and(|id| !self.agenda.ids.contains(&id)) {
            self.agenda.clear_filter();
            if let Some(key) = id.filter(|id| !self.agenda.ids.contains(id)) {
                self.agenda.result = vec![key];
                self.agenda.filter();
            }
        }
        self.pending_answer = id.filter(|_| answer);
        self.agenda.select(id);
        if let Some(key) = id.filter(|_| remember) {
            self.agenda.axis.reveal(key, self.clock.now());
        }
        self.send(Command::Begin(Pick { id, remember }));
        self.dirty = true;
    }
    pub(super) fn locate(&mut self, id: i64, answer: bool) -> Result {
        if self.agenda.book.item(id).is_none() {
            return Err("这条事项已更新，请刷新后再试。".into());
        }
        self.request(Next::Pick(Some(id), answer))
    }
    pub(super) fn anchor(&self, action: Act) -> Rect {
        self.layout
            .targets
            .iter()
            .find(|t| t.action == action)
            .map_or_else(
                || {
                    let (w, h) = self.window.frame().logical();
                    rect(w * 0.5, h * 0.5, 1., 1.)
                },
                |t| t.rect,
            )
    }

    pub(super) fn act(&mut self, a: Act) -> Result {
        if self.closing {
            return Ok(());
        }
        self.dirty = true;
        if self.menu.is_some() && !matches!(a, Act::Dismiss) {
            self.menu = None;
            self.input.reset_focus();
        }
        match a {
            Act::Page(p) => self.request(Next::Route(p))?,
            Act::Settings(s) => self.open_settings(s)?,
            Act::Pref(op) => self.pref(op)?,
            Act::Guide(op) => self.guide(op)?,
            Act::Demo(Demo::Clear) => {
                self.show(
                    Dialog::new(
                        "清除示例",
                        "只删除内置示例及其更新记录，保留你汇入的事项。",
                        Intent::Direct(a),
                        "清除示例",
                    )
                    .caution(),
                );
            }
            Act::Demo(_) => self.request(Next::Inbox(a))?,
            Act::Compose(c) => self.compose(c)?,
            Act::Search => {
                self.agenda.search.get_or_insert_with(String::new);
                self.focus_next = Some((SEARCH, true));
            }
            Act::ClearSearch | Act::ResetFilter => {
                self.agenda.clear_filter();
                self.input.scroll(LIST).top();
                self.input.reset_focus();
                self.window.focus();
            }
            Act::CheckAll => {
                if !self.agenda.busy {
                    self.source(Source::CheckAll);
                }
            }
            Act::Sources => {
                self.sources.show("");
                self.request(Next::Route(Page::Health))?;
            }
            Act::LinkCampus => self.source(Source::LoginUcas),
            Act::SwitchList => self.request(Next::List)?,
            Act::AcceptCard => {
                self.card.set_enabled(true)?;
                self.card_state()?;
            }
            Act::HideCard => {
                self.card.decline_recommendation()?;
                self.agenda.recommend = false;
            }
            Act::Pick(id) | Act::Locate(id) => self.locate(id, false)?,
            Act::Day(day, archive) => {
                let next = Some((day, archive));
                if self.agenda.day == next {
                    self.agenda.day = None;
                } else {
                    self.agenda.day = next;
                }
                self.agenda.filter();
                self.input.scroll(LIST).top();
                self.agenda.showing_list = true;
                if let Some(id) = self.agenda.first().filter(|_| {
                    !self.agenda.narrow
                        && !self
                            .agenda
                            .selected
                            .is_some_and(|id| self.agenda.ids.contains(&id))
                }) {
                    self.locate(id, false)?;
                }
            }
            Act::Item(id, EditKind::Ask) => self.request(Next::Context(id))?,
            Act::Item(_, EditKind::Done(_) | EditKind::Delete) => self.request(Next::Inbox(a))?,
            Act::Item(id, kind) => self.edit(id, kind)?,
            Act::More(id) => self.item_menu(id, self.anchor(a))?,
            Act::ToggleEvidence(id) => {
                if self.agenda.selected == Some(id) {
                    self.agenda.original = !self.agenda.original;
                }
            }
            Act::CopyText(id, index) => {
                let text = self
                    .agenda
                    .book
                    .item(id)
                    .and_then(|i| i.evidence.get(index))
                    .ok_or("来源已更新。")?
                    .body
                    .clone();
                self.copy(&text)?;
            }
            Act::Combine(id, other) => self.combine(id, other)?,
            Act::Work(id, op) => self.work_action(id, op)?,
            Act::UpdateList => {
                self.sources.history = true;
                self.sources.managing = false;
                self.input.scroll(HISTORY).top();
            }
            Act::MarkUpdates(sequence) => self.send(Command::ReadUpdates(sequence)),
            Act::Source(key) => {
                self.sources.active = key;
                self.sources.detail_open = true;
                self.sources.managing = false;
                self.input.scroll(CONNECTION).top();
            }
            Act::SourceAction(key, index, tag) => {
                let action = self
                    .sources
                    .control(key, index, tag)
                    .ok_or("来源状态已更新，请重试。")?;
                self.source(action);
            }
            Act::Manage => {
                self.sources.managing = true;
                self.sources.history = false;
                self.input.scroll(CONNECTION).top();
            }
            Act::Dismiss => self.dismiss()?,
            Act::SubmitDialog => self.submit_dialog()?,
            Act::CopyDialog => {
                if let Some(text) = self.dialog.as_ref().and_then(|d| d.copy.clone()) {
                    self.copy(&text)?;
                }
            }
            Act::Choice(i) => self.choice(i)?,
            Act::DismissToast => self.toast = None,
            Act::Undo => {
                if let Some(edit) = self.toast.take().and_then(|t| t.undo) {
                    self.send(Command::Edit(edit));
                }
            }
            Act::RetryRecovery => {
                self.dismiss()?;
                self.send(Command::RetryRecovery);
            }
            Act::RestoreRecovery => {
                self.dismiss()?;
                self.show(
                    Dialog::new(
                        "恢复可读事项",
                        "保留当前能读取的事项，跳过损坏的记录。原文件已单独备份，恢复后请重启 EasyDDL。",
                        Intent::RestoreInbox,
                        "恢复",
                    )
                    .caution(),
                );
            }
        }
        Ok(())
    }

    fn work_action(&mut self, id: i64, action: WorkAct) -> Result {
        if Some(id) != self.agenda.selected || self.agenda.read_only {
            return Err("请先选择可编辑的作业。".into());
        }
        let view = &self.agenda.work.as_ref().ok_or("正在读取这份作业。")?.view;
        use WorkAct::*;
        let op = match action {
            Attach => {
                if self.offline {
                    return Err("离线验证已禁用文件选择。".into());
                }
                let files = frame::ask_files(self.window.hwnd(), false)?;
                if files.is_empty() {
                    return Ok(());
                }
                Assignment::Add(files)
            }
            Save => Assignment::Save,
            Submit => Assignment::SubmitRequested,
            Platform => Assignment::Platform,
            Inline => Assignment::Inline,
            Summary => return self.request(Next::Summary),
            File(i) => Assignment::PreviewFile(i),
            Image(i) => Assignment::PreviewImage(i),
            Download(i) => {
                let file = view
                    .files
                    .get(i)
                    .filter(|f| f.downloadable)
                    .ok_or("没有可用的下载链接。")?;
                if self.offline {
                    return Err("离线验证已禁用文件下载。".into());
                }
                let Some(path) =
                    easyddl_mediabridge::save_as(self.window.hwnd(), &file.suggested_name)?
                else {
                    return Ok(());
                };
                Assignment::Download(i, path)
            }
            Remove(i) => Assignment::Remove(i),
            Refresh => Assignment::Refresh,
            Review => Assignment::Review,
            Archive => Assignment::ShowArchive,
            CopyPath(archive, index) => {
                let file = view
                    .archive
                    .as_ref()
                    .and_then(|a| a.answers.get(archive))
                    .and_then(|a| a.files.get(index))
                    .ok_or("这份附件已更新。")?
                    .path
                    .clone();
                return self.copy(&file);
            }
            RetryDraft => Assignment::RetryDraft,
            RetryImage(i) => Assignment::RetryImage(i),
        };
        self.work(id, op);
        Ok(())
    }

    pub(super) fn copy(&mut self, text: &str) -> Result {
        if self.offline {
            return Err("离线验证不访问系统剪贴板。".into());
        }
        frame::copy(self.window.hwnd(), text)?;
        self.notify("已复制");
        Ok(())
    }
}
