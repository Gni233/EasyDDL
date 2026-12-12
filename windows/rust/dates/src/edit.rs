use super::parser::{clock_expression, date_expression, normalize, parse_day};
use super::{
    all_day, deadline, display, local_at, local_millis, source, source_closed, source_in, Date,
};
use chrono::{Months, NaiveDate, NaiveTime};
use easyddl_course_links::hash;
use easyddl_domain::{Inbox, Item};
use serde_json::Value;

pub const EDIT_HINT: &str = "例如：改到明天晚上十点、改到下周五、恢复来源时间";
pub const INVALID_EDIT: &str = "请为这条事项指定一个有效的截止日期，或说「恢复来源时间」。";
pub(crate) const CHANGE: &str =
    r"(?:改到|改成|改为|设为|设置为|定在|调整到|调整为|推迟到|延期到|延后到|提前到|挪到)";
pub(crate) const ORIGINAL: &str = r"(?:来源|原来的?|原始|原)(?:截止)?(?:时间|日期)";

/// A missing day means explicitly restore the current source value. It must be
/// saved as a timestamped reset so an older correction cannot return on sync.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct DeadlineEdit {
    pub day: Option<NaiveDate>,
    pub time: Option<i64>,
}

impl DeadlineEdit {
    pub fn date(self) -> Option<Date> {
        Some(Date {
            day: self.day?,
            time: self.time,
            approximate: false,
        })
    }

    pub fn confirm(self, previous: Option<Saved>, now: i64) -> Option<Saved> {
        if previous.map(|p| p.edit).unwrap_or_default() == self {
            return previous;
        }
        Some(Saved {
            edit: self,
            confirmed_at: now,
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Saved {
    pub edit: DeadlineEdit,
    pub confirmed_at: i64,
}

impl Saved {
    pub fn encode(self) -> String {
        let day = self
            .edit
            .day
            .map(|d| d.to_string())
            .unwrap_or_else(|| "~".into());
        let clock = self.edit.time.map(|ms| ms.to_string()).unwrap_or_default();
        format!("{day}\t{clock}\t{}", self.confirmed_at)
    }

    pub fn newer(first: Option<Self>, second: Option<Self>) -> Option<Self> {
        match (first, second) {
            (Some(a), Some(b)) if b.confirmed_at > a.confirmed_at => Some(b),
            _ => first.or(second),
        }
    }
}

pub(crate) fn iso_day(raw: &str) -> Option<NaiveDate> {
    if !pattern!(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$").is_match(raw) {
        return None;
    }
    NaiveDate::parse_from_str(raw, "%Y-%m-%d").ok()
}

pub fn decode_saved(raw: &str) -> Option<Saved> {
    let mut fields = raw.split('\t');
    let day = fields.next()?;
    let clock = fields.next()?;
    let confirmed_at = fields.next()?.parse().ok()?;
    if fields.next().is_some() {
        return None;
    }
    let edit = if day == "~" && clock.is_empty() {
        DeadlineEdit::default()
    } else {
        let time = if clock.is_empty() {
            None
        } else {
            Some(clock.parse().ok()?)
        };
        DeadlineEdit {
            day: Some(iso_day(day)?),
            time,
        }
    };
    Some(Saved { edit, confirmed_at })
}

pub fn corrected(item: &Item) -> Option<Date> {
    decode_saved(&item.local_deadline)?.edit.date()
}

pub fn editable(item: &Item) -> bool {
    !item.closed() && item.kind != "SCHEDULE" && all_day(item).is_none() && !source_closed(item)
}

fn validate(edit: DeadlineEdit, now: i64) -> Result<DeadlineEdit, String> {
    if edit == DeadlineEdit::default() {
        return Ok(edit);
    }
    let day = edit.day.ok_or(INVALID_EDIT)?;
    let today = local_at(now).ok_or(INVALID_EDIT)?.date();
    if day
        < today
            .checked_sub_months(Months::new(24))
            .ok_or(INVALID_EDIT)?
        || day
            > today
                .checked_add_months(Months::new(24))
                .ok_or(INVALID_EDIT)?
        || edit
            .time
            .is_some_and(|ms| local_at(ms).map(|d| d.date()) != Some(day))
    {
        return Err(INVALID_EDIT.into());
    }
    Ok(edit)
}

/// Ok(None) means the local grammar cannot parse this request. A matched but
/// invalid date is an error and should never be silently replaced by a model.
pub fn literal_edit(raw: &str, now: i64) -> Result<Option<DeadlineEdit>, String> {
    let text = normalize(raw);
    if text.is_empty() || text.encode_utf16().count() > 200 {
        return Err(INVALID_EDIT.into());
    }
    if pattern!(format!(r"^(?:请\s*)?(?:恢复|使用){ORIGINAL}\s*[。!]?$")).is_match(&text) {
        return Ok(Some(DeadlineEdit::default()));
    }
    let set = pattern!(format!(
        r"^(?:请\s*)?(?:(?:把)?(?:这条(?:事项)?的?)?(?:截止(?:时间|日期)?)?\s*{CHANGE}\s*)?({})(?:[ \t]*(?:t[ \t]*)?({}))?\s*[。!]?$",
        date_expression(),
        clock_expression()
    ));
    let Some(c) = set.captures(&text) else {
        return Ok(None);
    };
    let matched_day = c.get(1).ok_or(INVALID_EDIT)?;
    if !super::parser::date_boundary(&text, matched_day) {
        return Err(INVALID_EDIT.into());
    }
    let day_text = matched_day.as_str().trim();
    let mut day = parse_day(day_text, now).ok_or(INVALID_EDIT)?;
    let time = if let Some(clock) = c.get(2) {
        let clock = clock.as_str().trim();
        let prefix = if matches!(day_text, "今晚" | "明晚")
            && !pattern!(r"^(?:凌晨|早上|上午|中午|下午|晚上|晚)").is_match(clock)
        {
            "晚上"
        } else {
            ""
        };
        let ms = deadline(&format!("{day_text} {prefix}{clock}"), now).ok_or(INVALID_EDIT)?;
        day = local_at(ms).ok_or(INVALID_EDIT)?.date();
        Some(ms)
    } else {
        None
    };
    validate(
        DeadlineEdit {
            day: Some(day),
            time,
        },
        now,
    )
    .map(Some)
}

pub fn parse_edit(raw: &str, now: i64) -> Result<DeadlineEdit, String> {
    literal_edit(raw, now)?.ok_or_else(|| INVALID_EDIT.into())
}

/// Accept only the two whitelisted model response shapes. No interpretation of
/// model text, target selection or persistence happens in this function.
pub fn model_edit(data: &Value, now: i64) -> Result<DeadlineEdit, String> {
    let map = data.as_object().ok_or(INVALID_EDIT)?;
    if map.len() == 1 && map.get("reset") == Some(&Value::Bool(true)) {
        return Ok(DeadlineEdit::default());
    }
    if map.len() != 2 {
        return Err(INVALID_EDIT.into());
    }
    let day = map
        .get("date")
        .and_then(Value::as_str)
        .and_then(iso_day)
        .ok_or(INVALID_EDIT)?;
    let time = match map.get("time") {
        Some(Value::Null) => None,
        Some(Value::String(clock))
            if pattern!(r"^[0-9]{2}:[0-9]{2}(?::[0-9]{2})?$").is_match(clock) =>
        {
            let fmt = if clock.len() == 5 {
                "%H:%M"
            } else {
                "%H:%M:%S"
            };
            let time = NaiveTime::parse_from_str(clock, fmt).map_err(|_| INVALID_EDIT)?;
            if clock.ends_with(":60") {
                return Err(INVALID_EDIT.into());
            }
            Some(local_millis(day.and_time(time)).ok_or(INVALID_EDIT)?)
        }
        _ => return Err(INVALID_EDIT.into()),
    };
    validate(
        DeadlineEdit {
            day: Some(day),
            time,
        },
        now,
    )
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeadlineTarget {
    pub id: i64,
    pub evidence_key: String,
    pub title: String,
    pub kind: String,
    pub source: Option<Date>,
    pub previous: Option<Saved>,
}

impl DeadlineTarget {
    pub fn current(&self) -> Option<Date> {
        self.previous.and_then(|s| s.edit.date()).or(self.source)
    }

    pub fn preview(&self, edit: DeadlineEdit) -> String {
        preview_text(&self.title, self.source, self.current(), edit)
    }
}

pub fn deadline_target(inbox: &Inbox, item: &Item) -> Option<DeadlineTarget> {
    if !editable(item) || item.id <= 0 {
        return None;
    }
    let evidence_key = if item.evidence.is_empty() && item.identity.starts_with("live:sync:") {
        hash(&item.identity)
    } else {
        item.evidence.iter().find(|e| !e.approximate)?.key.clone()
    };
    Some(DeadlineTarget {
        id: item.id,
        evidence_key,
        title: item.title.clone(),
        kind: item.kind.clone(),
        source: source_in(inbox, item),
        previous: decode_saved(&item.local_deadline),
    })
}

fn preview_text(
    title: &str,
    source: Option<Date>,
    current: Option<Date>,
    edit: DeadlineEdit,
) -> String {
    let label = if edit.day.is_none() {
        "恢复来源"
    } else {
        "本机校正"
    };
    let mut text = format!(
        "{title}\n\n当前 · {}\n{label} · {}",
        display(current),
        display(edit.date().or(source))
    );
    if edit.day.is_some() && source.is_some() && current != source {
        text.push_str(&format!("\n来源 · {}", display(source)));
    }
    text
}

pub fn preview(item: &Item, edit: DeadlineEdit) -> String {
    let original = source(item);
    preview_text(&item.title, original, corrected(item).or(original), edit)
}

/// After user confirmation, verify the preview still describes the same item.
/// Returns false on a stale target and true on an accepted, possibly idempotent edit.
pub fn apply_deadline(
    inbox: &mut Inbox,
    target: &DeadlineTarget,
    edit: DeadlineEdit,
    now: i64,
) -> Result<bool, String> {
    let current = inbox
        .item(target.id)
        .and_then(|item| deadline_target(inbox, item));
    if current.as_ref() != Some(target) {
        return Ok(false);
    }
    let Some(item) = inbox.item_mut(target.id) else {
        return Ok(false);
    };
    apply_edit(item, edit, now)?;
    Ok(true)
}

/// Low-level confirmed edit. Reports whether the local register changed, leaving
/// the source deadline, original evidence and last dispatched reminder intact.
pub fn apply_edit(item: &mut Item, edit: DeadlineEdit, now: i64) -> Result<bool, String> {
    if !editable(item) {
        return Err("这条事项当前无法校正截止时间。".into());
    }
    let edit = validate(edit, now)?;
    let previous = decode_saved(&item.local_deadline);
    let saved = edit.confirm(previous, now);
    if saved == previous {
        return Ok(false);
    }
    item.local_deadline = saved.map(Saved::encode).unwrap_or_default();
    Ok(true)
}

pub fn correct(item: &mut Item, raw: &str, now: i64) -> Result<bool, String> {
    apply_edit(item, parse_edit(raw, now)?, now)
}
