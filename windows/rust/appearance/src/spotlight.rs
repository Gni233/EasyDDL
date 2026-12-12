//! Logical geometry for the first-use guide. The actual target continues to
//! define the hit region. The halo and gradient are purely visual.

pub const HEADING: &str = "把作业放上时间轴";
pub const EXPLANATION: &str = "登录后，自动汇入本学期的作业和截止时间";
pub const CONNECT: &str = "连接国科大在线";
pub const DEMO: &str = "先看示例";
pub const SKIP: &str = "跳过引导";
pub const ENTRY_MS: i32 = 460;
pub const STAGE_MS: i32 = 220;
pub const STOPS: [f32; 7] = [0.0, 0.42, 0.53, 0.62, 0.75, 0.89, 1.0];
pub const RADIUS: i32 = 10;
pub const PADDING_MIN: i32 = 6;
pub const PADDING_MAX: i32 = 10;
pub const GAP: i32 = 12;

pub fn opacity(dark: bool) -> [u8; 7] {
    if dark {
        [0, 0, 12, 53, 119, 176, 197]
    } else {
        [0, 0, 10, 38, 84, 125, 142]
    }
}

pub fn grey(dark: bool) -> u32 {
    if dark {
        0x030303
    } else {
        0x343434
    }
}

pub fn opening(width: f32, height: f32, fraction: f32) -> f32 {
    let diameter = width.hypot(height);
    let settled = (width * 0.69).min(height * 0.66).clamp(294.0, 455.0);
    let left = 1.0 - fraction.clamp(0.0, 1.0);
    settled + (diameter * 1.12 - settled).max(0.0) * left.powi(3)
}

pub fn target(width: f32, height: f32) -> f32 {
    (width.clamp(0.0, 240.0).hypot(height.clamp(0.0, 100.0)) * 1.08).max(68.0)
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Rect {
    pub x: i32,
    pub y: i32,
    pub width: i32,
    pub height: i32,
}

impl Rect {
    pub fn new(x: i32, y: i32, width: i32, height: i32) -> Self {
        Self {
            x,
            y,
            width: width.max(0),
            height: height.max(0),
        }
    }

    pub fn right(self) -> i32 {
        self.x.saturating_add(self.width)
    }

    pub fn bottom(self) -> i32 {
        self.y.saturating_add(self.height)
    }

    pub fn center_x(self) -> i32 {
        self.x.saturating_add(self.width / 2)
    }

    pub fn center_y(self) -> i32 {
        self.y.saturating_add(self.height / 2)
    }

    pub fn contains(self, x: i32, y: i32) -> bool {
        x >= self.x && x < self.right() && y >= self.y && y < self.bottom()
    }

    pub fn intersects(self, other: Self) -> bool {
        self.overlap(other) > 0
    }

    fn overlap(self, other: Self) -> i64 {
        let w = self
            .right()
            .min(other.right())
            .saturating_sub(self.x.max(other.x));
        let h = self
            .bottom()
            .min(other.bottom())
            .saturating_sub(self.y.max(other.y));
        i64::from(w.max(0)) * i64::from(h.max(0))
    }

    pub fn inflate(self, amount: i32) -> Self {
        let extra = amount.saturating_mul(2);
        Self::new(
            self.x.saturating_sub(amount),
            self.y.saturating_sub(amount),
            self.width.saturating_add(extra),
            self.height.saturating_add(extra),
        )
    }

    pub fn clamp(self, bounds: Self) -> Self {
        let width = self.width.min(bounds.width).max(0);
        let height = self.height.min(bounds.height).max(0);
        let x = self
            .x
            .min(bounds.right().saturating_sub(width))
            .max(bounds.x);
        let y = self
            .y
            .min(bounds.bottom().saturating_sub(height))
            .max(bounds.y);
        Self::new(x, y, width, height)
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Layout {
    pub hole: Rect,
    pub card: Rect,
    pub above: bool,
}

pub fn padding(target: Rect) -> i32 {
    let scaled = (target.width.max(target.height) as f32 * 0.06).round() as i32;
    scaled.clamp(PADDING_MIN, PADDING_MAX)
}

pub fn hole(target: Rect, width: i32, height: i32) -> Rect {
    target
        .inflate(padding(target))
        .clamp(Rect::new(0, 0, width, height))
}

pub fn lerp(from: Rect, to: Rect, fraction: f64) -> Rect {
    let t = fraction.clamp(0.0, 1.0);
    let interpolate =
        |start: i32, end: i32| (f64::from(start) * (1.0 - t) + f64::from(end) * t).round() as i32;
    Rect::new(
        interpolate(from.x, to.x),
        interpolate(from.y, to.y),
        interpolate(from.width, to.width),
        interpolate(from.height, to.height),
    )
}

/// Prefer above, below, then alongside the real target. When there is no
/// non-overlapping position, minimize overlap and keep the card on screen.
pub fn place(
    target: Rect,
    width: i32,
    height: i32,
    safe: Rect,
    card_width: i32,
    card_height: i32,
) -> Layout {
    let bounds = Rect::new(0, 0, width, height);
    let safe = safe.clamp(bounds);
    let hole = hole(target.clamp(bounds), width, height);
    let w = card_width.clamp(0, safe.width);
    let h = card_height.clamp(0, safe.height);
    let x = hole.center_x() - w / 2;
    let y = hole.center_y() - h / 2;
    let candidates = [
        (x, hole.y.saturating_sub(GAP).saturating_sub(h), true),
        (x, hole.bottom().saturating_add(GAP), false),
        (hole.x.saturating_sub(GAP).saturating_sub(w), y, false),
        (hole.right().saturating_add(GAP), y, false),
        (x, safe.bottom() - h, false),
        (x, safe.y, false),
    ];
    let mut best = Layout {
        hole,
        card: Rect::new(x, y, w, h).clamp(safe),
        above: false,
    };
    let mut least_overlap = i64::MAX;
    for (x, y, above) in candidates {
        let card = Rect::new(x, y, w, h).clamp(safe);
        let overlap = card.overlap(hole);
        if overlap < least_overlap {
            best = Layout { hole, card, above };
            least_overlap = overlap;
            if overlap == 0 {
                break;
            }
        }
    }
    best
}
