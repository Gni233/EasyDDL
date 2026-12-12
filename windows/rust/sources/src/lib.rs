//! Desktop source integration. `Sources` lives next to the sole Inbox writer.
//! External jobs return data, never an editable Inbox. No cursor, service
//! success receipt or user notification may get ahead of the durable save.
#![forbid(unsafe_code)]

mod api;
mod capture;
mod checks;
mod controls;
mod dashboard;
mod learning;
mod requests;
mod web;

#[cfg(test)]
mod tests;

pub use api::*;
use capture::{Commit, Progress};
pub use controls::suggestions;
use controls::Prompts;
use easyddl_channels::Channels;
use easyddl_courses::Courses;
use easyddl_domain::{Fields, Inbox};
use requests::{Requests, Slot};
use std::path::{Path, PathBuf};

const OFFLINE: &str = "当前为离线模式，未运行来源服务。";
const STALE: &str = "来源范围已变化，请重新打开来源页核对。";
const NOT_STARTED: &str = "来源服务尚未启动。";
const COURSE_INTERVAL: i64 = 30_000;

pub struct Sources {
    /// Editor owner invokes assignment/preview methods directly. Only Sources
    /// should drain course events and acknowledge course checkpoints.
    pub courses: Courses,
    root: PathBuf,
    channels: Option<Channels>,
    web: web::Web,
    offline: bool,
    started: bool,
    stopped: bool,
    next_course: i64,
    settings: Fields,
    training: learning::Learning,
    prompts: Prompts,
    requests: Requests,
    progress: Progress,
    pending: Option<Commit>,
    queued: Vec<Event>,
}

/// Small, exact snapshot of the settings relevant to jobs. Do not hold copies
/// of message bodies, assignment drafts, learned conversations or sync data.
fn settings(inbox: &Inbox) -> Fields {
    inbox
        .fields
        .iter()
        .filter(|(key, _)| {
            key.starts_with("rule.") && key.as_str() != "rule.memory"
                || key.starts_with("application.")
                || key.starts_with("feed.")
                || matches!(
                    key.as_str(),
                    "feeds"
                        | "pendingWebsites"
                        | "pendingWebAddress"
                        | "calendarAddressPending"
                        | "homework.patterns"
                )
        })
        .map(|(key, value)| (key.clone(), value.clone()))
        .collect()
}

impl Sources {
    pub fn new(root: &Path, bridge: &Path, offline: bool) -> Self {
        Self {
            courses: Courses::new(root),
            root: root.to_owned(),
            channels: (!offline).then(|| Channels::new(root, bridge)),
            web: web::Web::default(),
            offline,
            started: false,
            stopped: false,
            next_course: i64::MAX,
            settings: Fields::default(),
            training: learning::Learning::default(),
            prompts: Prompts::default(),
            requests: Requests::default(),
            progress: Progress::default(),
            pending: None,
            queued: vec![],
        }
    }

    pub fn restrict_to_history(&mut self) {
        if let Some(channels) = &mut self.channels {
            channels.restrict_to_history();
        }
    }

    fn live(&self) -> bool {
        self.started && !self.offline && !self.stopped
    }

    /// Authorization comes from the current explicit Agent mode, never merely
    /// from the existence of saved credentials. The default is local only.
    pub fn set_model_enabled(&mut self, enabled: bool) {
        let enabled = enabled && !self.offline && !self.stopped;
        self.training.set_enabled(enabled);
        if !enabled {
            if let Some(channels) = &mut self.channels {
                channels.set_model_enabled(false);
            }
        }
    }

    pub fn set_model_busy(&mut self, busy: bool) {
        self.training.set_busy(busy);
    }

    pub fn learning(&self) -> bool {
        self.training.running()
    }

    fn active(&self) -> Result<(), String> {
        if self.offline {
            return Err(OFFLINE.into());
        }
        if !self.live() {
            return Err(NOT_STARTED.into());
        }
        Ok(())
    }

    fn channels(&self) -> Result<&Channels, String> {
        self.active()?;
        self.channels.as_ref().ok_or_else(|| NOT_STARTED.into())
    }

    fn channels_mut(&mut self) -> Result<&mut Channels, String> {
        self.active()?;
        self.channels.as_mut().ok_or_else(|| NOT_STARTED.into())
    }

    /// Run once after normal startup. Recovery mode must not implicitly resume
    /// reads. A failed client does not prevent unrelated integrations working.
    pub fn resume(&mut self, inbox: &Inbox, now: i64) -> Result<(), String> {
        if self.offline || self.started {
            return Ok(());
        }
        if self.stopped {
            return Err(NOT_STARTED.into());
        }
        self.started = true;
        self.settings = settings(inbox);
        self.training.resume(now);
        self.next_course = now.saturating_add(6500);
        let checks = self.web.load(&self.root, now);
        let notices = self.channels_mut()?.resume(inbox);
        match (checks, notices) {
            (Err(a), Err(b)) => Err(format!("{a}\n{b}")),
            (a, b) => a.and(b),
        }
    }

    /// Cheap idle path, no disk access or allocation. Do not wake the actor to
    /// re-evaluate coverage on every frame while the window is hidden.
    pub fn needs_poll(&self, now: i64) -> bool {
        !self.queued.is_empty()
            || self.live()
                && self.pending.is_none()
                && (now >= self.next_course
                    || self.courses.busy()
                    || self.web.needs_poll(now)
                    || self.training.needs_poll(now)
                    || self.channels.as_ref().is_some_and(Channels::busy)
                    || self.requests.has(&Slot::Permission)
                    || self.requests.has(&Slot::Open))
    }

    pub fn poll(&mut self, inbox: &mut Inbox, now: i64) -> Vec<Event> {
        let mut events = std::mem::take(&mut self.queued);
        if !self.live() || self.pending.is_some() {
            return events;
        }
        let mut commit = Commit::at(now);
        self.poll_courses(inbox, now, &mut commit, &mut events);
        self.poll_channels(inbox, now, &mut commit, &mut events);
        for (slot, report) in self.web.collect(inbox, now, &mut commit.web) {
            events.push(report.status());
            self.requests.complete(&slot, report, &mut events);
        }

        if !commit.pending() && self.training.needs_poll(now) {
            let running = self
                .channels
                .as_ref()
                .is_some_and(Channels::history_running);
            match self.training.poll(&self.root, inbox, now, running) {
                Ok(count) => commit.learned = count,
                Err(message) => events.push(Event::Error(message)),
            }
        }
        if commit.pending() {
            self.pending = Some(commit);
            events.push(Event::Changed);
        } else {
            // Never open an external connection from an uncommitted rule.
            if now >= self.next_course {
                self.next_course = now.saturating_add(COURSE_INTERVAL);
                match self.courses.auto(inbox, now) {
                    Ok(true) => events.push(Event::Refresh),
                    Ok(false) => {}
                    Err(message) => events.push(Event::Error(message)),
                }
            }
            if self.web.needs_poll(now) {
                let was_running = self.web.busy();
                for (slot, report) in self.web.dispatch(&self.root, inbox, now) {
                    events.push(report.status());
                    self.requests.complete(&slot, report, &mut events);
                }
                if !was_running && self.web.busy() {
                    events.push(Event::Refresh);
                }
            }
        }
        if events
            .iter()
            .any(|e| matches!(e, Event::Status(_) | Event::Error(_) | Event::Checked(_)))
            && !events.iter().any(|e| matches!(e, Event::Refresh))
        {
            events.push(Event::Refresh);
        }
        events
    }

    /// The caller has saved `inbox`, or already restored its preceding version
    /// and supplied `success=false`. Also call after settings or device-sync
    /// transactions initiated by the rest of the application.
    pub fn saved(&mut self, inbox: &Inbox, success: bool) -> Vec<Event> {
        let mut events = vec![];
        if let Some(commit) = self.pending.take() {
            self.acknowledge(inbox, success, commit, &mut events);
            events.push(Event::Refresh);
        }
        if success && self.live() {
            let updated = settings(inbox);
            if updated != self.settings {
                self.settings = updated;
                for slot in self.web.invalidate(inbox) {
                    self.requests
                        .complete(&slot, requests::Report::changed(), &mut events);
                }
                if let Err(message) = self.web.prune(&self.root, inbox) {
                    events.push(Event::Error(message));
                }
                self.next_course = 0;
                self.prompts = Prompts::default();
                if let Some(channels) = &mut self.channels {
                    if let Err(message) = channels.refresh(inbox) {
                        events.push(Event::Error(message));
                    }
                    for done in channels.take_completed() {
                        self.requests.discard(done, &mut events);
                    }
                }
                if !events.iter().any(|e| matches!(e, Event::Refresh)) {
                    events.push(Event::Refresh);
                }
            }
        }
        events
    }

    /// Preserve the notification permission marker. Only an explicit disable
    /// action should clear it. Dropping the channels cancels outstanding reads.
    pub fn stop(&mut self) {
        if self.stopped {
            return;
        }
        self.stopped = true;
        if !self.offline {
            self.courses.stop();
        }
        self.channels.take();
        self.web.stop();
        self.training = learning::Learning::default();
        self.requests = Requests::default();
        self.prompts = Prompts::default();
        self.pending = None;
        self.queued.clear();
    }
}
