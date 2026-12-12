//! User-facing receipt details. Opening the detail never starts the bridge.
use crate::{
    backfill, links, pending,
    run::{Mode, Run},
    state::{self, Plan},
    verification, Courses, Provider, Receipt, Snapshot, State, Status, Verification,
};
use easyddl_domain::{Inbox, Item};
use std::path::Path;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Condition {
    Waiting,
    Connect,
    Login,
    Checking,
    Unavailable,
    Outside,
    Paused,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Action {
    Review,
    Connect,
    SignIn,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Detail {
    pub provider: Provider,
    pub receipt: Option<Receipt>,
    pub condition: Condition,
    pub pending_link: bool,
    pub unconfirmed_at: i64,
    pub action: Option<Action>,
    pub action_label: String,
    pub description: String,
}

impl Courses {
    pub fn detail(&self, inbox: &Inbox, id: i64, now: i64) -> Option<Detail> {
        build(
            &self.bridge.root,
            inbox,
            id,
            now,
            self.run
                .as_ref()
                .filter(|r| r.cancelled.is_none() && !r.exited),
        )
    }
}

/// Display persisted detail without a live session. Use Courses::detail on
/// the owner thread when a check currently in progress should be shown.
pub fn detail(root: &Path, inbox: &Inbox, id: i64, now: i64) -> Option<Detail> {
    build(root, inbox, id, now, None)
}

fn condition(root: &Path, provider: Provider, notice: bool, checking: bool) -> Condition {
    if checking {
        return Condition::Checking;
    }
    match Snapshot::read(root, provider) {
        None => Condition::Connect,
        Some(s) if s.problem == Some(State::Login) => Condition::Login,
        Some(s) if !s.connected => Condition::Connect,
        Some(_) if !state::remember_login(root) => Condition::Paused,
        Some(s)
            if !notice && (s.problem.is_some() || s.report.as_ref().is_some_and(|r| r.partial)) =>
        {
            Condition::Unavailable
        }
        _ => Condition::Waiting,
    }
}

fn build(root: &Path, inbox: &Inbox, id: i64, now: i64, run: Option<&Run>) -> Option<Detail> {
    let item = inbox
        .item(id)
        .filter(|i| !i.sample && i.kind == "HOMEWORK" && !easyddl_actions::source_closed(i))?;
    let key = links::assignment_key(&item.link);
    let mut notice = None;
    let (provider, condition, checked) = if let Some(key) = &key {
        let provider = Provider::for_assignment(&item.link).filter(|p| p.active())?;
        let outside = state::target(item, provider, state::cutoff(now)).is_none()
            && !easyddl_rules::Rule::from_inbox(inbox).course_homework(provider.name());
        let checking = run.is_some_and(|r| {
            r.plan.provider == provider
                && match &r.mode {
                    Mode::Standard => true,
                    Mode::Return { request, .. } => links::assignment_match(&request.key, key) > 0,
                    Mode::Notice { .. } => false,
                }
        });
        let condition = if outside {
            Condition::Outside
        } else {
            condition(root, provider, false, checking)
        };
        (provider, condition, verification(root, &item.link, now))
    } else {
        if item.updated < state::cutoff(now) {
            return None;
        }
        let groups = easyddl_channels::verified_course_groups(root, inbox, now);
        let target = backfill::review_targets(inbox, &groups, now)
            .remove(&id)
            .filter(|t| t.provider.active() && links::exact_class(&t.course))?;
        let provider = target.provider;
        let plan = Plan::read(root, inbox, provider, now);
        if !plan.homework
            && !plan
                .reviewed
                .iter()
                .any(|t| links::matches_class(t, &target.course))
        {
            return None;
        }
        let checking = run
            .is_some_and(|r| matches!(&r.mode,Mode::Notice{target:current,..} if current==&target));
        let patterns = easyddl_ingest::patterns::fingerprint(inbox);
        let notice_key = backfill::notice_key(item, &target, &plan.scope, &patterns);
        notice = pending::notice_check(root, &notice_key, now)
            .map(|(s, at)| s.description(provider, at));
        (
            provider,
            condition(root, provider, true, checking),
            Verification::default(),
        )
    };
    let pending_link = key.is_none();
    let action = match condition {
        Condition::Waiting | Condition::Unavailable => Some(Action::Review),
        Condition::Connect => Some(Action::Connect),
        Condition::Login | Condition::Paused => Some(Action::SignIn),
        Condition::Outside | Condition::Checking => None,
    };
    let action_label = match action {
        Some(Action::Connect) => format!("连接{}", provider.label()),
        Some(Action::SignIn) => format!("登录{}", provider.label()),
        Some(Action::Review) if pending_link => "核对正式作业".to_owned(),
        Some(Action::Review) => "重新核对".to_owned(),
        None => String::new(),
    };
    let mut result = Detail {
        provider,
        receipt: checked.receipt,
        condition,
        pending_link,
        unconfirmed_at: checked.unconfirmed_at,
        action,
        action_label,
        description: String::new(),
    };
    result.description = result.describe(item, notice);
    Some(result)
}

impl Detail {
    fn describe(&self, item: &Item, notice: Option<String>) -> String {
        let differs = item.submitted && self.receipt.is_some_and(|r| r.status != Status::Submitted);
        let first = match self.receipt {
            _ if differs => "曾由课程平台确认已提交".to_owned(),
            _ if item.submitted => "已由课程平台确认".to_owned(),
            Some(r) if r.status == Status::Submitted => "平台曾显示已提交，事项待写回".to_owned(),
            Some(r) => format!("上次核对时平台显示{}", r.status.label()),
            None => "暂未核对到已提交记录".to_owned(),
        };
        let done = if item.done && !item.submitted {
            " · 本机已处理"
        } else {
            ""
        };
        let mut lines = vec![format!("提交状态 · {first}{done}")];
        let label = self.provider.label();
        if !self.pending_link {
            if let Some(receipt) = self.receipt {
                let text = if differs {
                    format!("上次显示{}", receipt.status.label())
                } else {
                    "核对".into()
                };
                lines.push(format!(
                    "{label}{text} · {}",
                    state::date(receipt.checked_at)
                ));
            }
            if self.unconfirmed_at > 0 {
                lines.push("已核对正式作业列表，平台未提供明确的提交回执。".into());
                lines.push(format!("核对时间 · {}", state::date(self.unconfirmed_at)));
            }
            if item.submitted && !differs && self.condition != Condition::Checking {
                return lines.join("\n");
            }
        }
        let note = match self.condition {
            Condition::Checking if self.pending_link => format!("正在核对{label}的对应班级。"),
            Condition::Checking => format!("正在核对{label}。"),
            Condition::Login => format!("{label}需要重新登录。"),
            Condition::Connect => format!("等待连接{label}。"),
            Condition::Paused => "记住登录已关闭，自动核对已暂停。".into(),
            Condition::Unavailable => format!("上次未能完整读取{label}。"),
            Condition::Outside => "这份作业当前不在自动核对范围。".into(),
            Condition::Waiting if self.pending_link => {
                notice.unwrap_or_else(|| "已定位课程班级，正式作业入口待关联。".into())
            }
            Condition::Waiting if self.receipt.is_none() && self.unconfirmed_at == 0 => {
                "这份作业的状态仍待核对。".into()
            }
            Condition::Waiting => String::new(),
        };
        if !note.is_empty() {
            lines.push(note);
        }
        lines.join("\n")
    }
}
