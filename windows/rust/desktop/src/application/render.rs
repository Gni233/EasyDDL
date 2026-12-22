use super::*;

impl App {
    pub(super) fn paint(&mut self) {
        if !self.dirty || !self.window.visible() || self.done {
            return;
        }
        self.dirty = false;
        if let Err(error) = self.render() {
            self.errors += 1;
            self.canvas = None;
            if self.errors >= 3 {
                self.fatal = Some(error);
                self.send(Command::Close);
            } else {
                self.dirty = true;
                self.window.invalidate();
            }
        } else {
            self.errors = 0;
        }
    }
    fn render(&mut self) -> Result {
        self.trim_after = None;
        self.window.heartbeat(240);
        let frame = self.window.frame();
        #[cfg(all(test, not(feature = "isolated-qa")))]
        let frame = super::walkthrough::scale(frame);
        let (width, height) = frame.logical();
        if width < 48. || height < 64. {
            return Ok(());
        }
        let mut canvas = match self.canvas.take() {
            Some(c) => c,
            None => Canvas::new(self.window.hwnd(), frame.scale)?,
        };
        canvas.resize(frame.width, frame.height, frame.scale)?;
        canvas.begin(self.theme.palette.paper);
        let now = self.clock.now();
        let root = rect(0., 0., width, height);
        let guarded = self.guarded();
        let modal = self.modal();
        self.input.animate(now);
        let mut s = Ui::new(
            &canvas,
            &self.theme,
            root,
            &mut self.input,
            now,
            self.motion,
        );
        s.native = Some((&self.edits, frame.scale));
        let dx = self.nav.shift(&mut s);
        let bounds = root.shift(dx, 0.);
        // Keep text at the same physical pixel offsets even while the shell
        // slides, and paint the dock once above all document surfaces.
        if guarded || self.nav.page == Page::Agenda {
            if guarded {
                self.agenda.backdrop(&mut s, bounds);
            } else {
                self.agenda.frame(&mut s, bounds);
                // Paint only: don't move native edits, focus, accessibility
                // nodes or hit targets. The dock and modals remain above it.
                if !modal {
                    if let Some(reader) = s.map.area(READER).map(|area| area.rect) {
                        if let Some(alpha) =
                            self.detail_arrival
                                .opacity(self.agenda.selected, now, s.motion)
                        {
                            if reader.w >= 48. && reader.h >= 56. {
                                s.c.fade(
                                    rect(reader.x + 5., reader.y + 12., 2., 30.),
                                    1.,
                                    s.p.accent,
                                    alpha,
                                );
                                s.map.animate = true;
                            }
                        }
                    }
                }
            }
        } else {
            match self.nav.page {
                Page::Intake => self.intake.draw(&mut s, bounds, &self.agenda.book),
                Page::Health => self.sources.draw(&mut s, bounds, &self.agenda.book),
                _ => {}
            }
        }
        self.dock
            .draw(&mut s, self.nav.page, self.sources.updates.len());
        if guarded {
            self.welcome.draw(&mut s);
        }
        if self.settings.section.is_some() {
            self.settings.draw(&mut s, self.motion);
        }
        if !modal {
            self.settings.notice(&mut s);
        }
        if let Some(sheet) = &self.dialog {
            sheet.draw(&mut s);
        }
        if let Some(menu) = &self.menu {
            menu.draw(&mut s);
        }
        if let Some(t) = &self.toast {
            if self.menu.is_none() {
                let y = if self.settings.notice.is_some() && !modal {
                    142.
                } else {
                    16.
                };
                t.draw(&mut s, y);
            }
        }
        let mut layout = s.finish();
        if let Some(pt) = self.input.pointer.filter(|_| self.input.drag.is_none()) {
            layout.animate |= self.input.update_hover(&layout, pt, now);
        }
        if self.input.focus.is_some_and(|f| !layout.tab.contains(&f)) {
            self.input.focus = None;
        }
        self.window.animate(layout.animate);
        let sync = self.edits.sync(frame.scale, &layout.edits);
        if let Err(error) = sync {
            self.error(error);
        }
        if let Some((id, all)) = self.focus_next.take() {
            if self.edits.focus(id, all) {
                self.input.focus = Some(Focus::Field(id));
                if self.paste_selected && id == COMPOSER {
                    self.edits
                        .select_prefix(id, easyddl_conversation::PASTE_PLACEHOLDER);
                }
            }
            self.paste_selected = false;
        }
        self.access.sync_with_fields(
            frame.scale,
            &layout.elements,
            self.input.focus_id(),
            layout.tab.iter().map(|f| match f {
                Focus::Field(id) => (*id, self.edits.hwnd(*id)),
                Focus::Control(id) => (*id, 0),
            }),
        );
        self.child(layout.child, frame.scale);
        #[cfg(all(test, not(feature = "isolated-qa")))]
        super::walkthrough::record(&canvas, &self.window, &self.edits, &layout);
        canvas.end()?;
        self.canvas = Some(canvas);
        self.layout = layout;
        if self.window.focused() {
            self.cursor();
        }
        #[cfg(feature = "isolated-qa")]
        if self.startup_complete {
            self.qa.presented();
        }
        Ok(())
    }
    fn child(&mut self, position: Option<Rect>, scale: f32) {
        let changed = self.embedded != position;
        let visibility = self.embedded.is_some() != position.is_some();
        self.embedded = position;
        self.window.position_child(position.map(bounds), scale);
        if let Some(id) = self.agenda.selected.filter(|_| self.agenda.inline()) {
            if visibility {
                self.work(id, Assignment::Show(position.is_some()));
            }
            if changed && position.is_some() {
                self.work(id, Assignment::Resize);
            }
        }
    }
    pub(super) fn release_surface(&mut self) {
        self.detail_arrival.clear();
        self.child(None, self.window.frame().scale);
        self.window.animate(false);
        self.window.heartbeat(1700);
        self.input.reset_focus();
        self.input.leave();
        self.input.cancel_press();
        self.dock.reset();
        self.layout = Layout::default();
        self.access.sync(1., &[], None);
        let _ = self.edits.sync(1., &[]);
        // Keep the Direct2D device across fast minimize/restore pairs. No
        // presentation while hidden. The slow heartbeat drops GPU and font
        // resources if the user moves on to another app.
        self.trim_after = Some(self.clock.now() + 12_000);
        self.settings.notice = None;
        self.menu = None;
        self.toast = None;
    }
}
