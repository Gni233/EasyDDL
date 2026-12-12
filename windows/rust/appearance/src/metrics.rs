//! Shared logical sizes. Scale once for DPI in the native renderer.

pub const SPACING_SMALL: i32 = 8;
pub const SPACING_MEDIUM: i32 = 12;
pub const SPACING_LARGE: i32 = 16;
pub const CONTROL_RADIUS: i32 = 6;
pub const BUTTON_RADIUS: i32 = 8;
pub const CARD_RADIUS: i32 = 10;
pub const DEADLINE_CARD_RADIUS: i32 = CARD_RADIUS;
pub const COMPOSER_RADIUS: i32 = 18;

pub const SUPPORTING_TEXT_SIZE: i32 = 12;
pub const BODY_TEXT_SIZE: i32 = 14;
pub const ITEM_TITLE_SIZE: i32 = 15;
pub const ITEM_TITLE_WEIGHT: i32 = 600;
pub const DETAIL_TITLE_SIZE: i32 = 24;
pub const DETAIL_TITLE_WEIGHT: i32 = 650;
pub const DEADLINE_TIME_SIZE: i32 = 22;
pub const DEADLINE_TIME_WEIGHT: i32 = 650;

pub const CAPTION_SIZE: i32 = SUPPORTING_TEXT_SIZE;
pub const SECTION_SIZE: i32 = BODY_TEXT_SIZE;
pub const BODY_SIZE: i32 = 15;
pub const PAGE_TITLE_SIZE: i32 = DETAIL_TITLE_SIZE;
pub const DEADLINE_PADDING_HORIZONTAL: i32 = 14;
pub const DEADLINE_PADDING_VERTICAL: i32 = 10;
pub const MOTION_MILLIS: i32 = 180;
pub const MIN_TOUCH_TARGET_DP: i32 = 48;

pub fn reveal_progress(elapsed_fraction: f64) -> f64 {
    1.0 - (1.0 - elapsed_fraction.clamp(0.0, 1.0)).powi(3)
}

pub fn timeline_date_scale(marker: i32, today: i32, scroll: i32, viewport: i32) -> f32 {
    if viewport <= 0 {
        return 1.0;
    }
    let (marker, today, scroll, viewport) =
        (marker as f64, today as f64, scroll as f64, viewport as f64);
    if marker < today {
        return (1.06 - 0.21 * ((today - marker) / viewport).min(1.0)) as f32;
    }
    let anchor = (today - scroll).clamp(0.0, viewport - 1.0);
    let across = ((marker - scroll - anchor) / (viewport - anchor)).clamp(0.0, 1.0);
    (1.06 - 0.17 * across) as f32
}
