//! Minimal inputs for each independent structured task. These functions
//! produce suggestions only. Channel search, item edits and rule commits
//! always go through their existing local validators and confirmation flow.
use crate::{guidance, json_request, object, Configuration, DesktopModel};
use chrono::{DateTime, Local};
use easyddl_actions::{parse_item_status, status_from_model, StatusEdit};
use easyddl_dates::{literal_edit, model_edit, DeadlineEdit};
use easyddl_reminders::AgendaReminder;
use easyddl_rules::{kind_label, redact, InstructionMemory, Rule, KINDS};
use serde_json::{json, Value};

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SearchTerms {
    pub homework: Vec<String>,
    pub general: Vec<String>,
}

fn search_words(words: &Value) -> Vec<String> {
    words
        .as_array()
        .into_iter()
        .flatten()
        .take(3)
        .filter_map(Value::as_str)
        .map(str::trim)
        .filter(|word| !word.is_empty() && !word.chars().any(char::is_control))
        .map(str::to_owned)
        .collect()
}

pub(crate) fn messages(system: &str, input: &str) -> Value {
    json!([{"role":"system","content":system},{"role":"user","content":input}])
}

pub(crate) fn context_guide(system: &str, memory: &InstructionMemory) -> String {
    if memory.notes.is_empty() {
        system.to_owned()
    } else {
        format!("{system}\n{}", guidance::MEMORY_CONTEXT)
    }
}

pub(crate) fn structured(name: &str, system: &str, input: &str, budget: u32) -> Value {
    let mut request = json_request(name, messages(system, input), budget);
    request["stream"] = false.into();
    request["temperature"] = 0.into();
    request
}

pub(crate) fn local_time(now: i64) -> Result<DateTime<Local>, String> {
    DateTime::from_timestamp_millis(now)
        .map(|time| time.with_timezone(&Local))
        .ok_or_else(|| "请核对本机日期和时间。".to_owned())
}

impl DesktopModel {
    pub(crate) fn ask(
        &self,
        config: &Configuration,
        guide: &str,
        input: &str,
        budget: u32,
    ) -> Result<Value, String> {
        object(&self.complete(config, structured(&config.model, guide, input, budget))?)
    }

    /// Send search scope only, never notification bodies, candidate groups or
    /// the local roster. Only a course explicitly selected by the user is sent.
    pub fn chat_search_terms(
        &self,
        config: &Configuration,
        label: &str,
        rule: &Rule,
        course: &str,
    ) -> Result<SearchTerms, String> {
        let kinds: Vec<_> = KINDS
            .iter()
            .filter(|kind| rule.kinds.contains(**kind))
            .map(|kind| kind_label(kind))
            .collect();
        let mut scope = json!({"类型":kinds,"指定词":rule.keywords});
        if !rule.excluded_keywords.is_empty() {
            scope["排除词"] = json!(rule.excluded_keywords);
        }
        if !rule.topic_keywords.is_empty() {
            scope["其他主题"] = json!(rule.topic_keywords);
        }
        if !course.trim().is_empty() {
            scope["用户指定的当前学期作业课程"] = course.into();
        }
        let guide = format!(
            "为{label}聊天记录生成能搜到实际公告的中文用词。每个词最多十字，每类一到三个。\
             homework 只包含作业、实验报告、补交等作业通知用词。general 用于报名、资料及其他主题公告。\
             同一个词可能适用于两类，例如截止。按要求涉及的类型生成，未涉及的一组返回空数组。\
             关键词用于搜索正文。排除词仅用于应用筛选，不要用它们作为搜索词。课程和群名称由应用单独匹配。\
             只返回形如 {{\"homework\":[\"实验报告\"],\"general\":[\"名额\"]}} 的 JSON。"
        );
        let request = json_request(
            &config.model,
            messages(&guide, &crate::wire::public(scope).to_string()),
            800,
        );
        let reply = object(&self.complete(config, request)?)?;
        Ok(SearchTerms {
            homework: search_words(&reply["homework"]),
            general: search_words(&reply["general"]),
        })
    }

    /// Input is the anonymized training message pair from easyddl-ingest.
    /// Training::finish applies the corpus-specific allow list to the reply.
    pub fn learn_homework(&self, config: &Configuration, messages: Value) -> Result<Value, String> {
        if !messages.as_array().is_some_and(|pair| {
            pair.len() == 2
                && pair[0]["role"] == "system"
                && pair[1]["role"] == "user"
                && pair.iter().all(|m| {
                    m.as_object().is_some_and(|fields| fields.len() == 2)
                        && m["content"].as_str().is_some_and(|s| !s.trim().is_empty())
                })
        }) {
            return Err("缺少可用于学习的通知样式。".into());
        }
        let request = json_request(&config.model, messages, 1400);
        object(&self.complete(config, request)?)
    }

    pub fn deadline(
        &self,
        config: &Configuration,
        text: &str,
        now: i64,
    ) -> Result<DeadlineEdit, String> {
        if let Some(local) = literal_edit(text, now)? {
            return Ok(local);
        }
        let data =
            json!({"reference":local_time(now)?.to_rfc3339(),"instruction":redact(text.trim())});
        let request = json!({"model":config.model,"messages":messages(guidance::DEADLINE,&data.to_string()),"stream":false});
        let proposal = object(&self.complete(config, request)?)?;
        model_edit(&proposal, now)
    }

    /// The caller resolves the single selected record. No model-provided IDs,
    /// kinds or other actions are accepted.
    pub fn item_status(
        &self,
        config: &Configuration,
        phrase: &str,
        kind: Option<&str>,
    ) -> Result<StatusEdit, String> {
        if let Ok(Some(edit)) = parse_item_status(phrase, kind.unwrap_or_default()) {
            return Ok(edit);
        }
        if pattern!(r"不要|不用|别|不想|不必|无需|不是|取消操作|提交|删除|发送").is_match(phrase)
        {
            return Err("请说明要把这条事项标为已处理，还是恢复待办。".into());
        }
        let reply = self.ask(config, guidance::STATUS, &redact(phrase), 200)?;
        status_from_model(phrase, kind, &reply)
    }

    pub fn item_reminder(
        &self,
        config: &Configuration,
        phrase: &str,
        kind: Option<&str>,
    ) -> Result<AgendaReminder, String> {
        if let Some(reminder) = AgendaReminder::local_item(phrase, kind)? {
            return Ok(reminder);
        }
        let reply = self.ask(config, guidance::REMINDER, &redact(phrase), 250)?;
        AgendaReminder::parse_model(&reply.to_string(), kind)
    }
}
