//! Bounded background HTTPS. The workers only see immutable jobs. Admission,
//! calendar reconciliation and sidecar updates happen in the owning actor.
use super::requests::{Report, Slot, State};
use easyddl_domain::{Fields, Inbox};
use easyddl_feeds::{self as feeds, Check, Job};
use easyddl_rules::website_key;
use std::{
    collections::{BTreeMap, VecDeque},
    path::Path,
    sync::mpsc::{self, Receiver, TryRecvError},
    thread,
};

const WORKERS: usize = 3;
const STORAGE_RETRY: i64 = 60_000;
const WAITING: &str = "网页检查记录暂时无法读取，请稍后重试。";
const WORKER_FAILURE: &str = "暂时无法检查网页源，将稍后重试。";

struct Flight {
    job: Job,
    stale: bool,
    reply: Receiver<Check>,
}

#[derive(Default)]
pub(super) struct Web {
    pub checks: Fields,
    readable: bool,
    due: i64,
    retry: i64,
    waiting: VecDeque<Job>,
    active: Vec<Flight>,
    #[cfg(test)]
    pub fixture: Option<fn(Job, i64) -> Check>,
}

#[derive(Default)]
pub(super) struct Write {
    next: Option<Fields>,
    reports: Vec<(Slot, feeds::Report)>,
}

impl Write {
    pub fn pending(&self) -> bool {
        !self.reports.is_empty()
    }
}

fn key(address: &str, pending: bool) -> String {
    let key = website_key(address);
    if pending {
        format!("pending:{key}")
    } else {
        key
    }
}

fn slot(job: &Job) -> Slot {
    Slot::Web(key(&job.address, job.pending))
}

type Answer = (Slot, Report);

impl Web {
    /// Keep calendar path credentials out of confirmations too. When several
    /// private calendars share a host, distinguish them in subscription order.
    pub fn display(&self, inbox: &Inbox) -> Vec<feeds::Status> {
        let mut rows = feeds::status(inbox, &self.checks);
        let mut labels = BTreeMap::<String, (usize, usize)>::new();
        for row in &rows {
            labels.entry(row.label.clone()).or_default().0 += 1;
        }
        for row in &mut rows {
            if let Some(body) = row.text.strip_prefix(&format!("{} · ", row.label)) {
                row.text = body.to_owned();
            }
            if let Some((total, n)) = labels.get_mut(&row.label) {
                if *total > 1 {
                    *n += 1;
                    row.label = format!("{}（{n}）", row.label);
                }
            }
        }
        rows
    }

    pub fn load(&mut self, root: &Path, now: i64) -> Result<(), String> {
        self.due = now.saturating_add(3500);
        match feeds::read_checks(root) {
            Ok(checks) => {
                self.readable = true;
                self.checks = checks;
                Ok(())
            }
            Err(_) => {
                // Never overwrite an unreadable history with an empty one.
                self.readable = false;
                self.retry = now.saturating_add(STORAGE_RETRY);
                Err(WAITING.into())
            }
        }
    }

    pub fn busy(&self) -> bool {
        !self.waiting.is_empty() || !self.active.is_empty()
    }

    pub fn needs_poll(&self, now: i64) -> bool {
        self.busy() || now >= self.due.max(self.retry)
    }

    pub fn invalidate(&mut self, inbox: &Inbox) -> Vec<Slot> {
        let mut cancelled = Vec::new();
        self.waiting.retain(|job| {
            if job.matches(inbox) {
                return true;
            }
            cancelled.push(slot(job));
            false
        });
        for f in &mut self.active {
            if !f.stale && !f.job.matches(inbox) {
                f.stale = true;
                cancelled.push(slot(&f.job));
            }
        }
        self.due = 0;
        cancelled
    }

    pub fn prune(&mut self, root: &Path, inbox: &Inbox) -> Result<(), String> {
        if self.readable && feeds::prune_checks(inbox, &mut self.checks) {
            feeds::write_checks(root, &self.checks)?;
        }
        Ok(())
    }

    pub fn running(&self, address: &str, pending: bool) -> bool {
        self.waiting
            .iter()
            .chain(self.active.iter().filter(|f| !f.stale).map(|f| &f.job))
            .any(|j| j.address == address && j.pending == pending)
    }

    pub fn manual(&self, inbox: &Inbox, now: i64) -> Result<Vec<Job>, String> {
        if !self.readable {
            return Err(WAITING.into());
        }
        Ok(feeds::plan(inbox, &self.checks, now, true)
            .into_iter()
            .filter(|j| !j.pending)
            .collect())
    }

    pub fn queue(&mut self, inbox: &Inbox, job: Job) -> Result<(), String> {
        if !job.matches(inbox) {
            return Err("网页汇入范围已变化，请重新检查。".into());
        }
        if self.running(&job.address, job.pending) {
            let duplicate = self
                .active
                .iter()
                .filter(|f| !f.stale)
                .map(|f| &f.job)
                .chain(&self.waiting)
                .any(|j| j.address == job.address && j.pending == job.pending && j.matches(inbox));
            if duplicate {
                return Ok(());
            }
            return Err("旧范围仍在结束检查，请稍后重试。".into());
        }
        self.waiting.push_back(job);
        Ok(())
    }

    /// Only dispatch if no uncommitted source changes are visible.
    pub fn dispatch(&mut self, root: &Path, inbox: &Inbox, now: i64) -> Vec<Answer> {
        if !self.readable && (now < self.retry || self.load(root, now).is_err()) {
            return vec![];
        }
        if self.waiting.is_empty() && self.active.is_empty() && now >= self.due.max(self.retry) {
            self.waiting
                .extend(feeds::plan(inbox, &self.checks, now, false));
            // The stored check time can be in the past until success is saved.
            // A failed or empty plan must not create a tight retry loop.
            self.due = feeds::next_due(inbox, &self.checks, now)
                .unwrap_or(i64::MAX)
                .max(now.saturating_add(3500));
        }
        let mut rejected = vec![];
        while self.active.len() < WORKERS {
            let Some(job) = self.waiting.pop_front() else {
                break;
            };
            if !job.matches(inbox) {
                rejected.push((slot(&job), Report::changed()));
                continue;
            }
            let (tx, reply) = mpsc::sync_channel(1);
            let work = job.clone();
            #[cfg(not(test))]
            let fetch = feeds::fetch;
            #[cfg(test)]
            let fetch = self
                .fixture
                .expect("Tests must use a local web source fixture");
            let started = thread::Builder::new()
                .name("easyddl-source-web".into())
                .spawn(move || {
                    let _ = tx.send(fetch(work, now));
                });
            if started.is_err() {
                self.retry = now.saturating_add(STORAGE_RETRY);
                rejected.push((slot(&job), Report::new(State::Retry, WORKER_FAILURE)));
            } else {
                self.active.push(Flight {
                    job,
                    stale: false,
                    reply,
                });
            }
        }
        rejected
    }

    /// On success stage the post-check fields, leaving the visible dashboard
    /// and the durable cursor unchanged until the Inbox save is acknowledged.
    pub fn collect(&mut self, inbox: &mut Inbox, now: i64, write: &mut Write) -> Vec<Answer> {
        let mut rejected = vec![];
        let mut i = 0;
        while i < self.active.len() {
            let response = self.active[i].reply.try_recv();
            if matches!(response, Err(TryRecvError::Empty)) {
                i += 1;
                continue;
            }
            let f = self.active.swap_remove(i);
            let target = slot(&f.job);
            if f.stale {
                continue;
            }
            if !f.job.matches(inbox) {
                rejected.push((target, Report::changed()));
                continue;
            }
            let Ok(check) = response else {
                self.retry = now.saturating_add(STORAGE_RETRY);
                rejected.push((target, Report::new(State::Retry, WORKER_FAILURE)));
                continue;
            };
            if check.address != f.job.address {
                rejected.push((target, Report::changed()));
                continue;
            }
            let mut after = write.next.as_ref().unwrap_or(&self.checks).clone();
            // Feed admission and pending-site verification already validate
            // and commit atomically. No extra Inbox clone per document.
            match feeds::apply(inbox, &mut after, check, now) {
                Ok(r) if r.stale => rejected.push((target, Report::changed())),
                Ok(r) => {
                    write.next = Some(after);
                    write.reports.push((target, r));
                }
                Err(message) => {
                    self.retry = now.saturating_add(STORAGE_RETRY);
                    rejected.push((target, Report::new(State::Retry, message)));
                }
            }
        }
        rejected
    }

    pub fn finish(
        &mut self,
        root: &Path,
        now: i64,
        success: bool,
        write: Write,
        changed: &mut Vec<i64>,
    ) -> Vec<Answer> {
        if !write.pending() {
            return vec![];
        }
        let mut durable = success;
        if let Some(checks) = write.next.filter(|c| success && *c != self.checks) {
            if feeds::write_checks(root, &checks).is_err() {
                durable = false;
            } else {
                self.checks = checks;
            }
        }
        self.due = 0;
        if !durable {
            self.retry = now.saturating_add(STORAGE_RETRY);
        }
        write
            .reports
            .into_iter()
            .map(|(target, r)| {
                if !success {
                    return (target, Report::save_error());
                }
                changed.extend(r.changed_ids);
                let answer = if !durable {
                    Report::new(
                        State::Retry,
                        "已保存事项，但未能保存网页检查记录，将稍后重试。",
                    )
                } else if r.partial {
                    Report::new(State::Partial, r.text)
                } else if r.problem.is_empty() {
                    Report::new(State::Done, r.text)
                } else {
                    Report::new(State::Retry, r.text)
                };
                (target, answer.captured(r.added, r.ids))
            })
            .collect()
    }

    pub fn stop(&mut self) {
        self.waiting.clear();
        self.active.clear();
    }
}
