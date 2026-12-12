use super::{
    homework_start,
    plan::{self, Pass, Plan, Query, FOLLOW_UP, INTERVAL, MAX_DEPTH},
    state::WechatCoverage,
    Checked, Context, HistoryMode, Scan, State,
};
use crate::{
    bridge::{self, Cancel, Mode},
    common::*,
    feedback,
};
use chrono::{Local, NaiveDate, NaiveDateTime, TimeZone};
use easyddl_course_links::compact;
use easyddl_domain::{Evidence, Inbox, Input};
use easyddl_ingest::{patterns, probe, split_chat};
use std::{
    collections::{BTreeMap, BTreeSet},
    path::Path,
};

fn java_space(ch: char) -> bool {
    matches!(ch, ' ' | '\t'..='\r')
}

/// Stable pre-digest key. Keeping word boundaries avoids conflating e.g. "AB C" and "A BC".
pub fn evidence_key(protocol: &str, origin: &str, body: &str, time: i64) -> String {
    let text = body
        .trim()
        .split(java_space)
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" ");
    format!(
        "{protocol}:2:{}\n{time}\n{text}",
        origin.replace(java_space, "")
    )
}

pub fn legacy_evidence_key(protocol: &str, origin: &str, body: &str, time: i64) -> String {
    format!(
        "{protocol}:{}\n{time}\n{}",
        origin.replace(java_space, ""),
        body.replace(java_space, "")
    )
}

pub(crate) fn group_matches_course(channel: &str, origin: &str, course: &str) -> bool {
    channel != "QQ" || course.trim().is_empty() || compact(origin).contains(&compact(course))
}

struct Search {
    plan: Plan,
    terms: Vec<Query>,
    today: NaiveDate,
    automatic: bool,
    foreground_only: bool,
    same_plan: bool,
    covered: Option<NaiveDate>,
    pass: Option<Pass>,
    checks_course: bool,
    names: BTreeMap<String, String>,
    existing: BTreeMap<String, String>,
    command: Vec<String>,
}

impl Search {
    fn prepare(
        ctx: &Context,
        saved: &State,
        plan: Plan,
        today: NaiveDate,
        mode: HistoryMode,
    ) -> Result<Self, String> {
        let automatic = mode == HistoryMode::Automatic;
        let terms = plan.terms(&patterns::search_cues_for(&plan.learned));
        if terms.is_empty() {
            return Err("当前范围没有可用的搜索词。".into());
        }
        let same_scope = saved.current(ctx);
        let same_plan = same_scope && saved.plan.as_ref().is_some_and(|p| p.base == plan.base);
        let foreground_only = same_scope && saved.foreground_only;
        let retain = same_plan && !saved.learned_more(ctx);
        let covered = saved.covered.filter(|&d| retain && d <= today);
        let mut since = if ctx.homework() {
            homework_start(today, covered.filter(|_| mode != HistoryMode::Full)).to_string()
        } else {
            "all".into()
        };
        let mut pass = saved.pass.clone().filter(|p| {
            retain
                && p.valid(terms.len())
                && saved
                    .plan
                    .as_ref()
                    .is_some_and(|old| old.terms(&patterns::search_cues_for(&old.learned)) == terms)
        });
        let mut depth = MAX_DEPTH;
        let jobs = if automatic {
            let progress = pass
                .take()
                .filter(|p| (0..=2).contains(&(today - p.through).num_days()))
                .unwrap_or_else(|| Pass::new(today, since.clone(), terms.len()));
            if ctx.homework() {
                // Preserve the per-word cursor across midnight but never cross the four-month cutoff.
                if let Ok(resume) = progress.since.parse::<NaiveDate>() {
                    since = resume.max(homework_start(today, None)).to_string();
                }
            }
            let index = progress.next;
            depth = progress.depths[index];
            pass = Some(progress);
            &terms[index..index + 1]
        } else {
            &terms[..]
        };
        let checks_course = ctx.course_scoped() && jobs.iter().any(|q| q.homework);
        let requested = ctx.requests();
        let mut names = BTreeMap::new();
        let mut existing = BTreeMap::new();
        let mut selected = Vec::new();
        if ctx.course_scoped() {
            let roster = ctx
                .roster
                .as_ref()
                .ok_or("等待从国科大在线核对本学期课程目录。")?;
            if requested.is_empty() {
                return Err("本学期课程群尚未匹配。".into());
            }
            selected.push(format!("current:{}", roster.term));
        }
        for name in requested {
            if !valid(&name, 60) || name.encode_utf16().count() < 2 {
                return Err("群聊名称无效，请重新核对范围。".into());
            }
            let key = compact(&name);
            if key.is_empty() || names.insert(key.clone(), name.clone()).is_some() {
                return Err("群聊名称重复，请重新核对范围。".into());
            }
            if !ctx.course_scoped() || same_plan {
                if let Some(title) = saved
                    .bindings
                    .get(&key)
                    .filter(|s| s.encode_utf16().count() >= 2 && (!ctx.exact || key == compact(s)))
                {
                    existing.insert(key.clone(), title.clone());
                }
            }
            if !ctx.course_scoped() || checks_course {
                let title = if ctx.course_scoped() {
                    String::new()
                } else if ctx.exact {
                    name.clone()
                } else {
                    existing.get(&key).cloned().unwrap_or_default()
                };
                selected.extend([name, title]);
            }
        }
        let ranges = jobs
            .iter()
            .map(|q| if q.homework { since.as_str() } else { "all" })
            .collect::<Vec<_>>()
            .join(",");
        let mode = if !automatic {
            "manual"
        } else if foreground_only {
            "focused"
        } else {
            "auto"
        };
        let course = if names.is_empty() && jobs.iter().all(|q| q.homework) {
            ctx.course.clone()
        } else {
            String::new()
        };
        let mut command = vec![
            format!("{}-history", ctx.source.to_ascii_lowercase()),
            mode.to_owned(),
            today.to_string(),
            ranges,
            course,
            encode(&selected.join("\n")),
            depth.to_string(),
        ];
        command.extend(jobs.iter().map(|q| q.term.clone()));
        Ok(Self {
            plan,
            terms,
            today,
            automatic,
            foreground_only,
            same_plan,
            covered,
            pass,
            checks_course,
            names,
            existing,
            command,
        })
    }

    fn matches_title(&self, ctx: &Context, name: &str, title: &str) -> bool {
        if !self.names.contains_key(name) || !valid(title, 200) {
            return false;
        }
        if ctx.course_scoped() {
            return ctx
                .roster
                .as_ref()
                .and_then(|r| r.course_for_group(title))
                .is_some_and(|c| compact(c) == name)
                && ctx.route.allows_group(&ctx.source, title);
        }
        let title = compact(title);
        let expected = self
            .existing
            .get(name)
            .map_or_else(|| name.to_owned(), |s| compact(s));
        if ctx.source == "QQ" && !ctx.exact && !self.existing.contains_key(name) {
            title.contains(&expected)
        } else {
            title == expected
        }
    }
}

#[derive(Default)]
struct Capture {
    received: Vec<Raw>,
    bytes: usize,
    confirmed: BTreeMap<String, String>,
    ambiguous: BTreeSet<String>,
    unclear: BTreeSet<String>,
    wechat: Option<WechatCoverage>,
    groups: i32,
    partial: bool,
    damaged: bool,
    state: String,
}

struct Raw {
    origin: String,
    body: String,
    time: i64,
}

impl Raw {
    fn decode(room: &str, time: &str, text: &str) -> Option<Self> {
        let origin = decode(room)?.trim().to_owned();
        let body = decode(text)?.trim().to_owned();
        if !valid(&origin, 200) || body.is_empty() || body.encode_utf16().count() > 12_000 {
            return None;
        }
        let stamp = decode(time)?;
        let sent = NaiveDateTime::parse_from_str(&stamp, "%Y-%m-%dT%H:%M")
            .or_else(|_| NaiveDateTime::parse_from_str(&stamp, "%Y-%m-%dT%H:%M:%S%.f"))
            .ok()?;
        let time = Local
            .from_local_datetime(&sent)
            .earliest()?
            .timestamp_millis();
        (time > 0).then_some(Self { origin, body, time })
    }

    fn input(self, ctx: &Context, verified: bool) -> Input {
        let protocol = if ctx.source == "QQ" {
            "qq-history"
        } else {
            "wechat-copy"
        };
        let key = evidence_key(protocol, &self.origin, &self.body, self.time);
        let mut input = Input {
            evidence: Evidence {
                channel: ctx.source.clone(),
                key,
                origin: self.origin,
                body: self.body,
                time: self.time,
                ..Evidence::default()
            },
            ..Input::default()
        };
        input
            .extra
            .insert("group".into(), input.evidence.origin.clone());
        input
            .extra
            .insert("confirmedRoute".into(), ctx.route.json().to_string());
        if verified {
            if let Some(roster) = &ctx.roster {
                if let Some(course) = roster.course_for_group(&input.evidence.origin) {
                    input.extra.insert("course".into(), course.to_owned());
                    input.extra.insert("courseMatch".into(), "true".into());
                    if let Some(target) = roster.targets.get(course) {
                        input.extra.insert("course.target".into(), target.clone());
                    }
                }
            }
        }
        input
    }
}

impl Capture {
    fn line(&mut self, ctx: &Context, search: &Search, line: &str) -> Result<(), String> {
        if !self.state.is_empty() {
            return Err("群聊检查结果不完整，请重新补查。".into());
        }
        let Some((source, row)) = line.split_once('_') else {
            self.damaged = true;
            return Ok(());
        };
        if source != ctx.source {
            self.damaged = true;
            return Ok(());
        }
        let fields: Vec<_> = row.splitn(5, '\t').collect();
        match fields.as_slice() {
            ["MSG", room, stamp, body] if line.len() < 60_000 => {
                if let Some(raw) = Raw::decode(room, stamp, body) {
                    // Bound memory if a client repeats a very long scroll indefinitely.
                    // Keep a partial result and deliberately withhold the cursor.
                    let bytes = raw.origin.len() + raw.body.len();
                    if self.bytes + bytes > 32 * 1024 * 1024 || self.received.len() >= 20_000 {
                        self.damaged = true;
                    } else {
                        self.received.push(raw);
                        self.bytes += bytes;
                    }
                } else {
                    self.damaged = true;
                }
            }
            ["GROUP", name, title] => {
                let Some((name, title)) = decode(name).zip(decode(title)) else {
                    self.damaged = true;
                    return Ok(());
                };
                let key = compact(&name);
                if search.matches_title(ctx, &key, &title) {
                    if let Some(previous) = self.confirmed.get(&key) {
                        if compact(previous) != compact(&title) {
                            self.ambiguous.insert(key);
                        }
                    } else {
                        self.confirmed.insert(key, title);
                    }
                } else {
                    self.damaged = true;
                }
            }
            ["AMBIGUOUS", name] => {
                if let Some(key) = decode(name)
                    .map(|s| compact(&s))
                    .filter(|s| search.names.contains_key(s))
                {
                    self.ambiguous.insert(key);
                } else {
                    self.damaged = true;
                }
            }
            ["ROOM_UNCLEAR", name] if source == "WECHAT" && line.len() < 1500 => {
                if let Some(room) = decode(name).filter(|s| valid(s, 200)) {
                    self.unclear.insert(compact(&room));
                } else {
                    self.damaged = true;
                }
            }
            ["COVERAGE", originals, unread, unclear] if source == "WECHAT" => {
                self.wechat = WechatCoverage::parse(originals, unread, unclear);
                if self.wechat.is_none() {
                    self.damaged = true;
                }
            }
            ["DONE", groups, count, partial] => {
                let Ok(groups) = groups.parse::<i32>() else {
                    return Err("群聊检查统计无效。".into());
                };
                if groups < 0 || count.parse::<u32>().is_err() || !matches!(*partial, "0" | "1") {
                    return Err("群聊检查统计无效。".into());
                }
                self.groups = groups;
                self.partial = *partial != "0";
                self.state = "DONE".into();
            }
            ["STATE", code]
                if *code != "DONE"
                    && valid(code, 40)
                    && code.bytes().all(|c| c.is_ascii_uppercase() || c == b'_') =>
            {
                self.state = (*code).to_owned();
                self.partial = true;
            }
            _ => self.damaged = true,
        }
        Ok(())
    }

    fn finish(
        mut self,
        ctx: Context,
        mut search: Search,
        saved: State,
        inbox: &Inbox,
        stamp: i64,
        cancel: &Cancel,
    ) -> Result<Scan, String> {
        if self.state.is_empty() {
            return Err("群聊检查未返回完整结果，原有进度已保留。".into());
        }
        let done = self.state == "DONE";
        for key in search.names.keys() {
            if self
                .confirmed
                .get(key)
                .or_else(|| search.existing.get(key))
                .is_some_and(|s| self.unclear.contains(&compact(s)))
            {
                self.ambiguous.insert(key.clone());
            }
        }
        self.confirmed.retain(|name, title| {
            !self.ambiguous.contains(name) && !self.unclear.contains(&compact(title))
        });
        if search.checks_course && done {
            search.existing.clear();
        }
        let allowed: BTreeSet<_> = self.confirmed.values().map(|s| compact(s)).collect();
        let partial = self.partial
            || self.damaged
            || !self.unclear.is_empty()
            || self.wechat.is_some_and(WechatCoverage::partial)
            || if ctx.course_scoped() {
                search.checks_course && (self.confirmed.is_empty() || !self.ambiguous.is_empty())
            } else {
                self.confirmed.len() < search.names.len()
            };
        let mut newest = if search.same_plan { saved.newest } else { 0 };
        let mut signals = Vec::new();
        let mut messages = Vec::new();
        let mut seen = BTreeSet::new();
        let cutoff = homework_start(search.today, None);
        // Validate all group evidence first: the final line may retract a room
        // that was provisionally identified before its originals were read.
        for raw in self.received {
            cancel.check()?;
            let room = compact(&raw.origin);
            let matched = allowed.contains(&room);
            if self.unclear.contains(&room)
                || !ctx
                    .full
                    .accepts_chat_route(&ctx.source, &raw.origin, &ctx.route)
                || (ctx.source == "WECHAT" || ctx.course_scoped())
                    && !ctx.route.allows_group(&ctx.source, &raw.origin)
                || !ctx.course_scoped() && !search.names.is_empty() && !matched
            {
                continue;
            }
            let mut input = raw.input(&ctx, matched && done);
            if !seen.insert(hash(&input.evidence.key)) {
                continue;
            }
            let mut checked = probe(inbox, &input, stamp);
            if !checked.included {
                for part in split_chat(&input) {
                    let check = probe(inbox, &part, stamp);
                    if check.included {
                        checked = check;
                        break;
                    }
                }
            }
            if done && matched && ctx.route.require_all_keywords && signals.len() < 256 {
                if let Some(signal) = feedback::chat(&ctx.full, &input, &checked) {
                    signals.push(signal);
                }
            }
            let Some(candidate) = checked.candidate.filter(|_| checked.included) else {
                continue;
            };
            if candidate.kind == "HOMEWORK"
                && (day(input.evidence.time).is_none_or(|d| d < cutoff)
                    || ctx.course_scoped() && !matched
                    || !group_matches_course(&ctx.source, &input.evidence.origin, &ctx.course))
            {
                continue;
            }
            input.kind = candidate.kind;
            newest = newest.max(input.evidence.time);
            messages.push(input);
        }
        let complete = done && !partial;
        let mut pass = search.pass;
        let mut covered = search.covered;
        if search.automatic {
            if let Some(active) = &mut pass {
                if done {
                    active.record(complete, true);
                } else if ctx.course_scoped() && self.state == "GROUP_SCOPE_PENDING" {
                    active.record(false, false);
                }
                if ctx.homework() && active.academic_complete(&search.terms) {
                    covered = Some(active.through);
                }
                if active.finished() == search.terms.len() {
                    pass = None;
                }
            }
        } else if complete {
            if ctx.homework() {
                covered = Some(search.today);
            }
            pass = None;
        }
        let mut missing = BTreeSet::new();
        if (!ctx.course_scoped() || search.checks_course)
            && (done || self.state == "GROUP_SCOPE_PENDING")
        {
            missing.extend(search.names.keys().cloned());
        } else {
            for key in search.names.keys() {
                if saved.ambiguous.contains(key) && !self.confirmed.contains_key(key) {
                    self.ambiguous.insert(key.clone());
                }
                if saved.missing.contains(key) {
                    missing.insert(key.clone());
                }
            }
        }
        missing.retain(|name| !self.confirmed.contains_key(name) && !self.ambiguous.contains(name));
        search.existing.extend(self.confirmed);
        let at_limit = pass.as_ref().is_some_and(Pass::at_limit);
        let delay = if pass.is_none() && complete || at_limit || self.state == "LOGIN_REQUIRED" {
            INTERVAL
        } else {
            FOLLOW_UP
        };
        let progress = State {
            plan: Some(search.plan),
            checked_at: if done {
                stamp
            } else if search.same_plan {
                saved.checked_at
            } else {
                0
            },
            bindings: search.existing,
            ambiguous: self.ambiguous,
            missing,
            newest,
            covered,
            foreground_only: self.state == "FOCUS" || search.foreground_only && pass.is_some(),
            pass,
            next_at: stamp.saturating_add(delay),
            state: self.state,
            checked_groups: if done {
                self.groups
            } else if search.same_plan {
                saved.checked_groups
            } else {
                -1
            },
            partial: if done {
                partial
            } else {
                search.same_plan && saved.partial
            },
            wechat: if done {
                self.wechat
            } else if search.same_plan {
                saved.wechat
            } else {
                None
            },
        };
        Ok(Scan {
            messages,
            signals,
            checked: Checked {
                ctx,
                previous: saved,
                progress,
                groups: self.groups,
            },
        })
    }
}

pub(super) fn run(
    dir: &Path,
    bridge: &Path,
    ctx: Context,
    saved: State,
    mode: HistoryMode,
    inbox: &Inbox,
    cancel: &Cancel,
) -> Result<Scan, String> {
    let mut plan = plan::select(dir, &ctx, &saved, now(), cancel)?;
    if plan.used_model && !ctx.model_enabled() {
        plan = plan::build(&ctx, &[], &[], false, now());
    }
    let search = Search::prepare(&ctx, &saved, plan, Local::now().date_naive(), mode)?;
    let mut capture = Capture::default();
    let mode = if search.automatic {
        Mode::Automatic
    } else {
        Mode::Manual
    };
    let code = bridge::run(bridge, &search.command, "", mode, cancel, |line| {
        capture.line(&ctx, &search, line)
    })?;
    if code != 0 {
        return Err("群聊补收未完成，原有进度已保留。".into());
    }
    capture.finish(ctx, search, saved, inbox, now(), cancel)
}

#[cfg(test)]
mod tests;
