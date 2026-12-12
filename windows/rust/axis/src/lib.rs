//! Layout and input for the native Windows agenda timeline.
//!
//! Keep one [Axis] per view. Refresh its data when the agenda changes, then use
//! [Axis::frame] to get a drawing plan in local, DPI-independent coordinates.
//! The same plan supplies the pointer targets, even while the axis is moving.
//! Times for input and animation are milliseconds on the same monotonic clock.
//! Agenda data preparation uses Unix milliseconds.

mod calendar;
mod data;
mod input;
mod layout;
mod motion;

use calendar::Calendar;
pub use chrono::NaiveDate;
pub use easyddl_domain::DeadlineStatus;
use input::{Drag, Viewport};
use layout::{Heights, Style};
use motion::Travel;

/// A resolved item. Pending items keep their agenda order within each day.
/// Completed items form a separate, clickable trace under the date.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    pub id: i64,
    pub day: NaiveDate,
    pub title: String,
    pub caption: String,
    pub status: DeadlineStatus,
    pub historical: bool,
    pub completed: bool,
}

impl Entry {
    pub fn with_action(mut self, action: &str) -> Self {
        let action = action.trim();
        if !action.is_empty() && !self.completed && !self.historical {
            self.caption = format!("{action} · {}", self.caption);
        }
        self
    }
}

/// Selection and the explicit day filter are independent. Opening an item does
/// not change a day filter. Missing item references never select a nearby item.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Focus {
    pub selected: Option<i64>,
    pub nearest: Option<i64>,
    pub filter: Option<NaiveDate>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Hit {
    Item(i64),
    Day(NaiveDate),
    Completed(NaiveDate),
}

/// A lightweight return point for search, updates and recovered results.
/// It stores a calendar day and fraction, so a refreshed history can have a
/// different number of dates without moving the reader to a different day.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Position {
    anchor: Option<(NaiveDate, f64)>,
    vertical: f32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

impl Rect {
    pub fn new(x: f32, y: f32, w: f32, h: f32) -> Self {
        Self {
            x,
            y,
            w: w.max(0.0),
            h: h.max(0.0),
        }
    }

    pub fn right(self) -> f32 {
        self.x + self.w
    }
    pub fn bottom(self) -> f32 {
        self.y + self.h
    }
    pub fn cx(self) -> f32 {
        self.x + 0.5 * self.w
    }
    pub fn cy(self) -> f32 {
        self.y + 0.5 * self.h
    }

    pub fn contains(self, x: f32, y: f32) -> bool {
        x >= self.x && x < self.right() && y >= self.y && y < self.bottom()
    }
}

/// The dot is at `(x, frame.y)`. Draw the stem vertically to `stem_end`.
/// Empty bounds omit a label at the viewport edge, never a partial date.
#[derive(Clone, Debug)]
pub struct Node {
    pub day: NaiveDate,
    pub x: f32,
    pub radius: f32,
    pub stem_end: f32,
    pub label_size: f32,
    pub today: bool,
    pub past: bool,
    pub above: bool,
    pub selected: bool,
    pub nearest: bool,
    pub filtered: bool,
    pub historical: bool,
    pub status: Option<DeadlineStatus>,
    pub label: String,
    pub completed: String,
    pub label_bounds: Rect,
    pub completed_bounds: Rect,
    pub count: usize,
}

/// Bounds are ready for left-aligned, vertically centered, single-line text.
/// Only titles, captions and history traces may need an ellipsis.
#[derive(Clone, Debug)]
pub struct Row {
    pub id: i64,
    pub day: NaiveDate,
    pub title: String,
    pub caption: String,
    pub bounds: Rect,
    pub title_bounds: Rect,
    pub caption_bounds: Rect,
    pub mark_x: f32,
    pub mark_y: f32,
    pub status: DeadlineStatus,
    pub historical: bool,
    pub selected: bool,
}

/// Clip the line, dots, nodes and rows to `clip`. The part of the line before
/// `history_end` is dashed history. `dots` are empty future days, at y = `y`.
/// Scroll thumbs are outside the content clip.
#[derive(Clone, Debug, Default)]
pub struct Frame {
    pub height: f32,
    pub y: f32,
    pub history_end: f32,
    pub step: f32,
    pub title_size: f32,
    pub caption_size: f32,
    pub clip: Rect,
    pub nodes: Vec<Node>,
    pub rows: Vec<Row>,
    pub dots: Vec<f32>,
    pub track: Rect,
    pub thumb: Option<Rect>,
    pub vertical_track: Rect,
    pub vertical_thumb: Option<Rect>,
    pub animating: bool,
}

impl Frame {
    pub fn today_visible(&self) -> bool {
        self.nodes.iter().any(|n| n.today)
    }
}

/// Persistent layout, pointer capture and motion state. No UI or timer handles.
#[derive(Debug, Default)]
pub struct Axis {
    calendar: Calendar,
    style: Style,
    travel: Travel,
    heights: Heights,
    view: Viewport,
    drag: Option<Drag>,
    // The center (zero) shows the rows nearest to the line on both sides.
    vertical: f32,
    reveal_item: Option<i64>,
    pending_day: Option<NaiveDate>,
}

impl Axis {
    pub fn set_items(&mut self, today: NaiveDate, entries: impl IntoIterator<Item = Entry>) {
        let next = Calendar::new(today, entries);
        if next.is_empty() {
            self.calendar = next;
            self.view = Viewport::default();
            self.drag = None;
            self.travel = Travel::default();
            self.heights = Heights::default();
            self.vertical = 0.0;
            self.reveal_item = None;
            self.pending_day = None;
            return;
        }
        if !self.calendar.is_empty() && !self.calendar.same_history(&next) {
            let width = self.view.range.width;
            self.travel.remap(|p| {
                let anchor = self.calendar.capture(p, self.style, width);
                next.resolve(anchor, self.style, width)
            });
            self.drag = None;
        }
        self.calendar = next;
        self.calendar.measure(self.style, layout::estimate);
    }

    /// Optional exact font metrics. Call after changing data or typography,
    /// outside the animation loop. Widths are in logical pixels.
    pub fn measure_text(&mut self, measure: impl FnMut(&str, f32, bool) -> f32) {
        self.calendar.measure(self.style, measure);
    }

    /// InterfaceStyle percentages. DPI conversion belongs to the painter.
    pub fn set_style(&mut self, text: i32, spacing: i32, motion: bool) {
        let style = Style::new(text, spacing, motion);
        if self.style.font != style.font || self.style.gap != style.gap {
            self.calendar.measure(style, layout::estimate);
            self.drag = None;
        }
        self.style = style;
        self.set_motion(motion);
    }

    pub fn set_motion(&mut self, enabled: bool) {
        self.style.motion = enabled;
        if !enabled {
            self.travel.finish();
            self.heights.finish();
        }
    }

    pub fn day_for(&self, id: i64) -> Option<NaiveDate> {
        self.calendar.locate(id).map(|(slot, _)| slot.day)
    }

    pub fn has_pending(&self, day: NaiveDate) -> bool {
        self.calendar.day(day).is_some_and(|s| !s.rows.is_empty())
    }

    pub fn completed(&self, day: NaiveDate) -> &[i64] {
        self.calendar.day(day).map_or(&[], |s| &s.done)
    }

    /// Retain the user's intended destination if a scroll is still moving.
    pub fn position(&self) -> Position {
        Position {
            anchor: self
                .calendar
                .capture(self.travel.target, self.style, self.view.range.width),
            vertical: self.vertical,
        }
    }

    /// Restore the prior context after loading its items, before the next paint.
    pub fn restore(&mut self, position: Position) {
        let offset = self
            .calendar
            .resolve(position.anchor, self.style, self.view.range.width);
        self.travel = Travel::at(offset);
        self.vertical = position.vertical;
        self.heights = Heights::default();
        self.pending_day = None;
        self.reveal_item = None;
        self.drag = None;
    }
}
