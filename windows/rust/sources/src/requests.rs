//! Connect each user action to exactly one completion. An automatic check and
//! a "check all" may share work, but never authorize another conversation.
use super::{Checked, Event, Outcome};
use easyddl_courses::Provider;
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, PartialEq, Eq, PartialOrd, Ord)]
pub(super) enum Slot {
    Permission,
    Open,
    History(String, usize),
    Replay(String),
    Course(Provider),
    Web(String),
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub(super) enum State {
    Done,
    Partial,
    Recent,
    Connect,
    Busy,
    Retry,
    Changed,
    Cancelled,
}

impl State {
    fn label(self) -> &'static str {
        match self {
            Self::Done => "已检查",
            Self::Partial => "部分覆盖",
            Self::Recent => "刚检查",
            Self::Connect => "待连接或授权",
            Self::Busy => "窗口占用",
            Self::Retry => "待重试",
            Self::Changed => "范围已变",
            Self::Cancelled => "已取消",
        }
    }
}

pub(super) struct Report {
    state: State,
    added: usize,
    ids: Vec<i64>,
    pub text: String,
}

impl Report {
    pub fn new(state: State, text: impl Into<String>) -> Self {
        Self {
            state,
            text: text.into(),
            ids: vec![],
            added: 0,
        }
    }

    pub fn captured(mut self, added: usize, ids: Vec<i64>) -> Self {
        self.added = added;
        self.ids = ids;
        self
    }

    pub fn save_error() -> Self {
        Self::new(State::Retry, "未能保存本次检查结果，原有进度已保留。")
    }

    pub fn changed() -> Self {
        Self::new(State::Changed, "来源范围已变化，请按当前范围重新检查。")
    }

    pub fn status(&self) -> Event {
        if matches!(self.state, State::Retry | State::Connect) {
            Event::Error(self.text.clone())
        } else {
            Event::Status(self.text.clone())
        }
    }
}

struct Request {
    target: String,
    waiting: BTreeSet<Slot>,
    counts: BTreeMap<State, usize>,
    added: usize,
    ids: Vec<i64>,
    seen: BTreeSet<i64>,
}

impl Request {
    fn accept(&mut self, report: &Report) {
        *self.counts.entry(report.state).or_default() += 1;
        self.added = self.added.saturating_add(report.added);
        for &id in &report.ids {
            if id > 0 && self.seen.insert(id) {
                self.ids.push(id);
            }
        }
    }

    fn finish(self, id: u64, report: &Report) -> Checked {
        let added = self.added;
        let outcome = if self
            .counts
            .keys()
            .all(|s| matches!(s, State::Done | State::Recent))
        {
            Outcome::Succeeded { added }
        } else if self.counts.contains_key(&State::Partial)
            || self.counts.contains_key(&State::Done)
            || self.counts.contains_key(&State::Recent)
            || added > 0
        {
            Outcome::Partial { added }
        } else if self
            .counts
            .keys()
            .all(|s| matches!(s, State::Cancelled | State::Changed))
        {
            Outcome::Cancelled
        } else {
            Outcome::Failed
        };
        let text = if self.target == "ALL" {
            let counts = self
                .counts
                .iter()
                .map(|(state, n)| format!("{n} 个来源{}", state.label()))
                .collect::<Vec<_>>()
                .join(" · ");
            format!("本次检查 · {counts} · 收录 {added} 条")
        } else {
            report.text.clone()
        };
        Checked {
            request: id,
            target: self.target,
            outcome,
            text,
            ids: self.ids,
        }
    }
}

#[derive(Default)]
pub(super) struct Requests {
    next: u64,
    running: BTreeMap<u64, Request>,
}

impl Requests {
    pub fn all(&self) -> bool {
        self.running.values().any(|r| r.target == "ALL")
    }

    pub fn has(&self, slot: &Slot) -> bool {
        self.running.values().any(|r| r.waiting.contains(slot))
    }

    pub fn begin(
        &mut self,
        target: impl Into<String>,
        waiting: impl IntoIterator<Item = Slot>,
    ) -> u64 {
        self.next = self.next.wrapping_add(1).max(1);
        self.running.insert(
            self.next,
            Request {
                target: target.into(),
                waiting: waiting.into_iter().collect(),
                counts: BTreeMap::new(),
                added: 0,
                ids: vec![],
                seen: BTreeSet::new(),
            },
        );
        self.next
    }

    /// A retained-notification replay can satisfy a single-source request and
    /// the matching part of a sweep. Ignore unsolicited or duplicate results.
    pub fn complete(&mut self, slot: &Slot, report: Report, events: &mut Vec<Event>) {
        self.settle(None, slot, report, events);
    }

    /// A request that could not *start* must not finish another, already
    /// active check for the same source.
    pub fn reject(&mut self, id: u64, slot: &Slot, report: Report, events: &mut Vec<Event>) {
        self.settle(Some(id), slot, report, events);
    }

    fn settle(&mut self, only: Option<u64>, slot: &Slot, report: Report, events: &mut Vec<Event>) {
        let mut ready = Vec::new();
        for (&id, r) in &mut self.running {
            if only.is_some_and(|target| target != id) {
                continue;
            }
            if !r.waiting.remove(slot) {
                continue;
            }
            r.accept(&report);
            if r.waiting.is_empty() {
                ready.push(id);
            }
        }
        for id in ready {
            if let Some(request) = self.running.remove(&id) {
                events.push(Event::Checked(request.finish(id, &report)));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn checked(event: &Event) -> &Checked {
        let Event::Checked(done) = event else {
            panic!("missing request receipt")
        };
        done
    }

    #[test]
    fn reports_are_single_use_and_cover_only_requested_jobs() {
        let mut queue = Requests::default();
        let chat = Slot::Replay("QQ".into());
        let app = Slot::Replay("application".into());
        let feed = Slot::Web("feed-key".into());
        let all = queue.begin("ALL", [chat.clone(), app.clone(), feed.clone()]);
        let qq = queue.begin("QQ", [chat.clone()]);
        let mut events = vec![];
        queue.complete(
            &Slot::History("QQ".into(), 0),
            Report::new(State::Done, ""),
            &mut events,
        );
        assert!(events.is_empty());
        queue.complete(
            &chat,
            Report::new(State::Done, "已补查").captured(2, vec![2, 1]),
            &mut events,
        );
        queue.complete(&chat, Report::new(State::Retry, ""), &mut events);
        assert_eq!(events.len(), 1);
        assert_eq!(checked(&events[0]).request, qq);
        assert_eq!(checked(&events[0]).outcome, Outcome::Succeeded { added: 2 });
        assert!(queue.all());
        queue.complete(&app, Report::new(State::Connect, ""), &mut events);
        queue.complete(
            &feed,
            Report::new(State::Partial, "").captured(2, vec![2, 3]),
            &mut events,
        );
        let done = checked(&events[1]);
        assert_eq!(done.request, all);
        assert_eq!(done.ids, [2, 1, 3]);
        assert_eq!(done.outcome, Outcome::Partial { added: 4 });
        assert!(done.text.contains("待连接或授权"));
        assert!(!queue.all());
        assert!(!queue.has(&chat));
    }

    #[test]
    fn a_missing_cursor_never_yields_success() {
        for (state, expected) in [
            (State::Cancelled, Outcome::Cancelled),
            (State::Changed, Outcome::Cancelled),
            (State::Busy, Outcome::Failed),
            (State::Connect, Outcome::Failed),
            (State::Retry, Outcome::Failed),
            (State::Partial, Outcome::Partial { added: 0 }),
        ] {
            let mut queue = Requests::default();
            let mut events = vec![];
            queue.begin("UCAS", [Slot::Course(Provider::Ucas)]);
            queue.complete(
                &Slot::Course(Provider::Ucas),
                Report::new(state, "进度"),
                &mut events,
            );
            assert_eq!(checked(&events[0]).outcome, expected);
        }
    }
}
