//! Native desktop application model. One long-lived thread owns all mutable
//! inbox state. Views only receive immutable, committed revisions. Platform,
//! model and GitHub workers return messages and never borrow the UI thread.
#![forbid(unsafe_code)]
mod alarms;
mod book;
mod cloud;
mod detail;
mod integrations;
mod protocol;

use alarms::Alarms;
use book::Book;
use easyddl_assignments::Assignments;
use easyddl_conversation::{Conversation, Receipt};
use easyddl_sources::{Event as SourceEvent, Sources};
pub use protocol::*;
use std::{
    collections::HashMap,
    path::PathBuf,
    sync::{mpsc, Arc},
    thread,
    time::Duration,
};

pub struct Config {
    pub directory: PathBuf,
    pub bridge: PathBuf,
    pub child: isize,
    /// Disable external data, model and browser calls. Never ship a QA
    /// build with access to a user's actual configuration.
    pub offline: bool,
    pub notification_edition: bool,
    pub dark: bool,
}

#[derive(Clone)]
struct Outbox {
    send: mpsc::Sender<Event>,
    wake: Arc<dyn Fn() + Send + std::marker::Sync>,
}
impl Outbox {
    fn send(&self, event: Event) {
        if self.send.send(event).is_ok() {
            (self.wake)()
        }
    }
    fn error(&self, text: impl Into<String>) {
        self.send(Event::Error(text.into()));
    }
}
enum Input {
    Command(Command),
    Cloud(cloud::Update),
    Stop,
}

pub struct Engine {
    send: mpsc::Sender<Input>,
    events: mpsc::Receiver<Event>,
    thread: Option<thread::JoinHandle<()>>,
}
impl Engine {
    pub fn start(
        config: Config,
        wake: impl Fn() + Send + std::marker::Sync + 'static,
    ) -> Result<Self, String> {
        let (tx, rx) = mpsc::channel();
        let (output, events) = mpsc::channel();
        let out = Outbox {
            send: output,
            wake: Arc::new(wake),
        };
        let send = tx.clone();
        let handle = thread::Builder::new()
            .name("easyddl-inbox".into())
            .stack_size(6 * 1024 * 1024)
            .spawn(move || {
                let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    let actor = Actor::new(config, out.clone(), send)?;
                    actor.run(rx);
                    Ok::<(), String>(())
                }));
                match result {
                    Ok(Ok(())) => (),
                    Ok(Err(message)) => out.send(Event::Fatal(message)),
                    Err(_) => out.send(Event::Fatal(
                        "本机处理已中断。请重新打开 EasyDDL，最近一次成功保存的事项仍在本机。"
                            .into(),
                    )),
                }
                out.send(Event::Stopped);
            })
            .map_err(|_| "无法启动本机处理。")?;
        Ok(Self {
            send: tx,
            events,
            thread: Some(handle),
        })
    }
    pub fn send(&self, command: Command) -> bool {
        self.send.send(Input::Command(command)).is_ok()
    }
    pub fn poll(&self) -> Option<Event> {
        self.events.try_recv().ok()
    }
    pub fn wait(&self, timeout: Duration) -> Option<Event> {
        self.events.recv_timeout(timeout).ok()
    }
}
impl Drop for Engine {
    fn drop(&mut self) {
        let _ = self.send.send(Input::Stop);
        if let Some(handle) = self.thread.take() {
            let _ = handle.join();
        }
    }
}

struct Actor {
    config: Config,
    book: Book,
    out: Outbox,
    alarms: Alarms,
    cloud: cloud::Cloud,
    sources: Sources,
    notes: Conversation,
    work: Assignments,
    receipts: HashMap<u64, Receipt>,
    selection: Option<i64>,
    text_sequence: u64,
    last_thread: u64,
    update_work: bool,
    update_dashboard: bool,
    last_maintenance: i64,
}
fn clock() -> i64 {
    chrono::Utc::now().timestamp_millis()
}
const MAINTENANCE_INTERVAL_MS: u64 = 80;

/// Keep the existing service polling cadence when idle, but wake sooner for
/// a known reminder or card boundary. The same maintenance throttle prevents
/// a due alarm from causing a busy loop just after a maintenance pass.
fn background_wait_ms(hot: bool, now: i64, next_alarm: i64, last_maintenance: i64) -> u64 {
    let poll_ms: u64 = if hot { 90 } else { 650 };
    let until_alarm = next_alarm.saturating_sub(now).max(0) as u64;
    let until_maintenance =
        MAINTENANCE_INTERVAL_MS.saturating_sub(now.abs_diff(last_maintenance));
    poll_ms.min(until_alarm.max(until_maintenance))
}

#[cfg(test)]
mod background_wait_tests {
    use super::background_wait_ms;

    #[test]
    fn idle_receiver_wakes_at_a_nearby_alarm_or_card_boundary() {
        assert_eq!(background_wait_ms(false, 10_000, 10_170, 9_900), 170);
        assert_eq!(background_wait_ms(false, 10_000, 11_000, 9_900), 650);
        assert_eq!(background_wait_ms(true, 10_000, 11_000, 9_900), 90);
    }

    #[test]
    fn due_or_overdue_alarm_waits_only_for_the_existing_throttle() {
        assert_eq!(background_wait_ms(false, 10_000, 10_000, 9_900), 0);
        assert_eq!(background_wait_ms(false, 10_000, 9_999, 9_970), 50);
        assert_eq!(background_wait_ms(false, 10_000, 10_030, 9_970), 50);
        assert_eq!(background_wait_ms(true, 10_000, 10_030, 9_900), 30);
    }

    #[test]
    fn wake_reset_and_wall_clock_jumps_stay_bounded() {
        assert_eq!(background_wait_ms(false, 10_000, 0, 0), 0);
        assert_eq!(background_wait_ms(false, 10_000, 11_000, 10_030), 650);
        assert_eq!(background_wait_ms(false, i64::MIN, i64::MAX, 0), 650);
    }
}

impl Actor {
    fn new(config: Config, out: Outbox, tx: mpsc::Sender<Input>) -> Result<Self, String> {
        let now = clock();
        let dir = &config.directory;
        let book = Book::open(dir)?;
        let guarded = config.offline || book.recovery.is_some();
        let mut sources = Sources::new(dir, &config.bridge, guarded);
        let mut notes = Conversation::new(dir, guarded);
        if !config.notification_edition {
            sources.restrict_to_history();
            notes.restrict_to_history();
        }
        notes.set_system_dark(config.dark);
        let mut work = Assignments::new(dir);
        work.set_offline(guarded);
        let alarms = Alarms::read(dir, now, !guarded);
        let cloud = cloud::Cloud::new(dir, guarded, tx, out.clone(), now);
        let mut actor = Self {
            config,
            out,
            book,
            sources,
            notes,
            work,
            cloud,
            alarms,
            receipts: HashMap::new(),
            selection: None,
            text_sequence: 0,
            last_thread: 0,
            update_work: false,
            update_dashboard: true,
            last_maintenance: now,
        };
        actor.startup(now);
        Ok(actor)
    }
    fn startup(&mut self, now: i64) {
        if let Some(recovery) = &self.book.recovery {
            self.out.send(Event::ReadOnly {
                backup: recovery.backup.clone(),
                skipped: recovery.skipped,
                unreadable: recovery.unreadable || recovery.unsupported_format(),
            });
        } else {
            // Verified groups are local facts, never evidence from a similarly named unrelated group.
            let groups = easyddl_channels::verified_course_groups(
                &self.config.directory,
                &self.book.value,
                now,
            );
            let repaired = easyddl_ingest::repair_with_groups(&mut self.book.value, now, &groups)
                .and_then(|_| self.book.commit(&self.config.directory));
            if let Err(error) = repaired {
                self.book.rollback();
                self.out.error(error);
            }
            if let Err(error) = self.sources.resume(&self.book.value, now) {
                self.out.error(error)
            }
        }
        self.out.send(Event::Saved(self.book.published.clone()));
        self.cloud.snapshot();
        if self.alarms.progress_error {
            self.out.error("提醒记录暂时无法读取，恢复后会自动重试。");
        }
        self.alarms.observe(&self.book.value, now, &self.out);
        self.publish();
    }
    fn run(mut self, rx: mpsc::Receiver<Input>) {
        loop {
            let now = clock();
            let hot = self.notes.busy() || self.sources.needs_poll(now) || !self.work.can_standby();
            let wait = background_wait_ms(hot, now, self.alarms.next, self.last_maintenance);
            let request = rx.recv_timeout(Duration::from_millis(wait));
            let now = clock();
            match request {
                Ok(Input::Stop) | Err(mpsc::RecvTimeoutError::Disconnected) => {
                    self.cloud.cancel();
                    let _ = self.work.close(&mut self.sources.courses);
                    self.sources.stop();
                    break;
                }
                Ok(Input::Command(Command::Close)) => {
                    if let Err(e) = self.work.close(&mut self.sources.courses) {
                        self.out.error(e);
                        continue;
                    }
                    self.cloud.cancel();
                    self.receipt(now);
                    self.sources.stop();
                    break;
                }
                Ok(Input::Command(cmd)) => {
                    if let Err(e) = self.command(cmd, now) {
                        self.book.rollback();
                        self.out.error(e);
                    }
                }
                Ok(Input::Cloud(update)) => self.receive_sync(update, now),
                Err(mpsc::RecvTimeoutError::Timeout) => (),
            }
            // Never wait for the UI or an external connection while doing a
            // single store commit. Poll per service, not per mouse movement.
            if self.last_maintenance.abs_diff(now) >= MAINTENANCE_INTERVAL_MS {
                self.maintain(now);
            }
            self.publish();
        }
    }
    fn command(&mut self, command: Command, now: i64) -> Result<(), String> {
        if self.book.recovery.is_some()
            && !matches!(
                command,
                Command::Wake
                    | Command::CheckLeave(_)
                    | Command::Begin(_)
                    | Command::RetryRecovery
                    | Command::RestoreRecovery
            )
        {
            return Err("当前只读。原文件已经单独备份，可在设置中恢复。".into());
        }
        match command {
            Command::Close => unreachable!(),
            Command::Wake => {
                self.alarms.next = 0;
                self.last_maintenance = 0;
            }
            Command::RetryRecovery | Command::RestoreRecovery => {
                if self.book.recovery.is_none() {
                    return Ok(());
                }
                if matches!(command, Command::RestoreRecovery) {
                    self.book.restore(&self.config.directory)?;
                }
                let book = Book::open(&self.config.directory)?;
                if book.recovery.is_some() {
                    return Err("事项文件仍不完整，请检查备份。".into());
                }
                self.book = book;
                self.out.send(Event::Saved(self.book.published.clone()));
                self.out.send(Event::Recovered);
                // Recreate online-capable services only on the next launch.
                self.out.send(Event::Status(
                    "已读回事项。重新打开 EasyDDL 后会恢复自动汇入。".into(),
                ));
            }
            Command::Begin(Pick { id, remember }) => {
                if remember && self.book.recovery.is_none() {
                    if let Some(id) = id {
                        if easyddl_intake::remember_opened(&mut self.book.value, id, now) {
                            self.commit(now)?;
                        }
                    }
                }
                self.select(id, now);
            }
            Command::Edit(request) => {
                let id = request.id;
                let result = self.book.edit(request, now)?;
                self.commit(now)?;
                if let Some(link) = result.removed.filter(|s| !s.is_empty()) {
                    if let Err(e) = self.work.discard(&mut self.sources.courses, &link) {
                        self.out.error(e);
                    }
                }
                let undo = result.undo.map(|action| EditItem {
                    id,
                    action,
                    observed: self.book.published.clone(),
                });
                self.out.send(Event::Updated {
                    message: result.label.into(),
                    undo,
                });
                if let Some(id) = result.select {
                    self.out.send(Event::Navigate(Destination::Item(id)));
                }
            }
            Command::Sample(action) => {
                let id = match action {
                    Sample::Load => Some(easyddl_actions::load_sample(&mut self.book.value, now)?),
                    Sample::Reschedule => {
                        Some(easyddl_actions::sample_change(&mut self.book.value, now)?)
                    }
                    Sample::Clear => {
                        easyddl_actions::clear_samples(&mut self.book.value, now);
                        None
                    }
                };
                self.commit(now)?;
                if let Some(id) = id {
                    self.out.send(Event::Sample(id));
                } else {
                    self.out
                        .send(Event::Status("已清除示例，其他事项不变".into()));
                }
            }
            Command::Address(calendar, address) => {
                easyddl_feeds::add(&mut self.book.value, &address, calendar)?;
                self.commit(now)?;
                self.out.send(Event::Status(
                    if calendar {
                        "已接入日历"
                    } else {
                        "已接入网页"
                    }
                    .into(),
                ));
                self.out
                    .send(Event::Navigate(Destination::Sources(String::new())));
            }
            Command::ReadUpdates(seq) => {
                easyddl_actions::review_updates(&mut self.book.value, seq);
                self.commit(now)?;
            }
            Command::Source(action, receipt) => self.action(action, receipt, now),
            Command::CancelSource(receipt) => {
                let effects = self.notes.finish(
                    receipt,
                    easyddl_sources::Outcome::Cancelled,
                    "已取消，未开始检查。",
                    now,
                );
                self.effects(effects, now);
            }
            Command::Conversation(chat) => self.conversation(chat, now)?,
            Command::Assignment(id, cmd) => self.answer(id, cmd, now)?,
            Command::Acknowledge(key, ok) => {
                self.alarms.answer(key, ok);
                if ok {
                    self.receipt(now);
                }
            }
            Command::Sync(cmd) => self.cloud.begin(cmd, true)?,
            Command::CheckLeave(reason) => {
                let unsaved = match reason {
                    Leave::Quit => {
                        self.work.needs_exit_confirmation() || self.sources.courses.unsaved()
                    }
                    _ => self.work.needs_leave_confirmation(),
                };
                if reason != Leave::Selection || unsaved {
                    if let Err(message) = self.work.flush() {
                        // A generic error alone would leave the navigation
                        // request pending, preventing another save or exit.
                        self.out.send(Event::LeaveBlocked(reason, message));
                        return Ok(());
                    }
                }
                self.out.send(Event::Leave { reason, unsaved });
            }
        }
        Ok(())
    }
    fn maintain(&mut self, now: i64) {
        self.last_maintenance = now;
        if now >= self.alarms.next || now.saturating_add(31_000) < self.alarms.next {
            self.alarms.reload_on_error(&self.config.directory, now);
            self.receipt(now);
            self.alarms.observe(&self.book.value, now, &self.out);
        }
        self.cloud.poll(now);
        let effects = self.notes.poll(&mut self.book.value, now);
        self.effects(effects, now);
        self.sources.set_model_enabled(self.notes.agent());
        self.sources.set_model_busy(self.notes.busy());
        if self.sources.needs_poll(now) {
            let events = self.sources.poll(&mut self.book.value, now);
            if events.iter().any(|e| matches!(e, SourceEvent::Changed)) {
                if let Err(error) = self.commit(now) {
                    self.out.error(error);
                    return;
                }
            }
            self.source_events(events, now);
        }
        for event in self.work.poll() {
            use easyddl_assignments::Notice;
            match event {
                Notice::Changed => self.update_work = true,
                Notice::Status(t) => self.out.send(Event::Status(t)),
                Notice::FocusPrevious => self.out.send(Event::Focus(true)),
                Notice::FocusNext => self.out.send(Event::Focus(false)),
            }
        }
    }
    fn receipt(&mut self, now: i64) {
        if !self.alarms.has_receipts() {
            return;
        }
        let result = self
            .alarms
            .apply(&mut self.book.value, &self.config.directory, now)
            .and_then(|()| self.commit(now));
        if let Err(error) = result {
            self.book.rollback();
            self.out.error(error);
        } else {
            self.alarms.committed();
        }
    }
    fn commit(&mut self, now: i64) -> Result<(), String> {
        let was = self.book.published.clone();
        let res = self
            .alarms
            .reconcile_plan(&was, &self.book.value, &self.config.directory, now)
            .and_then(|()| self.book.commit(&self.config.directory));
        if res.is_err() {
            self.book.rollback();
        }
        if matches!(res, Ok(true)) {
            self.out.send(Event::Saved(self.book.published.clone()));
            self.alarms.next = 0;
            if self
                .selection
                .is_some_and(|id| was.item(id) != self.book.value.item(id))
            {
                self.select(self.selection, now);
            }
        }
        self.update_dashboard = true;
        let events = self.sources.saved(&self.book.value, res.is_ok());
        self.source_events(events, now);
        res.map(drop)
    }
    fn publish(&mut self) {
        if self.update_dashboard {
            self.update_dashboard = false;
            let dashboard = self.sources.dashboard(&self.book.value, clock());
            self.notes.set_connections(
                dashboard
                    .rows
                    .iter()
                    .map(|r| r.connection.clone())
                    .collect(),
            );
            self.out.send(Event::Dashboard(Box::new(dashboard)));
        }
        if self.notes.revision() != self.last_thread {
            self.last_thread = self.notes.revision();
            self.out.send(Event::Chat(Thread {
                context: self.notes.context(),
                agent: self.notes.agent(),
                configured: self.notes.configured(),
                busy: self.notes.busy(),
                draft: self.notes.draft().to_owned(),
                messages: self.notes.transcript().to_vec(),
                examples: self.notes.examples(),
            }));
        }
        if self.update_work {
            self.update_work = false;
            let view = self.work.view().clone();
            let loading = self.sources.courses.reading(view.id);
            self.out.send(Event::Detail(Box::new(Work {
                course: self
                    .sources
                    .courses
                    .detail(&self.book.value, view.id, clock()),
                view,
                loading,
                dirty: self.work.needs_leave_confirmation(),
                text_sequence: self.text_sequence,
            })));
        }
    }
}
