use super::{Context, State};
use crate::{bridge::Cancel, common::*};
use chrono::{Days, Months, NaiveDate};
use easyddl_course_links::Roster;
use easyddl_model::DesktopModel;
use easyddl_rules::Rule;
use std::{collections::BTreeSet, path::Path};

pub(super) const MAX_TERMS: usize = 8;
pub(super) const MAX_TOPICS: usize = 8;
pub(super) const MAX_LEARNED: usize = 2;
pub(super) const FIRST_DEPTH: i32 = 3;
pub(super) const MAX_DEPTH: i32 = 12;
pub(super) const INTERVAL: i64 = 30 * 60 * 1000;
pub(super) const FOLLOW_UP: i64 = 2 * 60 * 1000;
const RETRY: i64 = 60 * 60 * 1000;
const DELIVERABLES: [&str; 2] = ["论文", "实验报告"];

#[derive(Debug, Clone, PartialEq, Eq)]
pub(super) struct Query {
    pub(super) term: String,
    pub(super) homework: bool,
}

impl Query {
    pub(super) fn new(term: &str, homework: bool) -> Self {
        Self {
            term: term.into(),
            homework,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(super) struct Plan {
    pub(super) scope: String,
    pub(super) base: Vec<Query>,
    pub(super) used_model: bool,
    pub(super) retry_after: i64,
    pub(super) learned: BTreeSet<String>,
}

impl Plan {
    pub(super) fn terms(&self, cues: &[String]) -> Vec<Query> {
        let mut terms = self.base.clone();
        if !self.learned.is_empty() {
            for cue in cues {
                if !terms.iter().any(|q| q.term == *cue) && valid(cue, 40) {
                    terms.push(Query::new(cue, true));
                    if terms.len() == self.base.len() + MAX_LEARNED {
                        break;
                    }
                }
            }
        }
        terms
    }

    pub(super) fn current_for(&self, ctx: &Context) -> bool {
        self.scope == ctx.scope
            && (!ctx.homework()
                || DELIVERABLES
                    .iter()
                    .all(|s| self.base.contains(&Query::new(s, true))))
    }
}

pub(super) fn scope_of(route: &Rule, course: &str, roster: Option<&Roster>) -> String {
    let groups = CHATS
        .into_iter()
        .flat_map(|s| route.groups(s).iter().map(String::as_str))
        .collect::<Vec<_>>();
    let mut scope = format!(
        "4\n{}\n{}",
        kind_set(&route.kinds),
        route.keywords.join("\n")
    );
    if route.require_all_keywords {
        scope.push_str("\n同时包含");
    }
    scope.push_str("\n\n");
    scope.push_str(&groups.join("\n"));
    if !route.excluded_keywords.is_empty() {
        scope.push_str("\n排除\n");
        scope.push_str(&route.excluded_keywords.join("\n"));
    }
    if !route.topic_keywords.is_empty() {
        scope.push_str("\n主题\n");
        scope.push_str(&route.topic_keywords.join("\n"));
    }
    if !course.trim().is_empty() {
        scope.push_str("\nQQ课程=");
        scope.push_str(course);
    }
    if route.current_qq_courses {
        scope.push_str("\nQQ本学期=");
        if let Some(roster) = roster {
            scope.push_str(&hash(&roster.scope()));
        }
    }
    scope
}

/// Homework is searched over four calendar months on the first complete pass.
/// Later passes overlap two days to catch late and out-of-order client results.
pub fn homework_start(today: NaiveDate, covered: Option<NaiveDate>) -> NaiveDate {
    let cutoff = today
        .checked_sub_months(Months::new(4))
        .unwrap_or(NaiveDate::MIN);
    covered
        .filter(|&d| d <= today)
        .and_then(|d| d.checked_sub_days(Days::new(2)))
        .unwrap_or(cutoff)
        .max(cutoff)
}

pub(super) fn select(
    dir: &Path,
    ctx: &Context,
    saved: &State,
    stamp: i64,
    cancel: &Cancel,
) -> Result<Plan, String> {
    cancel.check()?;
    if !ctx.model_enabled() {
        return Ok(build(ctx, &[], &[], false, stamp));
    }
    let cached = saved.plan.as_ref().filter(|p| p.current_for(ctx));
    let restore = |plan: &Plan| Plan {
        learned: ctx.learned.clone(),
        ..plan.clone()
    };
    if let Some(plan) = cached.filter(|p| p.used_model || stamp < p.retry_after) {
        return Ok(restore(plan));
    }
    cancel.check()?;
    let model = DesktopModel::new(dir);
    let config = model.configuration().ok().filter(|c| c.configured());
    if let Some(plan) = cached.filter(|_| config.is_none()) {
        return Ok(restore(plan));
    }
    // Only the confirmed filters and course are sent to the optional model.
    // A failed call falls back to the offline terms for one hour.
    cancel.check()?;
    let suggestions = config
        .as_ref()
        .filter(|_| ctx.model_enabled())
        .and_then(|cfg| {
            model
                .chat_search_terms(cfg, chat_label(&ctx.source), &ctx.route, &ctx.course)
                .ok()
        });
    cancel.check()?;
    if !ctx.model_enabled() {
        return Ok(build(ctx, &[], &[], false, stamp));
    }
    let (homework, general) = suggestions
        .map(|s| (s.homework, s.general))
        .unwrap_or_default();
    Ok(build(ctx, &homework, &general, config.is_some(), stamp))
}

pub(super) fn build(
    ctx: &Context,
    homework_words: &[String],
    general_words: &[String],
    configured: bool,
    stamp: i64,
) -> Plan {
    let rule = &ctx.route;
    let homework = ctx.homework();
    let general = !homework || rule.kinds.len() > 1;
    let mut terms = Vec::new();
    if homework {
        terms.push(Query::new("作业", true));
    }
    if rule.kinds.contains("EVENT") {
        terms.push(Query::new("报名", false));
    }
    if rule.kinds.contains("REFERENCE") {
        terms.push(Query::new("资料", false));
    }
    let topics: Vec<_> = rule
        .topic_keywords
        .iter()
        .filter(|s| valid(s, 40))
        .take(MAX_TOPICS)
        .collect();
    for topic in &topics {
        unique(&mut terms, Query::new(topic, false));
    }
    if terms.is_empty() {
        terms.push(Query::new("群公告", false));
    }

    let mut required = terms.clone();
    if homework {
        for word in DELIVERABLES.into_iter().chain(["补交"]) {
            unique(&mut required, Query::new(word, true));
        }
    }
    if rule.kinds.contains("EVENT") {
        for word in ["取消", "改期"] {
            unique(&mut required, Query::new(word, false));
        }
    }

    let mut proposed = Vec::new();
    for (selected, words, academic) in [
        (homework, homework_words, true),
        (general, general_words, false),
    ] {
        if selected {
            for word in words.iter().filter(|w| valid(w, 10)).take(3) {
                unique(&mut proposed, Query::new(word, academic));
            }
        }
    }
    let used_model = !proposed.is_empty();
    proposed.retain(|q| !required.contains(q));
    for academic in [true, false] {
        if let Some(query) = proposed.iter().find(|q| q.homework == academic) {
            unique(&mut terms, query.clone());
        }
    }

    let keywords = rule
        .keywords
        .iter()
        .filter(|s| valid(s, 40))
        .take(MAX_TERMS);
    if let Some(word) = keywords.clone().next() {
        unique(&mut terms, Query::new(word, !general));
    }
    for query in required.into_iter().chain(proposed) {
        unique(&mut terms, query);
    }
    for keyword in keywords {
        unique(&mut terms, Query::new(keyword, !general));
    }
    terms.truncate(MAX_TERMS + topics.len());
    Plan {
        scope: ctx.scope.clone(),
        base: terms,
        used_model,
        retry_after: if configured && !used_model {
            stamp.saturating_add(RETRY)
        } else {
            0
        },
        learned: ctx.learned.clone(),
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(super) struct Pass {
    pub(super) through: NaiveDate,
    pub(super) since: String,
    pub(super) next: usize,
    pub(super) depths: Vec<i32>,
}

impl Pass {
    pub(super) fn new(through: NaiveDate, since: String, count: usize) -> Self {
        Self {
            through,
            since,
            next: 0,
            depths: vec![FIRST_DEPTH; count],
        }
    }
    pub(super) fn valid(&self, terms: usize) -> bool {
        self.depths.len() == terms
            && self.next < terms
            && self.depths[self.next] != -1
            && self
                .depths
                .iter()
                .all(|d| *d == -1 || (FIRST_DEPTH..=MAX_DEPTH).contains(d))
            && (self.since == "all"
                || self
                    .since
                    .parse::<NaiveDate>()
                    .is_ok_and(|d| d <= self.through))
    }
    pub(super) fn finished(&self) -> usize {
        self.depths.iter().filter(|&&d| d == -1).count()
    }

    pub(super) fn record(&mut self, complete: bool, read: bool) {
        if complete {
            self.depths[self.next] = -1;
        } else if read {
            self.depths[self.next] = (self.depths[self.next] + FIRST_DEPTH).min(MAX_DEPTH);
        }
        for _ in 0..self.depths.len() {
            self.next = (self.next + 1) % self.depths.len();
            if self.depths[self.next] != -1 {
                break;
            }
        }
    }
    pub(super) fn academic_complete(&self, terms: &[Query]) -> bool {
        self.depths.len() == terms.len()
            && terms
                .iter()
                .zip(&self.depths)
                .all(|(q, &d)| !q.homework || d == -1)
    }
    pub(super) fn at_limit(&self) -> bool {
        self.depths.iter().all(|d| matches!(*d, -1 | MAX_DEPTH))
    }
}
