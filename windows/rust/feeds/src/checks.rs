//! Java-compatible web-feed-checks.properties. The latest attempt and the
//! latest successful coverage have distinct scopes and timestamps.
use crate::{
    history::{digest, Progress},
    key, label, list,
    net::{same_site, source_url, Failure},
    safe_message,
    selection::Selection,
    time::chinese_date,
    CalendarCoverage,
};
use easyddl_domain::{Fields, Inbox};
use easyddl_rules::Rule;
use std::{collections::BTreeSet, path::Path};

const FILE: &str = "web-feed-checks.properties";
pub const INTERVAL: i64 = 15 * 60_000;
const FIRST_RETRY: i64 = 2 * 60_000;
const MAX_RETRY: i64 = 60 * 60_000;
pub(crate) const MAX_ARTICLES: usize = 128;

pub fn read_checks(dir: &Path) -> Result<Fields, String> {
    easyddl_store::read_properties(&dir.join(FILE))
}
pub fn write_checks(dir: &Path, checks: &Fields) -> Result<(), String> {
    easyddl_store::write_properties(&dir.join(FILE), checks)
}
pub fn prune_checks(inbox: &Inbox, checks: &mut Fields) -> bool {
    let active = list(inbox)
        .into_iter()
        .map(|address| key(&address))
        .collect::<BTreeSet<_>>();
    let count = checks.len();
    checks.retain(|field, _| {
        field
            .rsplit_once('.')
            .is_none_or(|(_, id)| !digest(id) || active.contains(id))
    });
    checks.len() != count
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Status {
    pub address: String,
    pub label: String,
    pub active: bool,
    pub calendar: bool,
    pub text: String,
    pub health: String,
    pub attempt: String,
    pub coverage: String,
    pub last_attempt: i64,
    pub last_success: i64,
    pub next_check: i64,
    pub announcements: i32,
    pub calendar_detail: String,
    pub problem: String,
}

#[derive(Clone)]
struct Observation {
    time: i64,
    scope: String,
    result: &'static str,
}

impl Default for Observation {
    fn default() -> Self {
        Self {
            time: 0,
            scope: String::new(),
            result: "UNKNOWN",
        }
    }
}

#[derive(Clone, Default)]
struct Timing {
    scope: String,
    next: i64,
    failures: u32,
}

#[derive(Clone)]
pub(crate) struct Record {
    success: i64,
    success_scope: String,
    complete: bool,
    attempt: Observation,
    problem: String,
    pub resolved: String,
    pub identity: String,
    announcements: i32,
    calendar: String,
    pub history: Option<Progress>,
    pub articles: Vec<(String, i64)>,
    timing: Timing,
}

impl Default for Record {
    fn default() -> Self {
        Self {
            success: 0,
            success_scope: String::new(),
            complete: false,
            attempt: Observation::default(),
            problem: String::new(),
            resolved: String::new(),
            identity: String::new(),
            announcements: -1,
            calendar: String::new(),
            history: None,
            articles: Vec::new(),
            timing: Timing::default(),
        }
    }
}

pub(crate) struct Metadata {
    pub resolved: String,
    pub announcements: i32,
    pub calendar: Option<CalendarCoverage>,
    pub history: Option<Progress>,
    pub articles: Vec<(String, i64)>,
}

impl Metadata {
    pub fn new(resolved: String) -> Self {
        Self {
            resolved,
            announcements: -1,
            calendar: None,
            history: None,
            articles: Vec::new(),
        }
    }
    pub fn partial(&self) -> bool {
        self.history.as_ref().is_some_and(Progress::partial)
            || self
                .calendar
                .as_ref()
                .is_some_and(CalendarCoverage::limited)
    }
}

fn wait(failures: u32) -> i64 {
    if failures == 0 {
        INTERVAL
    } else {
        (FIRST_RETRY << (failures.min(6) - 1)).min(MAX_RETRY)
    }
}
fn classify(problem: &str, complete: bool) -> &'static str {
    if problem.is_empty() {
        if complete {
            "SUCCEEDED"
        } else {
            "PARTIAL"
        }
    } else if re!(r"^(?:网页源返回 )?HTTP (?:401|403)[.。]?$").is_match(problem) {
        "PERMISSION_REQUIRED"
    } else {
        "FAILED"
    }
}
fn valid_scope(value: &str) -> bool {
    value.is_empty() || digest(value)
}

impl Timing {
    fn decode(raw: &str) -> Option<Self> {
        let mut fields = raw.split(':');
        let scope = fields.next()?;
        let next = fields.next()?.parse::<i64>().ok()?;
        let failures = fields.next()?.parse::<u32>().ok()?;
        if !digest(scope) || next <= 0 || failures > 6 || fields.next().is_some() {
            return None;
        }
        Some(Self {
            scope: scope.into(),
            next,
            failures,
        })
    }
}

impl Observation {
    fn decode(raw: &str, success: i64, problem: &str) -> Option<Self> {
        let mut fields = raw.split(':');
        let time = fields.next()?.parse::<i64>().ok()?;
        let scope = fields.next()?;
        let result = fields.next()?;
        if time <= 0 || time < success || !valid_scope(scope) || fields.next().is_some() {
            return None;
        }
        let result = match result {
            "SUCCEEDED" if time == success && problem.is_empty() => "SUCCEEDED",
            "PARTIAL" if time == success && problem.is_empty() => "PARTIAL",
            failed if !problem.is_empty() && failed == classify(problem, false) => {
                classify(problem, false)
            }
            _ => return None,
        };
        Some(Self {
            time,
            scope: scope.into(),
            result,
        })
    }
}

impl Record {
    /// Earlier versions only wrote success + scheduler. A recent failure
    /// cannot be used to infer the scope of a preceding successful run.
    fn legacy(&mut self) {
        if self.problem.is_empty() {
            if self.success <= 0 {
                return;
            }
            self.complete = !self.history.as_ref().is_some_and(Progress::partial)
                && (self.calendar.is_empty()
                    || re!(r"^本次读取 [0-9]+ 条日程$").is_match(&self.calendar));
            if self.timing.failures == 0
                && self.timing.next.saturating_sub(INTERVAL) == self.success
            {
                self.success_scope.clone_from(&self.timing.scope)
            }
            self.attempt = Observation {
                time: self.success,
                scope: self.success_scope.clone(),
                result: classify("", self.complete),
            };
        } else {
            let time = self.timing.next.saturating_sub(wait(self.timing.failures));
            let known = time > 0 && time >= self.success;
            self.attempt = Observation {
                time: if known { time } else { 0 },
                scope: if known {
                    self.timing.scope.clone()
                } else {
                    String::new()
                },
                result: classify(&self.problem, false),
            };
        }
    }

    pub fn read(checks: &Fields, address: &str) -> Self {
        let id = key(address);
        let get = |name: &str| checks.get(&format!("{name}.{id}")).map(String::as_str);
        let Some(success) = get("success")
            .and_then(|s| s.parse::<i64>().ok())
            .filter(|v| *v >= 0)
        else {
            return Self::default();
        };
        let Ok(site) = source_url(address) else {
            return Self::default();
        };
        let on_site = |address: &str| same_site(&site, &site, address).map(String::from);
        let resolved = get("address").and_then(on_site).unwrap_or_default();
        let identity = get("identity")
            .and_then(on_site)
            .unwrap_or_else(|| resolved.clone());
        let mut state = Self {
            success,
            resolved,
            identity,
            problem: safe_message(get("problem").unwrap_or_default()),
            announcements: get("announcements")
                .and_then(|v| v.parse::<i32>().ok())
                .unwrap_or(-1),
            calendar: safe_message(get("calendar").unwrap_or_default()),
            timing: get("timing").and_then(Timing::decode).unwrap_or_default(),
            history: get("history").and_then(Progress::decode),
            articles: get("articles")
                .unwrap_or_default()
                .split(',')
                .filter_map(|part| {
                    let (hash, until) = part.split_once(':')?;
                    if !digest(hash) {
                        return None;
                    }
                    Some((hash.to_owned(), until.parse().ok()?))
                })
                .take(MAX_ARTICLES)
                .collect(),
            ..Self::default()
        };
        if get("attempt").is_none() && get("success-scope").is_none() {
            state.legacy();
            return state;
        }
        state.attempt = get("attempt")
            .and_then(|v| Observation::decode(v, success, &state.problem))
            .unwrap_or_default();
        if let Some((scope, complete)) = get("success-scope").and_then(|v| v.split_once(':')) {
            if success > 0 && valid_scope(scope) && matches!(complete, "true" | "false") {
                state.success_scope = scope.into();
                state.complete = complete == "true";
            }
        }
        state
    }

    pub fn next(&self, scope: &str, now: i64) -> i64 {
        let at = self.timing.next;
        if self.timing.scope != scope || at.saturating_sub(now) > MAX_RETRY {
            0
        } else {
            at
        }
    }
    pub fn last_attempt(&self) -> i64 {
        self.attempt.time
    }

    pub fn record(
        &mut self,
        scope: &str,
        result: Result<&Metadata, &Failure>,
        count: usize,
        now: i64,
    ) {
        if self.attempt.time > now {
            return;
        }
        let retry = result.is_err_and(|e| e.retryable);
        let failures = if !retry {
            0
        } else if self.timing.scope == scope {
            (self.timing.failures + 1).min(6)
        } else {
            1
        };
        self.timing = Timing {
            scope: scope.into(),
            next: now.saturating_add(wait(failures)),
            failures,
        };
        match result {
            Ok(data) => {
                self.success = now;
                self.success_scope = scope.to_owned();
                self.complete = !data.partial();
                self.problem.clear();
                self.resolved.clone_from(&data.resolved);
                if self.identity.is_empty() {
                    self.identity.clone_from(&data.resolved)
                }
                self.announcements = data.announcements;
                self.calendar = data
                    .calendar
                    .as_ref()
                    .map(|c| c.summary(count))
                    .unwrap_or_default();
                self.history.clone_from(&data.history);
                self.articles.clone_from(&data.articles);
            }
            Err(error) => self.problem = safe_message(&error.message),
        }
        self.attempt = Observation {
            time: now,
            scope: scope.into(),
            result: classify(&self.problem, self.complete),
        };
    }

    pub fn save(&self, checks: &mut Fields, address: &str) {
        let id = key(address);
        let mut put = |name: &str, value: String| {
            let field = format!("{name}.{id}");
            if value.is_empty() && !matches!(name, "address" | "problem") {
                checks.remove(&field);
            } else {
                checks.insert(field, value);
            }
        };
        put("success", self.success.to_string());
        put(
            "attempt",
            format!(
                "{}:{}:{}",
                self.attempt.time, self.attempt.scope, self.attempt.result
            ),
        );
        put(
            "success-scope",
            format!("{}:{}", self.success_scope, self.complete),
        );
        put("problem", self.problem.clone());
        put("address", self.resolved.clone());
        put("identity", self.identity.clone());
        put("announcements", self.announcements.to_string());
        put("calendar", self.calendar.clone());
        put(
            "history",
            self.history
                .as_ref()
                .map(Progress::encode)
                .unwrap_or_default(),
        );
        put(
            "timing",
            format!(
                "{}:{}:{}",
                self.timing.scope, self.timing.next, self.timing.failures
            ),
        );
        put(
            "articles",
            self.articles
                .iter()
                .take(MAX_ARTICLES)
                .map(|(k, v)| format!("{k}:{v}"))
                .collect::<Vec<_>>()
                .join(","),
        );
    }

    fn status(self, address: String, active: bool, scope: Selection) -> Status {
        let calendar = scope.calendar || !self.calendar.is_empty();
        let name = if calendar {
            let host = source_url(&address)
                .ok()
                .and_then(|url| url.host_str().map(str::to_owned))
                .unwrap_or_default();
            format!("日历 · {host}")
        } else {
            label(&address)
        };
        let mut lines = vec![name.clone()];
        if !scope.rule.kinds.is_empty() {
            lines.push(safe_message(&scope.rule.filter_scope().summary()))
        }
        let current = self.timing.scope == scope.schedule_key;
        if !active {
            lines.push("已暂停".into())
        } else if self.attempt.time == 0 && self.success == 0 && self.problem.is_empty() {
            lines.push("待更新".into())
        } else {
            if !calendar
                && !self.resolved.is_empty()
                && !crate::pending::equivalent(&address, &self.resolved)
            {
                lines.push(format!("→ {}", label(&self.resolved)));
            }
            if self.announcements >= 0 {
                let title = if self.history.is_some() {
                    "本次读取"
                } else {
                    "公告列表"
                };
                lines.push(format!("{title} {} 条", self.announcements));
            }
            if let Some(progress) = &self.history {
                lines.push(safe_message(&progress.description()))
            }
            if !self.calendar.is_empty() {
                lines.push(self.calendar.clone())
            }
            if self.success > 0 {
                lines.push(format!("上次成功 {}", chinese_date(self.success)))
            }
            if !self.problem.is_empty() {
                lines.push(self.problem.clone())
            }
            if current && self.timing.failures > 0 {
                lines.push(format!("下次尝试 {}", chinese_date(self.timing.next)))
            }
        }
        let coverage = if self.success_scope.is_empty() {
            "UNKNOWN"
        } else if self.success_scope != scope.schedule_key {
            "PREVIOUS"
        } else if self.complete {
            "CURRENT"
        } else {
            "PARTIAL"
        };
        let health = if !active {
            "PAUSED"
        } else if self.attempt.scope != scope.schedule_key {
            "UNKNOWN"
        } else {
            match self.attempt.result {
                "SUCCEEDED" if coverage == "CURRENT" => "HEALTHY",
                "PARTIAL" => "CHECKING",
                "PERMISSION_REQUIRED" | "FAILED" => "ATTENTION",
                _ => "UNKNOWN",
            }
        };
        Status {
            address,
            label: name,
            active,
            calendar,
            text: lines.join(" · "),
            health: health.into(),
            attempt: self.attempt.result.into(),
            coverage: coverage.into(),
            last_attempt: self.attempt.time,
            last_success: self.success,
            next_check: if !active {
                -1
            } else if current {
                self.timing.next
            } else {
                0
            },
            announcements: if self.success > 0 {
                self.announcements
            } else {
                -1
            },
            calendar_detail: if self.success > 0 {
                self.calendar
            } else {
                String::new()
            },
            problem: self.problem,
        }
    }
}

pub fn status(inbox: &Inbox, checks: &Fields) -> Vec<Status> {
    let rule = Rule::from_inbox(inbox);
    list(inbox)
        .into_iter()
        .map(|address| {
            let scope = Selection::for_feed(&rule, &address);
            let active = rule.uses_web(&address);
            Record::read(checks, &address).status(address, active, scope)
        })
        .collect()
}
