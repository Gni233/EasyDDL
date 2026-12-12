use super::{ease_out, lerp, rect, Point, Rect};

/// Wheel ownership does not follow a changing layout. Only an actual pointer
/// displacement or a new interaction can choose a different target.
#[derive(Clone, Copy, Debug)]
pub struct Area {
    pub id: u32,
    pub rect: Rect,
    pub extent: f32,
    pub thumb: Option<Rect>,
    pub rail: Rect,
}
impl Area {
    pub fn new(id: u32, rect: Rect, extent: f32) -> Self {
        Self {
            id,
            rect,
            extent,
            thumb: None,
            rail: Rect::default(),
        }
    }
    pub fn max(&self) -> f32 {
        (self.extent - self.rect.h).max(0.)
    }
    pub fn locate(&mut self, offset: f32, hot: bool) {
        if self.max() < 0.75 || self.rect.h < 24.0 {
            return;
        }
        let r = self.rect;
        self.rail = rect(r.right() - 11., r.y + 4., 11., r.h - 8.);
        let bar = self.rail;
        let h = (r.h / self.extent * bar.h).clamp(32f32.min(bar.h), bar.h);
        let y = bar.y + (bar.h - h) * (offset / self.max()).clamp(0., 1.);
        let w = if hot { 6.0 } else { 3.5 };
        self.thumb = Some(rect(bar.cx() - w * 0.5, y, w, h));
    }
    pub fn from_pointer(&self, at: Point, bias: f32) -> f32 {
        let h = self.thumb.map(|t| t.h).unwrap_or(0.);
        ((at.y - self.rail.y - bias) / (self.rail.h - h).max(1.0) * self.max())
            .clamp(0., self.max())
    }
}
#[derive(Clone, Debug, Default)]
pub struct Scroll {
    pub offset: f32,
    to: f32,
    from: f32,
    started: i64,
    duration: i64,
    pub last_interaction: Option<i64>,
    jump: Option<f32>,
}
impl Scroll {
    pub fn animating(&self) -> bool {
        self.duration > 0
    }
    pub fn target(&self) -> f32 {
        self.to
    }
    pub fn top(&mut self) {
        self.set(0.);
        self.jump = None;
    }
    pub fn bottom(&mut self) {
        self.jump = Some(f32::MAX)
    }
    pub fn jump(&mut self, pos: f32) {
        self.jump = Some(pos.max(0.));
    }
    pub fn set(&mut self, offset: f32) {
        self.to = offset.max(0.);
        self.offset = self.to;
        self.duration = 0;
        self.jump = None;
    }
    pub fn bound(&mut self, max: f32) -> bool {
        let before = self.offset;
        let max = max.max(0.);
        if let Some(offset) = self.jump.take() {
            self.set(offset.min(max));
        }
        if self.offset > max || self.to > max {
            self.set(self.to.min(max));
        }
        (before - self.offset).abs() > 0.01
    }
    pub fn move_by(&mut self, pixels: f32, max: f32, now: i64, motion: bool) -> bool {
        self.advance(now);
        let next = (self.to + pixels).clamp(0.0, max);
        if self.to == next {
            return false;
        }
        self.last_interaction = Some(now);
        self.jump = None;
        if !motion || pixels.abs() < 12.0 {
            self.set(next);
            return true;
        }
        self.from = self.offset;
        self.to = next;
        self.started = now;
        self.duration = if pixels.abs() > 140. { 115 } else { 148 };
        true
    }
    pub fn advance(&mut self, now: i64) -> bool {
        if self.duration <= 0 {
            return false;
        }
        let f = (now - self.started) as f32 / self.duration as f32;
        if f >= 1.0 {
            self.set(self.to);
        } else {
            self.offset = lerp(self.from, self.to, ease_out(f));
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn burst_uses_destination_without_losing_events() {
        let mut s = Scroll::default();
        for i in 0..6 {
            s.move_by(72., 500., i * 17, true);
        }
        assert_eq!(s.to, 432.);
        s.advance(500);
        assert_eq!(s.offset, s.to);
        assert!(s.bound(98.));
        assert_eq!(s.offset, 98.);
        assert!(!s.animating());
        s.bottom();
        assert!(s.bound(340.));
        assert_eq!(s.offset, 340.);
    }
    #[test]
    fn thumb_matches_extents() {
        for h in [25., 70., 200., 800.] {
            let mut a = Area::new(1, rect(31., 4., 60., h), h * 3.);
            a.locate(h, true);
            let t = a.thumb.unwrap();
            let point = Point {
                x: t.cx(),
                y: t.cy(),
            };
            if h > 32. {
                assert!((a.from_pointer(point, t.h * 0.5) - h).abs() < 0.1);
            }
        }
    }
}
