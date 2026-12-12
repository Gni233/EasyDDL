//! Rule-specific history coverage, including the older Java cursor format.
mod plan;
mod scan;
mod state;

use crate::{
    bridge::{self, Mode, Task},
    common::*,
    feedback::Signal,
    Batch, Completion, Event, Origin, Receipt,
};
use chrono::{Local, NaiveDate};
use easyddl_course_links::{compact, group_key, Roster};
use easyddl_domain::{Inbox, Input};
use easyddl_ingest::patterns;
use easyddl_rules::Rule;
use easyddl_store::atomic_write;
use plan::scope_of;
use state::{coverage_path, State};
use std::{
    collections::{BTreeMap, BTreeSet},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    time::Duration,
};

pub use plan::homework_start;
pub(crate) use scan::group_matches_course;
pub use scan::{evidence_key, legacy_evidence_key};

const COURSE_FILE: &str = "qq-homework-course.txt";
const CHANGED: &str = "群聊范围已变化，请重新补收这条规则。";

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum HistoryMode {
    /// A full first search and subsequent searches with a two-day overlap.
    #[default]
    Append,
    /// Disregard any previous homework checkpoint for this pass.
    Full,
    /// A single quiet keyword search. Call only with explicit user opt-in.
    Automatic,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct HistoryStatus {
    pub source: String,
    pub index: usize,
    pub range: String,
    pub token: String,
    pub prompt: String,
    pub full_prompt: String,
    pub detail: String,
    pub state: String,
    pub running: bool,
    pub due: bool,
    pub needs_client: bool,
    pub partial: bool,
    pub checked_at: i64,
    pub checked_groups: i32,
    pub newest: i64,
    pub covered_through: String,
    pub since: String,
    pub groups: Vec<String>,
    pub confirmed: BTreeMap<String, String>,
    pub missing: Vec<String>,
    pub ambiguous: Vec<String>,
    pub next_check_at: i64,
    pub originals: u32,
    pub unread: u32,
    pub unclear_rooms: u32,
    pub learned_more: bool,
}

impl HistoryStatus {
    /// Consent text for the explicitly approved Agent route. Search terms may
    /// change after a provider call, which can invalidate an append checkpoint.
    pub fn agent_prompt(&self, full: bool) -> String {
        let mut text = if full {
            self.full_prompt.clone()
        } else {
            self.prompt.clone()
        };
        if !full && self.since != "all" && !self.covered_through.is_empty() {
            text.push_str(
                "\n沿用原检索词时会衔接上次进度，检索词变化时会重新核对近 4 个月的作业。",
            );
        }
        text.push_str("\n如需生成检索词，会将事项类型、筛选词和手动指定的课程发给已配置的模型。生成检索词时不会发送聊天原文。");
        text
    }
}

pub(crate) fn qq_course(dir: &Path) -> String {
    read_small(&dir.join(COURSE_FILE), 512)
        .map(|s| s.trim().to_owned())
        .filter(|s| valid(s, 60))
        .unwrap_or_default()
}

pub(crate) fn set_qq_course(dir: &Path, value: &str) -> Result<(), String> {
    let value = value.trim();
    if !value.is_empty() && !valid(value, 60) {
        return Err("请使用 60 字以内的课程或群名。".into());
    }
    atomic_write(&dir.join(COURSE_FILE), value.as_bytes())
}

fn problem(code: &str) -> &'static str {
    match code {
        "NOT_OPEN" => "打开对应的电脑版客户端后继续",
        "LOGIN_REQUIRED" => "在对应的电脑版客户端登录后继续",
        "BUSY" => "等待电脑空闲",
        "OCR_UNAVAILABLE" => "本机缺少中文文字识别组件",
        "CLIPBOARD_UNAVAILABLE" => "暂时无法保护剪贴板内容 · 可重试",
        "FOCUS" => "客户端需要切到前台",
        "INTERRUPTED" => "补查已中断 · 进度可继续",
        "GROUPS_UNAVAILABLE" => "等待 QQ 主窗口提供群聊名册",
        "COURSE_NOT_FOUND" => "QQ 群名册尚未匹配课程",
        "GROUP_SCOPE_PENDING" => "指定群聊等待核对",
        "SEARCH_UNAVAILABLE" => "客户端搜索暂不可用 · 可重试",
        _ => "群聊补查失败 · 可重试",
    }
}

#[derive(Clone)]
struct Context {
    /// Separate revocable consent for this scan only. A configured endpoint
    /// or a cached model plan is never sufficient authorization.
    model: Arc<AtomicBool>,
    source: String,
    index: usize,
    full: Rule,
    route: Rule,
    exact: bool,
    course: String,
    roster: Option<Roster>,
    scope: String,
    path: PathBuf,
    learned: BTreeSet<String>,
}

impl Context {
    fn all(dir: &Path, inbox: &Inbox, source: &str, stamp: i64) -> Vec<Self> {
        if !CHATS.contains(&source) {
            return vec![];
        }
        let Ok(full) = Rule::try_from_inbox(inbox) else {
            return vec![];
        };
        let base = full.for_source(source);
        let routes = full.chat_routes(source);
        let course = if source == "QQ" {
            qq_course(dir)
        } else {
            String::new()
        };
        let roster = routes
            .iter()
            .any(|r| r.current_qq_courses || !r.groups(source).is_empty())
            .then(|| Roster::read(dir, stamp))
            .flatten();
        let learned = patterns::recognition_shapes(inbox);
        routes
            .into_iter()
            .enumerate()
            .map(|(index, route)| {
                let course = if route.kinds.contains("HOMEWORK")
                    && !route.current_qq_courses
                    && route.groups(source).is_empty()
                {
                    course.clone()
                } else {
                    String::new()
                };
                let learned = if route.kinds.contains("HOMEWORK") {
                    learned.clone()
                } else {
                    BTreeSet::new()
                };
                Self {
                    model: Arc::default(),
                    source: source.to_owned(),
                    index,
                    full: full.clone(),
                    exact: route != base,
                    course: course.clone(),
                    scope: scope_of(&route, &course, roster.as_ref()),
                    path: coverage_path(dir, source, &route, &base),
                    route,
                    roster: roster.clone(),
                    learned,
                }
            })
            .collect()
    }

    fn model_enabled(&self) -> bool {
        self.model.load(Ordering::Acquire)
    }
    fn homework(&self) -> bool {
        self.route.kinds.contains("HOMEWORK")
    }
    fn course_scoped(&self) -> bool {
        self.source == "QQ" && self.route.current_qq_courses
    }

    fn requests(&self) -> Vec<String> {
        let groups = self.route.groups(&self.source);
        if !self.course_scoped() {
            return groups.to_vec();
        }
        let Some(roster) = self.roster.as_ref() else {
            return vec![];
        };
        if groups.is_empty() {
            return roster.names.clone();
        }
        let mut names = Vec::new();
        for name in groups.iter().filter_map(|g| roster.course_for_group(g)) {
            unique(&mut names, name.to_owned());
        }
        names
    }

    fn range(&self) -> String {
        let groups = self.route.groups(&self.source);
        let source = if groups.is_empty() {
            "默认范围".to_owned()
        } else {
            format!("群聊「{}」", groups.join("」「"))
        };
        let scope = if self.route.kinds.is_empty() {
            "当前未选事项类型".to_owned()
        } else {
            self.route.filter_scope().summary()
        };
        let mut range = format!("{source} · {scope}");
        if self.course_scoped() {
            range.push_str(" · 作业按本学期课程群匹配");
        }
        if !self.course.is_empty() {
            range.push_str(&format!(" · QQ 作业课程「{}」", self.course));
        }
        range
    }

    fn still_current(&self, dir: &Path, inbox: &Inbox) -> bool {
        let Ok(full) = Rule::try_from_inbox(inbox) else {
            return false;
        };
        if self.full.chat_routes(&self.source) != full.chat_routes(&self.source)
            || self.full.chat_additions != full.chat_additions
        {
            return false;
        }
        if self.homework() && self.learned != patterns::recognition_shapes(inbox) {
            return false;
        }
        if self.source == "QQ"
            && self.homework()
            && !self.course_scoped()
            && self.route.groups("QQ").is_empty()
            && qq_course(dir) != self.course
        {
            return false;
        }
        if self.course_scoped() || !self.route.groups(&self.source).is_empty() {
            let roster = Roster::read(dir, now());
            if roster.as_ref().map(|r| (r.scope(), &r.targets))
                != self.roster.as_ref().map(|r| (r.scope(), &r.targets))
            {
                return false;
            }
        }
        true
    }

    fn status(
        &self,
        state: &State,
        stamp: i64,
        today: NaiveDate,
        running: bool,
        failed: bool,
    ) -> HistoryStatus {
        let current = state.current(self);
        let fresh = State::default();
        let saved = if current { state } else { &fresh };
        let learned_more = saved.learned_more(self);
        let eligible = saved.plan.as_ref().is_some_and(|p| p.current_for(self)) && !learned_more;
        let covered = saved.covered.filter(|&d| eligible && d <= today);
        let range = self.range();
        let initial = homework_start(today, None);
        let make_prompt = |start: NaiveDate| {
            let dates = if self.homework() {
                let mode = if start == initial {
                    "完整补查"
                } else {
                    "增量补查"
                };
                format!("\n{mode} · 作业日期范围 · {start} 至 {today}")
            } else {
                String::new()
            };
            format!(
                "{range}{dates}\nEasyDDL 将在{}客户端搜索聊天记录，操作会显示在屏幕上。",
                chat_label(&self.source)
            )
        };
        let needs_client =
            matches!(saved.state.as_str(), "NOT_OPEN" | "LOGIN_REQUIRED") && !running;
        let headline = if running {
            "正在补查群聊"
        } else if needs_client {
            problem(&saved.state)
        } else if learned_more {
            "已学到新作业样式 · 可补查历史消息"
        } else if failed {
            problem("ERROR")
        } else if !saved.state.is_empty() && saved.state != "DONE" {
            problem(&saved.state)
        } else {
            "聊天历史 · 按需补收"
        };
        let mut lines = vec![headline.to_owned()];
        if saved.checked_at > 0 {
            let mut detail = format!("上次检查 {}", date(saved.checked_at));
            if saved.checked_groups >= 0 {
                detail.push_str(&format!(" · {} 个群", saved.checked_groups));
            }
            if saved.partial {
                detail.push_str(" · 部分历史待核对");
            }
            lines.push(detail);
        } else if !running {
            lines.push("当前范围尚无补查记录".into());
        }
        if let Some(wechat) = saved.wechat {
            lines.push(wechat.summary());
        }
        if let Some(pass) = saved.pass.as_ref().filter(|_| !learned_more) {
            lines.push(format!(
                "本轮已核对 {}/{} 个关键词",
                pass.finished(),
                pass.depths.len()
            ));
        }
        if let Some(through) = covered {
            lines.push(format!("最近完整补查 {through} · 作业近 4 个月"));
        }
        let mut confirmed = BTreeMap::new();
        let mut missing = Vec::new();
        let mut ambiguous = Vec::new();
        if self.course_scoped() {
            lines.push(self.roster.as_ref().map_or_else(
                || "等待国科大在线课程目录".to_owned(),
                |r| format!("{} · 自动匹配课程群", r.term),
            ));
        }
        for requested in self.requests() {
            let key = compact(&requested);
            let title = saved.bindings.get(&key);
            if saved.ambiguous.contains(&key) {
                lines.push(format!("{requested} · 有同名或多个匹配"));
                ambiguous.push(requested);
            } else if saved.missing.contains(&key) {
                lines.push(format!("{} · 等待重新核对", title.unwrap_or(&requested)));
                missing.push(requested);
            } else if let Some(name) = title {
                lines.push(format!("{name} · 曾从客户端确认"));
                confirmed.insert(key, name.to_owned());
            } else if !self.course_scoped() {
                lines.push(format!("{requested} · 等待客户端确认"));
            }
        }
        if saved.newest > 0 {
            lines.push(format!("最近收录的消息时间 · {}", date(saved.newest)));
        }
        let local = plan::build(self, &[], &[], false, stamp);
        let since = homework_start(
            today,
            covered.filter(|_| saved.plan.as_ref().is_some_and(|p| p.base == local.base)),
        );
        // Bind the confirmation to the exact plan and client titles that will
        // be used. The roster verification timestamp alone is irrelevant.
        let roster = self
            .roster
            .as_ref()
            .filter(|_| self.course_scoped() || !self.route.groups(&self.source).is_empty())
            .map(|r| (r.scope(), &r.targets));
        let token = hash(&format!(
            "{}\n{}\n{}\n{:?}\n{:?}\n{state:?}\n{roster:?}\n{since}\n{today}",
            self.source, self.scope, self.exact, self.learned, self.full.chat_additions
        ));
        HistoryStatus {
            source: self.source.clone(),
            index: self.index,
            token,
            prompt: make_prompt(since),
            full_prompt: make_prompt(initial),
            range,
            detail: lines.join("\n"),
            state: if running {
                "CHECKING".into()
            } else if failed {
                "ERROR".into()
            } else {
                saved.state.clone()
            },
            running,
            due: state.due(self, stamp),
            needs_client,
            partial: saved.partial,
            checked_at: saved.checked_at,
            checked_groups: saved.checked_groups,
            newest: saved.newest,
            covered_through: covered.map(|d| d.to_string()).unwrap_or_default(),
            since: if self.homework() {
                since.to_string()
            } else {
                "all".into()
            },
            groups: self.route.groups(&self.source).to_vec(),
            confirmed,
            missing,
            ambiguous,
            next_check_at: saved.next_at,
            learned_more,
            originals: saved.wechat.map_or(0, |w| w.originals),
            unread: saved.wechat.map_or(0, |w| w.unread),
            unclear_rooms: saved.wechat.map_or(0, |w| w.unclear),
        }
    }
}

pub fn history(dir: &Path, inbox: &Inbox, source: &str) -> Vec<HistoryStatus> {
    History::default().list(dir, inbox, source)
}

pub fn verified_course_groups(dir: &Path, inbox: &Inbox, stamp: i64) -> BTreeMap<String, String> {
    CHATS
        .into_iter()
        .flat_map(|s| verified_course_groups_for(dir, inbox, s, stamp))
        .collect()
}

pub fn verified_course_groups_for(
    dir: &Path,
    inbox: &Inbox,
    source: &str,
    stamp: i64,
) -> BTreeMap<String, String> {
    verified(dir, inbox, source, stamp, None)
}

pub fn verified_course_groups_with(
    dir: &Path,
    inbox: &Inbox,
    roster: &Roster,
    stamp: i64,
) -> BTreeMap<String, String> {
    CHATS
        .into_iter()
        .flat_map(|s| verified(dir, inbox, s, stamp, Some(roster)))
        .collect()
}

fn verified(
    dir: &Path,
    inbox: &Inbox,
    source: &str,
    stamp: i64,
    observed: Option<&Roster>,
) -> BTreeMap<String, String> {
    let mut result = BTreeMap::new();
    for ctx in Context::all(dir, inbox, source, stamp) {
        if !ctx.homework() || !ctx.course_scoped() && ctx.route.groups(source).is_empty() {
            continue;
        }
        let Some(roster) = observed
            .or(ctx.roster.as_ref())
            .filter(|r| !r.targets.is_empty())
        else {
            continue;
        };
        let saved = State::read(&ctx.path);
        if saved.checked_at <= 0
            || saved.state != "DONE"
            || saved
                .plan
                .as_ref()
                .is_none_or(|p| p.scope != scope_of(&ctx.route, "", Some(roster)))
        {
            continue;
        }
        let named: BTreeSet<_> = ctx
            .route
            .groups(source)
            .iter()
            .map(|s| compact(s))
            .collect();
        for (key, title) in saved.bindings {
            if saved.ambiguous.contains(&key) || saved.missing.contains(&key) {
                continue;
            }
            let Some(course) = roster.course_for_group(&title) else {
                continue;
            };
            if (if ctx.course_scoped() {
                compact(course) != key
            } else {
                !named.contains(&key)
            }) || !ctx.full.accepts_chat_route(source, &title, &ctx.route)
            {
                continue;
            }
            if let Some(target) = roster.targets.get(course) {
                result.insert(group_key(source, &title), target.clone());
            }
        }
    }
    result
}

pub(crate) struct Checked {
    ctx: Context,
    previous: State,
    progress: State,
    groups: i32,
}

impl Checked {
    pub(crate) fn origin(&self) -> Origin {
        Origin::History {
            source: self.ctx.source.clone(),
            index: self.ctx.index,
        }
    }
    pub(crate) fn partial(&self) -> bool {
        self.progress.partial
    }
    pub(crate) fn successful(&self) -> bool {
        self.progress.state == "DONE"
    }
    fn current(&self, dir: &Path, inbox: &Inbox) -> bool {
        self.ctx.still_current(dir, inbox) && self.previous == State::read(&self.ctx.path)
    }
    pub(crate) fn save(self, dir: &Path, inbox: &Inbox, added: usize) -> Result<String, String> {
        if !self.current(dir, inbox) {
            return Err(CHANGED.into());
        }
        if self.progress != self.previous {
            self.progress.save(&self.ctx.path)?;
        }
        let summary = if self.progress.state == "DONE" {
            let partial = if self.progress.partial {
                " · 部分历史未覆盖"
            } else {
                ""
            };
            format!(
                "补收 · 检查 {} 个群 · 收录 {added} 条{partial}",
                self.groups
            )
        } else {
            problem(&self.progress.state).to_owned()
        };
        Ok(format!("{} · {summary}", chat_label(&self.ctx.source)))
    }
}

struct Scan {
    messages: Vec<Input>,
    signals: Vec<Signal>,
    checked: Checked,
}

struct Running {
    task: Task<Scan>,
    ctx: Context,
    stale: bool,
}

pub(crate) enum Choice<'a> {
    Index(&'a str, usize),
    Checked(&'a HistoryStatus),
}

#[derive(Default)]
pub(crate) struct History {
    next_model: bool,
    running: Option<Running>,
    opening: Option<Task<String>>,
    opened: Option<Result<(), String>>,
    failed: BTreeSet<PathBuf>,
}

impl History {
    pub(crate) fn set_model_enabled(&mut self, enabled: bool) {
        self.next_model = enabled;
        if !enabled {
            if let Some(job) = &self.running {
                job.ctx.model.store(false, Ordering::Release);
            }
        }
    }
    pub(crate) fn list(&self, dir: &Path, inbox: &Inbox, source: &str) -> Vec<HistoryStatus> {
        let instant = Local::now();
        let stamp = instant.timestamp_millis();
        Context::all(dir, inbox, source, stamp)
            .iter()
            .map(|ctx| {
                let running = self
                    .running
                    .as_ref()
                    .is_some_and(|job| job.ctx.path == ctx.path && job.ctx.scope == ctx.scope);
                ctx.status(
                    &State::read(&ctx.path),
                    stamp,
                    instant.date_naive(),
                    running,
                    self.failed.contains(&ctx.path),
                )
            })
            .collect()
    }

    pub(crate) fn start(
        &mut self,
        dir: &Path,
        bridge: &Path,
        inbox: &Inbox,
        choice: Choice<'_>,
        mode: HistoryMode,
    ) -> Result<(), String> {
        let use_model = std::mem::take(&mut self.next_model);
        if self.running.is_some() {
            return Err("已有群聊正在补查，请稍后重试。".into());
        }
        if self.opening.is_some() {
            return Err("正在打开客户端，请稍候。".into());
        }
        let instant = Local::now();
        let stamp = instant.timestamp_millis();
        let (source, index, token) = match choice {
            Choice::Index(source, index) => (source, index, None),
            Choice::Checked(item) => (item.source.as_str(), item.index, Some(&item.token)),
        };
        let ctx = Context::all(dir, inbox, source, stamp)
            .into_iter()
            .nth(index)
            .ok_or(CHANGED)?;
        ctx.model.store(use_model, Ordering::Release);
        if ctx.route.kinds.is_empty() {
            return Err("请先设置要接收的事项类别。".into());
        }
        if ctx.course_scoped() && ctx.requests().is_empty() {
            return Err(if ctx.roster.is_none() {
                "还没读到本学期课程。请先登录国科大在线，待课程同步后再补收 QQ。"
            } else {
                "本学期课程目录暂未匹配指定课程群。请先核对群名。"
            }
            .into());
        }
        let saved = State::read(&ctx.path);
        if let Some(token) = token {
            // Compare exactly the snapshot handed to the worker. A second
            // roster or state read after validation can change the proposal.
            let current = ctx.status(&saved, stamp, instant.date_naive(), false, false);
            if &current.token != token {
                return Err("群聊范围已更新，请重新核对补查范围。".into());
            }
        }
        if mode == HistoryMode::Automatic && !saved.due(&ctx, stamp) {
            return Err("本轮群聊补查尚未到下一次检查时间。".into());
        }
        let (directory, component, context) = (dir.to_owned(), bridge.to_owned(), ctx.clone());
        // Parsing and rule checks use the settings snapshot, never a copy of item bodies.
        let settings = Inbox {
            fields: inbox.fields.clone(),
            ..Inbox::default()
        };
        let task = Task::spawn("history", move |cancel| {
            scan::run(
                &directory, &component, context, saved, mode, &settings, &cancel,
            )
        })?;
        self.failed.remove(&ctx.path);
        self.running = Some(Running {
            task,
            ctx,
            stale: false,
        });
        Ok(())
    }

    pub(crate) fn is_running(&self) -> bool {
        self.running.is_some()
    }
    pub(crate) fn opening(&self) -> bool {
        self.opening.is_some()
    }
    pub(crate) fn take_opened(&mut self) -> Option<Result<(), String>> {
        self.opened.take()
    }

    pub(crate) fn cancel(&self) {
        if let Some(job) = &self.running {
            job.task.cancel();
        }
    }

    pub(crate) fn refresh(&mut self, dir: &Path, inbox: &Inbox) {
        if let Some(job) = &mut self.running {
            if !job.ctx.still_current(dir, inbox) {
                job.stale = true;
                job.task.cancel();
            }
        }
    }

    pub(crate) fn open(&mut self, bridge: &Path, source: &str) -> Result<(), String> {
        if !CHATS.contains(&source) {
            return Err("请选择 QQ 或微信。".into());
        }
        if self.running.is_some() {
            return Err("正在补查群聊，请等待完成或先取消补查。".into());
        }
        if self.opening.is_some() {
            return Err("正在打开客户端，请稍候。".into());
        }
        let component = bridge.to_owned();
        let label = chat_label(source);
        let args = vec!["chat-open".to_owned(), source.to_owned()];
        self.opened = None;
        self.opening = Some(Task::spawn("chat-open", move |cancel| {
            match bridge::run(&component,&args,"",Mode::Open,&cancel,|_|Ok(()))? {
                0=>Ok(format!("已请求打开{label}。")),
                3=>Err(format!("Windows 开始菜单中找不到可用的{label}入口。请先打开电脑版客户端，再回到 EasyDDL 补收。")),
                _=>Err(format!("暂时无法打开{label}。可以从 Windows 开始菜单启动客户端。")),
            }
        })?);
        Ok(())
    }

    pub(crate) fn poll(
        &mut self,
        dir: &Path,
        inbox: &Inbox,
        events: &mut Vec<Event>,
        completed: &mut Vec<Completion>,
    ) {
        if let Some(result) = self.opening.as_ref().and_then(Task::poll) {
            self.opening = None;
            self.opened = Some(result.clone().map(|_| ()));
            events.push(result.map_or_else(Event::Error, Event::Status));
        }
        let Some(job) = &self.running else {
            return;
        };
        let Some(result) = job.task.poll() else {
            return;
        };
        let ready = if job.stale {
            Event::Status(CHANGED.into())
        } else if job.task.cancelled() {
            Event::Status("已取消补收，原有进度已保留。".into())
        } else {
            match result {
                Ok(scan) if scan.checked.current(dir, inbox) => Event::Batch(Batch {
                    source: job.ctx.source.clone(),
                    messages: scan.messages,
                    signals: scan.signals,
                    receipt: Receipt::History(Box::new(scan.checked)),
                }),
                Ok(_) => Event::Status(CHANGED.into()),
                Err(message) => {
                    self.failed.insert(job.ctx.path.clone());
                    Event::Error(message)
                }
            }
        };
        if let Event::Error(message) | Event::Status(message) = &ready {
            completed.push(Completion {
                origin: Origin::History {
                    source: job.ctx.source.clone(),
                    index: job.ctx.index,
                },
                cancelled: job.task.cancelled() || !matches!(&ready, Event::Error(_)),
                text: message.clone(),
            });
        }
        self.running = None;
        events.push(ready);
    }
}

impl Drop for History {
    fn drop(&mut self) {
        if let Some(job) = &self.running {
            job.task.stop_and_wait(Duration::from_millis(5300));
        }
    }
}

#[cfg(test)]
mod tests;
