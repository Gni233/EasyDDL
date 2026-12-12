use crate::{
    checked_text, format_title, item_date, normalize, slots, unique_push, Facts, ITEM_SOURCES,
    KINDS, MAX_LEADS, MAX_MINUTES,
};
use chrono::NaiveDate;
use easyddl_course_links::valid_hash;
use easyddl_domain::{Inbox, Item};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeSet;

pub const ITEM_LIMIT: usize = 12;

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Display {
    pub title: String,
    pub priority: String,
    pub reminder_minutes: Option<i32>,
    pub reminders: Vec<i32>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Hash)]
pub struct DeadlineMarker {
    pub source: Option<String>,
    pub text: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Application {
    pub key: String,
    pub label: String,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct OriginalText {
    pub all: Vec<String>,
    pub none: Vec<String>,
}

impl OriginalText {
    fn checked(mut self) -> Result<Self, String> {
        for list in [&mut self.all, &mut self.none] {
            if list.len() > 8 || list.iter().any(|w| !checked_text(w, 1, 24)) {
                return Err("原文的必含词和排除词各最多 8 个，每个 1 至 24 字。".into());
            }
            let mut keys = BTreeSet::new();
            for w in list.iter_mut() {
                *w = w.trim().to_string();
            }
            list.retain(|w| keys.insert(normalize(w)));
        }
        if self.all.is_empty() && self.none.is_empty()
            || self
                .all
                .iter()
                .any(|w| self.none.iter().any(|n| normalize(w) == normalize(n)))
        {
            return Err("原文条件需要至少一个关键词，同一个词不能同时要求和排除。".into());
        }
        Ok(self)
    }

    pub(crate) fn comparable(&self) -> (BTreeSet<String>, BTreeSet<String>) {
        (
            self.all.iter().map(|w| normalize(w)).collect(),
            self.none.iter().map(|w| normalize(w)).collect(),
        )
    }

    fn matches(&self, normalized: &str) -> bool {
        self.all.iter().all(|w| normalized.contains(&normalize(w)))
            && !self.none.iter().any(|w| normalized.contains(&normalize(w)))
    }
}

/// Unspecified conditions and actions use empty strings. The offsets array is
/// present only for multiple distinct leads; the earliest alert remains in
/// reminder_minutes for compatibility with older readers.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ItemRule {
    pub kind: String,
    pub source: String,
    pub contains: String,
    pub timing: String,
    pub title: String,
    pub priority: String,
    pub deadline_marker: String,
    pub reminder_minutes: Option<i32>,
    pub reminder_offsets: Vec<i32>,
    pub application: Option<Application>,
    pub original_text: Option<OriginalText>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ItemRules {
    pub rules: Vec<ItemRule>,
}

pub fn normalize_leads(mut leads: Vec<i32>) -> Result<Vec<i32>, String> {
    if leads.is_empty()
        || leads.len() > MAX_LEADS
        || leads.iter().any(|n| !(1..=MAX_MINUTES).contains(n))
    {
        return Err("可设置 1 至 8 个提前提醒时间，每个为 1 分钟至 7 天。".into());
    }
    leads.sort_unstable_by(|a, b| b.cmp(a));
    leads.dedup();
    Ok(leads)
}

fn duration(minutes: i32) -> String {
    match (minutes / 60, minutes % 60) {
        (0, m) => format!("{m} 分钟"),
        (h, 0) => format!("{h} 小时"),
        (h, m) => format!("{h} 小时 {m} 分钟"),
    }
}
pub fn describe_reminders(leads: &[i32]) -> String {
    match leads {
        [] => "默认提醒".into(),
        [0] => "关闭截止提醒".into(),
        [n] => format!("提前 {}提醒", duration(*n)),
        _ => format!(
            "提前 {}各提醒一次",
            leads
                .iter()
                .map(|n| duration(*n))
                .collect::<Vec<_>>()
                .join("、")
        ),
    }
}

pub fn priority_label(priority: &str) -> &str {
    match priority {
        "HIGH" => "优先",
        "LOW" => "靠后",
        _ => "普通",
    }
}

fn text(row: &Value, key: &str, max: usize) -> Result<String, String> {
    match row.get(key) {
        None => Ok(String::new()),
        Some(Value::String(value)) if checked_text(value, 1, max) => Ok(value.trim().to_owned()),
        _ => Err("规则字段格式无效。".into()),
    }
}

impl ItemRule {
    pub fn reminders(&self) -> Vec<i32> {
        if self.reminder_offsets.is_empty() {
            self.reminder_minutes.into_iter().collect()
        } else {
            self.reminder_offsets.clone()
        }
    }

    pub fn set_reminders(&mut self, leads: Vec<i32>) -> Result<(), String> {
        let normalized = if leads == [0] {
            leads
        } else {
            normalize_leads(leads)?
        };
        self.reminder_minutes = normalized.first().copied();
        self.reminder_offsets = if normalized.len() > 1 {
            normalized
        } else {
            vec![]
        };
        Ok(())
    }

    pub fn checked(mut self) -> Result<Self, String> {
        if !self.kind.is_empty() && !KINDS.contains(&self.kind.as_str())
            || !self.source.is_empty() && !ITEM_SOURCES.contains(&self.source.as_str())
            || !matches!(self.timing.as_str(), "" | "DATED" | "UNDATED")
            || !matches!(self.priority.as_str(), "" | "HIGH" | "NORMAL" | "LOW")
        {
            return Err("规则包含无法识别的来源、类别、日期条件或排序。".into());
        }
        if !self.contains.is_empty() && !checked_text(&self.contains, 1, 40) {
            return Err("规则关键词需要 1 至 40 字。".into());
        }
        if !self.title.is_empty() {
            let literals = slots().replace_all(&self.title, "");
            if !checked_text(&self.title, 1, 80)
                || !(self.title.contains("{title}") || self.title.contains("{content}"))
                || literals.contains(['{', '}', '<', '>'])
            {
                return Err("标题模板需要保留原始标题，并使用可用字段。".into());
            }
        }
        if !self.deadline_marker.is_empty() {
            if self.kind.is_empty() || self.kind == "SCHEDULE" || !self.timing.is_empty() {
                return Err(
                    "截止提示语需要指定作业、报名、资料或其他事项，且不依赖是否已有日期。".into(),
                );
            }
            if !checked_text(&self.deadline_marker, 2, 24) {
                return Err("请输入 2 至 24 字的截止提示语。".into());
            }
        }
        if (self.source == "APP") != self.application.is_some() {
            return Err("应用事项规则需要明确的应用身份。".into());
        }
        if let Some(app) = &self.application {
            if !valid_hash(&app.key) || !checked_text(&app.label, 1, 260) {
                return Err("应用事项规则需要有效的应用身份。".into());
            }
            if !self.deadline_marker.is_empty()
                && (self.kind != "OTHER"
                    || normalize(&self.deadline_marker)
                        .trim_end_matches(':')
                        .trim()
                        .is_empty())
            {
                return Err("应用原文的截止提示语需要指定其他事项。".into());
            }
        }
        if let Some(original) = self.original_text.take() {
            if self.application.is_none() {
                return Err("组合原文条件需要绑定明确的应用。".into());
            }
            self.original_text = Some(original.checked()?);
        }
        if self
            .reminder_minutes
            .is_some_and(|n| !(0..=MAX_MINUTES).contains(&n))
        {
            return Err("提醒时间需为 0 至 10080 分钟。".into());
        }
        if !self.reminder_offsets.is_empty() {
            let leads = std::mem::take(&mut self.reminder_offsets);
            self.set_reminders(leads)?;
        }
        if self.title.is_empty()
            && self.priority.is_empty()
            && self.deadline_marker.is_empty()
            && self.reminder_minutes.is_none()
        {
            return Err("规则缺少可执行动作。".into());
        }
        Ok(self)
    }

    pub fn matches(&self, item: &Facts) -> bool {
        if !self.kind.is_empty() && self.kind != item.kind
            || !self.source.is_empty() && !item.sources.contains(&self.source)
            || !self.timing.is_empty() && (self.timing == "DATED") != item.date.is_some()
        {
            return false;
        }
        if let Some(app) = &self.application {
            return item
                .application_texts
                .get(&app.key)
                .is_some_and(|texts| texts.iter().any(|s| self.matches_original(s)));
        }
        self.original_text.is_none()
            && (self.contains.is_empty()
                || normalize(&format!("{}\n{}", item.title, item.course))
                    .contains(&normalize(&self.contains)))
    }

    fn matches_original(&self, body: &str) -> bool {
        let normalized = normalize(body);
        normalized.contains(&normalize(&self.contains))
            && self
                .original_text
                .as_ref()
                .is_none_or(|words| words.matches(&normalized))
    }

    pub fn json(&self) -> Value {
        let mut row = json!({});
        for (key, value) in [
            ("kind", &self.kind),
            ("source", &self.source),
            ("contains", &self.contains),
            ("timing", &self.timing),
            ("title", &self.title),
            ("priority", &self.priority),
            ("deadlineMarker", &self.deadline_marker),
        ] {
            if !value.is_empty() {
                row[key] = json!(value);
            }
        }
        if !self.reminder_offsets.is_empty() {
            row["reminderOffsets"] = json!(self.reminder_offsets);
        } else if let Some(n) = self.reminder_minutes {
            row["reminderMinutes"] = json!(n);
        }
        if let Some(app) = &self.application {
            row["application"] = json!(app);
        }
        if let Some(original) = &self.original_text {
            row["originalText"] = json!(original);
        }
        row
    }

    fn decode(row: &Value, local: bool) -> Result<Self, String> {
        let fields = row.as_object().ok_or("事项规则需要使用对象格式。")?;
        if fields.keys().any(|key| {
            !matches!(
                key.as_str(),
                "kind"
                    | "source"
                    | "contains"
                    | "timing"
                    | "title"
                    | "priority"
                    | "deadlineMarker"
                    | "reminderMinutes"
                    | "reminderOffsets"
                    | "application"
                    | "originalText"
            )
        }) {
            return Err("规则包含当前应用无法执行的条件或动作。".into());
        }
        if !local && (row.get("application").is_some() || row.get("originalText").is_some()) {
            return Err("请在汇入中明确指定要调整的应用。".into());
        }
        let mut rule = Self {
            kind: text(row, "kind", 12)?.to_uppercase(),
            source: text(row, "source", 12)?.to_uppercase(),
            contains: text(row, "contains", 40)?,
            timing: text(row, "timing", 12)?.to_uppercase(),
            title: text(row, "title", 80)?,
            priority: text(row, "priority", 12)?.to_uppercase(),
            deadline_marker: text(row, "deadlineMarker", 24)?,
            application: row
                .get("application")
                .map(|v| serde_json::from_value(v.clone()))
                .transpose()
                .map_err(|_| "应用身份格式无效。")?,
            original_text: row
                .get("originalText")
                .map(|v| serde_json::from_value(v.clone()))
                .transpose()
                .map_err(|_| "无法识别原文条件。")?,
            ..Self::default()
        };
        if let Some(value) = row.get("reminderMinutes") {
            rule.reminder_minutes = Some(
                serde_json::from_value(value.clone()).map_err(|_| "提醒时间需要填写整数分钟。")?,
            );
        }
        if let Some(value) = row.get("reminderOffsets") {
            if rule.reminder_minutes.is_some() {
                return Err("一次只能设置一套提前提醒时间。".into());
            }
            let leads =
                serde_json::from_value(value.clone()).map_err(|_| "提醒时间需要填写整数分钟。")?;
            rule.reminder_offsets = normalize_leads(leads)?;
        }
        rule.checked()
    }
}

impl ItemRules {
    pub fn from_inbox(inbox: &Inbox) -> Self {
        Self::try_from_inbox(inbox).unwrap_or_default()
    }
    pub fn try_from_inbox(inbox: &Inbox) -> Result<Self, String> {
        Self::stored(inbox.get("rule.itemRules"))
    }

    pub fn write(&self, inbox: &mut Inbox) -> Result<(), String> {
        let checked = Self::decode(&self.json(), true)?;
        inbox.set("rule.itemRules", checked.json().to_string());
        Ok(())
    }

    pub fn json(&self) -> Value {
        json!({"rules":self.rules.iter().map(ItemRule::json).collect::<Vec<_>>()})
    }

    pub fn stored(raw: &str) -> Result<Self, String> {
        if raw.trim().is_empty() {
            return Ok(Self::default());
        }
        if raw.len() > 192_000 {
            return Err("事项规则过长。".into());
        }
        Self::decode(
            &serde_json::from_str(raw).map_err(|_| "无法读取已保存的事项规则。")?,
            true,
        )
    }

    pub fn from_json(v: &Value) -> Result<Self, String> {
        Self::decode(v, false)
    }

    fn decode(v: &Value, local: bool) -> Result<Self, String> {
        if v.get("unsupported").is_some() || v.as_object().is_none_or(|obj| obj.len() != 1) {
            return Err("当前无法表达整条规则。可设置标题、排序、提醒和截止提示语。".into());
        }
        let rows = v
            .get("rules")
            .and_then(Value::as_array)
            .ok_or("缺少有效的事项规则。")?;
        if rows.len() > ITEM_LIMIT {
            return Err("最多可保存 12 条事项规则。".into());
        }
        let mut result = Self::default();
        for row in rows {
            result.append(ItemRule::decode(row, local)?)?;
        }
        Ok(result)
    }

    pub fn append(&mut self, rule: ItemRule) -> Result<(), String> {
        let rule = rule.checked()?;
        if self.rules.len() >= ITEM_LIMIT && !self.rules.contains(&rule) {
            return Err("最多可保存 12 条事项规则。".into());
        }
        self.rules.retain(|r| r != &rule);
        self.rules.push(rule);
        Ok(())
    }

    /// Actions are independent. A later matching title with unavailable
    /// evidence does not erase an earlier valid display title.
    pub fn apply(&self, facts: &Facts) -> Display {
        let mut result = Display {
            title: facts.title.clone(),
            priority: "NORMAL".into(),
            ..Display::default()
        };
        for rule in self.rules.iter().filter(|r| r.matches(facts)) {
            if !rule.title.is_empty() {
                if let Some(title) = format_title(facts, &rule.title) {
                    result.title = title;
                }
            }
            if !rule.priority.is_empty() {
                result.priority.clone_from(&rule.priority);
            }
            if rule.reminder_minutes.is_some() {
                result.reminder_minutes = rule.reminder_minutes;
                result.reminders = rule.reminders();
            }
        }
        result
    }

    pub fn has_reminder_rules(&self) -> bool {
        self.rules.iter().any(|r| r.reminder_minutes.is_some())
    }
    pub fn has_multiple_reminder_rules(&self) -> bool {
        self.rules.iter().any(|r| !r.reminder_offsets.is_empty())
    }
    pub fn has_chapter_title_rules(&self) -> bool {
        self.rules
            .iter()
            .any(|r| r.title.contains("{chapter}") || r.title.contains("{content}"))
    }
    pub fn has_application_rules(&self) -> bool {
        self.rules.iter().any(|r| r.application.is_some())
    }
    pub fn has_original_text_rules(&self) -> bool {
        self.rules.iter().any(|r| r.original_text.is_some())
    }
    pub fn has_application_deadline_markers(&self) -> bool {
        self.rules
            .iter()
            .any(|r| r.application.is_some() && !r.deadline_marker.is_empty())
    }
    pub fn has_deadline_marker(&self, kind: &str) -> bool {
        self.rules
            .iter()
            .any(|r| r.kind == kind && !r.deadline_marker.is_empty())
    }

    pub fn without_applications(&self) -> Self {
        Self {
            rules: self
                .rules
                .iter()
                .filter(|r| r.application.is_none())
                .cloned()
                .collect(),
        }
    }
    pub fn retaining_applications(&self, previous: &Self) -> Result<Self, String> {
        if self.has_application_rules() {
            return Err("请在汇入中明确指定要调整的应用。".into());
        }
        let mut next = self.clone();
        for rule in previous.rules.iter().filter(|r| r.application.is_some()) {
            next.append(rule.clone())?;
        }
        Ok(next)
    }

    pub fn display(&self, item: &Item) -> Display {
        self.display_on(item, item_date(item))
    }
    pub fn display_on(&self, item: &Item, date: Option<NaiveDate>) -> Display {
        if self.rules.is_empty() {
            return Display {
                title: item.title.clone(),
                priority: "NORMAL".into(),
                ..Display::default()
            };
        }
        self.apply(&Facts::resolve(item, date, None))
    }

    pub fn display_on_with_default(
        &self,
        item: &Item,
        date: Option<NaiveDate>,
        fallback: i32,
    ) -> Display {
        let mut display = self.display_on(item, date);
        if let Some(n) = item.reminder_override {
            display.reminders = vec![n];
        } else if display.reminders.is_empty() {
            display.reminders = vec![fallback];
        }
        display.reminder_minutes = display.reminders.first().copied();
        display
    }

    pub fn reminder_leads(&self, item: &Item, fallback: i32) -> Vec<i32> {
        let leads = self.display(item).reminders;
        if leads.is_empty() {
            vec![fallback]
        } else {
            leads
        }
    }
    pub fn reminder_minutes(&self, item: &Item, fallback: i32) -> i32 {
        self.display(item).reminder_minutes.unwrap_or(fallback)
    }

    pub fn deadline_markers(&self, item: &Item) -> Vec<DeadlineMarker> {
        if !self.has_deadline_marker(&item.kind) {
            return vec![];
        }
        self.deadline_markers_for(&Facts::from_item(item))
    }
    pub fn deadline_markers_for(&self, facts: &Facts) -> Vec<DeadlineMarker> {
        let mut markers = Vec::new();
        for r in self.rules.iter().filter(|r| {
            r.application.is_none() && !r.deadline_marker.is_empty() && r.matches(facts)
        }) {
            unique_push(
                &mut markers,
                DeadlineMarker {
                    source: (!r.source.is_empty()).then(|| r.source.clone()),
                    text: r.deadline_marker.clone(),
                },
            );
        }
        markers
    }

    /// The caller must present the verified receipt for this exact original.
    pub fn application_deadline_markers(
        &self,
        kind: &str,
        application_key: &str,
        original_body: &str,
    ) -> Vec<DeadlineMarker> {
        if kind != "OTHER" || !valid_hash(application_key) {
            return vec![];
        }
        let mut markers = Vec::new();
        for r in self.rules.iter().filter(|r| {
            r.kind == kind
                && !r.deadline_marker.is_empty()
                && r.application
                    .as_ref()
                    .is_some_and(|a| a.key == application_key)
                && r.matches_original(original_body)
        }) {
            unique_push(
                &mut markers,
                DeadlineMarker {
                    source: Some("APP".into()),
                    text: r.deadline_marker.clone(),
                },
            );
        }
        markers
    }
}
