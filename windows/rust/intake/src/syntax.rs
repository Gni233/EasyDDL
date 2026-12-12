use chrono::{DateTime, Local, NaiveDate};
use easyddl_dates::AgendaReference;
use easyddl_reminders::AgendaReminder;
use unicode_normalization::UnicodeNormalization;

/// All patterns are literal program data. User input is never interpolated.
macro_rules! rx {
    ($source:expr) => {{
        static REGEX: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
            regex::Regex::new($source).expect("invalid built-in intake pattern")
        });
        &*REGEX
    }};
}

pub(crate) fn normalized(raw: &str) -> String {
    raw.nfkc().collect::<String>().trim().to_lowercase()
}

pub(crate) fn short(raw: &str, count: usize) -> String {
    let text = raw.trim();
    let Some((at, _)) = text.char_indices().nth(count) else {
        return text.into();
    };
    format!("{}…", &text[..at])
}

pub(crate) fn one_line(raw: &str, count: usize) -> String {
    short(&raw.split_whitespace().collect::<Vec<_>>().join(" "), count)
}

pub(crate) fn unquote(raw: &str) -> &str {
    let text = raw.trim();
    for (left, right) in [
        ('「', '」'),
        ('『', '』'),
        ('“', '”'),
        ('"', '"'),
        ('《', '》'),
        ('【', '】'),
        ('‘', '’'),
        ('\'', '\''),
    ] {
        if let Some(body) = text.strip_prefix(left).and_then(|s| s.strip_suffix(right)) {
            return body.trim();
        }
    }
    text
}

pub(crate) fn trim_end(raw: &str) -> &str {
    raw.trim()
        .trim_end_matches(['。', '！', '？', '!', '?', '；', ';'])
        .trim_end()
}

pub(crate) fn day(ms: i64) -> Option<NaiveDate> {
    DateTime::from_timestamp_millis(ms).and_then(|utc| {
        let local = utc.with_timezone(&Local);
        utc.naive_utc()
            .checked_add_offset(*local.offset())
            .map(|d| d.date())
    })
}

pub(crate) fn when(ms: i64) -> String {
    if ms <= 0 {
        return "暂无记录".into();
    }
    DateTime::from_timestamp_millis(ms)
        .and_then(|utc| {
            utc.naive_utc()
                .checked_add_offset(*utc.with_timezone(&Local).offset())
        })
        .map(|date| date.format("%Y-%m-%d %H:%M").to_string())
        .unwrap_or_else(|| "时间未知".into())
}

pub(crate) fn kind_name(value: &str) -> &str {
    match value {
        "HOMEWORK" => "作业",
        "EVENT" => "报名",
        "REFERENCE" => "资料",
        "SCHEDULE" => "日程",
        "OTHER" => "其他",
        _ => "事项",
    }
}

pub(crate) fn source_name(value: &str) -> &str {
    match value {
        "WECHAT" => "微信",
        "QQ" => "QQ",
        "CHAOXING" | "UCAS" => "国科大在线",
        "IMPORT" => "手动导入",
        "WEB" => "网页",
        "APP" => "应用通知",
        "NOTIFICATIONS" => "系统通知",
        "COURSES" => "课程平台",
        "CALENDAR" => "订阅日历",
        other => other,
    }
}

pub(crate) fn named_kind(word: &str) -> Option<String> {
    [
        ("作业", "HOMEWORK"),
        ("报名", "EVENT"),
        ("资料", "REFERENCE"),
        ("日程", "SCHEDULE"),
        ("其他", "OTHER"),
    ]
    .into_iter()
    .find_map(|(word_end, kind)| word.ends_with(word_end).then(|| kind.to_string()))
}

pub(crate) fn number(text: &str) -> usize {
    if let Ok(n) = text.parse::<usize>() {
        return n;
    }
    fn digit(input: &str) -> usize {
        if input == "两" {
            return 2;
        }
        "零一二三四五六七八九"
            .chars()
            .position(|x| input.starts_with(x))
            .unwrap_or(0)
    }
    if let Some((tens, ones)) = text.split_once('十') {
        return (if tens.is_empty() { 1 } else { digit(tens) }) * 10 + digit(ones);
    }
    digit(text)
}

pub(crate) fn reference(text: &str, scoped: bool) -> Result<AgendaReference, String> {
    let kind = named_kind(text);
    let current = scoped
        && rx!(r"^(?:它|(?:刚才|刚刚)?[这那]一?[条项])(?:事项|作业|报名|资料|日程)?$")
            .is_match(text);
    let order = rx!(r"第([0-9]{1,3}|[一二两三四五六七八九十]{1,3})[条项个]").captures(text);
    let mut ordinal = 0;
    if let Some(m) = order {
        ordinal = number(&m[1]);
        if ordinal == 0 {
            return Err("查询序号从第一条开始。".into());
        }
    }
    let query = ordinal > 0 || rx!(r"^(?:(?:刚才|刚刚|刚|上次)查|查询结果)").is_match(text);
    Ok(AgendaReference {
        query,
        ordinal,
        kind,
        current,
    })
}

/// Strip exactly one item reference. A plural phrase must remain available to
/// batch parsers and can never silently fall back to the last opened item.
pub(crate) fn split_pointer(
    text: &str,
    scoped: bool,
) -> Result<Option<(AgendaReference, &str)>, String> {
    let base = rx!(concat!(
        r"^((?:(?:(?:刚才|刚刚|刚|上次)查(?:到)?的|(?:上次|刚才)查询的|查询结果(?:中|里)的?)\s*",
        r"(?:第(?:[0-9]{1,3}|[一二两三四五六七八九十]{1,3})[条项个]|[那这]一?[条项])",
        r"|第(?:[0-9]{1,3}|[一二两三四五六七八九十]{1,3})[条项个]",
        r"|(?:(?:刚才|刚刚|刚|上次)我?(?:打开|查看|看)过?的?|我?(?:打开|查看|看)(?:过的?|的))",
        r"(?:[那这]一?[条项]|事项)?|(?:刚才|刚刚)的?[那这]一?[条项]|这一?[条项])",
        r"(?:事项|作业|报名|资料|日程)?)\s*的?\s*"
    ));
    let matched = base.captures(text).or_else(|| {
        scoped
            .then(|| {
                rx!(r"^((?:它|那一?[条项])(?:事项|作业|报名|资料|日程)?)\s*的?\s*").captures(text)
            })
            .flatten()
    });
    let Some(m) = matched else { return Ok(None) };
    let after = m.get(0).map_or(0, |s| s.end());
    Ok(Some((reference(&m[1], scoped)?, &text[after..])))
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ActionType {
    Reminder,
    Status,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AgendaItemAction {
    pub reference: AgendaReference,
    pub kind: ActionType,
    pub phrase: String,
}

impl AgendaItemAction {
    pub fn read(raw: &str, in_conversation: bool) -> Result<Option<Self>, String> {
        let normalized = normalized(raw);
        let mut text = trim_end(&normalized);
        if in_conversation {
            if let Some(rest) = text
                .strip_prefix("那么")
                .or_else(|| text.strip_prefix("那就"))
            {
                text = rest.trim_start();
            } else if let Some(rest) = text
                .strip_prefix('那')
                .filter(|s| !s.starts_with(['一', '条', '项']))
            {
                text = rest.trim_start();
            }
        }
        let pre = rx!(r"^(?:请\s*)?(?:帮我\s*)?(?:把|将|给|让)?\s*")
            .find(text)
            .map_or(0, |s| s.end());
        text = &text[pre..];
        let operation = ["关闭", "取消", "恢复"]
            .into_iter()
            .find(|v| text.starts_with(v))
            .unwrap_or("");
        let subject = text[operation.len()..].trim_start();
        let (reference, phrase) = match split_pointer(subject, in_conversation)? {
            Some((reference, rest)) => (reference, format!("{operation}{rest}")),
            None if in_conversation => {
                if !operation.is_empty()&&!rx!(r"^(?:(?:关闭|取消)(?:截止)?提醒|恢复(?:(?:默认|原来的?)提醒|(?:为|成|回|到)?(?:待办|待处理)))").is_match(text){
                    return Ok(None);
                }
                (
                    AgendaReference {
                        query: false,
                        ordinal: 0,
                        kind: None,
                        current: true,
                    },
                    text.into(),
                )
            }
            _ => return Ok(None),
        };
        let reminder = AgendaReminder::item_cue(&phrase);
        let status=rx!(concat!(
            r"^(?:(?:标记|标|设|改)(?:为|成)?(?:已处理|已完成|完成)|(?:移|挪|归)(?:入|到)(?:已处理|已完成)",
            r"|(?:恢复|改|设|标记|标)(?:为|成|回|到)?(?:待处理|待办)|(?:移|放|列)(?:回|到|入)待办",
            r"|(?:归|收|放|挪)(?:到|进|入)已处理|我已处理|已处理完)"
        )).is_match(&phrase);
        if !reminder && !status {
            return Ok(None);
        }
        if reminder && status
            || rx!(r"[,，。;；、!?？！\r\n]|并|同时|顺便|然后|再把|再给|另外").is_match(&phrase)
        {
            return Err("请一次为一条事项提出一种操作。".into());
        }
        Ok(Some(Self {
            reference,
            kind: if reminder {
                ActionType::Reminder
            } else {
                ActionType::Status
            },
            phrase,
        }))
    }
}
