//! Checked query model shared with the Java/Android agenda wire format.
use crate::{
    memory,
    syntax::*,
    target::{self, Target},
    Draft, Effect, Inbox, Op, Response,
};
use chrono::{Datelike, Days, NaiveDate};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeSet;

mod parse;
mod results;
pub(crate) use parse::reads;
pub(crate) use parse::{named_period, named_status};
pub(crate) use results::return_to_query;
pub(crate) use results::Results;

const INVALID: &str = "查询条件无效，请核对来源、事项类型、日期和状态。";
const TOO_MANY: &str = "一次可查询最多 4 组来源条件。";
const SPECIFIC: &str = "这条查询包含更具体的条件。请分开描述，或开启 Agent 后查询。";
const OVERDUE: &str = "逾期查询需要使用待处理事项的截止时间。";
const PREVIOUS: &str = "请先查一次事项，例如「这周还有哪些作业」，再接着问。";
const KINDS: &[&str] = &["HOMEWORK", "EVENT", "REFERENCE", "SCHEDULE", "OTHER"];
const SOURCES: &[&str] = &["WECHAT", "QQ", "CHAOXING", "IMPORT", "WEB", "APP"];
const EVENTS: &[&str] = &[
    "RECEIVED",
    "RESCHEDULED",
    "CANCELLED",
    "REOPENED",
    "SOURCE_MISSING",
    "SUBMITTED",
    "APPROVAL_CONFIRMED",
    "MANUAL_REOPENED_APPROVAL",
    "NOTICE_SPLIT",
    "NOTICE_STATUS_CHOSEN",
];

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub(crate) enum Status {
    #[default]
    Open,
    Done,
    Submitted,
    Cancelled,
    SourceMissing,
    All,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub(crate) enum Period {
    #[default]
    Any,
    Today,
    Yesterday,
    Tomorrow,
    ThisWeek,
    NextWeek,
    #[serde(rename = "NEXT_7_DAYS")]
    NextSeven,
    #[serde(rename = "LAST_7_DAYS")]
    LastSeven,
    Overdue,
    NoDate,
    Range,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub(crate) enum Basis {
    #[default]
    Deadline,
    Completed,
    Received,
    Activity,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Filter {
    pub kinds: BTreeSet<String>,
    pub sources: BTreeSet<String>,
    pub keywords: Vec<String>,
    pub status: Status,
    pub period: Period,
    pub date_by: Basis,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub from: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub through: Option<String>,
    #[serde(default, skip_serializing_if = "BTreeSet::is_empty")]
    pub activity_types: BTreeSet<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub target: Option<Target>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AgendaQuery {
    pub(crate) filters: Vec<Filter>,
}

impl AgendaQuery {
    pub fn from_json(value: &Value) -> Result<Self, String> {
        Self::parse(value, true)
    }
    /// An untrusted model cannot create a target key or a source identity.
    pub fn from_model(value: &Value) -> Result<Self, String> {
        Self::parse(value, false)
    }
    pub fn stored(raw: &str) -> Option<Self> {
        if raw.is_empty() || raw.encode_utf16().count() > 16_384 {
            return None;
        }
        Self::from_json(&serde_json::from_str::<Value>(raw).ok()?).ok()
    }

    fn parse(value: &Value, local: bool) -> Result<Self, String> {
        if value.get("unsupported").is_some() {
            return Err("可以查询本机事项的类型、来源、标题、日期和处理状态。".into());
        }
        let rows = if let Some(any) = value.get("anyOf") {
            let rows = any.as_array().ok_or(INVALID)?;
            if value.as_object().is_none_or(|o| o.len() != 1) || !(2..=4).contains(&rows.len()) {
                return Err(TOO_MANY.into());
            }
            rows.as_slice()
        } else {
            std::slice::from_ref(value)
        };
        let mut filters = Vec::new();
        for value in rows {
            if !local && value.get("target").is_some() {
                return Err("模型不能指定本机来源标识。".into());
            }
            for (key, max) in [
                ("kinds", KINDS.len()),
                ("sources", SOURCES.len()),
                ("activityTypes", EVENTS.len()),
                ("keywords", 8),
            ] {
                if value
                    .get(key)
                    .and_then(Value::as_array)
                    .is_some_and(|a| a.len() > max)
                {
                    return Err(INVALID.into());
                }
            }
            if value.get("target").is_some_and(Value::is_null) {
                return Err(INVALID.into());
            }
            let mut filter =
                serde_json::from_value::<Filter>(value.clone()).map_err(|_| INVALID)?;
            for names in [
                &mut filter.kinds,
                &mut filter.sources,
                &mut filter.activity_types,
            ] {
                *names = names.iter().map(|s| s.to_ascii_uppercase()).collect();
            }
            filter.keywords = filter
                .keywords
                .into_iter()
                .map(|word| word.trim().to_string())
                .collect();
            if filter.period != Period::Range {
                filter.from = None;
                filter.through = None;
            }
            filter.validate()?;
            filters.push(filter);
        }
        Self::combine(filters)
    }

    pub(crate) fn combine(filters: Vec<Filter>) -> Result<Self, String> {
        if filters.is_empty() {
            return Err(INVALID.into());
        }
        if filters.len() > 4 {
            return Err(TOO_MANY.into());
        }
        let mut distinct = Vec::new();
        for filter in filters {
            filter.validate()?;
            if !distinct.contains(&filter) {
                distinct.push(filter);
            }
        }
        Ok(Self { filters: distinct })
    }

    pub fn json(&self) -> Value {
        if self.filters.len() == 1 {
            json!(self.filters[0])
        } else {
            json!({"anyOf":self.filters})
        }
    }

    pub fn summary(&self) -> String {
        self.filters
            .iter()
            .map(Filter::summary)
            .collect::<Vec<_>>()
            .join(" / ")
    }

    pub fn anchor(&self, today: NaiveDate) -> Self {
        let mut query = self.clone();
        for filter in &mut query.filters {
            if let Some((start, through)) = filter.bounds(today) {
                filter.period = Period::Range;
                filter.from = Some(start.to_string());
                filter.through = Some(through.to_string());
            }
        }
        query
    }

    pub(crate) fn for_kind(mut self, kind: &str) -> Result<Self, String> {
        for f in &mut self.filters {
            if !f.kinds.is_empty() && (f.kinds.len() != 1 || !f.kinds.contains(kind)) {
                return Err("默认查询需要和所设置的事项类别一致。".into());
            }
            f.kinds.insert(kind.into());
        }
        Self::combine(self.filters)
    }

    pub fn uses_targets(&self) -> bool {
        self.filters.iter().any(|f| f.target.is_some())
    }
    pub fn uses_activity(&self) -> bool {
        self.filters.iter().any(|f| f.date_by == Basis::Activity)
    }
}

fn parse_day(raw: &str) -> Option<NaiveDate> {
    let date = raw.parse::<NaiveDate>().ok()?;
    (date.to_string() == raw).then_some(date)
}

fn event_name(kind: &str) -> &str {
    match kind {
        "RECEIVED" => "新收录",
        "RESCHEDULED" => "改期",
        "CANCELLED" => "取消",
        "REOPENED" => "恢复",
        "SOURCE_MISSING" => "日历未显示",
        "SUBMITTED" => "已提交",
        "APPROVAL_CONFIRMED" => "审批通过",
        "MANUAL_REOPENED_APPROVAL" => "已恢复待办",
        "NOTICE_SPLIT" => "已分开收录作业",
        "NOTICE_STATUS_CHOSEN" => "已调整通知处理状态",
        _ => "变化",
    }
}

impl Filter {
    pub(crate) fn validate(&self) -> Result<(), String> {
        for (choices, valid) in [
            (&self.kinds, KINDS),
            (&self.sources, SOURCES),
            (&self.activity_types, EVENTS),
        ] {
            if choices
                .iter()
                .any(|choice| !valid.contains(&choice.as_str()))
            {
                return Err(INVALID.into());
            }
        }
        if self.keywords.len() > 8 {
            return Err("查询最多使用八个关键词。".into());
        }
        if self.keywords.iter().any(|s| {
            s.trim().is_empty() || s.encode_utf16().count() > 60 || s.chars().any(char::is_control)
        }) {
            return Err("查询关键词格式无效。".into());
        }
        if let Some(target) = &self.target {
            target.validate()?;
            if !self.sources.is_empty()
                && (self.sources.len() > 1 || !self.sources.contains(&target.platform))
            {
                return Err("指定的来源与查询平台不一致。".into());
            }
        }
        if self.period == Period::Range {
            let start = self.from.as_deref().and_then(parse_day).ok_or(INVALID)?;
            let end = self.through.as_deref().and_then(parse_day).ok_or(INVALID)?;
            if end < start {
                return Err("查询的开始日期应早于或等于结束日期。".into());
            }
        }
        if self.period == Period::Overdue
            && (self.status != Status::Open || self.date_by != Basis::Deadline)
        {
            return Err(OVERDUE.into());
        }
        if !self.activity_types.is_empty() && self.date_by != Basis::Activity {
            return Err("只有按变化日查询才能指定变化类型。".into());
        }
        Ok(())
    }

    fn bounds(&self, today: NaiveDate) -> Option<(NaiveDate, NaiveDate)> {
        let dow = u64::from(today.weekday().num_days_from_monday());
        let start = match self.period {
            Period::Today | Period::NextSeven => today,
            Period::Yesterday => today.pred_opt()?,
            Period::Tomorrow => today.succ_opt()?,
            Period::LastSeven => today.checked_sub_days(Days::new(6))?,
            Period::ThisWeek => today.checked_sub_days(Days::new(dow))?,
            Period::NextWeek => today.checked_add_days(Days::new(7 - dow))?,
            Period::Range => {
                return Some((
                    parse_day(self.from.as_deref()?)?,
                    parse_day(self.through.as_deref()?)?,
                ))
            }
            _ => return None,
        };
        let end = if matches!(
            self.period,
            Period::Today | Period::Tomorrow | Period::Yesterday
        ) {
            start
        } else {
            start.checked_add_days(Days::new(6))?
        };
        Some((start, end))
    }

    pub(crate) fn summary(&self) -> String {
        let mut parts = Vec::new();
        if let Some(target) = &self.target {
            parts.push(target.label.clone());
        } else if !self.sources.is_empty() {
            parts.push(
                self.sources
                    .iter()
                    .map(|s| source_name(s))
                    .collect::<Vec<_>>()
                    .join("、"),
            );
        }
        parts.push(if self.kinds.is_empty() {
            "事项".into()
        } else {
            self.kinds
                .iter()
                .map(|s| kind_name(s))
                .collect::<Vec<_>>()
                .join("、")
        });
        let status = match self.status {
            Status::Open => "待处理",
            Status::Done => "已处理",
            Status::Submitted => "已提交",
            Status::Cancelled => "已取消",
            Status::SourceMissing => "日历未显示",
            Status::All => "",
        };
        if !status.is_empty() {
            parts.push(status.into());
        }
        let period = match self.period {
            Period::Any => "",
            Period::Today => "今天",
            Period::Yesterday => "昨天",
            Period::Tomorrow => "明天",
            Period::ThisWeek => "本周",
            Period::NextWeek => "下周",
            Period::NextSeven => "未来七天",
            Period::LastSeven => "最近七天",
            Period::Overdue => "已逾期",
            Period::NoDate => "日期待确认",
            Period::Range => "",
        };
        if !period.is_empty() {
            parts.push(period.into());
        }
        if self.period == Period::Range {
            if let (Some(a), Some(b)) = (&self.from, &self.through) {
                parts.push(if a == b {
                    a.clone()
                } else {
                    format!("{a} 至 {b}")
                });
            }
        }
        if !matches!(self.period, Period::Any | Period::Overdue) {
            parts.push(
                match self.date_by {
                    Basis::Activity => "按变化日",
                    Basis::Completed => "按处理日",
                    Basis::Received => "按收录日",
                    Basis::Deadline if self.kinds.contains("SCHEDULE") && self.kinds.len() == 1 => {
                        "按开始日"
                    }
                    Basis::Deadline if self.kinds.contains("SCHEDULE") => "按事项日期",
                    Basis::Deadline => "按截止日",
                }
                .into(),
            );
        }
        if !self.keywords.is_empty() {
            parts.push(self.keywords.join("、"));
        }
        if !self.activity_types.is_empty() {
            parts.push(
                self.activity_types
                    .iter()
                    .map(|s| event_name(s))
                    .collect::<Vec<_>>()
                    .join("、"),
            );
        }
        parts.join(" · ")
    }
}
