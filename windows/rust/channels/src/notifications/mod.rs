//! Windows notification listener, filtered snapshots and local coverage.
//! No automatic history scans, permission prompts or foreground launches.
mod coverage;
mod intake;
mod wire;

use crate::{
    apps::{bindings, Binding},
    bridge::Task,
    common::*,
    feedback::Signal,
    history::qq_course,
    Batch, Completion, Event, Origin, Receipt,
};
use coverage::{application_scope, Check, Coverage, Outcome};
use easyddl_domain::{Inbox, Input};
use easyddl_ingest::patterns;
use easyddl_rules::Rule;
use easyddl_store::atomic_write;
use std::{
    collections::{BTreeMap, BTreeSet, VecDeque},
    io::ErrorKind,
    path::Path,
    sync::mpsc::{self, Receiver},
    time::{Duration, Instant},
};
use wire::Record;

pub use coverage::{notification_scope, toast_scope};

const MARKER: &str = "notifications.enabled";
pub const NOTIFICATION_SETTINGS: &str = "ms-settings:privacy-notifications";
const EXPIRED: &str = "等待系统通知权限超时，请重新补查。";
const STALE: &str = "通知汇入范围已变化，请重新补查。";
const PAUSED: &str = "系统通知已暂停";
const CANCELLED: &str = "已取消系统通知补查。";
const LIFETIME: i64 = 5 * 60 * 1000;

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct NotificationStatus {
    pub code: String,
    pub text: String,
    pub running: bool,
    pub allowed: bool,
    pub enabled: bool,
    pub replaying: bool,
    pub sources: Vec<SourceStatus>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct SourceStatus {
    /// QQ, WECHAT, or the confirmed application's local identity.
    pub target: String,
    pub label: String,
    pub detail: String,
    pub health: String,
    pub last_body: i64,
    pub checked_at: i64,
    pub readable: usize,
    pub added: usize,
    pub partial: bool,
    pub replaying: bool,
}

pub fn enabled(dir: &Path) -> bool {
    dir.join(MARKER).is_file()
}

fn disable(dir: &Path) -> Result<(), String> {
    match std::fs::remove_file(dir.join(MARKER)) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(()),
        Err(_) => Err("无法保存系统通知暂停设置。".into()),
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct Target {
    id: String,
    label: String,
    scope: String,
    kind: String,
    app: Option<Binding>,
    course: String,
    learned: BTreeSet<String>,
}

impl Target {
    fn source(&self) -> &str {
        if self.app.is_some() {
            "APP"
        } else {
            &self.id
        }
    }

    fn chat(dir: &Path, rule: &Rule, inbox: &Inbox, source: &str) -> Self {
        let homework = rule.for_source(source).kinds.contains("HOMEWORK");
        let course = if source == "QQ" && homework && !rule.current_qq_courses {
            qq_course(dir)
        } else {
            String::new()
        };
        Self {
            id: source.into(),
            label: chat_label(source).into(),
            scope: notification_scope(rule, source),
            kind: String::new(),
            app: None,
            course,
            learned: if homework {
                patterns::recognition_shapes(inbox)
            } else {
                BTreeSet::new()
            },
        }
    }

    fn application(full: &Rule, binding: Binding, kind: &str) -> Self {
        Self {
            id: binding.identity.clone(),
            label: binding.label.clone(),
            scope: application_scope(full, &binding, kind),
            kind: kind.to_owned(),
            app: Some(binding),
            course: String::new(),
            learned: BTreeSet::new(),
        }
    }

    fn all(dir: &Path, inbox: &Inbox) -> Result<BTreeMap<String, Self>, String> {
        let full = Rule::try_from_inbox(inbox)?;
        let mut targets = BTreeMap::new();
        for source in CHATS {
            if toast_scope(&full, source) {
                targets.insert(source.to_owned(), Self::chat(dir, &full, inbox, source));
            }
        }
        for (id, binding) in bindings(inbox)? {
            targets.insert(id, Self::application(&full, binding, ""));
        }
        Ok(targets)
    }

    fn get(dir: &Path, inbox: &Inbox, id: &str, kind: &str) -> Result<Self, String> {
        let full = Rule::try_from_inbox(inbox)?;
        if CHATS.contains(&id) {
            if !toast_scope(&full, id) {
                return Err("当前群聊范围需要从客户端补收聊天历史。".into());
            }
            if !kind.is_empty() {
                return Err("请按 QQ 或微信平台补查系统保留通知。".into());
            }
            Ok(Self::chat(dir, &full, inbox, id))
        } else {
            let binding = bindings(inbox)?
                .remove(id)
                .ok_or("这个应用尚未确认通知汇入范围。")?;
            if !kind.is_empty() && !binding.scope.kinds.contains(kind) {
                return Err(STALE.into());
            }
            Ok(Self::application(&full, binding, kind))
        }
    }

    fn matches(&self, dir: &Path, inbox: &Inbox) -> bool {
        Self::get(dir, inbox, &self.id, &self.kind)
            .as_ref()
            .is_ok_and(|value| value == self)
    }
}

struct Request {
    target: Target,
    started_at: i64,
}

impl Request {
    fn current(&self, stamp: i64) -> bool {
        stamp >= self.started_at && stamp.saturating_sub(self.started_at) < LIFETIME
    }

    fn completion(&self, text: &str, cancelled: bool) -> Completion {
        Completion {
            origin: Origin::Replay {
                target: self.target.id.clone(),
            },
            cancelled,
            text: text.into(),
        }
    }
}

#[derive(Default)]
struct Filtered {
    messages: Vec<Input>,
    signals: Vec<Signal>,
    readable: usize,
}

struct Replay {
    request: Request,
    task: Task<(Filtered, Outcome)>,
}

struct Watch {
    task: Task<()>,
    rx: Receiver<Record>,
    targets: BTreeMap<String, Target>,
    started: Instant,
}

impl Watch {
    fn stop(self) {
        self.task.cancel();
        drop(self.rx);
        // The bridge also watches the parent PID in case of abrupt process exit.
    }
}

pub(crate) struct Notice {
    target: Target,
    generation: u64,
    outcome: Option<Outcome>,
    at: i64,
    readable: usize,
}

impl Notice {
    pub(crate) fn origin(&self) -> Origin {
        if self.outcome.is_some() {
            Origin::Replay {
                target: self.target.id.clone(),
            }
        } else {
            Origin::Live
        }
    }
    pub(crate) fn successful(&self) -> bool {
        self.outcome != Some(Outcome::Unavailable)
    }
    pub(crate) fn partial(&self) -> bool {
        self.outcome == Some(Outcome::Partial)
    }
}

fn batch(target: Target, generation: u64, filtered: Filtered, outcome: Option<Outcome>) -> Event {
    Event::Batch(Batch {
        source: target.source().to_owned(),
        messages: filtered.messages,
        signals: filtered.signals,
        receipt: Receipt::Notice(Box::new(Notice {
            target,
            generation,
            outcome,
            at: now(),
            readable: filtered.readable,
        })),
    })
}

pub(crate) struct Notifications {
    code: &'static str,
    text: String,
    watch: Option<Watch>,
    generation: u64,
    waiting: VecDeque<Request>,
    replay: Option<Replay>,
    completed: Vec<Completion>,
    live: BTreeMap<String, (String, i64)>,
}

impl Default for Notifications {
    fn default() -> Self {
        Self {
            code: "PAUSED",
            text: PAUSED.into(),
            watch: None,
            generation: 0,
            waiting: VecDeque::new(),
            replay: None,
            completed: Vec::new(),
            live: BTreeMap::new(),
        }
    }
}

impl Notifications {
    pub(crate) fn running(&self) -> bool {
        self.watch.is_some()
    }
    pub(crate) fn listening(&self) -> bool {
        self.running() && self.code == "ALLOWED"
    }
    pub(crate) fn code(&self) -> &str {
        self.code
    }
    pub(crate) fn replaying(&self) -> bool {
        self.replay.is_some() || !self.waiting.is_empty()
    }
    fn pending(&self, target: &Target) -> bool {
        self.waiting.iter().any(|r| r.target == *target)
            || self
                .replay
                .as_ref()
                .is_some_and(|r| r.request.target == *target)
    }

    pub(crate) fn status(&self, dir: &Path, inbox: &Inbox) -> NotificationStatus {
        let mut sources = Vec::new();
        let mut targets: Vec<_> = Target::all(dir, inbox)
            .unwrap_or_default()
            .into_values()
            .collect();
        targets.sort_by(|a, b| {
            (a.app.is_some(), &a.label, &a.id).cmp(&(b.app.is_some(), &b.label, &b.id))
        });
        for target in targets {
            let coverage = Coverage::read(dir, &target);
            let last_body = coverage.last_body.max(
                self.live
                    .get(&target.id)
                    .filter(|(s, _)| s == &target.scope)
                    .map_or(0, |(_, t)| *t),
            );
            let latest = coverage.latest.as_ref();
            let latest_failure =
                latest.is_some_and(|c| c.at >= last_body && c.outcome != Outcome::Checked);
            let replaying = self.pending(&target);
            let health = if self.code == "CONNECTING" || replaying {
                "CHECKING"
            } else if !self.listening() {
                "ACTION"
            } else if latest_failure {
                "PARTIAL"
            } else if last_body > 0 {
                "HEALTHY"
            } else {
                "FIRST"
            };
            let mut details = Vec::new();
            if replaying {
                details.push("正在补查系统保留的通知".to_owned());
            }
            if last_body > 0 {
                details.push(format!("最近读到正文 · {}", date(last_body)));
            }
            if let Some(check) = latest {
                details.push(check.describe());
                if check.outcome == Outcome::Checked && check.readable == 0 && check.at >= last_body
                {
                    details.push("暂无留存正文".to_owned());
                }
            }
            if details.is_empty() {
                details.push(format!("等待系统提供{}通知正文", target.label));
            }
            sources.push(SourceStatus {
                target: target.id,
                label: target.label,
                detail: details.join("\n"),
                health: health.into(),
                last_body,
                checked_at: latest.map_or(0, |c| c.at),
                readable: latest.map_or(0, |c| c.readable),
                added: latest.map_or(0, |c| c.added),
                partial: latest_failure,
                replaying,
            });
        }
        NotificationStatus {
            code: self.code.into(),
            text: self.text.clone(),
            running: self.running(),
            allowed: self.listening(),
            enabled: enabled(dir),
            replaying: self.replaying(),
            sources,
        }
    }

    pub(crate) fn start(
        &mut self,
        dir: &Path,
        bridge: &Path,
        inbox: &Inbox,
        ask: bool,
        retained: bool,
    ) -> Result<(), String> {
        if self.running() {
            return self.refresh(dir, bridge, inbox);
        }
        let targets = Target::all(dir, inbox)?;
        if targets.is_empty() {
            return Err("请先确认要接收的通知来源。".into());
        }
        self.connect(bridge, targets, ask, retained)
    }

    fn connect(
        &mut self,
        bridge: &Path,
        targets: BTreeMap<String, Target>,
        ask: bool,
        retained: bool,
    ) -> Result<(), String> {
        let ids = targets.keys().cloned().collect::<BTreeSet<_>>();
        let (tx, rx) = mpsc::sync_channel(256);
        let path = bridge.to_owned();
        let task = Task::spawn("windows-notifications", move |cancel| {
            wire::watch(&path, &ids, ask, retained, tx, &cancel)
        })?;
        self.generation = self.generation.wrapping_add(1);
        self.watch = Some(Watch {
            task,
            rx,
            targets,
            started: Instant::now(),
        });
        self.code = "CONNECTING";
        self.text = "正在检查 Windows 通知权限…".into();
        Ok(())
    }

    pub(crate) fn stop(&mut self, dir: &Path) -> Result<(), String> {
        self.terminate("PAUSED", PAUSED);
        disable(dir)
    }

    fn terminate(&mut self, code: &'static str, text: &str) {
        if let Some(watch) = self.watch.take() {
            watch.stop();
        }
        self.generation = self.generation.wrapping_add(1);
        self.drain(text);
        self.code = code;
        self.text = text.to_owned();
    }

    fn drain(&mut self, text: &str) {
        if let Some(job) = self.replay.take() {
            job.task.cancel();
            self.completed.push(job.request.completion(text, true));
        }
        self.completed
            .extend(self.waiting.drain(..).map(|r| r.completion(text, true)));
    }

    pub(crate) fn cancel_replay(&mut self) {
        self.drain(CANCELLED);
    }

    pub(crate) fn take_completed(&mut self) -> Vec<Completion> {
        std::mem::take(&mut self.completed)
    }

    /// Invalidate in-flight reads before changing the watch filter. Only newly
    /// authorized ranges and learned homework shapes receive a retained replay.
    pub(crate) fn refresh(
        &mut self,
        dir: &Path,
        bridge: &Path,
        inbox: &Inbox,
    ) -> Result<(), String> {
        let targets = match Target::all(dir, inbox) {
            Ok(targets) => targets,
            Err(error) => {
                self.terminate("ERROR", "无法读取通知汇入范围。");
                return Err(error);
            }
        };
        let Some(current) = &self.watch else {
            if self.code == "PAUSED" && enabled(dir) && !targets.is_empty() {
                self.connect(bridge, targets, false, false)?;
            }
            return Ok(());
        };
        if targets == current.targets {
            return Ok(());
        }
        if targets.is_empty() {
            self.terminate("PAUSED", "当前没有可接入的通知范围。");
            return Ok(());
        }
        let changed = targets
            .values()
            .filter(|next| {
                let Some(previous) = current.targets.get(&next.id) else {
                    return true;
                };
                next.scope != previous.scope
                    || next.course != previous.course
                    || !previous.learned.is_superset(&next.learned)
            })
            .cloned()
            .collect::<Vec<_>>();
        let previously_allowed = self.listening();
        if let Some(watch) = self.watch.take() {
            watch.stop();
        }
        if let Some(job) = self.replay.take() {
            job.task.cancel();
            self.waiting.push_front(job.request);
        }
        self.waiting.retain(|r| {
            if r.target.matches(dir, inbox) {
                true
            } else {
                self.completed.push(r.completion(STALE, true));
                false
            }
        });
        if let Err(error) = self.connect(bridge, targets, false, false) {
            self.terminate("ERROR", "通知接入失败，可重试。");
            return Err(error);
        }
        if previously_allowed {
            for target in changed {
                self.enqueue(target);
            }
        }
        Ok(())
    }

    fn enqueue(&mut self, target: Target) {
        if !self.pending(&target) {
            self.waiting.push_back(Request {
                target,
                started_at: now(),
            });
        }
    }

    pub(crate) fn replay(
        &mut self,
        dir: &Path,
        inbox: &Inbox,
        id: &str,
        kind: &str,
    ) -> Result<(), String> {
        if !self.running() {
            return Err("请先接入系统通知。".into());
        }
        let target = Target::get(dir, inbox, id, kind)?;
        self.enqueue(target);
        Ok(())
    }

    fn start_next(&mut self, dir: &Path, bridge: &Path, inbox: &Inbox, events: &mut Vec<Event>) {
        if !self.listening() || self.replay.is_some() {
            return;
        }
        while let Some(request) = self.waiting.pop_front() {
            let invalid = if !request.current(now()) {
                Some(EXPIRED)
            } else if !request.target.matches(dir, inbox) {
                Some(STALE)
            } else {
                None
            };
            if let Some(message) = invalid {
                events.push(Event::Status(message.into()));
                self.completed.push(request.completion(message, true));
                continue;
            }
            let path = bridge.to_owned();
            let target = request.target.clone();
            let settings = Inbox {
                fields: inbox.fields.clone(),
                ..Inbox::default()
            };
            let work = Task::spawn("notification-snapshot", move |cancel| {
                let snapshot = wire::snapshot(&path, &target, &cancel)?;
                let outcome = if !snapshot.available {
                    Outcome::Unavailable
                } else if snapshot.partial {
                    Outcome::Partial
                } else {
                    Outcome::Checked
                };
                cancel.check()?;
                let full = Rule::try_from_inbox(&settings)?;
                let mut filtered = Filtered::default();
                for toast in snapshot.messages {
                    cancel.check()?;
                    filtered.receive(&target, &full, &settings, toast);
                }
                Ok((filtered, outcome))
            });
            match work {
                Ok(task) => {
                    self.replay = Some(Replay { request, task });
                    break;
                }
                Err(error) => {
                    self.completed.push(request.completion(&error, false));
                    events.push(Event::Error(error));
                }
            }
        }
    }

    fn state(&mut self, dir: &Path, code: &str, events: &mut Vec<Event>) {
        match code {
            "ALLOWED" => {
                self.code = "ALLOWED";
                self.text = "系统通知已接入".into();
                if !enabled(dir) && atomic_write(&dir.join(MARKER), b"true").is_err() {
                    events.push(Event::Error(
                        "无法保存通知开启设置，下次启动请重新接入。".into(),
                    ));
                }
            }
            "DENIED" | "NEEDS_PERMISSION" => {
                self.terminate(
                    if code == "DENIED" {
                        "DENIED"
                    } else {
                        "NEEDS_PERMISSION"
                    },
                    "Windows 通知权限未授权",
                );
                if let Err(error) = disable(dir) {
                    events.push(Event::Error(error));
                }
            }
            "NEEDS_PACKAGE" => self.terminate(
                "NEEDS_PACKAGE",
                "需安装 Windows 通知版 MSIX 并从开始菜单打开 EasyDDL。",
            ),
            "DISCONNECTED" => self.terminate("DISCONNECTED", "系统通知接入已断开 · 可重新接入"),
            _ => self.terminate("ERROR", "通知接入失败，可重试。"),
        }
        events.push(if self.listening() {
            Event::Status(self.text.clone())
        } else {
            Event::Error(self.text.clone())
        });
    }

    fn poll_watch(&mut self, dir: &Path, inbox: &Inbox, events: &mut Vec<Event>) {
        let Some(watch) = self.watch.as_ref() else {
            return;
        };
        if self.code == "CONNECTING"
            && watch.started.elapsed() >= Duration::from_millis(LIFETIME as u64)
        {
            self.terminate("ERROR", EXPIRED);
            events.push(Event::Error(EXPIRED.into()));
            return;
        }
        let mut data = Vec::new();
        let mut drained = false;
        for _ in 0..64 {
            let Some(watch) = self.watch.as_ref() else {
                return;
            };
            match watch.rx.try_recv() {
                Ok(Record::State(code)) => self.state(dir, &code, events),
                Ok(Record::Message(toast)) if self.listening() => data.push(toast),
                Ok(Record::Message(_)) => {}
                Err(_) => {
                    drained = true;
                    break;
                }
            }
        }
        let Some(watch) = self.watch.as_ref() else {
            return;
        };
        if drained {
            if let Some(result) = watch.task.poll() {
                if self.listening() {
                    self.state(dir, "DISCONNECTED", events);
                } else {
                    let message = result
                        .err()
                        .unwrap_or_else(|| "通知接入失败，可重试。".into());
                    self.terminate("ERROR", &message);
                    events.push(Event::Error(message));
                }
                return;
            }
        }
        if data.is_empty() {
            return;
        }
        // Re-evaluate admission against the owner's *current* settings. A
        // queued toast never grants access to a removed or changed binding.
        let Ok(rule) = Rule::try_from_inbox(inbox) else {
            return;
        };
        let mut batches: BTreeMap<String, Filtered> = BTreeMap::new();
        let Ok(current) = Target::all(dir, inbox) else {
            return;
        };
        for toast in data {
            let Some(target) = watch
                .targets
                .get(&toast.target)
                .filter(|t| Some(*t) == current.get(&toast.target))
            else {
                continue;
            };
            batches
                .entry(target.id.clone())
                .or_default()
                .receive(target, &rule, inbox, toast);
        }
        for (id, filtered) in batches {
            let Some(target) = current.get(&id) else {
                continue;
            };
            if filtered.readable == 0 {
                continue;
            }
            self.live.insert(id, (target.scope.clone(), now()));
            events.push(batch(target.clone(), self.generation, filtered, None));
        }
    }

    pub(crate) fn poll(
        &mut self,
        dir: &Path,
        bridge: &Path,
        inbox: &Inbox,
        events: &mut Vec<Event>,
    ) {
        self.poll_watch(dir, inbox, events);
        if let Some(result) = self.replay.as_ref().and_then(|r| r.task.poll()) {
            if let Some(job) = self.replay.take() {
                let request = job.request;
                if !self.listening()
                    || !request.target.matches(dir, inbox)
                    || !request.current(now())
                {
                    let message = if request.current(now()) {
                        STALE
                    } else {
                        EXPIRED
                    };
                    self.completed.push(request.completion(message, true));
                    events.push(Event::Status(message.into()));
                } else {
                    match result {
                        Ok((filtered, outcome)) => events.push(batch(
                            request.target,
                            self.generation,
                            filtered,
                            Some(outcome),
                        )),
                        Err(message) => {
                            self.completed.push(request.completion(&message, false));
                            events.push(Event::Error(message));
                        }
                    }
                }
            }
        }
        self.start_next(dir, bridge, inbox, events);
    }

    pub(crate) fn acknowledge(
        &mut self,
        dir: &Path,
        inbox: &Inbox,
        notice: Notice,
        added: usize,
    ) -> Result<String, String> {
        if !self.listening()
            || self.generation != notice.generation
            || !notice.target.matches(dir, inbox)
        {
            return Err(STALE.into());
        }
        let label = &notice.target.label;
        if let Some(outcome) = notice.outcome {
            let check = Check {
                at: notice.at,
                outcome,
                readable: notice.readable,
                added: added.min(notice.readable),
            };
            let status = format!("{label} · {}", check.describe());
            Coverage::remember(dir, &notice.target, Some(check), 0)?;
            return Ok(status);
        }
        if notice.readable > 0 {
            Coverage::remember(dir, &notice.target, None, notice.at)?;
        }
        if added == 0 {
            return Ok(String::new());
        }
        self.text = format!(
            "系统通知已接入\n本次最近收录 · {label} · {}",
            date(notice.at)
        );
        Ok(format!("{label} · 收录 {added} 条"))
    }
}

impl Drop for Notifications {
    fn drop(&mut self) {
        if let Some(watch) = self.watch.take() {
            drop(watch.rx);
            watch.task.stop_and_wait(Duration::from_millis(300));
        }
    }
}

#[cfg(test)]
mod tests;
