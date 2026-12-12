//! Floating, icon-only navigation. Hit regions and painted positions move
//! together, without resizing the document or transforming glyph layers.
use crate::view::*;

#[derive(Default)]
pub(crate) struct Dock {
    last: Option<i64>,
    sizes: [f32; 3],
    x: f32,
    expansion: f32,
}
fn base(s: &Ui<'_>, extra: f32) -> Rect {
    let width = 196. + extra;
    let x = match s.theme.style.dock.as_str() {
        "left" => 20.,
        "right" => s.root.w - width - 20.,
        _ => (s.root.w - width) * 0.5,
    };
    rect(x.round(), s.root.bottom() - 69., width, 55.)
}
pub(crate) fn resting(s: &Ui<'_>) -> Rect {
    base(s, 24.)
}

impl Dock {
    pub(crate) fn draw(&mut self, s: &mut Ui<'_>, page: Page, count: usize) {
        let p = s.p;
        let elapsed = self.last.map_or(100., |t| (s.now - t).clamp(0, 70) as f32);
        let spawn = self.last.replace(s.now).is_none();
        let original = base(s, 0.);
        let pointer = s
            .input
            .pointer
            .filter(|pt| inside(original.inset(-15., -6.), *pt));
        let anchor = |r: Rect, i: usize| r.x + 36. + (r.w - 72.) * i as f32 * 0.5;
        let hot = pointer.map(|pt| {
            let mut best = 0;
            for i in 1..3 {
                if (anchor(original, i) - pt.x).abs() < (anchor(original, best) - pt.x).abs() {
                    best = i;
                }
            }
            best
        });
        let v = if s.motion && !spawn {
            1. - (-elapsed / 55.).exp()
        } else {
            1.
        };
        let mut animating = false;
        let mut toward = |value: &mut f32, goal: f32, eps: f32| {
            if (*value - goal).abs() < eps {
                *value = goal;
            } else {
                *value = lerp(*value, goal, v);
                animating = true;
            }
        };
        toward(
            &mut self.expansion,
            if hot.is_some() { 20. } else { 0. },
            0.05,
        );
        let b = base(s, self.expansion);
        let r = s.rad(19.).min(26.);
        s.c.shadow(b, r, 13., 4., if p.dark() { 0.32 } else { 0.13 });
        s.c.shadow(b, r, 3., 1., 0.045);
        s.c.fill(b, r, p.surface);
        s.c.stroke(b, r, blend(p.surface, p.edge, 0.86), 1.);
        let target = anchor(b, page as usize);
        if spawn {
            self.x = target;
        }
        toward(&mut self.x, target, 0.15);
        for (i, k) in self.sizes.iter_mut().enumerate() {
            toward(k, if hot == Some(i) { 1. } else { 0. }, 0.004);
        }
        s.map.animate |= animating;
        let cy = b.cy();
        let active_radius = 20. + self.sizes[page as usize] * 3.;
        s.c.dot(self.x, cy, active_radius, p.accent);
        for (i, key) in Page::ALL.into_iter().enumerate() {
            let position = anchor(b, i);
            let hit = rect(position - 28., b.y + 2., 56., b.h - 4.);
            let state = s.control(
                hit,
                Act::Page(key),
                key.title(),
                Role::Tab(key == page),
                true,
            );
            let proximity = (1. - ((position - self.x).abs() / 25.)).clamp(0., 1.);
            let scale = self.sizes[i];
            if scale > 0.01 {
                s.c.fade(
                    rect(position - 22., cy - 22., 44., 44.),
                    22.,
                    p.ink,
                    scale * 0.075 * (1. - proximity),
                );
            }
            let fg = blend(p.body, p.on_accent, proximity as f64);
            let size = 22. + scale * 4. - if state.down { 2. } else { 0. };
            let glyph = rect(position - size * 0.5, cy - size * 0.5, size, size);
            key.icon().draw(s.c, glyph, fg);
            if key == Page::Health && count > 0 {
                let count = if count > 99 {
                    "99+".into()
                } else {
                    count.to_string()
                };
                let w = (s.c.measure(&count, 10., 650) + 10.).max(17.).ceil();
                let bubble = rect(b.right() - w - 5., b.y + 3., w, 17.);
                s.c.fill(bubble.inset(-1.7, -1.7), 10., p.surface);
                s.c.fill(bubble, 8.5, p.accent);
                s.c.text(bubble, &count, 10., 650, p.on_accent, Align::Center);
            }
            if state.focus {
                s.c.ring(position, cy, 24., p.muted, 1.2);
            }
            if (state.hover && !state.down) || state.focus {
                let tip = rect(position - 27., b.y - 36., 54., 27.);
                s.c.shadow(tip, 8., 5., 1., 0.08);
                s.c.fill(tip, 8., p.surface);
                s.c.stroke(tip, 8., p.edge, 1.);
                s.c.text(tip, key.title(), 13., 550, p.body, Align::Center);
            }
        }
    }
    pub(crate) fn reset(&mut self) {
        self.last = None;
        self.sizes = [0.; 3];
        self.expansion = 0.;
    }
}
