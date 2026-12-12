//! Memory management, saved agenda searches and confirmed defaults.
use crate::{
    memory::{self, MEMORY_KEYS},
    query::{AgendaQuery, Basis, Period, Status},
    syntax::*,
    target::hash,
    ActionKind, Context, Conversation, Draft, Effect, Inbox, Op, Reply, ReplyKind, Response,
};
use chrono::{Days, NaiveDate};
use easyddl_actions::{focus_request, FocusRequest};
use easyddl_rules::{self as rules, InstructionMemory};
use serde_json::{json, Value};
use std::{collections::BTreeSet, sync::Arc};
mod edits;
const NOT_FOUND: &str = "找不到这条常用查询，可在「汇入 → 记忆」查看。";
const STALE: &str = "记忆或常用查询已变化，请核对最新内容后重试。";
const CLEAR:&str="删除长期记忆、默认和常用查询、重复查询记录、最近确认的要求、查询、打开和问答记录？已同步的默认查询会在其他设备上清除。";

pub(crate) enum Operation {
    Show,
    Clear,
    ConfirmClear(Vec<String>),
    List,
    Forget(String),
    Manage(String),
    Remove(String),
    Update {
        before: String,
        after: InstructionMemory,
        receipt: String,
    },
    Default(String, AgendaQuery),
    Quiet(String, NaiveDate),
}

fn op(value: Operation) -> Op {
    Op::Save(Arc::new(value))
}
fn state(inbox: &Inbox) -> Vec<String> {
    MEMORY_KEYS
        .iter()
        .map(|key| inbox.get(key).to_string())
        .collect()
}

fn reads(text: &str) -> bool {
    rules::reads_notes(text)
        || matches!(
            trim_end(text),
            "记忆" | "长期记忆" | "我的记忆" | "看看记忆" | "查看记忆" | "你记得什么"
        )
}

fn clears(text: &str) -> bool {
    rx!(r"^(?:请(?:帮我)?|帮我)?(?:清除|删除|清空|忘记)(?:全部|所有|我的)?(?:长期)?记忆$")
        .is_match(trim_end(text))
}

/// A positive local-memory predicate lets the host keep explicit memory
/// commands out of model requests, even while Agent mode is selected.
pub fn memory_request(text: &str) -> bool {
    let text = text.trim();
    if text.is_empty() || text.encode_utf16().count() > 1000 {
        return false;
    }
    reads(text)||clears(text)
        ||rx!(r"^(?:请(?:帮我)?|帮我)?(?:记住|记下|记一下|忘记)").is_match(text)
        ||rx!(r"^(?:以后|今后|从现在起)\s*我(?:在汇入里)?(?:说|提到|写)\s*.{1,44}(?:就是指|就指|就是|指的是|指|是)").is_match(text)
}

fn clear_preview(inbox: &Inbox) -> Draft {
    Draft::new(ReplyKind::Preview, CLEAR)
        .with(
            "确认清除",
            ActionKind::Confirm,
            op(Operation::ConfirmClear(state(inbox))),
        )
        .cancel("取消", "已取消，记忆保持不变。")
}

impl Conversation {
    pub fn memory(&mut self, inbox: &Inbox, now: i64) -> Reply {
        let result = memory_view(inbox, now);
        self.publish(Ok(result), Some("查看记忆"))
    }
}

fn memory_view(inbox: &Inbox, now: i64) -> Draft {
    let instruction = InstructionMemory::from_inbox(inbox);
    let mut result = Draft::answer(memory::memory_summary(inbox, now));
    if !instruction.saved_queries.is_empty() {
        result = result.with("常用查询", ActionKind::Inspect, op(Operation::List));
    }
    if memory::recent_query(inbox).is_some() {
        result = result.with("返回查询", ActionKind::Navigate, Op::Return);
    }
    if let Some((entry, _)) = memory::discussed(inbox, now) {
        result = result.with(
            "继续上次",
            ActionKind::Navigate,
            Op::Compose(entry.reference, false),
        );
    }
    if MEMORY_KEYS.iter().any(|k| !inbox.get(k).is_empty()) {
        result = result.with("清除记忆", ActionKind::Inspect, op(Operation::Clear));
    }
    for note in instruction.notes {
        result = result.with(
            format!("忘记「{}」", one_line(&note, 20)),
            ActionKind::Inspect,
            op(Operation::Forget(note)),
        );
    }
    result.page(0)
}

fn get_saved(row: &Value) -> Result<(&str, AgendaQuery), String> {
    let name = row.get("name").and_then(Value::as_str).ok_or(NOT_FOUND)?;
    let query = AgendaQuery::from_json(row.get("query").ok_or(NOT_FOUND)?)?;
    Ok((name, query))
}

fn list(inbox: &Inbox) -> Response {
    let memory = InstructionMemory::try_from_inbox(inbox)?;
    if memory.saved_queries.is_empty() {
        return Ok(Draft::answer(
            "还没有常用查询。查一次事项后，可以说「把这次查询存为晨间作业」。",
        ));
    }
    let mut draft = Draft::new(ReplyKind::Choice, "常用查询");
    for entry in &memory.saved_queries {
        let Ok((name, query)) = get_saved(entry) else {
            continue;
        };
        let focus = if memory.saved_query(&memory.update_focus) == Some(entry) {
            " · 关注清单"
        } else {
            ""
        };
        draft
            .reply
            .text
            .push_str(&format!("\n\n{name}{focus}\n{}", query.summary()));
        draft = draft.with(name, ActionKind::Select, op(Operation::Manage(name.into())));
    }
    Ok(draft.page(0))
}

fn manage(inbox: &Inbox, name: &str) -> Response {
    let memory = InstructionMemory::try_from_inbox(inbox)?;
    let (name, query) = get_saved(memory.saved_query(name).ok_or(NOT_FOUND)?)?;
    let followed = memory.saved_query(&memory.update_focus) == memory.saved_query(name);
    let focus = if followed {
        "取消关注清单".to_string()
    } else {
        format!("把「{name}」设为关注清单")
    };
    Ok(
        Draft::answer(format!("常用查询 · {name}\n{}", query.summary()))
            .with("运行查询", ActionKind::Select, Op::Search(query))
            .host(
                "修改条件",
                Effect::Compose {
                    context: Context::General,
                    text: format!("把常用查询「{name}」改成"),
                },
            )
            .host(
                if followed {
                    "取消关注"
                } else {
                    "设为关注清单"
                },
                Effect::Compose {
                    context: Context::General,
                    text: focus,
                },
            )
            .with(
                "移除常用查询",
                ActionKind::Inspect,
                op(Operation::Remove(name.to_string())),
            )
            .with("返回常用查询", ActionKind::Navigate, op(Operation::List)),
    )
}

fn update(
    inbox: &Inbox,
    after: InstructionMemory,
    text: String,
    label: &str,
    receipt: &str,
) -> Response {
    let before = InstructionMemory::try_from_inbox(inbox)?;
    if after == before {
        return Ok(Draft::answer("已是所需范围，未修改。"));
    }
    after.encoded()?;
    Ok(Draft::new(ReplyKind::Preview, text)
        .with(
            label,
            ActionKind::Confirm,
            op(Operation::Update {
                before: inbox.get("rule.memory").into(),
                after,
                receipt: receipt.into(),
            }),
        )
        .cancel("取消", "已取消，记忆保持不变。"))
}

fn remove(inbox: &Inbox, name: &str) -> Response {
    let mut memory = InstructionMemory::try_from_inbox(inbox)?;
    let row = memory.saved_query(name).ok_or(NOT_FOUND)?.clone();
    let (name, query) = get_saved(&row)?;
    if memory.saved_query(&memory.update_focus) == Some(&row) {
        memory.update_focus.clear();
    }
    memory.saved_queries.retain(|v| v != &row);
    update(
        inbox,
        memory,
        format!("移除常用查询「{name}」？\n{}", query.summary()),
        "确认移除",
        "已移除常用查询。",
    )
}

fn save(inbox: &Inbox, name: &str, query: AgendaQuery) -> Response {
    let name = unquote(name)
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");
    if name.chars().count() > 24 || !rx!(r"^[\p{L}\p{N}][\p{L}\p{M}\p{N} -]*$").is_match(&name) {
        return Err("查询名称需为 1 至 24 个字，可用字母、数字、汉字、空格和连字符。".into());
    }
    let mut memory = InstructionMemory::try_from_inbox(inbox)?;
    let mut text = format!("常用查询 · {name}\n{}", query.summary());
    let mut label = "保存查询";
    if let Some(previous) = memory.saved_query(&name).cloned() {
        let (_, old) = get_saved(&previous)?;
        if old == query {
            return Ok(Draft::answer("这条常用查询已是所需范围。"));
        }
        text = format!(
            "常用查询 · {name}\n\n原条件\n{}\n\n改为\n{}",
            old.summary(),
            query.summary()
        );
        label = "保存修改";
        memory.saved_queries.retain(|row| row != &previous);
    } else if memory.saved_queries.len() >= 12 {
        return Err("最多可保存 12 条常用查询，请先移除一条。".into());
    }
    memory
        .saved_queries
        .push(json!({"name":name,"query":query.json()}));
    update(inbox, memory, text, label, "已保存常用查询。")
}

fn default_preview(inbox: &Inbox, kind: &str, query: Option<AgendaQuery>) -> Response {
    let mut memory = InstructionMemory::try_from_inbox(inbox)?;
    let previous = memory
        .agenda_defaults
        .get(kind)
        .and_then(|v| AgendaQuery::from_json(v).ok());
    let mut text = format!("{}的默认查询", kind_name(kind));
    if let Some(previous) = &previous {
        text.push_str(&format!("\n\n原范围\n{}", previous.summary()));
    }
    if let Some(query) = query {
        let query = query.for_kind(kind)?;
        text.push_str(&format!("\n\n保存范围\n{}", query.summary()));
        memory.agenda_defaults[kind] = query.json();
    } else {
        if previous.is_none() {
            return Err("这类事项还没有默认查询。".into());
        }
        text.push_str("\n\n清除这个默认范围。");
        if let Some(object) = memory.agenda_defaults.as_object_mut() {
            object.remove(kind);
        }
    }
    memory
        .agenda_habits
        .retain(|row| row.get("kind").and_then(Value::as_str) != Some(kind));
    update(inbox, memory, text, "保存修改", "默认查询已更新。")
}

fn default_edit(inbox: &Inbox, raw: &str, now: i64) -> Result<Option<Draft>, String> {
    let text = rx!(r"^(?:请(?:帮我)?|帮我)?\s*(?:(?:记住|记下|记一下)\s*[,，:：]?\s*)?")
        .replace(trim_end(raw), "");
    let remove = rx!(r"^(?:取消|清除|忘记|删除|移除)\s*(作业|报名|资料|日程)的?默认(?:查询|清单)$");
    if let Some(m) = remove.captures(&text) {
        return default_preview(inbox, &named_kind(&m[1]).ok_or(NOT_FOUND)?, None).map(Some);
    }
    for pattern in [
        rx!(
            r"^(?:以后|今后)?\s*我?(?:查询|查|看)?(作业|报名|资料|日程)(?:的时候|时)?\s*[，,：:]?\s*默认只?(?:查看|显示|看|查)\s*[，,：:]?\s*(.+)$"
        ),
        rx!(
            r"^(?:以后|今后)\s*我?(?:问|查)\s*(?:还有哪些|有哪些)?(作业|报名|资料|日程)(?:的时候|时)?\s*[，,：:]?\s*(?:就只?|只)(?:给我看|让我看|显示|查看|看)\s*(.+)$"
        ),
        rx!(
            r"^(?:把|将)?\s*(作业|报名|资料|日程)的?默认(?:查询|清单)\s*(?:设为|设置为|设成|改为|改成|换成)\s*[，,：:]?\s*(.+)$"
        ),
    ] {
        if let Some(m) = pattern.captures(&text) {
            let kind = named_kind(&m[1]).ok_or(NOT_FOUND)?;
            let query = AgendaQuery::compile(inbox, &m[2], now)?;
            return default_preview(inbox, &kind, Some(query)).map(Some);
        }
    }
    Ok(None)
}

pub(crate) fn command(inbox: &mut Inbox, raw: &str, now: i64) -> Result<Option<Draft>, String> {
    let text = trim_end(raw);
    if reads(text) {
        return Ok(Some(memory_view(inbox, now)));
    }
    if clears(text) {
        return Ok(Some(clear_preview(inbox)));
    }
    let stripped = rx!(r"^(?:请(?:帮我)?|帮我|我想)?\s*").replace(text, "");
    if let Some(m)=rx!(concat!(
        r"^(?:(?:把|将)?\s*(?:刚才|刚刚|上次|这次|本次|这个)的?(?:事项)?查询\s*(?:存为|保存为|记为|记作|命名为)",
        r"|(?:保存|记住)\s*(?:刚才|刚刚|上次|这次|本次|这个)的?(?:事项)?查询\s*(?:为|叫|命名为)|存为常用查询)\s*[:：]?\s*(.*)$"
    )).captures(&stripped){
        let query=memory::selection(inbox).and_then(|s|s.template).ok_or("请先查一次事项，再存为常用查询。")?;
        return save(inbox,&m[1],query).map(Some);
    }
    if rx!(r"^(?:(?:打开|运行|查看|查询|查(?:一下|一查|查)?|(?:给我)?看(?:看|一下)?)\s*)?(?:我的)?常用查询$").is_match(&stripped){
        return list(inbox).map(Some);
    }
    if let Some(draft) = default_edit(inbox, text, now)? {
        return Ok(Some(draft));
    }
    if let Some(focus) = focus_request(text) {
        let mut memory = InstructionMemory::try_from_inbox(inbox)?;
        let (target, receipt) = match focus {
            FocusRequest::ByTime => (String::new(), "更新已恢复按时间排列。".to_string()),
            FocusRequest::Follow(name) => {
                let name = unquote(&name);
                let (actual, _) = get_saved(memory.saved_query(name).ok_or(NOT_FOUND)?)?;
                (actual.to_owned(), format!("已优先显示「{actual}」的更新。"))
            }
        };
        memory.follow_updates(&target)?;
        return update(
            inbox,
            memory,
            format!("关注清单\n{receipt}"),
            "确认修改",
            &receipt,
        )
        .map(Some);
    }
    if let Some(draft) = edits::read(inbox, &stripped, now)? {
        return Ok(Some(draft));
    }
    if let Some(m) =
        rx!(r"^(?:移除|删除|忘记|取消)\s*常用查询\s*[：:]?\s*(.+)$").captures(&stripped)
    {
        return remove(inbox, unquote(&m[1])).map(Some);
    }
    if memory_request(text) {
        return Ok(None);
    } // explicit notes and aliases go through rules::preview
    let memory = InstructionMemory::from_inbox(inbox);
    let named=rx!(r"^(?:打开|运行|查看|查询|查(?:一下|一查|查)?|(?:给我)?看(?:看|一下)?)\s*(?:(常用查询)\s*[:：]?\s*)?(.+)$").captures(&stripped);
    let name = named
        .as_ref()
        .and_then(|m| m.get(2))
        .map_or(stripped.as_ref(), |v| v.as_str());
    if let Some(row) = memory.saved_query(unquote(name)) {
        let (_, query) = get_saved(row)?;
        return query.present(inbox, now, false).map(Some);
    }
    if named.as_ref().is_some_and(|m| m.get(1).is_some()) {
        return Err(NOT_FOUND.into());
    }
    if let Some(m)=rx!(r"^(?:(查(?:一下|一查|查)?|查询|查看|看看|列出|给我看|还有哪些|有哪些|还剩哪些|还有什么|有什么|有啥)\s*)?(作业|报名|资料|日程)\s*(还有哪些|有哪些|还剩哪些|还有什么|有什么|有啥)?$").captures(&stripped){
        if m.get(1).is_some()||m.get(3).is_some(){
            let kind=named_kind(&m[2]).ok_or(NOT_FOUND)?;
            if let Some(value)=memory.agenda_defaults.get(&kind){
                let query=AgendaQuery::from_json(value)?.for_kind(&kind)?;
                return query.present(inbox,now,false).map(Some);
            }
        }
    }
    Ok(None)
}

/// Stable Java-compatible habit keys hold only hashed controls and dates.
/// Repeated queries can suggest a default but never save it without review.
fn habit(query: &AgendaQuery) -> Option<(String, String)> {
    let first = query.filters.first()?;
    let kind = first.kinds.first()?;
    if kind == "OTHER"
        || query.filters.iter().any(|f| {
            f.kinds.len() != 1
                || !f.kinds.contains(kind)
                || f.period == Period::Range
                || f.date_by == Basis::Activity
        })
        || query.filters.iter().all(|f| {
            f.sources.is_empty()
                && f.target.is_none()
                && f.keywords.is_empty()
                && f.date_by == Basis::Deadline
                && f.period == Period::Any
                && f.status == Status::Open
        })
    {
        return None;
    }
    let keys = query
        .filters
        .iter()
        .map(|f| {
            let sources = if f.target.is_some() {
                vec![]
            } else {
                f.sources.iter().collect::<Vec<_>>()
            };
            let target = f
                .target
                .as_ref()
                .map(|s| format!("{}:{}", s.platform, s.key))
                .unwrap_or_default();
            let keywords = f
                .keywords
                .iter()
                .map(|k| normalized(k))
                .collect::<BTreeSet<_>>();
            json!([sources, target, keywords, f.status, f.period, f.date_by]).to_string()
        })
        .collect::<BTreeSet<_>>();
    Some((kind.clone(), hash(&format!("{kind}\n{}", json!(keys)))))
}

type Options = Vec<(String, ActionKind, Op)>;
pub(crate) fn observe(
    inbox: &mut Inbox,
    query: &AgendaQuery,
    today: NaiveDate,
) -> Result<(Options, bool), String> {
    let Some((kind, key)) = habit(query) else {
        return Ok((vec![], false));
    };
    let mut memory = InstructionMemory::try_from_inbox(inbox)?;
    if memory.agenda_defaults.get(&kind).is_some() {
        return Ok((vec![], false));
    }
    let existing = memory
        .agenda_habits
        .iter()
        .find(|row| row["key"] == key && row["kind"] == kind);
    let mut days = BTreeSet::new();
    let start = today.checked_sub_days(Days::new(13)).unwrap_or(today);
    if let Some(row) = existing {
        if row["quietUntil"]
            .as_str()
            .and_then(|s| s.parse::<NaiveDate>().ok())
            .is_some_and(|d| today < d)
        {
            return Ok((vec![], false));
        }
        for date in row["days"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|v| v.as_str()?.parse::<NaiveDate>().ok())
        {
            if start <= date && date <= today {
                days.insert(date);
            }
        }
    }
    let changed = days.insert(today);
    while days.len() > 3 {
        days.pop_first();
    }
    if changed {
        memory.agenda_habits.retain(|row| row["key"] != key);
        memory.agenda_habits.insert(0,json!({"kind":kind,"key":key,"days":days.iter().map(ToString::to_string).collect::<Vec<_>>()}));
        memory.agenda_habits.truncate(12);
        memory.write(inbox)?;
    }
    let mut actions = Vec::new();
    if days.len() == 3 {
        actions.push((
            "设为默认查询".to_string(),
            ActionKind::Inspect,
            op(Operation::Default(kind, query.clone())),
        ));
        actions.push((
            "暂不提示".to_string(),
            ActionKind::Select,
            op(Operation::Quiet(key, today)),
        ));
    }
    Ok((actions, changed))
}

impl Operation {
    pub fn execute(&self, inbox: &mut Inbox, now: i64) -> Response {
        match self {
            Operation::Show => Ok(memory_view(inbox, now)),
            Operation::Clear => Ok(clear_preview(inbox)),
            Operation::ConfirmClear(before) => {
                if &state(inbox) != before {
                    return Err(STALE.into());
                }
                for key in MEMORY_KEYS {
                    inbox.fields.remove(key);
                }
                // A local undo archive can contain the old confirmed notes.
                inbox.fields.remove("local.ruleUndo");
                Ok(Draft::applied("已清除记忆，已收录事项和现行规则保持不变。"))
            }
            Operation::List => list(inbox),
            Operation::Manage(name) => manage(inbox, name),
            Operation::Remove(name) => remove(inbox, name),
            Operation::Forget(note) => {
                let mut memory = InstructionMemory::try_from_inbox(inbox)?;
                memory.edit_note(note, true)?;
                update(
                    inbox,
                    memory,
                    format!("忘记这条长期记忆？\n{note}"),
                    "确认忘记",
                    "已忘记这条长期记忆。",
                )
            }
            Operation::Update {
                before,
                after,
                receipt,
            } => {
                if inbox.get("rule.memory") != before {
                    return Err(STALE.into());
                }
                after.write(inbox)?;
                Ok(Draft::applied(receipt).with(
                    "查看记忆",
                    ActionKind::Inspect,
                    op(Operation::Show),
                ))
            }
            Operation::Default(kind, query) => default_preview(inbox, kind, Some(query.clone())),
            Operation::Quiet(key, today) => {
                let mut memory = InstructionMemory::try_from_inbox(inbox)?;
                let row = memory
                    .agenda_habits
                    .iter_mut()
                    .find(|r| r["key"] == *key)
                    .ok_or(STALE)?;
                row["days"] = json!([]);
                row["quietUntil"] = json!(today
                    .checked_add_days(Days::new(14))
                    .ok_or(STALE)?
                    .to_string());
                memory.write(inbox)?;
                Ok(Draft::applied("两周内不会再建议将这条查询设为默认。"))
            }
        }
    }
}
