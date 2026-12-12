use windows::Win32::Graphics::Direct2D::{Common::D2D_RECT_F, D2D1_ROUNDED_RECT};

/// Position and extent in device-independent pixels. Right/bottom are exclusive.
#[derive(Clone, Copy, Default, Debug, PartialEq)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}
impl Rect {
    pub const fn new(x: f32, y: f32, w: f32, h: f32) -> Self {
        Self { x, y, w, h }
    }
    pub fn right(self) -> f32 {
        self.x + self.w
    }
    pub fn bottom(self) -> f32 {
        self.y + self.h
    }
    pub fn cx(self) -> f32 {
        self.x + self.w * 0.5
    }
    pub fn cy(self) -> f32 {
        self.y + self.h * 0.5
    }
    pub fn contains(self, x: f32, y: f32) -> bool {
        self.x <= x && x < self.right() && self.y <= y && y < self.bottom()
    }
    pub fn inset(self, dx: f32, dy: f32) -> Self {
        Self::new(
            self.x + dx,
            self.y + dy,
            (self.w - 2.0 * dx).max(0.0),
            (self.h - 2.0 * dy).max(0.0),
        )
    }
    pub fn shift(self, dx: f32, dy: f32) -> Self {
        Self::new(self.x + dx, self.y + dy, self.w, self.h)
    }
    pub fn intersect(self, other: Rect) -> Self {
        let x = self.x.max(other.x);
        let y = self.y.max(other.y);
        let w = self.right().min(other.right()) - x;
        let h = self.bottom().min(other.bottom()) - y;
        if w > 0.0 && h > 0.0 {
            Self::new(x, y, w, h)
        } else {
            Self::new(x, y, 0.0, 0.0)
        }
    }
    pub(crate) fn valid(self) -> bool {
        self.w > 0.0 && self.h > 0.0 && self.right().is_finite() && self.bottom().is_finite()
    }
    pub(crate) fn bits(self) -> [u32; 4] {
        [self.x, self.y, self.w, self.h].map(f32::to_bits)
    }
    pub(crate) fn snapped(self, scale: f32) -> Self {
        if !self.valid() {
            return Self::default();
        }
        let x = snap(self.x, scale);
        let y = snap(self.y, scale);
        Self::new(
            x,
            y,
            snap(self.right(), scale) - x,
            snap(self.bottom(), scale) - y,
        )
    }
    pub(crate) fn raw(self) -> D2D_RECT_F {
        D2D_RECT_F {
            left: self.x,
            top: self.y,
            right: self.right(),
            bottom: self.bottom(),
        }
    }
    pub(crate) fn rounded(self, radius: f32) -> D2D1_ROUNDED_RECT {
        let r = radius.max(0.0).min(self.w.min(self.h) * 0.5);
        D2D1_ROUNDED_RECT {
            rect: self.raw(),
            radiusX: r,
            radiusY: r,
        }
    }
}
pub(crate) fn snap(x: f32, scale: f32) -> f32 {
    (x * scale).round() / scale
}

#[derive(Clone, Copy, Default, Debug, PartialEq)]
pub struct Size {
    pub w: f32,
    pub h: f32,
}

#[derive(Clone, Copy, Default, Debug, PartialEq, Eq, Hash)]
pub enum Align {
    #[default]
    Left,
    Center,
    Right,
}
