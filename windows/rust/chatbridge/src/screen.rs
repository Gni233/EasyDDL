//! Physical-pixel geometry and the small set of bounded interactions that
//! both readers require. Test drivers implement this without a real desktop.
use crate::protocol::Scan;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Window {
    pub id: isize,
    pub pid: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub(crate) struct Point {
    pub x: i32,
    pub y: i32,
}

impl Point {
    pub const fn new(x: i32, y: i32) -> Self {
        Self { x, y }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub(crate) struct Rect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

impl Rect {
    pub const fn new(left: i32, top: i32, right: i32, bottom: i32) -> Self {
        Self {
            left,
            top,
            right,
            bottom,
        }
    }
    pub fn width(self) -> i32 {
        self.right.saturating_sub(self.left).max(0)
    }
    pub fn height(self) -> i32 {
        self.bottom.saturating_sub(self.top).max(0)
    }
    pub fn empty(self) -> bool {
        self.left >= self.right || self.top >= self.bottom
    }
    pub fn center(self) -> Point {
        Point::new(self.left + self.width() / 2, self.top + self.height() / 2)
    }
    pub fn contains(self, p: Point) -> bool {
        p.x >= self.left && p.x < self.right && p.y >= self.top && p.y < self.bottom
    }
    pub fn intersect(self, other: Self) -> Self {
        Self::new(
            self.left.max(other.left),
            self.top.max(other.top),
            self.right.min(other.right),
            self.bottom.min(other.bottom),
        )
    }
}

pub(crate) trait Desktop {
    fn bounds(&self, window: Window) -> Rect;
    fn search_window(&self) -> Option<Window>;
    fn check(&self, window: Window) -> Scan;
    fn focus(&self, window: Window) -> Scan;
    fn delay(&self, millis: u64) -> Scan;
    fn click(&self, window: Window, point: Point) -> Scan;
    fn scroll(&self, window: Window, point: Point, delta: i32) -> Scan;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clipping_on_negative_monitor_coordinates() {
        let area = Rect::new(-1800, -20, -1300, 700).intersect(Rect::new(-1600, 0, 600, 640));
        assert_eq!(area.center(), Point::new(-1450, 320));
        assert!(area.contains(Point::new(-1600, 0)));
        assert!(!area.contains(Point::new(-1300, 640)));
        assert!(area.intersect(Rect::new(0, 0, 100, 100)).empty());
    }
}
