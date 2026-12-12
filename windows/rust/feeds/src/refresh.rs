//! A plan is a local, immutable snapshot of each source needed by a worker.
//! Network I/O never holds the inbox writer. Recheck the plan before applying.
use crate::{
    checks::{prune_checks, Metadata, Record},
    html::verify::confirm,
    list,
    load::{offline_mime, Request},
    net::{source_url, verified_url, Failure, Https, Reply, Session, Transport},
    pending::{complete, pending, Pending, Verified},
    safe_message,
    selection::Selection,
    MAX_BYTES, TOO_BIG,
};
use easyddl_domain::{Fields, Inbox, Input};
use easyddl_rules::Rule;
use std::{
    collections::VecDeque,
    sync::{mpsc, Mutex},
    thread,
    time::Duration,
};
use url::Url;

#[derive(Clone)]
enum Task {
    Feed(Box<Request>),
    Verify(Box<Pending>),
}

#[derive(Clone)]
pub struct Job {
    /// Internal identifier. Show label(address) or Status.label to the user.
    pub address: String,
    pub pending: bool,
    task: Task,
}
impl Job {
    fn intact(&self) -> bool {
        match &self.task {
            Task::Feed(request) => !self.pending && request.address == self.address,
            Task::Verify(row) => self.pending && row.address == self.address,
        }
    }
    pub fn matches(&self, inbox: &Inbox) -> bool {
        if !self.intact() {
            return false;
        }
        let Ok(rule) = Rule::try_from_inbox(inbox) else {
            return false;
        };
        match &self.task {
            Task::Feed(request) => {
                rule.uses_web(&self.address)
                    && list(inbox).contains(&self.address)
                    && Selection::for_feed(&rule, &self.address).schedule_key
                        == request.selection.schedule_key
            }
            Task::Verify(row) => rule.sources.contains("IMPORT") && pending(inbox).contains(row),
        }
    }
}

/// Calculate the next wake-up without materializing any follow-up evidence.
pub fn next_due(inbox: &Inbox, checks: &Fields, now: i64) -> Option<i64> {
    let rule = Rule::try_from_inbox(inbox).ok()?;
    let feeds = list(inbox)
        .into_iter()
        .filter(|address| rule.uses_web(address))
        .map(|address| {
            let selection = Selection::for_feed(&rule, &address);
            Record::read(checks, &address).next(&selection.schedule_key, now)
        });
    let proposals = pending(inbox)
        .into_iter()
        .filter(|row| row.next >= 0 && rule.sources.contains("IMPORT"))
        .map(|row| row.next);
    feeds.chain(proposals).min()
}

/// Force only bypasses the ordinary per-feed schedule. Failed proposals wait
/// for their own retry time or a deliberate correction/retry by the user.
pub fn plan(inbox: &Inbox, checks: &Fields, now: i64, force: bool) -> Vec<Job> {
    let Ok(rule) = Rule::try_from_inbox(inbox) else {
        return Vec::new();
    };
    let mut jobs = Vec::new();
    for address in list(inbox) {
        if !rule.uses_web(&address) {
            continue;
        }
        let mut selection = Selection::for_feed(&rule, &address);
        let previous = Record::read(checks, &address);
        if !force && previous.next(&selection.schedule_key, now) > now {
            continue;
        }
        selection.collect_topics(inbox, &address);
        let request = Request {
            address: address.clone(),
            selection,
            previous,
        };
        jobs.push(Job {
            address,
            pending: false,
            task: Task::Feed(Box::new(request)),
        })
    }
    if rule.sources.contains("IMPORT") {
        for row in pending(inbox)
            .into_iter()
            .filter(|p| p.next >= 0 && p.next <= now)
        {
            jobs.push(Job {
                address: row.address.clone(),
                pending: true,
                task: Task::Verify(Box::new(row)),
            })
        }
    }
    jobs
}

enum Outcome {
    Read(Box<Metadata>),
    Verified(Verified),
    Failed(Failure),
}

pub struct Check {
    pub address: String,
    pub entries: Vec<Input>,
    pub problem: String,
    job: Job,
    outcome: Outcome,
}

pub(crate) fn run(job: Job, now: i64, transport: &dyn Transport) -> Check {
    let mut entries = Vec::new();
    let mut problem = String::new();
    let checked = if !job.intact() {
        Err("网页来源已更改。".into())
    } else {
        match &job.task {
            Task::Feed(request) => request.load(transport, now).map(|loaded| {
                entries = loaded.entries;
                Outcome::Read(Box::new(loaded.metadata))
            }),
            Task::Verify(row) => {
                verified_url(&row.address)
                    .map_err(Failure::from)
                    .and_then(|site| {
                        let mut session = Session::new(site, transport, 20);
                        confirm(&mut session, &row.publisher, &row.section, now)
                            .map(Outcome::Verified)
                    })
            }
        }
    };
    let outcome = checked.unwrap_or_else(|failure| {
        problem = safe_message(&failure.message);
        Outcome::Failed(failure)
    });
    Check {
        address: job.address.clone(),
        entries,
        problem,
        job,
        outcome,
    }
}

pub fn fetch(job: Job, now: i64) -> Check {
    run(job, now, &Https::default())
}

/// Offline replay accepts only a configured address. It cannot verify or
/// promote an untrusted site, and never dereferences links in the document.
pub fn from_bytes(job: Job, now: i64, body: &[u8]) -> Check {
    struct Single<'a> {
        url: Option<Url>,
        body: &'a [u8],
    }
    impl Transport for Single<'_> {
        fn read(&self, destination: &Url, _: Duration) -> Result<Reply, Failure> {
            if self.url.as_ref() != Some(destination) {
                return Err(Failure::http(404));
            }
            if self.body.len() > MAX_BYTES {
                return Err(TOO_BIG.into());
            }
            Ok(Reply {
                status: 200,
                bytes: self.body.to_vec(),
                mime: offline_mime(self.body),
                ..Reply::default()
            })
        }
    }
    let url = if job.pending {
        None
    } else {
        source_url(&job.address).ok()
    };
    run(job, now, &Single { url, body })
}

/// Run on a background thread. At most three documents are in flight. The
/// receiver is serial and the queue is bounded even when the writer is busy.
pub fn refresh(jobs: Vec<Job>, now: i64, mut receive: impl FnMut(Check)) {
    let n = jobs.len().min(3);
    let queue = Mutex::new(VecDeque::from(jobs));
    let next = || queue.lock().ok()?.pop_front();
    let (results, incoming) = mpsc::sync_channel(3);
    thread::scope(|scope| {
        for _ in 0..n {
            let tx = results.clone();
            if thread::Builder::new()
                .spawn_scoped(scope, move || {
                    while let Some(job) = next() {
                        if tx.send(fetch(job, now)).is_err() {
                            break;
                        }
                    }
                })
                .is_err()
            {
                break;
            }
        }
        drop(results);
        for check in incoming {
            receive(check)
        }
    });
    // In case a low-resource system could not start any worker.
    while let Some(job) = next() {
        receive(fetch(job, now))
    }
}

#[derive(Clone, Default, PartialEq, Eq)]
pub struct Report {
    pub address: String,
    pub added: usize,
    pub changed: usize,
    pub ids: Vec<i64>,
    pub refs: Vec<(i64, String)>,
    pub stale: bool,
    pub connected: bool,
    pub problem: String,
    pub text: String,
    pub partial: bool,
    pub changed_ids: Vec<i64>,
}

impl Report {
    fn stale(mut self) -> Self {
        self.stale = true;
        self.text = "订阅或检查记录已更改，已忽略这次结果。".into();
        self
    }
    fn imported(
        &mut self,
        inbox: &mut Inbox,
        entries: Vec<Input>,
        metadata: &Metadata,
        now: i64,
    ) -> Result<(), String> {
        let count = entries.len();
        let batch = easyddl_ingest::capture(inbox, entries, now)?;
        self.added = batch.added;
        self.changed = batch.changed;
        self.ids = batch.ids;
        for delivery in batch.deliveries {
            if delivery.changed && delivery.id > 0 && !self.changed_ids.contains(&delivery.id) {
                self.changed_ids.push(delivery.id);
            }
            self.refs.extend(delivery.refs);
        }
        if let Some(coverage) = &metadata.calendar {
            // A first absence starts a grace period. Only a confirmed absence
            // is user-visible, and only that transition creates an activity.
            let before = inbox.clone();
            let mut removed = false;
            for item in &mut inbox.items {
                if coverage.reconcile(item) && item.general.ends_with("\tSOURCE_MISSING") {
                    removed = true;
                    if !self.changed_ids.contains(&item.id) {
                        self.changed += 1;
                        self.changed_ids.push(item.id);
                    }
                    if !self.ids.contains(&item.id) {
                        self.ids.push(item.id)
                    }
                }
            }
            if removed {
                easyddl_actions::mark_changes(&before, inbox, now)
            }
        }
        self.partial = metadata.partial();
        let progress = if self.partial {
            "已读取部分内容"
        } else {
            "已更新"
        };
        self.text = format!(
            "{progress}，读取 {count} 条，新增 {} 条，变更 {} 条。",
            self.added, self.changed
        );
        Ok(())
    }
}

/// Apply only to the current subscription and latest check state. A failure
/// updates retry timing while retaining all previous successful coverage.
pub fn apply(
    inbox: &mut Inbox,
    checks: &mut Fields,
    check: Check,
    now: i64,
) -> Result<Report, String> {
    let Check {
        address,
        entries,
        job,
        outcome,
        ..
    } = check;
    let mut report = Report {
        address: job.address.clone(),
        ..Report::default()
    };
    if job.address != address || !job.matches(inbox) {
        return Ok(report.stale());
    }
    match job.task {
        Task::Verify(expected) => {
            let result = match outcome {
                Outcome::Verified(verified) => Ok(verified),
                Outcome::Failed(error) => Err(error),
                _ => return Ok(report.stale()),
            };
            match complete(inbox, &expected, result, now)? {
                Some(Ok(connected)) => {
                    report.address = connected;
                    report.connected = true;
                    report.text = "已核对发布单位和更新栏目，已接入网页源。".into();
                }
                Some(Err(problem)) => {
                    report.text = problem.clone();
                    report.problem = problem;
                }
                None => return Ok(report.stale()),
            }
        }
        Task::Feed(request) => {
            let mut state = Record::read(checks, &address);
            if state.last_attempt() != request.previous.last_attempt() || state.last_attempt() > now
            {
                return Ok(report.stale());
            }
            let scope = &request.selection.schedule_key;
            match outcome {
                Outcome::Read(metadata) => {
                    let count = entries.len();
                    report.imported(inbox, entries, &metadata, now)?;
                    state.record(scope, Ok(&metadata), count, now);
                }
                Outcome::Failed(error) => {
                    report.problem = safe_message(&error.message);
                    report.text = report.problem.clone();
                    state.record(scope, Err(&error), 0, now);
                }
                _ => return Ok(report.stale()),
            }
            state.save(checks, &address);
        }
    }
    prune_checks(inbox, checks);
    Ok(report)
}
