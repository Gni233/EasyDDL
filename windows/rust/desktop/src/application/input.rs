use super::*;
use easyddl_axis::Hit;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;

impl App {
    pub(super) fn cursor(&self) {
        let interactive = self
            .input
            .pointer
            .and_then(|p| self.layout.at(p))
            .is_some_and(|t| t.enabled);
        if self.agenda.dragging || self.input.drag.is_some() {
            Cursor::Drag
        } else if interactive {
            Cursor::Hand
        } else {
            Cursor::Arrow
        }
        .set();
    }

    fn focus(&mut self, target: Focus) {
        self.input.focus = Some(target);
        self.input.keyboard = true;
        self.input.release();
        match target {
            Focus::Control(_) => self.window.focus(),
            Focus::Field(id) => {
                self.edits.focus(id, false);
            }
        }
        self.dirty = true;
    }
    pub(super) fn tab(&mut self, back: bool) {
        if let Some(f) = self.layout.move_focus(self.input.focus, back) {
            self.focus(f);
        }
    }
    pub(super) fn accessible(&mut self, event: easyddl_access::Event) -> Result {
        use easyddl_access::Event::*;
        match event {
            Focus(id) if self.layout.action(id).is_some() => {
                self.focus(crate::view::Focus::Control(id))
            }
            Invoke(id) => {
                if let Some(a) = self.layout.action(id).copied() {
                    self.act(a)?;
                }
            }
            _ => {}
        }
        Ok(())
    }
    pub(super) fn edited(&mut self, event: easyddl_edits::Event) -> Result {
        use easyddl_edits::Event as E;
        self.dirty = true;
        match event {
            E::Focus(id) => {
                self.input.focus = Some(Focus::Field(id));
            }
            E::Blur(id) => {
                if self.input.focus == Some(Focus::Field(id)) {
                    self.input.focus = None;
                }
            }
            E::Tab(id, back) => {
                self.input.focus = Some(Focus::Field(id));
                self.tab(back);
            }
            E::Escape(_) => self.escape()?,
            E::Enter(id) => {
                if let Some(d) = &self.dialog {
                    if d.inputs.iter().any(|f| f.id == id) && !d.disabled() && !d.warning {
                        self.submit_dialog()?;
                    }
                } else if !self.modal() {
                    if id == COMPOSER && self.nav.page == Page::Intake {
                        self.compose(Compose::Send)?;
                    }
                    if id == SEARCH && self.nav.page == Page::Agenda {
                        if let Some(id) = self.agenda.first() {
                            self.window.focus();
                            self.act(Act::Pick(id))?;
                        }
                    }
                }
            }
            E::Changed(id, text) => {
                if let Some(d) = &mut self.dialog {
                    if let Some(slot) = d.values.get_mut(&id) {
                        if *slot != text {
                            *slot = text;
                            d.status.clear();
                        }
                    }
                } else if id == SEARCH && self.agenda.search.is_some() {
                    self.agenda.search = Some(text);
                    self.agenda.filter();
                    self.input.scroll(LIST).top();
                    self.agenda.showing_list = true;
                } else if id == COMPOSER {
                    self.intake.update_text(text);
                } else if let Some(key) = self.agenda.selected.filter(|k| answer_field(*k) == id) {
                    self.agenda.sequence += 1;
                    self.agenda.answer = text.clone();
                    self.work(
                        key,
                        Assignment::SetText {
                            sequence: self.agenda.sequence,
                            text,
                        },
                    );
                }
            }
            E::Drop(id, files) => {
                if let Some(key) = self.agenda.selected.filter(|k| answer_field(*k) == id) {
                    self.work(key, Assignment::Add(files));
                }
            }
        }
        Ok(())
    }

    fn escape(&mut self) -> Result {
        if self.dialog.is_some() || self.menu.is_some() || self.settings.section.is_some() {
            self.dismiss()?;
        } else if self.guarded() {
            self.guide(Guide::Skip)?;
        } else if self.nav.page == Page::Agenda {
            if self.agenda.search.is_some() || self.agenda.filtered() {
                self.act(Act::ResetFilter)?;
            } else if self.agenda.inline() {
                self.request(Next::Summary)?;
            } else if self.agenda.narrow && !self.agenda.showing_list {
                self.act(Act::SwitchList)?;
            } else {
                self.input.reset_focus();
                self.window.focus();
            }
        } else if self.nav.page == Page::Health
            && (self.sources.detail_open || self.sources.managing || self.sources.history)
        {
            self.sources.show("");
        } else {
            self.input.reset_focus();
            self.window.focus();
        }
        self.dirty = true;
        Ok(())
    }

    fn key(&mut self, key: u16, ctrl: bool, shift: bool, repeat: bool) -> Result {
        if key == VK_TAB {
            self.tab(shift);
            return Ok(());
        }
        if key == VK_ESCAPE && !repeat {
            return self.escape();
        }
        if key == VK_RETURN || key == VK_SPACE {
            if let Some(a) = self
                .input
                .focus_id()
                .and_then(|id| self.layout.action(id))
                .copied()
                .filter(|_| !repeat)
            {
                self.act(a)?;
            }
            return Ok(());
        }
        if self.menu.is_some() && matches!(key, VK_UP | VK_DOWN) {
            self.tab(key == VK_UP);
            return Ok(());
        }
        if matches!(key, VK_PRIOR | VK_NEXT | VK_HOME | VK_END) {
            let zone = if self.dialog.is_some() {
                POPUP
            } else if self.menu.is_some() {
                MORE
            } else if self.settings.section.is_some() {
                PREFERENCES
            } else {
                match self.nav.page {
                    Page::Agenda if self.agenda.showing_list && self.agenda.narrow => LIST,
                    Page::Agenda => READER,
                    Page::Health if self.sources.history => HISTORY,
                    Page::Health if self.sources.managing
                        || self.sources.narrow && self.sources.detail_open =>
                    {
                        CONNECTION
                    }
                    Page::Health => SOURCES,
                    Page::Intake => THREAD,
                }
            };
            if let Some(area) = self.layout.area(zone) {
                let amount = match key {
                    VK_PRIOR => -area.rect.h * 0.83,
                    VK_NEXT => area.rect.h * 0.83,
                    VK_HOME => -area.max(),
                    _ => area.max(),
                };
                self.dirty |=
                    self.input
                        .scroll_by(&self.layout, zone, amount, self.clock.now(), self.motion);
            }
            return Ok(());
        }
        if self.modal() {
            return Ok(());
        }
        if ctrl {
            match key {
                VK_F if self.nav.page == Page::Agenda => self.act(Act::Search)?,
                VK_1..=VK_3 => self.act(Act::Page(Page::ALL[(key - VK_1) as usize]))?,
                VK_OEM_COMMA => self.act(Act::Settings(Section::General))?,
                _ => {}
            }
        } else if self.nav.page == Page::Agenda {
            if matches!(key, VK_UP | VK_DOWN) {
                let selected = self
                    .next
                    .and_then(Next::picked_item)
                    .or(self.agenda.selected);
                if let Some(id) = self.agenda.neighbor(selected, key == VK_UP) {
                    self.act(Act::Pick(id))?;
                }
            } else if matches!(key, VK_LEFT | VK_RIGHT) {
                self.agenda.axis.wheel(
                    if key == VK_LEFT { -1. } else { 1. },
                    false,
                    self.clock.now(),
                );
                self.dirty = true;
            }
        }
        Ok(())
    }

    fn axis_local(&self, p: Point) -> Option<(f32, f32)> {
        self.layout
            .area(AXIS)
            .map(|a| (p.x - a.rect.x, p.y - a.rect.y))
    }
    fn cancel_drag(&mut self) {
        self.input.cancel_press();
        self.agenda.axis.cancel_drag();
        self.agenda.dragging = false;
    }
    pub(super) fn input_event(&mut self, e: frame::Event) -> Result {
        use frame::Event as E;
        let now = self.clock.now();
        match e {
            E::Tick => self.tick()?,
            E::Wake => {}
            E::Redraw | E::Frame | E::Resize => {
                self.dirty = true;
            }
            E::Move(p) => {
                if self.agenda.dragging {
                    if let Some((x, y)) = self.axis_local(p) {
                        self.agenda.axis.drag(x, y, now);
                    }
                }
                let changed = self.input.update_hover(&self.layout, p, now);
                self.dirty |= changed
                    || self.agenda.dragging
                    || self.input.drag.is_some()
                    || self
                        .layout
                        .areas
                        .iter()
                        .any(|a| p.x > a.rect.right() - 18. && p.x < a.rect.right());
                self.cursor();
            }
            E::Leave => {
                self.input.leave();
                self.dirty = true;
            }
            E::Wheel {
                at,
                ticks,
                horizontal,
            } => {
                self.input.keyboard = false;
                if let Some(zone) = self.input.wheel_zone(&self.layout, at) {
                    if zone == AXIS {
                        if let Some((x, y)) = self.axis_local(at) {
                            self.agenda.axis.wheel_at(
                                x,
                                y,
                                ticks,
                                horizontal || ticks.fract().abs() > 0.001,
                                now,
                            );
                            self.dirty = true;
                        }
                    } else {
                        if zone == THREAD {
                            self.intake.follow = false;
                        }
                        self.dirty |=
                            self.input
                                .scroll_by(&self.layout, zone, ticks * 61., now, self.motion);
                    }
                }
            }
            E::Down(p) => {
                self.dirty = true;
                if self.menu.is_some() && self.layout.zone(p) != Some(MORE) {
                    return self.dismiss();
                }
                self.input.press(&self.layout, p, now);
                if self.layout.zone(p) == Some(AXIS)
                    && self.layout.at(p).is_none_or(|t| t.zone == AXIS)
                {
                    if let Some((x, y)) = self.axis_local(p) {
                        self.agenda.dragging = self.agenda.axis.press(x, y, now);
                    }
                }
                if self.input.drag.is_none() && self.layout.at(p).is_none() {
                    for e in &self.layout.edits {
                        let (x, y, w, h) = e.clip;
                        if inside(rect(x - 6., y - 6., w + 12., h + 12.), p) && !e.disabled {
                            self.focus_next = Some((e.id, false));
                            break;
                        }
                    }
                }
            }
            E::Up(p) => {
                self.dirty = true;
                let act = self.input.up(&self.layout, p);
                if self.agenda.dragging {
                    self.agenda.dragging = false;
                    if let Some((x, y)) = self.axis_local(p) {
                        let selection = match self.agenda.axis.release(x, y, now) {
                            Some(Hit::Item(id)) => Some(Act::Pick(id)),
                            Some(Hit::Day(day)) => Some(Act::Day(day, false)),
                            Some(Hit::Completed(day)) => Some(Act::Day(day, true)),
                            None => None,
                        };
                        if let Some(selection) = selection {
                            self.act(selection)?;
                        }
                    } else {
                        self.agenda.axis.cancel_drag();
                    }
                } else if let Some(a) = act {
                    self.act(a)?;
                }
            }
            E::Right(p) => {
                if !self.modal() {
                    if let Some(Act::Pick(id)) = self.layout.at(p).map(|t| t.action) {
                        self.item_menu(id, rect(p.x, p.y, 1., 1.))?;
                    }
                }
            }
            E::CaptureLost => {
                self.cancel_drag();
                self.dirty = true;
            }
            E::Focus(on) => {
                self.focus_window = on;
                self.dirty = true;
                if !on {
                    #[cfg(feature = "isolated-qa")]
                    self.qa.blurred();
                    self.cancel_drag();
                    self.menu = None;
                } else {
                    self.guide_state()?;
                }
            }
            E::Theme => self.appearance()?,
            E::Key {
                key,
                ctrl,
                shift,
                repeat,
            } => self.key(key, ctrl, shift, repeat)?,
            E::Minimized => self.release_surface(),
            E::Close => {
                #[cfg(feature = "isolated-qa")]
                if self.qa.exit_requested() {
                    return self.request(Next::Quit);
                }
                if self.dialog.is_some() || self.menu.is_some() {
                    self.dismiss()?;
                } else if self.can_hide() {
                    self.request(Next::Hide)?;
                } else {
                    self.request(Next::Quit)?;
                }
            }
            E::Quit => {
                self.closing = true;
                self.send(Command::Close);
            }
        }
        Ok(())
    }
}
