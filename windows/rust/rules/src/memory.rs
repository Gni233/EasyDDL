//! Confirmed history and notes. The model-facing projection deliberately
//! omits receipt hashes, saved-query state and local usage observations.
use crate::{checked_text, kind_label, normalize, unique_push, width, KINDS};
use easyddl_course_links::valid_hash;
use easyddl_domain::Inbox;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

const LIMIT: usize = 8;
const NOTES: usize = 16;
const NOTE_LENGTH: usize = 240;

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Turn {
    pub requirement: String,
    pub applied: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub website_ids: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub chat_ids: Vec<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct InstructionMemory {
    pub turns: Vec<Turn>,
    pub notes: Vec<String>,
    pub saved_queries: Vec<Value>,
    pub agenda_defaults: Value,
    pub agenda_habits: Vec<Value>,
    pub update_focus: String,
}

impl Default for InstructionMemory {
    fn default() -> Self {
        Self {
            turns: vec![],
            notes: vec![],
            saved_queries: vec![],
            agenda_defaults: json!({}),
            agenda_habits: vec![],
            update_focus: String::new(),
        }
    }
}

pub fn redact(value: &str) -> String {
    let web = pattern!(r#"(?i)https?://[^\s<>“”，。；、！？”"]+"#).replace_all(value, "〈网址〉");
    let credential = pattern!(
        r"(?i)(?:bearer\s+[\w.\-]+|(?:wbk_|sk[-_])[\w\-]{12,}|(?:api[_-]?key|access[_-]?token|password|密码|口令)\s*[:=：]\s*[^\s，。；]+)"
    );
    credential.replace_all(&web, "〈凭据〉").into_owned()
}

fn cleaned(value: &str, limit: usize) -> String {
    pattern!(r"[\p{Cc}\p{Cf}\s]+")
        .replace_all(&redact(value), " ")
        .trim()
        .chars()
        .take(limit)
        .collect()
}

fn clean_note(value: &str) -> Result<String, String> {
    let text = cleaned(value, NOTE_LENGTH + 1);
    if text.is_empty() || text.chars().count() > NOTE_LENGTH {
        return Err("请输入 1 至 240 字的长期记忆。".into());
    }
    Ok(text)
}

fn ids(values: &[String]) -> Vec<String> {
    let mut result = Vec::new();
    for value in values.iter().filter(|s| valid_hash(s)) {
        unique_push(&mut result, value.clone());
        if result.len() == 32 {
            break;
        }
    }
    result
}

fn saved_key(value: &str) -> String {
    normalize(value)
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

pub fn unquote(raw: &str) -> &str {
    let text = raw.trim();
    for (left, right) in [
        ('「', '」'),
        ('『', '』'),
        ('“', '”'),
        ('"', '"'),
        ('‘', '’'),
        ('\'', '\''),
    ] {
        if let Some(inner) = text
            .strip_prefix(left)
            .and_then(|s| s.strip_suffix(right))
            .filter(|s| !s.contains(right))
        {
            return inner;
        }
    }
    text
}

pub fn reads_notes(instruction: &str) -> bool {
    pattern!(r"^(?:(?:查看|看看)(?:长期)?记忆|你(?:都)?记得(?:些)?什么|你(?:都)?记住了(?:些)?什么)[？?。!]?$").is_match(instruction.trim())
}

impl InstructionMemory {
    pub fn is_empty(&self) -> bool {
        self.turns.is_empty()
            && self.notes.is_empty()
            && self.saved_queries.is_empty()
            && self
                .agenda_defaults
                .as_object()
                .is_none_or(|m| m.is_empty())
            && self.agenda_habits.is_empty()
    }
    pub fn confirmed(&self) -> Self {
        Self {
            agenda_habits: vec![],
            ..self.clone()
        }
    }

    pub fn retain_observations(&mut self, current: &Self) {
        self.agenda_habits = current
            .agenda_habits
            .iter()
            .filter(|row| {
                row.get("kind").and_then(Value::as_str).is_some_and(|kind| {
                    self.agenda_defaults.get(kind) == current.agenda_defaults.get(kind)
                })
            })
            .cloned()
            .collect();
    }

    pub fn remember(
        &mut self,
        requirement: &str,
        applied: &str,
        website_ids: &[String],
        chat_ids: &[String],
    ) {
        let requirement = cleaned(requirement, 550);
        if requirement.is_empty() {
            return;
        }
        let turn = Turn {
            requirement,
            applied: cleaned(applied, 650),
            website_ids: ids(website_ids),
            chat_ids: ids(chat_ids),
        };
        if self.turns.last() == Some(&turn) {
            return;
        }
        self.turns.push(turn);
        self.turns.drain(..self.turns.len().saturating_sub(LIMIT));
    }

    pub fn edit_note(&mut self, note: &str, forget: bool) -> Result<bool, String> {
        let note = clean_note(note)?;
        if forget {
            let index = self
                .notes
                .iter()
                .position(|s| s == &note)
                .ok_or("找不到这条长期记忆，可在「汇入 → 记忆」中选择要忘记的内容。")?;
            self.notes.remove(index);
            return Ok(true);
        }
        if self.notes.contains(&note) {
            return Ok(false);
        }
        if self.notes.len() >= NOTES {
            return Err("最多可保存 16 条长期记忆，请先忘记一条。".into());
        }
        self.notes.push(note);
        Ok(true)
    }

    pub fn saved_query(&self, name: &str) -> Option<&Value> {
        let key = saved_key(name);
        self.saved_queries.iter().find(|q| {
            q.get("name")
                .and_then(Value::as_str)
                .is_some_and(|n| saved_key(n) == key)
        })
    }

    pub fn follow_updates(&mut self, name: &str) -> Result<(), String> {
        if !name.is_empty() && self.saved_query(name).is_none() {
            return Err("这条常用查询已变化，请打开最新内容后再试。".into());
        }
        self.update_focus = saved_key(name);
        Ok(())
    }

    pub fn model_context(&self) -> Value {
        let mut context = json!({});
        if !self.turns.is_empty() {
            context["confirmedHistory"]=Value::Array(self.turns.iter().map(|t|json!({
                "requirement":cleaned(&t.requirement,550),"applied":cleaned(&t.applied,650)
            })).collect());
        }
        if !self.notes.is_empty() {
            context["userMemory"] = json!(self
                .notes
                .iter()
                .map(|n| cleaned(n, NOTE_LENGTH))
                .collect::<Vec<_>>());
        }
        context
    }

    pub fn encoded(&self) -> Result<String, String> {
        if self.turns.len() > LIMIT || self.notes.len() > NOTES || self.saved_queries.len() > 12 {
            return Err("记忆条目已达到上限。".into());
        }
        let mut safe = Self::default();
        for t in &self.turns {
            safe.remember(&t.requirement, &t.applied, &t.website_ids, &t.chat_ids);
        }
        for note in &self.notes {
            safe.edit_note(note, false)?;
        }
        let mut data = json!({"turns":safe.turns,"notes":safe.notes});
        if !self.saved_queries.is_empty() {
            data["savedQueries"] = json!(self.saved_queries);
            if !self.update_focus.is_empty() && self.saved_query(&self.update_focus).is_some() {
                data["updateFocus"] = json!(saved_key(&self.update_focus));
            }
        }
        if self
            .agenda_defaults
            .as_object()
            .is_some_and(|m| !m.is_empty())
        {
            data["agendaDefaults"] = self.agenda_defaults.clone();
        }
        if !self.agenda_habits.is_empty() {
            data["agendaHabits"] = json!(self.agenda_habits);
        }
        let raw = if safe.notes.is_empty() && data.as_object().is_some_and(|m| m.len() == 2) {
            data["turns"].to_string()
        } else {
            data.to_string()
        };
        if width(&raw) > 96_000 {
            return Err("记忆内容过长，请先整理常用查询或长期记忆。".into());
        }
        Ok(raw)
    }

    pub fn stored(raw: &str) -> Result<Self, String> {
        if raw.trim().is_empty() {
            return Ok(Self::default());
        }
        if width(raw) > 96_000 {
            return Err("已保存的记忆内容过长。".into());
        }
        let data: Value = serde_json::from_str(raw).map_err(|_| "无法读取长期记忆。")?;
        let turns = data
            .as_array()
            .or_else(|| data.get("turns").and_then(Value::as_array))
            .ok_or("最近确认的要求格式无效。")?;
        let mut result = Self::default();
        for row in turns.iter().skip(turns.len().saturating_sub(LIMIT)) {
            let (Some(requirement), Some(applied)) =
                (row["requirement"].as_str(), row["applied"].as_str())
            else {
                continue;
            };
            let stored_ids = |name: &str| {
                row[name]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .take(32)
                    .filter_map(Value::as_str)
                    .map(str::to_owned)
                    .collect::<Vec<_>>()
            };
            result.remember(
                requirement,
                applied,
                &stored_ids("websiteIds"),
                &stored_ids("chatIds"),
            );
        }
        for note in data["notes"]
            .as_array()
            .into_iter()
            .flatten()
            .take(NOTES)
            .filter_map(Value::as_str)
        {
            if let Ok(note) = clean_note(note) {
                unique_push(&mut result.notes, note);
            }
        }
        for query in data["savedQueries"]
            .as_array()
            .into_iter()
            .flatten()
            .take(12)
        {
            let Some(name) = query["name"].as_str() else {
                continue;
            };
            if name.chars().count() <= 24
                && pattern!(r"^[\p{L}\p{N}][\p{L}\p{M}\p{N} -]*$").is_match(name)
                && query["query"].is_object()
                && result.saved_query(name).is_none()
            {
                result.saved_queries.push(query.clone());
            }
        }
        if let Some(name) = data["updateFocus"]
            .as_str()
            .filter(|n| result.saved_query(n).is_some())
        {
            result.update_focus = saved_key(name);
        }
        for kind in KINDS {
            if let Some(query) = data["agendaDefaults"].get(*kind).filter(|q| q.is_object()) {
                result.agenda_defaults[*kind] = query.clone();
            }
        }
        result.agenda_habits = data["agendaHabits"]
            .as_array()
            .into_iter()
            .flatten()
            .filter(|row| row.is_object())
            .cloned()
            .collect();
        Ok(result)
    }

    pub fn from_inbox(inbox: &Inbox) -> Self {
        Self::try_from_inbox(inbox).unwrap_or_default()
    }
    pub fn try_from_inbox(inbox: &Inbox) -> Result<Self, String> {
        Self::stored(inbox.get("rule.memory"))
    }
    pub fn write(&self, inbox: &mut Inbox) -> Result<(), String> {
        if self.is_empty() {
            inbox.fields.remove("rule.memory");
        } else {
            inbox.set("rule.memory", self.encoded()?);
        }
        Ok(())
    }

    pub fn summary(&self) -> String {
        let mut lines = vec![if self.notes.is_empty() {
            "试试说「以后我说程设，就是 C 语言程序设计课」。".to_string()
        } else {
            format!("长期记忆\n· {}", self.notes.join("\n· "))
        }];
        if let Some(defaults) = self.agenda_defaults.as_object().filter(|m| !m.is_empty()) {
            lines.push(format!(
                "默认查询\n{}",
                defaults
                    .keys()
                    .map(|k| kind_label(k))
                    .collect::<Vec<_>>()
                    .join("、")
            ));
        }
        if !self.saved_queries.is_empty() {
            lines.push(format!(
                "常用查询\n{}",
                self.saved_queries
                    .iter()
                    .filter_map(|q| q["name"].as_str())
                    .collect::<Vec<_>>()
                    .join("、")
            ));
        }
        if !self.turns.is_empty() {
            lines.push(format!(
                "最近确认的要求\n{}",
                self.turns
                    .iter()
                    .rev()
                    .map(|turn| format!("{}\n{}", turn.requirement, turn.applied))
                    .collect::<Vec<_>>()
                    .join("\n\n")
            ));
        }
        lines.join("\n\n")
    }

    /// Parse one explicit memory operation. No stored note is ever treated as
    /// an executable instruction or as permission to collect new material.
    pub(crate) fn propose(&self, text: &str) -> Result<Option<(Self, String)>, String> {
        if reads_notes(text) {
            return Ok(Some((self.clone(), self.summary())));
        }
        let mut next = self.clone();
        if let Some(alias) = declaration(text)? {
            let note = clean_note(&format!(
                "「{}」是 {}「{}」的简称",
                alias.name, alias.kind, alias.target
            ))?;
            let same: Vec<_> = self
                .notes
                .iter()
                .enumerate()
                .filter(|(_, n)| {
                    alias_name(n).is_some_and(|s| normalize(&s) == normalize(&alias.name))
                })
                .map(|(i, _)| i)
                .collect();
            let preview = match same.as_slice() {
                [] => {
                    next.edit_note(&note, false)?;
                    format!("新增\n{note}")
                }
                [i] if self.notes[*i] == note => format!("已保存\n{note}"),
                [i] => {
                    next.notes[*i] = note.clone();
                    format!("原记忆\n{}\n\n更新为\n{note}", self.notes[*i])
                }
                _ => return Err("已有多条同名记忆，请先在「汇入 → 记忆」核对。".into()),
            };
            return Ok(Some((next, preview)));
        }
        let Some(change) = pattern!(
            r"^(?:请(?:帮我)?|帮我)?(记住|记下|记一下|忘记(?:这条记忆)?)\s*[:：，,]?\s*(.*)$"
        )
        .captures(text) else {
            return Ok(None);
        };
        let forget = change[1].starts_with("忘记");
        if !forget && change[2].starts_with(['了', '吗', '？', '?']) {
            return Ok(None);
        }
        let note = clean_note(unquote(&change[2]))?;
        if note.contains("〈凭据〉") || note.contains("〈网址〉") {
            return Err("长期记忆适合保存简称和偏好，请去掉网址或凭据。".into());
        }
        let changed = next.edit_note(&note, forget)?;
        let label = if forget {
            "忘记"
        } else if changed {
            "新增"
        } else {
            "已保存"
        };
        Ok(Some((next, format!("{label}\n{note}"))))
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MemoryAlias {
    pub name: String,
    pub kind: String,
    pub target: String,
}

fn alias_name(note: &str) -> Option<String> {
    let caps=pattern!(r"(?i)^(?:我说的\s*)?(.{1,44}?)\s*(?:就是|是|指的是|指)\s*(?:qq\s*群(?:聊)?|微信\s*群(?:聊)?|网页源?|网站|栏目|课程|.+?课的(?:简称|别名))").captures(note)?;
    Some(unquote(&caps[1]).trim().to_string())
}

pub fn declaration(text: &str) -> Result<Option<MemoryAlias>, String> {
    let Some(caps)=pattern!(r"^(?:以后|今后|从现在起)\s*我(?:在汇入里)?(?:说|提到|写)\s*(.{1,44}?)\s*[,，]?\s*(?:就是指|就指|就是|指的是|指|是)\s*(.+?)[。.!！]?$").captures(text.trim()) else {return Ok(None)};
    let name = unquote(&caps[1]).trim();
    let value = caps[2].trim();
    let (kind, raw) = if let Some(typed) =
        pattern!(r"(?i)^(qq\s*群(?:聊)?|微信\s*群(?:聊)?|网页源?|网站|栏目|课程)\s*(.+)$")
            .captures(value)
    {
        (
            if normalize(&typed[1]).starts_with("qq") {
                "QQ 群".to_string()
            } else {
                typed[1].to_string()
            },
            typed[2].to_string(),
        )
    } else if let Some(course) = value
        .strip_suffix("课程")
        .or_else(|| value.strip_suffix("课"))
    {
        ("课程".into(), course.trim().to_string())
    } else {
        return Err("请写明简称对应的课程、群聊或网页名称。".into());
    };
    let target = unquote(&raw).trim();
    if !checked_text(name, 1, 42)
        || !checked_text(target, 1, 100)
        || matches!(
            normalize(name).as_str(),
            "qq" | "微信"
                | "学习通"
                | "国科大在线"
                | "网页"
                | "网站"
                | "所有来源"
                | "作业"
                | "报名"
                | "资料"
                | "日程"
                | "课程"
        )
        || name.contains(['「', '」'])
        || target.contains(['「', '」'])
        || redact(text) != text
        || target == raw
            && pattern!(r"并(?:且)?(?:把|将|给|只|要)|同时|另外|帮我|然后|自动|[，,；;]")
                .is_match(target)
    {
        return Err("请单独写明简称和对应名称，不要包含网址、凭据或其他操作。".into());
    }
    Ok(Some(MemoryAlias {
        name: name.into(),
        kind,
        target: target.into(),
    }))
}
