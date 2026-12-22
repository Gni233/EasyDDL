//! In-window dialogs inherit the app typography, palette and DPI. The
//! native edit children are recreated only for the active document.
use crate::view::*;
use easyddl_conversation::Receipt;
use easyddl_engine::{EditItem, Leave};
use easyddl_sources::{Action as SourceAction, Edit as SourceField};
use easyddl_updates::{FeedbackSession, IMAGE_LIMIT, MAX_IMAGES, MAX_TEXT};
use std::{collections::BTreeMap, path::PathBuf};

pub(crate) enum Intent {
    Close,
    Direct(Act),
    Pair(EditItem),
    Edit(EditItem),
    Source(SourceAction, Option<Receipt>),
    SourceText(SourceField),
    Website(bool),
    Submit(i64, u64),
    Leave(Leave),
    RestoreKey,
    Device,
    Disconnect,
    SyncKey,
    Link(String),
    RestoreInbox,
    RemoveModel,
    Model,
    Prompt,
    Manual,
    Feedback,
}
pub(crate) struct Dialog {
    pub(crate) title: String,
    pub(crate) body: String,
    pub(crate) intent: Intent,
    pub(crate) label: String,
    pub(crate) warning: bool,
    pub(crate) choices: Vec<(String, Act, Tone)>,
    pub(crate) inputs: Vec<Edit>,
    pub(crate) values: BTreeMap<u32, String>,
    pub(crate) status: String,
    pub(crate) working: bool,
    pub(crate) copy: Option<String>,
    pub(crate) pictures: Vec<PathBuf>,
    pub(crate) feedback: Option<FeedbackSession>,
    pub(crate) tx: u32,
}
impl Dialog {
    pub(crate) fn new(
        title: impl Into<String>,
        body: impl Into<String>,
        op: Intent,
        label: &str,
    ) -> Self {
        Self {
            title: title.into(),
            body: body.into(),
            intent: op,
            label: label.into(),
            warning: false,
            choices: vec![],
            inputs: vec![],
            values: BTreeMap::new(),
            status: String::new(),
            working: false,
            copy: None,
            pictures: vec![],
            feedback: None,
            tx: 0,
        }
    }
    pub(crate) fn info(title: impl Into<String>, body: impl Into<String>) -> Self {
        Self::new(title, body, Intent::Close, "知道了")
    }
    pub(crate) fn caution(mut self) -> Self {
        self.warning = true;
        self
    }
    pub(crate) fn copyable(mut self, value: String) -> Self {
        self.copy = Some(value);
        self
    }
    pub(crate) fn option(mut self, text: &str, op: Act, tone: Tone) -> Self {
        self.choices.push((text.into(), op, tone));
        self
    }
    pub(crate) fn edit(
        mut self,
        id: u32,
        kind: Kind,
        label: &str,
        value: &str,
        hint: &str,
    ) -> Self {
        let mut e = field(id, kind, label, "");
        e.hint = hint.to_owned();
        e.limit = match id {
            FEEDBACK => MAX_TEXT,
            PASSWORD => 4096,
            PROMPT => 32000,
            _ => 0,
        };
        self.values.insert(id, value.into());
        self.inputs.push(e);
        self
    }
    pub(crate) fn feedback() -> Self {
        let mut d = Self::new(
            "使用反馈",
            "文字和所选图片将通过反馈服务发送到开发者的私有仓库。请先遮住姓名、账号和密钥。",
            Intent::Feedback,
            "发送反馈",
        )
        .edit(
            FEEDBACK,
            Kind::Multi,
            "反馈内容",
            "",
            "描述遇到的问题，或说说你希望改进的地方…",
        );
        d.feedback = Some(FeedbackSession::default());
        d
    }
    pub(crate) fn value(&self, id: u32) -> &str {
        self.values.get(&id).map_or("", String::as_str)
    }
    pub(crate) fn first_field(&self) -> Option<u32> {
        self.inputs.first().map(|e| e.id)
    }
    pub(crate) fn disabled(&self) -> bool {
        self.working || self.feedback.as_ref().is_some_and(|f| f.screen().sending)
    }
    pub(crate) fn draw(&self, s: &mut Ui<'_>) {
        let p = s.p;
        let full = matches!(
            self.intent,
            Intent::Model | Intent::Feedback | Intent::Prompt | Intent::Manual
        ) || self.body.chars().count() > 320;
        let body = self.body.trim();
        let width = (if full { 610f32 } else { 472. }).min(s.root.w - 34.);
        let span = width - 48.;
        let prompt = matches!(self.intent, Intent::Prompt);
        let model = matches!(self.intent, Intent::Model);
        let review = matches!(self.intent, Intent::Submit(..));
        let consequence = "确认后发送到课程平台，提交结果以平台回执为准。";
        let consequence_height = if review {
            s.c.wrapped(consequence, span, s.sz(13.), 500, s.sz(21.)).h
        } else {
            0.
        };
        let footer_extra = if review { consequence_height + 16. } else { 0. };
        let editing = self.feedback.as_ref().map(|f| f.screen());
        let sent = editing.as_ref().is_some_and(|scr| scr.delivered);
        let blocked = self.disabled();
        let can_submit = !blocked
            && (sent
                || editing
                    .as_ref()
                    .is_none_or(|scr| scr.enabled && !self.value(FEEDBACK).trim().is_empty()));
        let available = s.root.h - 44.;
        let height = if prompt {
            available.min(618.)
        } else {
            let body_h = if body.is_empty() {
                0.
            } else {
                s.c.wrapped(body, span, s.sz(14.), 400, s.sz(23.)).h + 17.
            };
            (136.
                + footer_extra
                + body_h
                + self
                    .inputs
                    .iter()
                    .map(|e| if e.kind == Kind::Multi { 163. } else { 82. })
                    .sum::<f32>()
                + if editing.is_some() {
                    75. + self.pictures.len() as f32 * 38.
                } else {
                    0.
                }
                + if self.choices.is_empty() {
                    0.
                } else {
                    (self.choices.len().div_ceil(3) as f32 + 1.) * 44.
                }
                + if self.status.is_empty() { 0. } else { 56. })
            .clamp(198., available.max(198.))
        };
        let b = rect(
            (s.root.cx() - width * 0.5).round(),
            (s.root.cy() - height * 0.5).round(),
            width,
            height,
        );
        let radius = s.rad(20.);
        s.as_modal(400 + self.tx % 100_000);
        s.c.fade(s.root, 0., 0x0a0a0a, if p.dark() { 0.68 } else { 0.27 });
        s.c.shadow(b, radius, 23., 9., 0.24);
        s.c.fill(b, radius, p.surface);
        s.c.stroke(b, radius, p.edge, 1.);
        let x = b.x + 24.;
        s.label(
            rect(x, b.y + 13., span - 34., 36.),
            &self.title,
            if review { 21. } else { 19. },
            650,
            p.ink,
            Align::Left,
        );
        s.glyph(
            rect(b.right() - 48., b.y + 13., 34., 34.),
            Act::Dismiss,
            Icon::Close,
            "关闭",
            if blocked {
                Tone::Disabled
            } else {
                Tone::Subtle
            },
            19.,
        );
        let pane = rect(
            b.x + 5.,
            b.y + 58.,
            b.w - 11.,
            (b.h - 130. - footer_extra).max(1.),
        );
        let origin = s.pane(POPUP, pane);
        let mut y = origin + 2.;
        if !body.is_empty() {
            y += s.paragraph(rect(x, y, span, 0.), body, 14., 400, 23., p.body) + 14.;
        }
        for spec in &self.inputs {
            if !spec.label.is_empty() {
                s.label(
                    rect(x, y, span, 22.),
                    &spec.label,
                    13.,
                    550,
                    p.body,
                    Align::Left,
                );
                y += 25.;
            }
            let h = if prompt {
                (pane.h - (y - origin) - 8.).max(158.)
            } else if spec.kind == Kind::Multi {
                120.
            } else {
                40.
            };
            let mut display = spec.clone();
            display.text = self.value(spec.id).to_owned();
            display.read_only = blocked || sent;
            s.input_box(rect(x, y, span, h), display);
            y += h + 14.;
        }
        if let Some(info) = &editing {
            if !sent {
                s.action(
                    rect(x, y, 117., 33.),
                    Act::Pref(Pref::AddImages),
                    "添加图片",
                    if info.sending || self.pictures.len() >= MAX_IMAGES {
                        Tone::Disabled
                    } else {
                        Tone::Soft
                    },
                    Some(Icon::Paperclip),
                );
                s.label(
                    rect(x + 129., y, span - 134., 33.),
                    IMAGE_LIMIT,
                    12.,
                    400,
                    p.muted,
                    Align::Left,
                );
                y += 43.;
            }
            for (i, path) in self.pictures.iter().enumerate() {
                let label = path.file_name().unwrap_or_default().to_string_lossy();
                s.label(
                    rect(x, y, span - 44., 34.),
                    &label,
                    13.,
                    500,
                    p.body,
                    Align::Left,
                );
                if !info.sending && !sent {
                    s.glyph(
                        rect(x + span - 38., y, 32., 32.),
                        Act::Pref(Pref::RemoveImage(i)),
                        Icon::Close,
                        "移除图片",
                        Tone::Subtle,
                        16.,
                    );
                }
                y += 38.;
            }
            if !info.status.is_empty() {
                y += s.paragraph(rect(x, y, span, 0.), &info.status, 13., 450, 21., p.body) + 6.;
            }
        }
        if !self.choices.is_empty() {
            y = button_flow(
                s,
                rect(x, y, span, 0.),
                self.choices.iter().map(|(name, a, t)| {
                    (*a, name.clone(), if blocked { Tone::Disabled } else { *t })
                }),
                8.,
                36.,
            ) + 10.;
        }
        if !self.status.is_empty() && editing.as_ref().is_none_or(|f| f.status != self.status) {
            y += s.paragraph(rect(x, y, span, 0.), &self.status, 13., 450, 21., p.muted) + 5.;
        }
        s.end_pane(y - origin);
        let y = b.bottom() - 54.;
        if review {
            // Keep the consequence visible above the buttons while the
            // answer and attachment preview scroll independently.
            let note_y = y - consequence_height - 9.;
            s.divider(rect(x, note_y - 9., span, 1.));
            s.paragraph(
                rect(x, note_y, span, 0.),
                consequence,
                13.,
                500,
                21.,
                p.body,
            );
        }
        let label = if sent {
            "完成"
        } else if blocked {
            "处理中…"
        } else {
            &self.label
        };
        let w = s.button_width(label, None).max(78.);
        let submit = rect(b.right() - w - 22., y, w, 37.);
        let tone = if !can_submit {
            Tone::Disabled
        } else if self.warning {
            Tone::Caution
        } else {
            Tone::Primary
        };
        let op = match self.intent {
            Intent::Model => Act::Pref(Pref::ModelSave),
            Intent::Prompt => Act::Pref(Pref::PromptSave),
            Intent::Feedback if sent => Act::Dismiss,
            Intent::Feedback => Act::Pref(Pref::SendFeedback),
            _ => Act::SubmitDialog,
        };
        let cancel = if matches!(self.intent, Intent::Close | Intent::SyncKey) || sent {
            None
        } else {
            Some(rect(submit.x - 83., y, 75., 37.))
        };
        if let Some(cancel) = cancel {
            s.button(
                cancel,
                Act::Dismiss,
                "取消",
                if blocked { Tone::Disabled } else { Tone::Plain },
            );
        }
        if self.copy.is_some() {
            s.action(
                rect(x, y, 98., 37.),
                Act::CopyDialog,
                "复制",
                Tone::Outline,
                Some(Icon::Copy),
            );
        } else if model {
            s.button(
                rect(x, y, 93., 37.),
                Act::Pref(Pref::ModelTest),
                "测试连接",
                if blocked {
                    Tone::Disabled
                } else {
                    Tone::Outline
                },
            );
            s.button(
                rect(x + 102., y, 94., 37.),
                Act::Pref(Pref::ModelRemove),
                "清除配置",
                if blocked {
                    Tone::Disabled
                } else {
                    Tone::Danger
                },
            );
        } else if prompt {
            s.button(
                rect(x, y, 98., 37.),
                Act::Pref(Pref::PromptReset),
                "恢复默认",
                Tone::Subtle,
            );
        }
        s.button(submit, op, label, tone);
    }
}

pub(crate) struct Menu {
    anchor: Rect,
    entries: Vec<(Act, String, Icon)>,
}
impl Menu {
    pub(crate) fn new(anchor: Rect) -> Self {
        Self {
            anchor,
            entries: Vec::new(),
        }
    }
    pub(crate) fn entry(&mut self, action: Act, label: &str, icon: Icon) {
        self.entries.push((action, label.to_owned(), icon))
    }
    pub(crate) fn draw(&self, s: &mut Ui<'_>) {
        let p = s.p;
        let pad = 6.;
        let step = s.sz(26.) + 9.;
        let w = self
            .entries
            .iter()
            .map(|(_, t, _)| s.text_width(t, 14., 450))
            .fold(100., f32::max)
            + 67.;
        let h = (step * self.entries.len() as f32 + pad * 2.).min(s.root.h - 28.);
        let x = (self.anchor.right() - w).clamp(12., (s.root.w - w - 12.).max(12.));
        let y = if self.anchor.bottom() + h + 19. <= s.root.h {
            self.anchor.bottom() + 6.
        } else {
            (self.anchor.y - h - 6.).max(12.)
        };
        let b = rect(x, y, w, h);
        let r = s.rad(14.);
        s.as_modal(222);
        s.c.shadow(b, r, 16., 5., 0.18);
        s.c.fill(b, r, p.surface);
        s.c.stroke(b, r, p.edge, 1.);
        let start = s.pane(MORE, b.inset(pad, pad));
        for (i, (a, t, icon)) in self.entries.iter().enumerate() {
            let slot = rect(x + pad, start + step * i as f32, w - pad * 2., step);
            let v = s.control(slot, *a, t, Role::MenuItem, true);
            let color = if *icon == Icon::Trash {
                p.urgent_text
            } else {
                p.body
            };
            if v.hover || v.focus {
                s.c.fade(slot, s.rad(9.), color, 0.08);
            }
            icon.draw(s.c, rect(slot.x + 11., slot.cy() - 8., 16., 16.), color);
            s.c.text(
                rect(slot.x + 38., slot.y, slot.w - 42., slot.h),
                t,
                s.sz(14.),
                450,
                color,
                Align::Left,
            );
            s.focus_ring(slot, v, 8.);
        }
        s.end_pane(step * self.entries.len() as f32);
    }
}
