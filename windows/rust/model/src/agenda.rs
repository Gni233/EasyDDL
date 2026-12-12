//! Read-only fallbacks. The application, never the provider, resolves the
//! selected item(s), permitted source identity and official submission state.
use crate::{
    guidance, json_request, object,
    tasks::{context_guide, local_time, messages},
    Configuration, DesktopModel,
};
use easyddl_rules::{normalize, redact, InstructionMemory, KINDS};
use serde_json::{json, Value};
use std::collections::HashSet;

const FIELDS: &[&str] = &[
    "TIME",
    "TIME_BASIS",
    "ORIGIN",
    "STATUS",
    "SUBMISSION",
    "ENTRY",
    "REQUIREMENTS",
    "PROMPTS",
    "ATTACHMENTS",
    "CHANGE",
];
const QUESTION_HELP: &str = "请说明想核对这条事项的时间、来源、提交状态或具体内容。";
const QUERY_ERROR: &str = "可以查询本机事项的类型、来源、标题、日期和处理状态。";
const NEED_PAIR: &str = "请先查出两条事项，或用「第一条和第三条」指定要核对的记录。";

fn options(value: &Value, allowed: &[&str]) -> bool {
    let Some(values) = value.as_array() else {
        return false;
    };
    let mut distinct = HashSet::new();
    values.len() <= allowed.len()
        && values.iter().all(|v| {
            v.as_str()
                .is_some_and(|s| allowed.contains(&s) && distinct.insert(s))
        })
}

fn check_filter(value: &Value, application: bool) -> Result<(), String> {
    let fields = value.as_object().ok_or(QUERY_ERROR)?;
    if fields.keys().any(|key| {
        !matches!(
            key.as_str(),
            "kinds"
                | "sources"
                | "keywords"
                | "status"
                | "period"
                | "dateBy"
                | "from"
                | "through"
                | "activityTypes"
        )
    }) {
        return Err("模型返回了查询范围之外的设置。".into());
    }
    let sources: &[&str] = if application {
        &[]
    } else {
        &["QQ", "WECHAT", "CHAOXING", "WEB", "IMPORT", "APP"]
    };
    if !options(&value["kinds"], KINDS)
        || !options(&value["sources"], sources)
        || fields.get("activityTypes").is_some_and(|v| {
            !options(
                v,
                &[
                    "RECEIVED",
                    "RESCHEDULED",
                    "CANCELLED",
                    "REOPENED",
                    "SOURCE_MISSING",
                    "SUBMITTED",
                    "APPROVAL_CONFIRMED",
                    "MANUAL_REOPENED_APPROVAL",
                    "NOTICE_SPLIT",
                    "NOTICE_STATUS_CHOSEN",
                ],
            )
        })
        || !matches!(
            value["status"].as_str(),
            Some("OPEN" | "DONE" | "SUBMITTED" | "CANCELLED" | "SOURCE_MISSING" | "ALL")
        )
        || !matches!(
            value["dateBy"].as_str(),
            Some("DEADLINE" | "COMPLETED" | "RECEIVED" | "ACTIVITY")
        )
        || !matches!(
            value["period"].as_str(),
            Some(
                "ANY"
                    | "TODAY"
                    | "YESTERDAY"
                    | "TOMORROW"
                    | "THIS_WEEK"
                    | "NEXT_WEEK"
                    | "NEXT_7_DAYS"
                    | "LAST_7_DAYS"
                    | "OVERDUE"
                    | "NO_DATE"
                    | "RANGE"
            )
        )
    {
        return Err(QUERY_ERROR.into());
    }
    let keywords = value["keywords"].as_array().ok_or(QUERY_ERROR)?;
    if value["dateBy"] != "ACTIVITY"
        && value["activityTypes"]
            .as_array()
            .is_some_and(|v| !v.is_empty())
    {
        return Err("只有按变化日查询才能指定变化类型。".into());
    }
    if keywords.len() > 8
        || !keywords.iter().all(|word| {
            word.as_str().is_some_and(|s| {
                !s.trim().is_empty()
                    && s.encode_utf16().count() <= 60
                    && !s.chars().any(char::is_control)
            })
        })
    {
        return Err("查询关键词格式无效。".into());
    }
    if value["period"] == "RANGE" {
        let date = |key: &str| {
            value[key]
                .as_str()
                .and_then(|d| {
                    d.parse::<chrono::NaiveDate>()
                        .ok()
                        .filter(|day| day.to_string() == d)
                })
                .ok_or(QUERY_ERROR)
        };
        if date("from")? > date("through")? {
            return Err("查询的开始日期应早于或等于结束日期。".into());
        }
    } else if fields.contains_key("from") || fields.contains_key("through") {
        return Err(QUERY_ERROR.into());
    }
    if value["period"] == "OVERDUE" && (value["status"] != "OPEN" || value["dateBy"] != "DEADLINE")
    {
        return Err("逾期查询需要使用待处理事项的截止时间。".into());
    }
    Ok(())
}

/// A locally saved target contains a device-specific key. Exclude it from any
/// follow-up sent to the provider and reject it on every incoming response.
fn filters(value: &Value, stored: bool, application: bool) -> Result<Value, String> {
    let mut data = value.clone();
    let fields = data.as_object_mut().ok_or(QUERY_ERROR)?;
    if fields.contains_key("anyOf") {
        if fields.len() != 1 {
            return Err(QUERY_ERROR.into());
        }
        let parts = data["anyOf"].as_array_mut().ok_or(QUERY_ERROR)?;
        if !(2..=4).contains(&parts.len()) {
            return Err("可将 2 至 4 组完整的查询条件合在一起。".into());
        }
        for part in parts {
            if stored {
                part.as_object_mut().ok_or(QUERY_ERROR)?.remove("target");
            }
            check_filter(part, application)?;
        }
    } else {
        if stored {
            fields.remove("target");
        }
        check_filter(&data, application)?;
    }
    Ok(data)
}

impl DesktopModel {
    /// Returns the filtered wire shape accepted by AgendaQuery::from_model.
    pub fn agenda_query(
        &self,
        config: &Configuration,
        text: &str,
        now: i64,
        memory: &InstructionMemory,
        previous: Option<&Value>,
    ) -> Result<Value, String> {
        self.query_filters(config, text, now, memory, previous, false)
    }

    /// The caller supplies the wording with the locally selected application's
    /// name removed, then binds the validated filters back to that identity.
    pub fn application_query(
        &self,
        config: &Configuration,
        text: &str,
        now: i64,
        memory: &InstructionMemory,
    ) -> Result<Value, String> {
        self.query_filters(config, text, now, memory, None, true)
    }

    fn query_filters(
        &self,
        config: &Configuration,
        text: &str,
        now: i64,
        memory: &InstructionMemory,
        previous: Option<&Value>,
        application: bool,
    ) -> Result<Value, String> {
        let mut data = memory.model_context();
        data["instruction"] = redact(text.trim()).into();
        data["today"] = local_time(now)?.date_naive().to_string().into();
        if let Some(previous) = previous {
            data["previousQuery"] = crate::wire::public(filters(previous, true, false)?);
        }
        let mut guide = guidance::AGENDA.to_owned();
        if application {
            guide.push('\n');
            guide.push_str(guidance::APPLICATION_QUERY);
        }
        let reply = self.ask(
            config,
            &context_guide(&guide, memory),
            &data.to_string(),
            1200,
        )?;
        filters(&reply, false, application)
    }

    pub fn item_question(
        &self,
        config: &Configuration,
        question: &str,
        previous: &[String],
    ) -> Result<Value, String> {
        let text = redact(question.trim());
        let input = if previous.is_empty() {
            text
        } else {
            if !options(&json!(previous), FIELDS) {
                return Err(QUESTION_HELP.into());
            }
            json!({"question":text,"lastAnswered":previous}).to_string()
        };
        let answer = self.ask(config, guidance::ITEM_FIELDS, &input, 160)?;
        if !answer.as_object().is_some_and(|o| o.len() == 1)
            || !options(&answer["fields"], FIELDS)
            || !answer["fields"].as_array().is_some_and(|a| !a.is_empty())
        {
            return Err(QUESTION_HELP.into());
        }
        Ok(answer)
    }

    /// Returns only the grounded, read-only question for the local duplicate
    /// resolver. A merge or keep-separate operation cannot originate here.
    pub fn duplicate_question(
        &self,
        config: &Configuration,
        raw: &str,
        scoped: bool,
    ) -> Result<String, String> {
        let mut request = json_request(
            &config.model,
            messages(guidance::DUPLICATES, &redact(raw.trim())),
            160,
        );
        request["temperature"] = 0.into();
        let value = object(&self.complete(config, request)?)?;
        duplicate_reply(raw, scoped, &value)
    }

    pub fn submission_question(
        &self,
        config: &Configuration,
        raw: &str,
    ) -> Result<Option<Vec<String>>, String> {
        let text = normalize(raw);
        if text.encode_utf16().count()>400 ||
            pattern!(r"再把|再给|设为|标为|改为|记为|标记|提醒我|删除|停止汇入").is_match(&text)
            || !pattern!(r"提交|上交|交了|交完|交过").is_match(&text)
            || !pattern!(r"(?:easyddl|轻松汇|软件|应用|平台)(?:上|里|中)?.{0,30}(?:显示|看得|能看|查|认|更新|同步|记录|反映|动静|状态|核对|收到)").is_match(&text)
            || !pattern!(r"[?]$|(?:吗|没有|了没|怎么样|如何|呢)[。]?$").is_match(&text) {
            return Ok(None);
        }
        let value = self.ask(config, guidance::SUBMISSION, &redact(&text), 160)?;
        Ok(submission_terms(&text, &value))
    }
}

fn number(text: &str) -> Option<usize> {
    if text.chars().all(|c| c.is_ascii_digit()) {
        return text.parse().ok();
    }
    let digit = |s: &str| {
        if s == "两" {
            Some(2)
        } else {
            "零一二三四五六七八九"
                .chars()
                .position(|n| s.starts_with(n))
        }
    };
    if let Some((tens, ones)) = text.split_once('十') {
        let tens = if tens.is_empty() { 1 } else { digit(tens)? };
        let ones = if ones.is_empty() { 0 } else { digit(ones)? };
        Some(10 * tens + ones)
    } else {
        digit(text)
    }
}

fn anchors(text: &str) -> Result<(bool, Vec<usize>), String> {
    let mut pair = false;
    let mut mentioned = Vec::new();
    let regex = pattern!(
        r"(?P<pair>(?:这|那|刚才查到的|上次查询的)(?:两|2)[条项])|(?:(?:刚才|刚刚|刚|上次)查(?:到)?的|(?:上次|刚才)查询的|查询结果(?:中|里)的?)?\s*第(?P<n>[0-9]{1,3}|[一二两三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])[条项个]|(?:刚才|刚刚|刚|上次)?(?:我)?(?:打开|查看|看)(?:过的?|的)(?:(?:那|这)(?:一)?[条项]|事项)?|(?:刚才|刚刚)?的?(?:那|这)(?:一)?[条项]|它"
    );
    for captures in regex.captures_iter(text) {
        if captures.name("pair").is_some() {
            pair = true;
        } else if let Some(n) = captures.name("n") {
            mentioned.push(number(n.as_str()).filter(|n| *n > 0).ok_or(NEED_PAIR)?);
        } else {
            mentioned.push(0);
        }
    }
    Ok((pair, mentioned))
}

pub(crate) fn duplicate_reply(raw: &str, scoped: bool, value: &Value) -> Result<String, String> {
    let question = value["question"].as_str().ok_or(NEED_PAIR)?.trim();
    let cleaned = normalize(question);
    let clean = cleaned.trim_end_matches(['?', '!', '。']);
    if !value.as_object().is_some_and(|o|o.len()==1)
        || !pattern!(r"^(?:请|帮我|看看|查查|核对|比较|\s)*(?:(?:刚才|刚刚|上次)?(?:我)?(?:打开|查看|看|查到|查询)?过?的?(?:那|这|第[0-9一二两三四五六七八九十]{1,3})(?:一|两|2)?[条项个](?:事项|作业|报名|资料|日程)?|它|[和与跟、\s])*(?:(?:还有|有没有|有|是否有|是否存在|查找|找找)?(?:其他)?(?:疑似)?重复(?:的)?(?:事项|作业|报名|记录)?(?:吗|么|呢)?|是否重复|一样吗|有何区别|有什么区别|为什么分开(?:保留)?|(?:是|是不是|是否是?|算不算|属于)?(?:同一个?|同一份|同一项|同一场|重复的?)(?:事项|作业|报名|资料|日程|通知|吗|么|呢)*)$").is_match(clean) {
        return Err(NEED_PAIR.into());
    }
    let source = normalize(raw);
    let (pair, mentioned) = anchors(&source)?;
    let (selected_pair, selected) = anchors(clean)?;
    if pair != selected_pair
        || selected.len() > 2
        || (pair && !selected.is_empty())
        || (!pair && selected.is_empty())
        || (mentioned != selected && !(scoped && mentioned.is_empty() && selected == [0]))
    {
        return Err(NEED_PAIR.into());
    }
    for kind in ["作业", "报名", "资料", "日程"] {
        if clean.contains(kind) && !source.contains(kind) {
            return Err(NEED_PAIR.into());
        }
    }
    Ok(question.into())
}

pub(crate) fn submission_terms(text: &str, value: &Value) -> Option<Vec<String>> {
    if value.as_object()?.len() != 1 {
        return None;
    }
    let terms = value["terms"].as_array()?;
    if !(1..=8).contains(&terms.len()) {
        return None;
    }
    let mut result = Vec::new();
    let mut seen = HashSet::new();
    for piece in terms {
        let literal = piece.as_str()?;
        if !text.contains(literal) {
            return None;
        }
        let term = literal
            .trim()
            .trim_matches(['「', '『', '“', '"', '《', '」', '』', '”', '》'])
            .trim();
        if term.encode_utf16().count()>80 || term.chars().any(char::is_control)
            || term.contains(['?','？','。','，',',','；',';','、'])
            || pattern!(r"^(?:这些|那些|这份|那份|本次|这次|那次|这条|那条|这项|那项|两份|全部|所有|一份|几份|哪些|作业|刚才|最近)(?:的|交的|提交的|作业)?$").is_match(term) {
            return None;
        }
        let joined = pattern!(r"[^\p{L}\p{N}+#]")
            .replace_all(term, "")
            .replace("高等数学", "高数")
            .replace("计算机组成原理", "计组");
        let key = pattern!(r"(?:课程)?(?:作业|课程)$").replace(&joined, "");
        let key = key.strip_suffix('的').unwrap_or(&key);
        if key.encode_utf16().count() < 2 || !key.chars().any(char::is_alphanumeric) {
            return None;
        }
        if seen.insert(key.to_owned()) {
            result.push(term.to_owned());
        }
    }
    Some(result)
}
