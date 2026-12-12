use crate::calendar::{Branch, Range, Slot};
use crate::input::{Overflow, Viewport};
use crate::{Axis, Focus, Frame, Node, Rect, Row};

const BAR: f32 = 10.0;
const SETTLE_MS: i64 = 180;

#[derive(Clone, Copy, Debug)]
pub(super) struct Style {
    pub font: f32,
    pub gap: f32,
    pub motion: bool,
}

impl Default for Style {
    fn default() -> Self {
        Self::new(100, 100, true)
    }
}

impl Style {
    pub fn new(text: i32, spacing: i32, motion: bool) -> Self {
        Self {
            font: text.clamp(90, 120) as f32 / 100.0,
            gap: spacing.clamp(75, 130) as f32 / 100.0,
            motion,
        }
    }

    pub fn step(self) -> f32 {
        (84.0 * self.font.max(1.0)).ceil()
    }
    pub fn edge(self) -> f32 {
        13.0 * self.gap
    }
    pub fn title_size(self) -> f32 {
        13.0 * self.font
    }
    pub fn caption_size(self) -> f32 {
        12.0 * self.font
    }
    pub fn mark_space(self) -> f32 {
        12.0 * self.font
    }
    pub fn text_offset(self) -> f32 {
        7.0 * self.gap
    }
    fn band(self) -> f32 {
        (22.0 * self.font).ceil()
    }
    fn inset(self) -> f32 {
        self.band() + 5.0 * self.gap
    }
    fn normal(self) -> f32 {
        (32.0 * self.font + 4.0 * self.gap).round()
    }
    fn compact(self) -> f32 {
        (20.0 * self.font + 4.0 * self.gap).round()
    }
}

/// Conservative fallback for layout before native font metrics are available.
pub(super) fn estimate(text: &str, size: f32, bold: bool) -> f32 {
    let em = text
        .chars()
        .map(|c| match c {
            ' ' | '.' | ':' | 'i' | 'l' | '!' => 0.34,
            'W' | 'M' | '@' => 0.95,
            '0'..='9' => 0.60,
            _ if c.is_ascii() => 0.63,
            _ => 1.0,
        })
        .sum::<f32>();
    size * em * if bold { 1.03 } else { 1.0 }
}

#[derive(Clone, Copy, Debug, Default)]
struct Counts {
    up: usize,
    down: usize,
}

impl Counts {
    fn total(self) -> usize {
        self.up + self.down
    }

    /// Both sides keep at least their nearest item when space is tight.
    fn limited(self, capacity: usize) -> Self {
        if capacity >= self.total() {
            return self;
        }
        if capacity < 2 {
            let up = capacity.min(self.up);
            return Self {
                up,
                down: capacity - up,
            };
        }
        let fraction = self.up as f64 / self.total() as f64;
        let up = ((fraction * capacity as f64).round() as usize)
            .clamp(self.up.min(1), capacity - self.down.min(1));
        Self {
            up,
            down: capacity - up,
        }
    }

    fn visible(slots: &[Slot], range: Range, position: f64) -> Self {
        let mut rows = Self::default();
        for slot in slots {
            if range.x(slot.at, position) + slot.reach <= 0.0 {
                continue;
            }
            let side = if slot.above {
                &mut rows.up
            } else {
                &mut rows.down
            };
            *side = (*side).max(slot.rows.len());
        }
        rows
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
struct Profile {
    up: f32,
    down: f32,
    row: f32,
}

impl Profile {
    fn fit(rows: Counts, style: Style, max_height: f32) -> Self {
        let space = (max_height - BAR - 2.0 * style.inset()).max(0.0);
        let row = if rows.total() as f32 * style.normal() > space {
            style.compact()
        } else {
            style.normal()
        };
        let shown = rows.limited((space / row).floor() as usize);
        Self {
            up: shown.up as f32 * row,
            down: shown.down as f32 * row,
            row,
        }
    }

    fn mix(self, other: Self, t: f32) -> Self {
        Self {
            up: self.up + (other.up - self.up) * t,
            down: self.down + (other.down - self.down) * t,
            row: self.row + (other.row - self.row) * t,
        }
    }

    fn capacity(self) -> Counts {
        let count = |space: f32| ((space / self.row - 0.0001).ceil().max(0.0)) as usize;
        Counts {
            up: count(self.up),
            down: count(self.down),
        }
    }
}

/// Axis position and available space on each side animate together. Retarget
/// from the interpolated profile, so a resize or second scroll cannot jump.
#[derive(Debug, Default)]
pub(super) struct Heights {
    from: Profile,
    target: Profile,
    start: Option<i64>,
}

impl Heights {
    /// Stop resizing for a branch the user is already scrolling away from.
    /// The next viewport will settle from the currently displayed height.
    pub fn hold(&mut self, now: i64) {
        if self.running(now) {
            self.target = self.sample(now);
            self.finish();
        }
    }

    pub fn finish(&mut self) {
        self.from = self.target;
        self.start = None;
    }

    fn running(&self, now: i64) -> bool {
        self.start
            .is_some_and(|start| now.saturating_sub(start) < SETTLE_MS)
    }

    fn sample(&self, now: i64) -> Profile {
        let Some(start) = self.start else {
            return self.target;
        };
        let t = (now.saturating_sub(start) as f32 / SETTLE_MS as f32).clamp(0.0, 1.0);
        if t >= 1.0 {
            return self.target;
        }
        self.from.mix(self.target, t * t * (3.0 - 2.0 * t))
    }

    fn update(&mut self, target: Profile, start: i64, motion: bool) {
        if target == self.target {
            return;
        }
        self.from = self.sample(start);
        self.target = target;
        if self.from.row == 0.0 || !motion {
            self.finish();
        } else {
            self.start = Some(start);
        }
    }
}

impl Axis {
    /// Return just the rows and dots intersecting this horizontal viewport.
    /// max_height is a hard ceiling, not the window height. A ceiling of at
    /// least 145 px accommodates the date band and one row on each side.
    pub fn frame(&mut self, width: f32, max_height: f32, now: i64, focus: Focus) -> Frame {
        if self.calendar.is_empty()
            || !width.is_finite()
            || !max_height.is_finite()
            || width <= BAR
            || max_height <= BAR
        {
            self.view = Viewport::default();
            return Frame::default();
        }
        // WM_SIZE represents the client width with an unsigned 16-bit word.
        // Never let a corrupt dimension allocate a calendar-sized dot list.
        let width = width.min(u16::MAX as f32);
        let style = self.style;
        // A fixed gutter avoids a loop where the overflow bar removes the
        // same edge branch that caused the bar to appear.
        let range = self.calendar.range(style, width - BAR);
        self.travel.restrict(range);
        if let Some(day) = self.pending_day.take() {
            self.reveal_at(day, range, now, false);
        }
        let pos = self.travel.position(now);
        let slots = self.calendar.visible(range, pos);
        let counts = Counts::visible(slots, range, pos);
        let target = Profile::fit(counts, style, max_height);
        let moving = self.travel.running(now) || self.panning();
        if !moving || self.heights.target.row == 0.0 {
            let start = self.travel.arrival.take().unwrap_or(now);
            self.heights.update(target, start, style.motion);
        }
        let profile = self.heights.sample(now);
        let height = (profile.up + profile.down + 2.0 * style.inset() + BAR).min(max_height);
        let clip = Rect::new(0.0, 0.0, range.width, height - BAR);
        let inset = style.inset().min(clip.h * 0.5);
        let y = (inset + profile.up).min(clip.h - inset);
        let capacity = profile.capacity();
        // A branch entering a growing viewport can be partially visible for
        // a few frames. Do not flash a scrollbar for that temporary state.
        let overflow = if target.capacity().total() < counts.total() {
            Overflow {
                min: -(counts.up.saturating_sub(capacity.up) as f32),
                max: counts.down.saturating_sub(capacity.down) as f32,
            }
        } else {
            Overflow::default()
        };
        if !moving {
            if let Some((slot, Some(index))) =
                self.reveal_item.and_then(|id| self.calendar.locate(id))
            {
                let shown = if slot.above {
                    capacity.up
                } else {
                    capacity.down
                };
                let direction = if slot.above { -1.0 } else { 1.0 };
                let scroll = (self.vertical * direction).max(0.0);
                let start = (index + 1).saturating_sub(shown) as f32;
                self.vertical = direction * scroll.clamp(start.min(index as f32), index as f32);
            }
            if !self.heights.running(now) {
                self.reveal_item = None;
            }
        }
        self.vertical = self.vertical.clamp(overflow.min, overflow.max);
        let mut frame = Frame {
            height,
            y,
            history_end: range.x(0, pos).clamp(0.0, range.width),
            step: range.step,
            title_size: style.title_size(),
            caption_size: style.caption_size(),
            clip,
            track: Rect::new(0.0, clip.bottom(), clip.w, BAR),
            vertical_track: Rect::new(clip.right(), 0.0, BAR, clip.h),
            animating: self.travel.running(now) || self.heights.running(now),
            ..Frame::default()
        };
        frame.thumb = horizontal_thumb(frame.track, range, pos);
        frame.vertical_thumb = vertical_thumb(
            frame.vertical_track,
            overflow,
            counts.total(),
            self.vertical,
        );
        frame.add_dots(slots, range, pos);
        let selected = focus.selected.and_then(|id| self.day_for(id));
        let nearest = focus.nearest.and_then(|id| self.day_for(id));
        for slot in slots {
            let x = range.x(slot.at, pos);
            if x + slot.reach.max(range.step) <= 0.0 {
                continue;
            }
            let (space, direction) = if slot.above {
                (capacity.up, -1.0)
            } else {
                (capacity.down, 1.0)
            };
            let skip = ((self.vertical * direction).max(0.0).round() as usize)
                .min(slot.rows.len().saturating_sub(space));
            let mut stem_end = y;
            for (i, row) in slot.rows.iter().skip(skip).take(space).enumerate() {
                let distance = style.band() + profile.row * (i as f32 + 0.5);
                let top = y + direction * distance - profile.row * 0.5;
                let item = layout_row(row, style, x, top, profile.row, focus.selected);
                stem_end = item.title_bounds.cy();
                if item.bounds.right() > 0.0
                    && item.bounds.x < clip.w
                    && item.bounds.bottom() > 0.0
                    && item.bounds.y < clip.h
                {
                    frame.rows.push(item);
                }
            }
            if x < 0.0 {
                continue;
            }
            let today = slot.at == 0;
            let filtered = !slot.rows.is_empty() && focus.filter == Some(slot.day);
            let selected = selected == Some(slot.day);
            let radius = if today || filtered {
                5.0
            } else if slot.rows.is_empty() {
                3.0
            } else {
                4.0
            };
            let (label_bounds, label_size) = frame.label(slot, style, x, self.calendar.label_scale);
            let completed_bounds = if !slot.done.is_empty() && y + style.band() <= clip.h {
                let left = x + style.text_offset() + 1.0;
                Rect::new(
                    left,
                    y + 2.0,
                    (x + range.step - 9.0).min(clip.w) - left,
                    style.band() - 2.0,
                )
            } else {
                Rect::default()
            };
            frame.nodes.push(Node {
                day: slot.day,
                x,
                radius,
                stem_end,
                label_size,
                today,
                past: slot.at < 0,
                above: slot.above,
                selected,
                nearest: !selected && nearest == Some(slot.day),
                filtered,
                historical: slot.historical && slot.active(),
                status: slot.status,
                label: slot.label.clone(),
                completed: slot.trace.clone(),
                label_bounds,
                completed_bounds,
                count: slot.rows.len(),
            });
        }
        self.view.record(&frame, range, pos, overflow);
        frame
    }
}

impl Frame {
    fn add_dots(&mut self, slots: &[Slot], range: Range, position: f64) {
        let step = range.step as f64;
        let first = (position - range.anchor as f64 / step).ceil().max(1.0) as i64;
        let last = (position + (range.width - range.anchor) as f64 / step).floor() as i64;
        let mut next = slots
            .iter()
            .map(|s| s.at)
            .skip_while(|&at| at < first)
            .peekable();
        for day in first..=last {
            if next.peek() == Some(&day) {
                next.next();
                continue;
            }
            let x = range.x(day, position);
            if x >= 2.0 && x <= self.clip.w - 2.0 {
                self.dots.push(x);
            }
        }
    }

    fn label(&self, slot: &Slot, style: Style, x: f32, scale: f32) -> (Rect, f32) {
        // Continuous falloff by actual distance from today. Scrolling never
        // makes another label acquire today's prominence.
        let days = slot.at.unsigned_abs() as f32;
        let window = (self.clip.w / self.step).max(1.0);
        let size = (12.0 + 2.0 * window / (window + 2.0 * days)) * style.font * scale;
        let width = (slot.label_width * (size / (14.0 * style.font)))
            .ceil()
            .min(self.step - 18.0);
        let top = self.y - style.band();
        if top < 0.0 {
            return (Rect::default(), size);
        }
        let height = style.band() - 1.5;
        if x + 9.0 + width <= self.clip.w {
            return (Rect::new(x + 9.0, top, width, height), size);
        }
        // At the trailing edge borrow the gap to the left of the dot. A
        // dense future sequence still has room below the line because only
        // past and present dates can have completed traces.
        let left = x - 9.0 - width;
        let previous = self.nodes.last();
        if left >= 0.0 && previous.is_none_or(|n| left >= n.label_bounds.right() + 3.0) {
            return (Rect::new(left, top, width, height), size);
        }
        if left >= 0.0
            && self.y + style.band() <= self.clip.h
            && previous.is_none_or(|n| left >= n.completed_bounds.right() + 3.0)
        {
            return (Rect::new(left, self.y + 1.5, width, height), size);
        }
        (Rect::default(), size)
    }
}

fn layout_row(
    row: &Branch,
    style: Style,
    x: f32,
    top: f32,
    height: f32,
    selected: Option<i64>,
) -> Row {
    let item = &row.entry;
    let bounds = Rect::new(
        x + style.text_offset(),
        top,
        row.width,
        height - 2.0 * style.gap,
    );
    let single = height < 32.0 * style.font;
    let mark = style.mark_space();
    let (title_bounds, caption_bounds, caption) = if single {
        let width = row.short_width.min(80.0 * style.font).min(bounds.w * 0.57);
        let title = Rect::new(bounds.x, top, bounds.w - width - mark - 4.0, bounds.h);
        let caption = Rect::new(bounds.right() - width, top, width, bounds.h);
        (title, caption, row.short_caption())
    } else {
        let middle = bounds.h * 0.52;
        let title = Rect::new(bounds.x, top, bounds.w, middle);
        let caption = Rect::new(
            bounds.x + mark,
            top + middle,
            bounds.w - mark,
            bounds.h - middle,
        );
        (title, caption, item.caption.as_str())
    };
    Row {
        id: item.id,
        day: item.day,
        title: item.title.clone(),
        caption: caption.to_owned(),
        bounds,
        title_bounds,
        caption_bounds,
        mark_x: caption_bounds.x - mark + 3.0,
        mark_y: caption_bounds.cy(),
        status: item.status,
        historical: item.historical,
        selected: selected == Some(item.id),
    }
}

fn horizontal_thumb(track: Rect, range: Range, position: f64) -> Option<Rect> {
    if range.span() <= 0.0 {
        return None;
    }
    let total = track.w as f64 + range.span() * range.step as f64;
    let w = ((track.w as f64).powi(2) / total) as f32;
    let w = w.max(32.0).min(track.w);
    let progress = ((position - range.min) / range.span()) as f32;
    Some(Rect::new(
        track.x + (track.w - w) * progress,
        track.cy() - 2.0,
        w,
        4.0,
    ))
}

fn vertical_thumb(track: Rect, overflow: Overflow, total: usize, offset: f32) -> Option<Rect> {
    let span = overflow.max - overflow.min;
    if span <= 0.0 || total == 0 {
        return None;
    }
    let h = (track.h * (1.0 - span / total as f32))
        .max(22.0)
        .min(track.h);
    let progress = (offset - overflow.min) / span;
    Some(Rect::new(
        track.cx() - 2.0,
        track.y + (track.h - h) * progress,
        4.0,
        h,
    ))
}
