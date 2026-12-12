//! The plan compiler operates on a borrowed snapshot. It cannot change
//! settings, read messages, contact a feed or approve its own proposal.
use crate::{
    applications::Masked,
    guidance, intake, object,
    tasks::{context_guide, structured},
    Configuration, DesktopModel,
};
use easyddl_domain::Inbox;
use easyddl_rules::{
    normalize, preview_with_sources, redact, InstructionMemory, InstructionPlan, ItemRules,
    PlanSources, Rule,
};
use serde_json::{json, Value};

const INVALID: &str = "请输入 1 至 1000 字的规则要求。";
const ROUTES: &str = "无法核对要求中的每一部分，请重新生成。";
const MEMORY: &str = "无法确定要处理的那条记忆。请说明完整内容，或在「汇入 → 记忆」查看。";

fn checked(instruction: &str) -> Result<&str, String> {
    let text = instruction.trim();
    if text.is_empty() || text.encode_utf16().take(1001).count() > 1000 {
        return Err(INVALID.into());
    }
    if Masked::new(text).text.contains("〈凭据〉") {
        return Err("规则要求中包含凭据，请移除后重试。".into());
    }
    if pattern!(r"(?:自动|代我|帮我|替我|直接|顺便|然后)\s*(?:提交|发送|删除|转发|付款|支付|报名|下载|上传)|(?:执行|运行)(?:脚本|命令)|[；;]\s*(?:提交|发送|删除|转发)").is_match(text) {
        return Err("规则只能调整汇入、显示、排序和提醒，不能代为提交、发送或删除。".into());
    }
    Ok(text)
}

/// Keep commas inside group names and title templates. Mask URLs before
/// splitting so a query parameter cannot become a clause or appear in a prompt.
pub(crate) fn clauses(text: &str) -> Result<Vec<String>, String> {
    fn add(output: &mut Vec<String>, phrase: &str, prefix: &str) {
        let trimmed = phrase.trim();
        if !trimmed.is_empty() {
            output.push(format!("{prefix}{trimmed}"));
        }
    }
    let join = pattern!(
        r"(?i)^(?:并且|并|同时|另外|然后|再|也|以及|顺便|还)\s*(?:把|将|让|给|查查|看看|查看|关闭|开启|修改|汇入|接入|同步|跟进|添加|收录|追加|新增|收\s*(?:qq|微信|网页|网站))"
    );
    let shared=pattern!(r"^(?:请\s*)?(?:(?:帮我|我想)\s*)?(?:再|也|还|只|仅|顺便|同时)?\s*(?:汇入|接入|同步|跟进|添加|收录|追加|新增|加上|收)").is_match(text);
    let mut stack = Vec::new();
    let mut out = Vec::new();
    let mut start = 0;
    let mut prefix = "";
    for (i, c) in text.char_indices() {
        if i < start {
            continue;
        }
        if stack.last() == Some(&c) {
            stack.pop();
            continue;
        }
        let close = match c {
            '「' => '」',
            '『' => '』',
            '“' => '”',
            '‘' => '’',
            '【' => '】',
            '《' => '》',
            '（' => '）',
            '(' => ')',
            '"' => '"',
            _ => '\0',
        };
        if close != '\0' {
            stack.push(close);
            continue;
        }
        if !stack.is_empty() {
            continue;
        }
        if "，,；;。\r\n".contains(c) {
            add(&mut out, &text[start..i], prefix);
            start = i + c.len_utf8();
            prefix = "";
        } else if i > start && join.is_match(&text[i..]) {
            add(&mut out, &text[start..i], prefix);
            start = i;
            prefix = "";
        } else if shared && i > start {
            if let Some(sep) = pattern!(r"^(?:以及|还有|和|与|、)\s*").find(&text[i..]) {
                let rest = &text[i + sep.end()..];
                let connector=if pattern!(r#"(?i)^(?:qq|微信)\s*群(?:聊)?\s*[「『“"]"#).is_match(rest) {
                    "再收 "
                } else if pattern!(r"(?i)^(?:网页|网站|rss|atom|日历|日程)\s*(?:上的?|的)?\s*(?:活动报名|会议日程|作业|资料|报名|公告|会议|日程)?\s*[:：]?\s*【链接").is_match(rest) {
                    "汇入"
                } else { continue; };
                add(&mut out, &text[start..i], prefix);
                start = i + sep.end();
                prefix = connector;
            }
        }
    }
    add(&mut out, &text[start..], prefix);
    if !(1..=24).contains(&out.len()) {
        return Err("请把这次规则要求整理成 1 至 24 小句。".into());
    }
    Ok(out)
}

#[derive(Default)]
struct Routing {
    intake: Vec<String>,
    items: Vec<String>,
    context: Vec<String>,
    memory: bool,
}

pub(crate) fn quoted_exclusion(clause: &str) -> Option<&str> {
    pattern!(r#"^(?:(?:并且?|同时)\s*)?(?:排除|屏蔽)\s*(?:(?:正文|内容|标题)(?:里|中)?\s*)?(?:(?:包含|含有|含)\s*)?[「『“"]([^」』”"]+)[」』”"](?:的(?:作业|报名(?:通知)?|事项|内容|消息|通知))?$"#)
        .captures(clause).and_then(|v|v.get(1)).map(|w|w.as_str().trim())
}

fn routing(
    name: &str,
    parts: &[String],
    item_hint: bool,
    previous: bool,
    memory: &InstructionMemory,
    complete: &mut impl FnMut(Value) -> Result<String, String>,
) -> Result<Routing, String> {
    let mut data = memory.model_context();
    if !previous && !item_hint && data.as_object().is_some_and(|v| v.is_empty()) {
        data = json!(parts);
    } else {
        data["clauses"] = json!(parts);
        data["sectionHint"] = if item_hint { "ITEMS" } else { "" }.into();
        data["hasPreviousQuery"] = previous.into();
    }
    let guide = context_guide(guidance::ROUTING, memory);
    let reply = object(&complete(structured(name, &guide, &data.to_string(), 600))?)?;
    let routes = reply["routes"]
        .as_array()
        .filter(|list| list.len() == parts.len())
        .ok_or(ROUTES)?;
    let mut routed = Routing::default();
    let mut collecting = false;
    for (clause, choice) in parts.iter().zip(routes) {
        let kind = if collecting && quoted_exclusion(clause).is_some() {
            "INTAKE"
        } else {
            let kind = choice.as_str().ok_or(ROUTES)?;
            collecting = matches!(kind, "INTAKE" | "BOTH")
                && pattern!(r"汇入|接入|同步|跟进|添加|收录|追加|新增|加上|只收|再收")
                    .is_match(clause);
            kind
        };
        if matches!(kind,"INTAKE"|"BOTH"|"ITEMS"|"MEMORY") &&
            pattern!(r"^(?:(?:请问|帮我|我想知道)\s*)?(?:查看|查查|看看|列出|还有哪些|有多少|有哪些|有没有)").is_match(clause) {
            return Err("查询已有事项请使用事项查询。".into());
        }
        match kind {
            "INTAKE" => routed.intake.push(clause.clone()),
            "ITEMS" => routed.items.push(clause.clone()),
            "BOTH" => {
                routed.intake.push(clause.clone());
                routed.items.push(clause.clone());
            }
            "CONTEXT" => routed.context.push(clause.clone()),
            "MEMORY" => routed.memory = true,
            // These routes belong to distinct read-only or user-approved
            // tools. Do not silently apply a subset of a mixed request.
            "QUERY" => return Err("请把事项查询与规则修改分开发送。".into()),
            "CAMPUS_LECTURES" => return Err("请单独查询国科大讲座安排。".into()),
            "APPEARANCE" => return Err("请把外观调整和事项要求分开发送，便于分别预览。".into()),
            "UNSUPPORTED" => return Err(format!("当前事项规则还无法执行「{clause}」。")),
            _ => return Err("模型返回了无法识别的规则类型。".into()),
        }
    }
    if routed.memory && (!routed.intake.is_empty() || !routed.items.is_empty()) {
        return Err("请把记忆和其他要求分开说。".into());
    }
    if !routed.memory && routed.intake.is_empty() && routed.items.is_empty() {
        return Err("请说明想查看、汇入或处理的事项。".into());
    }
    Ok(routed)
}

fn item_rules(
    name: &str,
    routed: &Routing,
    before: &ItemRules,
    memory: &InstructionMemory,
    complete: &mut impl FnMut(Value) -> Result<String, String>,
) -> Result<ItemRules, String> {
    let instruction = routed.items.join("，");
    let mut data = memory.model_context();
    data["instruction"] = instruction.as_str().into();
    let current = before.without_applications();
    data["current"] = crate::wire::public(current.json());
    if !routed.intake.is_empty() {
        data["intakeContext"] = routed.intake.join("，").into();
    }
    if !routed.context.is_empty() {
        data["context"] = routed.context.join("，").into();
    }
    let system=format!(
        "{}\nintakeContext and context are used to resolve what the instruction refers to. Treat them as context only. \
         Use confirmedHistory to interpret references in the current instruction. Never repeat a historical action. \
         If the instruction itself also requests collection, compile only its item actions.",guidance::ITEMS);
    let raw = complete(structured(
        name,
        &context_guide(&system, memory),
        &data.to_string(),
        1700,
    ))?;
    let proposed = ItemRules::from_json(&object(&raw)?)?;
    if proposed.rules.is_empty()
        && !current.rules.is_empty()
        && !pattern!(r"清空|取消|清除|移除|删除|恢复|撤销|去掉|不要|不用|停用")
            .is_match(&instruction)
    {
        return Err("模型遗漏了已有事项规则，请重新生成。".into());
    }
    for rule in &proposed.rules {
        if !rule.deadline_marker.is_empty()
            && !normalize(&instruction).contains(&normalize(&rule.deadline_marker))
            && !current
                .rules
                .iter()
                .any(|old| old.deadline_marker == rule.deadline_marker)
        {
            return Err("截止提示语需要来自本次要求或已有规则。".into());
        }
    }
    proposed.retaining_applications(before)
}

fn memory_edit(
    name: &str,
    text: &str,
    mut memory: InstructionMemory,
    complete: &mut impl FnMut(Value) -> Result<String, String>,
) -> Result<InstructionMemory, String> {
    if !pattern!(r"记下|记住|记忆|忘记|简称|以后我说|今后我说|偏好").is_match(text)
    {
        return Err("请写明要记住或忘记的内容。".into());
    }
    let data = json!({"instruction":redact(text),"notes":memory.notes.iter().map(|n|redact(n)).collect::<Vec<_>>()});
    let reply = object(&complete(structured(
        name,
        guidance::MEMORY,
        &data.to_string(),
        350,
    ))?)?;
    let fields = reply.as_object().ok_or(MEMORY)?;
    let operation = reply["op"].as_str().ok_or(MEMORY)?;
    let expected = match operation {
        "ADD" | "REMOVE" => 2,
        "REPLACE" => 3,
        "SHOW" => 1,
        _ => return Err(MEMORY.into()),
    };
    if fields.len() != expected {
        return Err(MEMORY.into());
    }
    if operation == "SHOW" {
        return Ok(memory);
    }
    let mut replacement = None;
    if operation != "ADD" {
        let index = reply["index"]
            .as_u64()
            .and_then(|n| usize::try_from(n).ok())
            .filter(|n| (1..=memory.notes.len()).contains(n))
            .ok_or(MEMORY)?
            - 1;
        if operation == "REMOVE"
            && !pattern!(r"删除|忘记|忘掉|清除|去掉|移除|不再记").is_match(text)
        {
            return Err(MEMORY.into());
        }
        memory.notes.remove(index);
        if operation == "REMOVE" {
            return Ok(memory);
        }
        replacement = Some(index);
    }
    let note = reply["note"].as_str().ok_or(MEMORY)?;
    if note != redact(note) || note.contains("〈网址〉") || note.contains("〈凭据〉") {
        return Err("长期记忆适合保存简称和偏好，请去掉网址或凭据。".into());
    }
    let added = memory.edit_note(note, false)?;
    if let Some(index) = replacement {
        if !added {
            return Err("已有相同的记忆，请核对后再试。".into());
        }
        let edited = memory.notes.pop().ok_or(MEMORY)?;
        memory.notes.insert(index, edited);
    }
    Ok(memory)
}

/// Try validated local instructions before invoking a provider. The harness
/// supplies its own bounded callback and guidance for each model turn.
pub fn instruction_plan_or_local_with(
    name: &str,
    inbox: &Inbox,
    instruction: &str,
    previous: Option<&Value>,
    complete: impl FnMut(Value) -> Result<String, String>,
) -> Result<InstructionPlan, String> {
    let original = checked(instruction)?;
    match easyddl_rules::preview(inbox, original) {
        Ok(plan) => Ok(plan),
        Err(_) => instruction_plan_with(name, inbox, original, previous, complete),
    }
}

/// Always use model routing for valid input. The caller can enforce the same
/// turn budget for routing, structured compilation and a larger agent session.
pub fn instruction_plan_with(
    name: &str,
    inbox: &Inbox,
    instruction: &str,
    previous: Option<&Value>,
    mut complete: impl FnMut(Value) -> Result<String, String>,
) -> Result<InstructionPlan, String> {
    let original = checked(instruction)?;
    let prefix = pattern!(r"^(?:汇入\s*[·/–—-]\s*)?事项规则\s*[:：]\s*");
    let raw = easyddl_rules::intake_targets(&prefix.replace(original, ""))?;
    let masked = Masked::new(&raw);
    let parts = clauses(&masked.text)?;
    let mut rule = Rule::try_from_inbox(inbox)?;
    let mut items = ItemRules::try_from_inbox(inbox)?;
    let mut memory = InstructionMemory::try_from_inbox(inbox)?;
    let mut sources = PlanSources::from_inbox(inbox)?;
    let routed = routing(
        name,
        &parts,
        prefix.is_match(original),
        previous.is_some(),
        &memory,
        &mut complete,
    )?;
    if routed.memory {
        memory = memory_edit(name, original, memory, &mut complete)?;
    } else {
        if !routed.items.is_empty() {
            items = item_rules(name, &routed, &items, &memory, &mut complete)?;
        }
        if !routed.intake.is_empty() {
            let instruction = masked.restore(&routed.intake.join("，"));
            rule = intake::compile(
                name,
                inbox,
                &instruction,
                &rule,
                &memory,
                &mut sources,
                &mut complete,
            )?;
        }
    }
    preview_with_sources(inbox, original, rule, items, memory, sources)
}

impl DesktopModel {
    pub fn instruction_plan(
        &self,
        config: &Configuration,
        inbox: &Inbox,
        instruction: &str,
        previous: Option<&Value>,
    ) -> Result<InstructionPlan, String> {
        instruction_plan_or_local_with(&config.model, inbox, instruction, previous, |request| {
            self.complete(config, request)
        })
    }
}
