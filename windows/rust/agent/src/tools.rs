//! The complete allowlist. The runner can only hold an immutable inbox.
//! Mutating code is deliberately in the approval handler, outside this module.

use crate::{
    coverage::{self, Chat},
    records,
    wire::{Mode, Spec},
};
use easyddl_actions::{remembered_item, ItemRef, StatusEdit, StatusTarget};
use easyddl_appearance::Change;
use easyddl_dates::{AgendaReference, DeadlineEdit, DeadlineTarget};
use easyddl_domain::{Inbox, Item};
use easyddl_intake::{ActionType, AgendaItemAction, Context};
use easyddl_lectures::Request;
use easyddl_model::AgentEffort;
use easyddl_reminders::{AgendaReminder, ReminderTarget};
use easyddl_rules::compact;
use regex::Regex;
use serde_json::{json, Value};
use std::{path::Path, sync::LazyLock};

pub(crate) const RULE: &str = "propose_rule_plan";
pub(crate) const CHAT: &str = "propose_chat_check";
pub(crate) const EFFORT: &str = "request_reasoning_effort";
pub(crate) const DEADLINE: &str = "propose_deadline";
pub(crate) const STATUS: &str = "propose_status";
pub(crate) const REMINDER: &str = "propose_reminder";
pub(crate) const LIST: &str = "list_items";
pub(crate) const READ: &str = "read_item";
pub(crate) const COVERAGE: &str = "intake_coverage";

fn property(kind: &str, description: &str) -> Value {
    json!({"type":kind,"description":description})
}

fn spec(
    name: &'static str,
    description: &'static str,
    mode: Mode,
    properties: Value,
    required: &[&str],
) -> Spec {
    let parameters = json!({
        "type":"object","properties":properties,"additionalProperties":false,"required":required
    });
    Spec {
        name,
        description,
        mode,
        parameters,
    }
}

pub(crate) fn specs(may_request_effort: bool, resolved: &[String]) -> Vec<Spec> {
    let id =
        json!({"type":"integer","minimum":1,"description":"来自本轮事项列表或当前关注事项的 id"});
    let mut all = vec![
        spec(LIST,"列出本机事项，按截止日期排序。日期未知的事项排在末尾。",Mode::Read,json!({
            "status":property("string","todo、done 或 all，默认 todo"),
            "from":property("string","起始日期 YYYY-MM-DD，按截止日筛选"),
            "to":property("string","结束日期 YYYY-MM-DD，按截止日筛选"),
            "kind":property("string","作业、报名、资料、日程或枚举名"),
            "keyword":property("string","事项标题中的关键词"),
            "limit":property("integer","最多返回条数，默认 20，上限 50")
        }), &[]),
        spec(READ,"读取一条事项的摘要和来源类型。",Mode::Read,json!({"id":id}), &["id"]),
        spec(COVERAGE,"读取课程和群聊覆盖，查看已观察到且与本学期课名匹配的群聊。没有匹配只表示目前缺少线索。", Mode::Read,json!({
            "source":property("string","国科大在线、微信、QQ 或 all，默认 all"),
            "group":property("string","指定群名，可省略")
        }), &[]),
        spec(RULE,"为用户原话生成持续汇入、标题格式、排序或多次提醒的规则预览。无需先读取已有事项。",Mode::Propose,json!({}), &[]),
        spec(CHAT,"用户明确要求补收或指明群聊来源和具体日期来找漏收通知时，提出需要用户确认的历史补查。",Mode::Propose,json!({
            "source":property("string","QQ 或微信，必须由用户指定"),
            "group":property("string","用户指定的群名，可省略")
        }), &["source"]),
        spec(DEADLINE,"提出校正一条事项的截止时间，需用户确认。",Mode::Propose,json!({
            "id":id,
            "date":property("string","新截止日期 YYYY-MM-DD"),
            "time":property("string","新截止时刻 HH:mm，可省略表示仅日期"),
            "text":property("string","中文时间表达，例如「周五晚上八点」。优先使用 date/time"),
            "reset":property("boolean","true 表示恢复来源时间")
        }), &["id"]),
        spec(STATUS,"提出修改一条事项的处理状态，需用户确认。",Mode::Propose,json!({
            "id":id,
            "done":property("boolean","true 标为已处理，false 恢复为待办")
        }), &["id","done"]),
        spec(REMINDER,"提出修改一条事项的截止提醒，需用户确认。",Mode::Propose,json!({
            "id":id,
            "minutes":{"type":["integer","null"],"minimum":0,"description":"提前多少分钟提醒，0 关闭，null 恢复默认"}
        }), &["id","minutes"]),
        Spec {
            name:easyddl_lectures::TOOL_NAME, description:easyddl_lectures::TOOL_HELP,
            parameters:easyddl_lectures::parameters(), mode:Mode::Propose,
        },
        Spec {
            name:easyddl_appearance::TOOL, description:easyddl_appearance::DESCRIPTION,
            parameters:easyddl_appearance::parameters(true), mode:Mode::Propose,
        }
    ];
    if may_request_effort {
        all.push(spec(
            EFFORT,
            "只为用户明确要求深入开发或排查的当前问题，请用户批准更高的思考强度。",
            Mode::Propose,
            json!({
                "effort":{"type":"string","enum":["high","xhigh","max"]}
            }),
            &["effort"],
        ));
    }
    // A follow-up may inspect new evidence, never replay the same operation.
    all.retain(|tool| !resolved.iter().any(|name| name == tool.name));
    all
}

#[derive(Clone)]
pub(crate) enum Proposal {
    Plan,
    Chat(Box<Chat>),
    Deadline(DeadlineTarget, DeadlineEdit),
    Status(StatusTarget, StatusEdit),
    Reminder(ReminderTarget, AgendaReminder),
    Appearance(Box<Change>),
    Lectures(Request),
    Effort(AgentEffort),
}

impl Proposal {
    pub fn name(&self) -> &'static str {
        match self {
            Self::Plan => RULE,
            Self::Chat(_) => CHAT,
            Self::Deadline(..) => DEADLINE,
            Self::Status(..) => STATUS,
            Self::Reminder(..) => REMINDER,
            Self::Appearance(_) => easyddl_appearance::TOOL,
            Self::Lectures(_) => easyddl_lectures::TOOL_NAME,
            Self::Effort(_) => EFFORT,
        }
    }

    pub fn summary(&self) -> String {
        match self {
            Self::Plan => "准备汇入和事项规则预览".into(),
            Self::Chat(chat) => format!("确认补收{}聊天历史", coverage::label(&chat.source)),
            Self::Deadline(target, edit) => {
                let mut safe = target.clone();
                safe.title = records::text(&safe.title, 180);
                safe.preview(*edit)
            }
            Self::Status(target, edit) => format!(
                "将「{}」{}",
                records::text(&target.title, 180),
                if edit.done {
                    "标记为已处理"
                } else {
                    "恢复为待办"
                }
            ),
            Self::Reminder(target, edit) => format!(
                "将「{}」的提醒设为 {}",
                records::text(&target.title, 180),
                edit.description()
            ),
            Self::Appearance(_) => "预览外观调整".into(),
            Self::Lectures(request) => format!("查询{}", request.label()),
            Self::Effort(effort) => format!("把这次的思考强度调到 {} 再继续？", effort.parameter()),
        }
    }

    pub fn ids(&self) -> Vec<i64> {
        match self {
            Self::Deadline(target, _) => vec![target.id],
            Self::Status(target, _) => vec![target.reference.id],
            Self::Reminder(target, _) => vec![target.id],
            _ => Vec::new(),
        }
    }
}

pub(crate) enum Output {
    Observation(Value),
    Pending(Box<Proposal>),
}

pub(crate) struct Workspace<'a> {
    pub directory: &'a Path,
    pub inbox: &'a Inbox,
    pub now: i64,
    pub instruction: &'a str,
    pub focus: Context,
    pub system_dark: bool,
    pub history_only: bool,
    pub selection: &'a [Option<ItemRef>],
}

fn deny_change(instruction: &str) -> bool {
    static NEGATED: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"(?:不要|请勿|先不|不必|不用|不想|无须|无需|暂不|别|禁止|不许|不要再)[^。！？]{0,14}(?:调|改|换|设|标|移动|推迟|提前|挪|恢复|删除|隐藏|应用|补查|收录|汇入|开启|关闭)|(?:只看|仅看|只读|只查看|仅查看|不要操作)"
    ).expect("denied edit")
    });
    NEGATED.is_match(&compact(instruction))
}

fn requests_rules(instruction: &str) -> bool {
    static READ_ONLY: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"^(?:请问|请|帮我)?(?:只|仅)?(?:查看|查询|查一下|看看|我想知道|核对|看|读|为什么|如何|怎么)|(?:是什么|有哪些|开着吗|还有吗|成功了吗|谁设置的|有没有|是否|什么时间|几点|几小时|多少分钟)[。?!]*$|(?:不要|不许|别|不必|先不|暂不|无需)(?:再)?(?:改|调|设置|修改|更改|调整|应用)"
    ).expect("rule query")
    });
    if instruction == easyddl_rules::INTAKE_EXAMPLE {
        return true;
    }
    easyddl_rules::requests_rule_plan(instruction)
        && !READ_ONLY.is_match(&compact(instruction))
        && matches!(AgendaItemAction::read(instruction, true), Ok(None))
}

impl Workspace<'_> {
    pub fn execute(&self, tool: &Spec, args: &Value) -> Result<Output, String> {
        let fields = args.as_object().ok_or("工具参数必须是 JSON 对象。")?;
        if tool.name != easyddl_appearance::TOOL
            && fields
                .keys()
                .any(|key| tool.parameters["properties"].get(key).is_none())
        {
            return Err("工具包含未声明的参数。".into());
        }
        match tool.mode {
            Mode::Read => {
                let data = match tool.name {
                    LIST => records::list(self.inbox, args)?,
                    READ => records::read(self.inbox, args)?,
                    COVERAGE => coverage::read(
                        self.directory,
                        self.inbox,
                        args,
                        self.now,
                        self.history_only,
                    )?,
                    _ => return Err("无法读取此项。".into()),
                };
                Ok(Output::Observation(data))
            }
            Mode::Propose => {
                let proposal = self.propose(tool.name, args)?;
                if tool.name != proposal.name() {
                    return Err("工具结果与声明的权限不一致。".into());
                }
                Ok(Output::Pending(Box::new(proposal)))
            }
        }
    }

    fn propose(&self, name: &str, args: &Value) -> Result<Proposal, String> {
        match name {
            RULE => {
                if !requests_rules(self.instruction) {
                    return Err("请由用户明确要求长期生效的汇入、标题、排序或提醒规则。".into());
                }
                Ok(Proposal::Plan)
            }
            CHAT => Ok(Proposal::Chat(Box::new(Chat::proposal(
                self.directory,
                self.inbox,
                args,
                self.instruction,
                self.now,
            )?))),
            EFFORT if AgentEffort::depth_requested(self.instruction) => Ok(Proposal::Effort(
                AgentEffort::parse(records::string(args, "effort", "")?)?,
            )),
            easyddl_lectures::TOOL_NAME => {
                if !easyddl_lectures::campus_lecture_request(self.instruction) {
                    return Err("请由用户明确要求查询国科大选课系统的讲座。".into());
                }
                Ok(Proposal::Lectures(easyddl_lectures::request(
                    args,
                    self.instruction,
                )?))
            }
            _ if deny_change(self.instruction) => Err("当前要求没有授权这项调整。".into()),
            easyddl_appearance::TOOL => {
                let change = easyddl_appearance::propose(
                    self.directory,
                    self.system_dark,
                    args,
                    self.instruction,
                )?;
                Ok(Proposal::Appearance(Box::new(change)))
            }
            DEADLINE => self.deadline(args),
            STATUS => self.status(args),
            REMINDER => self.reminder(args),
            _ => Err("这项工具当前不可用。".into()),
        }
    }

    fn item(&self, args: &Value, reference: Option<&AgendaReference>) -> Result<&Item, String> {
        let id = records::id(args)?;
        if records::focused_id(self.focus).is_some_and(|focus| focus != id) {
            return Err("请只操作当前关注的事项。".into());
        }
        let item = records::find(self.inbox, id)?;
        if let Some(reference) = reference {
            if reference
                .kind
                .as_ref()
                .is_some_and(|kind| kind != &item.kind)
            {
                return Err("这条事项与用户指定的类型不符。".into());
            }
            if reference.query {
                let index = match reference.ordinal {
                    0 if self.selection.len() == 1 => 0,
                    0 => return Err("请指明上次查询中的事项序号。".into()),
                    ordinal => ordinal - 1,
                };
                let selected = self
                    .selection
                    .get(index)
                    .and_then(Option::as_ref)
                    .and_then(|r| remembered_item(self.inbox, r));
                if selected.is_none_or(|selected| selected.id != id) {
                    return Err("请核对上次查询中的事项序号。".into());
                }
            }
        }
        Ok(item)
    }

    fn deadline(&self, args: &Value) -> Result<Proposal, String> {
        static DATE_CUE: LazyLock<Regex> = LazyLock::new(|| {
            Regex::new(
            r"截止|时间|日期|(?:今|明|后|前|昨)[天日早晚]|周|星期|礼拜|[一二三四五六七八九十零两\d]+(?:天|号|日|月|点|时|[:./-]\d)|延期|改期|推迟|顺延"
        ).expect("deadline cue")
        });
        let original = easyddl_dates::follow_up(self.instruction, true)?;
        let restores = original
            .as_ref()
            .is_some_and(|a| a.phrase == "恢复来源时间");
        if !(restores || easyddl_dates::requested(self.instruction))
            || !DATE_CUE.is_match(&compact(self.instruction))
        {
            return Err("请由用户明确要求校正截止时间。".into());
        }
        let item = self.item(args, original.as_ref().map(|v| &v.reference))?;
        let target = easyddl_dates::deadline_target(self.inbox, item)
            .ok_or("这条事项当前不能校正截止时间。")?;
        let reset = match args.get("reset") {
            None | Some(Value::Null) => false,
            Some(Value::Bool(b)) => *b,
            _ => return Err("请核对是否恢复来源时间。".into()),
        };
        let date = records::string(args, "date", "")?;
        let clock = records::string(args, "time", "")?;
        let text = records::string(args, "text", "")?;
        let edit = match (reset, date.is_empty(), clock.is_empty(), text.is_empty()) {
            (true, true, true, true) => DeadlineEdit::default(),
            (false, false, _, true) => easyddl_dates::model_edit(
                &json!({
                    "date":date,"time":(!clock.is_empty()).then_some(clock)
                }),
                self.now,
            )?,
            (false, true, true, false) => easyddl_dates::parse_edit(text, self.now)?,
            _ => return Err("请提供一个新的截止时间，或说明要恢复来源时间。".into()),
        };
        if edit.day.is_none()
            && !self.instruction.contains("恢复")
            && !self.instruction.contains("使用")
        {
            return Err("请由用户明确要求恢复来源时间。".into());
        }
        if let Some(input) = original {
            if easyddl_dates::literal_edit(&input.phrase, self.now)?
                .is_some_and(|stated| stated != edit)
            {
                return Err("拟定时间与用户要求不一致。".into());
            }
        }
        if target.previous.map(|v| v.edit).unwrap_or_default() == edit {
            return Err("截止时间没有变化。".into());
        }
        Ok(Proposal::Deadline(target, edit))
    }

    fn status(&self, args: &Value) -> Result<Proposal, String> {
        let action = AgendaItemAction::read(self.instruction, true)?
            .filter(|a| a.kind == ActionType::Status)
            .ok_or("请由用户明确要求修改处理状态。")?;
        let item = self.item(args, Some(&action.reference))?;
        let done = args["done"].as_bool().ok_or("请提供有效的处理状态。")?;
        let edit = easyddl_actions::status_from_model(
            &action.phrase,
            Some(&item.kind),
            &json!({"operation": if done {"COMPLETE"} else {"RESTORE"}}),
        )?;
        let target = easyddl_actions::status_target(self.inbox, item.id)
            .ok_or("这条事项当前不能修改处理状态。")?;
        if !edit.applies(&target) {
            return Err("状态没有变化，或这条事项不支持这项操作。".into());
        }
        Ok(Proposal::Status(target, edit))
    }

    fn reminder(&self, args: &Value) -> Result<Proposal, String> {
        let action = AgendaItemAction::read(self.instruction, true)?
            .filter(|a| a.kind == ActionType::Reminder)
            .ok_or("请由用户明确要求修改截止提醒。")?;
        let item = self.item(args, Some(&action.reference))?;
        let minutes = match args.get("minutes") {
            Some(Value::Null) => None,
            Some(value) => Some(
                value
                    .as_i64()
                    .and_then(|v| i32::try_from(v).ok())
                    .filter(|v| *v >= 0)
                    .ok_or("请提供有效的提醒分钟数。")?,
            ),
            None => return Err("请说明提前多久提醒、关闭提醒或恢复默认。".into()),
        };
        if AgendaReminder::local_item(&action.phrase, Some(&item.kind))?
            .is_some_and(|edit| edit.minutes != minutes)
        {
            return Err("提醒时间与用户要求不一致。".into());
        }
        let target = easyddl_reminders::reminder_target(self.inbox, item, self.now)
            .ok_or("这条事项当前没有可设置的截止提醒。")?;
        let edit = AgendaReminder::new(minutes, Some(target.kind.clone()))?;
        if !edit.applies(&target) {
            return Err("提醒没有变化，或这条事项不支持这项操作。".into());
        }
        Ok(Proposal::Reminder(target, edit))
    }
}
