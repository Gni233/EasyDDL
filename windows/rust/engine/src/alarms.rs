use super::{Event, Outbox};
use easyddl_domain::Inbox;
use easyddl_reminders::{self as timers, Progress, Reminder, ReminderKey};
use std::{
    collections::{BTreeMap, HashSet},
    fs,
    io::ErrorKind,
    path::Path,
};

/// Keep failed deliveries eligible. Acknowledged but not yet durable receipts
/// are retried locally and suppress duplicate balloons while the disk is busy.
pub(crate) struct Alarms {
    progress: Progress,
    pending: BTreeMap<ReminderKey, Reminder>,
    accepted: BTreeMap<ReminderKey, Reminder>,
    pub next: i64,
    pub allowed: bool,
    pub progress_error: bool,
    pub last_card: Option<(Vec<timers::CardRow>, String)>,
}
impl Alarms {
    pub fn read(root: &Path, now: i64, allowed: bool) -> Self {
        let (progress, error) = match fs::read_to_string(root.join(timers::PROGRESS_FILE)) {
            Ok(data) => (Progress::parse(&data, now), false),
            Err(e) => (Progress::default(), e.kind() != ErrorKind::NotFound),
        };
        Self {
            progress,
            pending: BTreeMap::new(),
            accepted: BTreeMap::new(),
            next: 0,
            allowed,
            progress_error: error,
            last_card: None,
        }
    }
    pub fn observe(&mut self, inbox: &Inbox, now: i64, out: &Outbox) {
        let rows = timers::card_rows(inbox, now);
        let countdown = timers::countdown(&rows, now);
        let card = (rows, countdown);
        if self.last_card.as_ref() != Some(&card) {
            out.send(Event::Card(card.0.clone(), card.1.clone()));
            self.last_card = Some(card.clone());
        }
        let mut next = timers::next_card_change(&card.0, now).unwrap_or(i64::MAX);
        if self.allowed && !self.progress_error {
            let planned = timers::pending(inbox, &self.progress, now);
            let due: HashSet<_> = planned
                .iter()
                .filter(|r| r.at <= now)
                .map(Reminder::key)
                .collect();
            self.pending.retain(|k, _| due.contains(k));
            self.accepted.retain(|k, _| due.contains(k));
            for alert in planned {
                if alert.at > now {
                    next = next.min(alert.at);
                    continue;
                }
                let key = alert.key();
                if self.pending.contains_key(&key) || self.accepted.contains_key(&key) {
                    continue;
                }
                self.pending.insert(key, alert.clone());
                out.send(Event::Offer(alert));
            }
        }
        self.next = next.clamp(now + 50, now + 30_000);
    }
    pub fn answer(&mut self, key: ReminderKey, ok: bool) {
        if let Some(alert) = self.pending.remove(&key) {
            if ok {
                self.accepted.insert(key, alert);
            }
        }
    }
    pub fn has_receipts(&self) -> bool {
        !self.accepted.is_empty()
    }
    pub fn apply(&mut self, inbox: &mut Inbox, dir: &Path, now: i64) -> Result<(), String> {
        let mut staged = self.progress.clone();
        for alert in self.accepted.values() {
            let _ = timers::acknowledge(inbox, &mut staged, alert, now);
        }
        if staged != self.progress {
            let data = staged.encode(now);
            easyddl_store::atomic_write(&dir.join(timers::PROGRESS_FILE), data.as_bytes())?;
            self.progress = staged;
        }
        Ok(())
    }
    /// Write a conservative legacy receipt before the updated inbox is committed.
    /// If that commit fails, the seed still covers the entire original plan.
    pub fn reconcile_plan(
        &mut self,
        before: &Inbox,
        after: &Inbox,
        dir: &Path,
        now: i64,
    ) -> Result<(), String> {
        let mut staged = self.progress.clone();
        let reopened = timers::reset_reopened_receipts(before, after, &mut staged);
        if timers::seed_changed_plans(before, after, &mut staged, now) || reopened {
            if self.progress_error {
                return Err("暂时无法读取提醒记录，请在恢复后重试提醒设置。".into());
            }
            let data = staged.encode(now);
            easyddl_store::atomic_write(&dir.join(timers::PROGRESS_FILE), data.as_bytes())?;
            self.progress = staged;
        }
        Ok(())
    }
    pub fn committed(&mut self) {
        self.accepted.clear();
    }
    pub fn reload_on_error(&mut self, dir: &Path, now: i64) {
        if self.progress_error {
            let retry = Self::read(dir, now, self.allowed);
            if !retry.progress_error {
                self.progress = retry.progress;
                self.progress_error = false;
            }
        }
    }
}
