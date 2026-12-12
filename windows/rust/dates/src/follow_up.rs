use super::edit::{CHANGE, ORIGINAL};
use super::parser::{normalize, number};
use super::{DeadlineTarget, DAY_MS};
use std::collections::HashSet;

const OPENED: &str = r"(?:(?:刚才|刚刚|刚|上次)(?:我)?(?:打开|查看|看)过?的?|(?:我)?(?:打开|查看|看)(?:过的?|的))(?:(?:那|这)(?:一)?[条项]|事项)?|(?:刚才|刚刚)的?(?:那|这)(?:一)?[条项]|这(?:一)?[条项]";
const QUERY: &str =
    r"(?:(?:刚才|刚刚|刚|上次)查(?:到)?的|(?:上次|刚才)查询的|查询结果(?:中|里)的?)";
const ORDINAL: &str =
    r"[0-9]{1,3}|[一二两三四五六七八九]|[一二两三四五六七八九]?十[一二三四五六七八九]?";
const KIND: &str = r"(?:事项|作业|报名|资料|日程)?";
const POLITE: &str = r"(?:请\s*)?(?:帮我\s*)?";
const UNAVAILABLE: &str = "记住的事项已变化或无法校正，请重新打开事项或查询后再试。";
pub const CHOOSE: &str = "选择要校正的事项";

fn pointer() -> String {
    let order = format!(r"第(?:{ORDINAL})[条项个]");
    format!(r"(?:{QUERY}\s*(?:{order}|(?:那|这)(?:一)?[条项])?|{order}|{OPENED}){KIND}")
}

fn current_pointer() -> String {
    format!(r"(?:它|(?:刚才|刚刚)?[这那](?:一)?[条项]{KIND})")
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AgendaReference {
    pub query: bool,
    /// One-based position in the last result. Zero means let the user choose.
    pub ordinal: usize,
    pub kind: Option<String>,
    pub current: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeadlineFollowUp {
    pub reference: AgendaReference,
    pub phrase: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DeadlineChoices {
    pub choices: Vec<(usize, DeadlineTarget)>,
    pub choose: bool,
}

fn named_kind(reference: &str) -> Option<String> {
    [
        ("作业", "HOMEWORK"),
        ("报名", "EVENT"),
        ("资料", "REFERENCE"),
        ("日程", "SCHEDULE"),
    ]
    .into_iter()
    .find(|(word, _)| reference.ends_with(word))
    .map(|(_, k)| k.to_owned())
}

impl AgendaReference {
    fn parse(reference: &str, conversation: bool) -> Result<Self, String> {
        let kind = named_kind(reference);
        let current =
            conversation && pattern!(format!("^{}$", current_pointer())).is_match(reference);
        let query = !current && pattern!(format!("^(?:{QUERY}|第)")).is_match(reference);
        let ordinal = match pattern!(format!("第({ORDINAL})[条项个]")).captures(reference) {
            Some(c) => number(&c[1])
                .filter(|n| *n > 0)
                .ok_or("查询序号从第一条开始。")? as usize,
            None => 0,
        };
        Ok(Self {
            query,
            ordinal,
            kind,
            current,
        })
    }

    /// Resolve through the caller's stable evidence references, so an ordinal is
    /// never treated as an index in the current, possibly reordered inbox.
    pub fn resolve<T>(
        &self,
        scope: Option<&T>,
        opened: Option<(&T, i64)>,
        previous: &[T],
        now: i64,
        mut find: impl FnMut(&T) -> Option<DeadlineTarget>,
    ) -> Result<DeadlineChoices, String> {
        let matches = |t: &DeadlineTarget| self.kind.as_ref().is_none_or(|k| k == &t.kind);
        let (reference, position) = if self.current {
            (scope.ok_or(UNAVAILABLE)?, 0)
        } else if !self.query {
            let (reference, _) = opened
                .filter(|(_, at)| *at > 0 && *at <= now && now - at < DAY_MS)
                .ok_or("请先打开要操作的事项，再回到「汇入」。")?;
            (reference, 0)
        } else if previous.is_empty() {
            return Err("请先查出要操作的事项，再点「继续问」。".into());
        } else if self.ordinal > 0 {
            let target = previous
                .get(self.ordinal - 1)
                .ok_or_else(|| format!("上次查询只有 {} 项，请核对序号。", previous.len()))?;
            (target, self.ordinal)
        } else if previous.len() == 1 {
            (&previous[0], 1)
        } else {
            let mut used = HashSet::new();
            let choices: Vec<_> = previous
                .iter()
                .enumerate()
                .filter_map(|(n, reference)| {
                    let target = find(reference).filter(matches)?;
                    used.insert(target.id).then_some((n + 1, target))
                })
                .collect();
            if choices.is_empty() {
                return Err(UNAVAILABLE.into());
            }
            return Ok(DeadlineChoices {
                choices,
                choose: true,
            });
        };
        let target = find(reference).filter(matches).ok_or(UNAVAILABLE)?;
        Ok(DeadlineChoices {
            choices: vec![(position, target)],
            choose: false,
        })
    }
}

/// A user's own words must ask for a change before an agent can propose one.
pub fn requested(raw: &str) -> bool {
    let text = normalize(raw);
    if text.is_empty() || pattern!(r"几号|几点|什么时候|哪天|哪一天|多久|多少|哪个|哪条|哪项|是不是|是否|是什么|什么|了吗|了没|没有[。!?]*$").is_match(&text) {
        return false;
    }
    pattern!(format!(r"{CHANGE}|调到|调至|改至|定到|定为|挪至|顺延到|顺延至|延到|延至|提前至|推迟至|改期到|改期至|推到|推至|改去|挪去|(?:恢复|使用){ORIGINAL}")).is_match(&text)
}

fn request(
    reference: AgendaReference,
    operation: &str,
    value: &str,
) -> Result<Option<DeadlineFollowUp>, String> {
    if value.trim().is_empty() {
        return Err("请输入新的截止日期或说「恢复来源时间」。".into());
    }
    if pattern!(r"[,，。;；、!?？！\r\n]|并|同时|顺便|然后|再把|再给|另外").is_match(value)
    {
        return Err("请一次校正一条事项的截止时间。".into());
    }
    Ok(Some(DeadlineFollowUp {
        reference,
        phrase: format!("{operation}{value}"),
    }))
}

fn current_phrase(raw: &str) -> (AgendaReference, String) {
    let raw = if pattern!(r"^那一?[条项]").is_match(raw) {
        raw
    } else {
        pattern!(r"^(?:那么|那就|那)\s*")
            .find(raw)
            .map_or(raw, |prefix| &raw[prefix.end()..])
    };
    let text = pattern!(format!("^{POLITE}")).replace(raw, "");
    let mut kind = None;
    let mut phrase = text.to_string();
    let object = pattern!(format!(
        r"^(?:把|将|给|让)?\s*({})\s*的?\s*",
        current_pointer()
    ));
    let restore = pattern!(format!(r"^(恢复|使用)\s*({})\s*的?\s*", current_pointer()));
    if let Some(c) = object.captures(&text) {
        kind = named_kind(&c[1]);
        phrase = text[c[0].len()..].to_owned();
    } else if let Some(c) = restore.captures(&text) {
        kind = named_kind(&c[2]);
        phrase = format!("{}{}", &c[1], &text[c[0].len()..]);
    }
    (
        AgendaReference {
            query: false,
            ordinal: 0,
            kind,
            current: true,
        },
        phrase,
    )
}

pub fn follow_up(raw: &str, in_conversation: bool) -> Result<Option<DeadlineFollowUp>, String> {
    let text = normalize(raw);
    let text = text.strip_suffix(['。', '!']).unwrap_or(&text).trim_end();
    let restore = pattern!(format!(
        r"^{POLITE}(?:恢复|使用)\s*({})\s*的?{ORIGINAL}\s*[。!]?$",
        pointer()
    ));
    if let Some(c) = restore.captures(text) {
        return Ok(Some(DeadlineFollowUp {
            reference: AgendaReference::parse(&c[1], in_conversation)?,
            phrase: "恢复来源时间".into(),
        }));
    }
    let set = pattern!(format!(
        r"^{POLITE}(?:把|将|给)?\s*({})\s*的?\s*((?:截止(?:时间|日期)?\s*)?{CHANGE}|恢复|使用)\s*(.*)$",
        pointer()
    ));
    if let Some(c) = set.captures(text) {
        if matches!(&c[2], "恢复" | "使用") && !pattern!(format!("^{ORIGINAL}")).is_match(&c[3])
        {
            return Ok(None);
        }
        return request(
            AgendaReference::parse(&c[1], in_conversation)?,
            &c[2],
            &c[3],
        );
    }
    if in_conversation {
        let (reference, phrase) = current_phrase(text);
        if pattern!(format!(r"^(?:恢复|使用)\s*{ORIGINAL}$")).is_match(&phrase) {
            return Ok(Some(DeadlineFollowUp {
                reference,
                phrase: "恢复来源时间".into(),
            }));
        }
        let change = pattern!(format!(
            r"^(?:(?:把|将)?\s*截止(?:时间|日期)?\s*)?({CHANGE})\s*(.*)$"
        ));
        if let Some(c) = change.captures(&phrase) {
            return request(reference, &c[1], &c[2]);
        }
    }
    Ok(None)
}
