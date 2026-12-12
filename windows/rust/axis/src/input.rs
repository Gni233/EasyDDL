use crate::{calendar::Range, Axis, Frame, Hit, NaiveDate, Rect};

#[derive(Clone, Copy, Debug, Default)]
pub(super) struct Overflow {
    pub min: f32,
    pub max: f32,
}

impl Overflow {
    fn clamp(self, value: f32) -> f32 {
        value.clamp(self.min, self.max)
    }
    fn span(self) -> f32 {
        self.max - self.min
    }
}

#[derive(Debug, Default)]
pub(super) struct Viewport {
    clip: Rect,
    pub range: Range,
    pos: f64,
    track: Rect,
    thumb: Option<Rect>,
    vertical_track: Rect,
    vertical_thumb: Option<Rect>,
    overflow: Overflow,
    hits: Vec<(Rect, Hit)>,
}

impl Viewport {
    pub fn record(&mut self, frame: &Frame, range: Range, pos: f64, overflow: Overflow) {
        self.clip = frame.clip;
        self.range = range;
        self.pos = pos;
        self.track = frame.track;
        self.thumb = frame.thumb;
        self.vertical_track = frame.vertical_track;
        self.vertical_thumb = frame.vertical_thumb;
        self.overflow = overflow;
        self.hits.clear();
        for row in &frame.rows {
            self.hits.push((row.bounds, Hit::Item(row.id)));
        }
        for node in &frame.nodes {
            if node.count == 0 && node.completed.is_empty() {
                continue;
            }
            if !node.completed.is_empty() {
                self.hits
                    .push((node.completed_bounds, Hit::Completed(node.day)));
            }
            let hit = if node.count == 0 {
                Hit::Completed(node.day)
            } else {
                Hit::Day(node.day)
            };
            self.hits.push((node.label_bounds, hit));
            self.hits
                .push((Rect::new(node.x - 9.0, frame.y - 10.0, 18.0, 20.0), hit));
        }
    }
}

#[derive(Clone, Copy, Debug)]
enum Mode {
    Pressed(Option<Hit>),
    Pan,
    Thumb,
    Vertical,
    VerticalThumb,
}

#[derive(Clone, Copy, Debug)]
pub(super) struct Drag {
    mode: Mode,
    x: f32,
    y: f32,
    pos: f64,
    vertical: f32,
}

impl Axis {
    pub fn hit(&self, x: f32, y: f32) -> Option<Hit> {
        if !self.view.clip.contains(x, y) {
            return None;
        }
        let &(_, hit) = self.view.hits.iter().find(|(r, _)| r.contains(x, y))?;
        // A data update can occur between pointer-down and the next paint.
        match hit {
            Hit::Item(id) if self.day_for(id).is_some() => Some(hit),
            Hit::Day(day) if self.has_pending(day) => Some(hit),
            Hit::Completed(day) if !self.completed(day).is_empty() => Some(hit),
            _ => None,
        }
    }

    /// Positive detents move toward the future. A Windows vertical mouse
    /// wheel delta of -120 is +1. High-resolution deltas may be fractional.
    pub fn wheel(&mut self, detents: f32, continuous: bool, now: i64) -> bool {
        if self.drag.is_some() {
            return false;
        }
        let consumed =
            self.travel
                .wheel(detents, continuous, now, self.view.range, self.style.motion);
        if consumed {
            if self.travel.running(now) {
                self.heights.hold(now);
            }
            self.vertical = 0.0;
            self.reveal_item = None;
            self.pending_day = None;
        }
        consumed
    }

    pub fn wheel_at(&mut self, x: f32, y: f32, detents: f32, continuous: bool, now: i64) -> bool {
        if self.view.vertical_thumb.is_some()
            && (self.view.vertical_track.contains(x, y)
                || self.view.thumb.is_none() && self.view.clip.contains(x, y))
        {
            return self.wheel_vertical(detents);
        }
        self.wheel(detents, continuous, now)
    }

    /// For an overflowing stack, keep the date and the opposite branch still.
    /// Negative steps inspect the upper rows, positive steps the lower rows.
    pub fn wheel_vertical(&mut self, steps: f32) -> bool {
        if !steps.is_finite() || self.drag.is_some() {
            return false;
        }
        let next = self.view.overflow.clamp(self.vertical + steps);
        let changed = next != self.vertical;
        self.vertical = next;
        self.reveal_item = None;
        changed
    }

    pub fn home(&mut self, now: i64) {
        self.cancel_drag();
        self.pending_day = None;
        self.reveal_item = None;
        self.vertical = 0.0;
        if self.travel.go(0.0, now, self.style.motion) {
            self.heights.hold(now);
        }
    }

    /// Pan to a stable item id only when it would otherwise be obscured.
    pub fn reveal(&mut self, id: i64, now: i64) -> bool {
        let Some(day) = self.day_for(id) else {
            return false;
        };
        self.reveal_day(day, now);
        self.reveal_item = Some(id);
        true
    }

    pub fn reveal_day(&mut self, day: NaiveDate, now: i64) -> bool {
        if self.calendar.day(day).is_none() {
            return false;
        }
        self.cancel_drag();
        self.reveal_item = None;
        if self.view.range.width <= 0.0 {
            self.pending_day = Some(day);
        } else {
            self.pending_day = None;
            let range = self.calendar.range(self.style, self.view.range.width);
            self.reveal_at(day, range, now, self.style.motion);
        }
        true
    }

    pub(super) fn reveal_at(&mut self, day: NaiveDate, range: Range, now: i64, motion: bool) {
        let Some(slot) = self.calendar.day(day) else {
            return;
        };
        let edge = self.style.edge();
        let left = range.x(slot.at, self.travel.target);
        let extent = slot.reach.max(range.step - edge);
        if left >= edge && left + extent <= range.width - edge {
            return;
        }
        let center = ((range.width - extent) * 0.5).max(edge);
        let shift = ((center - range.anchor) / range.step).round();
        let mut to = slot.at as f64 - f64::from(shift);
        if day >= self.calendar.today {
            to = to.max(0.0);
        }
        if self.travel.go(range.clamp(to), now, motion) {
            self.heights.hold(now);
        }
        self.vertical = 0.0;
    }

    /// Keyboard traversal uses occupied day nodes, never the decorative dots.
    /// At either edge the current date remains focused.
    pub fn step_day(
        &mut self,
        current: Option<NaiveDate>,
        direction: i32,
        now: i64,
    ) -> Option<NaiveDate> {
        let next = self.calendar.adjacent(current, direction)?;
        self.reveal_day(next, now);
        Some(next)
    }

    /// Call with pointer coordinates relative to the most recent frame. A
    /// true result means the caller should capture through release or cancel.
    pub fn press(&mut self, x: f32, y: f32, now: i64) -> bool {
        if self.drag.is_some() {
            return false;
        }
        let view = &self.view;
        let mut pos = view.pos;
        let mode = if let Some(thumb) = view.thumb.filter(|_| view.track.contains(x, y)) {
            let space = view.track.w - thumb.w;
            if (x < thumb.x || x > thumb.right()) && space > 0.0 {
                let ratio = ((x - view.track.x - 0.5 * thumb.w) / space).clamp(0.0, 1.0);
                pos = view.range.min + f64::from(ratio) * view.range.span();
            }
            self.travel.go(pos, now, false);
            self.heights.hold(now);
            Mode::Thumb
        } else if let Some(thumb) = view
            .vertical_thumb
            .filter(|_| view.vertical_track.contains(x, y))
        {
            let space = view.vertical_track.h - thumb.h;
            if (y < thumb.y || y > thumb.bottom()) && space > 0.0 {
                let ratio = ((y - view.vertical_track.y - 0.5 * thumb.h) / space).clamp(0.0, 1.0);
                self.vertical = view.overflow.min + ratio * view.overflow.span();
            }
            Mode::VerticalThumb
        } else if view.clip.contains(x, y) {
            let hit = self.hit(x, y);
            if hit.is_none() && view.range.span() == 0.0 && view.overflow.span() == 0.0 {
                return false;
            }
            Mode::Pressed(hit)
        } else {
            return false;
        };
        self.drag = Some(Drag {
            mode,
            x,
            y,
            pos,
            vertical: self.vertical,
        });
        true
    }

    pub fn drag(&mut self, x: f32, y: f32, now: i64) -> bool {
        if !x.is_finite() || !y.is_finite() {
            return false;
        }
        let Some(drag) = &mut self.drag else {
            return false;
        };
        let dx = x - drag.x;
        let dy = y - drag.y;
        let view = &self.view;
        if matches!(drag.mode, Mode::Pressed(_)) {
            if dx * dx + dy * dy < 16.0 {
                return false;
            }
            drag.mode = if dy.abs() > dx.abs() && view.overflow.span() > 0.0 {
                Mode::Vertical
            } else {
                self.heights.hold(now);
                Mode::Pan
            };
        }
        self.reveal_item = None;
        match drag.mode {
            Mode::Thumb => {
                let Some(thumb) = view.thumb else {
                    return false;
                };
                let span = (view.track.w - thumb.w).max(1.0);
                let offset = f64::from(dx / span) * view.range.span();
                self.vertical = 0.0;
                self.travel
                    .go(view.range.clamp(drag.pos + offset), now, false)
            }
            Mode::Pan => {
                let mut next = drag.pos - f64::from(dx / view.range.step.max(1.0));
                if drag.pos > 0.0 {
                    next = next.max(0.0);
                }
                self.vertical = 0.0;
                self.travel.go(view.range.clamp(next), now, false)
            }
            Mode::Vertical | Mode::VerticalThumb => {
                let delta = if matches!(drag.mode, Mode::VerticalThumb) {
                    let Some(thumb) = view.vertical_thumb else {
                        return false;
                    };
                    dy / (view.vertical_track.h - thumb.h).max(1.0) * view.overflow.span()
                } else {
                    -dy / (24.0 * self.style.font)
                };
                let next = view.overflow.clamp(drag.vertical + delta);
                let changed = self.vertical != next;
                self.vertical = next;
                changed
            }
            Mode::Pressed(_) => false,
        }
    }

    /// A drag never opens the item under the release point.
    pub fn release(&mut self, x: f32, y: f32, now: i64) -> Option<Hit> {
        self.drag(x, y, now);
        let drag = self.drag.take()?;
        match drag.mode {
            Mode::Pressed(Some(hit)) if self.hit(x, y) == Some(hit) => return Some(hit),
            Mode::Pan | Mode::Thumb => {
                let goal = self.view.range.clamp(self.travel.target.round());
                self.travel.go(goal, now, self.style.motion);
                if !self.travel.running(now) {
                    self.travel.arrival = Some(now);
                }
            }
            Mode::Vertical | Mode::VerticalThumb => self.vertical = self.vertical.round(),
            _ => {}
        }
        None
    }

    pub fn cancel_drag(&mut self) {
        if self.panning() {
            self.travel.arrival = None;
        }
        self.drag = None;
    }

    pub(super) fn panning(&self) -> bool {
        self.drag
            .is_some_and(|d| matches!(d.mode, Mode::Pan | Mode::Thumb))
    }
}
