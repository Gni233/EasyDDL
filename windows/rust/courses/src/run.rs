//! One interactive login or background check. Page batches are applied on the
//! owning thread. Checkpoints are eligible only after every page in a class
//! has been validated and its inbox changes acknowledged by the owner.
use super::backfill::{self, ClassCoverage, Target};
use super::checks::{row_receipt, submitted_row_receipt, unconfirmed_at, Checks};
use super::details::{self, Attempts};
use super::links::{self, assignment_key, valid_hash, Card, Provider, Roster};
use super::pending::{self, NoticeStatus, Queue, Request};
use super::scan::{self, Keys, Row};
use super::state::{remember_login, Checkpoint, Plan, Report, Snapshot, State};
use super::wire::{self, field, json, text, Bridge, Message, Pipe};
use super::{RunOutcome, Update};
use easyddl_domain::{Inbox, Input};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use std::ffi::OsString;
use std::path::Path;
use std::time::Instant;

const INVALID: &str = "课程同步返回了无法识别的记录，请重新核对。";

#[derive(Debug)]
pub(crate) enum Mode {
    Standard,
    Return {
        request: Request,
        course: String,
        queued: bool,
    },
    Notice {
        target: Target,
        keys: BTreeMap<i64, String>,
    },
}

#[derive(Debug)]
pub(crate) struct Start {
    pub provider: Provider,
    pub mode: Mode,
    pub background: bool,
}

#[derive(Default)]
struct Batch {
    pages: Vec<Value>,
    unmatched: bool,
    items: BTreeMap<String, i64>,
    approved: BTreeMap<String, i64>,
    dispatched: usize,
    last_stored: Option<String>,
    retry_catalog: Option<String>,
    finished: BTreeMap<String, String>,
    roster: Option<Roster>,
    archive: Vec<Row>,
    covered: ClassCoverage,
    archive_incomplete: bool,
    verified_count: usize,
    partial: bool,
}

enum Post {
    Standard,
    Return {
        received: bool,
    },
    Notice {
        values: BTreeMap<String, NoticeStatus>,
        complete: bool,
    },
}

struct Finalize {
    report: Option<Report>,
    post: Post,
}

pub(crate) struct Run {
    pub token: u64,
    pub plan: Plan,
    pub mode: Mode,
    pub background: bool,
    pub handed_off: bool,
    pub outcome: Option<RunOutcome>,
    pub message: String,
    pub exited: bool,
    pub cancelled: Option<Instant>,
    pipe: Pipe,
    batch: Batch,
    post: Option<Finalize>,
    committed: bool,
    scanning: bool,
    timed_out: bool,
}

fn arguments(
    bridge: &Bridge,
    plan: &Plan,
    mode: &Mode,
    background: bool,
    attempts: &mut Attempts,
    inbox: &Inbox,
    now: i64,
) -> Result<Vec<OsString>, String> {
    let provider = plan.provider;
    let standard = matches!(mode, Mode::Standard);
    let (kind, targets) = match mode {
        Mode::Standard if plan.catalog_only() => ("catalog", String::new()),
        Mode::Standard => (
            if plan.reviewed.is_empty() {
                "homework"
            } else {
                "review"
            },
            plan.tracked
                .iter()
                .take(120)
                .cloned()
                .collect::<Vec<_>>()
                .join(","),
        ),
        Mode::Return { course, .. } => ("review", course.clone()),
        Mode::Notice { target, .. } => ("review", format!("@{}", target.course)),
    };
    if !background && standard {
        Checkpoint::clear(&bridge.root, provider)?;
    }
    let mut resume = if standard && background && kind != "catalog" {
        Checkpoint::read(&bridge.root, provider, &plan.retry_scope, now)
            .map(|c| wire::encode(&c.wire()))
            .unwrap_or_default()
    } else {
        String::new()
    };
    let budget = 26_000;
    if resume.len() + targets.len() > budget {
        resume.clear();
    }
    let mut preferred = String::new();
    if kind == "homework" {
        for course in attempts
            .priority_courses(&bridge.root, inbox, provider, now)
            .into_iter()
            .take(120)
        {
            if resume.len()
                + targets.len()
                + preferred.len()
                + usize::from(!preferred.is_empty())
                + course.len()
                > budget
            {
                break;
            }
            if !preferred.is_empty() {
                preferred.push(',');
            }
            preferred.push_str(&course);
        }
    }
    let mut result = vec![
        "chaoxing".into(),
        std::process::id().to_string().into(),
        bridge.profile(),
        provider.catalog().into(),
        if background {
            "background"
        } else {
            "interactive"
        }
        .into(),
        resume.into(),
        kind.into(),
    ];
    if !targets.is_empty() || !preferred.is_empty() {
        result.push(targets.into());
    }
    if !preferred.is_empty() {
        result.push(preferred.into());
    }
    Ok(result)
}

impl Run {
    pub fn start(
        bridge: &Bridge,
        start: Start,
        token: u64,
        inbox: &Inbox,
        now: i64,
        attempts: &mut Attempts,
    ) -> Result<Self, String> {
        let Start {
            provider,
            mode,
            background,
        } = start;
        let plan = Plan::read(&bridge.root, inbox, provider, now);
        if !provider.active() || !plan.configured() {
            return Err("该课程平台未纳入当前汇入规则。".into());
        }
        if background
            && !Snapshot::read(&bridge.root, provider).is_some_and(|s| s.can_resume(&bridge.root))
        {
            return Err(format!("请先登录{}。", provider.label()));
        }
        let args = arguments(bridge, &plan, &mode, background, attempts, inbox, now)?;
        let pipe = bridge.open(&args, false)?;
        let message = match mode {
            Mode::Notice { .. } => "正在核对群作业对应的班级",
            Mode::Return { .. } => "正在核对作答回执",
            Mode::Standard if background => "正在后台检查课程",
            Mode::Standard => "课程窗口已打开",
        }
        .to_string();
        Ok(Self {
            token,
            plan,
            mode,
            background,
            handed_off: false,
            outcome: None,
            message,
            exited: false,
            cancelled: None,
            pipe,
            batch: Batch::default(),
            post: None,
            committed: false,
            scanning: false,
            timed_out: false,
        })
    }

    pub fn cancel(&mut self, reason: RunOutcome) {
        self.outcome = Some(reason);
        self.cancelled.get_or_insert_with(Instant::now);
        self.pipe.close_input();
        self.message = "正在关闭课程窗口。".into();
    }

    pub fn next(&mut self) -> Option<Message> {
        if let Some(at) = self.cancelled {
            if at.elapsed().as_secs() >= 8 {
                return Some(Message::Closed(false));
            }
        } else if (self.background || self.handed_off) && self.pipe.timed_out(180) {
            self.timed_out = true;
            return Some(Message::Closed(false));
        }
        self.pipe.poll()
    }

    pub fn current(&self, root: &Path, inbox: &Inbox, now: i64) -> Result<bool, String> {
        if self.cancelled.is_some() || self.committed {
            return Ok(true);
        }
        if self.background && !remember_login(root) || !self.plan.current_base(inbox) {
            return Ok(false);
        }
        match &self.mode {
            Mode::Return {
                request, queued, ..
            } => {
                Ok(request.item(inbox).is_some()
                    && (!queued || Queue::read(root)?.current(request)))
            }
            _ if self.plan.homework => Ok(true),
            _ => Ok(self.plan.scope == Plan::read(root, inbox, self.plan.provider, now).scope),
        }
    }

    pub fn consume(
        &mut self,
        root: &Path,
        inbox: &mut Inbox,
        now: i64,
        message: Message,
        attempts: &mut Attempts,
        capture: &mut impl FnMut(&mut Inbox, Vec<Input>) -> Result<(), String>,
    ) -> Result<Update, String> {
        let mut update = Update {
            run: Some(self.token),
            ..Update::default()
        };
        if self.cancelled.is_some() {
            if matches!(message, Message::Closed(_) | Message::Failed) {
                self.exited = true;
            }
            return Ok(update);
        }
        let line = match message {
            Message::Closed(success) => {
                self.exited = true;
                if !self.committed {
                    // An explicit terminal code has already recorded the
                    // reason. EOF must never replace it with a generic error.
                    if self.outcome.is_none()
                        && success
                        && !self.background
                        && !self.handed_off
                        && !self.scanning
                    {
                        self.outcome = Some(RunOutcome::Cancelled);
                    } else if self.outcome.is_none() {
                        self.outcome = Some(RunOutcome::Failed);
                        let state = if self.timed_out {
                            State::Timeout
                        } else {
                            State::Error
                        };
                        if !matches!(self.mode, Mode::Return { .. }) {
                            Snapshot::failed(
                                root,
                                self.plan.provider,
                                state,
                                &self.plan.scope,
                                now,
                            )?;
                        }
                        update.feedback = Some(state.message().into());
                    }
                    self.prepare_finish(root, inbox, now, None, &mut update)?;
                }
                return Ok(update);
            }
            Message::Failed => return Err("课程同步中断，可以稍后重试。".into()),
            Message::Oversize => {
                self.batch.unmatched = true;
                self.batch.partial = true;
                return Ok(update);
            }
            Message::Line(line) => line,
        };
        let provider = self.plan.provider;
        if let Some(state) = State::parse(&line).filter(|_| line.starts_with("CHAO_")) {
            self.message = state.message().into();
            if state == State::Scanning {
                self.batch = Batch::default();
                self.outcome = None;
                self.committed = false;
                self.scanning = true;
            } else {
                self.outcome = Some(if state == State::Login {
                    RunOutcome::Login
                } else {
                    RunOutcome::Failed
                });
                if state == State::Login {
                    self.batch.finished.clear();
                }
                if state == State::Login || !matches!(self.mode, Mode::Return { .. }) {
                    Snapshot::failed(root, provider, state, &self.plan.scope, now)?;
                }
            }
            if !self.background || state != State::Scanning {
                update.feedback = Some(self.message.clone());
            }
        } else if line == "CHAO_HANDOFF" && provider == Provider::Ucas {
            self.handed_off = true;
            self.message = format!("已登录{}，正在后台同步。", provider.label());
            update.feedback = Some(self.message.clone());
        } else if self.committed {
            // Ignore late pages from a finished catalog; another scan needs
            // its own CHAO_SCANNING boundary.
        } else if let Some(raw) = line.strip_prefix("CHAO_CATALOG\t") {
            if line.len() >= 90_000 {
                return Err(INVALID.into());
            }
            let value = json(raw).ok_or(INVALID)?;
            if provider == Provider::Ucas {
                let titles = value
                    .get("titles")
                    .and_then(Value::as_array)
                    .filter(|t| t.len() <= 120)
                    .ok_or(INVALID)?;
                let targets = value
                    .get("targets")
                    .and_then(Value::as_array)
                    .filter(|t| t.len() == titles.len());
                let cards = titles
                    .iter()
                    .enumerate()
                    .map(|(i, v)| Card {
                        title: v.as_str().unwrap_or_default().into(),
                        target: targets
                            .and_then(|v| v.get(i))
                            .and_then(Value::as_str)
                            .unwrap_or_default()
                            .into(),
                    })
                    .collect::<Vec<_>>();
                self.batch.roster = Roster::from_catalog(&field(&value, "term", 80), &cards, now);
            }
        } else if let Some(raw) = line.strip_prefix("CHAO_PAGE\t") {
            if self.batch.pages.len() >= 25 || line.len() >= 1_000_000 {
                self.batch.unmatched = true;
            } else if let Some(page) = json(raw).filter(|v| provider.accepts(text(v, "page"))) {
                self.batch.pages.push(page);
            } else {
                self.batch.unmatched = true;
            }
        } else if let Some(done) = line.strip_prefix("CHAO_DONE\t") {
            let pieces = done.split('\t').collect::<Vec<_>>();
            let partial = self.batch.unmatched || pieces.first() != Some(&"0");
            let pages_missing =
                self.batch.unmatched || pieces.get(1).map_or(partial, |s| *s != "0");
            let options = scan::Options {
                provider,
                partial,
                pages_missing,
                status_only: pieces.get(2) == Some(&"review"),
                catalog_class: pieces.get(3).copied().unwrap_or_default(),
            };
            let scan = scan::scan(&self.batch.pages, options, now);
            self.batch.pages.clear();
            self.batch.unmatched = false;
            self.receive(root, inbox, now, scan, capture, &mut update)?;
        } else if let Some(raw) = line.strip_prefix("CHAO_REPORT\t") {
            let report = (line.len() < 5000)
                .then(|| json(raw))
                .flatten()
                .and_then(|value| Report::read(provider, &value))
                .ok_or(INVALID)?;
            self.prepare_finish(root, inbox, now, Some(report), &mut update)?;
        } else if let Some(raw) = line.strip_prefix("CHAO_COURSE\t") {
            let mut pieces = raw.split('\t');
            let target = self.batch.last_stored.take();
            if let (Some(target), Some(name), Some(catalog), Some(course), None) = (
                target,
                pieces.next(),
                pieces.next(),
                pieces.next(),
                pieces.next(),
            ) {
                if name == provider.name()
                    && valid_hash(catalog)
                    && valid_hash(course)
                    && self
                        .batch
                        .retry_catalog
                        .get_or_insert_with(|| catalog.into())
                        == catalog
                {
                    self.batch.finished.insert(course.into(), target);
                }
            }
        } else if let Some(raw) = line.strip_prefix("CHAO_PREVIEW_SELECT\t") {
            self.select(root, inbox, attempts, now, raw)?;
        } else if let Some(raw) = line
            .strip_prefix("CHAO_PREVIEW_STARTED\t")
            .filter(|s| s.len() < 18_000)
        {
            if let Some(Value::Array(references)) =
                json(raw).filter(|v| v.as_array().is_some_and(|a| a.len() <= details::LIMIT))
            {
                let approved = references
                    .iter()
                    .filter_map(Value::as_str)
                    .filter(|s| self.batch.approved.contains_key(*s))
                    .map(str::to_owned)
                    .collect::<Vec<_>>();
                self.batch.dispatched += approved.len();
                if let Err(e) = attempts.dispatched(root, &approved, now) {
                    update.feedback = Some(e);
                }
            }
        } else if let Some(raw) = line
            .strip_prefix("CHAO_PREVIEW_RESULT\t")
            .filter(|s| s.len() < 350_000)
        {
            if let Some(Value::Array(values)) =
                json(raw).filter(|v| v.as_array().is_some_and(|a| a.len() <= details::LIMIT))
            {
                for value in values {
                    let reference = text(&value, "reference");
                    let Some(id) = self.batch.approved.remove(reference) else {
                        continue;
                    };
                    let Some(key) = assignment_key(reference) else {
                        continue;
                    };
                    if let Some(work) = details::read_preview(&value, &key) {
                        update.changed |= details::apply_detail(inbox, id, &key, work, true);
                    }
                }
            }
        }
        Ok(update)
    }

    fn select(
        &mut self,
        root: &Path,
        inbox: &Inbox,
        attempts: &mut Attempts,
        now: i64,
        raw: &str,
    ) -> Result<(), String> {
        let mut fields = raw.splitn(3, '\t');
        let Some(id) = fields
            .next()
            .filter(|id| (1..=9).contains(&id.len()) && id.bytes().all(|c| c.is_ascii_digit()))
        else {
            return Ok(());
        };
        let first = fields.next().unwrap_or_default();
        let (remaining, encoded) = if let Some(payload) = fields.next() {
            (first.parse::<usize>().unwrap_or_default(), payload)
        } else {
            (1, first)
        };
        let mut allowed = Vec::new();
        self.batch.approved.clear();
        if matches!(self.mode, Mode::Standard)
            && self.plan.homework
            && (1..=details::LIMIT).contains(&remaining)
            && raw.len() < 410_000
        {
            if let Some(Value::Array(offered)) = json(encoded) {
                let slots = remaining.min(details::LIMIT.saturating_sub(self.batch.dispatched));
                for (link, id) in
                    attempts.select(root, inbox, &offered, &self.batch.items, slots, now)
                {
                    self.batch.approved.insert(link.clone(), id);
                    allowed.push(link);
                }
            }
        }
        let selection = serde_json::to_string(&allowed).map_err(|_| INVALID)?;
        self.pipe.send(format!(
            "CHAO_PREVIEW_ALLOW\t{id}\t{}",
            wire::encode(&selection)
        ))
    }

    fn receive(
        &mut self,
        root: &Path,
        inbox: &mut Inbox,
        now: i64,
        mut scan: scan::Scan,
        capture: &mut impl FnMut(&mut Inbox, Vec<Input>) -> Result<(), String>,
        update: &mut Update,
    ) -> Result<(), String> {
        self.batch.last_stored = None;
        self.batch.items.clear();
        self.batch.approved.clear();
        self.batch.partial |= scan.partial;
        let provider = self.plan.provider;
        if !matches!(self.mode, Mode::Standard) {
            let target = match &self.mode {
                Mode::Notice { target, .. } => &target.course,
                Mode::Return { course, .. } => course,
                Mode::Standard => return Ok(()),
            };
            if !scan.status_only
                || scan
                    .class_read
                    .as_ref()
                    .is_none_or(|read| read.target != *target)
            {
                self.batch.partial = true;
                return Ok(());
            }
            self.batch
                .covered
                .add(scan.class_read.as_ref(), scan.backfill.as_deref());
            return Ok(());
        }
        if self.plan.catalog_only() {
            return Ok(());
        }
        let review = scan.status_only || !self.plan.reviewed.is_empty();
        if review
            && scan.class_read.as_ref().is_some_and(|read| {
                !self
                    .plan
                    .tracked
                    .iter()
                    .any(|t| links::matches_class(t, &read.target))
            })
        {
            self.batch.partial = true;
            return Ok(());
        }
        let mut candidate = inbox.clone();
        let count = scan.inputs.len();
        let mut admitted = Vec::new();
        if !review && !scan.inputs.is_empty() {
            admitted = scan
                .inputs
                .iter()
                .filter_map(|input| {
                    let key = assignment_key(&input.evidence.link)?;
                    Some((key, links::hash(&format!("live:{}", input.evidence.key))))
                })
                .collect();
            capture(&mut candidate, std::mem::take(&mut scan.inputs))?;
        }
        let mut checks = Checks::read(root, provider, now)?;
        checks.reconcile(&mut candidate, &scan, &self.plan, now)?;
        if checks.dirty() {
            update.checks = Some(checks);
        }
        for (key, digest) in admitted {
            if let Some(item) = candidate.items.iter().find(|item| {
                !item.sample
                    && item.kind == "HOMEWORK"
                    && item
                        .evidence
                        .iter()
                        .any(|e| e.channel == "CHAOXING" && e.key == digest)
                    && assignment_key(&item.link).as_ref() == Some(&key)
            }) {
                self.batch.items.insert(key, item.id);
            }
        }
        let added = candidate.next_id.saturating_sub(inbox.next_id).max(0) as usize;
        if !review && (!self.background || added > 0) {
            let course = if scan.courses.len() == 1 {
                &scan.courses[0]
            } else {
                "当前作业页"
            };
            let existing = self.batch.items.len().saturating_sub(added);
            let excluded = count.saturating_sub(added + existing);
            let mut status = format!(
                "课程作业 · {course} · 检查 {} 条 · 收录 {added} · 已有 {existing}",
                scan.inspected
            );
            if excluded > 0 {
                status.push_str(&format!(" · 未纳入 {excluded}"));
            }
            if scan.partial {
                status.push_str(" · 部分内容未能确认");
            }
            update.feedback = Some(status);
        }
        if candidate != *inbox {
            *inbox = candidate;
            update.changed = true;
        }
        self.batch
            .covered
            .add(scan.class_read.as_ref(), scan.backfill.as_deref());
        if let Some(read) = scan.class_read.filter(|r| r.exact && !r.conflicting) {
            self.batch.last_stored = Some(read.target);
        }
        if let Some(rows) = scan.backfill {
            self.batch.archive.extend(rows);
            self.batch.verified_count += 1;
        } else {
            self.batch.archive_incomplete = true;
        }
        Ok(())
    }

    fn prepare_finish(
        &mut self,
        root: &Path,
        inbox: &mut Inbox,
        now: i64,
        mut report: Option<Report>,
        update: &mut Update,
    ) -> Result<(), String> {
        if let Some(report) = report.as_mut() {
            report.partial |=
                self.batch.partial || !self.batch.pages.is_empty() || self.batch.unmatched;
        }
        let provider = self.plan.provider;
        let mut candidate = inbox.clone();
        let mut checks = Checks::read(root, provider, now)?;
        let post = match &self.mode {
            Mode::Standard => {
                let full = report.as_ref().is_some_and(|r| {
                    !r.partial
                        && !self.batch.archive_incomplete
                        && r.scanned == r.total
                        && r.total == self.batch.verified_count
                });
                let exact = self.batch.covered.all();
                let rows = if full { &self.batch.archive } else { &exact };
                if !self.plan.catalog_only()
                    && (exact.iter().any(Row::identity_only) || rows.iter().any(Row::can_bind))
                {
                    let groups = self
                        .batch
                        .roster
                        .as_ref()
                        .map(|roster| {
                            easyddl_channels::verified_course_groups_with(
                                root, &candidate, roster, now,
                            )
                        })
                        .unwrap_or_else(|| {
                            easyddl_channels::verified_course_groups(root, &candidate, now)
                        });
                    let changes =
                        backfill::bind(&mut candidate, rows, &groups, full, &exact, None, now);
                    if !changes.ids.is_empty() {
                        checks.record_rows(&mut candidate, rows, now)?;
                    }
                }
                Post::Standard
            }
            Mode::Return {
                request, course, ..
            } => {
                let rows = self.batch.covered.rows(course);
                let mut received = false;
                if report.as_ref().is_some_and(|r| r.scanned > 0)
                    && self.batch.covered.complete(course)
                {
                    if let Some(id) = request.item(&candidate).map(|item| item.id) {
                        let proof = if request.submitted_only {
                            submitted_row_receipt(provider, &request.key, rows)
                        } else {
                            row_receipt(provider, &request.key, rows)
                        };
                        if let Some(receipt) = proof.filter(|r| request.accepts(*r)) {
                            if let Some(changed) = checks.apply(&mut candidate, id, receipt, now)? {
                                received = true;
                                if changed || !self.background {
                                    update.feedback = Some(super::receipt_message(receipt).into());
                                }
                            }
                        } else if !request.submitted_only {
                            let at = unconfirmed_at(provider, &request.key, rows);
                            if at >= request.at && checks.record_unconfirmed(&request.key, at, now)
                            {
                                update.feedback =
                                    Some("已核对正式作业列表，平台未提供明确的提交回执。".into());
                            }
                        }
                    }
                }
                Post::Return { received }
            }
            Mode::Notice { target, keys } => {
                let complete = report
                    .as_ref()
                    .is_some_and(|r| r.scanned == 1 && r.total == 1 && !r.partial)
                    && self.batch.covered.complete(&target.course);
                let groups = easyddl_channels::verified_course_groups(root, &candidate, now);
                let mut current =
                    backfill::notice_keys(&candidate, target, &groups, &self.plan.scope, now);
                current.retain(|id, key| keys.get(id) == Some(key));
                let mut values = BTreeMap::new();
                if !complete || current.is_empty() {
                    for key in current.into_values() {
                        values.insert(key, NoticeStatus::Incomplete);
                    }
                } else {
                    let rows = self.batch.covered.rows(&target.course);
                    let focus: BTreeSet<_> = current.keys().copied().collect();
                    let changes = backfill::bind(
                        &mut candidate,
                        rows,
                        &groups,
                        false,
                        rows,
                        Some(&focus),
                        now,
                    );
                    if !changes.ids.is_empty() {
                        checks.record_rows(&mut candidate, rows, now)?;
                        let remaining = backfill::notice_keys(
                            &candidate,
                            target,
                            &groups,
                            &self.plan.scope,
                            now,
                        );
                        current.retain(|id, _| remaining.contains_key(id));
                        update.feedback =
                            Some(format!("已关联 {} 项正式作业。", changes.ids.len()));
                    }
                    for (id, key) in current {
                        values.insert(
                            key,
                            if changes.unconfirmed.contains(&id) {
                                NoticeStatus::StatusUnconfirmed
                            } else {
                                NoticeStatus::NoUniqueMatch
                            },
                        );
                    }
                }
                Post::Notice { values, complete }
            }
        };
        if checks.dirty() {
            update.checks = Some(checks);
        }
        if candidate != *inbox {
            *inbox = candidate;
            update.changed = true;
        }
        self.post = Some(Finalize { report, post });
        update.finish = true;
        Ok(())
    }

    pub fn commit(
        &mut self,
        root: &Path,
        inbox: &Inbox,
        now: i64,
    ) -> Result<Option<String>, String> {
        let Some(Finalize { report, post }) = self.post.take() else {
            return Ok(None);
        };
        let provider = self.plan.provider;
        let mut feedback = None;
        let mut full = report.as_ref().is_some_and(|r| !r.partial);
        match post {
            Post::Standard => {
                if !full
                    && !self.batch.finished.is_empty()
                    && self.outcome != Some(RunOutcome::Login)
                    && Plan::read(root, inbox, provider, now).retry_scope == self.plan.retry_scope
                {
                    let courses: Keys = self
                        .batch
                        .finished
                        .iter()
                        .filter(|(_, target)| self.batch.covered.complete(target))
                        .map(|(key, _)| key.clone())
                        .collect();
                    if let Some(catalog) = self
                        .batch
                        .retry_catalog
                        .as_ref()
                        .filter(|_| !courses.is_empty())
                    {
                        Checkpoint::remember(root, &self.plan, catalog, &courses, now)?;
                    }
                }
                if let Some(report) = report.as_ref() {
                    if let Some(roster) = self.batch.roster.as_ref() {
                        roster.save(root)?;
                    }
                    Snapshot::record(root, report.clone(), &self.plan.scope, now)?;
                    if self.handed_off || !self.background {
                        feedback = Some(if report.partial {
                            format!("已同步 {} 门课程，部分课程待核对。", report.scanned)
                        } else {
                            format!("已同步 {} 门课程。", report.scanned)
                        });
                    }
                }
            }
            Post::Return { received } => {
                if report.as_ref().is_some_and(|r| r.scanned > 0) {
                    Snapshot::connected(root, provider, &self.plan.scope, now, false)?;
                }
                if let Mode::Return {
                    request,
                    queued: true,
                    ..
                } = &self.mode
                {
                    if self.outcome != Some(RunOutcome::Login) {
                        Queue::read(root)?.finish(root, request, received, now)?;
                    }
                }
                full &= received;
                if !received && report.is_some() && !self.background {
                    feedback = Some("已核对课程，暂未读到明确的作业回执。".into());
                }
            }
            Post::Notice { values, complete } => {
                if report.as_ref().is_some_and(|r| r.scanned > 0) {
                    Snapshot::connected(root, provider, &self.plan.scope, now, false)?;
                }
                pending::record_notices(root, values, now)?;
                full &= complete;
            }
        }
        if report.is_some() {
            self.outcome = Some(if full {
                RunOutcome::Complete
            } else {
                RunOutcome::Partial
            });
            self.message.clear();
        }
        self.committed = true;
        Ok(feedback)
    }
}
