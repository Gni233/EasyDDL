//! A single projection drives the rail, nearest-deadline sentence, date
//! filters and detail. It is rebuilt for *data* changes, never hover frames.
mod board;
mod detail;
mod timeline;
mod writing;

use crate::view::*;
use chrono::{DateTime, Local, NaiveDate};
use easyddl_actions as actions;
use easyddl_axis::{Axis, Entry};
use easyddl_dates::{self as dates, DeadlineResolver};
use easyddl_domain::{Inbox, Item};
use easyddl_engine::Work;
use std::{
    collections::{BTreeMap, HashSet},
    sync::Arc,
};

pub(super) struct Row {
    pub id: i64,
    pub title: String,
    pub caption: String,
    pub note: String,
    pub status: DeadlineStatus,
    pub date: Option<dates::Date>,
    pub archived: bool,
    pub priority: bool,
    pub conflict: bool,
    pub subject: String,
    pub position: usize,
}
#[derive(Default)]
pub(crate) struct Agenda {
    pub book: Arc<Inbox>,
    pub axis: Axis,
    pub selected: Option<i64>,
    pub work: Option<Work>,
    pub sequence: u64,
    pub answer: String,
    pub search: Option<String>,
    pub result: Vec<i64>,
    pub day: Option<(NaiveDate, bool)>,
    pub original: bool,
    pub showing_list: bool,
    pub ids: Vec<i64>,
    pub narrow: bool,
    pub read_only: bool,
    pub busy: bool,
    pub recommend: bool,
    pub ready: bool,
    rows: BTreeMap<i64, Row>,
    order: Vec<i64>,
    nearest: Option<(i64, String)>,
    today: NaiveDate,
    measured: Option<(i32, i32)>,
    last_update: i64,
    reminder: String,
    sample: String,
    pub reveal: bool,
    pub dragging: bool,
}
impl Agenda {
    pub(crate) fn selected_item(&self) -> Option<&Item> {
        self.selected.and_then(|id| self.book.item(id))
    }
    pub(crate) fn selected_title(&self) -> &str {
        self.selected
            .and_then(|id| self.rows.get(&id))
            .map_or("", |r| r.title.as_str())
    }
    pub(crate) fn filtered(&self) -> bool {
        !self.result.is_empty()
            || self.day.is_some()
            || self.search.as_ref().is_some_and(|q| !q.trim().is_empty())
    }
    pub(crate) fn clear_filter(&mut self) {
        self.search = None;
        self.result.clear();
        self.day = None;
        self.filter()
    }
    pub(crate) fn select(&mut self, id: Option<i64>) {
        if self.selected != id {
            self.original = false;
            self.selected = id;
            self.work = None;
            self.answer.clear();
            self.remember_labels();
        }
        self.showing_list = false;
        self.reveal = true;
    }
    fn remember_labels(&mut self) {
        if let Some(item) = self.selected_item() {
            let hint = easyddl_reminders::detail(&self.book, item, self.last_update);
            self.sample = if item.sample {
                actions::sample_instructions(item)
            } else {
                String::new()
            };
            self.reminder = hint;
        } else {
            self.sample.clear();
            self.reminder.clear();
        }
    }
    pub(crate) fn on_detail(&mut self, work: Work) {
        if Some(work.view.id) != self.selected {
            return;
        }
        if work.text_sequence >= self.sequence || self.work.is_none() {
            self.sequence = self.sequence.max(work.text_sequence);
            self.answer = work
                .view
                .editor
                .as_ref()
                .map_or(String::new(), |e| e.text.clone());
        }
        self.work = Some(work);
    }
    pub(crate) fn load(&mut self, book: Arc<Inbox>, now: i64) {
        self.last_update = now;
        self.today = DateTime::from_timestamp_millis(now)
            .unwrap_or_default()
            .with_timezone(&Local)
            .date_naive();
        self.rows.clear();
        self.order.clear();
        let resolver = DeadlineResolver::from_inbox(&book);
        for (position, item) in book
            .items
            .iter()
            .enumerate()
            .filter(|(_, i)| actions::visible(i))
        {
            let date = dates::all_day(item)
                .map(dates::Date::date_only)
                .or_else(|| resolver.effective(item));
            let status = dates::deadline_status(item, date, now);
            let display = resolver.rules.display_on(item, date.map(|d| d.day));
            let title = if display.title.trim().is_empty() {
                item.title.clone()
            } else {
                display.title
            };
            let archived = item.closed() || dates::source_closed(item);
            let row = if archived {
                dates::Row {
                    time: if item.submitted {
                        "已提交"
                    } else if item.done {
                        "已处理"
                    } else {
                        "已结束"
                    }
                    .into(),
                    note: date
                        .map(|d| dates::label(d.day, self.today))
                        .unwrap_or_default(),
                }
            } else if let Some(d) = date {
                if dates::all_day(item).is_some() {
                    dates::Row {
                        time: "全天".into(),
                        note: dates::label(d.day, self.today),
                    }
                } else {
                    dates::row(d, now, status == DeadlineStatus::Urgent)
                }
            } else {
                dates::Row {
                    time: if item.attention {
                        "待核对"
                    } else if item.kind == "HOMEWORK" {
                        "待确认"
                    } else {
                        "未定"
                    }
                    .into(),
                    note: String::new(),
                }
            };
            let conflict = date.is_none() && !archived && resolver.application_conflict(item);
            self.rows.insert(
                item.id,
                Row {
                    id: item.id,
                    position,
                    subject: subject(item, &title),
                    title,
                    caption: row.time,
                    note: row.note,
                    archived,
                    priority: display.priority == "HIGH",
                    status,
                    date,
                    conflict,
                },
            );
            self.order.push(item.id);
        }
        self.order.sort_by_key(|id| {
            let r = &self.rows[id];
            let item = &book.items[r.position];
            // Expired but unresolved items remain available after the open queue.
            let bucket = if r.archived {
                3
            } else if r.status == DeadlineStatus::Past {
                2
            } else if r.date.is_none() {
                1
            } else {
                0
            };
            (
                bucket,
                !r.priority,
                r.date.map(|d| d.order()),
                std::cmp::Reverse(item.updated),
                r.id,
            )
        });
        self.book = book;
        self.ready = true;
        self.filter();
        self.remember_labels();
    }
    pub(crate) fn filter(&mut self) {
        let q = self.search.as_deref().unwrap_or("").trim().to_lowercase();
        let scope: HashSet<i64> = self.result.iter().copied().collect();
        let rows = &self.rows;
        let book = &self.book;
        let mut entries = vec![];
        let mut nearest = None;
        let candidates: Vec<i64> = self
            .order
            .iter()
            .copied()
            .filter(|id| {
                if !scope.is_empty() && !scope.contains(id) {
                    return false;
                }
                let r = &rows[id];
                let item = &book.items[r.position];
                q.is_empty() || matches_text(item, &r.title, &q)
            })
            .collect();
        for &id in &candidates {
            let r = &rows[&id];
            let item = &book.items[r.position];
            if !r.archived {
                if let Some(d) =
                    dates::eligible(item, r.date).filter(|d| d.order() >= self.last_update)
                {
                    if nearest.is_none_or(|(old, when): (i64, dates::Date)| {
                        (d.order(), id) < (when.order(), old)
                    }) {
                        nearest = Some((id, d));
                    }
                }
            }
            if r.conflict {
                continue;
            }
            if let Some(e) = Entry::from_item(item, r.date, r.title.clone(), self.last_update) {
                entries.push(e);
            }
        }
        self.nearest = nearest.map(|(id, d)| (id, dates::nearest(&[d], self.last_update)));
        self.axis.set_items(self.today, entries);
        self.measured = None;
        if let Some((day, archive)) = self.day {
            if if archive {
                self.axis.completed(day).is_empty()
            } else {
                !self.axis.has_pending(day)
            } {
                self.day = None;
            }
        }
        self.ids = candidates
            .into_iter()
            .filter(|id| {
                let r = &rows[id];
                if let Some((day, archive)) = self.day {
                    if archive {
                        self.axis.completed(day).contains(id)
                    } else {
                        !r.archived && self.axis.day_for(*id) == Some(day)
                    }
                } else {
                    !r.archived || !q.is_empty() || !scope.is_empty()
                }
            })
            .collect();
    }
    pub(crate) fn first(&self) -> Option<i64> {
        self.ids.first().copied()
    }
    pub(crate) fn neighbor(&self, reverse: bool) -> Option<i64> {
        let Some(i) = self.ids.iter().position(|id| Some(*id) == self.selected) else {
            return self.first();
        };
        self.ids
            .get(if reverse { i.saturating_sub(1) } else { i + 1 })
            .copied()
    }
    pub(crate) fn current_id(&self) -> Option<i64> {
        self.selected.filter(|id| self.rows.contains_key(id))
    }
    pub(crate) fn inline(&self) -> bool {
        self.work
            .as_ref()
            .is_some_and(|w| w.view.inline_title.is_some())
    }
    pub(crate) fn frame(&mut self, s: &mut Ui<'_>, b: Rect) {
        self.draw(s, b)
    }
}
fn matches_text(i: &Item, title: &str, phrase: &str) -> bool {
    phrase.split_whitespace().all(|q| {
        let test = |s: &str| s.to_lowercase().contains(q);
        test(title)
            || test(&i.title)
            || test(&i.general)
            || i.work
                .as_ref()
                .is_some_and(|w| test(&w.prompts) || test(&w.overview))
            || i.evidence.iter().any(|e| test(&e.origin) || test(&e.body))
    })
}
fn subject(item: &Item, title: &str) -> String {
    if item.kind != "HOMEWORK" {
        return String::new();
    }
    let facts = easyddl_ingest::title_facts(item);
    let subject = facts.course.trim();
    if subject.is_empty() || title.starts_with(subject) || subject == title {
        return String::new();
    }
    subject.to_owned()
}
