//! Convert an inspected course list to ordinary capture inputs. Coverage,
//! observed identities and explicit submission proof stay separate: "已完成"
//! alone can recover a link, but never marks an assignment submitted.
use crate::links::{
    self, ambiguous_assignment, assignment_address, assignment_course_target, assignment_key,
    assignment_match, full_assignment_identity, matches_unambiguous_assignment, Provider,
};
use crate::wire::{field, flag, number, text};
use easyddl_domain::{Evidence, Fields, Input};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};

pub(crate) type Keys = BTreeSet<String>;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Disposition {
    Open,
    Submitted,
    Closed,
    Unknown,
}

pub fn disposition(label: &str) -> Disposition {
    match label {
        "未交" | "未提交" | "未完成" | "待提交" | "待作答" | "待完成" | "去作答" | "继续作答"
        | "可补交" | "补交" | "未作答" | "待重做" => Disposition::Open,
        "已交" | "已提交" | "已批阅" | "待批阅" | "待互评" => Disposition::Submitted,
        "已截止" | "已结束" | "不可补交" | "逾期未交" => Disposition::Closed,
        _ => Disposition::Unknown,
    }
}

#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord)]
pub struct Row {
    pub course: String,
    pub title: String,
    pub address: String,
    pub status: String,
    pub deadline: String,
    pub observed_at: i64,
    pub key: String,
}

impl Row {
    pub fn read(provider: Provider, row: &Value, course: &str, observed_at: i64) -> Option<Self> {
        if course.trim().is_empty() || course.encode_utf16().count() > 160 || observed_at <= 0 {
            return None;
        }
        let address = links::assignment_address(text(row, "url"))?;
        if !provider.accepts(&address) {
            return None;
        }
        let key = assignment_key(&address)?;
        if !full_assignment_identity(&key) {
            return None;
        }
        let title = text(row, "title").trim();
        let status = text(row, "status").trim();
        let deadline = text(row, "deadline").trim();
        if title.is_empty()
            || title.encode_utf16().count() > 160
            || status.is_empty()
            || status.encode_utf16().count() > 20
            || deadline.encode_utf16().count() > 65
        {
            return None;
        }
        Some(Self {
            course: course.into(),
            title: title.into(),
            address,
            status: status.into(),
            deadline: deadline.into(),
            observed_at,
            key,
        })
    }

    pub fn page(
        provider: Provider,
        page: &Value,
        course: &str,
        observed_at: i64,
    ) -> Option<Vec<Self>> {
        if flag(page, "unresolvedClosed") {
            return None;
        }
        let mut result = Vec::new();
        for name in ["rows", "closedRows"] {
            let values = page.get(name)?.as_array()?;
            if values.len() > 300 {
                return None;
            }
            for value in values {
                result.push(Self::read(provider, value, course, observed_at)?);
            }
        }
        Some(result)
    }

    pub fn disposition(&self) -> Disposition {
        disposition(&self.status)
    }
    pub fn submitted(&self) -> bool {
        self.disposition() == Disposition::Submitted
    }
    pub fn can_bind(&self) -> bool {
        self.disposition() != Disposition::Unknown
    }
    pub fn identity_only(&self) -> bool {
        self.status == "已完成"
    }
    pub fn body(&self) -> String {
        let deadline = if self.deadline.is_empty() {
            String::new()
        } else {
            format!("\n截止时间 {}", self.deadline)
        };
        format!(
            "【{}】{}\n{}{}\n{}",
            self.course, self.title, self.status, deadline, self.address
        )
    }
    pub fn due(&self) -> Option<i64> {
        easyddl_dates::list_time(&self.body(), self.observed_at)
    }
    pub fn fingerprint(&self) -> String {
        links::hash(&format!("course-archive\n{}", self.body()))
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    Submitted,
    Reopened,
    Pending,
    Unknown,
}

#[derive(Debug, Default, Clone)]
pub struct Submission {
    compatible: Keys,
    exact: Keys,
    pending: Keys,
    pub observed: Keys,
}
impl Submission {
    pub fn from_rows(
        completed: &Keys,
        explicit: &Keys,
        pending: &Keys,
        complete: bool,
        covered: bool,
        rows: &[Row],
    ) -> Self {
        if !covered {
            return Self::default();
        }
        let observed = completed
            .iter()
            .chain(explicit)
            .chain(pending)
            .chain(rows.iter().map(|row| &row.key))
            .cloned()
            .collect();
        let mut result = Self {
            pending: pending.clone(),
            observed,
            ..Self::default()
        };
        for key in explicit.intersection(completed) {
            if ambiguous_assignment(key, &result.observed, None)
                || matches_unambiguous_assignment(key, pending, &result.observed)
            {
                continue;
            }
            if complete {
                result.compatible.insert(key.clone());
            } else if full_assignment_identity(key) {
                result.exact.insert(key.clone());
            }
        }
        result
    }
    pub fn is_empty(&self) -> bool {
        self.compatible.is_empty() && self.exact.is_empty()
    }
    pub fn matches(&self, key: &str) -> bool {
        !self.is_empty()
            && !ambiguous_assignment(key, &self.observed, None)
            && !matches_unambiguous_assignment(key, &self.pending, &self.observed)
            && (matches_unambiguous_assignment(key, &self.compatible, &self.observed)
                || full_assignment_identity(key)
                    && self.exact.iter().any(|k| assignment_match(key, k) == 2))
    }
    pub fn reported(&self, key: &str, reported: &Keys) -> bool {
        matches_unambiguous_assignment(key, reported, &self.observed)
    }
    pub fn status(
        &self,
        key: &str,
        reported: &Keys,
        pending: &Keys,
        reopened: &Keys,
        complete: bool,
        covered: bool,
    ) -> Outcome {
        if !covered || ambiguous_assignment(key, &self.observed, None) {
            return Outcome::Unknown;
        }
        if !matches_unambiguous_assignment(key, pending, &self.observed) {
            return if self.matches(key) {
                Outcome::Submitted
            } else {
                Outcome::Unknown
            };
        }
        if self.reported(key, reported) {
            return Outcome::Unknown;
        }
        let reopen = if complete {
            matches_unambiguous_assignment(key, reopened, &self.observed)
        } else {
            full_assignment_identity(key) && reopened.iter().any(|k| assignment_match(key, k) == 2)
        };
        if reopen {
            Outcome::Reopened
        } else {
            Outcome::Pending
        }
    }

    fn confirm_rows(&self, rows: &mut [Row], pending: &Keys) {
        for row in rows {
            let key = &row.key;
            if ambiguous_assignment(key, &self.observed, None)
                || matches!(
                    row.disposition(),
                    Disposition::Submitted | Disposition::Closed
                ) && matches_unambiguous_assignment(key, pending, &self.observed)
                || row.submitted() && !self.matches(key)
            {
                row.status = "待核对".into();
            }
        }
    }
}

#[derive(Clone, Debug)]
pub struct ClassRead {
    pub target: String,
    pub exact: bool,
    pub conflicting: bool,
}

#[derive(Debug, Default)]
pub struct Scan {
    pub inputs: Vec<Input>,
    pub completed: Submission,
    pub reported_completed: Keys,
    pub pending: Keys,
    pub courses: Vec<String>,
    pub inspected: usize,
    pub skipped: usize,
    pub partial: bool,
    pub covered: bool,
    pub status_only: bool,
    pub backfill: Option<Vec<Row>>,
    pub class_read: Option<ClassRead>,
}

#[derive(Clone, Copy, Debug)]
pub struct Options<'a> {
    pub provider: Provider,
    pub partial: bool,
    pub pages_missing: bool,
    pub status_only: bool,
    pub catalog_class: &'a str,
}
impl Options<'_> {
    pub fn complete(provider: Provider) -> Self {
        Self {
            provider,
            partial: false,
            pages_missing: false,
            status_only: false,
            catalog_class: "",
        }
    }
}

fn keys(page: &Value, name: &str, provider: Provider, out: &mut Keys) -> bool {
    let Some(values) = page.get(name) else {
        return true;
    };
    let Some(list) = values.as_array() else {
        return false;
    };
    let mut valid = list.len() <= 300;
    for value in list.iter().take(300) {
        if let Some(key) = value
            .as_str()
            .filter(|s| provider.accepts(s))
            .and_then(assignment_address)
            .and_then(|s| assignment_key(&s))
        {
            out.insert(key);
        } else {
            valid = false;
        }
    }
    valid
}

fn work_input(
    provider: Provider,
    row: &Value,
    list: &links::Route,
    course: &str,
    observed: i64,
    work: Option<String>,
) -> Option<Input> {
    let title = field(row, "title", 160);
    let status = field(row, "status", 20);
    if title.is_empty()
        || disposition(&status) != Disposition::Open
        || work.is_none() && list.course_scope.is_empty() && course.is_empty()
    {
        return None;
    }
    let scope = if list.course_scope.is_empty() {
        course
    } else {
        &list.course_scope
    };
    let legacy_identity = format!("chaoxing:course:{}\n{scope}\n{title}", list.host);
    let identity = work
        .as_ref()
        .map(|link| format!("chaoxing:work:{link}"))
        .unwrap_or_else(|| legacy_identity.clone());
    let deadline = field(row, "deadline", 45)
        .replace('T', " ")
        .replace('：', ":");
    let time_text = field(row, "timeText", 80);
    let mut body = if course.is_empty() {
        String::new()
    } else {
        format!("【{course}】")
    };
    body.push_str(&format!("{title}\n{status}"));
    let due = if deadline.is_empty() {
        None
    } else {
        let line = format!("\n截止时间 {deadline}");
        body.push_str(&line);
        easyddl_dates::list_time(&format!("{status}{line}"), observed)
    };
    if let Some(link) = work.as_deref() {
        body.push('\n');
        body.push_str(link);
    }
    let mut key = format!("{identity}\n{body}");
    if easyddl_dates::has_countdown(&time_text) {
        key.push_str("\n倒计时");
        body.push_str(&format!("\n{time_text}（抓取时）"));
    }
    let mut extra = Fields::from([
        ("provider".into(), provider.name().into()),
        ("course".into(), course.into()),
    ]);
    if let Some(target) = work
        .as_deref()
        .and_then(assignment_course_target)
        .filter(|target| links::exact_class(target))
    {
        extra.insert("course.target".into(), target);
    }
    let evidence = Evidence {
        channel: "CHAOXING".into(),
        origin: if course.is_empty() {
            "学习通作业页".into()
        } else {
            course.into()
        },
        body,
        time: observed,
        link: work.unwrap_or_default(),
        key,
        ..Evidence::default()
    };
    Some(Input {
        evidence,
        kind: "HOMEWORK".into(),
        title,
        identity,
        legacy_identity,
        status,
        deadline,
        due,
        extra,
        ..Input::default()
    })
}

pub fn scan(pages: &[Value], options: Options<'_>, now: i64) -> Scan {
    let provider = options.provider;
    let mut result = Scan {
        status_only: options.status_only,
        ..Scan::default()
    };
    let mut missing = options.pages_missing || pages.len() > 25;
    let mut archive = Vec::new();
    let mut backfill_covered = pages.first().is_some_and(|page| !flag(page, "earlier"));
    let mut explicit = Keys::new();
    let mut input_index = BTreeMap::new();
    let selected = links::exact_class(options.catalog_class);
    let mut exact_lists = !pages.is_empty();
    let mut conflicting = false;
    for page in pages.iter().take(25) {
        let address = text(page, "page");
        let Some(list) = links::route(address, false).filter(|_| provider.accepts(address)) else {
            conflicting |= selected;
            missing = true;
            continue;
        };
        let observed = easyddl_dates::observed_at(number(page, "capturedAt"), now);
        let list_class = links::list_course_target(address);
        if selected {
            if list_class
                .as_ref()
                .is_some_and(|target| !links::matches_class(options.catalog_class, target))
            {
                conflicting = true;
            }
            exact_lists &= list_class.as_deref() == Some(options.catalog_class);
        }
        let mut course = field(page, "course", 160);
        if course.is_empty() && !list.course_scope.is_empty() {
            course = format!("课程 {}", list.course_scope.replace('/', "·"));
        }
        if let Some(rows) = Row::page(provider, page, &course, observed) {
            if selected
                && rows.iter().any(|row| {
                    assignment_course_target(&row.address).as_deref() != Some(options.catalog_class)
                })
            {
                conflicting = true;
            }
            archive.extend(rows);
        } else {
            backfill_covered = false;
        }
        if !course.is_empty() && !result.courses.contains(&course) {
            result.courses.push(course.clone());
        }
        let inspected = number(page, "inspected").clamp(0, 2000) as usize;
        result.inspected += inspected;
        result.skipped += number(page, "skipped").clamp(0, 2000) as usize;
        missing |= flag(page, "more")
            || inspected == 0 && !flag(page, "empty")
            || flag(page, "unresolvedPending");
        missing |= !keys(page, "completed", provider, &mut result.reported_completed);
        missing |= !keys(page, "explicitCompleted", provider, &mut explicit);
        missing |= !keys(page, "pendingConflicts", provider, &mut result.pending);
        let Some(rows) = page.get("rows").and_then(Value::as_array) else {
            missing = true;
            continue;
        };
        missing |= rows.len() > 300;
        for row in rows.iter().take(300) {
            if !row.is_object() {
                result.skipped += 1;
                missing = true;
                continue;
            }
            let link = text(row, "url");
            let work = assignment_address(link).filter(|s| provider.accepts(s));
            if let Some(assignment) = work
                .as_deref()
                .and_then(assignment_key)
                .filter(|_| disposition(&field(row, "status", 20)) == Disposition::Open)
            {
                result.pending.insert(assignment);
            } else {
                missing = true;
            }
            if selected
                && work
                    .as_deref()
                    .and_then(assignment_course_target)
                    .is_some_and(|target| !links::matches_class(options.catalog_class, &target))
            {
                conflicting = true;
            }
            let Some(input) = work_input(provider, row, &list, &course, observed, work) else {
                result.skipped += 1;
                continue;
            };
            let index = input_index
                .entry(input.identity.clone())
                .or_insert(result.inputs.len());
            if *index == result.inputs.len() {
                result.inputs.push(input);
            } else {
                result.inputs[*index] = input;
            }
        }
    }
    result.partial = options.partial || missing || result.skipped > 0 || conflicting;
    result.covered = !missing && !conflicting;
    if selected {
        result.class_read = Some(ClassRead {
            target: options.catalog_class.to_owned(),
            exact: exact_lists && backfill_covered && !result.partial,
            conflicting,
        });
    }
    if conflicting {
        result.inputs.clear();
        result.reported_completed.clear();
        result.pending.clear();
        return result;
    }
    result.completed = Submission::from_rows(
        &result.reported_completed,
        &explicit,
        &result.pending,
        !result.partial,
        result.covered,
        &archive,
    );
    if backfill_covered && !result.partial {
        result.completed.confirm_rows(&mut archive, &result.pending);
        result.backfill = Some(archive);
    }
    result
}
