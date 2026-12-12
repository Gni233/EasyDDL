use super::*;
use std::{collections::HashSet, hash::Hash};

fn covered_text(edit: &Edit) -> &str {
    if edit.text.is_empty() {
        &edit.hint
    } else if edit.kind == Kind::Password {
        "••••••"
    } else {
        // Bound DirectWrite layout even for a long assignment draft.
        &edit.text[..edit.text.floor_char_boundary(16_384)]
    }
}

#[derive(Default, Debug, Clone, Copy, PartialEq, Eq)]
pub enum Tone {
    Primary,
    #[default]
    Outline,
    Soft,
    Plain,
    Subtle,
    Danger,
    Caution,
    On,
    Disabled,
}
#[derive(Clone, Copy, Debug, Default)]
pub struct Visual {
    pub hover: bool,
    pub down: bool,
    pub focus: bool,
    pub enabled: bool,
}
pub struct Scene<'a, A> {
    pub c: &'a Canvas,
    pub theme: &'a Theme,
    pub p: Palette,
    pub root: Rect,
    pub input: &'a mut Interaction,
    pub now: i64,
    pub map: Layout<A>,
    pub motion: bool,
    pub layer: u32,
    pub native: Option<(&'a easyddl_edits::Edits, f32)>,
    clips: Vec<Rect>,
    areas: Vec<(u32, Rect)>,
    ids: HashSet<u32>,
    texts: u32,
}

impl<'a, A: Hash> Scene<'a, A> {
    pub fn new(
        c: &'a Canvas,
        theme: &'a Theme,
        root: Rect,
        input: &'a mut Interaction,
        now: i64,
        motion: bool,
    ) -> Self {
        Self {
            c,
            theme,
            p: theme.palette,
            root,
            input,
            now,
            map: Layout::default(),
            motion: motion && theme.style.motion,
            layer: 0,
            native: None,
            clips: Vec::new(),
            areas: Vec::new(),
            ids: HashSet::new(),
            texts: 0,
        }
    }
    pub fn finish(self) -> Layout<A> {
        debug_assert!(self.clips.is_empty() && self.areas.is_empty());
        self.map
    }
    pub fn sz(&self, v: f32) -> f32 {
        self.theme.style.font(v)
    }
    pub fn rad(&self, r: f32) -> f32 {
        self.theme.style.radius(r)
    }
    pub fn gap(&self, v: i32) -> f32 {
        self.theme.style.gap(v) as f32
    }
    pub fn divider(&self, b: Rect) {
        self.c.fill(
            rect(b.x, b.y, b.w, 1.0),
            0.,
            blend(self.p.surface, self.p.edge, 0.76),
        );
    }
    pub fn viewport(&self) -> Rect {
        self.clips.last().copied().unwrap_or(self.root)
    }
    pub fn clipped(&self, b: Rect) -> Rect {
        self.viewport().intersect(b)
    }
    pub fn visible(&self, b: Rect) -> bool {
        let v = self.clipped(b);
        v.w > 0. && v.h > 0.
    }
    pub fn push(&mut self, b: Rect) {
        let clip = self.clipped(b);
        self.c.clip(clip);
        self.clips.push(clip);
    }
    pub fn pop(&mut self) {
        self.clips.pop().expect("balanced clip");
        self.c.unclip();
    }
    pub fn pane(&mut self, id: u32, b: Rect) -> f32 {
        self.areas.push((id, b));
        self.push(b);
        b.y - self.input.offset(id)
    }
    pub fn end_pane(&mut self, extent: f32) {
        let (id, b) = self.areas.pop().expect("balanced pane");
        self.pop();
        let mut area = Area::new(id, b, extent);
        let hot = self
            .input
            .pointer
            .is_some_and(|pt| inside(rect(b.right() - 14., b.y, 14., b.h), pt))
            || self.input.drag.is_some_and(|(key, _)| key == id);
        let scroll = self.input.scroll(id);
        self.map.animate |= scroll.bound(area.max()) || scroll.animating();
        area.locate(scroll.offset, hot);
        if let Some(thumb) = area.thumb {
            let active = scroll.last_interaction.is_some_and(|t| self.now - t < 550);
            self.c.fade(
                thumb,
                thumb.w / 2.,
                self.p.muted,
                if hot {
                    0.78
                } else if active {
                    0.54
                } else {
                    0.32
                },
            );
        }
        self.map.areas.push(area);
    }
    pub fn zone(&self) -> u32 {
        self.areas.last().map(|t| t.0).unwrap_or(0)
    }
    pub fn as_modal(&mut self, layer: u32) {
        // The child HWNDs must not float above a dialog. Render their inert
        // contents on the covered surface before the modal adds its scrim.
        for edit in &self.map.edits {
            let (x, y, w, h) = edit.clip;
            if w <= 0. || h <= 0. {
                continue;
            }
            if let Some((fields, scale)) = self.native {
                if let Some(image) = fields.cover(edit) {
                    let target = rect(
                        image.x as f32 / scale,
                        image.y as f32 / scale,
                        image.width as f32 / scale,
                        image.height as f32 / scale,
                    );
                    let (left, top, width, height) = edit.rect;
                    // Fall back to text when a resize or DPI change breaks the
                    // physical match with the frozen HWND.
                    if (target.x - left).abs() < 1.
                        && (target.cy() - top - height * 0.5).abs() < 1.5
                        && (width - target.w).abs() < 2.
                    {
                        self.c.clip(rect(x, y, w, h));
                        self.c
                            .transient_image(target, image.width, image.height, &image.pixels);
                        self.c.unclip();
                        continue;
                    }
                }
            }
            let text = covered_text(edit);
            let color = if edit.text.is_empty() {
                edit.muted
            } else {
                edit.color
            };
            let (left, top, width, height) = edit.rect;
            let b = rect(left, top, width, height);
            self.c.clip(rect(x, y, w, h));
            if matches!(edit.kind, Kind::Line | Kind::Password) {
                self.c
                    .text(b, text, edit.size, edit.weight, color, Align::Left);
            } else {
                self.c.paragraph(
                    b,
                    text,
                    edit.size,
                    edit.weight,
                    edit.size * 1.35,
                    color,
                    Align::Left,
                );
            }
            self.c.unclip();
        }
        self.map.clear_layer();
        self.layer = layer;
        self.ids.clear();
        self.texts = 0;
    }
    pub fn accessible(&mut self, b: Rect, text: &str) {
        if text.trim().is_empty() {
            return;
        }
        let clip = self.clipped(b);
        if clip.h <= 0. || clip.w <= 0. {
            return;
        }
        self.texts += 1;
        self.map.elements.push(Element {
            id: 0x3000_0000 + self.texts,
            name: text.into(),
            rect: bounds(clip),
            role: Role::Text,
            disabled: false,
        });
    }
    pub fn label(&mut self, b: Rect, s: &str, size: f32, weight: u16, color: u32, align: Align) {
        if self.visible(b) {
            self.c.text(b, s, self.sz(size), weight, color, align);
            self.accessible(b, s);
        }
    }
    pub fn paragraph(
        &mut self,
        b: Rect,
        s: &str,
        size: f32,
        weight: u16,
        line: f32,
        color: u32,
    ) -> f32 {
        let h = self
            .c
            .wrapped(s, b.w, self.sz(size), weight, self.sz(line))
            .h;
        let area = Rect { h, ..b };
        if self.visible(area) {
            self.c.paragraph(
                area,
                s,
                self.sz(size),
                weight,
                self.sz(line),
                color,
                Align::Left,
            );
            self.accessible(area, s);
        }
        h
    }
    pub fn dot(&self, x: f32, y: f32, r: f32, status: DeadlineStatus, historical: bool) {
        let border = self.p.deadline_mark_outline(status).filter(|_| !historical);
        if let Some(color) = border {
            self.c.dot(x, y, r, color);
        }
        self.c.dot(
            x,
            y,
            if border.is_some() {
                (r - 0.85).max(0.7)
            } else {
                r
            },
            self.p.deadline_mark(status, historical),
        );
    }
    pub fn control(&mut self, b: Rect, a: A, label: &str, role: Role, enabled: bool) -> Visual {
        let clipped = self.clipped(b);
        if clipped.w < 1. || clipped.h < 1. {
            return Visual {
                enabled,
                ..Default::default()
            };
        }
        let zone = self.zone();
        let mut id = id_of((self.layer, zone, &a));
        while !self.ids.insert(id) {
            id = (id.wrapping_add(1) & 0x3fff_ffff) | 0x4000_0000;
        }
        self.map.elements.push(Element {
            id,
            name: label.to_string(),
            role,
            rect: bounds(clipped),
            disabled: !enabled,
        });
        self.map.targets.push(Target {
            id,
            zone,
            rect: clipped,
            action: a,
            enabled,
        });
        if !enabled {
            return Visual::default();
        }
        self.map.tab.push(Focus::Control(id));
        let hover = self.input.hover == Some(id);
        Visual {
            hover,
            down: hover && self.input.pressed == Some(id),
            focus: self.input.keyboard && self.input.focus == Some(Focus::Control(id)),
            enabled: true,
        }
    }
    pub fn focus_ring(&self, b: Rect, v: Visual, r: f32) {
        if v.focus {
            self.c
                .stroke(b.inset(1.5, 1.5), (r - 1.5).max(1.), self.p.muted, 1.5);
        }
    }
    pub fn text_width(&self, label: &str, size: f32, weight: u16) -> f32 {
        self.c.measure(label, self.sz(size), weight).ceil()
    }
    pub fn button_width(&self, label: &str, icon: Option<Icon>) -> f32 {
        self.text_width(label, 14., 600) + self.gap(26) + if icon.is_some() { 23. } else { 0. }
    }
    pub fn button(&mut self, b: Rect, a: A, s: &str, tone: Tone) {
        self.action(b, a, s, tone, None)
    }
    pub fn action(&mut self, b: Rect, a: A, s: &str, tone: Tone, icon: Option<Icon>) {
        if !self.visible(b) {
            return;
        }
        let v = self.control(b, a, s, Role::Button, tone != Tone::Disabled);
        let r = self.rad(10.).min(b.h * 0.5);
        let fg = self.paint_button(b, v, tone, r);
        let weight = if matches!(tone, Tone::Plain | Tone::Subtle) {
            500
        } else {
            600
        };
        if let Some(icon) = icon {
            let pad = if b.w > 90. { 11. } else { 7. };
            let gap = 6.;
            let side = 17.;
            let width = self
                .text_width(s, 14., weight)
                .min((b.w - 2. * pad - side - gap).max(0.));
            let start = b.cx() - (width + side + gap) * 0.5;
            icon.draw(self.c, rect(start, b.cy() - side * 0.5, side, side), fg);
            self.c.text(
                rect(start + side + gap, b.y, width + 1., b.h),
                s,
                self.sz(14.),
                weight,
                fg,
                Align::Left,
            );
        } else {
            self.c
                .text(b.inset(6., 0.), s, self.sz(14.), weight, fg, Align::Center);
        }
    }
    pub fn glyph(&mut self, b: Rect, a: A, icon: Icon, label: &str, tone: Tone, size: f32) {
        if !self.visible(b) {
            return;
        }
        let v = self.control(b, a, label, Role::Button, tone != Tone::Disabled);
        let fg = self.paint_button(b, v, tone, self.rad(10.));
        icon.draw(
            self.c,
            rect(b.cx() - size / 2., b.cy() - size / 2., size, size),
            fg,
        );
    }
    pub fn paint_button(&self, b: Rect, v: Visual, tone: Tone, r: f32) -> u32 {
        let p = self.p;
        let (bg, fg, outline) = match tone {
            Tone::Primary => (Some(p.accent), p.on_accent, false),
            Tone::Caution => (Some(p.urgent_text), p.surface, false),
            Tone::Danger => (None, p.urgent_text, false),
            Tone::Plain => (None, p.ink, false),
            Tone::Subtle => (None, p.muted, false),
            Tone::On => (Some(p.selected), p.ink, false),
            Tone::Soft => (Some(p.rail), p.body, false),
            Tone::Outline => (Some(p.surface), p.body, true),
            Tone::Disabled => (Some(p.panel), p.muted, false),
        };
        if let Some(bg) = bg {
            self.c.fill(
                b,
                r,
                if v.down {
                    blend(bg, fg, 0.16)
                } else if v.hover {
                    blend(bg, fg, 0.078)
                } else {
                    bg
                },
            );
        } else if v.hover {
            self.c.fade(b, r, fg, if v.down { 0.14 } else { 0.075 });
        }
        if outline {
            self.c.stroke(
                b,
                r,
                if v.hover {
                    blend(p.edge, p.muted, 0.45)
                } else {
                    p.edge
                },
                1.,
            );
        }
        self.focus_ring(b, v, r);
        fg
    }
    pub fn field(&mut self, b: Rect, edit: Edit) {
        let clip = self.clipped(b);
        if clip.w <= 1. || clip.h <= 1. {
            return;
        }
        if !edit.disabled {
            self.map.tab.push(Focus::Field(edit.id));
        }
        self.map.edits.push(Edit {
            rect: bounds(b),
            clip: bounds(clip),
            ..edit
        });
    }
    pub fn input_box(&mut self, b: Rect, mut edit: Edit) {
        let p = self.p;
        let focused = self.input.focus == Some(Focus::Field(edit.id));
        let radius = self.rad(10.);
        let color = if edit.disabled { p.rail } else { p.surface };
        self.c.fill(b, radius, color);
        self.c.stroke(
            b,
            radius,
            if focused {
                blend(p.edge, p.ink, 0.5)
            } else {
                p.edge
            },
            1.,
        );
        edit.surface = color;
        edit.color = p.ink;
        edit.muted = p.muted;
        if edit.weight == 0 {
            edit.weight = 400;
        }
        if edit.size == 0. {
            edit.size = self.sz(15.);
        }
        self.field(b.inset(12., 7.), edit);
    }
    pub fn toggle(&mut self, b: Rect, a: A, s: &str, enabled: bool, active: bool) {
        if !self.visible(b) {
            return;
        }
        let v = self.control(b, a, s, Role::Switch(active), enabled);
        let p = self.p;
        let t = rect(b.right() - 46., b.cy() - 12., 42., 24.);
        self.c.text(
            rect(b.x, b.y, (b.w - 57.).max(0.), b.h),
            s,
            self.sz(14.),
            500,
            if enabled { p.body } else { p.muted },
            Align::Left,
        );
        self.c.fill(
            t,
            12.,
            if active {
                p.accent
            } else {
                blend(p.edge, p.axis, if v.hover { 0.62 } else { 0.38 })
            },
        );
        self.c.dot(
            if active { t.right() - 12. } else { t.x + 12. },
            t.cy(),
            9.,
            if active { p.on_accent } else { p.surface },
        );
        self.focus_ring(b, v, 8.);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn covered_edit_keeps_safe_text_and_never_lays_out_the_secret() {
        let mut edit = Edit {
            kind: Kind::Password,
            hint: "请输入密钥".into(),
            ..Edit::default()
        };
        assert_eq!(covered_text(&edit), "请输入密钥");
        for value in ["a", "very-long-secret-value"] {
            edit.text = value.into();
            assert_eq!(covered_text(&edit), "••••••");
        }
        edit.kind = Kind::Answer;
        edit.text = "中文作答🌱".repeat(5_000);
        let preview = covered_text(&edit);
        assert!(edit.text.starts_with(preview));
        assert!((16_381..=16_384).contains(&preview.len()));
    }
}
