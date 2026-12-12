use crate::{checked_text, extra, merge_words, normalize, ordered, set, without_links};
use easyddl_course_links::{Provider, ACTIVE_PROVIDERS};
use easyddl_domain::Input;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

pub const KINDS: &[&str] = &["HOMEWORK", "EVENT", "REFERENCE", "OTHER", "SCHEDULE"];
pub const SOURCES: &[&str] = &["QQ", "WECHAT", "CHAOXING", "IMPORT", "APP"];
pub const STANDARD_SOURCES: &[&str] = &["QQ", "WECHAT", "CHAOXING", "IMPORT"];
pub const ITEM_SOURCES: &[&str] = &["QQ", "WECHAT", "CHAOXING", "WEB", "IMPORT", "APP"];
pub const MAX_MINUTES: i32 = 7 * 24 * 60;
pub const MAX_LEADS: usize = 8;

pub fn source_label(source: &str) -> &str {
    match source {
        "QQ" => "QQ",
        "WECHAT" => "微信",
        "CHAOXING" => "学习通",
        "IMPORT" => "手动导入",
        "WEB" => "网页",
        "APP" => "应用通知",
        _ => source,
    }
}

pub fn kind_label(kind: &str) -> &str {
    match kind {
        "HOMEWORK" => "作业",
        "EVENT" => "报名",
        "REFERENCE" => "资料",
        "OTHER" => "其他主题",
        "SCHEDULE" => "日程",
        _ => kind,
    }
}

/// Group conditions are local to this entry. Global exclusions still apply.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Scope {
    pub kinds: BTreeSet<String>,
    pub keywords: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub excluded_keywords: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub topic_keywords: Vec<String>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub calendar: bool,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub require_all_keywords: bool,
}

impl Scope {
    pub fn new(kinds: &[&str]) -> Self {
        Self {
            kinds: set(kinds),
            ..Self::default()
        }
    }

    pub fn summary(&self) -> String {
        let mut parts = vec![ordered(&self.kinds, KINDS)
            .into_iter()
            .map(kind_label)
            .collect::<Vec<_>>()
            .join("、")];
        for (label, words) in [
            (
                if self.require_all_keywords {
                    "同时包含"
                } else {
                    "关键词"
                },
                &self.keywords,
            ),
            ("主题词", &self.topic_keywords),
            ("排除", &self.excluded_keywords),
        ] {
            if !words.is_empty() {
                parts.push(format!("{label} {}", words.join("、")));
            }
        }
        parts.join(" · ")
    }

    pub fn validate(&self) -> Result<(), String> {
        if self.kinds.is_empty() || self.kinds.iter().any(|k| !KINDS.contains(&k.as_str())) {
            return Err("来源至少需要一种有效的事项类别。".into());
        }
        if self.calendar && (self.kinds.len() != 1 || !self.kinds.contains("SCHEDULE")) {
            return Err("日历范围只能包含日程。".into());
        }
        if !self.topic_keywords.is_empty() && !self.kinds.contains("OTHER") {
            return Err("主题词需要选择「其他主题」。".into());
        }
        validate_words(&self.keywords)?;
        validate_words(&self.excluded_keywords)?;
        validate_words(&self.topic_keywords)
    }

    pub(crate) fn normalize(&mut self) {
        self.require_all_keywords &= !self.keywords.is_empty();
        if !self.kinds.contains("OTHER") {
            self.topic_keywords.clear();
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChatAddition {
    pub source: String,
    pub groups: Vec<String>,
    #[serde(flatten)]
    pub scope: Scope,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub exclusive: bool,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub requires_course_match: bool,
}
pub type Addition = ChatAddition;

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct WebsiteName {
    pub publisher: String,
    pub section: String,
    #[serde(rename = "entry", default, skip_serializing_if = "String::is_empty")]
    pub discovery_address: String,
}

impl WebsiteName {
    pub fn label(&self) -> String {
        let section = match self.section.as_str() {
            "BLOG" => "官方博客",
            "NEWS" => "公开公告",
            "RELEASES" => "版本发布",
            "NOTICES" => "通知公告",
            _ => "官方网页",
        };
        format!("{} {section}", self.publisher)
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ApplicationBinding {
    pub label: String,
    pub scope: Scope,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Rule {
    pub sources: BTreeSet<String>,
    pub kinds: BTreeSet<String>,
    pub reminder_hours: i32,
    pub notify_changes: bool,
    pub keywords: Vec<String>,
    pub excluded_keywords: Vec<String>,
    pub topic_keywords: Vec<String>,
    pub require_all_keywords: bool,
    pub scopes: BTreeMap<String, Scope>,
    pub chat_groups: BTreeMap<String, Vec<String>>,
    pub web_scopes: BTreeMap<String, Scope>,
    pub verified_websites: BTreeSet<String>,
    pub current_qq_courses: bool,
    pub chat_additions: Vec<ChatAddition>,
    pub website_names: BTreeMap<String, WebsiteName>,
    pub course_providers: BTreeSet<String>,
    /// Local authorization context. Never included in a model request or sync.
    pub applications: BTreeMap<String, ApplicationBinding>,
    pub configured_feeds: BTreeSet<String>,
}

impl Default for Rule {
    fn default() -> Self {
        Self {
            sources: set(STANDARD_SOURCES),
            kinds: set(KINDS),
            reminder_hours: 24,
            notify_changes: true,
            ..Self::empty()
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Exclusion {
    Source,
    Kind,
    ExcludedWord,
    RequiredWord,
    Topic,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Admission {
    pub exclusion: Option<Exclusion>,
    pub word: String,
}

impl Admission {
    fn excluded(reason: Exclusion, word: &str) -> Self {
        Self {
            exclusion: Some(reason),
            word: word.into(),
        }
    }
    pub fn included(&self) -> bool {
        self.exclusion.is_none()
    }
}

pub(crate) fn validate_words(words: &[String]) -> Result<(), String> {
    if words.len() > 8
        || words
            .iter()
            .any(|w| !checked_text(w, 1, 40) || w.contains(['、', ',', '，']))
    {
        return Err("最多 8 个关键词，每个不超过 40 字。".into());
    }
    Ok(())
}

pub fn keywords(text: &str) -> Result<Vec<String>, String> {
    let mut out = Vec::new();
    for word in text
        .split(['、', ',', '，', '\r', '\n'])
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        crate::unique_push(&mut out, word.to_string());
        if out.len() > 8 {
            return Err("最多 8 个关键词，每个不超过 40 字。".into());
        }
    }
    validate_words(&out)?;
    Ok(out)
}

impl Rule {
    pub fn empty() -> Self {
        Self {
            sources: BTreeSet::new(),
            kinds: BTreeSet::new(),
            reminder_hours: 24,
            notify_changes: true,
            keywords: vec![],
            excluded_keywords: vec![],
            topic_keywords: vec![],
            require_all_keywords: false,
            scopes: BTreeMap::new(),
            chat_groups: BTreeMap::new(),
            web_scopes: BTreeMap::new(),
            verified_websites: BTreeSet::new(),
            current_qq_courses: false,
            chat_additions: vec![],
            website_names: BTreeMap::new(),
            course_providers: BTreeSet::new(),
            applications: BTreeMap::new(),
            configured_feeds: BTreeSet::new(),
        }
    }

    pub fn from_scope(source: &str, scope: Scope, exclusions: Vec<String>) -> Self {
        Self {
            sources: set(&[source]),
            kinds: scope.kinds.clone(),
            scopes: BTreeMap::from([(source.to_owned(), scope)]),
            excluded_keywords: exclusions,
            ..Self::empty()
        }
    }

    pub fn uses_source(&self, source: &str) -> bool {
        self.sources.contains(source) || self.chat_additions.iter().any(|a| a.source == source)
    }

    pub fn includes_kind(&self, kind: &str) -> bool {
        self.kinds.contains(kind)
            || self
                .chat_additions
                .iter()
                .any(|a| a.scope.kinds.contains(kind))
    }

    pub fn filter_scope(&self) -> Scope {
        Scope {
            kinds: self.kinds.clone(),
            keywords: self.keywords.clone(),
            excluded_keywords: self.excluded_keywords.clone(),
            topic_keywords: self.topic_keywords.clone(),
            calendar: false,
            require_all_keywords: self.require_all_keywords,
        }
    }

    pub(crate) fn local_scope(&self, source: &str) -> Scope {
        self.scopes.get(source).cloned().unwrap_or_else(|| {
            let mut scope = self.filter_scope();
            scope.excluded_keywords.clear();
            scope
        })
    }

    pub(crate) fn route(
        &self,
        source: &str,
        scope: &Scope,
        groups: &[String],
        current: bool,
    ) -> Self {
        let mut route = Self {
            sources: set(&[source]),
            kinds: scope.kinds.clone(),
            reminder_hours: self.reminder_hours,
            notify_changes: self.notify_changes,
            keywords: scope.keywords.clone(),
            excluded_keywords: merge_words(&self.excluded_keywords, &scope.excluded_keywords),
            topic_keywords: scope.topic_keywords.clone(),
            require_all_keywords: scope.require_all_keywords,
            current_qq_courses: current && source == "QQ" && scope.kinds.contains("HOMEWORK"),
            ..Self::empty()
        };
        if !groups.is_empty() {
            route.chat_groups.insert(source.into(), groups.to_vec());
        }
        route
    }

    pub fn for_source(&self, source: &str) -> Self {
        if !self.sources.contains(source) {
            return Self {
                reminder_hours: self.reminder_hours,
                notify_changes: self.notify_changes,
                ..Self::empty()
            };
        }
        let mut scope = self.local_scope(source);
        if scope.topic_keywords.is_empty() && scope.kinds.contains("OTHER") {
            scope.topic_keywords.clone_from(&self.topic_keywords);
        }
        self.route(source, &scope, self.groups(source), self.current_qq_courses)
    }

    pub fn for_web(&self, address: &str) -> Self {
        let Some(scope) = self
            .web_scopes
            .get(address)
            .filter(|_| self.uses_web(address))
        else {
            return self.for_source("IMPORT");
        };
        let mut scoped = scope.clone();
        if let Some(defaults) = self.scopes.get("IMPORT") {
            scoped.excluded_keywords =
                merge_words(&defaults.excluded_keywords, &scoped.excluded_keywords);
        }
        if scoped.topic_keywords.is_empty() && scoped.kinds.contains("OTHER") {
            scoped.topic_keywords.clone_from(&self.topic_keywords);
        }
        self.route("IMPORT", &scoped, &[], false)
    }

    pub fn calendar_feed(&self, address: &str) -> bool {
        self.web_scopes.get(address).is_some_and(|s| s.calendar)
    }

    pub fn uses_web(&self, address: &str) -> bool {
        self.sources.contains("IMPORT") || self.calendar_feed(address)
    }

    pub fn active_web_feeds(&self, addresses: &[String]) -> Vec<String> {
        addresses
            .iter()
            .filter(|a| self.uses_web(a))
            .cloned()
            .collect()
    }

    pub fn keep_web_scopes(&mut self, addresses: &[String]) {
        self.web_scopes.retain(|a, _| addresses.contains(a));
        self.verified_websites.retain(|a| addresses.contains(a));
        self.website_names
            .retain(|a, _| self.verified_websites.contains(a));
        self.configured_feeds = addresses.iter().cloned().collect();
    }

    pub fn course_homework(&self, provider: &str) -> bool {
        self.sources.contains("CHAOXING")
            && self
                .scopes
                .get("CHAOXING")
                .map_or(&self.kinds, |s| &s.kinds)
                .contains("HOMEWORK")
            && (provider.is_empty()
                || Provider::parse(provider).is_some()
                    && (self.course_providers.is_empty()
                        || self.course_providers.contains(provider)))
    }

    pub fn course_catalog_only(&self, provider: &str) -> bool {
        provider == "UCAS"
            && !self.course_homework(provider)
            && (self.uses_automatic_qq_courses()
                || !self.named_homework_groups("QQ").is_empty()
                || !self.named_homework_groups("WECHAT").is_empty())
    }

    pub fn course_source_label(&self) -> String {
        if !self.course_homework("") {
            return "课程作业".into();
        }
        [Provider::Chaoxing, Provider::Ucas]
            .into_iter()
            .filter(|p| {
                if self.course_providers.is_empty() {
                    ACTIVE_PROVIDERS.contains(p)
                } else {
                    self.course_providers.contains(p.name())
                }
            })
            .map(|p| {
                format!(
                    "{}{}",
                    p.label(),
                    if p.active() { "" } else { "（已暂停）" }
                )
            })
            .collect::<Vec<_>>()
            .join("、")
    }

    pub fn accepts(
        &self,
        source: &str,
        kind: &str,
        context: &str,
        body: &str,
        related_title: &str,
    ) -> bool {
        self.admission(source, kind, context, body, related_title)
            .included()
    }

    /// Context and incoming body can exclude, while a related title can only
    /// help fulfill inclusion words. A URL alone never proves a topic match.
    pub fn admission(
        &self,
        source: &str,
        kind: &str,
        context: &str,
        body: &str,
        related_title: &str,
    ) -> Admission {
        if !self.sources.contains(source) {
            return Admission::excluded(Exclusion::Source, "");
        }
        let scope = self.scopes.get(source);
        if !scope.map_or(&self.kinds, |s| &s.kinds).contains(kind) {
            return Admission::excluded(Exclusion::Kind, "");
        }
        let words = scope.map_or(&self.keywords, |s| &s.keywords);
        let all = scope.map_or(self.require_all_keywords, |s| s.require_all_keywords);
        let topics = scope
            .filter(|s| !s.topic_keywords.is_empty())
            .map_or(&self.topic_keywords, |s| &s.topic_keywords);
        let topic = kind == "OTHER" && !topics.is_empty();
        if !topic
            && words.is_empty()
            && self.excluded_keywords.is_empty()
            && scope.is_none_or(|s| s.excluded_keywords.is_empty())
        {
            return Admission::default();
        }
        let incoming = normalize(&format!("{context}\n{body}"));
        if let Some(word) = self
            .excluded_keywords
            .iter()
            .chain(scope.into_iter().flat_map(|s| &s.excluded_keywords))
            .find(|w| incoming.contains(&normalize(w)))
        {
            return Admission::excluded(Exclusion::ExcludedWord, word);
        }
        if topic {
            let text = normalize(&without_links(body));
            if !topics.iter().any(|w| text.contains(&normalize(w))) {
                return Admission::excluded(Exclusion::Topic, "");
            }
            if source != "APP" && !all {
                return Admission::default();
            }
        }
        let searchable = format!("{}\n{}", incoming, normalize(related_title));
        if all {
            if let Some(missing) = words.iter().find(|w| !searchable.contains(&normalize(w))) {
                return Admission::excluded(Exclusion::RequiredWord, missing);
            }
        } else if !words.is_empty() && !words.iter().any(|w| searchable.contains(&normalize(w))) {
            return Admission::excluded(Exclusion::RequiredWord, "");
        }
        Admission::default()
    }

    /// A route is a fresh projection of the current settings, never a grant
    /// from an incoming message. History readers may present the route that
    /// authorized their read. Recheck it to reject results from stale jobs.
    fn input_routes(&self, input: &Input, kind: &str) -> Vec<Self> {
        let e = &input.evidence;
        match e.channel.as_str() {
            source @ ("QQ" | "WECHAT") => {
                let name = extra(input, "group");
                let group = if name.is_empty() {
                    e.origin.as_str()
                } else {
                    name
                };
                let confirmed = extra(input, "confirmedRoute");
                let mut routes = if confirmed.is_empty() {
                    self.chat_routes_for_group(source, group)
                } else {
                    let route = serde_json::from_str(confirmed)
                        .ok()
                        .and_then(|v| Self::from_json(&v).ok());
                    route
                        .filter(|route| self.accepts_chat_route(source, group, route))
                        .into_iter()
                        .collect()
                };
                if kind == "HOMEWORK" && extra(input, "courseMatch") != "true" {
                    routes.retain(|route| !route.current_qq_courses);
                }
                routes
            }
            "APP" => {
                let Some(app) = self.applications.get(extra(input, "applicationKey")) else {
                    return vec![];
                };
                if app.label != extra(input, "applicationLabel") {
                    return vec![];
                }
                vec![self.route("APP", &app.scope, &[], false)]
            }
            "WEB" => {
                let address = extra(input, "webAddress");
                if address.is_empty()
                    || !self.uses_web(address)
                    || !self.configured_feeds.contains(address)
                {
                    return vec![];
                }
                vec![self.for_web(address)]
            }
            "CHAOXING" => {
                let tag = extra(input, "provider");
                let inferred = Provider::for_assignment(&e.link);
                if !tag.is_empty() && inferred.is_some_and(|p| p.name() != tag) {
                    return vec![];
                }
                let provider = if tag.is_empty() {
                    inferred.map(Provider::name).unwrap_or_default()
                } else {
                    tag
                };
                if !self.sources.contains("CHAOXING")
                    || !provider.is_empty() && Provider::parse(provider).is_none()
                    || !self.course_providers.is_empty()
                        && !self.course_providers.contains(provider)
                {
                    return vec![];
                }
                vec![self.for_source("CHAOXING")]
            }
            "IMPORT" if self.sources.contains("IMPORT") => vec![self.for_source("IMPORT")],
            _ => vec![],
        }
    }

    pub fn authorizes(&self, input: &Input) -> bool {
        !self.input_routes(input, &input.kind).is_empty()
    }

    pub fn accepts_input(&self, input: &Input, kind: &str, related_title: &str) -> bool {
        self.accepts_route(input, kind, related_title, false)
    }

    pub fn accepts_topic(&self, input: &Input) -> bool {
        self.accepts_route(input, "OTHER", "", true)
    }

    fn accepts_route(&self, input: &Input, kind: &str, related_title: &str, topic: bool) -> bool {
        let e = &input.evidence;
        let source = if e.channel == "WEB" {
            "IMPORT"
        } else {
            &e.channel
        };
        self.input_routes(input, kind).into_iter().any(|route| {
            (!topic || !route.topic_keywords.is_empty())
                && route.accepts(source, kind, &e.origin, &e.body, related_title)
        })
    }

    pub fn source_summaries(&self) -> Vec<String> {
        let mut lines = Vec::new();
        for source in ordered(&self.sources, SOURCES) {
            let name = match source {
                "CHAOXING" => self.course_source_label(),
                "IMPORT" if !self.web_scopes.is_empty() => "网页 / 导入默认范围".into(),
                "IMPORT" => "网页 / 导入".into(),
                other => source_label(other).to_string(),
            };
            let route = self.for_source(source);
            let mut parts = vec![name, route.filter_scope().summary()];
            if !route.groups(source).is_empty() {
                parts.push(format!("群聊「{}」", route.groups(source).join("」「")));
            }
            if route.current_qq_courses {
                parts.push("作业按本学期课程群自动匹配".into());
            }
            lines.push(parts.join(" · "));
        }
        for a in &self.chat_additions {
            lines.push(format!(
                "{} · {} · 群聊「{}」 · {}{}",
                if a.exclusive { "专属" } else { "追加" },
                source_label(&a.source),
                a.groups.join("」「"),
                a.scope.summary(),
                if a.requires_course_match {
                    " · 作业按本学期课程核对"
                } else {
                    ""
                }
            ));
        }
        lines
    }

    pub fn summary(&self) -> String {
        let mut lines = self.source_summaries();
        if lines.is_empty() {
            lines.push("未开启通用汇入来源".into());
        }
        lines.push(format!(
            "默认{} · 改期通知{}",
            crate::describe_reminders(&[self.reminder_hours * 60]),
            if self.notify_changes {
                "开启"
            } else {
                "关闭"
            }
        ));
        lines.join("\n")
    }
}
