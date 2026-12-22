use super::*;
use easyddl_actions::{self as actions, ItemRef};
use easyddl_card::CardEvent;
use easyddl_reminders as reminders;

impl App {
    pub(super) fn restore(&mut self) {
        self.window.heartbeat(240);
        shell::restore_window(self.window.hwnd());
        self.dirty = true;
        self.window.invalidate();
        #[cfg(feature = "isolated-qa")]
        self.qa.raised();
        if !self.offline {
            self.updates.reopen();
        }
        self.send(Command::Wake);
    }
    pub(super) fn tray_event(&mut self, event: shell::Event) -> Result {
        use shell::Event as E;
        match event {
            E::Activate => self.restore(),
            E::CardSettings => {
                self.restore();
                // Don't dismiss a pending edit, leave confirmation or first-run gate.
                if !self.guarded() && self.dialog.is_none() && self.menu.is_none() {
                    self.open_settings(Section::General)?;
                    self.settings.reading_options = false;
                    self.input.scroll(PREFERENCES).top();
                }
            }
            E::Exit => self.request(Next::Quit)?,
            E::Tick => {
                self.send(Command::Wake);
                self.tick()?;
            }
            E::DisplayChanged => {
                self.update_card()?;
                self.dirty = true;
            }
            E::TrayChanged(false) => self.restore(),
            E::TrayChanged(true) => {}
            E::CloseCard => {
                self.card.set_enabled(false)?;
                self.card_state()?;
            }
            E::MoveCard { x, y } => self.card.resume_position(x, y)?,
            E::Open { id, evidence_key } => self.visit(
                ItemRef {
                    id,
                    key: evidence_key,
                },
                false,
            )?,
            E::Answer { id, evidence_key } => self.visit(
                ItemRef {
                    id,
                    key: evidence_key,
                },
                true,
            )?,
        }
        Ok(())
    }
    pub(super) fn card_event(&mut self, event: CardEvent) -> Result {
        match event {
            CardEvent::OpenAgenda => {
                self.restore();
                if !self.guarded() && self.dialog.is_none() {
                    self.request(Next::Route(Page::Agenda))?;
                }
            }
            CardEvent::Summary(row) => self.visit(row.reference(), false)?,
            CardEvent::Submission(row) => self.visit(row.reference(), true)?,
            CardEvent::Changed => self.card_state()?,
        }
        Ok(())
    }
    fn visit(&mut self, target: ItemRef, answer: bool) -> Result {
        self.restore();
        if self.dialog.is_some() || self.guarded() {
            return Ok(());
        }
        let item = actions::remembered_item(&self.agenda.book, &target)
            .filter(|i| !i.sample)
            .ok_or("这条事项已经更新，请在列表中重新选择。")?;
        let (id, submission) = (item.id, answer && reminders::can_submit(item));
        self.request(Next::Pick(Some(id), submission))
    }
    pub(super) fn update_card(&mut self) -> Result {
        self.tray.publish(
            &self
                .card_rows
                .iter()
                .take(3)
                .map(|r| shell::TrayRow {
                    id: r.id,
                    evidence_key: r.evidence_key.clone(),
                    label: format!("{}   {}", r.deadline_label, r.title),
                })
                .collect::<Vec<_>>(),
        );
        self.card
            .update(&self.card_rows, &self.countdown, (&self.theme).into())?;
        self.card_state()
    }
    pub(super) fn card_state(&mut self) -> Result {
        self.settings.card = self.card.enabled();
        self.settings.pinned = self.card.pin();
        self.settings.card_message = self.card.message();
        self.dirty = true;
        if self.card.enabled() {
            self.agenda.recommend = false;
        }
        self.guide_state()
    }
    pub(super) fn guide_state(&mut self) -> Result {
        if !self.agenda.ready || self.agenda.read_only {
            return Ok(());
        }
        let available = self.window.visible()
            && self.nav.page == Page::Agenda
            && self.dialog.is_none()
            && self.settings.section.is_none();
        let ready = self
            .sources
            .view
            .as_ref()
            .is_some_and(|v| v.notification_ready);
        self.welcome.update(
            &self.agenda.book,
            self.card.enabled(),
            ready,
            available,
            self.clock.now(),
        )?;
        if !self.agenda.recommend
            && !self.card.enabled()
            && self
                .card
                .claim_recommendation(self.welcome.state.active(), available)?
        {
            self.agenda.recommend = true;
        }
        Ok(())
    }
    pub(super) fn guide(&mut self, act: Guide) -> Result {
        if !self.guarded() {
            return Ok(());
        }
        let step = self.welcome.state.step();
        match act {
            Guide::Connect => {
                if !self.welcome.working {
                    self.welcome.working = true;
                    self.source(Source::LoginUcas);
                }
            }
            Guide::DesktopCard => {
                self.card.set_enabled(true)?;
                self.card_state()?;
            }
            Guide::Reminder => {
                self.source(Source::EnableNotifications);
            }
            Guide::OpenSources => {
                self.go(Page::Health)?;
            }
            Guide::Next => {
                if step == Step::Done {
                    self.welcome.state.finish()?;
                } else if self.welcome.state.can_continue(self.welcome.facts) {
                    self.welcome.state.advance(self.welcome.facts)?;
                } else {
                    self.welcome.state.skip_step()?;
                }
                self.welcome.started = self.clock.now();
            }
            Guide::Previous => {
                self.welcome.state.back(self.welcome.facts)?;
                if !self.welcome.notification_edition && self.welcome.state.step() == Step::Reminder
                {
                    self.welcome.state.back(self.welcome.facts)?;
                }
                self.welcome.started = self.clock.now();
            }
            Guide::Skip => self.welcome.state.finish()?,
            Guide::TryDemo => {
                self.welcome.state.finish()?;
                self.send(Command::Sample(engine::Sample::Load));
            }
        }
        self.input.reset_focus();
        self.guide_state()
    }
    pub(super) fn appearance(&mut self) -> Result {
        let dark = !self.offline && os::system_uses_dark_apps();
        self.theme = Theme::try_read(&self.dir, dark)?;
        self.motion = self.offline || os::animations_enabled();
        if !self.motion {
            self.detail_arrival.clear();
        }
        let p = self.theme.palette;
        os::style_caption(self.window.hwnd(), p.dark(), p.paper, p.ink);
        self.chat(Chat::Theme(dark));
        self.update_card()?;
        self.dirty = true;
        Ok(())
    }
}
