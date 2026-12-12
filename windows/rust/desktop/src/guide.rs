//! The cut-out is part of the live scene, never an always-on-top window.
//! Buttons remain real keyboard and screen reader targets throughout.
use crate::view::*;
use easyddl_appearance::{spotlight as spot, Evidence, Onboarding, Step, Summary};
use easyddl_domain::Inbox;
use std::path::Path;

pub(crate) struct Welcome {
    pub(crate) state: Onboarding,
    pub(crate) entered: bool,
    pub(crate) started: i64,
    pub(crate) working: bool,
    pub(crate) notification_edition: bool,
    pub(crate) facts: Evidence,
    pub(crate) summary: Summary,
}
impl Welcome {
    pub(crate) fn new(root: &Path, existing: bool, notification_edition: bool) -> Self {
        Self {
            state: Onboarding::read(root, existing),
            entered: false,
            started: 0,
            working: false,
            notification_edition,
            facts: Evidence::default(),
            summary: Summary::default(),
        }
    }
    pub(crate) fn update(
        &mut self,
        book: &Inbox,
        card: bool,
        notifications: bool,
        visible: bool,
        now: i64,
    ) -> Result<(), String> {
        if !self.state.active() {
            return Ok(());
        }
        self.facts = Evidence::from_items(&book.items, card, notifications);
        self.summary =
            Summary::from_items(&book.items, card, notifications, easyddl_reminders::stamp);
        if !visible {
            return Ok(());
        }
        if !self.entered {
            self.state.enter(self.facts)?;
            self.started = now;
            self.entered = true;
        } else if self.state.refresh(self.facts)? {
            self.started = now;
            self.working = false;
        }
        if !self.notification_edition && self.state.step() == Step::Reminder {
            // EXE/ZIP can deliver deadline reminders without permission to
            // read other apps' notifications. Only MSIX can request it.
            self.state.skip_step()?;
            self.started = now;
        }
        Ok(())
    }
    pub(crate) fn draw(&self, s: &mut Ui<'_>) {
        let b = s.root;
        let p = s.p;
        let step = self.state.step();
        let first = step == Step::AddHomework;
        let progress = if s.motion {
            ((s.now - self.started) as f32
                / if first {
                    spot::ENTRY_MS as f32
                } else {
                    spot::STAGE_MS as f32
                })
            .clamp(0., 1.)
        } else {
            1.
        };
        s.map.animate |= progress < 1.;
        let cx = b.cx();
        let cy = b.cy() - 6.;
        let radius = spot::opening(b.w, b.h, progress);
        s.as_modal(101);
        s.c.spotlight(b, cx, cy, radius, p.dark(), (progress * 3.).min(1.));
        let pos = (cy - 113. + (1. - ease_out(progress)) * 10.).round();
        // The central illustration follows the same line, stem and date
        // markers as the timeline the student will use next.
        if first {
            timeline_glyph(s, cx, pos + 18., progress);
        } else {
            let icon = match step {
                Step::DesktopCard => Icon::Card,
                Step::Reminder => Icon::Bell,
                _ => Icon::Check,
            };
            s.c.dot(cx, pos + 16., 26., p.rail);
            icon.draw(s.c, rect(cx - 13., pos + 3., 26., 26.), p.body);
        }
        let area = |y: f32, h: f32| rect(b.x + 28., pos + y, b.w - 56., h);
        let title = if step == Step::Done {
            "准备好了"
        } else {
            step.title()
        };
        s.label(area(58., 42.), title, 23., 650, p.ink, Align::Center);
        let summary = if step == Step::Done && !self.notification_edition {
            format!(
                "{}\n{}",
                self.summary.homework_text(),
                self.summary.card_text()
            )
        } else {
            step.description(&self.summary)
        };
        let width = 408f32.min(b.w - 72.);
        let lines = s.c.wrapped(&summary, width, s.sz(14.), 400, s.sz(22.)).h;
        let body = rect(cx - width / 2., pos + 106., width, lines);
        s.c.paragraph(
            body,
            &summary,
            s.sz(14.),
            400,
            s.sz(22.),
            p.body,
            Align::Center,
        );
        s.accessible(body, &summary);
        let can = self.state.can_continue(self.facts);
        let (a, text) = match step {
            Step::Done => (Guide::Next, "查看事项"),
            _ if can => (Guide::Next, "继续"),
            Step::AddHomework => (
                Guide::Connect,
                if self.working {
                    "正在连接…"
                } else {
                    spot::CONNECT
                },
            ),
            Step::DesktopCard => (Guide::DesktopCard, "添加到桌面"),
            Step::Reminder => (Guide::Reminder, "允许读取通知"),
        };
        let primary = rect(cx - 86., body.bottom() + 23., 172., 44.);
        s.button(
            primary,
            Act::Guide(a),
            text,
            if self.working && !can {
                Tone::Disabled
            } else {
                Tone::Primary
            },
        );
        if step != Step::Done {
            let (cmd, label) = if first {
                if self.working {
                    (Guide::OpenSources, "查看连接进度")
                } else {
                    (Guide::TryDemo, spot::DEMO)
                }
            } else {
                (Guide::Next, "暂时跳过")
            };
            s.button(
                rect(cx - 74., primary.bottom() + 6., 148., 34.),
                Act::Guide(cmd),
                label,
                Tone::Plain,
            );
        }
        if !first {
            s.action(
                rect(b.x + 19., b.bottom() - 55., 106., 36.),
                Act::Guide(Guide::Previous),
                "上一步",
                Tone::Outline,
                Some(Icon::ArrowLeft),
            );
        }
        if step != Step::Done {
            let skip = rect(b.right() - 123., b.bottom() - 55., 104., 36.);
            let state = s.control(
                skip,
                Act::Guide(Guide::Skip),
                spot::SKIP,
                Role::Button,
                true,
            );
            s.c.fade(skip, 10., 0x141414, if state.hover { 0.58 } else { 0.29 });
            s.c.text(skip, spot::SKIP, 14., 500, 0xffffff, Align::Center);
            s.focus_ring(skip, state, 10.);
        }
    }
}
pub(crate) fn timeline_glyph(s: &Ui<'_>, cx: f32, y: f32, progress: f32) {
    let p = s.p;
    let fg = blend(p.body, p.axis, 0.3);
    let y = y.round();
    s.c.line(cx - 47., y, cx + 47., y, fg, 1.4);
    for (i, (x, dy)) in [(cx - 47., -16.), (cx, 17.), (cx + 47., -20.)]
        .into_iter()
        .enumerate()
    {
        let dy = dy * ease_out(progress * 1.5 - i as f32 * 0.19);
        s.c.line(x, y, x, y + dy, fg, 1.4);
        s.c.line(x, y + dy, x + 13., y + dy, fg, 1.4);
        if i == 2 {
            s.dot(x, y, 5.3, DeadlineStatus::Future, false);
        } else {
            s.c.dot(x, y, 3.2, p.ink);
        }
    }
}
