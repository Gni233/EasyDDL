//! Preview, confirmation, and one-level local undo. Plans are bound to both
//! the displayed proposal and the settings snapshot that produced it.
use crate::web::feeds;
use crate::{
    calendar_pending, decode_pending_addresses, encode_pending_addresses, normalize, ordered,
    requested, unique_push, valid_address, website_key, width, InstructionMemory, ItemRules,
    PendingWebAddress, Rule, Scope, SOURCES,
};
use easyddl_course_links::{hash, valid_hash};
use easyddl_domain::{Fields, Inbox};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};
use url::Url;

pub const INTAKE_EXAMPLE:&str="汇入国科大在线、微信和QQ本学期所有作业通知，标题采用“学科:章次/内容”；所有作业提前 24 小时和2小时都提醒一次。";
pub const ITEMS_PREFIX: &str = "事项规则：";
pub const CALENDAR_WAITING: &str = "日历待填写 HTTPS 地址";
pub const CANCEL_CALENDAR_ADDRESS: &str = "取消待接入的日历";
const STALE: &str = "记忆或汇入设置已变化，请重新生成预览。";
const NO_UNDO: &str = "没有可撤销的最近一次规则更改。";
const STALE_UNDO: &str = "规则已发生变化，无法撤销这次更改。";
const UNDO: &str = "local.ruleUndo";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OverviewField {
    pub name: String,
    pub value: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct IntakeOverview {
    pub fields: Vec<OverviewField>,
    pub note: String,
}

impl IntakeOverview {
    /// Only condense an instruction if every scope is faithfully represented
    /// on one line. Use the last effective leads, not the fallback value.
    pub fn of(rule: &Rule, items: &ItemRules) -> Option<Self> {
        if rule.sources.is_empty()
            || rule.kinds.len() != 1
            || !rule.scopes.is_empty()
            || !rule.keywords.is_empty()
            || !rule.excluded_keywords.is_empty()
            || !rule.topic_keywords.is_empty()
            || !rule.chat_groups.is_empty()
            || !rule.chat_additions.is_empty()
            || !rule.web_scopes.is_empty()
            || rule
                .course_providers
                .iter()
                .any(|provider| provider != "UCAS")
        {
            return None;
        }
        let kind = rule.kinds.first()?;
        let sources: Vec<String> = ordered(&rule.sources, &["CHAOXING", "WECHAT", "QQ"])
            .into_iter()
            .map(|source| {
                if source == "CHAOXING" {
                    rule.course_source_label()
                } else {
                    crate::source_label(source).into()
                }
            })
            .collect();
        if sources.len() != rule.sources.len() {
            return None;
        }
        let mut title = String::new();
        let mut leads = vec![rule.reminder_hours * 60];
        for item in &items.rules {
            if !item.kind.is_empty() && item.kind != *kind
                || !item.source.is_empty()
                || !item.contains.is_empty()
                || !item.timing.is_empty()
                || !item.priority.is_empty()
                || !item.deadline_marker.is_empty()
                || item.original_text.is_some()
            {
                return None;
            }
            if !item.title.is_empty() {
                title = crate::title_description(&item.title);
            }
            if item.reminder_minutes.is_some() {
                leads = item.reminders();
            }
        }
        let mut fields = vec![OverviewField {
            name: "范围".into(),
            value: format!("{} 的{}", sources.join("、"), crate::kind_label(kind)),
        }];
        if !title.is_empty() {
            fields.push(OverviewField {
                name: "标题".into(),
                value: title,
            });
        }
        fields.push(OverviewField {
            name: "提醒".into(),
            value: crate::describe_reminders(&leads),
        });
        let mut note = String::new();
        if rule.current_qq_courses {
            note.push_str("QQ 自动匹配本学期课程群。");
        }
        if kind == "HOMEWORK" && sources.len() >= 2 {
            note.push_str("同一份作业自动合并，保留各渠道原文。");
        }
        Some(Self { fields, note })
    }
    pub fn summary(&self) -> String {
        let mut lines = self
            .fields
            .iter()
            .map(|f| format!("{} · {}", f.name, f.value))
            .collect::<Vec<_>>();
        if !self.note.is_empty() {
            lines.push(self.note.clone());
        }
        lines.join("\n")
    }
    pub fn details(&self, rule: &Rule) -> String {
        format!(
            "{}\n{}",
            rule.source_summaries().join("\n"),
            if rule.notify_changes {
                "改期时通知"
            } else {
                "改期时不通知"
            }
        )
    }
}

pub fn requests_rule_plan(text: &str) -> bool {
    pattern!(r"标题(?:都|采用|使用|改|加|用|按|格式)|置顶|排序|排在|排到|排前面|排后面|靠前|靠后|格式|事项规则|默认提醒|(?:提前|截止(?:时间)?前|到期前)[^。！？!?，,]{0,18}(?:提醒|分钟|小时|天)|(?:不要|不用|别|关闭|取消)[^。！？!?，,]{0,10}提醒|(?:只收|不收|排除|屏蔽|关键词)|(?:汇入|接入|同步|收录)[^。！？!?，,]{0,24}(?:所有|本学期|以后|持续|每天|每周|自动)|(?:以后|持续|每天|每周|自动)[^。！？!?，,]{0,24}(?:汇入|收录|提醒)").is_match(&normalize(text))
}

pub fn implicit_inbox_defaults(inbox: &Inbox) -> bool {
    inbox.items.is_empty()
        && inbox.get("rule.memory").is_empty()
        && inbox.get(UNDO).is_empty()
        && Rule::from_inbox(inbox) == Rule::default()
        && ItemRules::from_inbox(inbox) == ItemRules::default()
        && !calendar_pending(inbox)
        && inbox.get("pendingWebAddress").is_empty()
        && inbox.get("pendingWebsites").is_empty()
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct PlanSources {
    pub feeds: Vec<String>,
    pub calendar_address_pending: bool,
    pub pending_web_addresses: Vec<PendingWebAddress>,
    pub pending_websites: Vec<Value>,
}
impl PlanSources {
    pub fn from_inbox(inbox: &Inbox) -> Result<Self, String> {
        let saved = inbox.get("pendingWebsites");
        let pending_websites = if saved.trim().is_empty() {
            vec![]
        } else {
            serde_json::from_str(saved).map_err(|_| "无法读取等待核对的网页源。")?
        };
        Ok(Self {
            feeds: feeds(inbox)?,
            calendar_address_pending: calendar_pending(inbox),
            pending_web_addresses: decode_pending_addresses(inbox.get("pendingWebAddress"))?,
            pending_websites,
        })
    }

    pub(crate) fn add(&mut self, address: &str) -> Result<(), String> {
        if !valid_address(address) {
            return Err("请输入有效的 HTTPS 地址。".into());
        }
        unique_push(&mut self.feeds, address.to_owned());
        self.pending_websites
            .retain(|p| p["address"].as_str() != Some(address));
        if self.feeds.len() > 12 {
            return Err("最多添加 12 个网页源。".into());
        }
        Ok(())
    }

    fn validate(&self, previous: &Self) -> Result<(), String> {
        if self.feeds.len() + self.pending_websites.len() > 12 {
            return Err("最多添加 12 个网页源。".into());
        }
        let mut seen = BTreeSet::new();
        for address in &self.feeds {
            if !valid_address(address) || !seen.insert(address.as_str()) {
                return Err("网页源地址无效或重复。".into());
            }
        }
        for row in &self.pending_websites {
            if previous.pending_websites.contains(row) {
                continue;
            }
            let address = row["address"]
                .as_str()
                .filter(|s| valid_address(s))
                .ok_or("待核对的网站地址无效。")?;
            if !seen.insert(address)
                || row["publisher"]
                    .as_str()
                    .is_none_or(|s| s.trim().is_empty())
                || row["id"].as_str().is_none_or(|s| s.trim().is_empty())
                || address.contains('?')
            {
                return Err("请核对待接入网页的发布方和栏目。".into());
            }
            Scope::from_json(&row["scope"])?;
        }
        encode_pending_addresses(&self.pending_web_addresses)?;
        Ok(())
    }

    fn write(&self, previous: &Self, inbox: &mut Inbox) -> Result<(), String> {
        self.validate(previous)?;
        if self.feeds != previous.feeds {
            for i in self.feeds.len()..previous.feeds.len() {
                inbox.fields.remove(&format!("feed.{i}"));
            }
            for (i, feed) in self.feeds.iter().enumerate() {
                inbox.set(&format!("feed.{i}"), feed);
            }
            inbox.set("feeds", self.feeds.len());
        }
        if self.pending_websites != previous.pending_websites {
            let value = if self.pending_websites.is_empty() {
                String::new()
            } else {
                json!(self.pending_websites).to_string()
            };
            inbox.set("pendingWebsites", value);
        }
        if self.calendar_address_pending != previous.calendar_address_pending {
            inbox.set("calendarAddressPending", self.calendar_address_pending);
        }
        if self.pending_web_addresses != previous.pending_web_addresses {
            inbox.set(
                "pendingWebAddress",
                encode_pending_addresses(&self.pending_web_addresses)?,
            );
        }
        Ok(())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct Snapshot {
    intake: Rule,
    items: ItemRules,
    memory: InstructionMemory,
    sources: PlanSources,
    application_names: String,
}
impl Snapshot {
    fn from_inbox(inbox: &Inbox) -> Result<Self, String> {
        Ok(Self {
            intake: Rule::try_from_inbox(inbox)?,
            items: ItemRules::try_from_inbox(inbox)?,
            memory: InstructionMemory::try_from_inbox(inbox)?,
            sources: PlanSources::from_inbox(inbox)?,
            application_names: inbox.get("application.names").into(),
        })
    }

    fn fingerprint(&self) -> Result<String, String> {
        let mut state = Inbox::default();
        self.intake.write(&mut state)?;
        self.items.write(&mut state)?;
        self.memory.confirmed().write(&mut state)?;
        let value = json!([
            state.fields,
            self.intake.applications,
            self.application_names,
            self.sources.feeds,
            self.sources.calendar_address_pending,
            self.sources.pending_web_addresses,
            self.sources.pending_websites
        ]);
        Ok(hash(&value.to_string()))
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct InstructionPlan {
    pub preview: String,
    pub requirement: String,
    pub intake: Rule,
    pub items: ItemRules,
    pub memory: InstructionMemory,
    pub feeds: Vec<String>,
    pub calendar_address_pending: bool,
    pub pending_web_addresses: Vec<PendingWebAddress>,
    pub pending_websites: Vec<Value>,
    pub changed_sources: BTreeSet<String>,
    application_names: String,
    application_bindings: Option<String>,
    before: String,
    proposal: String,
}

impl InstructionPlan {
    pub fn overview(&self) -> Option<IntakeOverview> {
        if self.changed_sources.is_empty()
            || self.changed_sources.contains("IMPORT") && !self.feeds.is_empty()
            || self.changed_sources.contains("APP")
        {
            return None;
        }
        IntakeOverview::of(&self.intake, &self.items)
    }
    pub fn sources(&self) -> PlanSources {
        PlanSources {
            feeds: self.feeds.clone(),
            calendar_address_pending: self.calendar_address_pending,
            pending_web_addresses: self.pending_web_addresses.clone(),
            pending_websites: self.pending_websites.clone(),
        }
    }

    fn snapshot(&self) -> Snapshot {
        Snapshot {
            intake: self.intake.clone(),
            items: self.items.clone(),
            memory: self.memory.clone(),
            sources: self.sources(),
            application_names: self.application_names.clone(),
        }
    }

    fn signature(&self) -> Result<String, String> {
        Ok(hash(
            &json!([
                self.before,
                self.snapshot().fingerprint()?,
                self.requirement,
                self.preview,
                self.changed_sources,
                self.application_bindings
            ])
            .to_string(),
        ))
    }

    pub fn apply(&self, inbox: &mut Inbox) -> Result<String, String> {
        apply(inbox, self)
    }
}

pub(crate) fn validate_instruction(raw: &str) -> Result<&str, String> {
    let text = raw.trim();
    if text.is_empty() || width(text) > 1000 {
        return Err("请输入 1 至 1000 字的规则要求。".into());
    }
    Ok(text)
}

pub fn preview_changes(
    inbox: &Inbox,
    requirement: &str,
    intake: Rule,
    items: ItemRules,
    memory: InstructionMemory,
) -> Result<InstructionPlan, String> {
    let mut sources = PlanSources::from_inbox(inbox)?;
    if !intake.web_scopes.is_empty() {
        for target in requested(requirement, inbox)? {
            if intake.web_scopes.contains_key(&target.address) {
                sources.add(&target.address)?;
            }
        }
    }
    preview_with_sources(inbox, requirement, intake, items, memory, sources)
}

pub fn preview_with_sources(
    inbox: &Inbox,
    requirement: &str,
    intake: Rule,
    items: ItemRules,
    memory: InstructionMemory,
    sources: PlanSources,
) -> Result<InstructionPlan, String> {
    let requirement = validate_instruction(requirement)?;
    build(
        inbox,
        requirement,
        Snapshot {
            intake,
            items,
            memory,
            sources,
            application_names: inbox.get("application.names").into(),
        },
        None,
    )
}

/// Join a channel service's already validated application choices to the
/// same confirmation. Ignore all other fields on its proposed inbox.
pub fn preview_with_applications(
    inbox: &Inbox,
    plan: &InstructionPlan,
    proposed: &Inbox,
) -> Result<InstructionPlan, String> {
    let current = Snapshot::from_inbox(inbox)?;
    if current.fingerprint()? != plan.before || plan.signature()? != plan.proposal {
        return Err(STALE.into());
    }
    let raw = proposed.get("application.bindings");
    let names = proposed.get("application.names");
    let entries = if raw.trim().is_empty() {
        json!({})
    } else {
        serde_json::from_str(raw).map_err(|_| "应用通知绑定格式无效。")?
    };
    let applications = crate::codec::applications(proposed);
    if entries
        .as_object()
        .is_none_or(|e| e.len() != applications.len())
        || !names.is_empty() && serde_json::from_str::<BTreeMap<String, String>>(names).is_err()
    {
        return Err("请核对每个应用的名称和汇入范围。".into());
    }
    if applications == current.intake.applications {
        return Ok(plan.clone());
    }
    let mut changes = Vec::new();
    for (key, app) in &applications {
        if current.intake.applications.get(key) == Some(app) {
            continue;
        }
        changes.push(format!("{} · {}", app.label, app.scope.summary()));
    }
    for (key, app) in &current.intake.applications {
        if !applications.contains_key(key) {
            changes.push(format!("停止汇入 · {}", app.label));
        }
    }
    let mut next = plan.clone();
    let detail = format!("应用通知\n{}", changes.join("\n"));
    if next.preview == "当前已使用这些设置。" {
        next.preview.clear();
    }
    if !next.preview.is_empty() {
        next.preview.push_str("\n\n");
    }
    next.preview.push_str(&detail);
    if next.memory.confirmed() == current.memory.confirmed() {
        next.memory.remember(&plan.requirement, &detail, &[], &[]);
    }
    next.changed_sources.insert("APP".into());
    next.application_bindings = Some(raw.to_owned());
    next.application_names = names.to_owned();
    next.intake.applications = applications;
    next.proposal = next.signature()?;
    Ok(next)
}

pub(crate) fn preview_memory(
    inbox: &Inbox,
    text: &str,
    memory: InstructionMemory,
    note: String,
) -> Result<InstructionPlan, String> {
    build(
        inbox,
        text,
        Snapshot {
            memory,
            ..Snapshot::from_inbox(inbox)?
        },
        Some(note),
    )
}

fn host(address: &str) -> String {
    Url::parse(address)
        .ok()
        .and_then(|url| url.host_str().map(str::to_owned))
        .unwrap_or_else(|| "网页源".into())
}

fn build(
    inbox: &Inbox,
    text: &str,
    mut after: Snapshot,
    memory_preview: Option<String>,
) -> Result<InstructionPlan, String> {
    let before = Snapshot::from_inbox(inbox)?;
    after.sources.validate(&before.sources)?;
    after
        .intake
        .applications
        .clone_from(&before.intake.applications);
    after.intake.configured_feeds = after.sources.feeds.iter().cloned().collect();
    after.intake = after.intake.checked()?;
    after.items = ItemRules::stored(&after.items.json().to_string())?;
    let mut changed_sources = BTreeSet::new();
    for source in SOURCES {
        if before.intake.for_source(source).filter_scope()
            != after.intake.for_source(source).filter_scope()
            || before.intake.uses_source(source) != after.intake.uses_source(source)
            || before.intake.groups(source) != after.intake.groups(source)
            || before
                .intake
                .chat_additions
                .iter()
                .filter(|a| a.source == *source)
                .ne(after
                    .intake
                    .chat_additions
                    .iter()
                    .filter(|a| a.source == *source))
            || *source == "QQ"
                && before.intake.current_qq_courses != after.intake.current_qq_courses
            || *source == "CHAOXING"
                && before.intake.course_providers != after.intake.course_providers
        {
            changed_sources.insert(source.to_string());
        }
    }
    let mut notes = Vec::new();
    let mut sections = Vec::new();
    let mut web_ids = Vec::new();
    let mut chat_ids = Vec::new();
    let overview = if before.intake != after.intake && before.sources == after.sources {
        IntakeOverview::of(&after.intake, &after.items)
    } else {
        None
    };
    if let Some(detail) = memory_preview {
        sections.push(detail);
    } else {
        if before.intake != after.intake {
            let mut summary = overview
                .as_ref()
                .map(IntakeOverview::summary)
                .unwrap_or_else(|| after.intake.summary());
            if overview.is_some() && before.intake.notify_changes != after.intake.notify_changes {
                summary.push_str(if after.intake.notify_changes {
                    "\n改期时通知"
                } else {
                    "\n改期时不通知"
                });
            }
            let removed: Vec<_> = ordered(&before.intake.sources, SOURCES)
                .into_iter()
                .filter(|s| !after.intake.uses_source(s))
                .map(crate::source_label)
                .collect();
            if !removed.is_empty() && !implicit_inbox_defaults(inbox) {
                summary.push_str(&format!("\n停止汇入 · {}", removed.join("、")));
            }
            let details = format!("汇入范围\n{summary}");
            notes.push(details.clone());
            sections.push(if overview.is_some() { summary } else { details });
            let prior = before.intake.configured_groups();
            let mut mentioned = Vec::new();
            for group in after.intake.configured_groups() {
                if !prior.contains(&group) {
                    unique_push(&mut chat_ids, group.identity());
                } else if crate::compact(text).contains(&crate::compact(&group.group)) {
                    unique_push(&mut mentioned, group.identity());
                }
            }
            if chat_ids.is_empty() {
                chat_ids = mentioned;
            }
        }
        if before.sources != after.sources || before.intake.web_scopes != after.intake.web_scopes {
            changed_sources.insert("IMPORT".into());
            let mut web = Vec::new();
            for address in &after.sources.feeds {
                if before.sources.feeds.contains(address)
                    && before.intake.web_scopes.get(address) == after.intake.web_scopes.get(address)
                {
                    continue;
                }
                unique_push(&mut web_ids, website_key(address));
                let label = if after.intake.calendar_feed(address) {
                    "日历"
                } else {
                    "网页"
                };
                let scope = after
                    .intake
                    .web_scopes
                    .get(address)
                    .cloned()
                    .unwrap_or_else(|| after.intake.for_web(address).filter_scope());
                let paused = if after.intake.uses_web(address) {
                    ""
                } else {
                    " · 网页汇入已暂停"
                };
                let detail = format!("{label} · {} · {}{paused}", host(address), scope.summary());
                if after.intake.calendar_feed(address) || address.contains('?') {
                    web.push(detail);
                } else {
                    web.push(format!("{detail}\n{address}"));
                }
            }
            for address in before
                .sources
                .feeds
                .iter()
                .filter(|a| !after.sources.feeds.contains(a))
            {
                web.push(format!("移除网页源 · {}", host(address)));
            }
            for pending in after
                .sources
                .pending_websites
                .iter()
                .filter(|v| !before.sources.pending_websites.contains(v))
            {
                if let (Some(label), Some(address)) =
                    (pending["publisher"].as_str(), pending["address"].as_str())
                {
                    unique_push(&mut web_ids, website_key(address));
                    web.push(format!(
                        "待核对 · {label} · {}\n{address}",
                        Scope::from_json(&pending["scope"])?.summary()
                    ));
                }
            }
            if before.sources.calendar_address_pending != after.sources.calendar_address_pending {
                if after.sources.calendar_address_pending {
                    web.push(CALENDAR_WAITING.into());
                } else if !after
                    .sources
                    .feeds
                    .iter()
                    .any(|a| after.intake.calendar_feed(a) && !before.sources.feeds.contains(a))
                {
                    web.push(CANCEL_CALENDAR_ADDRESS.into());
                }
            }
            for entry in after
                .sources
                .pending_web_addresses
                .iter()
                .filter(|a| !before.sources.pending_web_addresses.contains(a))
            {
                web.push(format!("网页待填写 HTTPS 地址 · {}", entry.scope.summary()));
            }
            if after.sources.pending_web_addresses.len()
                < before.sources.pending_web_addresses.len()
                && web_ids.is_empty()
            {
                web.push("取消待填写地址的网页".into());
            }
            if !web.is_empty() {
                let detail = web.join("\n");
                let safe = web
                    .iter()
                    .map(|line| {
                        if line.starts_with("日历 · ") {
                            "日历汇入".to_string()
                        } else if line.starts_with("网页 · ") {
                            format!(
                                "网页汇入 · {}",
                                line.lines()
                                    .next()
                                    .unwrap_or_default()
                                    .split(" · ")
                                    .skip(2)
                                    .collect::<Vec<_>>()
                                    .join(" · ")
                            )
                        } else {
                            line.lines().next().unwrap_or_default().to_string()
                        }
                    })
                    .collect::<Vec<_>>()
                    .join(" / ");
                notes.push(format!("汇入范围 · {safe}"));
                sections.push(detail);
            }
        }
        if before.items != after.items {
            let changes = after.items.preview(&before.items, &inbox.items);
            if overview.is_none() {
                sections.push(format!("事项规则\n{changes}"));
            } else if let Some((_, examples)) = changes.split_once("待办示例\n") {
                sections.push(format!("待办示例\n{examples}"));
            }
            let changed = after.items.describe_changes(&before.items).join(" / ");
            notes.push(format!(
                "事项规则 · {}",
                if changed.is_empty() {
                    after.items.summary()
                } else {
                    changed
                }
            ));
        }
        if before.memory.confirmed() != after.memory.confirmed() {
            sections.push(format!("记忆\n{}", after.memory.summary()));
        } else if !notes.is_empty() {
            after
                .memory
                .remember(text, &notes.join(" / "), &web_ids, &chat_ids);
        }
    }
    if sections.is_empty() {
        sections.push("当前已使用这些设置。".into());
    }
    let mut plan = InstructionPlan {
        preview: sections.join("\n\n"),
        requirement: text.to_string(),
        intake: after.intake,
        items: after.items,
        memory: after.memory,
        feeds: after.sources.feeds,
        calendar_address_pending: after.sources.calendar_address_pending,
        pending_web_addresses: after.sources.pending_web_addresses,
        pending_websites: after.sources.pending_websites,
        application_names: after.application_names,
        application_bindings: None,
        changed_sources,
        before: before.fingerprint()?,
        proposal: String::new(),
    };
    plan.proposal = plan.signature()?;
    Ok(plan)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Undo {
    token: String,
    before: String,
    after: String,
    previous: BTreeMap<String, Option<String>>,
}

fn owned_key(key: &str) -> bool {
    matches!(
        key,
        "rule.sources"
            | "rule.kinds"
            | "rule.hours"
            | "rule.change"
            | "rule.keywords"
            | "rule.requireAllKeywords"
            | "rule.excludedKeywords"
            | "rule.topicKeywords"
            | "rule.sourceScopes"
            | "rule.chatGroups"
            | "rule.chatAdditions"
            | "rule.webScopes"
            | "rule.verifiedWebsites"
            | "rule.websiteNames"
            | "rule.courseProviders"
            | "rule.currentQqCourses"
            | "rule.itemRules"
            | "rule.memory"
            | "feeds"
            | "pendingWebAddress"
            | "calendarAddressPending"
            | "pendingWebsites"
            | "application.bindings"
            | "application.names"
    ) || key
        .strip_prefix("feed.")
        .and_then(|n| n.parse::<usize>().ok())
        .is_some_and(|n| n < 12)
}

fn settings(inbox: &Inbox) -> Inbox {
    let fields: Fields = inbox
        .fields
        .iter()
        .filter(|(k, _)| owned_key(k))
        .map(|(k, v)| (k.clone(), v.clone()))
        .collect();
    Inbox {
        fields,
        ..Inbox::default()
    }
}

fn publish(inbox: &mut Inbox, next: Inbox) {
    inbox.fields.retain(|k, _| !owned_key(k) && k != UNDO);
    inbox.fields.extend(
        next.fields
            .into_iter()
            .filter(|(k, _)| owned_key(k) || k == UNDO),
    );
}

pub fn apply(inbox: &mut Inbox, plan: &InstructionPlan) -> Result<String, String> {
    let current = Snapshot::from_inbox(inbox)?;
    if current.fingerprint() != Ok(plan.before.clone())
        || plan.signature() != Ok(plan.proposal.clone())
    {
        return Err(STALE.into());
    }
    let mut next = settings(inbox);
    if let Some(bindings) = &plan.application_bindings {
        next.set("application.bindings", bindings);
        next.set("application.names", &plan.application_names);
    }
    if current.intake != plan.intake {
        plan.intake.write(&mut next)?;
    }
    if current.items != plan.items {
        plan.items.write(&mut next)?;
    }
    if current.memory.confirmed() != plan.memory.confirmed() {
        let mut memory = plan.memory.clone();
        memory.retain_observations(&current.memory);
        memory.write(&mut next)?;
    }
    if current.sources != plan.sources() {
        plan.sources().write(&current.sources, &mut next)?;
    }
    let after = Snapshot::from_inbox(&next)?.fingerprint()?;
    if after == plan.before {
        return Ok("当前已使用这些设置。".into());
    }
    if after != plan.snapshot().fingerprint()? {
        return Err("规则无法完整保存，请重新核对预览。".into());
    }

    // Store only the settings changed by this confirmation. No items, account
    // data, listeners or subsequent agenda observations belong to an undo.
    let previous = inbox
        .fields
        .keys()
        .chain(next.fields.keys())
        .filter(|k| owned_key(k) && inbox.fields.get(*k) != next.fields.get(*k))
        .map(|k| (k.clone(), inbox.fields.get(k).cloned()))
        .collect();
    static SEQUENCE: AtomicU64 = AtomicU64::new(0);
    let stamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_nanos();
    let token = hash(&format!(
        "rule-undo\n{after}\n{stamp}\n{}",
        SEQUENCE.fetch_add(1, Ordering::Relaxed)
    ));
    let undo = Undo {
        token,
        before: plan.before.clone(),
        after,
        previous,
    };
    next.set(
        UNDO,
        serde_json::to_string(&undo).map_err(|_| "无法保存撤销记录。")?,
    );
    publish(inbox, next);
    Ok(
        if current.intake == plan.intake
            && current.items == plan.items
            && current.sources == plan.sources()
        {
            "长期记忆已更新。".into()
        } else {
            "规则已应用。".into()
        },
    )
}

fn verified_undo(inbox: &Inbox) -> Result<Undo, String> {
    let raw = inbox.get(UNDO);
    if raw.is_empty() {
        return Err(NO_UNDO.into());
    }
    let undo: Undo = serde_json::from_str(raw).map_err(|_| STALE_UNDO)?;
    if !valid_hash(&undo.token)
        || undo.previous.keys().any(|k| !owned_key(k))
        || undo.after != Snapshot::from_inbox(inbox)?.fingerprint()?
    {
        return Err(STALE_UNDO.into());
    }
    Ok(undo)
}
pub fn undo_token(inbox: &Inbox) -> Option<String> {
    verified_undo(inbox).ok().map(|u| u.token)
}
pub fn undo_confirmed(inbox: &mut Inbox, token: &str) -> Result<String, String> {
    let undo = verified_undo(inbox)?;
    if undo.token != token {
        return Err(STALE_UNDO.into());
    }
    let mut restored = settings(inbox);
    for (key, value) in undo.previous {
        if let Some(v) = value {
            restored.fields.insert(key, v);
        } else {
            restored.fields.remove(&key);
        }
    }
    let mut snapshot = Snapshot::from_inbox(&restored)?;
    if snapshot.fingerprint()? != undo.before {
        return Err(STALE_UNDO.into());
    }
    let current = InstructionMemory::try_from_inbox(inbox)?;
    if snapshot.memory.agenda_habits != current.agenda_habits {
        snapshot.memory.retain_observations(&current);
        snapshot.memory.write(&mut restored)?;
    }
    publish(inbox, restored);
    Ok("已撤销最近一次规则更改。".into())
}
pub fn undo_last(inbox: &mut Inbox) -> Result<String, String> {
    let token = verified_undo(inbox)?.token;
    undo_confirmed(inbox, &token)
}
