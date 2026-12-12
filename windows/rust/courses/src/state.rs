//! Persistent, provider-specific progress. A partial report never displaces
//! the last complete coverage. A checkpoint is scoped to both the intake rule
//! and the catalog requested by the bridge.
use crate::links::{self, hash, valid_hash, Provider};
use crate::scan::Keys;
use crate::wire::{field, text};
use chrono::{Local, Months, TimeZone};
use easyddl_domain::{Fields, Inbox, Item};
use easyddl_rules::Rule;
use easyddl_store::{read_properties, write_properties};
use serde_json::Value;
use std::path::{Path, PathBuf};

pub(crate) const RETRY: i64 = 5 * 60_000;
const INTERVAL: i64 = 15 * 60_000;
const PROGRESS_MAX_AGE: i64 = 2 * 60 * 60_000;
const SAVE_FAILURE: &str = "课程同步进度暂时无法保存，请稍后重试。";

pub(crate) fn cutoff(now: i64) -> i64 {
    local_day(now)
        .and_then(|d| d.checked_sub_months(Months::new(4)))
        .and_then(|d| d.and_hms_opt(0, 0, 0))
        .and_then(|d| Local.from_local_datetime(&d).earliest())
        .map(|t| t.timestamp_millis())
        .unwrap_or(i64::MAX)
}

pub(crate) fn local_day(now: i64) -> Option<chrono::NaiveDate> {
    let date = Local.timestamp_millis_opt(now).single()?;
    Some(date.naive_utc().checked_add_offset(*date.offset())?.date())
}

pub(crate) fn date(at: i64) -> String {
    Local
        .timestamp_millis_opt(at)
        .single()
        .and_then(|d| d.naive_utc().checked_add_offset(*d.offset()))
        .map(|d| d.format("%Y-%m-%d %H:%M").to_string())
        .unwrap_or_else(|| "时间待核对".into())
}

pub fn remember_login(root: &Path) -> bool {
    match std::fs::read_to_string(root.join("course-sign-in.txt")) {
        Ok(value) => value.trim() != "off",
        Err(e) => e.kind() == std::io::ErrorKind::NotFound,
    }
}

pub(crate) fn target(item: &Item, provider: Provider, since: i64) -> Option<String> {
    if item.sample
        || item.kind != "HOMEWORK"
        || item.updated < since && item.due.is_none_or(|t| t < since)
        || !provider.accepts(&item.link)
    {
        return None;
    }
    links::assignment_course_target(&item.link)
}

fn shared_scope(rule: &Rule, provider: Provider) -> String {
    // Java EnumSet maintains declaration order, not lexicographic order.
    let route = rule.for_source("CHAOXING");
    let source = if route.sources.contains("CHAOXING") {
        "[CHAOXING]"
    } else {
        "[]"
    };
    let kinds = ["HOMEWORK", "EVENT", "REFERENCE", "OTHER", "SCHEDULE"]
        .into_iter()
        .filter(|name| route.kinds.contains(*name))
        .collect::<Vec<_>>()
        .join(", ");
    let mut scope = format!("{source}\n[{kinds}]\n{}", route.keywords.join("\n"));
    if route.require_all_keywords {
        scope.push_str("\n同时包含");
    }
    if !route.excluded_keywords.is_empty() {
        scope.push_str(&format!("\n排除\n{}", route.excluded_keywords.join("\n")));
    }
    if rule.uses_automatic_qq_courses() {
        scope.push_str("\n本学期QQ课程群");
    }
    for source in ["QQ", "WECHAT"] {
        let mut groups = rule
            .named_homework_groups(source)
            .into_iter()
            .collect::<Vec<_>>();
        groups.sort_unstable_by(|l, r| l.encode_utf16().cmp(r.encode_utf16()));
        if !groups.is_empty() {
            scope.push_str(&format!("\n课程群 {source}\n{}", groups.join("\n")));
        }
    }
    if !rule.course_providers.is_empty() {
        scope.push_str(if rule.course_homework(provider.name()) {
            "\n课程作业已纳入"
        } else {
            "\n课程作业未纳入"
        });
    }
    scope
}

#[derive(Clone, Debug)]
pub(crate) struct Plan {
    pub provider: Provider,
    pub homework: bool,
    pub catalog: bool,
    pub reviewed: Keys,
    pub tracked: Keys,
    pub base: String,
    pub scope: String,
    pub retry_scope: String,
}

impl Plan {
    pub fn read(root: &Path, inbox: &Inbox, provider: Provider, now: i64) -> Self {
        let rule = Rule::from_inbox(inbox);
        let homework = rule.course_homework(provider.name());
        let catalog = rule.course_catalog_only(provider.name());
        let since = cutoff(now);
        let mut tracked: Keys = inbox
            .items
            .iter()
            .filter_map(|item| target(item, provider, since))
            .collect();
        if !homework && catalog && provider == Provider::Ucas {
            let groups = easyddl_channels::verified_course_groups(root, inbox, now);
            if !groups.is_empty() {
                for item in &inbox.items {
                    if item.sample
                        || item.kind != "HOMEWORK"
                        || item.updated < since
                        || links::assignment_key(&item.link).is_some()
                    {
                        continue;
                    }
                    for class in easyddl_ingest::verified_classes(item, &groups, since) {
                        if links::exact_class(&class) && !tracked.contains(&class) {
                            tracked.insert(format!("@{class}"));
                        }
                    }
                }
            }
        }
        let reviewed = if homework {
            Keys::new()
        } else {
            tracked.clone()
        };
        let base = shared_scope(&rule, provider);
        let scope = scope_with(&base, &reviewed);
        let unmarked = reviewed
            .iter()
            .map(|s| s.trim_start_matches('@').to_owned())
            .collect();
        let retry_scope = format!("saved-class-v1\n{}", scope_with(&base, &unmarked));
        Self {
            provider,
            homework,
            catalog,
            reviewed,
            tracked,
            base,
            scope,
            retry_scope,
        }
    }
    pub fn configured(&self) -> bool {
        self.homework || self.catalog || !self.reviewed.is_empty()
    }
    pub fn catalog_only(&self) -> bool {
        !self.homework && self.reviewed.is_empty()
    }
    pub fn current_base(&self, inbox: &Inbox) -> bool {
        self.base == shared_scope(&Rule::from_inbox(inbox), self.provider)
    }
}

fn scope_with(base: &str, reviewed: &Keys) -> String {
    if reviewed.is_empty() {
        base.into()
    } else {
        format!(
            "{base}\n核对已收录作业\n{}",
            reviewed.iter().cloned().collect::<Vec<_>>().join("\n")
        )
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    Scanning,
    Login,
    LoadFailed,
    CatalogUnknown,
    Error,
    Timeout,
}
impl State {
    pub fn parse(input: &str) -> Option<Self> {
        match input {
            "SCANNING" | "CHAO_SCANNING" => Some(Self::Scanning),
            "LOGIN" | "CHAO_LOGIN" => Some(Self::Login),
            "LOAD_FAILED" | "CHAO_NAVIGATION_ERROR" => Some(Self::LoadFailed),
            "CATALOG_UNKNOWN" | "CHAO_CATALOG_UNKNOWN" => Some(Self::CatalogUnknown),
            "ERROR" | "CHAO_ERROR" => Some(Self::Error),
            "TIMEOUT" | "CHAO_TIMEOUT" => Some(Self::Timeout),
            _ => None,
        }
    }
    pub fn name(self) -> &'static str {
        match self {
            Self::Scanning => "SCANNING",
            Self::Login => "LOGIN",
            Self::LoadFailed => "LOAD_FAILED",
            Self::CatalogUnknown => "CATALOG_UNKNOWN",
            Self::Error => "ERROR",
            Self::Timeout => "TIMEOUT",
        }
    }
    pub fn message(self) -> &'static str {
        match self {
            Self::Scanning => "正在检查可读取的课程和作业。",
            Self::Login => "请在课程窗口登录后继续。",
            Self::LoadFailed => "课程网页加载失败，稍后重试。",
            Self::CatalogUnknown => "课程列表未能确认，稍后重试。",
            Self::Timeout => "课程检查已超时，稍后重试。",
            Self::Error => "课程同步中断，稍后重试。",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Report {
    pub provider: Provider,
    pub term: String,
    pub scanned: usize,
    pub total: usize,
    pub partial: bool,
    pub unverified: Vec<String>,
}

impl Report {
    fn validate(mut self) -> Option<Self> {
        if self.scanned > self.total || self.total > 120 {
            return None;
        }
        self.partial |= self.scanned < self.total || !self.unverified.is_empty();
        Some(self)
    }
    pub fn read(provider: Provider, value: &Value) -> Option<Self> {
        if text(value, "provider") != provider.name() {
            return None;
        }
        let unverified = value
            .get("unverified")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
            .take(12)
            .filter_map(Value::as_str)
            .map(|name| name.split_whitespace().collect::<Vec<_>>().join(" "))
            .filter(|s| !s.is_empty() && s.encode_utf16().count() <= 48)
            .collect();
        Self {
            provider,
            term: field(value, "term", 80),
            scanned: usize::try_from(value.get("scanned")?.as_u64()?).ok()?,
            total: usize::try_from(value.get("total")?.as_u64()?).ok()?,
            partial: value.get("partial")?.as_bool()?,
            unverified,
        }
        .validate()
    }
    pub fn confirms_coverage(&self) -> bool {
        self.scanned > 0 || self.total == 0 && !self.partial
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Completion {
    pub at: i64,
    pub scope: String,
    pub term: String,
    pub total: usize,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Snapshot {
    pub provider: Provider,
    pub connected: bool,
    pub report: Option<Report>,
    pub last_checked_at: i64,
    pub last_attempt_at: i64,
    pub next_attempt_at: i64,
    pub problem: Option<State>,
    pub scope_hash: String,
    pub report_scope: String,
    pub completion: Option<Completion>,
}

fn file(root: &Path, provider: Provider, purpose: &str) -> PathBuf {
    root.join(format!(
        "course-{purpose}-{}.properties",
        provider.name().to_ascii_lowercase()
    ))
}

fn suffix(term: &str) -> String {
    if term.is_empty() {
        String::new()
    } else {
        format!(" · {term}")
    }
}

impl Snapshot {
    fn empty(provider: Provider) -> Self {
        Self {
            provider,
            connected: true,
            report: None,
            last_checked_at: 0,
            last_attempt_at: 0,
            next_attempt_at: 0,
            problem: None,
            scope_hash: String::new(),
            report_scope: String::new(),
            completion: None,
        }
    }
    pub fn read(root: &Path, provider: Provider) -> Option<Self> {
        [
            file(root, provider, "sync"),
            root.join("course-sync.properties"),
        ]
        .iter()
        .find_map(|path| {
            let data = read_properties(path).ok()?;
            if data.get("provider")? != provider.name() {
                return None;
            }
            let get = |key: &str| data.get(key).map(String::as_str).unwrap_or_default();
            let report = if data.contains_key("scanned") {
                Some(
                    Report {
                        provider,
                        term: get("term").into(),
                        scanned: get("scanned").parse().ok()?,
                        total: get("total").parse().ok()?,
                        partial: get("partial").eq_ignore_ascii_case("true"),
                        unverified: get("unverified")
                            .lines()
                            .take(12)
                            .map(str::to_owned)
                            .collect(),
                    }
                    .validate()?,
                )
            } else {
                None
            };
            let problem = if get("problem").is_empty() {
                None
            } else {
                Some(State::parse(get("problem"))?)
            };
            let scope_hash = get("scope").to_owned();
            let last_checked_at = get("lastCheckedAt").parse::<i64>().unwrap_or_default();
            let last_attempt_at = get("lastAttemptAt")
                .parse::<i64>()
                .unwrap_or_default()
                .max(last_checked_at);
            let next_attempt_at = get("nextAttemptAt").parse::<i64>().unwrap_or_default();
            let report_scope = data.get("reportScope").cloned().unwrap_or_else(|| {
                if problem.is_none() && report.is_some() {
                    scope_hash.clone()
                } else {
                    String::new()
                }
            });
            let at = get("completeAt").parse::<i64>().unwrap_or_default();
            let total = get("completeTotal").parse::<usize>().unwrap_or(usize::MAX);
            let completion = if at > 0
                && at <= last_attempt_at
                && total <= 120
                && !get("completeScope").trim().is_empty()
            {
                Some(Completion {
                    at,
                    total,
                    scope: get("completeScope").into(),
                    term: get("completeTerm").into(),
                })
            } else {
                report
                    .as_ref()
                    .filter(|r| !r.partial && last_checked_at > 0 && !report_scope.is_empty())
                    .map(|r| Completion {
                        at: last_checked_at,
                        total: r.total,
                        scope: report_scope.clone(),
                        term: r.term.clone(),
                    })
            };
            let connected = get("connected") != "false";
            Some(Self {
                provider,
                connected,
                report,
                last_checked_at,
                last_attempt_at,
                next_attempt_at,
                problem,
                scope_hash,
                report_scope,
                completion,
            })
        })
    }
    fn save(&self, root: &Path) -> Result<(), String> {
        let mut data = Fields::from([
            ("provider".into(), self.provider.name().to_owned()),
            ("connected".into(), self.connected.to_string()),
            ("lastCheckedAt".into(), self.last_checked_at.to_string()),
            ("lastAttemptAt".into(), self.last_attempt_at.to_string()),
            ("nextAttemptAt".into(), self.next_attempt_at.to_string()),
            ("scope".into(), self.scope_hash.clone()),
        ]);
        if !self.report_scope.is_empty() {
            data.insert("reportScope".into(), self.report_scope.clone());
        }
        if let Some(state) = self.problem {
            data.insert("problem".into(), state.name().into());
        }
        if let Some(c) = &self.completion {
            data.insert("completeAt".into(), c.at.to_string());
            data.insert("completeTotal".into(), c.total.to_string());
            data.insert("completeScope".into(), c.scope.clone());
            data.insert("completeTerm".into(), c.term.clone());
        }
        if let Some(r) = &self.report {
            data.insert("term".into(), r.term.clone());
            data.insert("scanned".into(), r.scanned.to_string());
            data.insert("total".into(), r.total.to_string());
            data.insert("partial".into(), r.partial.to_string());
            data.insert("unverified".into(), r.unverified.join("\n"));
        }
        write_properties(&file(root, self.provider, "sync"), &data).map_err(|_| SAVE_FAILURE.into())
    }
    pub fn can_resume(&self, root: &Path) -> bool {
        self.connected && self.problem != Some(State::Login) && remember_login(root)
    }
    pub fn recently_complete(&self, scope: &str, now: i64) -> bool {
        self.problem.is_none()
            && self.report.as_ref().is_some_and(|r| !r.partial)
            && self.completion.as_ref().is_some_and(|c| {
                c.at == self.last_attempt_at
                    && c.scope == hash(scope)
                    && self.report_scope == c.scope
                    && c.at > now.saturating_sub(30_000)
                    && c.at <= now
            })
    }
    pub fn next_check(&self, root: &Path, scope: &str, now: i64) -> i64 {
        if !self.can_resume(root) {
            i64::MAX
        } else if self.scope_hash == hash(scope) {
            self.next_attempt_at
        } else if self.problem.is_none() {
            0
        } else {
            self.next_attempt_at.max(now)
        }
    }
    pub fn coverage(&self, scope_hash: &str) -> String {
        let mut lines = Vec::new();
        if let Some(r) = self
            .report
            .as_ref()
            .filter(|r| r.partial || self.completion.is_none())
        {
            let label = if self.report_scope != scope_hash {
                "先前范围核对"
            } else if self.problem.is_none() {
                "本次核对"
            } else {
                "上次核对"
            };
            lines.push(format!(
                "{label} {} / {} 门{}",
                r.scanned,
                r.total,
                suffix(&r.term)
            ));
        }
        if let Some(c) = &self.completion {
            let label = if c.scope == scope_hash {
                "上次完整核对"
            } else {
                "先前范围完整核对"
            };
            lines.push(format!(
                "{label} {} / {} 门{}",
                c.total,
                c.total,
                suffix(&c.term)
            ));
        }
        if let Some(r) = self.report.as_ref().filter(|r| !r.unverified.is_empty()) {
            let label = if self.report_scope == scope_hash {
                "待核对"
            } else {
                "先前范围待核对"
            };
            let names = r
                .unverified
                .iter()
                .take(3)
                .cloned()
                .collect::<Vec<_>>()
                .join("、");
            lines.push(format!(
                "{label} · {names}{}",
                if r.unverified.len() > 3 { " 等" } else { "" }
            ));
        }
        lines.join("\n")
    }

    pub(crate) fn record(root: &Path, report: Report, scope: &str, now: i64) -> Result<(), String> {
        let provider = report.provider;
        let mut next = Self::read(root, provider).unwrap_or_else(|| Self::empty(provider));
        if report.confirms_coverage() {
            next.last_checked_at = now;
        }
        next.connected = true;
        next.last_attempt_at = now;
        next.next_attempt_at = now.saturating_add(if report.partial { RETRY } else { INTERVAL });
        next.problem = None;
        next.scope_hash = hash(scope);
        next.report_scope = next.scope_hash.clone();
        if !report.partial {
            next.completion = Some(Completion {
                at: now,
                total: report.total,
                scope: next.scope_hash.clone(),
                term: report.term.clone(),
            });
            Checkpoint::clear(root, provider)?;
        }
        next.report = Some(report);
        next.save(root)
    }
    pub(crate) fn failed(
        root: &Path,
        provider: Provider,
        problem: State,
        scope: &str,
        now: i64,
    ) -> Result<(), String> {
        if problem == State::Scanning {
            return Ok(());
        }
        let mut next = Self::read(root, provider).unwrap_or_else(|| Self {
            connected: false,
            ..Self::empty(provider)
        });
        next.last_attempt_at = now;
        next.next_attempt_at = now.saturating_add(RETRY);
        next.problem = Some(problem);
        next.scope_hash = hash(scope);
        // Save the login requirement before cleanup. Even a locked journal
        // must not inadvertently re-enable unattended access.
        next.save(root)?;
        if problem == State::Login {
            Checkpoint::clear(root, provider)?;
        }
        Ok(())
    }
    pub(crate) fn connected(
        root: &Path,
        provider: Provider,
        scope: &str,
        now: i64,
        checkpoint: bool,
    ) -> Result<(), String> {
        let mut next = match Self::read(root, provider) {
            Some(saved) if saved.connected && saved.problem != Some(State::Login) => return Ok(()),
            Some(mut saved) => {
                saved.next_attempt_at = saved.next_attempt_at.max(now.saturating_add(RETRY));
                saved
            }
            None => {
                let mut saved = Self::empty(provider);
                saved.next_attempt_at = now.saturating_add(INTERVAL);
                saved
            }
        };
        next.last_attempt_at = now;
        next.problem = None;
        next.connected = true;
        next.scope_hash = hash(scope);
        if checkpoint {
            next.next_attempt_at = 0;
            if next.report.is_none() {
                next.last_checked_at = now;
            }
        }
        next.save(root)
    }
    pub(crate) fn restore_legacy(root: &Path, inbox: &Inbox) -> Result<(), String> {
        if !remember_login(root)
            || !root.join("course-work-links.dpapi").is_file()
            || !root.join("chaoxing-webview").is_dir()
            || Provider::ALL.iter().any(|p| Self::read(root, *p).is_some())
        {
            return Ok(());
        }
        let mut providers = inbox
            .items
            .iter()
            .filter(|i| !i.sample && i.identity.starts_with("live:chaoxing:work:"))
            .filter_map(|i| Provider::for_assignment(&i.link));
        if let Some(provider) = providers.next() {
            if providers.all(|p| p == provider) {
                Self::empty(provider).save(root)?;
            }
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Checkpoint {
    pub catalog: String,
    pub checked: Vec<String>,
    pub started: i64,
}

impl Checkpoint {
    pub fn read(root: &Path, provider: Provider, scope: &str, now: i64) -> Option<Self> {
        let data = read_properties(&file(root, provider, "progress")).ok()?;
        if data.get("scope")? != &hash(scope) {
            return None;
        }
        let catalog = data.get("catalog")?.to_owned();
        let started = data.get("started")?.parse::<i64>().ok()?;
        if !valid_hash(&catalog)
            || started <= 0
            || now < started
            || now - started >= PROGRESS_MAX_AGE
        {
            return None;
        }
        let mut checked = Vec::new();
        for key in data
            .get("checked")
            .map(String::as_str)
            .unwrap_or_default()
            .split('\n')
            .filter(|s| !s.is_empty())
        {
            if !valid_hash(key) || checked.len() >= 120 {
                return None;
            }
            if !checked.iter().any(|s| s == key) {
                checked.push(key.into());
            }
        }
        Some(Self {
            catalog,
            checked,
            started,
        })
    }
    pub fn wire(&self) -> String {
        format!("{}\n{}", self.catalog, self.checked.join("\n"))
    }
    pub(crate) fn remember(
        root: &Path,
        plan: &Plan,
        catalog: &str,
        courses: &Keys,
        now: i64,
    ) -> Result<(), String> {
        if !valid_hash(catalog) || courses.iter().any(|key| !valid_hash(key)) {
            return Err("课程进度标记无效。".into());
        }
        let mut next = Self::read(root, plan.provider, &plan.retry_scope, now)
            .filter(|c| c.catalog == catalog)
            .unwrap_or_else(|| Self {
                catalog: catalog.to_owned(),
                checked: Vec::new(),
                started: now,
            });
        let prior = next.checked.len();
        for key in courses {
            if next.checked.len() >= 120 {
                break;
            }
            if !next.checked.contains(key) {
                next.checked.push(key.clone());
            }
        }
        if next.checked.len() > prior {
            let data = Fields::from([
                ("scope".into(), hash(&plan.retry_scope)),
                ("catalog".into(), next.catalog),
                ("started".into(), next.started.to_string()),
                ("checked".into(), next.checked.join("\n")),
            ]);
            write_properties(&file(root, plan.provider, "progress"), &data)
                .map_err(|_| SAVE_FAILURE)?;
        }
        Snapshot::connected(root, plan.provider, &plan.scope, now, true)
    }
    pub(crate) fn clear(root: &Path, provider: Provider) -> Result<(), String> {
        match std::fs::remove_file(file(root, provider, "progress")) {
            Ok(()) => Ok(()),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(_) => Err(SAVE_FAILURE.into()),
        }
    }
}

#[derive(Clone, Debug)]
pub struct Coverage {
    pub configured: bool,
    pub coverage: String,
    pub needs_login: bool,
    pub next_check: i64,
    pub last_checked: i64,
    pub partial: bool,
    pub last_attempt: i64,
    pub last_complete: i64,
    pub remember_login: bool,
    pub can_resume: bool,
    pub current_scope: bool,
    pub complete_current_scope: bool,
    pub recently_complete: bool,
    pub connected: bool,
    pub problem: Option<State>,
}

pub fn coverage(root: &Path, inbox: &Inbox, provider: Provider, now: i64) -> Coverage {
    let plan = Plan::read(root, inbox, provider, now);
    let saved = Snapshot::read(root, provider);
    let active = plan.configured();
    let digest = hash(&plan.scope);
    let next_check = if active {
        saved
            .as_ref()
            .map(|s| s.next_check(root, &plan.scope, now))
            .unwrap_or(i64::MAX)
    } else {
        i64::MAX
    };
    Coverage {
        configured: active,
        coverage: status(root, &plan, saved.as_ref(), now, None, 0),
        needs_login: active && saved.as_ref().is_none_or(|s| !s.can_resume(root)),
        next_check,
        last_checked: saved.as_ref().map_or(0, |s| s.last_checked_at),
        partial: saved
            .as_ref()
            .is_some_and(|s| s.report.as_ref().is_some_and(|r| r.partial)),
        last_attempt: saved.as_ref().map_or(0, |s| s.last_attempt_at),
        last_complete: saved
            .as_ref()
            .and_then(|s| s.completion.as_ref())
            .map_or(0, |s| s.at),
        remember_login: remember_login(root),
        can_resume: saved.as_ref().is_some_and(|s| s.can_resume(root)),
        current_scope: saved.as_ref().is_some_and(|s| s.report_scope == digest),
        recently_complete: saved
            .as_ref()
            .is_some_and(|s| s.recently_complete(&plan.scope, now)),
        complete_current_scope: saved
            .as_ref()
            .and_then(|s| s.completion.as_ref())
            .is_some_and(|c| c.scope == digest),
        connected: saved.as_ref().is_some_and(|s| {
            s.connected
                && s.problem != Some(State::Login)
                && (s.report.is_some() || s.last_checked_at > 0)
        }),
        problem: saved.as_ref().and_then(|s| s.problem),
    }
}

pub(crate) fn status(
    root: &Path,
    plan: &Plan,
    saved: Option<&Snapshot>,
    now: i64,
    running: Option<&str>,
    retry_after: i64,
) -> String {
    let scope = hash(&plan.scope);
    let activity = match (plan.configured(), running, saved) {
        (false, _, _) => "课程作业未纳入当前汇入规则",
        (_, Some(message), _) => message,
        (_, _, None) => "课程平台尚未连接",
        (_, _, _) if !remember_login(root) => "记住登录已关闭，自动同步暂停",
        (_, _, Some(s)) => {
            if let Some(state) = s.problem {
                state.message()
            } else if !s.scope_hash.is_empty() && s.scope_hash != scope {
                "汇入范围已更新 · 等待核对"
            } else if s.report.is_none() {
                "等待首次完成课程核对"
            } else if s.report_scope == scope && s.report.as_ref().is_some_and(|r| r.partial) {
                "部分课程待核对"
            } else {
                "自动检查已开启"
            }
        }
    };
    let mut lines = vec![activity.to_owned()];
    if let Some(s) = saved {
        if let Some(c) = &s.completion {
            lines.push(format!("上次完整检查成功 · {}", date(c.at)));
        } else if s.report.is_none() && s.last_checked_at > 0 {
            lines.push(format!("上次保存进度 · {}", date(s.last_checked_at)));
        }
        let coverage = s.coverage(&scope);
        if !coverage.is_empty() {
            lines.push(coverage);
        }
    }
    if !plan.reviewed.is_empty() {
        lines.push("核对已收录作业的提交状态".into());
    } else if plan.catalog {
        lines.push("用于匹配已汇入的课程群".into());
    }
    if let Some(s) = saved.filter(|s| running.is_none() && plan.configured() && s.can_resume(root))
    {
        let earliest = s.next_check(root, &plan.scope, now).max(retry_after);
        lines.push(if earliest > now {
            format!("最早 {} · 运行期间复查", date(earliest))
        } else {
            "等待下一次自动检查".into()
        });
    }
    lines.join("\n")
}
