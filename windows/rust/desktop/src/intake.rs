//! The editable prefill stays local until the single send/process button
//! is used. Ordinary model replies never acquire native actions from Markdown.
use crate::view::*;
use easyddl_conversation::{ButtonKind, Context, Message, ReplyKind, Role as Speaker};
use easyddl_domain::Inbox;
use easyddl_engine::Thread;
use easyddl_markdown::Document;
use std::collections::HashMap;

fn context_position(b: Rect, bar: Rect, ideal: f32, slot: &mut f32) -> Rect {
    let room = bar.x - b.x - 34.;
    if room >= ideal.max(160.) {
        return rect(b.x + 22., bar.y, ideal.min(room), 35.);
    }
    let row = rect(b.x + 22., b.y + *slot, ideal.min(b.w - 44.), 34.);
    *slot += 44.;
    row
}

fn reply_status(user: bool, kind: ReplyKind) -> Option<&'static str> {
    if user {
        return None;
    }
    match kind {
        ReplyKind::Answer => None,
        ReplyKind::Preview => Some("预览结果"),
        ReplyKind::Choice => Some("需要选择"),
        ReplyKind::Working => Some("等待完成"),
        ReplyKind::Applied => Some("已处理"),
        ReplyKind::Cancelled => Some("已取消"),
        ReplyKind::Error => Some("未能完成"),
    }
}

#[derive(Default)]
pub(crate) struct Intake {
    pub(crate) thread: Option<Thread>,
    pub(crate) text: String,
    pub(crate) edited: bool,
    pub(crate) awaiting: bool,
    pub(crate) follow: bool,
    pub(crate) links: HashMap<(u64, usize), String>,
    docs: HashMap<u64, (String, Document)>,
}
impl Intake {
    pub(crate) fn context(&self) -> Context {
        self.thread.as_ref().map_or(Context::General, |t| t.context)
    }
    pub(crate) fn agent(&self) -> bool {
        self.thread.as_ref().is_some_and(|t| t.agent)
    }
    pub(crate) fn busy(&self) -> bool {
        self.awaiting || self.thread.as_ref().is_some_and(|t| t.busy)
    }
    pub(crate) fn receive(&mut self, t: Thread) {
        let changed = self.context() != t.context;
        if changed || !self.edited {
            self.text = t.draft.clone();
            self.edited = false;
        }
        if changed
            || self.thread.as_ref().is_none_or(|prev| {
                prev.messages.last() != t.messages.last() || prev.messages.len() != t.messages.len()
            })
        {
            self.follow = true;
        }
        self.awaiting = false;
        self.docs
            .retain(|id, _| t.messages.iter().any(|x| x.id == *id));
        for msg in &t.messages {
            if msg.role != Speaker::User && self.docs.get(&msg.id).is_none_or(|d| d.0 != msg.text) {
                self.docs
                    .insert(msg.id, (msg.text.clone(), Document::parse(&msg.text)));
            }
        }
        self.thread = Some(t);
    }
    pub(crate) fn update_text(&mut self, text: String) {
        self.text = text;
        self.edited = true;
    }
    pub(crate) fn draw(&mut self, s: &mut Ui<'_>, b: Rect, book: &Inbox) {
        let p = s.p;
        let width = (b.w - 44.).min(s.theme.style.reading_width(756) as f32);
        let left = (b.cx() - width * 0.5).round();
        let bar = rect(b.right() - 177., b.y + 15., 109., 35.);
        s.action(
            bar,
            Act::Compose(Compose::Reset),
            "新会话",
            Tone::Outline,
            Some(Icon::Pen),
        );
        s.glyph(
            rect(b.right() - 55., bar.y, 35., 35.),
            Act::Settings(Section::General),
            Icon::Settings,
            "设置",
            Tone::Plain,
            20.,
        );
        let context = self.context();
        let mut slot = if b.h < 520. { 58. } else { 64. };
        if let Context::Item(id) | Context::Deadline(id) = context {
            let title = book
                .item(id)
                .map_or("该事项已更新", |item| item.title.as_str());
            let label = if matches!(context, Context::Deadline(_)) {
                "校正时间"
            } else {
                "当前事项"
            };
            let tw = s.text_width(title, 14., 500) + 122.;
            let context = context_position(b, bar, tw, &mut slot);
            s.action(
                context,
                Act::Compose(Compose::ContextOff),
                &format!("{label} · {title}"),
                Tone::On,
                Some(Icon::Close),
            );
        }
        let Some(thread) = self.thread.as_ref() else {
            return;
        };
        let inner_top = b.y + slot;
        let empty = thread.messages.is_empty();
        let line = s.sz(22.);
        let text_height = if self.text.len() <= 2400 {
            s.c.wrapped(&self.text, width - 46., s.sz(15.), 400, line).h
        } else {
            125.
        };
        let text_h = (text_height + 4.).clamp(2. * line + 6., (b.h * 0.18).clamp(64., 142.));
        let height = text_h + 68.;
        let y = if empty {
            (b.cy() - height * 0.5 + 33.).min(b.bottom() - height - 91.)
        } else {
            b.bottom() - height - 87.
        };
        let input = rect(left, y.round(), width, height);
        self.links.clear();
        if empty {
            let heading = if context == Context::General {
                "想汇入或处理什么？"
            } else {
                "想对这件事做什么？"
            };
            let header_top = (input.y - 79.).max(inner_top - 9.);
            if input.y - header_top >= 45. {
                s.label(
                    rect(left, header_top, width, 43.),
                    heading,
                    25.,
                    650,
                    p.ink,
                    Align::Center,
                );
            }
            if input.y - header_top >= 70. {
                s.label(
                    rect(left, header_top + 43., width, 22.),
                    "可先粘贴通知或链接，检查预览后再确认。",
                    13.,
                    450,
                    p.muted,
                    Align::Center,
                );
            }
            let available = b.bottom() - 85. - input.bottom();
            if available > 37. && !thread.examples.is_empty() {
                let buttons = thread
                    .examples
                    .iter()
                    .enumerate()
                    .map(|(i, (label, _))| {
                        (
                            Act::Compose(Compose::Option(i)),
                            (*label).to_owned(),
                            Tone::Soft,
                        )
                    })
                    .collect::<Vec<_>>();
                let w = buttons
                    .iter()
                    .map(|c| s.button_width(&c.1, None) + 8.)
                    .sum::<f32>()
                    - 8.;
                let w = w.min(width);
                button_flow(
                    s,
                    rect(b.cx() - w / 2., input.bottom() + 17., w, available),
                    buttons,
                    8.,
                    34.,
                );
            }
        } else {
            let viewport = rect(
                left - 10.,
                inner_top,
                width + 20.,
                input.y - inner_top - 12.,
            );
            if self.follow {
                s.input.scroll(THREAD).bottom();
                self.follow = false;
            }
            let first = s.pane(THREAD, viewport);
            let mut y = first + 11.;
            for msg in &thread.messages {
                y = bubble(
                    s,
                    rect(left + 7., y, width - 14., 1.),
                    msg,
                    self.docs.get(&msg.id).map(|(_, d)| d),
                    &mut self.links,
                );
            }
            let content = y - first + 3.;
            s.c.gradient(
                rect(viewport.x, viewport.y, viewport.w, 13.),
                p.paper,
                1.,
                0.,
                true,
            );
            s.c.gradient(
                rect(viewport.x, viewport.bottom() - 12., viewport.w, 12.),
                p.paper,
                0.,
                1.,
                true,
            );
            s.end_pane(content);
            if content - viewport.h - s.input.offset(THREAD) > 65. {
                let down = rect(viewport.cx() - 17., viewport.bottom() - 42., 34., 34.);
                s.c.shadow(down, 12., 11., 3., 0.13);
                s.glyph(
                    down,
                    Act::Compose(Compose::JumpEnd),
                    Icon::Down,
                    "回到最新消息",
                    Tone::Outline,
                    18.,
                );
            }
        }
        let r = s.rad(21.);
        let focused = s.input.focus == Some(Focus::Field(COMPOSER));
        s.c.shadow(input, r, 16., 5., if p.dark() { 0.22 } else { 0.055 });
        s.c.fill(input, r, p.surface);
        s.c.stroke(
            input,
            r,
            if focused {
                blend(p.edge, p.muted, 0.53)
            } else {
                p.edge
            },
            1.,
        );
        let text = rect(input.x + 18., input.y + 14., input.w - 36., text_h);
        let mut e = field(COMPOSER, Kind::Chat, "汇入消息", &self.text);
        e.hint = "输入要求，或粘贴一段通知".into();
        e.surface = p.surface;
        e.color = p.ink;
        e.muted = p.muted;
        e.size = s.sz(15.);
        e.weight = 400;
        s.field(text, e);
        let footer = input.bottom() - 44.;
        s.glyph(
            rect(input.x + 10., footer, 35., 34.),
            Act::Compose(Compose::More),
            Icon::Plus,
            "更多汇入方式",
            Tone::Soft,
            18.,
        );
        let toggle = rect(input.x + 52., footer, 115., 34.);
        let v = s.control(
            toggle,
            Act::Compose(Compose::Mode),
            "启用 Agent",
            Role::Switch(thread.agent),
            !self.busy(),
        );
        if v.hover || thread.agent {
            s.c.fill(toggle, s.rad(13.), p.rail);
        }
        let x = toggle.x + 7.;
        let y = toggle.cy();
        s.c.fill(
            rect(x, y - 8., 28., 16.),
            8.,
            if thread.agent {
                p.accent
            } else {
                blend(p.edge, p.muted, 0.43)
            },
        );
        s.c.dot(
            x + if thread.agent { 20. } else { 8. },
            y,
            5.7,
            if thread.agent { p.on_accent } else { p.surface },
        );
        s.c.text(
            rect(x + 34., toggle.y, toggle.w - 42., 34.),
            "启用 Agent",
            s.sz(12.5),
            500,
            if thread.agent { p.ink } else { p.body },
            Align::Center,
        );
        s.focus_ring(toggle, v, 10.);
        let title = if self.busy() {
            "处理中"
        } else if thread.agent {
            "发送"
        } else {
            "处理"
        };
        let tone = if self.busy() || self.text.trim().is_empty() {
            Tone::Disabled
        } else {
            Tone::Primary
        };
        let icon = if self.busy() {
            Icon::Time
        } else if thread.agent {
            Icon::Send
        } else {
            Icon::ArrowRight
        };
        // Keep the trailing action at the same size when its state changes.
        let w = ["处理", "发送", "处理中"]
            .iter()
            .map(|label| s.button_width(label, Some(Icon::Time)))
            .fold(0., f32::max)
            + 5.;
        s.action(
            rect(input.right() - w - 11., footer, w, 35.),
            Act::Compose(Compose::Send),
            title,
            tone,
            Some(icon),
        );
    }
}

fn bubble(
    s: &mut Ui<'_>,
    b: Rect,
    msg: &Message,
    doc: Option<&Document>,
    links: &mut HashMap<(u64, usize), String>,
) -> f32 {
    let p = s.p;
    let user = msg.role == Speaker::User;
    let max_w = b.w * if user { 0.86 } else { 0.94 };
    let size = s.sz(15.);
    let inset = 16.;
    let mut intrinsic = msg
        .text
        .lines()
        .take(120)
        .map(|line| s.c.measure(line, size, 400))
        .fold(0., f32::max);
    if msg.text.len() > 2400 || msg.text.contains('|') || msg.appearance.is_some() {
        intrinsic = max_w;
    }
    let status = reply_status(user, msg.kind);
    if let Some(status) = status {
        intrinsic = intrinsic.max(s.text_width(status, 13., 650));
    }
    let width = (intrinsic + inset * 2. + if user { 3. } else { 18. })
        .min(max_w)
        .max(80.);
    let x = if user { b.right() - width } else { b.x };
    let text_w = width - inset * 2.;
    let height = doc
        .map_or_else(
            || s.c.wrapped(&msg.text, text_w, size, 400, s.sz(24.)).h,
            |d| d.height(s.c, s.theme, text_w),
        )
        .max(s.sz(22.));
    let status_height = if status.is_some() {
        s.sz(21.) + 5.
    } else {
        0.
    };
    let area = rect(
        x,
        b.y,
        width,
        height + 24. + status_height + if msg.appearance.is_some() { 148. } else { 0. },
    );
    let body = rect(x + inset, b.y + 12. + status_height, text_w, height);
    let r = s.rad(17.);
    if s.visible(area) {
        s.c.fill(area, r, if user { p.selected } else { p.surface });
        if !user {
            s.c.stroke(
                area,
                r,
                if msg.kind == ReplyKind::Error {
                    blend(p.edge, p.urgent_text, 0.45)
                } else {
                    p.edge
                },
                1.,
            );
        }
        if let Some(status) = status {
            let label = rect(body.x, area.y + 10., body.w, status_height);
            s.label(
                label,
                status,
                13.,
                650,
                if msg.kind == ReplyKind::Error { p.urgent_text } else { p.ink },
                Align::Left,
            );
            s.accessible(label, status);
        }
        if let Some(doc) = doc {
            let regions = doc.draw(s.c, s.theme, body, s.viewport());
            s.accessible(body, doc.plain());
            for link in regions {
                let token = id_of((&link.url, &link.label)) as usize;
                let v = s.control(
                    link.rect,
                    Act::Compose(Compose::Link(msg.id, token)),
                    &link.label,
                    Role::Link,
                    true,
                );
                links.insert((msg.id, token), link.url);
                if v.hover {
                    s.c.fill(
                        rect(link.rect.x, link.rect.bottom() - 1., link.rect.w, 1.),
                        0.,
                        p.muted,
                    );
                }
                s.focus_ring(link.rect, v, 3.);
            }
        } else {
            s.c.paragraph(body, &msg.text, size, 400, s.sz(24.), p.body, Align::Left);
            s.accessible(body, &msg.text);
        }
        if let Some(change) = &msg.appearance {
            let layout = rect(body.x, body.bottom() + 12., body.w, 136.);
            let colors = change.palette();
            s.c.fill(layout, 10., colors.paper);
            for block in change.after.sample(true) {
                let tile = rect(
                    layout.x + block.x * layout.w,
                    layout.y + block.y * layout.h,
                    block.width * layout.w,
                    block.height * layout.h,
                );
                s.c.fill(tile, change.after.radius(6.), colors.surface);
                if block.role == "时间轴" {
                    s.c.fill(
                        rect(tile.x + 5., tile.cy(), tile.w - 10., 1.),
                        0.,
                        colors.axis,
                    );
                    s.c.dot(tile.x + 20., tile.cy(), 3.5, colors.future_mark);
                } else {
                    s.c.text(tile, block.role, 11., 450, colors.body, Align::Center);
                }
            }
            s.accessible(layout, "外观预览");
        }
        let copy_button = rect(
            if user {
                area.x - 33.
            } else {
                area.right() + 3.
            },
            area.y + 4.,
            28.,
            28.,
        );
        let v = s.control(
            copy_button,
            Act::Compose(Compose::Copy(msg.id)),
            "复制这条消息",
            Role::Button,
            true,
        );
        if v.hover
            || v.focus
            || s.input
                .pointer
                .is_some_and(|pt| inside(area.inset(-32., -5.), pt))
        {
            Icon::Copy.draw(s.c, copy_button.inset(6., 6.), p.muted);
            s.focus_ring(copy_button, v, 6.);
        }
    }
    let mut y = area.bottom();
    if !msg.buttons.is_empty() {
        let buttons = msg.buttons.iter().enumerate().map(|(index, btn)| {
            let tone = match btn.kind {
                ButtonKind::Confirm | ButtonKind::Continue => Tone::Primary,
                ButtonKind::Retry if msg.kind == ReplyKind::Error => Tone::Primary,
                ButtonKind::Navigate
                    if index == 0 && msg.kind == easyddl_intake::ReplyKind::Applied =>
                {
                    Tone::Primary
                }
                ButtonKind::Cancel | ButtonKind::Undo => Tone::Plain,
                _ => Tone::Outline,
            };
            (
                Act::Compose(Compose::Reply(btn.id)),
                btn.label.clone(),
                tone,
            )
        });
        y = button_flow(s, rect(b.x, y + 9., b.w, 0.), buttons, 7., 35.);
    }
    y + 17.
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn narrow_context_moves_below_the_primary_toolbar() {
        let root = rect(0., 0., 380., 630.);
        let bar = rect(root.right() - 177., 15., 109., 35.);
        let mut top = 64.;
        let context = context_position(root, bar, 292., &mut top);
        assert!(context.y >= bar.bottom());
        assert!(context.bottom() <= top);
        assert_eq!(top, 108.);
        let wide = rect(0., 0., 640., 630.);
        let bar = rect(wide.right() - 177., 15., 109., 35.);
        let mut top = 64.;
        let context = context_position(wide, bar, 292., &mut top);
        assert!(context.right() + 12. <= bar.x);
        assert_eq!(top, 64.);
    }

    #[test]
    fn reply_state_is_textual_without_mistaking_an_answer_for_an_import() {
        assert_eq!(reply_status(false, ReplyKind::Answer), None);
        assert_eq!(reply_status(false, ReplyKind::Preview), Some("预览结果"));
        assert_eq!(reply_status(false, ReplyKind::Error), Some("未能完成"));
        assert_eq!(reply_status(false, ReplyKind::Cancelled), Some("已取消"));
        assert_eq!(reply_status(false, ReplyKind::Working), Some("等待完成"));
        assert_eq!(reply_status(true, ReplyKind::Applied), None);
    }
}
