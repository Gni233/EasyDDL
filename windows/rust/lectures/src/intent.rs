use crate::{dates, normalize, pattern, shanghai_day};
use chrono::{NaiveDate, Utc};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

pub const TOOL_NAME: &str = "query_ucas_lectures";
pub const TOOL_HELP: &str = "实时查询国科大选课系统的科学前沿讲座（含科沿三）或人文讲座。这个来源独立于已汇入事项和群聊。由应用读取官方讲座页。只有需要核对撞课时才读取个人课表，登录失效由应用提供入口。";
pub const LECTURE_EXAMPLE: &str = "汇入与课表时间不冲突的科沿三讲座";
const INVALID_SERIES: &str = "请核对讲座类型。";
const INVALID_RANGE: &str = "请核对讲座查询的日期范围。";
const INVALID_ARGUMENT: &str = "请核对讲座查询条件。";
const DATE_FORMAT: &str = "讲座查询日期应为 YYYY-MM-DD。";
const KEYWORD_LIMIT: usize = 80;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Request {
    pub series: String,
    #[serde(default)]
    pub check_schedule: bool,
    #[serde(default)]
    pub import_items: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub from: Option<NaiveDate>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub through: Option<NaiveDate>,
    #[serde(default)]
    pub keyword: String,
}

impl Request {
    pub fn humanities(&self) -> bool {
        self.series == "humanities"
    }

    pub fn label(&self) -> &'static str {
        match self.series.as_str() {
            "science_iii" => "科沿三讲座",
            "humanities" => "人文讲座",
            _ => "科学前沿讲座",
        }
    }

    pub(crate) fn validate(&self) -> Result<(), String> {
        if !matches!(
            self.series.as_str(),
            "science" | "science_iii" | "humanities"
        ) {
            return Err(INVALID_SERIES.into());
        }
        if matches!((self.from, self.through), (Some(a), Some(b)) if a > b) {
            return Err(INVALID_RANGE.into());
        }
        if self.import_items && !self.check_schedule
            || self.keyword.encode_utf16().count() > KEYWORD_LIMIT
        {
            return Err(INVALID_ARGUMENT.into());
        }
        Ok(())
    }
}

pub fn parameters() -> Value {
    json!({
        "type": "object",
        "properties": {
            "series": { "type": "string", "enum": ["science_iii", "science", "humanities"] },
            "checkSchedule": { "type": "boolean", "description": "仅在用户要求核对撞课时设为 true" },
            "from": { "type": "string", "description": "起始日期 YYYY-MM-DD，可省略" },
            "through": { "type": "string", "description": "结束日期 YYYY-MM-DD，可省略" },
            "keyword": { "type": "string", "description": "用户指定的讲座、地点或主讲人关键词，可省略" },
            "importItems": { "type": "boolean", "description": "仅当用户明确要求汇入不撞课的场次时设为 true" }
        },
        "required": ["series"],
        "additionalProperties": false
    })
}

fn date_arg(value: Option<&Value>) -> Result<Option<NaiveDate>, String> {
    match value {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(s)) if s.trim().is_empty() => Ok(None),
        Some(Value::String(s)) if pattern!(r"^[0-9]{4}-[0-9]{2}-[0-9]{2}$").is_match(s.trim()) => {
            NaiveDate::parse_from_str(s.trim(), "%Y-%m-%d")
                .map(Some)
                .map_err(|_| DATE_FORMAT.into())
        }
        _ => Err(DATE_FORMAT.into()),
    }
}

fn flag(value: Option<&Value>) -> Result<bool, String> {
    match value {
        None => Ok(false),
        Some(Value::Bool(value)) => Ok(*value),
        _ => Err(INVALID_ARGUMENT.into()),
    }
}

/// A model proposal may narrow a search, but it cannot grant itself access
/// to the user's timetable or turn a read-only question into an import.
pub fn request(args: &Value, instruction: &str) -> Result<Request, String> {
    let args = args.as_object().ok_or(INVALID_ARGUMENT)?;
    if args.keys().any(|name| {
        !matches!(
            name.as_str(),
            "series" | "checkSchedule" | "from" | "through" | "keyword" | "importItems"
        )
    }) {
        return Err(INVALID_ARGUMENT.into());
    }
    let series = args
        .get("series")
        .and_then(Value::as_str)
        .ok_or(INVALID_SERIES)?;
    let text = compact(instruction);
    if local_source(&text) {
        return Err("请在已汇入事项或指定的群聊中查询讲座。".into());
    }
    let instructions = without_topics(&text);
    if declines_lookup(&instructions) {
        return Err("已按要求跳过国科大选课系统查询。".into());
    }
    let check_schedule = flag(args.get("checkSchedule"))? && schedule_requested(&instructions);
    let import_items =
        flag(args.get("importItems"))? && check_schedule && wants_import(&instructions);
    let keyword = match args.get("keyword") {
        None | Some(Value::Null) => String::new(),
        Some(Value::String(s)) => keyword_text(s),
        _ => return Err(INVALID_ARGUMENT.into()),
    };
    let request = Request {
        series: series.to_owned(),
        check_schedule,
        import_items,
        from: date_arg(args.get("from"))?,
        through: date_arg(args.get("through"))?,
        keyword,
    };
    request.validate()?;
    Ok(request)
}

fn compact(phrase: &str) -> String {
    normalize(phrase)
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect()
}

fn quoted() -> &'static regex::Regex {
    pattern!(r#"[《「“『"]([^》」”』"\r\n]+)[》」”』"]"#)
}

// A subject like 《冲突管理》 must not authorize reading a personal timetable.
// Likewise a date inside a book or lecture title is not a date filter.
fn without_topics(text: &str) -> String {
    let text = quoted().replace_all(text, "");
    pattern!(r"(?:关键词|关键字|主讲人|报告人|地点)(?:为|是|在|:)[^,。!?;]+")
        .replace_all(&text, "")
        .into_owned()
}

pub(crate) fn third(text: &str) -> bool {
    pattern!(r"(?:科沿\s*(?:三|3|iii)|讲座\s*[\(【]?\s*(?:iii|3|三))(?:$|[^0-9iv十百])")
        .is_match(&normalize(text))
}

fn local_source(text: &str) -> bool {
    if pattern!(r"已(?:经)?(?:汇入|导入|收录|添加|保存|完成|处理)|我(?:汇入|导入|收录|保存)过?的")
        .is_match(text)
    {
        return true;
    }
    // “查事项里的讲座” asks about local data, while “把讲座汇入事项里”
    // names a destination. Remove only the latter before source matching.
    let source = pattern!(
        r"(?:汇入|导入|收录|添加|加到|加入)(?:到|进|至)?(?:我的)?(?:事项[中里库]|日程[中里])"
    )
    .replace_all(text, "");
    pattern!(r"事项[中里库]|事项列表|群聊|qq群|微信群|聊天记录|群消息|(?:群|聊天)[里内中]|(?:qq|微信)(?:消息|记录|里)|本地(?:事项|记录|日程)|我的(?:事项|日程)(?:中|里)").is_match(&source)
}

fn declines_lookup(instruction: &str) -> bool {
    let refusing = pattern!(
        r"(?:不要|不用|不必|不需要|不想|无需|无须|别|先不|暂不|禁止|不允许|不)(?:再|去|帮我|给我|替我|直接|主动|实时|在线)*(?:查询|查阅|查看|查|看|访问|读取|打开|列出|联网)"
    );
    let only_timetable = pattern!(
        r"^(?:一下|看|一看|我的|个人|本人的|学校的)*(?:课表|课程表|时间冲突|冲突|撞课|是否撞课|有没有冲突|是否有冲突)"
    );
    instruction.split([',', '。', '!', '?', ';']).any(|clause| {
        refusing
            .find_iter(clause)
            .any(|refusal| !only_timetable.is_match(&clause[refusal.end()..]))
    })
}

fn supported(text: &str) -> bool {
    let shorthand = text.contains("科沿") && third(text);
    if !shorthand
        && !(text.contains("讲座") && (text.contains("科学前沿") || text.contains("人文讲座")))
    {
        return false;
    }
    // “查科沿三” is common shorthand. Keep course tasks and materials local.
    if !text.contains("讲座")
        && pattern!(r"作业|习题|考试|考核|成绩|学分|资料|附件|提交|论文|报告|签到|考勤|报名|截止|ddl|任务|提醒|删除|标记|完成").is_match(text)
    {
        return false;
    }
    !local_source(text) && !declines_lookup(&without_topics(text))
        && (pattern!(r"课表|撞课|冲突|查|看看|列出|哪些|什么|几点|在哪|哪里|几场|安排|有没有|哪天|几号|何时|何处|时间|日期|地点|讲座(?:吗|么|呢|有吗|没)|汇入|导入|收录|添加|我没(?:有)?课").is_match(text)
            || pattern!(r"^(?:国科大)?(?:科沿(?:三|3|iii)|科学前沿|人文)讲座(?:\(?[三3]\)?|\(?iii\)?)?[。?]?$").is_match(text))
}

pub fn campus_lecture_request(text: &str) -> bool {
    supported(&compact(text))
}

fn schedule_requested(text: &str) -> bool {
    pattern!(r"课表|撞课|冲突|撞上课|(?:上课|课程)时间不?重(?:叠|合)|我(?:没|没有)课(?:时|的)").is_match(text)
        && !pattern!(r"(?:不要|不用|不必|不需要|不想|无需|无须|别|先不|暂不|不允许|禁止|忽略|不(?:看|查|读|核对|比较|检查|访问|使用|考虑))[^,。!?;]{0,12}(?:课表|撞课|冲突|上课时间|课程时间)").is_match(text)
}

fn wants_import(text: &str) -> bool {
    let text = pattern!(r"加(?:入|到)(?:我的)?(?:日程|日历|事项)").replace_all(text, "添加");
    pattern!(r"汇入|收录|添加|导入").is_match(&text)
        && !pattern!(r"(?:(?:不要|不用|不必|不需要|不想|无需|无须|别|先不|暂不|不允许|禁止)[^,。!?;]{0,12}|已(?:经)?|不)(?:汇入|收录|添加|导入)").is_match(&text)
        && !pattern!(r"只(?:查询|查|列出|看看|看一下|读)").is_match(&text)
}

pub fn should_import(text: &str) -> bool {
    wants_import(&without_topics(&compact(text)))
}

fn keyword_text(text: &str) -> String {
    let mut used = 0;
    text.split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .chars()
        .take_while(|ch| {
            used += ch.len_utf16();
            used <= KEYWORD_LIMIT
        })
        .collect()
}

fn local_keyword(text: &str) -> String {
    for expression in [
        quoted(),
        pattern!(
            r"(?:关键词|关键字|主讲人|报告人|地点)(?:为|是|在|[:：])\s*([^，。！？,;；\r\n]+?)的(?:科沿[三3]|科学前沿|人文)讲座"
        ),
        pattern!(
            r"(?:关键词|关键字|主讲人|报告人|地点)(?:为|是|在|[:：])\s*([^，。！？,;；\r\n]+)"
        ),
        pattern!(r"关于\s*([^，。！？,;；\r\n]{1,80}?)的(?:科沿[三3]|科学前沿|人文)讲座"),
    ] {
        if let Some(found) = expression.captures(text).and_then(|cap| cap.get(1)) {
            let keyword = found.as_str();
            if pattern!(r"^(?:国科大)?(?:科沿(?:三|3|iii)|科学前沿|人文)讲座$")
                .is_match(&compact(keyword))
            {
                return String::new();
            }
            return keyword_text(keyword);
        }
    }
    String::new()
}

pub fn local(text: &str) -> Option<Request> {
    local_at(text, Utc::now().timestamp_millis())
}

/// Resolve relative days against the same clock as the rest of the planner.
pub fn local_at(instruction: &str, now: i64) -> Option<Request> {
    let text = compact(instruction);
    if !supported(&text) {
        return None;
    }
    let series = if text.contains("人文讲座") {
        "humanities"
    } else if third(&text) {
        "science_iii"
    } else {
        "science"
    };
    let instructions = without_topics(&text);
    let check_schedule = schedule_requested(&instructions);
    let (from, through) = dates::bounds(&instructions, shanghai_day(now)?)?;
    Some(Request {
        series: series.to_owned(),
        check_schedule,
        import_items: check_schedule && wants_import(&instructions),
        from,
        through,
        keyword: local_keyword(instruction),
    })
}
