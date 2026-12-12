use crate::{layout::Style, DeadlineStatus, Entry, NaiveDate};
use std::collections::{BTreeMap, HashMap, HashSet};

/// Absolute positions are in days, with today at zero. Subtract the viewport
/// offset in f64 before converting to drawing units so even a very distant
/// date still moves smoothly by fractions of a pixel.
#[derive(Clone, Copy, Debug, Default)]
pub(super) struct Range {
    pub anchor: f32,
    pub width: f32,
    pub step: f32,
    pub min: f64,
    pub max: f64,
}

impl Range {
    pub fn x(self, at: i64, offset: f64) -> f32 {
        self.anchor + ((at as f64 - offset) * self.step as f64) as f32
    }

    pub fn clamp(self, position: f64) -> f64 {
        position.clamp(self.min, self.max)
    }

    pub fn span(self) -> f64 {
        self.max - self.min
    }
}

#[derive(Debug)]
pub(super) struct Branch {
    pub entry: Entry,
    pub width: f32,
    pub short_width: f32,
}

impl Branch {
    pub fn short_caption(&self) -> &str {
        let caption = &self.entry.caption;
        // "20:00 截止" fits in one line as "20:00". Keep qualifiers such as
        // 待确认, 约 and 已改期 intact in every layout.
        match caption.strip_suffix(" 截止") {
            Some(time)
                if time.len() == 5
                    && time.as_bytes()[2] == b':'
                    && time
                        .bytes()
                        .enumerate()
                        .all(|(i, b)| i == 2 || b.is_ascii_digit()) =>
            {
                time
            }
            _ => caption,
        }
    }
}

#[derive(Debug)]
pub(super) struct Slot {
    pub day: NaiveDate,
    pub at: i64,
    pub label: String,
    pub label_width: f32,
    pub done: Vec<i64>,
    pub trace: String,
    pub rows: Vec<Branch>,
    pub above: bool,
    pub status: Option<DeadlineStatus>,
    pub historical: bool,
    /// The rightmost visible edge relative to the stem, in logical pixels.
    pub reach: f32,
}

impl Slot {
    fn new(day: NaiveDate, today: NaiveDate) -> Self {
        Self {
            day,
            at: 0,
            label: easyddl_dates::label(day, today),
            label_width: 0.0,
            done: vec![],
            trace: String::new(),
            rows: vec![],
            above: false,
            status: None,
            historical: true,
            reach: 0.0,
        }
    }

    fn push(&mut self, item: Entry) {
        if item.completed {
            self.done.push(item.id);
            self.trace = if self.done.len() > 1 {
                format!("已处理 {}", self.done.len())
            } else {
                let state = if item.caption.is_empty() {
                    "已处理"
                } else {
                    &item.caption
                };
                format!("{state} · {}", item.title)
            };
        } else {
            self.historical &= item.historical;
            self.status = self.status.max(Some(item.status));
            self.rows.push(Branch {
                entry: item,
                width: 0.0,
                short_width: 0.0,
            });
        }
    }

    pub fn active(&self) -> bool {
        !self.rows.is_empty() || !self.done.is_empty()
    }
}

#[derive(Debug, Default)]
pub(super) struct Calendar {
    pub today: NaiveDate,
    pub label_scale: f32,
    slots: Vec<Slot>,
    // A reference points either to its row or to the trace for that day.
    refs: HashMap<i64, (usize, Option<usize>)>,
    past: usize,
    end: f64,
}

impl Calendar {
    pub fn new(today: NaiveDate, entries: impl IntoIterator<Item = Entry>) -> Self {
        let mut groups = BTreeMap::new();
        let mut seen = HashSet::new();
        for mut entry in entries {
            if entry.id <= 0 || !seen.insert(entry.id) {
                continue;
            }
            if entry.completed {
                entry.day = entry.day.min(today);
            }
            groups
                .entry(entry.day)
                .or_insert_with(|| Slot::new(entry.day, today))
                .push(entry);
        }
        if groups.is_empty() {
            return Self {
                today,
                ..Default::default()
            };
        }
        groups
            .entry(today)
            .or_insert_with(|| Slot::new(today, today));
        let mut slots: Vec<_> = groups.into_values().collect();
        let past = slots.partition_point(|slot| slot.day < today);
        // Start the first upcoming branch above the line. Adding an older
        // record must not flip every future branch to the opposite side.
        let mut above = slots[..past].iter().filter(|s| !s.rows.is_empty()).count() % 2 == 0;
        let mut refs = HashMap::with_capacity(seen.len());
        for (i, slot) in slots.iter_mut().enumerate() {
            slot.at = if i < past {
                i as i64 - past as i64
            } else {
                (slot.day - today).num_days()
            };
            slot.above = above;
            if !slot.rows.is_empty() {
                above = !above;
            } else if !slot.done.is_empty() {
                slot.status = Some(DeadlineStatus::Past);
            }
            for (row, branch) in slot.rows.iter().enumerate() {
                refs.insert(branch.entry.id, (i, Some(row)));
            }
            for &id in &slot.done {
                refs.insert(id, (i, None));
            }
        }
        Self {
            today,
            label_scale: 1.0,
            slots,
            refs,
            past,
            end: 0.0,
        }
    }

    pub fn is_empty(&self) -> bool {
        self.slots.is_empty()
    }

    pub fn day(&self, day: NaiveDate) -> Option<&Slot> {
        self.slots
            .binary_search_by_key(&day, |s| s.day)
            .ok()
            .and_then(|i| self.slots.get(i))
    }

    pub fn locate(&self, id: i64) -> Option<(&Slot, Option<usize>)> {
        let &(index, row) = self.refs.get(&id)?;
        Some((self.slots.get(index)?, row))
    }

    pub fn adjacent(&self, current: Option<NaiveDate>, direction: i32) -> Option<NaiveDate> {
        let mut days = self.slots.iter().filter(|s| s.active()).map(|s| s.day);
        let Some(current) = current else {
            return if direction < 0 {
                days.next_back()
            } else {
                days.next()
            };
        };
        if direction == 0 && self.day(current).is_some_and(Slot::active) {
            return Some(current);
        }
        if direction < 0 {
            days.rfind(|&d| d < current)
                .or_else(|| self.slots.iter().find(|s| s.active()).map(|s| s.day))
        } else {
            days.find(|&d| d > current)
                .or_else(|| self.slots.iter().rfind(|s| s.active()).map(|s| s.day))
        }
    }

    pub fn same_history(&self, next: &Self) -> bool {
        self.today == next.today
            && self.slots[..self.past]
                .iter()
                .map(|s| s.day)
                .eq(next.slots[..next.past].iter().map(|s| s.day))
    }

    /// Keep one recent history cell at the leading edge in wide views.
    /// Width zero denotes a new, not-yet-measured desktop view.
    fn history_cell(&self, style: Style, width: f32) -> f64 {
        if self.past > 0
            && (width <= 0.0 || width >= style.step() * 4.0)
            && (self.today - self.slots[self.past - 1].day).num_days() <= 7
        {
            1.0
        } else {
            0.0
        }
    }

    pub fn capture(&self, position: f64, style: Style, width: f32) -> Option<(NaiveDate, f64)> {
        if position == 0.0 || self.is_empty() {
            return None;
        }
        let leading = position - self.history_cell(style, width);
        let index = leading.floor() as i64;
        let date = if index < 0 {
            self.slots
                .get((self.past as i64 + index).max(0) as usize)
                .map(|s| s.day)
        } else {
            self.today.checked_add_days(chrono::Days::new(index as u64))
        }?;
        Some((date, leading - leading.floor()))
    }

    pub fn resolve(&self, anchor: Option<(NaiveDate, f64)>, style: Style, width: f32) -> f64 {
        let Some((date, fraction)) = anchor else {
            return 0.0;
        };
        let index = if date < self.today {
            self.slots.partition_point(|s| s.day < date) as i64 - self.past as i64
        } else {
            (date - self.today).num_days()
        };
        index as f64 + fraction + self.history_cell(style, width)
    }

    /// Only occupied dates and today are stored. The empty future days are
    /// generated by the renderer's visible-window sweep, never materialized.
    pub fn range(&self, style: Style, width: f32) -> Range {
        let step = style.step();
        let history = self.history_cell(style, width);
        let anchor = style.edge() + history as f32 * step;
        let min = history - self.past as f64;
        let beyond = self.end + (anchor + style.edge() - width) as f64;
        let max = (beyond / step as f64).ceil().max(0.0);
        Range {
            anchor,
            width,
            step,
            min,
            max,
        }
    }

    pub fn visible(&self, range: Range, position: f64) -> &[Slot] {
        // A wide title can remain visible for almost three cells after the
        // date itself has crossed the left edge.
        let left = self
            .slots
            .partition_point(|s| range.x(s.at, position) < -3.0 * range.step);
        let right = self
            .slots
            .partition_point(|s| range.x(s.at, position) < range.width);
        &self.slots[left..right]
    }

    pub fn measure(&mut self, style: Style, mut measure: impl FnMut(&str, f32, bool) -> f32) {
        let step = style.step();
        let left = style.text_offset();
        let gap = 10.0 * style.gap;
        let mut next: [Option<i64>; 2] = [None, None];
        let mut end = 0.0_f64;
        let mut widest_label = 1.0_f32;
        let mut width = |s: &str, size: f32, bold: bool| {
            let measured = measure(s, size, bold);
            if measured.is_finite() && measured > 0.0 {
                measured.ceil() + 2.0
            } else {
                crate::layout::estimate(s, size, bold).ceil() + 2.0
            }
        };
        for slot in self.slots.iter_mut().rev() {
            slot.label_width = width(&slot.label, 14.0 * style.font, true);
            widest_label = widest_label.max(slot.label_width);
            let side = usize::from(slot.above);
            let limit = next[side].map_or(2.75 * step, |next| {
                (step * (next - slot.at) as f32 - left - gap).min(2.75 * step)
            });
            let base = (2.0 * step - style.edge() - 12.0 * style.gap).min(limit);
            slot.reach = 0.0;
            for row in &mut slot.rows {
                let title = width(&row.entry.title, style.title_size(), true);
                let caption = width(&row.entry.caption, style.caption_size(), false);
                row.short_width = if row.short_caption() == row.entry.caption {
                    caption
                } else {
                    width(row.short_caption(), style.caption_size(), false)
                };
                row.width = title.max(caption + style.mark_space()).clamp(base, limit);
                slot.reach = slot.reach.max(left + row.width);
            }
            if !slot.rows.is_empty() {
                next[side] = Some(slot.at);
            }
            let reach = slot.reach.max(step - style.edge());
            end = end.max(slot.at as f64 * step as f64 + reach as f64);
        }
        self.end = end;
        // Use one scale for the font. Rounding the fit separately for each
        // date could make tomorrow smaller than the day after tomorrow.
        self.label_scale = ((step - 18.0) / widest_label).min(1.0);
    }
}
