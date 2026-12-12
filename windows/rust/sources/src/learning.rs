//! Corroborated labels can be learned locally without any model. Only an
//! explicitly authorized Agent session may start an optional model request.
use easyddl_domain::Inbox;
use easyddl_ingest::patterns::{self, Training};
use easyddl_model::{Configuration, DesktopModel};
use serde_json::Value;
use std::{
    path::Path,
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc::{self, Receiver, TryRecvError},
        Arc,
    },
    thread,
};

const INTERVAL: i64 = 45_000;
const RETRY: i64 = 120_000;
const FIELD: &str = "homework.patterns";

#[derive(Default)]
pub(super) struct Learning {
    enabled: bool,
    busy: bool,
    due: i64,
    retry: i64,
    job: Option<Job>,
}

struct Job {
    training: Training,
    config: Configuration,
    permitted: Arc<AtomicBool>,
    result: Receiver<Option<Value>>,
}

impl Drop for Job {
    fn drop(&mut self) {
        self.permitted.store(false, Ordering::Release);
    }
}

impl Learning {
    pub fn resume(&mut self, now: i64) {
        self.due = now.saturating_add(5000);
    }

    pub fn running(&self) -> bool {
        self.job.is_some()
    }

    pub fn needs_poll(&self, now: i64) -> bool {
        self.running() || now >= self.due
    }

    pub fn set_enabled(&mut self, value: bool) {
        if self.enabled == value {
            return;
        }
        self.enabled = value;
        if value {
            self.due = 0;
        } else if let Some(job) = &self.job {
            job.permitted.store(false, Ordering::Release);
        }
    }
    pub fn enabled(&self) -> bool {
        self.enabled
    }

    pub fn set_busy(&mut self, value: bool) {
        self.busy = value;
    }

    /// Keep the old rules and suppress remote diagnostics on malformed output,
    /// a revoked permission or a model change. Local work stays available.
    fn collect(
        &mut self,
        dir: &Path,
        inbox: &mut Inbox,
        now: i64,
    ) -> Result<Option<usize>, String> {
        let Some(job) = &self.job else {
            return Ok(None);
        };
        let reply = match job.result.try_recv() {
            Err(TryRecvError::Empty) => return Ok(None),
            Err(TryRecvError::Disconnected) => None,
            Ok(r) => r,
        };
        let Some(job) = self.job.take() else {
            return Ok(None);
        };
        if !self.enabled
            || !job.permitted.load(Ordering::Acquire)
            || !DesktopModel::new(dir).matches_configuration(&job.config)
            || !job.training.matches(inbox, now)
        {
            return Ok(None);
        }
        let Some(reply) = reply else {
            self.retry = now.saturating_add(RETRY);
            return Ok(None);
        };
        match apply(dir, inbox, now, &job.training, Some(&reply)) {
            Ok(changed) => Ok(changed),
            Err(_) => {
                self.retry = now.saturating_add(RETRY);
                Err("暂未能更新作业识别规则，已保留原有设置。".into())
            }
        }
    }

    pub fn poll(
        &mut self,
        dir: &Path,
        inbox: &mut Inbox,
        now: i64,
        history_running: bool,
    ) -> Result<Option<usize>, String> {
        if history_running || self.busy {
            self.due = now.saturating_add(1000);
            return Ok(None);
        }
        if self.job.is_some() {
            return self.collect(dir, inbox, now);
        }
        if now < self.due {
            return Ok(None);
        }
        self.due = now.saturating_add(INTERVAL);
        if inbox.items.is_empty() && inbox.get(FIELD).is_empty() {
            return Ok(None);
        }
        let training = patterns::training(inbox, now);
        if let Some(count) = apply(dir, inbox, now, &training, None)? {
            // Rebuild the request against the next durable snapshot.
            if self.enabled {
                self.due = now.saturating_add(1000);
            }
            return Ok(Some(count));
        }
        if !self.enabled || now < self.retry {
            return Ok(None);
        }
        let Some(messages) = training.request_messages() else {
            return Ok(None);
        };
        let model = DesktopModel::new(dir);
        let Ok(config) = model.configuration() else {
            return Ok(None);
        };
        if !config.configured() {
            return Ok(None);
        }
        let permitted = Arc::new(AtomicBool::new(true));
        let active = Arc::clone(&permitted);
        let target = config.clone();
        let (tx, result) = mpsc::sync_channel(1);
        // Only vocabulary-limited templates and selected labels are sent. Do
        // not move the training corpus or the Inbox into the network worker.
        let launched = thread::Builder::new()
            .name("easyddl-source-patterns".into())
            .spawn(move || {
                if !model.matches_configuration(&target) || !active.load(Ordering::Acquire) {
                    return;
                }
                let reply = model.learn_homework(&target, messages).ok();
                let _ = tx.send(reply);
            });
        if launched.is_err() {
            self.retry = now.saturating_add(RETRY);
        } else {
            self.job = Some(Job {
                training,
                config,
                permitted,
                result,
            });
        }
        Ok(None)
    }
}

fn apply(
    dir: &Path,
    inbox: &mut Inbox,
    now: i64,
    training: &Training,
    reply: Option<&Value>,
) -> Result<Option<usize>, String> {
    // finish* writes only the homework.patterns property. Avoid copying item
    // bodies on every idle tick and repair atomically when it has changed.
    let mut draft = Inbox::default();
    if let Some(value) = inbox.fields.get(FIELD) {
        draft.set(FIELD, value);
    }
    let count = if reply.is_some() {
        training.finish(&mut draft, reply)?
    } else {
        training.finish_local(&mut draft)?
    };
    if inbox.get(FIELD) == draft.get(FIELD) {
        return Ok(None);
    }
    let mut next = inbox.clone();
    next.set(FIELD, draft.get(FIELD));
    let groups = easyddl_channels::verified_course_groups(dir, &next, now);
    easyddl_ingest::repair_with_groups(&mut next, now, &groups)?;
    *inbox = next;
    Ok(Some(count))
}
