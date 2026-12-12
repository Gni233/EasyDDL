//! WeChat's history window uses a custom-painted list. OCR finds the rows,
//! UIA confirms menu/header labels, and the clipboard supplies original text.
mod recognition;

use std::collections::{HashMap, HashSet};

use chrono::NaiveDateTime;

use crate::{
    dates,
    protocol::{utf16_len, History, Scan, State, Summary, Term, Wire},
    scope::key,
    screen::{Desktop, Point, Rect, Window},
};
pub(crate) use recognition::Line;
use recognition::{
    catalog, column_split, copy_target, dropdown_visible, group_announcement, history_link,
    matches_original, messages, Chat,
};

pub(crate) trait WechatUi: Desktop {
    fn open_search(&self, window: Window) -> Scan;
    fn enter_query(&self, window: Window, term: &str) -> Scan;
    fn ocr(&self, window: Window, area: Rect) -> Scan<Vec<Line>>;
    fn group_header(&self, window: Window, heading: Rect, title: &str) -> bool;
    fn text_at(&self, window: Window, point: Point, panel: Rect) -> Option<String>;
    fn right_click(&self, window: Window, point: Point) -> Scan;
    fn copy_menu(&self, window: Window, area: Rect) -> Option<Point>;
    fn copy_click(&self, window: Window, target: Point) -> Scan;
    fn escape(&self, window: Window) -> Scan;
    fn clipboard_available(&self) -> bool;
    fn copied_text(&self, window: Window) -> Scan<Option<String>>;
}

fn copy_original(ui: &impl WechatUi, window: Window, point: Point) -> Scan<Option<String>> {
    ui.right_click(window, point)?;
    ui.delay(130)?;
    ui.check(window)?;
    let area = ui.bounds(window).intersect(Rect::new(
        point.x - 230,
        point.y - 290,
        point.x + 270,
        point.y + 320,
    ));
    let (target, visible) = if let Some(point) = ui.copy_menu(window, area) {
        (Some(point), true)
    } else {
        copy_target(&ui.ocr(window, area)?)
    };
    if !ui.clipboard_available() {
        return Err(State::Interrupted);
    }
    let Some(target) = target else {
        if visible {
            ui.escape(window)?;
        }
        return Ok(None);
    };
    ui.copy_click(window, target)?;
    // Once Copy has been clicked the client may publish text asynchronously.
    // The native clipboard guard handles in-flight ownership on cancellation.
    for _ in 0..10 {
        ui.delay(45)?;
        if let Some(text) = ui.copied_text(window)? {
            return Ok(Some(text));
        }
    }
    Ok(None)
}

enum SearchResult {
    Ready(Window, Rect),
    NoLink,
    Unavailable,
}

fn search(
    ui: &impl WechatUi,
    main: Option<Window>,
    search: &mut Option<Window>,
    term: &Term,
) -> Scan<SearchResult> {
    let active = search.or(main).ok_or(State::NotOpen)?;
    ui.check(active)?;
    let bounds = ui.bounds(active);
    if bounds.width() < 480 || bounds.height() < 420 {
        return Ok(SearchResult::Unavailable);
    }
    if search.is_none() {
        ui.open_search(active)?;
        ui.delay(220)?;
        let header = Rect::new(
            bounds.left,
            bounds.top,
            bounds.left + bounds.width().min(490),
            bounds.top + (bounds.height() / 2).min(330),
        );
        if !dropdown_visible(&ui.ocr(active, header)?) {
            return Ok(SearchResult::Unavailable);
        }
    } else {
        ui.click(
            active,
            Point::new(
                bounds.left + bounds.width() / 5,
                bounds.top + (bounds.height() / 8).min(70),
            ),
        )?;
    }
    ui.check(active)?;
    ui.enter_query(active, &term.text)?;
    ui.delay(1050)?;
    if search.is_none() {
        let dropdown = Rect::new(
            bounds.left,
            bounds.top,
            bounds.left + bounds.width().min(520),
            bounds.bottom,
        );
        let Some(target) = history_link(&ui.ocr(active, dropdown)?, bounds) else {
            return Ok(SearchResult::NoLink);
        };
        ui.click(active, target)?;
        for _ in 0..12 {
            ui.delay(180)?;
            *search = ui.search_window();
            if search.is_some() {
                break;
            }
        }
    }
    let Some(window) = *search else {
        return Ok(SearchResult::Unavailable);
    };
    ui.check(window)?;
    let bounds = ui.bounds(window);
    if bounds.width() < 480 || bounds.height() < 420 {
        return Ok(SearchResult::Unavailable);
    }
    Ok(SearchResult::Ready(window, bounds))
}

#[derive(Default)]
struct Progress {
    groups: HashSet<String>,
    unverified: HashSet<String>,
    repeated: HashSet<String>,
    ambiguous: HashSet<usize>,
    submitted: HashSet<(String, NaiveDateTime, String)>,
    attempts: usize,
    unread: usize,
    partial: bool,
}

impl Progress {
    fn allowed(
        &mut self,
        job: &History,
        chats: &[Chat],
        wire: &mut Wire<'_>,
    ) -> Scan<HashMap<usize, Vec<usize>>> {
        let mut seen = HashSet::new();
        for chat in chats {
            let name = key(&chat.title);
            if !seen.insert(name.clone()) {
                self.unverified.insert(name.clone());
                self.partial = true;
                if self.repeated.insert(name.clone()) {
                    wire.unclear(&name)?;
                }
            }
        }
        let mut accepted = HashMap::<usize, Vec<usize>>::new();
        for (i, request) in job.scope.requests.iter().enumerate() {
            let candidates =
                request.candidates(chats.iter().map(|chat| chat.title.as_str()), false);
            if candidates.len() > 1 && self.ambiguous.insert(i) {
                wire.ambiguous(request)?;
            }
            if candidates.len() != 1 || self.ambiguous.contains(&i) {
                continue;
            }
            if let Some(index) = chats.iter().position(|chat| chat.title == candidates[0]) {
                accepted.entry(index).or_default().push(i);
            }
        }
        Ok(accepted)
    }
}

struct Original {
    when: NaiveDateTime,
    author: String,
    body: String,
}

struct Panel {
    window: Window,
    area: Rect,
    heading: Rect,
}

struct Reader<'a, U> {
    ui: &'a U,
    job: &'a History,
    progress: Progress,
}

impl<U: WechatUi> Reader<'_, U> {
    fn read_chat(
        &mut self,
        panel: &Panel,
        chat: &Chat,
        requests: &[usize],
        term: &Term,
        term_limit: usize,
        wire: &mut Wire<'_>,
    ) -> Scan {
        let ui = self.ui;
        let window = panel.window;
        let area = panel.area;
        ui.click(window, chat.position)?;
        ui.delay(610)?;
        ui.check(window)?;
        let group_header = ui.group_header(window, panel.heading, &chat.title);
        let mut originals = Vec::new();
        let mut unread = HashSet::new();
        let mut views = HashSet::new();
        let mut seen = HashSet::new();
        let mut reached = false;
        for page in 0..self.job.depth {
            let slice = messages(&ui.ocr(window, area)?, area, self.job.today);
            if slice.is_empty() {
                self.progress.partial = true;
                break;
            }
            if !views.insert(slice.iter().map(|msg| msg.locator()).collect::<Vec<_>>()) {
                break;
            }
            for msg in &slice {
                let locator = msg.locator();
                let new = seen.insert(locator.clone());
                if term.since.is_some_and(|since| msg.when.date() < since) {
                    continue;
                }
                if !new && !unread.contains(&locator) {
                    continue;
                }
                let Some(point) = msg.position else {
                    unread.insert(locator);
                    continue;
                };
                if self.progress.attempts >= term_limit {
                    self.progress.partial = true;
                    break;
                }
                ui.check(window)?;
                if !ui.clipboard_available() {
                    return Err(State::Interrupted);
                }
                let accessible = ui.text_at(window, point, area);
                let author = msg
                    .author_position
                    .and_then(|p| ui.text_at(window, p, area))
                    .unwrap_or_else(|| msg.author.clone());
                self.progress.attempts += 1;
                let copy = copy_original(ui, window, point)?;
                let Some(body) =
                    copy.filter(|text| matches_original(&msg.body, accessible.as_deref(), text))
                else {
                    unread.insert(locator);
                    continue;
                };
                unread.remove(&locator);
                originals.push(Original {
                    when: msg.when,
                    body,
                    author,
                });
            }
            reached = dates::reached_start(slice.iter().map(|msg| msg.when), term.since);
            if reached
                || self.progress.attempts >= term_limit
                || seen.len() >= chat.total
                || page + 1 == self.job.depth
            {
                break;
            }
            ui.scroll(
                window,
                Point::new(
                    area.left + area.width() * 3 / 4,
                    area.top + area.height() / 2,
                ),
                -360,
            )?;
            ui.delay(420)?;
        }
        ui.check(window)?;
        self.progress.unread += unread.len();
        self.progress.partial |= !unread.is_empty();
        let room = key(&chat.title);
        let verified = group_header
            || originals.iter().any(|msg| group_announcement(&msg.body))
            || originals
                .iter()
                .filter(|msg| utf16_len(&msg.author) >= 2)
                .map(|msg| key(&msg.author))
                .filter(|author| !author.is_empty())
                .collect::<HashSet<_>>()
                .len()
                >= 3;
        if !verified {
            self.progress.unverified.insert(room);
            self.progress.partial = true;
            return Ok(());
        }
        self.progress.groups.insert(room.clone());
        self.progress.unverified.remove(&room);
        for &index in requests {
            wire.bind(&self.job.scope.requests[index], &chat.title)?;
        }
        self.progress.partial |= !reached && chat.total > seen.len();
        for msg in originals {
            if self
                .progress
                .submitted
                .insert((room.clone(), msg.when, msg.body.clone()))
            {
                wire.message(&chat.title, msg.when, &msg.body)?;
            }
        }
        Ok(())
    }
}

fn budget(attempts: usize, limit: usize, remaining_terms: usize) -> usize {
    attempts + (limit - attempts).div_ceil(remaining_terms)
}

pub(crate) fn scan(
    ui: &impl WechatUi,
    job: &History,
    main: Option<Window>,
    mut history: Option<Window>,
    wire: &mut Wire<'_>,
) -> Scan<Summary> {
    let mut reader = Reader {
        ui,
        job,
        progress: Progress::default(),
    };
    let copy_limit = 120.min(16 * job.depth);
    ui.focus(history.or(main).ok_or(State::NotOpen)?)?;
    for (index, term) in job.terms.iter().enumerate() {
        // Split remaining work across the remaining terms. Frequent words
        // cannot consume the entire original-copy budget.
        let term_limit = budget(
            reader.progress.attempts,
            copy_limit,
            job.terms.len() - index,
        );
        let (window, bounds) = match search(ui, main, &mut history, term)? {
            SearchResult::Ready(window, bounds) => (window, bounds),
            SearchResult::NoLink => {
                reader.progress.partial = true;
                continue;
            }
            SearchResult::Unavailable => {
                reader.progress.partial = true;
                break;
            }
        };
        let columns = ui.ocr(window, bounds)?;
        let split = column_split(&columns, bounds);
        let menu = Rect::new(
            bounds.left + (split - bounds.left) / 6,
            bounds.top + bounds.height() / 5,
            split - 4,
            bounds.bottom,
        );
        let chats = catalog(&ui.ocr(window, menu)?);
        if chats.is_empty() {
            reader.progress.partial = true;
            continue;
        }
        reader.progress.partial |=
            chats.len() > 7 || columns.iter().any(|line| line.compact.contains("查看更多"));
        let accepted = reader.progress.allowed(job, &chats, wire)?;
        let area = Rect::new(
            split + 4,
            bounds.top + bounds.height() / 4,
            bounds.right - 6,
            bounds.bottom - 4,
        );
        let heading = Rect::new(area.left, bounds.top + 18, area.right, area.top);
        let panel = Panel {
            window,
            area,
            heading,
        };
        let mut opened = 0;
        for (i, chat) in chats.iter().enumerate() {
            if reader.progress.repeated.contains(&key(&chat.title))
                || job.scope.restricted() && !accepted.contains_key(&i)
            {
                continue;
            }
            let requests = accepted.get(&i).map_or(&[][..], Vec::as_slice);
            reader.read_chat(&panel, chat, requests, term, term_limit, wire)?;
            opened += 1;
            if reader.progress.attempts >= term_limit {
                reader.progress.partial = true;
                break;
            }
            if opened >= 7 {
                break;
            }
        }
        if reader.progress.attempts >= copy_limit {
            break;
        }
    }
    ui.check(history.or(main).ok_or(State::NotOpen)?)?;
    if !ui.clipboard_available() {
        return Err(State::Interrupted);
    }
    let progress = reader.progress;
    Ok(Summary {
        groups: progress.groups.len(),
        candidates: progress.submitted.len(),
        partial: progress.partial,
        wechat_unread_and_unclear: Some((progress.unread, progress.unverified.len())),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn per_query_budget_distributes_remaining_attempts() {
        assert_eq!(budget(0, 48, 18), 3);
        assert_eq!(budget(1, 48, 17), 4);
        assert_eq!(budget(119, 120, 1), 120);
        let mut attempts = 0;
        for remaining in (1..=18).rev() {
            let allowance = budget(attempts, 48, remaining);
            assert!((2..=3).contains(&(allowance - attempts)));
            attempts = allowance;
        }
        assert_eq!(attempts, 48);
    }
}
