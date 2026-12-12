use super::{
    requests::{Report, Requests, Slot, State},
    web, Event, Sources,
};
use easyddl_channels::{self as channels, Origin};
use easyddl_courses::{self as courses, Provider, RunOutcome};
use easyddl_domain::{Inbox, Input};
use easyddl_rules::{application_key, Rule};
use std::collections::BTreeSet;

pub(super) fn notice_key(target: &str) -> String {
    match target {
        "QQ" | "WECHAT" => target.to_owned(),
        identity => application_key(identity),
    }
}

fn channel_slot(origin: Origin) -> Option<Slot> {
    match origin {
        Origin::Live => None,
        Origin::History { source, index } => Some(Slot::History(source, index)),
        Origin::Replay { target } => Some(Slot::Replay(notice_key(&target))),
    }
}

impl Requests {
    pub fn discard(&mut self, done: channels::Completion, events: &mut Vec<Event>) {
        if let Some(slot) = channel_slot(done.origin) {
            let state = if done.cancelled {
                State::Cancelled
            } else {
                State::Retry
            };
            self.complete(&slot, Report::new(state, done.text), events);
        }
    }
}

#[derive(Default)]
struct Capture {
    ids: Vec<i64>,
    added: usize,
    changed: Vec<i64>,
}

impl Capture {
    fn apply(&mut self, inbox: &mut Inbox, inputs: Vec<Input>, now: i64) -> Result<(), String> {
        if inputs.is_empty() {
            return Ok(());
        }
        let result = easyddl_ingest::capture(inbox, inputs, now)?;
        self.ids.extend(result.ids);
        self.added = self.added.saturating_add(result.added);
        self.changed.extend(
            result
                .deliveries
                .into_iter()
                .filter(|d| d.changed)
                .map(|d| d.id),
        );
        Ok(())
    }
}

struct ChannelWrite {
    batch: channels::Batch,
    capture: Capture,
}

#[derive(Default)]
pub(super) struct Progress {
    failed: bool,
    added: usize,
    ids: Vec<i64>,
}

#[derive(Default)]
struct CourseWrite {
    changed: bool,
    capture: Capture,
    status: Vec<String>,
    done: Vec<(Provider, bool)>,
}

#[derive(Default)]
pub(super) struct Commit {
    now: i64,
    channels: Vec<ChannelWrite>,
    courses: CourseWrite,
    pub web: web::Write,
    pub learned: Option<usize>,
}

impl Commit {
    pub fn at(now: i64) -> Self {
        Self {
            now,
            ..Self::default()
        }
    }

    pub fn pending(&self) -> bool {
        !self.channels.is_empty()
            || self.courses.changed
            || self.web.pending()
            || self.learned.is_some()
    }
}

impl Sources {
    pub(super) fn poll_channels(
        &mut self,
        inbox: &mut Inbox,
        now: i64,
        commit: &mut Commit,
        events: &mut Vec<Event>,
    ) {
        let Some(channels) = &mut self.channels else {
            return;
        };
        if channels.busy() || self.requests.has(&Slot::Open) || self.requests.has(&Slot::Permission)
        {
            for e in channels.poll(inbox) {
                match e {
                    channels::Event::Status(s) => events.push(Event::Status(s)),
                    channels::Event::Error(s) => events.push(Event::Error(s)),
                    channels::Event::Batch(mut batch) => {
                        let mut capture = Capture::default();
                        let messages = std::mem::take(&mut batch.messages);
                        if let Err(message) = capture.apply(inbox, messages, now) {
                            events.push(Event::Error(message.clone()));
                            if let Some(slot) = channel_slot(batch.origin()) {
                                self.requests.complete(
                                    &slot,
                                    Report::new(State::Retry, message),
                                    events,
                                );
                            }
                        } else {
                            // Even an empty result carries a coverage receipt. Never
                            // advance it before the owner has acknowledged its save.
                            commit.channels.push(ChannelWrite { batch, capture });
                        }
                    }
                }
            }
        }
        if !channels.history_running() {
            channels.set_model_enabled(false);
        }
        for done in channels.take_completed() {
            self.requests.discard(done, events);
        }
        if let Some(open) = channels.take_opened() {
            let report = match open {
                Ok(()) => Report::new(State::Done, "已请求打开客户端。"),
                Err(text) => Report::new(State::Retry, text),
            };
            self.requests.complete(&Slot::Open, report, events);
        }
        if self.requests.has(&Slot::Permission) && channels.notification_code() != "CONNECTING" {
            let state = if channels.listening() {
                State::Done
            } else {
                State::Connect
            };
            let report = Report::new(state, channels.notifications(inbox).text);
            self.requests.complete(&Slot::Permission, report, events);
        }
    }

    fn acknowledge_channel(
        &mut self,
        inbox: &Inbox,
        success: bool,
        write: ChannelWrite,
        changes: &mut Vec<i64>,
        events: &mut Vec<Event>,
    ) {
        let ChannelWrite { batch, capture } = write;
        let slot = channel_slot(batch.origin());
        let report = if success {
            if slot.is_none() {
                changes.extend(capture.changed);
            }
            let state = if !batch.successful() {
                State::Retry
            } else if batch.partial() {
                State::Partial
            } else {
                State::Done
            };
            match self
                .channels_mut()
                .and_then(|c| c.acknowledge(inbox, batch, capture.added))
            {
                Ok(text) => Report::new(state, text),
                Err(message) => Report::new(State::Retry, message),
            }
            .captured(capture.added, capture.ids)
        } else {
            Report::save_error()
        };
        if !report.text.trim().is_empty() {
            events.push(report.status());
        }
        if let Some(slot) = slot {
            self.requests.complete(&slot, report, events);
        }
    }

    pub(super) fn poll_courses(
        &mut self,
        inbox: &mut Inbox,
        now: i64,
        commit: &mut Commit,
        events: &mut Vec<Event>,
    ) {
        if !self.courses.busy() {
            return;
        }
        let tick = &mut commit.courses;
        let updates = self.courses.poll(inbox, now, |data, inputs| {
            tick.capture.apply(data, inputs, now)
        });
        for event in updates {
            match event {
                courses::Event::Changed => tick.changed = true,
                courses::Event::Status(text) => tick.status.push(text),
                courses::Event::Checked(provider, complete) => tick.done.push((provider, complete)),
                other => events.push(Event::Course(other)),
            }
        }
        if !tick.changed {
            self.finish_course(std::mem::take(tick), true, events);
        }
    }

    fn finish_course(&mut self, tick: CourseWrite, success: bool, events: &mut Vec<Event>) {
        if success {
            self.progress.added = self.progress.added.saturating_add(tick.capture.added);
            self.progress.ids.extend(tick.capture.ids);
            events.extend(
                tick.status
                    .into_iter()
                    .filter(|s| !s.is_empty())
                    .map(Event::Status),
            );
        } else {
            self.progress.failed = true;
        }
        for (provider, complete) in tick.done {
            let progress = std::mem::take(&mut self.progress);
            let (state, detail) = if progress.failed {
                (State::Retry, "本次检查未能完整保存，请重试")
            } else {
                match self.courses.outcome(provider) {
                    Some(RunOutcome::Complete) if complete => (State::Done, "课程检查完成"),
                    Some(RunOutcome::Partial) => (State::Partial, "部分课程仍待核对"),
                    Some(RunOutcome::Login) => (State::Connect, "请重新登录后继续"),
                    Some(RunOutcome::Cancelled) => (State::Cancelled, "已取消课程检查"),
                    Some(RunOutcome::Changed) => (State::Changed, "课程汇入范围已变化"),
                    None if complete => (State::Done, "课程检查完成"),
                    _ => (State::Retry, "本次课程检查未完成，请重试"),
                }
            };
            let text = format!(
                "{} · {detail} · 收录 {} 条",
                provider.label(),
                progress.added
            );
            let result = Report::new(state, text).captured(progress.added, progress.ids);
            self.requests
                .complete(&Slot::Course(provider), result, events);
            events.push(Event::Refresh);
        }
    }

    pub(super) fn acknowledge(
        &mut self,
        inbox: &Inbox,
        success: bool,
        mut commit: Commit,
        events: &mut Vec<Event>,
    ) {
        let mut changes = vec![];
        if commit.courses.changed {
            if success {
                changes.append(&mut commit.courses.capture.changed);
            }
            let saved = self.courses.saved(inbox, success);
            let complete = success && saved.is_ok();
            if let Err(message) = saved {
                events.push(Event::Error(message));
            }
            self.finish_course(commit.courses, complete, events);
        }
        for write in commit.channels {
            self.acknowledge_channel(inbox, success, write, &mut changes, events);
        }
        for (slot, report) in
            self.web
                .finish(&self.root, commit.now, success, commit.web, &mut changes)
        {
            if !report.text.trim().is_empty() {
                events.push(report.status());
            }
            self.requests.complete(&slot, report, events);
        }
        if success {
            notify_changes(inbox, changes, events);
            if let Some(count) = commit.learned {
                events.push(Event::Status(format!("已保存 {count} 条通知识别规则。")));
            }
        }
    }
}

fn notify_changes(inbox: &Inbox, ids: Vec<i64>, events: &mut Vec<Event>) {
    if ids.is_empty() || !Rule::from_inbox(inbox).notify_changes {
        return;
    }
    let mut seen = BTreeSet::new();
    for id in ids {
        if !seen.insert(id) {
            continue;
        }
        let Some(item) = inbox.item(id).filter(|i| !i.closed() && !i.sample) else {
            continue;
        };
        let heading = match (
            item.kind.as_str() == "SCHEDULE",
            easyddl_actions::status(item).as_str() == "REOPENED",
        ) {
            (true, true) => "日程已恢复",
            (true, false) => "日程时间已更新",
            (false, true) => "报名已恢复",
            (false, false) => "截止时间已更新",
        };
        events.push(Event::Notify {
            title: format!("EasyDDL · {heading}"),
            message: item.title.clone(),
        });
    }
}
