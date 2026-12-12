//! Parsing and guarded edits for a single item or a prior query selection.
//! Target resolution stays local. A parsed model reply may supply only minutes.

use crate::schedule::{target_date, MAX_MINUTES};
use easyddl_actions::{item_ref, remembered_item, ItemRef};
use easyddl_dates::DeadlineResolver;
use easyddl_domain::{Inbox, Item};
use easyddl_rules::{describe_reminders, normalize};
use regex::Regex;
use serde::Deserialize;
use std::collections::HashSet;
use std::sync::LazyLock;

const RANGE_ERROR: &str = "可设置的截止提醒范围是提前 1 分钟至 7 天。";
const MODEL_ERROR: &str = "模型返回的提醒时间无效。";
const OBJECT: &str = r"(?:刚才查到的|刚才查的|刚查到的|上次查到的|上次查询的|查询结果中的?|刚才那些|上述|这批|这些|这几[项条]|那些|那几[项条])";
const ITEMS: &str = r"(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办|事项|作业|报名|资料|日程|结果|通知|提醒|任务|项目)*";
const DURATION: &str = r"(?:截止(?:时间)?前|到期前|提前)\s*(半|[0-9]{1,5}|[一二两三四五六七八九十]{1,3})\s*(?:个)?(小时|分钟|天|日)\s*提醒(?:我)?";

macro_rules! pattern {
    ($source:expr) => {{
        static RE: LazyLock<Regex> =
            LazyLock::new(|| Regex::new(&$source).expect("valid built-in reminder pattern"));
        &*RE
    }};
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AgendaReminder {
    /// None restores rules, Some(0) mutes, a positive value overrides the lead.
    pub minutes: Option<i32>,
    /// The named item kind for a scoped edit, or None for the whole selection.
    pub kind: Option<String>,
}

impl AgendaReminder {
    pub fn new(minutes: Option<i32>, kind: Option<String>) -> Result<Self, String> {
        if minutes.is_some_and(|m| !(0..=MAX_MINUTES).contains(&m)) {
            return Err(RANGE_ERROR.into());
        }
        Ok(Self { minutes, kind })
    }

    pub fn description(&self) -> String {
        match self.minutes {
            None => "恢复按现行规则计算提醒".into(),
            Some(minutes) => describe_reminders(&[minutes]),
        }
    }

    pub fn applies(&self, target: &ReminderTarget) -> bool {
        self.kind.as_ref().is_none_or(|kind| *kind == target.kind)
            && target.previous != self.minutes
    }

    /// Detect a reference to the last query while leaving read-only queries,
    /// general rules and source intake to their respective handlers.
    pub fn refers(text: &str) -> bool {
        let text = normalize(text);
        if !text.contains("提醒")
            || !pattern!(OBJECT).is_match(&text)
            || pattern!(r"^(?:请|帮我|我想)?\s*(?:汇入|收录|只收|收(?:集|取)?|跟进|停止汇入|再收)")
                .is_match(&text)
        {
            return false;
        }
        let plain = pattern!(r#"「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*""#).replace_all(&text, " ");
        if pattern!(r"^\s*(?:(?:请|帮我|我想)\s*)?(?:把|将|汇入|收录|只收|停止|暂停|开启|关闭|设置|修改|调整|删除)").is_match(&plain) {
            return true;
        }
        !pattern!(r"^\s*(?:请|帮我|我想|现在)?\s*(?:查(?:一下|一查|查|看)|看看|列出|给我看|查看)|有哪些|有哪几|还有什么|有什么|有啥|有没有|还有多少|有多少|有几(?:条|项|个)|还剩(?:哪些|多少)|发生了什么").is_match(&plain)
            && !(plain.contains("哪些") && pattern!(r"改期|延期|推迟|取消|重新开放|恢复|日历缺席|从日历移除").is_match(&plain))
    }

    /// Single-item cue after the caller has removed and bound its pointer.
    pub fn item_cue(phrase: &str) -> bool {
        pattern!(r"^(?:提前|截止(?:时间)?前|到期前|(?:关闭|取消)(?:截止)?|恢复(?:默认|原来的?)|(?:不要|不用|别)(?:再)?)\s*[^。！？!?]{0,50}提醒")
            .is_match(&normalize(phrase))
    }

    /// Parse a change to the last query. This cannot create a persistent rule.
    pub fn local(text: &str) -> Result<Option<Self>, String> {
        let phrase = normalize(text);
        let kind = named_kind(&phrase).map(str::to_owned);
        let reset = pattern!(format!(
            r"^(?:请|帮我)?\s*恢复{OBJECT}{ITEMS}的?默认提醒[。！!？?]*$"
        ));
        let mute = pattern!(format!(
            r"^(?:请|帮我)?\s*(?:(?:关闭|取消){OBJECT}{ITEMS}的?(?:截止)?提醒|{OBJECT}{ITEMS}(?:不要|不用|别)(?:再)?提醒(?:我)?)[。！!？?]*$"
        ));
        if reset.is_match(&phrase) {
            return Self::new(None, kind).map(Some);
        }
        if mute.is_match(&phrase) {
            return Self::new(Some(0), kind).map(Some);
        }
        let lead = pattern!(format!(
            r"^(?:请|帮我)?\s*(?:给|把|让|只给)?\s*{OBJECT}{ITEMS}\s*{DURATION}[。！!？?]*$"
        ));
        parse_lead(lead, &phrase, kind)
    }

    pub fn local_item(phrase: &str, kind: Option<&str>) -> Result<Option<Self>, String> {
        let phrase = normalize(phrase);
        let phrase = phrase.trim_end_matches(['。', '!', '?']).trim_end();
        let kind = kind.map(str::to_owned);
        if pattern!(r"^恢复(?:默认|原来的?)提醒(?:吧|一下)?$").is_match(phrase) {
            return Self::new(None, kind).map(Some);
        }
        if pattern!(
            r"^(?:(?:关闭|取消)(?:截止)?提醒|(?:不要|不用|别)(?:再)?提醒(?:我)?)(?:吧|一下)?$"
        )
        .is_match(phrase)
        {
            return Self::new(Some(0), kind).map(Some);
        }
        parse_lead(pattern!(format!(r"^{DURATION}(?:吧|一下)?$")), phrase, kind)
    }

    /// Parse exactly one "minutes" field. Do not accept item ids, additional
    /// operations, duplicates, omitted fields, fractional minutes or strings.
    pub fn parse_model(raw: &str, kind: Option<&str>) -> Result<Self, String> {
        #[derive(Deserialize)]
        #[serde(deny_unknown_fields)]
        struct Proposal {
            minutes: serde_json::Value,
        }
        if !raw.trim_start().starts_with('{') {
            return Err(MODEL_ERROR.into());
        }
        let proposal = serde_json::from_str::<Proposal>(raw).map_err(|_| MODEL_ERROR.to_owned())?;
        let minutes = if proposal.minutes.is_null() {
            None
        } else {
            let value = proposal
                .minutes
                .as_f64()
                .ok_or_else(|| MODEL_ERROR.to_owned())?;
            if value.fract() != 0.0 || !(0.0..=f64::from(MAX_MINUTES)).contains(&value) {
                return Err(MODEL_ERROR.into());
            }
            Some(value as i32)
        };
        Self::new(minutes, kind.map(str::to_owned))
    }
}

fn named_kind(text: &str) -> Option<&'static str> {
    let named = pattern!(format!(
        r"{OBJECT}(?:的|所有|每一[项条]|每[项条]|已处理|已完成|待处理|待办)*\s*(作业|报名|资料|日程)"
    ));
    match named.captures(text)?.get(1)?.as_str() {
        "作业" => Some("HOMEWORK"),
        "报名" => Some("EVENT"),
        "资料" => Some("REFERENCE"),
        "日程" => Some("SCHEDULE"),
        _ => None,
    }
}

fn number(text: &str) -> Option<i32> {
    if let Ok(value) = text.parse() {
        return Some(value);
    }
    let digit = |s| match s {
        "一" => Some(1),
        "二" | "两" => Some(2),
        "三" => Some(3),
        "四" => Some(4),
        "五" => Some(5),
        "六" => Some(6),
        "七" => Some(7),
        "八" => Some(8),
        "九" => Some(9),
        _ => None,
    };
    if let Some((tens, units)) = text.split_once('十') {
        let tens = if tens.is_empty() { 1 } else { digit(tens)? };
        let units = if units.is_empty() { 0 } else { digit(units)? };
        Some(tens * 10 + units)
    } else {
        digit(text)
    }
}

fn parse_lead(
    re: &Regex,
    phrase: &str,
    kind: Option<String>,
) -> Result<Option<AgendaReminder>, String> {
    let Some((_, [amount, unit])) = re.captures(phrase).map(|matched| matched.extract()) else {
        return Ok(None);
    };
    let minutes = if amount == "半" {
        if unit != "小时" {
            return Ok(None);
        }
        30
    } else {
        let Some(value) = number(amount) else {
            return Ok(None);
        };
        let scale = match unit {
            "小时" => 60,
            "分钟" => 1,
            _ => 1440,
        };
        value * scale
    };
    if minutes == 0 {
        return Err("关闭提醒可以说「取消这些事项的提醒」。".into());
    }
    AgendaReminder::new(Some(minutes), kind).map(Some)
}

/// Evidence, deadline and previous setting form a compare-before-commit
/// snapshot. Do not accept targets reconstructed from model arguments.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReminderTarget {
    pub id: i64,
    pub evidence_key: String,
    pub due: i64,
    pub previous: Option<i32>,
    pub title: String,
    pub kind: String,
}

impl ReminderTarget {
    pub fn reference(&self) -> ItemRef {
        ItemRef {
            id: self.id,
            key: self.evidence_key.clone(),
        }
    }
}

pub fn reminder_target(inbox: &Inbox, item: &Item, now: i64) -> Option<ReminderTarget> {
    reminder_target_ref(inbox, &item_ref(inbox, item.id)?, now)
}

pub fn reminder_target_ref(inbox: &Inbox, reference: &ItemRef, now: i64) -> Option<ReminderTarget> {
    project(inbox, &DeadlineResolver::from_inbox(inbox), reference, now)
}

fn project(
    inbox: &Inbox,
    resolver: &DeadlineResolver,
    reference: &ItemRef,
    now: i64,
) -> Option<ReminderTarget> {
    let item = remembered_item(inbox, reference)?;
    let due = target_date(resolver, item, now)?.exact_time()?;
    Some(ReminderTarget {
        id: item.id,
        evidence_key: reference.key.clone(),
        due,
        previous: item.reminder_override,
        title: item.title.clone(),
        kind: item.kind.clone(),
    })
}

/// Validate every preview before making the first mutation. Returns false if
/// anything changed, including an item becoming ineligible as time passed.
pub fn apply_reminder(
    inbox: &mut Inbox,
    targets: &[ReminderTarget],
    edit: &AgendaReminder,
    now: i64,
) -> Result<bool, String> {
    AgendaReminder::new(edit.minutes, edit.kind.clone())?;
    let resolver = DeadlineResolver::from_inbox(inbox);
    let mut ids = HashSet::new();
    if targets.is_empty()
        || targets.iter().any(|target| {
            !ids.insert(target.id)
                || !edit.applies(target)
                || project(inbox, &resolver, &target.reference(), now).as_ref() != Some(target)
        })
    {
        return Ok(false);
    }
    for item in &mut inbox.items {
        if ids.contains(&item.id) {
            item.reminder_override = edit.minutes;
        }
    }
    Ok(true)
}
