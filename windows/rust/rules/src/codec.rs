use crate::chat::{chat_source, names};
use crate::{
    checked_text, keywords, ordered, set, unique_push, valid_address, validate_words,
    ApplicationBinding, ChatAddition, Rule, Scope, WebsiteName, KINDS, SOURCES,
};
use easyddl_course_links::Provider;
use easyddl_domain::Inbox;
use serde::de::DeserializeOwned;
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, BTreeSet};

fn bool_field(inbox: &Inbox, name: &str, default: bool) -> Result<bool, String> {
    match inbox.fields.get(name).map(|s| s.to_ascii_lowercase()) {
        None => Ok(default),
        Some(s) if s == "true" => Ok(true),
        Some(s) if s == "false" => Ok(false),
        _ => Err("汇入开关设置无效。".into()),
    }
}

fn read<T: DeserializeOwned>(v: &Value, name: &str) -> Result<T, String> {
    serde_json::from_value(v.get(name).cloned().ok_or("汇入规则缺少必要字段。")?)
        .map_err(|_| "汇入规则字段格式无效。".into())
}
fn optional<T: DeserializeOwned + Default>(v: &Value, name: &str) -> Result<T, String> {
    if v.get(name).is_none() {
        return Ok(T::default());
    }
    read(v, name)
}
fn parse_json(raw: &str, array: bool) -> Result<Value, String> {
    if raw.trim().is_empty() {
        return Ok(if array { json!([]) } else { json!({}) });
    }
    if raw.len() > 512_000 {
        return Err("汇入规则内容过长。".into());
    }
    serde_json::from_str(raw).map_err(|_| "无法读取已保存的汇入规则。".into())
}
fn encoded(value: &Value) -> String {
    if value.as_array().is_some_and(Vec::is_empty) || value.as_object().is_some_and(Map::is_empty) {
        String::new()
    } else {
        value.to_string()
    }
}
fn names_field(v: &Value, key: &str) -> Result<BTreeSet<String>, String> {
    let rows: Vec<String> = read(v, key)?;
    let result: BTreeSet<String> = rows.iter().cloned().collect();
    if rows.len() != result.len() {
        return Err("汇入范围包含重复选项。".into());
    }
    Ok(result)
}
fn enum_property(inbox: &Inbox, name: &str, default: &[&str]) -> BTreeSet<String> {
    inbox
        .fields
        .get(name)
        .map(|raw| {
            raw.split(',')
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_owned)
                .collect()
        })
        .unwrap_or_else(|| set(default))
}

impl Scope {
    pub fn json(&self) -> Value {
        let mut value = json!({"kinds":ordered(&self.kinds,KINDS),"keywords":self.keywords});
        if self.require_all_keywords {
            value["requireAllKeywords"] = json!(true);
        }
        if !self.excluded_keywords.is_empty() {
            value["excludedKeywords"] = json!(self.excluded_keywords);
        }
        if !self.topic_keywords.is_empty() {
            value["topicKeywords"] = json!(self.topic_keywords);
        }
        if self.calendar {
            value["calendar"] = json!(true);
        }
        value
    }

    pub fn from_json(value: &Value) -> Result<Self, String> {
        let mut scope: Self =
            serde_json::from_value(value.clone()).map_err(|_| "来源范围的字段格式无效。")?;
        scope.validate()?;
        scope.normalize();
        Ok(scope)
    }
}

fn decode_scopes(v: &Value, web: bool) -> Result<BTreeMap<String, Scope>, String> {
    let mut result = BTreeMap::new();
    for (key, raw) in v.as_object().ok_or("无法读取来源专属规则。")? {
        let mut scope = Scope::from_json(raw)?;
        if web {
            if !valid_address(key) {
                return Err("已保存的网页源地址无效。".into());
            }
            if raw.get("calendar").is_none() {
                scope.calendar = scope.kinds == set(&["SCHEDULE"]);
            }
        } else if !SOURCES.contains(&key.as_str()) || scope.calendar {
            return Err("无法识别指定的汇入来源。".into());
        }
        result.insert(key.to_string(), scope);
    }
    Ok(result)
}

fn decode_groups(value: &Value) -> Result<BTreeMap<String, Vec<String>>, String> {
    let map: BTreeMap<String, Vec<String>> =
        serde_json::from_value(value.clone()).map_err(|_| "无法读取群聊范围。")?;
    let mut result = BTreeMap::new();
    for (source, groups) in map {
        if !chat_source(&source) {
            return Err("仅 QQ 和微信支持群聊范围。".into());
        }
        let groups = names(&groups)?;
        if !groups.is_empty() {
            result.insert(source, groups);
        }
    }
    Ok(result)
}

fn decode_additions(value: &Value) -> Result<Vec<ChatAddition>, String> {
    let rows = value.as_array().ok_or("无法读取追加群聊范围。")?;
    if rows.len() > 16 {
        return Err("最多保存 16 条追加群聊范围。".into());
    }
    let mut out = Vec::new();
    for row in rows {
        let a = ChatAddition {
            source: read(row, "source")?,
            groups: names(&read::<Vec<String>>(row, "groups")?)?,
            scope: Scope::from_json(row)?,
            exclusive: optional(row, "exclusive")?,
            requires_course_match: optional(row, "requiresCourseMatch")?,
        };
        a.validate()?;
        unique_push(&mut out, a);
    }
    Ok(out)
}

fn website_names(raw: &str) -> BTreeMap<String, WebsiteName> {
    let mut names = BTreeMap::new();
    if let Ok(Value::Object(values)) = parse_json(raw, false) {
        for (key, v) in values {
            let Ok(mut name) = serde_json::from_value::<WebsiteName>(v) else {
                continue;
            };
            if !valid_address(&key)
                || !pattern!(r"^[\p{L}\p{N}][\p{L}\p{N} .+&_-]{1,47}$").is_match(&name.publisher)
                || !matches!(
                    name.section.as_str(),
                    "ANY" | "BLOG" | "NEWS" | "RELEASES" | "NOTICES"
                )
            {
                continue;
            }
            if !valid_address(&name.discovery_address) {
                name.discovery_address.clear();
            }
            names.insert(key, name);
        }
    }
    names
}

pub(crate) fn applications(inbox: &Inbox) -> BTreeMap<String, ApplicationBinding> {
    let mut map = BTreeMap::new();
    let Ok(Value::Object(values)) = parse_json(inbox.get("application.bindings"), false) else {
        return map;
    };
    for (id, value) in values {
        if !checked_text(&id, 1, 512) {
            continue;
        }
        let Ok(binding) = serde_json::from_value::<ApplicationBinding>(value) else {
            continue;
        };
        if !checked_text(&binding.label, 1, 120)
            || binding.scope.calendar
            || binding.scope.validate().is_err()
        {
            continue;
        }
        map.insert(crate::application_key(&id), binding);
    }
    map
}

impl Rule {
    pub fn validate(&self) -> Result<(), String> {
        if self.sources.iter().any(|s| !SOURCES.contains(&s.as_str()))
            || self.kinds.iter().any(|k| !KINDS.contains(&k.as_str()))
        {
            return Err("汇入来源或事项类别无效。".into());
        }
        if !(0..=168).contains(&self.reminder_hours) {
            return Err("提醒时间支持 0 至 168 小时。".into());
        }
        if self
            .course_providers
            .iter()
            .any(|p| Provider::parse(p).is_none())
        {
            return Err("课程平台无效。".into());
        }
        for words in [
            &self.keywords,
            &self.excluded_keywords,
            &self.topic_keywords,
        ] {
            validate_words(words)?;
        }
        if !self.kinds.contains("OTHER") && !self.topic_keywords.is_empty() {
            return Err("主题词需要选择「其他主题」。".into());
        }
        for (source, scope) in &self.scopes {
            scope.validate()?;
            if !self.sources.contains(source)
                || !scope.kinds.is_subset(&self.kinds)
                || scope.calendar
            {
                return Err("来源专属规则超出汇入范围。".into());
            }
        }
        for (source, groups) in &self.chat_groups {
            if !chat_source(source) || !self.sources.contains(source) {
                return Err("群聊范围超出汇入来源。".into());
            }
            names(groups)?;
        }
        if self.chat_additions.len() > 16 {
            return Err("最多保存 16 条追加群聊范围。".into());
        }
        let mut seen = BTreeSet::new();
        for addition in &self.chat_additions {
            addition.validate()?;
            if addition.exclusive
                && !seen.insert((&addition.source, crate::compact(&addition.groups[0])))
            {
                return Err("一个群只能保存一条专属范围。".into());
            }
        }
        for (address, scope) in &self.web_scopes {
            if !valid_address(address) {
                return Err("请输入有效的 HTTPS 地址。".into());
            }
            scope.validate()?;
        }
        if self.verified_websites.len() > 12
            || self
                .verified_websites
                .iter()
                .any(|address| !valid_address(address))
        {
            return Err("已验证的网页源列表无效。".into());
        }
        Ok(())
    }

    pub(crate) fn checked(mut self) -> Result<Self, String> {
        self.require_all_keywords &= !self.keywords.is_empty();
        if !self.kinds.contains("OTHER") {
            self.topic_keywords.clear();
        }
        self.current_qq_courses &= self.sources.contains("QQ")
            && self
                .scopes
                .get("QQ")
                .map_or(&self.kinds, |s| &s.kinds)
                .contains("HOMEWORK");
        self.website_names
            .retain(|a, _| self.verified_websites.contains(a));
        self.validate()?;
        Ok(self)
    }

    pub fn try_from_inbox(inbox: &Inbox) -> Result<Self, String> {
        let mut rule = Self {
            sources: enum_property(inbox, "rule.sources", crate::STANDARD_SOURCES),
            kinds: enum_property(inbox, "rule.kinds", KINDS),
            reminder_hours: inbox
                .fields
                .get("rule.hours")
                .map(|s| s.parse::<i32>())
                .transpose()
                .map_err(|_| "提醒时间格式无效。")?
                .unwrap_or(24),
            notify_changes: bool_field(inbox, "rule.change", true)?,
            keywords: keywords(inbox.get("rule.keywords"))?,
            excluded_keywords: keywords(inbox.get("rule.excludedKeywords"))?,
            topic_keywords: keywords(inbox.get("rule.topicKeywords"))?,
            require_all_keywords: bool_field(inbox, "rule.requireAllKeywords", false)?,
            scopes: decode_scopes(&parse_json(inbox.get("rule.sourceScopes"), false)?, false)?,
            chat_groups: decode_groups(&parse_json(inbox.get("rule.chatGroups"), false)?)?,
            chat_additions: decode_additions(&parse_json(inbox.get("rule.chatAdditions"), true)?)?,
            current_qq_courses: bool_field(inbox, "rule.currentQqCourses", false)?,
            web_scopes: decode_scopes(&parse_json(inbox.get("rule.webScopes"), false)?, true)?,
            verified_websites: inbox
                .get("rule.verifiedWebsites")
                .lines()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_owned)
                .collect(),
            website_names: website_names(inbox.get("rule.websiteNames")),
            course_providers: enum_property(inbox, "rule.courseProviders", &[]),
            applications: applications(inbox),
            ..Self::empty()
        };
        let count = inbox
            .get("feeds")
            .parse::<usize>()
            .unwrap_or_default()
            .min(12);
        for i in 0..count {
            let addr = inbox.get(&format!("feed.{i}"));
            if valid_address(addr) {
                rule.configured_feeds.insert(addr.to_owned());
            }
        }
        rule.checked()
    }

    /// Invalid persisted scopes fail closed. A pristine inbox uses the common
    /// defaults, but a broken restriction must not activate unrelated sources.
    pub fn from_inbox(inbox: &Inbox) -> Self {
        Self::try_from_inbox(inbox).unwrap_or_else(|_| Self {
            reminder_hours: 0,
            notify_changes: false,
            ..Self::empty()
        })
    }

    pub fn write(&self, inbox: &mut Inbox) -> Result<(), String> {
        self.validate()?;
        inbox.set("rule.sources", ordered(&self.sources, SOURCES).join(","));
        inbox.set("rule.kinds", ordered(&self.kinds, KINDS).join(","));
        inbox.set("rule.hours", self.reminder_hours);
        inbox.set("rule.change", self.notify_changes);
        inbox.set("rule.keywords", self.keywords.join("\n"));
        inbox.set(
            "rule.requireAllKeywords",
            self.require_all_keywords && !self.keywords.is_empty(),
        );
        inbox.set("rule.excludedKeywords", self.excluded_keywords.join("\n"));
        inbox.set("rule.topicKeywords", self.topic_keywords.join("\n"));
        inbox.set("rule.sourceScopes", encoded(&self.source_scopes_json()));
        inbox.set("rule.chatGroups", encoded(&json!(self.chat_groups)));
        inbox.set("rule.chatAdditions", encoded(&self.additions_json()));
        inbox.set("rule.webScopes", encoded(&self.web_scopes_json()));
        inbox.set(
            "rule.verifiedWebsites",
            self.verified_websites
                .iter()
                .cloned()
                .collect::<Vec<_>>()
                .join("\n"),
        );
        inbox.set("rule.websiteNames", encoded(&json!(self.website_names)));
        inbox.set(
            "rule.courseProviders",
            self.course_providers
                .iter()
                .cloned()
                .collect::<Vec<_>>()
                .join(","),
        );
        inbox.set(
            "rule.currentQqCourses",
            self.current_qq_courses && self.for_source("QQ").kinds.contains("HOMEWORK"),
        );
        Ok(())
    }

    fn source_scopes_json(&self) -> Value {
        Value::Object(
            SOURCES
                .iter()
                .filter_map(|s| {
                    self.scopes
                        .get(*s)
                        .map(|scope| (s.to_string(), scope.json()))
                })
                .collect(),
        )
    }

    fn web_scopes_json(&self) -> Value {
        Value::Object(
            self.web_scopes
                .iter()
                .map(|(key, scope)| {
                    let mut value = scope.json();
                    value["calendar"] = json!(scope.calendar);
                    (key.clone(), value)
                })
                .collect(),
        )
    }

    fn additions_json(&self) -> Value {
        Value::Array(
            self.chat_additions
                .iter()
                .map(|a| {
                    let mut value = a.scope.json();
                    value["source"] = json!(a.source);
                    value["groups"] = json!(a.groups);
                    if a.exclusive {
                        value["exclusive"] = json!(true);
                    }
                    if a.requires_course_match {
                        value["requiresCourseMatch"] = json!(true);
                    }
                    value
                })
                .collect(),
        )
    }

    /// ModelRules wire format. Local URLs and account bindings stay private.
    pub fn json(&self) -> Value {
        let mut out = json!({
            "sources":ordered(&self.sources,SOURCES),"kinds":ordered(&self.kinds,KINDS),
            "reminderHours":self.reminder_hours,"notifyChanges":self.notify_changes,
            "keywords":self.keywords,"excludedKeywords":self.excluded_keywords,"topicKeywords":self.topic_keywords,
            "scopes":self.source_scopes_json(),"chatGroups":self.chat_groups,"currentQqCourses":self.current_qq_courses
        });
        if self.require_all_keywords {
            out["requireAllKeywords"] = json!(true);
        }
        out
    }

    pub fn from_json(v: &Value) -> Result<Self, String> {
        let rule = Self {
            sources: names_field(v, "sources")?,
            kinds: names_field(v, "kinds")?,
            reminder_hours: read(v, "reminderHours")?,
            notify_changes: read(v, "notifyChanges")?,
            keywords: read(v, "keywords")?,
            excluded_keywords: optional(v, "excludedKeywords")?,
            topic_keywords: optional(v, "topicKeywords")?,
            require_all_keywords: optional(v, "requireAllKeywords")?,
            current_qq_courses: optional(v, "currentQqCourses")?,
            scopes: v
                .get("scopes")
                .map(|s| decode_scopes(s, false))
                .transpose()?
                .unwrap_or_default(),
            chat_groups: v
                .get("chatGroups")
                .map(decode_groups)
                .transpose()?
                .unwrap_or_default(),
            ..Self::empty()
        };
        if rule.kinds.is_empty() || rule.sources.is_empty() || rule.sources.contains("APP") {
            return Err("请指定汇入来源和事项类别，应用通知需单独选择。".into());
        }
        if !rule.kinds.contains("OTHER") && !rule.topic_keywords.is_empty() {
            return Err("主题词需要选择「其他主题」。".into());
        }
        rule.checked()
    }

    /// SyncRules intentionally uses JSON strings inside JSON and lexically
    /// sorted enum names. Device-local website metadata stays out of this wire.
    pub fn encode_intake(&self) -> Value {
        let mut out = json!({
            "sources":self.sources,"kinds":self.kinds,"reminderHours":self.reminder_hours,"notifyChanges":self.notify_changes,
            "keywords":self.keywords,"exclude":self.excluded_keywords,"topics":self.topic_keywords,"qqCurrentTerm":self.current_qq_courses,
            "scopes":encoded(&self.source_scopes_json()),"chatGroups":encoded(&json!(self.chat_groups)),
            "chatAdditions":encoded(&self.additions_json()),"courseProviders":self.course_providers
        });
        if self.require_all_keywords {
            out["requireAllKeywords"] = json!(true);
        }
        out
    }

    pub fn decode_intake(v: &Value) -> Result<Self, String> {
        let rule = Self {
            sources: names_field(v, "sources")?,
            kinds: names_field(v, "kinds")?,
            reminder_hours: read(v, "reminderHours")?,
            notify_changes: read(v, "notifyChanges")?,
            keywords: read(v, "keywords")?,
            excluded_keywords: read(v, "exclude")?,
            topic_keywords: read(v, "topics")?,
            require_all_keywords: optional(v, "requireAllKeywords")?,
            current_qq_courses: read(v, "qqCurrentTerm")?,
            scopes: decode_scopes(&parse_json(&read::<String>(v, "scopes")?, false)?, false)?,
            chat_groups: decode_groups(&parse_json(&read::<String>(v, "chatGroups")?, false)?)?,
            chat_additions: decode_additions(&parse_json(
                &read::<String>(v, "chatAdditions")?,
                true,
            )?)?,
            course_providers: names_field(v, "courseProviders")?,
            ..Self::empty()
        };
        rule.checked()
    }

    pub fn restore_intake(&self, local: &Rule) -> Rule {
        Self {
            web_scopes: local.web_scopes.clone(),
            verified_websites: local.verified_websites.clone(),
            website_names: local.website_names.clone(),
            applications: local.applications.clone(),
            configured_feeds: local.configured_feeds.clone(),
            ..self.clone()
        }
    }
}
