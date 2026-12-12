use super::{plan::*, Context};
use crate::common::{hash, valid};
use chrono::NaiveDate;
use easyddl_course_links::compact;
use easyddl_domain::Fields;
use easyddl_ingest::patterns;
use easyddl_rules::Rule;
use easyddl_store::{read_properties, write_properties};
use std::{
    collections::{BTreeMap, BTreeSet},
    path::{Path, PathBuf},
};

pub(super) fn coverage_path(dir: &Path, source: &str, route: &Rule, base: &Rule) -> PathBuf {
    let mut name = if source == "QQ" {
        "qq-history.properties"
    } else {
        "wechat-history.properties"
    }
    .to_owned();
    if route != base {
        name.push('.');
        name.push_str(&hash(&scope_of(route, "", None)));
    }
    dir.join(name)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) struct WechatCoverage {
    pub(super) originals: u32,
    pub(super) unread: u32,
    pub(super) unclear: u32,
}
impl WechatCoverage {
    pub(super) fn parse(originals: &str, unread: &str, unclear: &str) -> Option<Self> {
        Some(Self {
            originals: originals.parse().ok()?,
            unread: unread.parse().ok()?,
            unclear: unclear.parse().ok()?,
        })
    }
    pub(super) fn partial(self) -> bool {
        self.unread != 0 || self.unclear != 0
    }
    pub(super) fn summary(self) -> String {
        let mut summary = format!("最近读取原文 {} 条", self.originals);
        if self.unread != 0 {
            summary.push_str(&format!(" · {} 条原文待核对", self.unread));
        }
        if self.unclear != 0 {
            summary.push_str(&format!(" · {} 个会话待确认", self.unclear));
        }
        summary
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(super) struct State {
    pub(super) plan: Option<Plan>,
    pub(super) checked_at: i64,
    pub(super) bindings: BTreeMap<String, String>,
    pub(super) ambiguous: BTreeSet<String>,
    pub(super) missing: BTreeSet<String>,
    pub(super) newest: i64,
    pub(super) covered: Option<NaiveDate>,
    pub(super) pass: Option<Pass>,
    pub(super) next_at: i64,
    pub(super) state: String,
    pub(super) checked_groups: i32,
    pub(super) partial: bool,
    pub(super) wechat: Option<WechatCoverage>,
    pub(super) foreground_only: bool,
}

impl Default for State {
    fn default() -> Self {
        Self {
            plan: None,
            checked_at: 0,
            bindings: BTreeMap::new(),
            ambiguous: BTreeSet::new(),
            missing: BTreeSet::new(),
            newest: 0,
            covered: None,
            pass: None,
            next_at: 0,
            state: String::new(),
            checked_groups: -1,
            partial: false,
            wechat: None,
            foreground_only: false,
        }
    }
}

impl State {
    pub(super) fn current(&self, ctx: &Context) -> bool {
        self.plan.as_ref().is_some_and(|p| p.scope == ctx.scope)
    }
    pub(super) fn learned_more(&self, ctx: &Context) -> bool {
        self.plan
            .as_ref()
            .is_some_and(|p| !p.learned.is_superset(&ctx.learned))
    }
    pub(super) fn due(&self, ctx: &Context, stamp: i64) -> bool {
        if !self.current(ctx) || self.learned_more(ctx) {
            return true;
        }
        let allowed = if self.next_at > 0 {
            self.next_at
        } else {
            self.checked_at.saturating_add(INTERVAL)
        };
        allowed <= stamp || allowed > stamp.saturating_add(INTERVAL)
    }

    pub(super) fn read(file: &Path) -> Self {
        // The cache never grants access. Invalid records require a fresh pass.
        if std::fs::metadata(file).map_or(true, |m| m.len() > 1_000_000) {
            return Self::default();
        }
        read_properties(file)
            .ok()
            .and_then(|fields| Self::from_fields(&fields))
            .unwrap_or_default()
    }

    fn from_fields(values: &Fields) -> Option<Self> {
        let get = |name: &str| values.get(name).map(String::as_str).unwrap_or("");
        let yes = |name: &str| get(name).eq_ignore_ascii_case("true");
        let number = |name: &str| {
            values
                .get(name)
                .map_or(Some(0i64), |v| v.parse::<i64>().ok().filter(|n| *n >= 0))
        };
        let count = get("count").parse::<usize>().ok()?;
        let scope = values.get("scope")?.to_owned();
        if !(1..=MAX_TERMS + MAX_TOPICS).contains(&count) {
            return None;
        }
        let mut base = Vec::new();
        for i in 0..count {
            let term = get(&format!("term.{i}"));
            if !valid(term, 40) {
                return None;
            }
            base.push(Query::new(term, yes(&format!("homework.{i}"))));
        }
        let raw = get("learnedShapes");
        let learned = if raw.trim().is_empty() || raw.encode_utf16().count() > 1200 {
            BTreeSet::new()
        } else {
            raw.lines().map(str::to_owned).collect()
        };
        let plan = Plan {
            scope,
            base,
            used_model: yes("model"),
            retry_after: number("retryModelAfter")?,
            learned,
        };
        let mut saved = Self::default();
        for i in 0..120 {
            let requested = get(&format!("group.{i}"));
            if !valid(requested, 200) {
                continue;
            }
            let key = compact(requested);
            let title = get(&format!("title.{i}"));
            if valid(title, 200) {
                saved.bindings.insert(key.clone(), title.to_owned());
            }
            if yes(&format!("ambiguous.{i}")) {
                saved.ambiguous.insert(key.clone());
            }
            if yes(&format!("missing.{i}")) {
                saved.missing.insert(key);
            }
        }
        if !get("coveredThrough").is_empty() {
            saved.covered = Some(get("coveredThrough").parse().ok()?);
        }
        if values.contains_key("pass.through") {
            let planned = plan.terms(&patterns::search_cues_for(&plan.learned)).len();
            let pass = Pass {
                through: get("pass.through").parse().ok()?,
                since: get("pass.since").to_owned(),
                next: values
                    .get("pass.next")
                    .map_or(Some(0), |s| s.parse().ok())?,
                depths: get("pass.depths")
                    .split(',')
                    .take(planned + 1)
                    .map(|v| v.parse().ok())
                    .collect::<Option<Vec<_>>>()?,
            };
            if pass.valid(planned) {
                saved.pass = Some(pass);
            }
        }
        saved.plan = Some(plan);
        saved.checked_at = number("checkedAt")?;
        saved.newest = number("newest")?;
        saved.next_at = number("nextCheckAt")?;
        saved.state = get("state").to_owned();
        saved.foreground_only = yes("foregroundOnly") || saved.state == "FOCUS";
        saved.checked_groups = values
            .get("checkedGroups")
            .map_or(Some(-1), |v| v.parse().ok())?;
        saved.partial = yes("lastPartial");
        saved.wechat = WechatCoverage::parse(
            get("wechat.originals"),
            get("wechat.unread"),
            get("wechat.unclearRooms"),
        );
        Some(saved)
    }

    fn to_fields(&self) -> Result<Fields, String> {
        let plan = self.plan.as_ref().ok_or("缺少群聊检查计划。")?;
        let mut values = Fields::new();
        let mut put = |key: &str, value: &dyn ToString| {
            values.insert(key.to_owned(), value.to_string());
        };
        put("scope", &plan.scope);
        put("count", &plan.base.len());
        for (i, query) in plan.base.iter().enumerate() {
            put(&format!("term.{i}"), &query.term);
            put(&format!("homework.{i}"), &query.homework);
        }
        put("model", &plan.used_model);
        put("retryModelAfter", &plan.retry_after);
        if !plan.learned.is_empty() {
            put(
                "learnedShapes",
                &plan
                    .learned
                    .iter()
                    .map(String::as_str)
                    .collect::<Vec<_>>()
                    .join("\n"),
            );
        }
        put("checkedAt", &self.checked_at);
        let names: BTreeSet<_> = self
            .bindings
            .keys()
            .chain(&self.ambiguous)
            .chain(&self.missing)
            .collect();
        for (i, requested) in names.into_iter().enumerate() {
            put(&format!("group.{i}"), requested);
            if let Some(title) = self.bindings.get(requested) {
                put(&format!("title.{i}"), title);
            }
            if self.ambiguous.contains(requested) {
                put(&format!("ambiguous.{i}"), &true);
            }
            if self.missing.contains(requested) {
                put(&format!("missing.{i}"), &true);
            }
        }
        if self.newest > 0 {
            put("newest", &self.newest);
        }
        if let Some(through) = self.covered {
            put("coveredThrough", &through);
        }
        put("nextCheckAt", &self.next_at);
        put("state", &self.state);
        put("checkedGroups", &self.checked_groups);
        put("lastPartial", &self.partial);
        if self.foreground_only {
            put("foregroundOnly", &true);
        }
        if let Some(coverage) = self.wechat {
            put("wechat.originals", &coverage.originals);
            put("wechat.unread", &coverage.unread);
            put("wechat.unclearRooms", &coverage.unclear);
        }
        if let Some(pass) = &self.pass {
            put("pass.through", &pass.through);
            put("pass.since", &pass.since);
            put("pass.next", &pass.next);
            put(
                "pass.depths",
                &pass
                    .depths
                    .iter()
                    .map(i32::to_string)
                    .collect::<Vec<_>>()
                    .join(","),
            );
        }
        Ok(values)
    }

    pub(super) fn save(&self, file: &Path) -> Result<(), String> {
        write_properties(file, &self.to_fields()?)
            .map_err(|_| "无法保存群聊补查进度，下次将沿用原进度。".into())
    }
}
