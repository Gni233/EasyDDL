//! QQ exposes groups, search fields and message bodies via UI Automation.
//! Keep the roster and the search result tree separate. A text match by
//! itself does not establish that a conversation is a group.
use std::collections::{HashMap, HashSet};

use chrono::{NaiveDate, NaiveDateTime};

use crate::{
    dates,
    protocol::{utf16_len, History, Scan, State, Summary, Wire},
    scope::{compact, key},
    screen::{Desktop, Rect, Window},
};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Control {
    Conversations,
    Contacts,
    GroupsTab,
    ContactsList,
    Messages,
    MoreHistory,
}

pub(crate) struct RosterRow {
    pub name: String,
    pub position: Rect,
    pub visible: bool,
}

pub(crate) struct Pane<T> {
    pub area: Rect,
    pub rows: Vec<T>,
}

pub(crate) struct GroupRow {
    pub title: String,
    pub count: String,
    pub position: Rect,
}

#[derive(Clone)]
pub(crate) struct Message {
    pub when: NaiveDateTime,
    pub body: String,
}

pub(crate) trait QqUi: Desktop {
    fn control(&self, window: Window, which: Control) -> Option<Rect>;
    fn roster(&self, window: Window) -> Vec<RosterRow>;
    fn search_field(&self, window: Window) -> Option<Rect>;
    fn set_query(&self, window: Window, field: Option<Rect>, text: &str) -> Scan<bool>;
    fn group_items(&self, window: Window) -> Vec<String>;
    fn results(&self, window: Window) -> Option<Pane<GroupRow>>;
    fn empty_results(&self, window: Window) -> bool;
    fn messages(&self, window: Window, today: NaiveDate) -> Option<Pane<Message>>;
}

type Roster = HashMap<String, String>;

fn heading(text: &str) -> Option<(&str, &str)> {
    let parts =
        pattern!(r"^(置顶群聊|未命名的群聊|我创建的群聊|我管理的群聊|我加入的群聊)\s*([0-9]+)$")
            .captures(text)?;
    Some((parts.get(1)?.as_str(), parts.get(2)?.as_str()))
}

fn group_title(item: &str, query: &str) -> Option<String> {
    let parts = pattern!(r"^(.+?)\s*\(\s*[0-9]+\s*人\s*\)(?:\s|$)").captures(item)?;
    let title = parts[1].trim();
    (!query.is_empty() && key(title).contains(query)).then(|| title.to_owned())
}

fn result_count(label: &str) -> usize {
    pattern!(r"^([0-9]+)条相关聊天记录$")
        .captures(label)
        .and_then(|parts| parts[1].parse().ok())
        .unwrap_or(1)
}

fn click_control(ui: &impl QqUi, main: Window, control: Control) -> Scan<bool> {
    ui.check(main)?;
    let Some(rect) = ui.control(main, control) else {
        return Ok(false);
    };
    let visible = rect.intersect(ui.bounds(main));
    if visible.empty() {
        return Ok(false);
    }
    ui.click(main, visible.center())?;
    Ok(true)
}

fn reset_roster(ui: &impl QqUi, main: Window, view: Rect) -> Scan<bool> {
    for _ in 0..16 {
        ui.check(main)?;
        if ui.control(main, Control::ContactsList).is_none() {
            return Ok(false);
        }
        let first = ui
            .roster(main)
            .into_iter()
            .find(|row| row.name.starts_with("置顶群聊"));
        if first.is_some_and(|row| row.visible && view.contains(row.position.center())) {
            return Ok(true);
        }
        ui.scroll(main, view.center(), 720)?;
        ui.delay(170)?;
    }
    ui.check(main)?;
    Ok(true)
}

fn collect_roster(ui: &impl QqUi, main: Window, course: &str) -> Scan<Roster> {
    let mut names = Roster::new();
    if !click_control(ui, main, Control::Contacts)? {
        return Ok(names);
    }
    ui.delay(230)?;
    if !click_control(ui, main, Control::GroupsTab)? {
        return Ok(names);
    }
    ui.delay(260)?;
    ui.check(main)?;
    let Some(pane) = ui.control(main, Control::ContactsList) else {
        return Ok(names);
    };
    let view = ui.bounds(main).intersect(pane);
    if view.empty() || !reset_roster(ui, main, view)? {
        return Ok(names);
    }
    let mut expanded = HashSet::new();
    let mut previous = None;
    for _ in 0..25 {
        ui.check(main)?;
        if ui.control(main, Control::ContactsList).is_none() {
            break;
        }
        let rows = ui.roster(main);
        let mut opening = false;
        for (i, row) in rows.iter().enumerate() {
            let Some((label, count)) = heading(&row.name) else {
                let normalized = key(&row.name);
                if !normalized.is_empty() && normalized.contains(course) {
                    names
                        .entry(normalized)
                        .or_insert_with(|| compact(&row.name));
                }
                continue;
            };
            if count == "0" || expanded.contains(label) {
                continue;
            }
            if rows
                .get(i + 1)
                .is_some_and(|next| heading(&next.name).is_none())
            {
                expanded.insert(label.to_owned());
                continue;
            }
            if !row.visible || !view.contains(row.position.center()) {
                continue;
            }
            ui.click(main, row.position.center())?;
            expanded.insert(label.to_owned());
            opening = true;
            break;
        }
        if opening {
            ui.delay(220)?;
            continue;
        }
        let signature = rows.into_iter().map(|row| row.name).collect::<Vec<_>>();
        if previous.as_ref() == Some(&signature) {
            break;
        }
        previous = Some(signature);
        ui.scroll(main, view.center(), -360)?;
        ui.delay(190)?;
    }
    Ok(names)
}

fn read_roster(ui: &impl QqUi, main: Window, course: &str) -> Scan<Roster> {
    ui.check(main)?;
    let restore = ui.control(main, Control::Conversations).is_some();
    let result = collect_roster(ui, main, course);
    if restore && ui.check(main).is_ok() {
        click_control(ui, main, Control::Messages)?;
    }
    result
}

fn search_for(ui: &impl QqUi, window: Window, text: &str, main: bool) -> Scan<bool> {
    ui.check(window)?;
    let field = if main {
        let Some(search) = ui.search_field(window) else {
            return Ok(false);
        };
        let visible = search.intersect(ui.bounds(window));
        if visible.empty() {
            return Ok(false);
        }
        ui.click(window, visible.center())?;
        ui.delay(150)?;
        Some(search)
    } else {
        None
    };
    ui.check(window)?;
    if !ui.set_query(window, field, text)? {
        return Ok(false);
    }
    ui.delay(780)?;
    ui.check(window)?;
    Ok(true)
}

fn search_groups(ui: &impl QqUi, main: Window, query: &str) -> Scan<Vec<String>> {
    if !search_for(ui, main, query, true)? {
        return Ok(vec![]);
    }
    let normalized = key(query);
    Ok(ui
        .group_items(main)
        .iter()
        .filter_map(|item| group_title(item, &normalized))
        .collect())
}

fn resolve_scope(
    ui: &impl QqUi,
    main: Window,
    job: &History,
    course: &str,
    wire: &mut Wire<'_>,
) -> Scan<Roster> {
    let mut matches = Roster::new();
    let current = if job.scope.course_scoped && job.scope.restricted() {
        Some(read_roster(ui, main, course)?)
    } else {
        None
    };
    for request in &job.scope.requests {
        ui.check(main)?;
        let query = if let Some(names) = &current {
            let known = request.course_candidates(names.values().map(String::as_str));
            if known.len() > 1 {
                wire.ambiguous(request)?;
            }
            if known.len() != 1 {
                continue;
            }
            known[0]
        } else {
            request.query()
        };
        let visible = search_groups(ui, main, query)?;
        let titles = visible.iter().map(String::as_str);
        let candidates = if job.scope.course_scoped {
            request.course_candidates(titles)
        } else {
            request.candidates(titles, true)
        };
        if candidates.len() > 1 {
            wire.ambiguous(request)?;
        }
        if let [title] = candidates.as_slice() {
            matches.insert(key(title), compact(title));
            wire.bind(request, title)?;
        }
    }
    Ok(matches)
}

fn open_history(ui: &impl QqUi, main: Window) -> Scan<Option<Window>> {
    if !click_control(ui, main, Control::MoreHistory)? {
        return Ok(None);
    }
    for _ in 0..12 {
        if let Some(window) = ui.search_window() {
            return Ok(Some(window));
        }
        ui.delay(120)?;
    }
    Ok(None)
}

struct Results {
    messages: Vec<Message>,
    partial: bool,
}

fn read_results(
    ui: &impl QqUi,
    window: Window,
    job: &History,
    expected: usize,
    since: Option<NaiveDate>,
) -> Scan<Option<Results>> {
    let mut messages = Vec::new();
    let mut seen = HashSet::new();
    for page in 0..job.depth {
        ui.check(window)?;
        let Some(panel) = ui.messages(window, job.today) else {
            return Ok(None);
        };
        ui.check(window)?;
        let before = seen.len();
        let reached = dates::reached_start(panel.rows.iter().map(|msg| msg.when), since);
        for message in panel.rows {
            if seen.insert((message.when, message.body.clone())) {
                messages.push(message);
            }
        }
        if reached || (expected > 0 && seen.len() >= expected) {
            return Ok(Some(Results {
                messages,
                partial: false,
            }));
        }
        if page + 1 == job.depth || seen.len() == before {
            break;
        }
        let view = ui.bounds(window).intersect(panel.area);
        if view.empty() {
            break;
        }
        ui.scroll(window, view.center(), -360)?;
        ui.delay(240)?;
    }
    Ok(Some(Results {
        partial: expected > messages.len(),
        messages,
    }))
}

fn in_roster(row: &GroupRow, view: Rect, allowed: &Roster) -> Option<Rect> {
    let position = row.position.intersect(view);
    (!position.empty() && position.height() >= 18 && allowed.contains_key(&key(&row.title)))
        .then_some(position)
}

pub(crate) fn scan(
    ui: &impl QqUi,
    job: &History,
    main: Window,
    wire: &mut Wire<'_>,
) -> Scan<Summary> {
    ui.focus(main)?;
    let coursework = job.terms.iter().any(|term| term.since.is_some());
    let general = job.terms.iter().any(|term| term.since.is_none());
    let course = key(&job.course);
    let scoped = job.scope.course_scoped;
    let named = job.scope.restricted();
    let mut roster = if scoped && !coursework {
        Roster::new()
    } else if named || scoped {
        resolve_scope(ui, main, job, &course, wire)?
    } else if course.is_empty() {
        read_roster(ui, main, &course)?
    } else {
        search_groups(ui, main, &job.course)?
            .into_iter()
            .map(|title| (key(&title), compact(&title)))
            .collect()
    };
    let broad = if scoped && general {
        Some(read_roster(ui, main, &course)?)
    } else {
        None
    };
    if !named && !scoped && roster.is_empty() && !course.is_empty() {
        roster = read_roster(ui, main, &course)?;
    }
    ui.check(main)?;
    if (named || (scoped && !general)) && roster.is_empty() {
        return Err(State::GroupScopePending);
    }
    if roster.is_empty() && broad.as_ref().is_none_or(Roster::is_empty) {
        return Err(if course.is_empty() {
            State::GroupsUnavailable
        } else {
            State::CourseNotFound
        });
    }

    let mut groups = HashSet::new();
    let mut result = Summary::default();
    let mut search = ui.search_window();
    for term in &job.terms {
        let allowed = if term.since.is_none() {
            broad.as_ref().unwrap_or(&roster)
        } else {
            &roster
        };
        if allowed.is_empty() {
            result.partial = true;
            continue;
        }
        let active = search.unwrap_or(main);
        ui.focus(active)?;
        if !search_for(ui, active, &term.text, search.is_none())? {
            result.partial = true;
            continue;
        }
        if search.is_none() {
            search = open_history(ui, main)?;
            if let Some(window) = search {
                ui.focus(window)?;
            }
        }
        let Some(window) = search else {
            result.partial = true;
            continue;
        };
        let mut inspected = HashSet::new();
        // Both columns are virtualized. Bound scrolls separately from the
        // number of rooms so no one broad query can starve the rest.
        let pages = job.depth.max(4);
        let room_limit = 14 + (job.depth - 3) * 2;
        for page in 0..pages {
            ui.check(window)?;
            let Some(left) = ui.results(window) else {
                result.partial |= !ui.empty_results(window);
                break;
            };
            let view = ui.bounds(window).intersect(left.area);
            if view.empty() {
                result.partial = true;
                break;
            }
            let before = inspected.len();
            for row in left.rows {
                let Some(position) = in_roster(&row, view, allowed) else {
                    continue;
                };
                let room = key(&row.title);
                if !inspected.insert(room.clone()) {
                    continue;
                }
                if inspected.len() > room_limit {
                    result.partial = true;
                    break;
                }
                ui.click(window, position.center())?;
                ui.delay(290)?;
                let found = read_results(ui, window, job, result_count(&row.count), term.since)?;
                ui.check(window)?;
                let Some(found) = found else {
                    result.partial = true;
                    continue;
                };
                groups.insert(room);
                result.partial |= found.partial;
                for msg in found.messages {
                    if utf16_len(&msg.body) < 4 || term.since.is_some_and(|d| msg.when.date() < d) {
                        continue;
                    }
                    wire.message(&row.title, msg.when, &msg.body)?;
                    result.candidates += 1;
                }
            }
            let restricted = if scoped {
                term.since.is_some()
            } else {
                named || !course.is_empty()
            };
            if inspected.len() > room_limit || (restricted && inspected.len() >= allowed.len()) {
                break;
            }
            if page + 1 == pages {
                result.partial = true;
                break;
            }
            ui.scroll(window, view.center(), -360)?;
            ui.delay(240)?;
            ui.check(window)?;
            let Some(next) = ui.results(window) else {
                break;
            };
            if inspected.len() == before {
                let mut visible = next
                    .rows
                    .iter()
                    .filter(|row| in_roster(row, view, allowed).is_some())
                    .peekable();
                if visible.peek().is_some()
                    && visible.all(|row| inspected.contains(&key(&row.title)))
                {
                    break;
                }
            }
        }
    }
    let Some(window) = search else {
        return Err(State::SearchUnavailable);
    };
    ui.check(window)?;
    result.groups = groups.len();
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_member_label_rows_in_the_visible_roster_qualify() {
        assert_eq!(
            group_title("高等数学（春） ( 85 人 ) 课程", "数学").as_deref(),
            Some("高等数学（春）")
        );
        assert!(group_title("高等数学（春）", "数学").is_none());
        assert!(group_title("高等数学 (85人)", "物理").is_none());
        assert!(group_title("高等数学 (85人)别名", "数学").is_none());
        assert_eq!(heading("我加入的群聊 12"), Some(("我加入的群聊", "12")));
        assert_eq!(result_count("11条相关聊天记录"), 11);
        assert_eq!(result_count("其他数字99"), 1);
        let roster = Roster::from([(key("A班"), "A班".to_owned())]);
        let view = Rect::new(0, 0, 100, 70);
        let mut row = GroupRow {
            title: "Ａ　班".to_owned(),
            count: String::new(),
            position: Rect::new(0, 55, 99, 80),
        };
        assert!(in_roster(&row, view, &roster).is_none());
        row.position.top = 51;
        assert_eq!(in_roster(&row, view, &roster).unwrap().height(), 19);
        row.title = "B班".into();
        assert!(in_roster(&row, view, &roster).is_none());
    }
}
