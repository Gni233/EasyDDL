//! Explicit checks. A sweep may reuse an already-authorized source read;
//! it never opens a login window, requests permissions or drives chat clients.
use super::{
    capture::notice_key,
    requests::{Report, Slot, State},
    Event, Progress, Response, Sources, STALE,
};
use easyddl_channels::{notification_scope, SourceStatus};
use easyddl_courses::{self as courses, Provider};
use easyddl_domain::Inbox;
use easyddl_rules::{website_key, Rule};
use std::collections::BTreeMap;

const UCAS: Provider = Provider::Ucas;
const NO_SOURCE: &str = "还没有可检查的来源，可从「汇入」添加。";

enum Work {
    Course,
    Replay(String),
    Web(Box<easyddl_feeds::Job>),
    Unavailable,
}

impl Sources {
    pub(super) fn start_course(
        &mut self,
        inbox: &Inbox,
        background: bool,
        now: i64,
    ) -> Result<Response, String> {
        self.active()?;
        if self.courses.running() || self.requests.has(&Slot::Course(UCAS)) {
            return Err("课程检查正在进行，请稍候。".into());
        }
        self.courses.open(inbox, UCAS, background, now)?;
        self.progress = Progress::default();
        let id = self.requests.begin("UCAS", [Slot::Course(UCAS)]);
        Ok(Response::started(
            id,
            if background {
                "正在检查国科大在线课程…"
            } else {
                "请在课程窗口登录国科大在线。"
            },
        ))
    }

    pub(super) fn review(
        &mut self,
        inbox: &Inbox,
        id: i64,
        key: &str,
        now: i64,
    ) -> Result<Response, String> {
        self.active()?;
        if self.courses.running() || self.requests.has(&Slot::Course(UCAS)) {
            return Err("课程检查正在进行，请稍候。".into());
        }
        if !courses::deadline_gaps(inbox, UCAS, now)
            .into_iter()
            .any(|gap| gap.id == id && gap.key == key)
        {
            return Err("这条作业的截止时间或来源已变化，请重新查看。".into());
        }
        let detail = self.courses.detail(inbox, id, now).ok_or(STALE)?;
        let interactive = match detail.action.ok_or(STALE)? {
            courses::Action::Connect | courses::Action::SignIn => true,
            courses::Action::Review => false,
        };
        self.courses.review(inbox, id, interactive, now)?;
        self.progress = Progress::default();
        let id = self.requests.begin("UCAS", [Slot::Course(UCAS)]);
        Ok(Response::started(id, "正在核对作业截止时间…"))
    }

    pub(super) fn check_web(
        &mut self,
        inbox: &Inbox,
        key: &str,
        now: i64,
    ) -> Result<Response, String> {
        self.active()?;
        let job = self
            .web
            .manual(inbox, now)?
            .into_iter()
            .find(|j| website_key(&j.address) == key)
            .ok_or("该来源未接入或已暂停，请核对汇入范围。")?;
        let slot = Slot::Web(key.to_owned());
        if self.requests.has(&slot) {
            return Err("这个网页源正在检查，请稍候。".into());
        }
        self.web.queue(inbox, job)?;
        let id = self.requests.begin(key, [slot]);
        Ok(Response::started(id, "正在检查来源…"))
    }

    pub(super) fn notice(&self, inbox: &Inbox, key: &str) -> Result<SourceStatus, String> {
        self.channels()?
            .notifications(inbox)
            .sources
            .into_iter()
            .find(|s| notice_key(&s.target) == key)
            .ok_or_else(|| STALE.into())
    }

    pub(super) fn replay(
        &mut self,
        inbox: &Inbox,
        key: &str,
        authorize: bool,
    ) -> Result<Response, String> {
        let source = self.notice(inbox, key)?;
        let slot = Slot::Replay(key.to_owned());
        if self.requests.has(&slot) {
            return Err("正在补查这个来源，请稍候。".into());
        }
        if !self.channels()?.listening() {
            if !authorize {
                return Ok(self.ask_notification(inbox, key, &source.label));
            }
            if !self.channels()?.notifications(inbox).running {
                // Named recovery reads only the requested snapshot.
                self.channels_mut()?
                    .start_notifications(inbox, true, false)?;
            }
        }
        self.channels_mut()?.replay(inbox, &source.target)?;
        let id = self.requests.begin(key, [slot]);
        Ok(Response::started(
            id,
            format!("正在补查{}的系统留存通知…", source.label),
        ))
    }

    pub(super) fn check_all(&mut self, inbox: &Inbox, now: i64) -> Result<Response, String> {
        self.active()?;
        if self.requests.all() {
            return Err("正在检查已接入的来源，请稍候。".into());
        }
        let rule = Rule::try_from_inbox(inbox)?;
        let mut plan = BTreeMap::new();
        let coverage = courses::coverage(&self.root, inbox, UCAS, now);
        if coverage.configured
            && (coverage.last_attempt > 0
                || coverage.connected
                || coverage.can_resume
                || rule.course_providers.contains("UCAS")
                || rule.course_catalog_only("UCAS"))
        {
            plan.insert(Slot::Course(UCAS), Work::Course);
        }
        let notices = self.channels()?.notifications(inbox);
        let defaults = Rule::default();
        for source in notices.sources {
            // A new profile can carry the default chat filters even when the
            // user has only set up one unrelated website or calendar.
            if !notices.enabled
                && !notices.allowed
                && matches!(source.target.as_str(), "QQ" | "WECHAT")
                && notification_scope(&rule, &source.target)
                    == notification_scope(&defaults, &source.target)
            {
                continue;
            }
            let slot = Slot::Replay(notice_key(&source.target));
            plan.insert(slot, Work::Replay(source.target));
        }
        match self.web.manual(inbox, now) {
            Ok(jobs) => {
                for job in jobs {
                    plan.insert(
                        Slot::Web(website_key(&job.address)),
                        Work::Web(Box::new(job)),
                    );
                }
            }
            Err(_) => {
                for address in rule.active_web_feeds(&easyddl_feeds::list(inbox)) {
                    plan.insert(Slot::Web(website_key(&address)), Work::Unavailable);
                }
            }
        }
        if plan.is_empty() {
            return Err(NO_SOURCE.into());
        }
        let id = self.requests.begin("ALL", plan.keys().cloned());
        for (slot, work) in plan {
            let result = match work {
                Work::Course if self.courses.assignment_open(UCAS) => Err(State::Busy),
                Work::Course if self.courses.running() => {
                    if self.courses.background()
                        && self.courses.standard()
                        && self.courses.active_provider() == Some(UCAS)
                    {
                        Ok(())
                    } else {
                        Err(State::Busy)
                    }
                }
                Work::Course if !coverage.can_resume => Err(State::Connect),
                Work::Course if coverage.recently_complete => Err(State::Recent),
                Work::Course
                    if (coverage.partial || coverage.problem.is_some())
                        && coverage.next_check > now =>
                {
                    Err(State::Retry)
                }
                Work::Course => self
                    .courses
                    .open(inbox, UCAS, true, now)
                    .map(|()| {
                        self.progress = Progress::default();
                    })
                    .map_err(|_| State::Retry),
                Work::Replay(_) if !notices.running || !notices.allowed => Err(State::Connect),
                Work::Replay(target) => self
                    .channels_mut()?
                    .replay(inbox, &target)
                    .map_err(|_| State::Retry),
                Work::Web(job) => self.web.queue(inbox, *job).map_err(|_| State::Changed),
                Work::Unavailable => Err(State::Retry),
            };
            if let Err(state) = result {
                self.requests
                    .reject(id, &slot, Report::new(state, ""), &mut self.queued);
            }
        }
        self.queued.push(Event::Refresh);
        Ok(Response::started(id, "正在检查已接入的来源…"))
    }
}
