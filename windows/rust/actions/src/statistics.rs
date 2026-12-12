use crate::{day_start, local_time, source_history, NewItem, Original};
use chrono::{Datelike, Days, NaiveDate};
use easyddl_domain::Inbox;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};

#[derive(
    Clone, Copy, Debug, Default, PartialEq, Eq, Ord, PartialOrd, Hash, Serialize, Deserialize,
)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Health {
    Healthy,
    Checking,
    Attention,
    Paused,
    #[default]
    Unknown,
}

impl Health {
    pub fn label(self) -> &'static str {
        match self {
            Self::Healthy => "正常",
            Self::Checking => "检查中",
            Self::Attention => "需处理",
            Self::Paused => "已暂停",
            Self::Unknown => "待检查",
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Connection {
    pub key: String,
    pub label: String,
    pub configured: bool,
    pub connected: bool,
    pub automatic: bool,
    pub recent_health: Health,
    pub last_attempt_at: i64,
    pub last_success_at: i64,
    pub current_coverage: bool,
}

impl Connection {
    pub fn automatic_healthy(&self, now: i64) -> bool {
        self.configured
            && self.connected
            && self.automatic
            && self.current_coverage
            && self.recent_health == Health::Healthy
            && self.last_success_at > 0
            && self.last_success_at <= now
            && self.last_attempt_at >= 0
            && self.last_attempt_at <= self.last_success_at
    }
    pub fn health(&self, now: i64) -> Health {
        if self.recent_health == Health::Healthy && !self.automatic_healthy(now) {
            Health::Unknown
        } else {
            self.recent_health
        }
    }
    fn name(&self) -> &str {
        if !self.label.trim().is_empty() {
            return &self.label;
        }
        match self.key.as_str() {
            "course:UCAS" => "国科大在线",
            "course:CHAOXING" => "学习通",
            "notification:QQ" => "QQ",
            "notification:WECHAT" => "微信",
            "original:IMPORT" => "手动导入",
            _ => "来源",
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Day {
    pub date: NaiveDate,
    pub originals: usize,
    pub coverage_complete: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SourceSummary {
    pub connection: Connection,
    pub days: Vec<Day>,
    pub total_originals: usize,
    pub automatic_healthy: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Snapshot {
    pub today: NaiveDate,
    pub week_started: NaiveDate,
    pub tracking_started_at: i64,
    pub configured_count: usize,
    pub connected_count: usize,
    pub automatic_healthy_count: usize,
    pub week_originals: usize,
    pub week_new_items: usize,
    pub week_coverage_complete: bool,
    pub sources: BTreeMap<String, SourceSummary>,
}

fn names(labels: &[&str]) -> String {
    if labels.len() > 3 {
        format!("{} 个来源", labels.len())
    } else {
        labels.join("、")
    }
}

/// A successful, up-to-date background check is healthy even if it returned
/// no originals. Incomplete coverage and newer failed attempts stay visible.
pub fn brief(now: i64, connections: &[Connection]) -> String {
    let mut order = Vec::new();
    let mut configured = HashMap::new();
    for c in connections
        .iter()
        .filter(|c| c.configured && !c.key.trim().is_empty())
    {
        if configured.insert(c.key.as_str(), c).is_none() {
            order.push(c.key.as_str());
        }
    }
    if configured.is_empty() {
        return "还没有设置汇入来源。可以先用示例选择要接入的平台。".into();
    }
    let mut groups: BTreeMap<Health, Vec<&str>> = BTreeMap::new();
    let mut manual = Vec::new();
    for connection in order.iter().filter_map(|key| configured.get(key)) {
        let state = connection.health(now);
        if state == Health::Unknown && !connection.automatic {
            manual.push(connection.name());
        } else {
            groups.entry(state).or_default().push(connection.name());
        }
    }
    let mut lines = Vec::new();
    for state in [
        Health::Attention,
        Health::Paused,
        Health::Checking,
        Health::Unknown,
        Health::Healthy,
    ] {
        if let Some(labels) = groups.get(&state) {
            let label = if state == Health::Healthy {
                "自动汇入正常"
            } else {
                state.label()
            };
            lines.push(format!("{}{label}。", names(labels)));
        }
    }
    if !manual.is_empty() {
        lines.push(format!("{}按需检查。", names(&manual)));
    }
    lines.join("\n")
}

const INVALID_TIME: &str = "无法核对本机汇入统计时间。";

fn earliest<'a>(times: &mut HashMap<&'a str, i64>, key: &'a str, at: i64) {
    let value = times.entry(key).or_insert(at);
    *value = (*value).min(at);
}

/// Count unique first writes across all sources independently of each
/// source's own first write. Unknown and future acquisition times contribute
/// neither a count nor an assertion about coverage.
pub fn compute_statistics(
    now: i64,
    tracking_started_at: i64,
    connections: &[Connection],
    originals: &[Original],
    items: &[NewItem],
) -> Result<Snapshot, String> {
    if now <= 0 || tracking_started_at < 0 {
        return Err(INVALID_TIME.into());
    }
    let today = local_time(now).ok_or(INVALID_TIME)?.date_naive();
    let week_started = today
        .checked_sub_days(Days::new(today.weekday().num_days_from_monday().into()))
        .ok_or(INVALID_TIME)?;
    let week_start = day_start(week_started).ok_or(INVALID_TIME)?;
    let covers = |at: i64| tracking_started_at > 0 && tracking_started_at <= at;
    let mut chart = Vec::with_capacity(7);
    for offset in (0..7).rev() {
        let date = today
            .checked_sub_days(Days::new(offset))
            .ok_or(INVALID_TIME)?;
        chart.push((date, day_start(date).ok_or(INVALID_TIME)?));
    }

    let mut configured = BTreeMap::new();
    for c in connections {
        if c.key.trim().is_empty()
            || c.connected && !c.configured
            || c.last_attempt_at < 0
            || c.last_success_at < 0
        {
            return Err("来源连接记录无效。".into());
        }
        if configured
            .insert(c.key.as_str(), c)
            .is_some_and(|old| old != c)
        {
            return Err("同一来源有不同的连接记录。".into());
        }
    }
    let mut original_times = HashMap::new();
    let mut source_times: HashMap<&str, HashMap<&str, i64>> = HashMap::new();
    for o in originals {
        if o.identity.trim().is_empty() || o.source_key.trim().is_empty() {
            return Err("缺少原文来源标识。".into());
        }
        if o.intake_at <= 0 || o.intake_at > now {
            continue;
        }
        earliest(&mut original_times, &o.identity, o.intake_at);
        if configured.contains_key(o.source_key.as_str()) {
            earliest(
                source_times.entry(&o.source_key).or_default(),
                &o.identity,
                o.intake_at,
            );
        }
    }
    let mut item_times = HashMap::new();
    for i in items {
        if i.canonical_identity.trim().is_empty() {
            return Err("缺少事项标识。".into());
        }
        if i.intake_at > 0 && i.intake_at <= now {
            earliest(&mut item_times, &i.canonical_identity, i.intake_at);
        }
    }
    let since = |times: &HashMap<&str, i64>| times.values().filter(|&&at| at >= week_start).count();
    let mut snapshot = Snapshot {
        today,
        week_started,
        tracking_started_at,
        configured_count: 0,
        connected_count: 0,
        automatic_healthy_count: 0,
        week_originals: since(&original_times),
        week_new_items: since(&item_times),
        week_coverage_complete: covers(week_start),
        sources: BTreeMap::new(),
    };
    for (key, connection) in configured {
        let automatic_healthy = connection.automatic_healthy(now);
        snapshot.configured_count += usize::from(connection.configured);
        snapshot.connected_count += usize::from(connection.connected);
        snapshot.automatic_healthy_count += usize::from(automatic_healthy);
        let mut days = chart
            .iter()
            .map(|&(date, at)| Day {
                date,
                originals: 0,
                coverage_complete: covers(at),
            })
            .collect::<Vec<_>>();
        if let Some(times) = source_times.get(key) {
            for &at in times.values() {
                // Calendar-based boundaries also cover repeated local hours.
                let through = chart.partition_point(|(_, start)| *start <= at);
                if through > 0 {
                    days[through - 1].originals += 1;
                }
            }
        }
        let total_originals = days.iter().map(|day| day.originals).sum();
        snapshot.sources.insert(
            key.to_owned(),
            SourceSummary {
                connection: connection.clone(),
                days,
                total_originals,
                automatic_healthy,
            },
        );
    }
    Ok(snapshot)
}

pub fn statistics(inbox: &Inbox, now: i64, connections: &[Connection]) -> Result<Snapshot, String> {
    let history = source_history(inbox);
    compute_statistics(
        now,
        history.started_at,
        connections,
        &history.originals,
        &history.items,
    )
}
