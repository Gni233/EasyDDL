//! Sources are resolved to a receipt identity before filtering. Matching a
//! group label in untrusted notification text never proves membership.
use crate::{syntax::*, Inbox};
use easyddl_rules::{self as rules, InstructionMemory, Rule};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Target {
    pub platform: String,
    pub key: String,
    pub label: String,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub application_intent: bool,
}

pub(crate) fn hash(value: &str) -> String {
    format!("{:x}", Sha256::digest(value.as_bytes()))
}
pub(crate) fn intent_key(label: &str) -> String {
    hash(&format!("agenda-application-intent\n{}", normalized(label)))
}

impl Target {
    pub fn new(platform: &str, key: String, label: String) -> Self {
        Self {
            platform: platform.into(),
            key,
            label,
            application_intent: false,
        }
    }
    pub fn validate(&self) -> Result<(), String> {
        if !matches!(self.platform.as_str(), "QQ" | "WECHAT" | "WEB" | "APP")
            || !crate::memory::hex_key(&self.key)
            || self.label.trim().is_empty()
            || self.label.encode_utf16().count() > 260
            || self.label.chars().any(char::is_control)
            || self.application_intent
                && (self.platform != "APP" || self.key != intent_key(&self.label))
        {
            return Err("查询来源无效。".into());
        }
        Ok(())
    }
    /// A synced application name may be ambiguous on this PC. Never guess.
    pub fn resolve(&self, inbox: &Inbox) -> Result<Self, String> {
        if !self.application_intent {
            return Ok(self.clone());
        }
        let names = easyddl_channels::known_names(inbox);
        let matches = names
            .iter()
            .filter(|(_, name)| normalized(name) == normalized(&self.label))
            .collect::<Vec<_>>();
        match matches.as_slice() {
            [(identity, label)] => Ok(Self::new(
                "APP",
                rules::application_key(identity),
                (*label).to_string(),
            )),
            [] => Err(format!("待核对应用 · {}", self.label)),
            _ => Err(format!("本机有同名来源 · {}", self.label)),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum Subject {
    Course(String),
    Platform(String),
    Specific(Target),
}

#[derive(Clone, Debug)]
pub(crate) struct Head {
    pub prefix: String,
    pub rest: String,
    pub subject: Subject,
    pub end: usize,
}

#[derive(Debug)]
struct Alias {
    word: String,
    platform: String,
    name: String,
}

fn alias(note: &str) -> Option<Alias> {
    let first = rx!(
        r"(?i)^(?:我说的\s*)?(.{1,44}?)\s*(?:就是|指的是|是|指)\s*(qq\s*群(?:聊)?|微信\s*群(?:聊)?|网页源?|网站|栏目|课程)\s*(.{1,122}?)(?:的(?:简称|别名))?[。.!！]?$"
    );
    let reverse = rx!(
        r"(?i)^(qq\s*群(?:聊)?|微信\s*群(?:聊)?|网页源?|网站|栏目)\s*(.{1,122}?)\s*(?:的(?:简称|别名)(?:是|为)?|简称|别名叫|以后叫)\s*(.{1,44}?)[。.!！]?$"
    );
    let (word, platform, name) = if let Some(m) = first.captures(note) {
        (
            normalized(unquote(&m[1])),
            normalized(&m[2]),
            unquote(&m[3]).to_owned(),
        )
    } else {
        let m = reverse.captures(note)?;
        (
            normalized(unquote(&m[3])),
            normalized(&m[1]),
            unquote(&m[2]).to_owned(),
        )
    };
    if word.is_empty()
        || name.is_empty()
        || name.contains("〈网址〉")
        || matches!(
            word.as_str(),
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
    {
        return None;
    }
    let platform = if platform.starts_with("qq") {
        "QQ"
    } else if platform.starts_with("微信") {
        "WECHAT"
    } else if platform == "课程" {
        "COURSE"
    } else {
        "WEB"
    };
    Some(Alias {
        word,
        platform: platform.into(),
        name,
    })
}

pub(crate) fn feeds(inbox: &Inbox) -> Vec<&str> {
    let count = inbox
        .get("feeds")
        .parse::<usize>()
        .unwrap_or_default()
        .min(4096);
    (0..count)
        .map(|i| inbox.get(&format!("feed.{i}")))
        .filter(|s| !s.trim().is_empty())
        .collect()
}

pub(crate) fn host(address: &str) -> &str {
    let remainder = address.split_once("://").map_or(address, |(_, host)| host);
    let authority = remainder.split(['/', '?', '#']).next().unwrap_or("");
    authority
        .rsplit('@')
        .next()
        .unwrap_or("")
        .split(':')
        .next()
        .unwrap_or("")
}

pub(crate) fn website_label(rule: &Rule, address: &str) -> String {
    if let Some(name) = rule.website_names.get(address) {
        if !name.publisher.is_empty() {
            return if name.section.is_empty() {
                name.publisher.clone()
            } else {
                name.label()
            };
        }
    }
    host(address).to_string()
}

fn site_for_alias(rule: &Rule, inbox: &Inbox, label: &str) -> Result<String, String> {
    let wanted = normalized(label);
    let known = rules::requested(label, inbox).unwrap_or_default();
    let matches = feeds(inbox)
        .into_iter()
        .filter(|address| {
            normalized(host(address)) == wanted
                || normalized(&website_label(rule, address)) == wanted
                || rule.website_names.get(*address).is_some_and(|name| {
                    normalized(&name.publisher) == wanted
                        || normalized(&format!("{}{}", name.publisher, name.section)) == wanted
                })
                || known.iter().any(|source| source.address == *address)
        })
        .collect::<Vec<_>>();
    match matches.as_slice() {
        [address] => Ok((*address).into()),
        [] => Err(format!("网页「{label}」当前没有可核对的网页源。")),
        _ => Err(format!("网页「{label}」对应多个网页源，请写明具体栏目。")),
    }
}

fn resolve_alias(alias: &Alias, inbox: &Inbox, rule: &Rule) -> Result<Subject, String> {
    let name = &alias.name;
    let platform = alias.platform.as_str();
    match platform {
        "COURSE" => Ok(Subject::Course(name.clone())),
        "WEB" => {
            let address = site_for_alias(rule, inbox, name)?;
            Ok(Subject::Specific(Target::new(
                "WEB",
                rules::website_key(&address),
                website_label(rule, &address),
            )))
        }
        _ => {
            let group = rule
                .configured_groups()
                .into_iter()
                .find(|g| g.source == platform && rules::compact(&g.group) == rules::compact(name))
                .ok_or_else(|| {
                    format!(
                        "{}群「{}」当前没有可核对的汇入范围。",
                        source_name(platform),
                        name
                    )
                })?;
            Ok(Subject::Specific(Target::new(
                platform,
                rules::group_key(platform, &group.group),
                format!("{}群「{}」", source_name(platform), group.group),
            )))
        }
    }
}

#[derive(Default)]
pub(crate) struct Catalog {
    named: Vec<(String, Result<Subject, String>)>,
}

impl Catalog {
    pub fn new(inbox: &Inbox) -> Self {
        let mut result = Self::default();
        let rule = Rule::from_inbox(inbox);
        for (label, platform) in [
            ("微信", "WECHAT"),
            ("qq", "QQ"),
            ("学习通", "CHAOXING"),
            ("国科大在线", "CHAOXING"),
            ("ucas", "CHAOXING"),
            ("网页", "WEB"),
            ("手动导入", "IMPORT"),
            ("应用通知", "APP"),
        ] {
            result
                .named
                .push((label.into(), Ok(Subject::Platform(platform.into()))));
        }
        for a in InstructionMemory::from_inbox(inbox)
            .notes
            .iter()
            .filter_map(|s| alias(s))
        {
            let subject = resolve_alias(&a, inbox, &rule);
            result.named.push((a.word, subject));
        }
        for group in rule.configured_groups() {
            let prefix = format!("{}群", source_name(&group.source));
            let label = format!("{prefix}「{}」", group.group);
            let value = Target::new(
                &group.source,
                rules::group_key(&group.source, &group.group),
                label.clone(),
            );
            for name in [label, format!("{prefix}{}", group.group), group.group] {
                result
                    .named
                    .push((normalized(&name), Ok(Subject::Specific(value.clone()))));
            }
        }
        for address in feeds(inbox) {
            let label = website_label(&rule, address);
            let value = Target::new("WEB", rules::website_key(address), label.clone());
            for name in [label, host(address).to_string()] {
                result
                    .named
                    .push((normalized(&name), Ok(Subject::Specific(value.clone()))));
            }
        }
        for (identity, label) in easyddl_channels::known_names(inbox) {
            let value = Target::new("APP", rules::application_key(&identity), label.clone());
            for name in [label, identity] {
                let word = normalized(&name);
                result
                    .named
                    .push((word.clone(), Ok(Subject::Specific(value.clone()))));
                result
                    .named
                    .push((format!("应用{word}"), Ok(Subject::Specific(value.clone()))));
            }
        }
        result.named.retain(|(s, _)| !s.is_empty());
        result
            .named
            .sort_by_key(|(name, _)| std::cmp::Reverse(name.len()));
        result
    }

    pub fn exact(&self, text: &str) -> Result<Option<Subject>, String> {
        let text = normalized(unquote(text));
        let options = self.named.iter().filter(|(name, _)| name == &text);
        let mut found = None;
        for (_, result) in options {
            let value = result.clone()?;
            if found.as_ref().is_some_and(|prior| prior != &value) {
                return Err(format!(
                    "「{text}」指向多个来源，请用完整名称或应用标识指定。"
                ));
            }
            found = Some(value);
        }
        Ok(found)
    }

    pub fn head(&self, text: &str) -> Result<Option<Head>, String> {
        let start=rx!(concat!(
            r"^(?:(?:请|问|帮我|我想|查一下|查一查|查查|查看|查询|看看|看一下|只看|再看|列出|给我看|查|",
            r"今天|昨天|明天|本周|这周|下周|最近(?:[七7]天)?|(?:过去|近|未来|接下来)[七7]天|已提交|已处理|已完成|未完成|待处理|待办|逾期|",
            r"还有哪些|有哪些|有哪些|有多少|还有什么|有什么|所有|全部)\s*的?\s*)*(?:来自|从)?\s*"
        )).find(text).map_or(0,|m|m.end());
        let after = &text[start..];
        let quoted = rx!(r#"^[「『“"‘]([^」』”"’]+)[」』”"’]"#).captures(after);
        let word = if let Some(caps) = &quoted {
            caps.get(1).map_or("", |m| m.as_str())
        } else if let Some((name, _)) = self.named.iter().find(|(word, _)| after.starts_with(word))
        {
            name
        } else {
            return Ok(None);
        };
        let Some(subject) = self.exact(word)? else {
            return Ok(None);
        };
        let end = start
            + quoted
                .as_ref()
                .and_then(|c| c.get(0))
                .map_or(word.len(), |m| m.end());
        let rest = &text[end..];
        let rest = rx!(r"^\s*(?:这边|那边|里面的|里面|里的|里|的)?\s*")
            .replace(rest, "")
            .to_string();
        Ok(Some(Head {
            prefix: text[..start].to_string(),
            rest,
            subject,
            end,
        }))
    }
}

/// Rewrite only the subject of a rule instruction. Never substitute aliases
/// inside quoted keywords or the original text of an imported notice.
pub(crate) fn expand_alias(inbox: &Inbox, text: &str) -> Result<String, String> {
    let notes = InstructionMemory::from_inbox(inbox).notes;
    if notes.is_empty() {
        return Ok(text.to_string());
    }
    let aliases = notes
        .iter()
        .filter_map(|n| alias(n))
        .filter(|a| a.platform != "COURSE")
        .collect::<Vec<_>>();
    if aliases.is_empty() {
        return Ok(text.to_owned());
    }
    let rule = Rule::from_inbox(inbox);
    let mut pieces = Vec::new();
    let mut changed = false;
    for clause in text.split(['；', ';', '\n']) {
        let mut resolved: Option<(String, String)> = None;
        let clause = clause.trim();
        let lead=rx!(r"^(?:(?:并且|并|同时|另外|然后|再)\s*)?(?:(?:请(?:帮我)?|帮我)\s*)?(?:(?:以后|今后)\s*)?(?:(?:把|将|让)\s*)?").find(clause).map_or(0,|m|m.end());
        let body = &clause[lead..];
        for entry in &aliases {
            let Some((end, _)) = body
                .char_indices()
                .chain(std::iter::once((body.len(), '\0')))
                .take(48)
                .find(|(i, _)| normalized(unquote(&body[..*i])) == entry.word)
            else {
                continue;
            };
            let rest = rx!(r"^\s*(?:这边|那边)?\s*(?:以后|今后)?\s*的?\s*[:：]?\s*")
                .replace(&body[end..], "");
            if !rx!(r"^(?:(?:只|仅|也|再|同时|不再|别|不要)?(?:收|汇入)|(?:只|仅)要|关键词|不限关键词|不限制关键词|清除关键词|去掉(?:关键词|排除词)|(?:新增|添加|增加|加上)(?:关键词|排除词)|排除|屏蔽)").is_match(&rest){
                continue;
            }
            let Subject::Specific(target) = resolve_alias(entry, inbox, &rule)? else {
                continue;
            };
            if resolved.as_ref().is_some_and(|(key, _)| key != &target.key) {
                return Err(format!(
                    "简称「{}」指向多个来源，请写明全名或更新记忆。",
                    entry.word
                ));
            }
            let subject = if target.platform == "WEB" {
                format!("网页 {}", site_for_alias(&rule, inbox, &entry.name)?)
            } else {
                target.label
            };
            resolved = Some((target.key, format!("{subject} {rest}")));
        }
        changed |= resolved.is_some();
        pieces.push(resolved.map_or_else(|| clause.into(), |(_, s)| s));
    }
    Ok(if changed {
        pieces.join("；")
    } else {
        text.to_owned()
    })
}
