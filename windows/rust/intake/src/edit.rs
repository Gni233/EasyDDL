//! Local edits operate on resolved evidence-backed targets, never on a fresh
//! query run during confirmation. The domain crates recheck every target.
use crate::{
    memory, syntax::*, ActionKind, Context, Draft, Effect, Inbox, ItemRef, Op, ReplyKind, Response,
    MISSING, NO_CHANGE, UNAVAILABLE,
};
use easyddl_actions::{self as actions, StatusEdit, StatusTarget};
use easyddl_dates::{self as dates, DeadlineEdit, DeadlineTarget};
use easyddl_ingest::{self as ingest, Preview};
use easyddl_reminders::{self as reminders, AgendaReminder, ReminderTarget};
use std::{collections::HashSet, sync::Arc};

const STALE_SELECTION: &str = "预览中的事项已变化，请重新查询后再操作。";
const NEED_PAIR: &str = "请先查出两条事项，或用「第一条和第三条」指定要核对的记录。";
const STALE_PAIR: &str = "这两条事项已变化，请重新核对后再确认。";
const NO_REMINDER: &str = "这条事项已变化，或暂无可用于提醒的未来时刻。请重新打开后核对。";
const NO_STATUS: &str = "这条事项已变化，或其状态由来源确定。请重新打开后核对。";
const NO_DEADLINE: &str = "记住的事项已变化或无法校正，请重新打开事项或查询后再试。";

pub(crate) enum Edit {
    Status(Vec<StatusTarget>, StatusEdit, bool),
    Reminder(Vec<ReminderTarget>, AgendaReminder),
    ChooseDeadline(DeadlineTarget, DeadlineEdit),
    Deadline(DeadlineTarget, DeadlineEdit),
    Compare(Arc<Preview>),
    Resolve(Arc<Preview>, i32),
}

fn op(edit: Edit) -> Op {
    Op::Edit(Arc::new(edit))
}

fn confirmation(text: String, ids: Vec<i64>, label: &str, edit: Edit) -> Draft {
    Draft::new(ReplyKind::Preview, text)
        .ids(ids)
        .with(label, ActionKind::Confirm, op(edit))
        .cancel("取消", "已取消，事项保持不变。")
}

fn status_preview(targets: Vec<StatusTarget>, edit: StatusEdit) -> Response {
    if targets.is_empty() {
        return Err(NO_CHANGE.into());
    }
    let mut text = format!("{} · {} 项", edit.description(), targets.len());
    for (index, row) in targets.iter().enumerate() {
        text.push_str(&format!("\n{}. {}", index + 1, one_line(&row.title, 110)));
        if let Some(due) = row.due {
            text.push_str(&format!(" · {}", when(due)));
        }
        if row.sample {
            text.push_str(" · 示例");
        }
    }
    let ids = targets.iter().map(|t| t.reference.id).collect();
    Ok(confirmation(
        text,
        ids,
        edit.description(),
        Edit::Status(targets, edit, false),
    ))
}

fn reminder_preview(targets: Vec<ReminderTarget>, edit: AgendaReminder) -> Response {
    if targets.is_empty() {
        return Err(NO_CHANGE.into());
    }
    let mut text = format!("{} · {} 项", edit.description(), targets.len());
    for (index, row) in targets.iter().enumerate() {
        let label = if row.kind == "SCHEDULE" {
            "开始"
        } else {
            "截止"
        };
        text.push_str(&format!(
            "\n{}. {} · {label} {}",
            index + 1,
            one_line(&row.title, 110),
            when(row.due)
        ));
    }
    let ids = targets.iter().map(|t| t.id).collect();
    Ok(confirmation(
        text,
        ids,
        "应用提醒",
        Edit::Reminder(targets, edit),
    ))
}

fn deadline_preview(target: DeadlineTarget, edit: DeadlineEdit) -> Response {
    if target.previous.map(|s| s.edit).unwrap_or_default() == edit {
        return Ok(Draft::answer(NO_CHANGE));
    }
    let label = if edit.day.is_none() {
        "恢复来源时间"
    } else {
        "校正截止时间"
    };
    Ok(confirmation(
        target.preview(edit),
        vec![target.id],
        label,
        Edit::Deadline(target, edit),
    ))
}

pub(crate) fn direct_deadline(inbox: &Inbox, id: i64, raw: &str, now: i64) -> Response {
    let reference = memory::checked_ref(inbox, id)?;
    let target =
        dates::deadline_target(inbox, memory::resolve(inbox, &reference)?).ok_or(NO_DEADLINE)?;
    deadline_preview(target, dates::parse_edit(raw, now)?)
}

pub(crate) fn follow_deadline(
    inbox: &Inbox,
    scope: Option<i64>,
    raw: &str,
    now: i64,
) -> Result<Option<Draft>, String> {
    let Some(request) = dates::follow_up(raw, scope.is_some())? else {
        return Ok(None);
    };
    let rows = memory::choice(inbox, &request.reference, scope, now)?;
    let edit = dates::parse_edit(&request.phrase, now)?;
    let mut targets = rows
        .into_iter()
        .filter_map(|(index, entry)| {
            let item = actions::remembered_item(inbox, &entry.reference)?;
            dates::deadline_target(inbox, item).map(|target| (index, target))
        })
        .collect::<Vec<_>>();
    if targets.is_empty() {
        return Err(NO_DEADLINE.into());
    }
    if targets.len() == 1 {
        let (_, target) = targets.remove(0);
        return deadline_preview(target, edit).map(Some);
    }
    let mut draft = Draft::new(ReplyKind::Choice, "选择要校正的事项");
    for (index, target) in targets {
        let label = format!("{index}. {}", one_line(&target.title, 30));
        draft.reply.ids.push(target.id);
        draft = draft.with(
            label,
            ActionKind::Select,
            op(Edit::ChooseDeadline(target, edit)),
        );
    }
    Ok(Some(draft.page(0)))
}

pub(crate) fn item_action(
    inbox: &Inbox,
    scope: Option<i64>,
    raw: &str,
    now: i64,
) -> Result<Option<Draft>, String> {
    let Some(action) = AgendaItemAction::read(raw, scope.is_some())? else {
        return Ok(None);
    };
    let rows = memory::choice(inbox, &action.reference, scope, now)?;
    if rows.len() != 1 {
        return Err("请指定上次查询中的一条事项。".into());
    }
    let reference = &rows[0].1.reference;
    match action.kind {
        ActionType::Status => {
            let target = actions::status_target_ref(inbox, reference).ok_or(NO_STATUS)?;
            let edit = actions::parse_item_status(&action.phrase, &target.kind)?
                .ok_or("可以说「把刚才那条标记已处理」或「把刚才那条恢复待办」。")?;
            if !edit.applies(&target) {
                return Ok(Some(Draft::answer(NO_CHANGE)));
            }
            status_preview(vec![target], edit).map(Some)
        }
        ActionType::Reminder => {
            let target =
                reminders::reminder_target_ref(inbox, reference, now).ok_or(NO_REMINDER)?;
            let edit=AgendaReminder::local_item(&action.phrase,Some(&target.kind))?
                .ok_or("可以说「刚才那条提前两小时提醒」「取消刚才那条的提醒」或「恢复刚才那条的默认提醒」。")?;
            if !edit.applies(&target) {
                return Ok(Some(Draft::answer(NO_CHANGE)));
            }
            reminder_preview(vec![target], edit).map(Some)
        }
    }
}

fn selected(inbox: &Inbox) -> Result<Vec<ItemRef>, String> {
    let selection = memory::selection(inbox)
        .filter(|s| !s.refs.is_empty())
        .ok_or(MISSING)?;
    let mut seen = HashSet::new();
    let refs = selection
        .refs
        .into_iter()
        .filter_map(|e| {
            let item = actions::remembered_item(inbox, &e.reference)?;
            seen.insert(item.id).then_some(e.reference)
        })
        .collect::<Vec<_>>();
    if refs.is_empty() {
        return Err(STALE_SELECTION.into());
    }
    Ok(refs)
}

pub(crate) fn bulk(inbox: &Inbox, raw: &str, now: i64) -> Result<Option<Draft>, String> {
    let text = normalized(raw);
    if !rx!(r"刚才查到的|刚才查的|刚查到的|上次查到的|上次查询的|查询结果中|刚才那些|上述|这批|这些|这几[项条]|那些|那几[项条]").is_match(&text){
        return Ok(None);
    }
    if let Some(edit) = actions::parse_status(raw)? {
        let rows = selected(inbox)?
            .iter()
            .filter_map(|r| actions::status_target_ref(inbox, r))
            .filter(|t| edit.applies(t))
            .collect::<Vec<_>>();
        if rows.is_empty() {
            return Err(format!(
                "上次查询的结果中没有可「{}」的事项。",
                edit.description()
            ));
        }
        return status_preview(rows, edit).map(Some);
    }
    if let Some(edit) = AgendaReminder::local(raw)? {
        let rows = selected(inbox)?
            .iter()
            .filter_map(|r| reminders::reminder_target_ref(inbox, r, now))
            .filter(|t| edit.applies(t))
            .collect::<Vec<_>>();
        if rows.is_empty() {
            return Err("上次查询的结果中没有可更新提醒的事项。".into());
        }
        return reminder_preview(rows, edit).map(Some);
    }
    if rx!(r"(?:提醒|标记|设为|改为|处理|恢复待办|待处理)").is_match(&text)
        && !crate::query::reads(&text)
    {
        return Err("请只为上次查询的结果指定一种操作。可以说「把这些事项标记为已处理」或「这些作业提前两小时提醒」。".into());
    }
    Ok(None)
}

fn check_pair(inbox: &Inbox, preview: &Preview) -> Result<(), String> {
    let current = ingest::preview(inbox, preview.first, preview.other).map_err(|_| STALE_PAIR)?;
    if current.fingerprint != preview.fingerprint {
        return Err(STALE_PAIR.into());
    }
    Ok(())
}

fn comparison(inbox: &Inbox, preview: Arc<Preview>) -> Response {
    check_pair(inbox, &preview)?;
    let first = inbox.item(preview.first).ok_or(STALE_PAIR)?;
    let other = inbox.item(preview.other).ok_or(STALE_PAIR)?;
    let mut summary = format!(
        "1. {}\n2. {}\n{}",
        one_line(&first.title, 96),
        one_line(&other.title, 96),
        preview.summary
    );
    for (label, lines) in [
        ("相同", &preview.agreements),
        ("差异", &preview.differences),
        ("冲突", &preview.conflicts),
    ] {
        if !lines.is_empty() {
            summary.push_str(&format!("\n{label} · {}", lines.join("、")));
        }
    }
    let mut draft = Draft::new(ReplyKind::Preview, summary).ids(vec![preview.first, preview.other]);
    if preview.choose {
        for index in [1, 2] {
            draft = draft.with(
                format!("合并并采用第 {index} 条设置"),
                ActionKind::Confirm,
                op(Edit::Resolve(preview.clone(), index)),
            );
        }
    } else if preview.can_merge {
        draft = draft.with(
            "确认归并",
            ActionKind::Confirm,
            op(Edit::Resolve(preview.clone(), 0)),
        );
    }
    if !preview.separate {
        draft = draft.with(
            "分别保留",
            ActionKind::Confirm,
            op(Edit::Resolve(preview.clone(), -1)),
        );
    }
    Ok(draft.cancel("取消", "已取消核对，事项保持不变。"))
}

fn pointer_id(inbox: &Inbox, text: &str, scope: Option<i64>, now: i64) -> Result<i64, String> {
    let text = text.trim();
    let r = if matches!(text, "" | "它" | "那条") {
        dates::AgendaReference {
            query: false,
            ordinal: 0,
            kind: None,
            current: scope.is_some(),
        }
    } else {
        let (r, rest) = split_pointer(text, scope.is_some())?.ok_or(NEED_PAIR)?;
        if !rest.is_empty() {
            return Err(NEED_PAIR.into());
        }
        r
    };
    let choices = memory::choice(inbox, &r, scope, now)?;
    let (_, entry) = choices.first().ok_or(NEED_PAIR)?;
    Ok(memory::resolve(inbox, &entry.reference)?.id)
}

pub(crate) fn duplicates(
    inbox: &Inbox,
    raw: &str,
    scope: Option<i64>,
    now: i64,
) -> Result<Option<Draft>, String> {
    let normalized = normalized(raw);
    let text = trim_end(&normalized);
    let text = rx!(r"^(?:请\s*)?(?:帮我\s*)?(?:把|将|比较|核对|看看|查查)?\s*").replace(text, "");
    let near = rx!(
        r"^(.*?)\s*(?:还有|有没有|有|是否有|是否存在|查找|找找)(?:其他)?(?:疑似)?重复的?(?:事项|作业|报名|记录)?(?:吗|么|呢)?$"
    );
    if let Some(m) = near.captures(&text) {
        let id = pointer_id(inbox, &m[1], scope, now)?;
        let mut list = ingest::duplicates(inbox, id);
        if list.is_empty() {
            return Ok(Some(
                Draft::answer("暂未发现疑似重复的事项。").ids(vec![id]),
            ));
        }
        if list.len() == 1 {
            return comparison(inbox, Arc::new(list.remove(0))).map(Some);
        }
        let mut draft = Draft::new(ReplyKind::Choice, "选择要与这条事项核对的记录。");
        for row in list {
            let other = inbox.item(row.other).ok_or(STALE_PAIR)?;
            draft.reply.ids.push(row.other);
            draft = draft.with(
                one_line(&other.title, 38),
                ActionKind::Inspect,
                op(Edit::Compare(Arc::new(row))),
            );
        }
        return Ok(Some(draft.page(0)));
    }
    let ending = rx!(concat!(
        r"(?:归并|合并|并成一条|分别保留|分开保留|保留为两条)(?:一下)?(?:成(?:同一|一)[条项])?$",
        r"|(?:是否重复|重复吗|一样吗|有何区别|有什么区别|为什么分开(?:保留)?|",
        r"(?:是|是不是|是否是?|算不算|属于)?\s*(?:同一个?|同一份|同一项|同一场|重复的?)(?:事项|作业|报名|资料|日程|通知|吗|么|呢)*)$"
    ));
    let pair = ending.replace(&text, "");
    let pair = pair.trim();
    let (a, b) =
        if rx!(r"^(?:这|那|刚才查到的|上次查询的)(?:两|2)[条项](?:事项|作业|报名|资料|日程)?$")
            .is_match(pair)
        {
            let selection = memory::selection(inbox)
                .filter(|s| s.refs.len() == 2)
                .ok_or(NEED_PAIR)?;
            let refs = selection.refs;
            (
                memory::resolve(inbox, &refs[0].reference)?.id,
                memory::resolve(inbox, &refs[1].reference)?.id,
            )
        } else if let Some((first, second)) = pair.split_once(['和', '与', '跟', '、']) {
            if !rx!(r"^(?:刚|这|那|上次|查询结果|第|它|我?(?:打开|看|查看))").is_match(first)
                || !rx!(r"^\s*(?:刚|这|那|上次|查询结果|第|它|我?(?:打开|看|查看))")
                    .is_match(second)
            {
                return Ok(None);
            }
            let a = pointer_id(inbox, first, scope, now);
            let b = pointer_id(inbox, second, scope, now);
            if pair == text.as_ref() && (a.is_err() || b.is_err()) {
                return Ok(None);
            }
            (a?, b?)
        } else {
            return Ok(None);
        };
    if a == b {
        return Err("请选择两条不同的事项。".into());
    }
    comparison(inbox, Arc::new(ingest::preview(inbox, a, b)?)).map(Some)
}

impl Edit {
    pub fn execute(&self, inbox: &mut Inbox, now: i64) -> Response {
        match self {
            Edit::Status(targets, edit, undo) => {
                if !actions::apply_status(inbox, targets, edit, now)? {
                    return Err(STALE_SELECTION.into());
                }
                let ids = targets.iter().map(|t| t.reference.id).collect::<Vec<_>>();
                let mut result = Draft::applied(edit.applied(ids.len())).ids(ids.clone());
                if !undo {
                    let live = targets
                        .iter()
                        .map(|t| actions::status_target_ref(inbox, &t.reference))
                        .collect::<Option<Vec<_>>>();
                    if let Some(current) = live {
                        result = result.with(
                            "撤销",
                            ActionKind::Undo,
                            op(Edit::Status(current, edit.reverse(), true)),
                        );
                    }
                }
                Ok(result.host("查看事项", Effect::Items(ids)))
            }
            Edit::Reminder(targets, edit) => {
                if !reminders::apply_reminder(inbox, targets, edit, now)? {
                    return Err(STALE_SELECTION.into());
                }
                let ids = targets.iter().map(|t| t.id).collect::<Vec<_>>();
                Ok(Draft::applied(format!("已更新 {} 项提醒。", targets.len()))
                    .ids(ids.clone())
                    .host("查看事项", Effect::Items(ids)))
            }
            Edit::ChooseDeadline(target, edit) => {
                if inbox
                    .item(target.id)
                    .and_then(|i| dates::deadline_target(inbox, i))
                    .as_ref()
                    != Some(target)
                {
                    return Err(STALE_SELECTION.into());
                }
                deadline_preview(target.clone(), *edit)
            }
            Edit::Deadline(target, edit) => {
                if !dates::apply_deadline(inbox, target, *edit, now)? {
                    return Err(STALE_SELECTION.into());
                }
                let day = dates::display(edit.date().or(target.source));
                let label = if edit.day.is_some() {
                    "已校正截止时间"
                } else {
                    "已恢复来源时间"
                };
                Ok(Draft::applied(format!("{label} · {day}"))
                    .ids(vec![target.id])
                    .host("查看事项", Effect::OpenItem(target.id))
                    .host(
                        "继续问",
                        Effect::Compose {
                            context: Context::Item(target.id),
                            text: String::new(),
                        },
                    ))
            }
            Edit::Compare(preview) => comparison(inbox, preview.clone()),
            Edit::Resolve(preview, preference) => {
                check_pair(inbox, preview)?;
                let id = ingest::resolve(inbox, preview, *preference, now)?;
                if *preference < 0 {
                    let ids = vec![preview.first, preview.other];
                    Ok(Draft::applied("已分别保留这两条事项。")
                        .ids(ids.clone())
                        .host("查看事项", Effect::Items(ids)))
                } else {
                    if inbox.item(id).is_none() {
                        return Err(UNAVAILABLE.into());
                    }
                    Ok(Draft::applied("已归并为一条事项。")
                        .ids(vec![id])
                        .host("查看事项", Effect::OpenItem(id)))
                }
            }
        }
    }
}
