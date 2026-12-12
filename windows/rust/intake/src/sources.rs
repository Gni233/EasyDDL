//! Admission settings and source controls. A preview owns its exact plan and
//! its evidence, so a second operation cannot change the meaning of a button.
use crate::{
    syntax::*, target, ActionKind, Context, Conversation, Draft, Effect, Inbox, Op, Reply,
    ReplyKind, Response, Waiting, INTAKE_EXAMPLE,
};
use easyddl_rules::{self as rules, InstructionMemory, InstructionPlan, ItemRules, Rule};
use std::sync::Arc;

mod apps;
mod health;
mod prior;
mod probe;

pub use apps::application_request;
pub(crate) use probe::probe_request;

const REJECTED: &str = "已取消，这次没有更改设置。";
const NOTHING: &str = "当前已使用这些设置。";
const NO_UNDO: &str = "没有可撤销的规则更改。";

#[derive(Clone)]
pub(crate) enum Operation {
    Review(Arc<Prepared>, bool),
    Apply(Arc<Prepared>),
    Undo(String),
    UndoPreview(String),
    RemoveChoice,
    Remove(Box<rules::ActionRemoval>),
    Manage,
    Inspect(probe::Sample),
}

fn source(operation: Operation) -> Op {
    Op::Source(Arc::new(operation))
}

#[derive(Clone)]
pub(crate) struct Prepared {
    plan: InstructionPlan,
    raw: String,
    learned: Option<apps::Learning>,
}

fn semester(raw: &str) -> bool {
    let text = rules::compact(raw);
    (text.contains("本学期") || text.contains("这学期"))
        && text.contains("作业")
        && (text.contains("微信") || text.contains("qq"))
}

fn settings(inbox: &Inbox) -> Inbox {
    Inbox {
        fields: inbox.fields.clone(),
        ..Inbox::default()
    }
}

fn review(
    conversation: &Conversation,
    inbox: &Inbox,
    raw: &str,
    plan: InstructionPlan,
    now: i64,
) -> Response {
    Prepared {
        plan,
        raw: raw.to_owned(),
        learned: None,
    }
    .review(conversation, inbox, now)
}

impl Prepared {
    fn review(self, conversation: &Conversation, inbox: &Inbox, now: i64) -> Response {
        if self.plan.preview == NOTHING {
            let mut draft = Draft::answer(NOTHING);
            if semester(&self.raw) {
                draft =
                    conversation.after_rules(inbox, draft, &self.plan.changed_sources, true, now);
            }
            return Ok(draft
                .host("查看来源", Effect::Sources)
                .with(
                    "查看汇入规则",
                    ActionKind::Inspect,
                    source(Operation::Manage),
                )
                .page(0));
        }
        Arc::new(self).show(inbox, now, false)
    }

    fn show(self: Arc<Self>, inbox: &Inbox, now: i64, samples: bool) -> Response {
        let plan = &self.plan;
        let mut text = plan.preview.clone();
        let changes_chat = ["WECHAT", "QQ"]
            .into_iter()
            .any(|s| plan.changed_sources.contains(s) && !plan.intake.chat_routes(s).is_empty());
        if changes_chat || semester(&self.raw) {
            text.push_str(&format!("\n\n建议首次完整补查近 4 个月的群消息（{}）。确认只保存规则，补查前还会请你核对范围。",health::range(now)));
        }
        if let Some(learning) = &self.learned {
            text.push_str("\n\n近期原文中的截止字段");
            for example in &learning.suggestion.previews {
                text.push_str(&format!("\n{}", one_line(&example.field, 100)));
            }
        }
        if samples {
            text.push_str("\n\n");
            text.push_str(&probe::samples(inbox, plan, now)?);
        }
        let mut draft = Draft::new(ReplyKind::Preview, text).with(
            "确认应用",
            ActionKind::Confirm,
            source(Operation::Apply(self.clone())),
        );
        if !plan.changed_sources.is_empty() && !inbox.items.is_empty() {
            draft = draft.with(
                if samples {
                    "返回预览"
                } else {
                    "核对近期原文"
                },
                ActionKind::Inspect,
                source(Operation::Review(self.clone(), !samples)),
            );
        }
        if !self.raw.is_empty() && !self.raw.starts_with("移除事项规则") {
            draft = draft.host(
                "修改要求",
                Effect::Compose {
                    context: Context::General,
                    text: self.raw.clone(),
                },
            );
        }
        Ok(draft.cancel("取消", REJECTED))
    }

    fn apply(&self, conversation: &Conversation, inbox: &mut Inbox, now: i64) -> Response {
        if let Some(learning) = &self.learned {
            learning.validate(inbox, now)?;
        }
        let summary = rules::apply(inbox, &self.plan)?;
        let changed = summary != NOTHING;
        let mut draft = if changed {
            Draft::applied(summary)
        } else {
            Draft::answer(summary)
        };
        draft = conversation.after_rules(
            inbox,
            draft,
            &self.plan.changed_sources,
            semester(&self.raw),
            now,
        );
        if !self.plan.changed_sources.is_empty() {
            draft = draft.host("查看来源", Effect::Sources);
        }
        if changed {
            if let Some(token) = rules::undo_token(inbox) {
                draft = draft.with(
                    "撤销本次更改",
                    ActionKind::Undo,
                    source(Operation::Undo(token)),
                );
            }
        }
        Ok(draft.page(0))
    }
}

pub(crate) fn rule_preview(
    conversation: &Conversation,
    inbox: &Inbox,
    raw: &str,
    now: i64,
) -> Response {
    let expanded = target::expand_alias(inbox, raw)?;
    let plan = match prior::plan(inbox, &expanded)? {
        Some(plan) => plan,
        None => rules::preview(inbox, &expanded)?,
    };
    review(conversation, inbox, raw, plan, now)
}

fn current(inbox: &Inbox) -> Result<(Rule, ItemRules, InstructionMemory), String> {
    Ok((
        Rule::try_from_inbox(inbox)?,
        ItemRules::try_from_inbox(inbox)?,
        InstructionMemory::try_from_inbox(inbox)?,
    ))
}

fn management(inbox: &Inbox) -> Response {
    let (rule, items, _) = current(inbox)?;
    let mut text = if rules::implicit_inbox_defaults(inbox) {
        "尚未设置汇入范围。".to_string()
    } else {
        format!("汇入范围\n{}", rule.summary())
    };
    for pending in easyddl_feeds::pending(inbox) {
        text.push_str(&format!(
            "\n{}",
            pending.summary(rule.uses_source("IMPORT"))
        ));
    }
    if !rules::pending_addresses(inbox).is_empty() {
        text.push_str("\n有网页等待填写地址。");
    }
    if rules::calendar_pending(inbox) {
        text.push_str("\n有日历等待填写地址。");
    }
    text.push_str(&format!("\n\n事项规则\n{}", items.summary()));
    let mut draft = Draft::answer(text)
        .host(
            "修改汇入范围",
            Effect::Compose {
                context: Context::General,
                text: if rules::implicit_inbox_defaults(inbox) {
                    INTAKE_EXAMPLE.into()
                } else {
                    String::new()
                },
            },
        )
        .host(
            "添加事项规则",
            Effect::Compose {
                context: Context::General,
                text: "事项规则：".into(),
            },
        );
    if !items.rules.is_empty() {
        draft = draft.with(
            "移除一项规则",
            ActionKind::Select,
            source(Operation::RemoveChoice),
        );
    }
    if let Some(token) = rules::undo_token(inbox) {
        draft = draft.with(
            "撤销最近更改",
            ActionKind::Undo,
            source(Operation::UndoPreview(token)),
        );
    }
    if !rules::pending_addresses(inbox).is_empty() {
        draft = draft.host("填写网页地址", Effect::SourceAddress { calendar: false });
    }
    if rules::calendar_pending(inbox) {
        draft = draft.host("填写日历地址", Effect::SourceAddress { calendar: true });
    }
    Ok(draft.host("查看来源", Effect::Sources).page(0))
}

fn remove_choice(inbox: &Inbox) -> Response {
    let items = ItemRules::try_from_inbox(inbox)?;
    let choices = items.removable_actions(&easyddl_channels::known_names(inbox));
    if choices.is_empty() {
        return Err("还没有可移除的事项规则。".into());
    }
    let mut draft = Draft::new(ReplyKind::Choice, "请选择要移除的规则。其他设置将保留。");
    for choice in choices {
        draft = draft.with(
            choice.label.clone(),
            ActionKind::Select,
            source(Operation::Remove(Box::new(choice))),
        );
    }
    Ok(draft.cancel("取消", REJECTED).page(0))
}

fn undo_preview(inbox: &Inbox, token: &str) -> Response {
    if rules::undo_token(inbox).as_deref() != Some(token) {
        return Err(NO_UNDO.into());
    }
    Ok(Draft::new(
        ReplyKind::Preview,
        "撤销最近一次确认的规则或记忆更改？已汇入的事项将保留。",
    )
    .with(
        "确认撤销",
        ActionKind::Confirm,
        source(Operation::Undo(token.to_owned())),
    )
    .cancel("取消", REJECTED))
}

impl Operation {
    pub(crate) fn execute(
        &self,
        conversation: &Conversation,
        inbox: &mut Inbox,
        now: i64,
    ) -> Response {
        match self {
            Self::Review(change, samples) => change.clone().show(inbox, now, *samples),
            Self::Apply(change) => change.apply(conversation, inbox, now),
            Self::Manage => management(inbox),
            Self::RemoveChoice => remove_choice(inbox),
            Self::Remove(choice) => {
                let (rule, items, memory) = current(inbox)?;
                if items.rules.get(choice.position) != Some(&choice.expected) {
                    return Err(crate::STALE.into());
                }
                let text = format!("移除事项规则 · {}", choice.label);
                let plan =
                    rules::preview_changes(inbox, &text, rule, items.remove(choice), memory)?;
                review(conversation, inbox, &text, plan, now)
            }
            Self::UndoPreview(token) => undo_preview(inbox, token),
            Self::Undo(token) => Ok(Draft::applied(rules::undo_confirmed(inbox, token)?).with(
                "查看汇入规则",
                ActionKind::Inspect,
                source(Self::Manage),
            )),
            Self::Inspect(sample) => sample.inspect(inbox, now),
        }
    }
}

impl Conversation {
    pub(crate) fn source_command(
        &self,
        inbox: &Inbox,
        raw: &str,
        now: i64,
    ) -> Result<Option<Draft>, String> {
        let text = normalized(raw);
        let command = trim_end(&text);
        if rx!(r"^(?:请|帮我|我想)?(?:查看|查询|管理|看看|显示|列出|检查)?(?:当前|现在|已有|已设置|我的)?(?:的)?(?:汇入|事项|处理|收录)?规则(?:有哪些|是什么|管理|列表)?$").is_match(command){
            return management(inbox).map(Some);
        }
        if rx!(r"^(?:请|帮我|我想)?(?:撤销|撤回|还原)(?:最近|上一|上|刚才|前一|本)(?:一次|次)?的?(?:汇入|事项)?(?:规则|设置|更改|修改|变更)(?:更改|修改|变更)?$").is_match(command){
            let token=rules::undo_token(inbox).ok_or(NO_UNDO)?;
            return undo_preview(inbox,&token).map(Some);
        }
        if rx!(r"^(?:请|帮我|我想)?(?:移除|删除|取消)(?:一个|一条|一项|某条|某项)?事项规则$")
            .is_match(command)
        {
            return remove_choice(inbox).map(Some);
        }
        if let Some((id, address)) = easyddl_feeds::correction(inbox, raw)? {
            let mut staged = settings(inbox);
            easyddl_feeds::correct(&mut staged, &id, &address)?;
            let (rule, items, memory) = current(inbox)?;
            let sources = rules::PlanSources::from_inbox(&staged)?;
            let plan = rules::preview_with_sources(inbox, raw, rule, items, memory, sources)?;
            return review(self, inbox, raw, plan, now).map(Some);
        }
        if let Some(reply) = apps::learning(self, inbox, raw, now)? {
            return Ok(Some(reply));
        }
        if let Some(reply) = self.history_request(inbox, raw, now)? {
            return Ok(Some(reply));
        }
        if let Some(named) = easyddl_actions::named_coverage(inbox, raw)? {
            return self.named(inbox, &named, now).map(Some);
        }
        if let Some(query) = easyddl_actions::coverage_query(raw) {
            return self.coverage(inbox, &query, now).map(Some);
        }
        apps::request(self, inbox, raw, now)
    }
}
