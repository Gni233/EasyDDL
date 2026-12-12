//! Small immediate-mode layer for EasyDDL. Each frame publishes the same
//! clipped control map to mouse, keyboard, accessibility and UI tests.
mod icons;
mod input;
mod scroll;
mod widgets;
pub use easyddl_access::{Element, Role};
pub use easyddl_appearance::{blend, DeadlineStatus, Palette, Theme};
pub use easyddl_edits::{Edit, Kind};
pub use easyddl_frame::{Cursor, Point};
pub use easyddl_paint::{Align, Canvas, Rect, Size};
pub use icons::Icon;
pub use input::{Focus, Interaction, Layout, Target};
pub use scroll::{Area, Scroll};
use std::hash::{DefaultHasher, Hash, Hasher};
pub use widgets::{Scene, Tone, Visual};

pub const fn rect(x: f32, y: f32, w: f32, h: f32) -> Rect {
    Rect::new(x, y, w, h)
}
pub fn bounds(rect: Rect) -> (f32, f32, f32, f32) {
    (rect.x, rect.y, rect.w, rect.h)
}
pub fn inside(r: Rect, at: Point) -> bool {
    r.contains(at.x, at.y)
}
pub fn id_of(key: impl Hash) -> u32 {
    let mut h = DefaultHasher::new();
    key.hash(&mut h);
    // Leave the lower address range for native input fields.
    (h.finish() as u32 & 0x3fff_ffff) | 0x4000_0000
}
pub fn ease_out(v: f32) -> f32 {
    1.0 - (1.0 - v.clamp(0.0, 1.0)).powi(3)
}
pub fn lerp(a: f32, b: f32, v: f32) -> f32 {
    a + (b - a) * v
}
