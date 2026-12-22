use super::*;
use easyddl_assignments::{View, ANSWER_HINT};
impl Agenda {
    pub(super) fn editor_height(&self, s: &Ui<'_>, w: f32) -> f32 {
        let count = self
            .work
            .as_ref()
            .and_then(|w| w.view.editor.as_ref())
            .map_or(0, |e| e.files.len());
        (if w > 425. { 220. } else { 232. }) + count as f32 * 40. + s.sz(10.)
    }
    pub(super) fn writing(&self, s: &mut Ui<'_>, b: Rect, split: bool) {
        let Some(view) = self.work.as_ref().map(|w| &w.view) else {
            return;
        };
        let Some(editor) = &view.editor else { return };
        let id = view.id;
        let p = s.p;
        let bx = b.x + if split { 5. } else { 0. };
        let width = b.w - if split { 16. } else { 0. };
        let right = bx + width;
        let y = b.y + if split { 7. } else { 0. };
        s.label(rect(bx, y, 76., 32.), "作答", 16., 600, p.ink, Align::Left);
        let label = "打开平台页面";
        let w = s.button_width(label, Some(Icon::Open));
        s.action(
            rect(right - w, y, w, 32.),
            Act::Work(id, WorkAct::Platform),
            label,
            Tone::Subtle,
            Some(Icon::Open),
        );
        let available = !self.read_only && !editor.loading;
        let write = available
            && editor.dirty
            && (!editor.files.is_empty() || !editor.text.trim().is_empty())
            && editor.files.iter().all(|f| f.available);
        let foot = crate::dock::resting(s);
        let dock_in_way = split && foot.right() > bx && foot.x < right && foot.y + 2. < b.bottom();
        let bottom = if dock_in_way {
            foot.y - 7.
        } else {
            b.bottom() - 5.
        };
        let bar_y = bottom - 36.;
        let start = y + 40.;
        let file_area = if editor.files.is_empty() {
            0.
        } else {
            (editor.files.len() as f32 * 40. + 4.).min(if split {
                (bar_y - start - 76.).max(42.)
            } else {
                f32::MAX
            })
        };
        let compose = rect(bx, start, width, (bar_y - start - file_area - 10.).max(46.));
        if !editor.error.is_empty() {
            s.paragraph(
                rect(bx, start, width, 1.),
                &editor.error,
                13.,
                450,
                20.,
                p.urgent_text,
            );
            s.button(
                rect(bx, bar_y - 43., 96., 34.),
                Act::Work(id, WorkAct::RetryDraft),
                "重试读取",
                Tone::Soft,
            );
        } else {
            let mut edit = field(answer_field(id), Kind::Answer, "作答", &self.answer);
            edit.hint = if editor.loading {
                "正在读取本机草稿…".into()
            } else {
                ANSWER_HINT.into()
            };
            edit.disabled = !available;
            edit.limit = 1_000_000;
            s.input_box(compose, edit);
            if file_area > 0. {
                let bounds = rect(bx, compose.bottom() + 4., width, file_area);
                let mut y = if split {
                    s.pane(ANSWER_PANE, bounds)
                } else {
                    bounds.y
                };
                let pad = if split { 9. } else { 0. };
                for (n, file) in editor.files.iter().enumerate() {
                    let file_b = rect(bx, y + 2., width - pad, 35.);
                    if s.visible(file_b) {
                        s.c.fill(file_b, s.rad(9.), p.rail);
                        Icon::File.draw(s.c, rect(bx + 8., y + 11., 16., 16.), p.muted);
                        s.label(
                            rect(bx + 30., y + 2., file_b.w - 65., 35.),
                            &file.label(),
                            13.,
                            450,
                            if file.available {
                                p.body
                            } else {
                                p.urgent_text
                            },
                            Align::Left,
                        );
                        s.glyph(
                            rect(file_b.right() - 32., y + 4., 30., 30.),
                            Act::Work(id, WorkAct::Remove(n)),
                            Icon::Close,
                            &format!("移除 {}", file.name),
                            if available {
                                Tone::Subtle
                            } else {
                                Tone::Disabled
                            },
                            16.,
                        );
                    }
                    y += 40.;
                }
                if split {
                    s.end_pane(editor.files.len() as f32 * 40.);
                }
            }
        }
        let w = s.button_width("提交", None).max(64.);
        let extra = (width - w * 2. - 18.).max(0.);
        let attach_action = Act::Work(id, WorkAct::Attach);
        let attach_label = "添加附件";
        let attach_tone = if available {
            Tone::Outline
        } else {
            Tone::Disabled
        };
        let attach_width = s.button_width(attach_label, Some(Icon::Paperclip));
        if extra >= attach_width {
            s.action(
                rect(bx, bar_y, attach_width, 36.),
                attach_action,
                attach_label,
                attach_tone,
                Some(Icon::Paperclip),
            );
        } else {
            // The icon keeps the original action and full accessible label.
            s.glyph(
                rect(bx, bar_y, extra.min(40.), 36.),
                attach_action,
                Icon::Paperclip,
                attach_label,
                attach_tone,
                18.,
            );
        }
        s.button(
            rect(right - w * 2. - 7., bar_y, w, 36.),
            Act::Work(id, WorkAct::Save),
            "暂存",
            if write { Tone::Outline } else { Tone::Disabled },
        );
        s.button(
            rect(right - w, bar_y, w, 36.),
            Act::Work(id, WorkAct::Submit),
            "提交",
            if write { Tone::Primary } else { Tone::Disabled },
        );
    }
    pub(super) fn archive(&self, s: &mut Ui<'_>, b: Rect, v: &View) -> f32 {
        let Some(a) = &v.archive else { return b.y };
        let title = if a.expanded {
            "收起本机草稿"
        } else {
            "本机草稿"
        };
        s.action(
            rect(b.x, b.y, s.button_width(title, Some(Icon::File)), 34.),
            Act::Work(v.id, WorkAct::Archive),
            title,
            Tone::Soft,
            Some(Icon::File),
        );
        let mut y = b.y + 43.;
        if !a.expanded {
            return y;
        }
        if !a.message.is_empty() {
            y += s.paragraph(rect(b.x, y, b.w, 0.), &a.message, 13., 450, 21., s.p.muted) + 10.;
        }
        for (index, answer) in a.answers.iter().enumerate() {
            if !answer.heading.is_empty() {
                s.label(
                    rect(b.x, y, b.w, 24.),
                    &answer.heading,
                    14.,
                    600,
                    s.p.body,
                    Align::Left,
                );
                y += 30.;
            }
            if !answer.text.is_empty() {
                y += s.paragraph(rect(b.x, y, b.w, 0.), &answer.text, 14., 400, 22., s.p.body) + 9.;
            }
            for (i, file) in answer.files.iter().enumerate() {
                s.label(
                    rect(b.x, y, b.w - 96., 32.),
                    &file.label(),
                    13.,
                    500,
                    s.p.body,
                    Align::Left,
                );
                s.button(
                    rect(b.right() - 94., y, 94., 32.),
                    Act::Work(v.id, WorkAct::CopyPath(index, i)),
                    "复制路径",
                    Tone::Soft,
                );
                y += 38.;
            }
        }
        y + 5.
    }
}
