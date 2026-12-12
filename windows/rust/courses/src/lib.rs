//! Windows course client. The only process launched is the sibling course
//! bridge. Pipe workers never see the inbox. Poll on the owning thread and
//! call Courses::saved after each Event::Changed, including after rollback.
//! No checkpoint, success receipt, or draft retirement is acknowledged before
//! that durable save.
#![forbid(unsafe_code)]

pub mod backfill;
pub mod checks;
pub mod details;
pub mod evidence;
pub mod media;
mod pending;
mod review;
mod run;
pub mod scan;
mod session;
mod state;
#[cfg(test)]
mod tests;
mod wire;

pub use checks::{open_actions, verification, Receipt, Status, Verification};
pub use details::{deadline_gaps, Gap};
pub use easyddl_course_links as links;
pub use links::{assignment_address, assignment_key, assignment_match, Provider, Roster};
pub use review::{detail, Action, Condition, Detail};
pub use state::{
    coverage, remember_login, Checkpoint, Completion, Coverage, Report, Snapshot, State,
};

use checks::Checks;
use details::Attempts;
use easyddl_domain::{Inbox, Input};
use pending::{Queue, Request};
use run::{Mode, Run, Start};
use session::{Binding, Content, Window};
use state::{Plan, RETRY};
use std::collections::BTreeMap;
use std::path::Path;
use wire::Bridge;

/// The browser consumes lines shorter than 32 MiB. Reserve the command
/// prefix and one byte for the line terminator before Base64 expansion.
pub const MAX_DRAFT_JSON: usize = ((32 * 1024 * 1024 - 7) / 4) * 3;
/// Backpressure preserves the live session. Retain pending changes and retry.
pub const COMMAND_RETRY: &str = "课程窗口正在处理前面的操作，请稍后重试。";

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Event {
    Changed,
    Status(String),
    Work(u64, String),
    Closed(u64),
    Checked(Provider, bool),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RunOutcome {
    Complete,
    Partial,
    Login,
    Failed,
    Cancelled,
    Changed,
}

#[derive(Default)]
struct Update {
    changed: bool,
    run: Option<u64>,
    checks: Option<Checks>,
    confirmation: Option<(u64, String)>,
    feedback: Option<String>,
    finish: bool,
}

fn receipt_message(receipt: Receipt) -> &'static str {
    if receipt.status == Status::Submitted {
        "课程平台已确认提交。"
    } else if receipt.reopens() {
        "课程平台更新了该作业，可再次处理。"
    } else {
        "已核对该作业的提交状态。"
    }
}

pub struct Courses {
    bridge: Bridge,
    run: Option<Run>,
    queued: Option<Start>,
    windows: BTreeMap<u64, Window>,
    content: Option<Content>,
    content_attempts: BTreeMap<String, i64>,
    previews: Attempts,
    events: Vec<Event>,
    outcomes: BTreeMap<Provider, RunOutcome>,
    pending: Option<(Update, i64)>,
    next_token: u64,
    retry_after: i64,
    checked_legacy: bool,
}

impl Courses {
    pub fn new(root: &Path) -> Self {
        Self::with_bridge(Bridge::new(root))
    }
    fn with_bridge(bridge: Bridge) -> Self {
        Self {
            bridge,
            run: None,
            queued: None,
            windows: BTreeMap::new(),
            content: None,
            content_attempts: BTreeMap::new(),
            previews: Attempts::default(),
            events: Vec::new(),
            outcomes: BTreeMap::new(),
            pending: None,
            next_token: 1,
            retry_after: 0,
            checked_legacy: false,
        }
    }
    fn token(&mut self) -> u64 {
        let token = self.next_token;
        self.next_token = self.next_token.wrapping_add(1).max(1);
        token
    }
    pub fn running(&self) -> bool {
        self.run.is_some() || self.queued.is_some()
    }
    /// The current run covers the configured scope. A single requested
    /// receipt or a superseded run cannot satisfy a full source check.
    pub fn standard(&self) -> bool {
        self.queued.is_none()
            && self.run.as_ref().is_some_and(|run| {
                run.cancelled.is_none() && !run.exited && matches!(run.mode, Mode::Standard)
            })
    }
    /// A foreground login becomes a background check when the bridge hands
    /// off the authenticated catalog.
    pub fn background(&self) -> bool {
        self.run
            .as_ref()
            .is_some_and(|run| run.background || run.handed_off)
    }
    pub fn active_provider(&self) -> Option<Provider> {
        self.run
            .as_ref()
            .map(|run| run.plan.provider)
            .or_else(|| self.queued.as_ref().map(|s| s.provider))
    }
    pub fn outcome(&self, provider: Provider) -> Option<RunOutcome> {
        self.outcomes.get(&provider).copied()
    }
    pub fn busy(&self) -> bool {
        self.running()
            || self.content.is_some()
            || !self.windows.is_empty()
            || self.pending.is_some()
            || !self.events.is_empty()
    }
    pub fn unsaved(&self) -> bool {
        self.windows
            .values()
            .any(|w| w.dirty && (!w.inline || !w.backed_up))
    }
    pub fn assignment_open(&self, provider: Provider) -> bool {
        self.windows.values().any(|w| {
            w.binding
                .as_ref()
                .is_some_and(|binding| binding.provider == provider)
        })
    }
    pub fn reading(&self, id: i64) -> bool {
        self.content
            .as_ref()
            .is_some_and(|c| c.binding.work.id == id)
    }
    pub fn status(&self, inbox: &Inbox, provider: Provider, now: i64) -> String {
        let root = &self.bridge.root;
        let plan = Plan::read(root, inbox, provider, now);
        let saved = Snapshot::read(root, provider);
        let running = self
            .run
            .as_ref()
            .filter(|r| r.plan.provider == provider && !r.message.is_empty())
            .map(|r| r.message.as_str());
        state::status(root, &plan, saved.as_ref(), now, running, self.retry_after)
    }

    pub fn next_check(&self, inbox: &Inbox, now: i64) -> i64 {
        let root = &self.bridge.root;
        let mut earliest = i64::MAX;
        for &provider in links::ACTIVE_PROVIDERS {
            if self.assignment_open(provider) {
                continue;
            }
            let plan = Plan::read(root, inbox, provider, now);
            if !plan.configured() {
                continue;
            }
            let Some(snapshot) = Snapshot::read(root, provider).filter(|s| s.can_resume(root))
            else {
                continue;
            };
            earliest = earliest.min(snapshot.next_check(root, &plan.scope, now));
            if let Ok(queue) = Queue::read(root) {
                for request in queue.ordered() {
                    if request
                        .item(inbox)
                        .is_some_and(|item| provider.accepts(&item.link))
                    {
                        earliest = earliest.min(request.earliest);
                    }
                }
            }
        }
        earliest.max(self.retry_after)
    }

    pub fn open(
        &mut self,
        inbox: &Inbox,
        provider: Provider,
        background: bool,
        now: i64,
    ) -> Result<(), String> {
        self.start(
            inbox,
            Start {
                provider,
                mode: Mode::Standard,
                background,
            },
            now,
        )
    }

    fn start(&mut self, inbox: &Inbox, start: Start, now: i64) -> Result<(), String> {
        if self.pending.is_some() {
            return Err("正在保存上次检查结果，请稍后重试。".into());
        }
        if self.assignment_open(start.provider) && start.background {
            return Err("请先完成当前作答，再核对课程。".into());
        }
        if let Some(run) = self.run.as_mut() {
            if !start.background && (run.background || run.handed_off) && self.queued.is_none() {
                self.queued = Some(start);
                run.cancel(RunOutcome::Cancelled);
                return Ok(());
            }
            return Err("课程窗口已打开，请先完成当前检查。".into());
        }
        let provider = start.provider;
        let token = self.token();
        let run = match Run::start(&self.bridge, start, token, inbox, now, &mut self.previews) {
            Ok(run) => run,
            Err(error) => {
                if provider.active() && error.starts_with("课程组件") {
                    let root = &self.bridge.root;
                    let plan = Plan::read(root, inbox, provider, now);
                    self.retry_after = now.saturating_add(RETRY);
                    Snapshot::failed(root, provider, State::Error, &plan.scope, now)?;
                }
                return Err(error);
            }
        };
        self.content.take();
        self.run = Some(run);
        Ok(())
    }

    pub fn cancel(&mut self) {
        if let Some(queued) = self.queued.take() {
            self.terminal(queued.provider, RunOutcome::Cancelled);
        }
        if let Some(run) = self.run.as_mut() {
            run.cancel(RunOutcome::Cancelled);
        }
    }

    /// Check an existing assignment or a notice with verified class evidence.
    /// A review never opts the user into importing new homework.
    pub fn review(
        &mut self,
        inbox: &Inbox,
        id: i64,
        interactive: bool,
        now: i64,
    ) -> Result<(), String> {
        let item = inbox
            .item(id)
            .filter(|item| {
                item.kind == "HOMEWORK" && !item.sample && !easyddl_actions::source_closed(item)
            })
            .ok_or("这条作业已不可用。")?;
        if let Some(binding) = Binding::new(inbox, id) {
            let provider = binding.provider;
            let course =
                state::target(item, provider, state::cutoff(now)).filter(|t| links::exact_class(t));
            if let Some(course) = course {
                let request = Request {
                    work: binding.work,
                    key: binding.key,
                    at: now,
                    earliest: now,
                    retry: false,
                    submitted_only: false,
                };
                self.start(
                    inbox,
                    Start {
                        provider,
                        mode: Mode::Return {
                            request,
                            course,
                            queued: false,
                        },
                        background: !interactive,
                    },
                    now,
                )
            } else if easyddl_rules::Rule::from_inbox(inbox).course_homework(provider.name()) {
                self.open(inbox, provider, !interactive, now)
            } else {
                Err("这份作业当前不在自动核对范围。".into())
            }
        } else {
            let root = &self.bridge.root;
            let groups = easyddl_channels::verified_course_groups(root, inbox, now);
            let target = backfill::review_targets(inbox, &groups, now)
                .remove(&id)
                .filter(|target| target.provider.active() && links::exact_class(&target.course))
                .ok_or("暂时无法确认该作业对应的课程班级。")?;
            let provider = target.provider;
            let plan = Plan::read(root, inbox, provider, now);
            if !plan.homework
                && !plan
                    .reviewed
                    .iter()
                    .any(|t| links::matches_class(t, &target.course))
            {
                return Err("这份作业当前不在自动核对范围。".into());
            }
            let keys = backfill::notice_keys(inbox, &target, &groups, &plan.scope, now);
            if !keys.contains_key(&id) {
                return Err("作业来源已变化，请重新选择。".into());
            }
            self.start(
                inbox,
                Start {
                    provider,
                    mode: Mode::Notice { target, keys },
                    background: !interactive,
                },
                now,
            )
        }
    }

    /// Advance scheduled, previously authorized work. Disabled login or a
    /// missing session cannot open an interactive sign-in from this path.
    pub fn auto(&mut self, inbox: &Inbox, now: i64) -> Result<bool, String> {
        if self.running() || self.pending.is_some() || now < self.retry_after {
            return Ok(false);
        }
        if !self.checked_legacy {
            Snapshot::restore_legacy(&self.bridge.root, inbox)?;
            self.checked_legacy = true;
        }
        if !remember_login(&self.bridge.root) {
            return Ok(false);
        }
        if self.start_return(inbox, now)? {
            return Ok(true);
        }
        let plans: Vec<_> = links::ACTIVE_PROVIDERS
            .iter()
            .filter(|provider| !self.assignment_open(**provider))
            .filter_map(|&provider| {
                let plan = Plan::read(&self.bridge.root, inbox, provider, now);
                if !plan.configured() {
                    return None;
                }
                let saved = Snapshot::read(&self.bridge.root, provider)
                    .filter(|s| s.can_resume(&self.bridge.root))?;
                let next = saved.next_check(&self.bridge.root, &plan.scope, now);
                Some((provider, plan, next))
            })
            .collect();
        if let Some((provider, _, _)) = plans
            .iter()
            .filter(|(_, _, next)| *next <= now)
            .min_by_key(|(_, _, next)| *next)
        {
            self.open(inbox, *provider, true, now)?;
            return Ok(true);
        }
        if self.content.is_some() {
            return Ok(false);
        }
        self.content_attempts
            .retain(|_, at| now >= *at && now.saturating_sub(*at) < RETRY);
        if plans.iter().all(|(_, p, _)| p.catalog_only()) {
            return Ok(false);
        }
        let resolver = easyddl_dates::DeadlineResolver::from_inbox(inbox);
        let next = inbox
            .items
            .iter()
            .filter(|item| !item.closed() && details::needs_content(item))
            .filter(|item| {
                plans
                    .iter()
                    .any(|(p, plan, _)| !plan.catalog_only() && p.accepts(&item.link))
            })
            .filter(|item| {
                assignment_key(&item.link)
                    .is_some_and(|key| !self.content_attempts.contains_key(&key))
            })
            .filter_map(|item| {
                let at = resolver
                    .effective(item)
                    .map(|d| d.order())
                    .unwrap_or(i64::MAX);
                (at >= now).then_some((at, std::cmp::Reverse(item.updated), item.id))
            })
            .min();
        if let Some((_, _, id)) = next {
            return self.content(inbox, id, false, now);
        }
        Ok(false)
    }

    fn start_return(&mut self, inbox: &Inbox, now: i64) -> Result<bool, String> {
        let mut queue = Queue::read(&self.bridge.root)?;
        for request in queue.ordered() {
            if request.earliest > now {
                break;
            }
            let bound = request.item(inbox).and_then(|item| {
                let provider = Provider::for_assignment(&item.link)?;
                let course = state::target(item, provider, state::cutoff(now))
                    .filter(|s| links::exact_class(s))?;
                Some((item, provider, course))
            });
            let Some((item, provider, course)) = bound.filter(|_| !request.expired(now)) else {
                queue.finish(&self.bridge.root, &request, true, now)?;
                continue;
            };
            if !provider.active() || self.assignment_open(provider) {
                continue;
            }
            let checks = Checks::read(&self.bridge.root, provider, now)?;
            let prior = if request.submitted_only {
                checks.exact(&request.key)
            } else {
                checks.detail(&request.key).receipt
            };
            if prior.is_some_and(|r| {
                request.accepts(r)
                    && (r.status != Status::Submitted || item.submitted)
                    && (!r.reopens() || !item.submitted)
            }) {
                queue.finish(&self.bridge.root, &request, true, now)?;
                continue;
            }
            if !Snapshot::read(&self.bridge.root, provider)
                .is_some_and(|s| s.can_resume(&self.bridge.root))
            {
                continue;
            }
            let start = Start {
                provider,
                mode: Mode::Return {
                    request: request.clone(),
                    course,
                    queued: true,
                },
                background: true,
            };
            if let Err(e) = self.start(inbox, start, now) {
                queue.finish(&self.bridge.root, &request, false, now)?;
                return Err(e);
            }
            return Ok(true);
        }
        Ok(false)
    }

    pub fn content(
        &mut self,
        inbox: &Inbox,
        id: i64,
        force: bool,
        now: i64,
    ) -> Result<bool, String> {
        if self.reading(id) {
            return Ok(true);
        }
        let Some(item) = inbox
            .item(id)
            .filter(|item| force || details::needs_content(item))
        else {
            return Ok(false);
        };
        let Some(binding) = Binding::new(inbox, item.id).filter(|s| s.provider.active()) else {
            return Ok(false);
        };
        if !force
            && (self.content.is_some()
                || self.running()
                || self.assignment_open(binding.provider)
                || !Snapshot::read(&self.bridge.root, binding.provider)
                    .is_some_and(|s| s.can_resume(&self.bridge.root))
                || self
                    .content_attempts
                    .get(&binding.key)
                    .is_some_and(|at| now >= *at && now.saturating_sub(*at) < RETRY))
        {
            return Ok(false);
        }
        self.content_attempts.insert(binding.key.clone(), now);
        self.content = Some(Content::open(&self.bridge, binding, force)?);
        Ok(true)
    }

    pub fn assignment(
        &mut self,
        inbox: &Inbox,
        id: i64,
        hwnd: isize,
        attachment: &str,
    ) -> Result<u64, String> {
        let binding = Binding::new(inbox, id).ok_or("作业入口无法识别。")?;
        if let Some(window) = self.windows.values().find(|w| {
            w.binding.as_ref().is_some_and(|b| b.key == binding.key)
                && w.attachment == attachment
                && w.inline == (hwnd != 0)
        }) {
            if window.inline {
                window.command("show")?;
                return Ok(window.token);
            }
            return Err("该作业的作答窗口已打开。".into());
        }
        let token = self.token();
        let window = Window::assignment(
            &self.bridge,
            token,
            binding,
            hwnd,
            attachment,
            chrono::Utc::now().timestamp_millis(),
        )?;
        if self.reading(id) {
            self.content.take();
        }
        self.windows.insert(token, window);
        Ok(token)
    }
    pub fn preview(&mut self, address: &str, hwnd: isize) -> Result<u64, String> {
        let token = self.token();
        let window = Window::preview(&self.bridge, token, address, hwnd)?;
        self.windows.insert(token, window);
        Ok(token)
    }
    pub fn command(&self, token: u64, cmd: &str) -> Result<(), String> {
        self.windows
            .get(&token)
            .ok_or("课程窗口已关闭。")?
            .command(cmd)
    }
    pub fn close(&mut self, token: u64) {
        if self.windows.remove(&token).is_some() {
            self.events.push(Event::Closed(token));
        }
    }

    fn terminal(&mut self, provider: Provider, outcome: RunOutcome) {
        self.outcomes.insert(provider, outcome);
        self.events
            .push(Event::Checked(provider, outcome == RunOutcome::Complete));
    }
    fn finish_run(&mut self, inbox: &Inbox, now: i64) {
        if let Some(run) = self.run.take() {
            self.terminal(run.plan.provider, run.outcome.unwrap_or(RunOutcome::Failed));
        }
        if let Some(requested) = self.queued.take() {
            let provider = requested.provider;
            if let Err(error) = self.start(inbox, requested, now) {
                self.events.push(Event::Status(error));
                self.terminal(provider, RunOutcome::Failed);
            }
        }
    }

    fn fail_run(&mut self, inbox: &Inbox, now: i64) {
        self.retry_after = now.saturating_add(RETRY);
        if let Some(run) = self.run.as_mut() {
            run.outcome = Some(RunOutcome::Failed);
            if let Err(e) = Snapshot::failed(
                &self.bridge.root,
                run.plan.provider,
                State::Error,
                &run.plan.scope,
                now,
            ) {
                self.events.push(Event::Status(e));
            }
        }
        self.finish_run(inbox, now);
    }

    fn commit(&mut self, inbox: &Inbox, update: Update, now: i64) -> Result<(), String> {
        if let Some(checks) = update.checks {
            checks.save(&self.bridge.root)?;
        }
        if let Some((token, id)) = update.confirmation {
            if let Some(window) = self.windows.get_mut(&token) {
                window.confirm(&id)?;
            }
        }
        if let Some(message) = update.feedback {
            self.events.push(Event::Status(message));
        }
        if let Some(run) = self.run.as_mut().filter(|r| Some(r.token) == update.run) {
            if update.finish && run.cancelled.is_none() {
                if let Some(message) = run.commit(&self.bridge.root, inbox, now)? {
                    self.events.push(Event::Status(message));
                }
            }
            if run.exited {
                self.finish_run(inbox, now);
            }
        }
        Ok(())
    }
    fn apply(&mut self, inbox: &Inbox, update: Update, now: i64) -> Result<(), String> {
        if update.changed {
            self.pending = Some((update, now));
            self.events.push(Event::Changed);
            Ok(())
        } else {
            self.commit(inbox, update, now)
        }
    }

    /// Acknowledge the preceding Changed event. Pass false after rollback.
    pub fn saved(&mut self, inbox: &Inbox, success: bool) -> Result<(), String> {
        let Some((update, now)) = self.pending.take() else {
            return Ok(());
        };
        let from_run = update.run.is_some();
        let result = if success {
            self.commit(inbox, update, now)
        } else {
            Err("课程结果未能保存，稍后重新核对。".into())
        };
        if result.is_err() && from_run {
            self.fail_run(inbox, now);
        }
        result
    }

    pub fn poll(
        &mut self,
        inbox: &mut Inbox,
        now: i64,
        mut capture: impl FnMut(&mut Inbox, Vec<Input>) -> Result<(), String>,
    ) -> Vec<Event> {
        if self.pending.is_some() {
            return std::mem::take(&mut self.events);
        }
        let tokens = self.windows.keys().copied().collect::<Vec<_>>();
        // Give confirmations and work-window lifecycle messages precedence
        // over catalog pages, without monopolizing the native event loop.
        for token in tokens {
            for _ in 0..16 {
                let Some(window) = self.windows.get_mut(&token) else {
                    break;
                };
                let Some(message) = window.next() else {
                    break;
                };
                let result =
                    window.consume(&self.bridge.root, inbox, now, message, &mut self.events);
                let closed = window.closed;
                if let Err(e) = result.and_then(|update| self.apply(inbox, update, now)) {
                    self.events.push(Event::Status(e));
                }
                if closed {
                    self.close(token);
                }
                if closed || self.pending.is_some() {
                    break;
                }
            }
            if self.pending.is_some() {
                break;
            }
        }
        if self.pending.is_none() {
            if let Some(update) = self
                .content
                .as_mut()
                .and_then(|content| content.poll(inbox))
            {
                self.content.take();
                if let Err(e) = self.apply(inbox, update, now) {
                    self.events.push(Event::Status(e));
                }
            }
        }
        if self.pending.is_none() {
            for _ in 0..24 {
                let Some(run) = self.run.as_mut() else {
                    break;
                };
                let Some(message) = run.next() else {
                    break;
                };
                match run.current(&self.bridge.root, inbox, now) {
                    Ok(false) => run.cancel(RunOutcome::Changed),
                    Err(e) => {
                        self.events.push(Event::Status(e));
                        self.fail_run(inbox, now);
                        break;
                    }
                    Ok(true) => {}
                }
                let token = run.token;
                let result = run.consume(
                    &self.bridge.root,
                    inbox,
                    now,
                    message,
                    &mut self.previews,
                    &mut capture,
                );
                if let Err(e) = result.and_then(|update| self.apply(inbox, update, now)) {
                    self.events.push(Event::Status(e));
                    self.fail_run(inbox, now);
                    break;
                }
                if self.pending.is_some() || self.run.as_ref().is_none_or(|r| r.token != token) {
                    break;
                }
            }
        }
        std::mem::take(&mut self.events)
    }

    pub fn stop(&mut self) {
        self.pending.take();
        self.queued.take();
        self.run.take();
        self.content.take();
        self.windows.clear();
        self.events.clear();
    }
}

impl Drop for Courses {
    fn drop(&mut self) {
        self.stop();
    }
}
