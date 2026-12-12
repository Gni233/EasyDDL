//! Narrow intent recognition for AgendaStatus. Only an explicit local review
//! command produces a proposal. A recognized proposal never writes the inbox.
use crate::{normalized, StatusEdit};
use regex::Regex;
use serde_json::Value;
use std::sync::LazyLock;

const REFERENCE: &str = r"(?:刚才查到的|刚才查的|刚查到的|上次查到的|上次查询的|查询结果中的?|刚才那些|上述|这批|这些|这几[项条]|那些|那几[项条])";
const ITEMS: &str = r"(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办|事项|作业|报名|资料|日程|结果|通知|提醒|任务|项目)*";
const COMPLETE: &str =
    r"(?:(?:标记|标|设|改)(?:为|成)?(?:已处理|已完成|完成)|(?:移|挪|归)(?:入|到)(?:已处理|已完成))";
const RESTORE: &str =
    r"(?:(?:恢复|改|设|标记|标)(?:为|成|回|到)?(?:待处理|待办)|(?:移|放|列)(?:回|到|入)待办)";
const ENDING: &str = r"(?:吧|一下)?[。！!？?]*$";
const ITEM_UNKNOWN: &str = "可以说「把刚才那条标记已处理」或「把刚才那条恢复待办」。";
const UNKNOWN: &str = "可以说「把这些事项标记为已处理」或「把这些事项恢复为待办」。";
const NARROW_ERROR: &str = "请先查出这一部分事项，再确认批量处理。";

static BATCH: LazyLock<Regex> = LazyLock::new(|| {
    let object = format!(r"{REFERENCE}\s*{ITEMS}");
    Regex::new(&format!(r"^(?:请\s*)?(?:帮我\s*)?(?:(?:只|仅)?(?:把|将)?\s*{object}\s*(?:都|全部)?\s*(?:({COMPLETE})|{RESTORE})|恢复{object}\s*(?:为|成)?(?:待办|待处理)){ENDING}"))
        .expect("status batch pattern")
});
static ITEM: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(
        r"^(?:({COMPLETE}|我已处理|已处理完)|{RESTORE}){ENDING}"
    ))
    .expect("status item pattern")
});
static POINTER: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(REFERENCE).expect("status pointer pattern"));
static KIND: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(r"{REFERENCE}(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办)*\s*(作业|报名|资料|日程)")).expect("status kind pattern")
});
static CUE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(r"{COMPLETE}|{RESTORE}|(?:归|收|放|挪)(?:到|进|入)已处理|恢复[^。！!？?，,]{{0,30}}(?:待办|待处理)|我已处理|已处理完")).expect("status cue pattern")
});
static NEGATIVE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"别|不要|不用|无需|不必|暂不|不能|不准|不可以|不需要|禁止|先不|不想|莫要|不是|并非|没有|尚未|还没|未曾|取消操作|不再|不应|不许",
    )
    .expect("status negative pattern")
});
static NARROW: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?:第|最前面|前|最后)[0-9一二两三四五六七八九十]+(?:项|条|个)|标题(?:里|含|包含)|关键词(?:为|是)").expect("status scope pattern")
});

fn named_kind(text: &str) -> Option<String> {
    let kind = KIND.captures(text)?.get(1)?.as_str();
    Some(
        match kind {
            "作业" => "HOMEWORK",
            "报名" => "EVENT",
            "日程" => "SCHEDULE",
            _ => "REFERENCE",
        }
        .to_owned(),
    )
}

fn valid_kind(kind: &str) -> bool {
    matches!(
        kind,
        "HOMEWORK" | "EVENT" | "SCHEDULE" | "REFERENCE" | "OTHER"
    )
}

fn multiple_kinds(text: &str) -> bool {
    ["作业", "报名", "资料", "日程"]
        .iter()
        .filter(|name| text.contains(**name))
        .nth(1)
        .is_some()
}

fn make_edit(done: bool, kind: Option<&str>) -> Result<StatusEdit, String> {
    let kind = kind.filter(|s| !s.is_empty());
    if kind.is_some_and(|kind| !valid_kind(kind)) {
        return Err("无法核对事项类型。".into());
    }
    Ok(StatusEdit {
        done,
        kind: kind.map(str::to_owned),
    })
}

pub fn parse_status(raw: &str) -> Result<Option<StatusEdit>, String> {
    let text = normalized(raw);
    if !POINTER.is_match(&text) {
        return Ok(None);
    }
    if let Some(captures) = BATCH.captures(&text) {
        if multiple_kinds(&text) {
            return Err(NARROW_ERROR.into());
        }
        return Ok(Some(StatusEdit {
            done: captures.get(1).is_some(),
            kind: named_kind(&text),
        }));
    }
    if !CUE.is_match(&text) {
        return Ok(None);
    }
    if NARROW.is_match(&text) {
        return Err(NARROW_ERROR.into());
    }
    Err(UNKNOWN.into())
}

/// The reference has already been resolved by the conversation layer. The
/// string argument is the remaining verb phrase, not an arbitrary selection.
pub fn parse_item_status(raw: &str, kind: &str) -> Result<Option<StatusEdit>, String> {
    let text = normalized(raw);
    if let Some(captures) = ITEM.captures(&text) {
        return make_edit(captures.get(1).is_some(), Some(kind)).map(Some);
    }
    if CUE.is_match(&text) {
        return Err(ITEM_UNKNOWN.into());
    }
    Ok(None)
}

/// Accept just a single action from a model. IDs and kinds always come from
/// the local selection. Extra fields, mixed actions and negations fail closed.
pub fn status_from_model(
    raw: &str,
    kind: Option<&str>,
    response: &Value,
) -> Result<StatusEdit, String> {
    static UNSUPPORTED: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"删除|移除|提交|代交|发给|发送|帮我报名|代报名|设置提醒|修改提醒|取消提醒|改截止|改时间|修改规则|然后|顺便|同时|并且|再把|再将|[，,；;。]\s*(?:把|将|改|设|标|恢复|撤销|取消)|哪些|哪几|什么时候|谁把|为什么|怎么会|如何|是否|是不是|有没有|了吗|能否查询|如果|假如"
    ).expect("unsafe status pattern")
    });
    static DIRECTION: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?:标记?|改|设|恢复|放|移|挪|归|收|列)(?:一下|置|记)?(?:为|成|进|入|到|回)?\s*(?:已处理|已完成|完成|待办|待处理)|我已处理|已处理完").expect("status direction pattern")
    });
    let text = normalized(raw);
    if text.is_empty() || NEGATIVE.is_match(&text) || UNSUPPORTED.is_match(&text) {
        return Err(UNKNOWN.into());
    }
    if multiple_kinds(&text) || NARROW.is_match(&text) && POINTER.is_match(&text) {
        return Err(NARROW_ERROR.into());
    }
    let object = response
        .as_object()
        .filter(|o| o.len() == 1)
        .ok_or_else(|| UNKNOWN.to_owned())?;
    let done = match object.get("operation").and_then(Value::as_str) {
        Some("COMPLETE") => true,
        Some("RESTORE") => false,
        _ => return Err(UNKNOWN.into()),
    };
    let complete = text.contains("完成") || text.contains("已处理") || text.contains("处理完");
    let restore = text.contains("待办") || text.contains("待处理");
    let local = parse_status(&text)
        .ok()
        .flatten()
        .or_else(|| parse_item_status(&text, kind.unwrap_or("")).ok().flatten());
    if let Some(edit) = local {
        if done != edit.done {
            return Err(UNKNOWN.into());
        }
    } else if complete == restore
        || complete != done
        || !CUE.is_match(&text) && !DIRECTION.is_match(&text)
    {
        return Err(UNKNOWN.into());
    }
    let named = named_kind(&text);
    if let (Some(requested), Some(selected)) = (named.as_deref(), kind.filter(|s| !s.is_empty())) {
        if requested != selected {
            return Err("指定的事项类型与预览不一致。".into());
        }
    }
    make_edit(done, named.as_deref().or(kind))
}
