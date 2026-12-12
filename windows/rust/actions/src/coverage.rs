//! Read-only source diagnostics. Quotes and URLs are removed before checking
//! intent; their contents can name a source but cannot turn a write into a read.
use crate::{digest, local_time, normalized, receipts, visible};
use chrono::Duration;
use easyddl_domain::{Evidence, Inbox};
use easyddl_rules::{application_key, group_key, source_label, valid_address, website_key, Rule};
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    cmp::Reverse,
    collections::{BTreeMap, BTreeSet},
    sync::LazyLock,
};

pub const COVERAGE_LIMIT: &str =
    "这里只能核对接入、汇入范围和已有的检查记录。单条消息是否送达或符合规则，需要原通知或原文。";
pub const READABLE_NOTICE: &str = "已读到通知正文";

macro_rules! pattern {
    ($name:ident,$value:expr) => {
        static $name: LazyLock<Regex> =
            LazyLock::new(|| Regex::new($value).expect("source coverage pattern"));
    };
}
pattern!(QUOTED, r#"「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*""#);
pattern!(URL, r#"(?i)https://[^\s<>「」『』“”"，。；、！？]+"#);
pattern!(
    FEED_PATH,
    r"(?i)/(?:rss|atom|feed|feeds)(?:[/.?_-]|$)|\.(?:rss|atom|xml|ics)(?:\?|$)"
);
pattern!(
    STATUS,
    concat!(
        r"(?:汇入|来源|接入|连接|同步|采集)[ ·-]*状态|接通了?[吗没]|是否(?:已)?(?:接入|连接|同步)",
        r"|(?:连接|接入|同步|收录|补查|汇入)(?:正常(?:吗)?|得怎么样|了[吗没]|了没有|成功了吗)",
        r"|(?:最近|上次|上回).{0,20}(?:同步|检查|更新|补查).{0,12}(?:何时|什么时候|哪天|几点|了吗|了没)",
        r"|(?:何时|什么时候|哪天|几点).{0,20}(?:同步|检查|更新|补查)"
    )
);
pattern!(
    MISSING,
    concat!(
        r"(?:为什么|怎么|为何).{0,35}(?:没(?:有)?|未|收不到|看不到).{0,22}",
        r"(?:收[到进录]|汇入|同步|读到|更新|作业|消息|通知|事项|日程)|没(?:有)?(?:收[到进录]|汇入|同步|读到)|收不到|看不到"
    )
);
pattern!(PREFIX, r"^(?:请|帮我|我想)?\s*");
pattern!(
    WRITE,
    r"^(?:暂停|停止|删除|关闭|开启|设置|修改|调整|重新(?:接入|连接|登录|同步)?|立即(?:同步|更新|补查)|收集|跟进|再收|只收|改成|把|将|添加)"
);
pattern!(
    READ_INTAKE,
    r"^(?:汇入(?:[ ·-]*状态|正常)|收录(?:状态|正常))"
);
pattern!(
    NEXT,
    r"(?:同时|顺便|然后|并且|并|再|[，,。；;\n])\s*(?:把|将|暂停|停止|删除|关闭|开启|立即同步|重新连接|设置|修改)"
);
pattern!(
    ITEM_POINTER,
    r"^(?:请问)?\s*(?:第[零一二三四五六七八九十两0-9]+[条项个]|这(?:一)?[条项]|刚才那(?:一)?[条项])"
);
pattern!(
    ABOUT_STATUS,
    r"(?:有哪些|有什么|查(?:看|找)?).{0,30}(?:关于|有关).{0,24}(?:状态|同步).{0,20}(?:通知|事项|消息|资料)"
);
pattern!(
    READ_TIME,
    concat!(
        r"(?:最近|上次|上回|最后一次).{0,24}(?:读到|收到|收录|汇入).{0,18}(?:时间|何时|什么时候|哪天|几点|了吗|了没)",
        r"|(?:何时|什么时候|哪天|几点).{0,24}(?:读到|收到|收录|汇入)"
    )
);
pattern!(
    FEWER,
    r"(?:为什么|怎么|为何).{0,20}(?:少了|变少|漏了|没出现)"
);
pattern!(
    GROUP,
    r#"(?i)(qq|微信)\s*群(?:聊)?\s*[「『“"]([^」』”"]+)[」』”"]"#
);
pattern!(
    CHANNEL,
    r#"(应用|网页源?|网站|栏目|日历)\s*[「『“"]([^」』”"\r\n]{1,120})[」』”"]"#
);
pattern!(QQ, r"(?:^|[^a-z0-9_./-])qq(?:$|[^a-z0-9_./-])");

fn allows_read(text: &str) -> bool {
    let verb = PREFIX.replace(text, "");
    if (verb.starts_with("汇入") || verb.starts_with("收录")) && !READ_INTAKE.is_match(&verb) {
        return false;
    }
    !WRITE.is_match(&verb)
        && !NEXT.is_match(text)
        && !ITEM_POINTER.is_match(text)
        && !ABOUT_STATUS.is_match(text)
}

fn any(text: &str, choices: &[&str]) -> bool {
    choices.iter().any(|v| text.contains(v))
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct CoverageQuery {
    pub targets: BTreeSet<String>,
    pub diagnosing: bool,
}

impl CoverageQuery {
    pub fn shows(&self, target: &str) -> bool {
        if self.targets.is_empty() {
            !matches!(target, "CHAOXING" | "UCAS" | "NOTIFICATIONS")
        } else {
            self.targets.contains(target)
        }
    }
}

pub fn coverage_query(raw: &str) -> Option<CoverageQuery> {
    let normalized = normalized(raw);
    let phrase = QUOTED.replace_all(&normalized, " ");
    if !allows_read(&phrase) {
        return None;
    }
    let mut targets = BTreeSet::new();
    for (target, matches) in [
        ("QQ", QQ.is_match(&phrase)),
        ("WECHAT", phrase.contains("微信")),
        ("CHAOXING", phrase.contains("学习通")),
        ("UCAS", phrase.contains("国科大在线")),
        ("WEB", any(&phrase, &["网页", "网站", "rss"])),
        ("CALENDAR", phrase.contains("日历")),
        (
            "NOTIFICATIONS",
            any(&phrase, &["系统通知", "通知权限", "通知采集"]),
        ),
    ] {
        if matches {
            targets.insert(target.to_owned());
        }
    }
    if !targets.contains("CHAOXING")
        && !targets.contains("UCAS")
        && any(&phrase, &["课程平台", "课程同步"])
    {
        targets.insert("COURSES".to_owned());
    }
    let diagnosing = MISSING.is_match(&phrase);
    (STATUS.is_match(&phrase)
        || diagnosing && (!targets.is_empty() || any(&phrase, &["汇入", "作业"])))
    .then_some(CoverageQuery {
        targets,
        diagnosing,
    })
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct NamedSource {
    pub source: String,
    pub identity: String,
    pub label: String,
    pub kind: Option<String>,
}

impl NamedSource {
    pub fn new(source: &str, identity: &str, label: &str) -> Self {
        Self {
            source: source.to_owned(),
            identity: identity.to_owned(),
            label: label.to_owned(),
            kind: None,
        }
    }
    pub fn chat_notifications(source: &str) -> Result<Self, String> {
        if !matches!(source, "QQ" | "WECHAT") {
            return Err("请选择 QQ 或微信。".into());
        }
        Ok(Self::new(source, "", source_label(source)))
    }
    pub fn chat(&self) -> bool {
        matches!(self.source.as_str(), "QQ" | "WECHAT")
    }
    pub fn chat_platform(&self) -> bool {
        self.chat() && self.identity.is_empty()
    }
    pub fn key(&self) -> String {
        if self.chat_platform() {
            return format!("notification:{}", self.source);
        }
        match self.source.as_str() {
            "APP" => application_key(&self.identity),
            "IMPORT" | "WEB" => website_key(&self.identity),
            _ => group_key(&self.source, &self.identity),
        }
    }
    pub fn heading(&self) -> String {
        if self.chat_platform() {
            format!("{}通知", source_label(&self.source))
        } else if self.chat() {
            format!("{}群「{}」", source_label(&self.source), self.label)
        } else {
            self.label.clone()
        }
    }
}

fn valid_label(text: &str, max: usize) -> bool {
    !text.trim().is_empty()
        && text.encode_utf16().count() <= max
        && !text.chars().any(char::is_control)
}

pub(crate) fn app_names(inbox: &Inbox, rule: &Rule) -> BTreeMap<String, String> {
    let mut names = BTreeMap::new();
    if let Ok(Value::Object(values)) = serde_json::from_str::<Value>(inbox.get("application.names"))
    {
        for (key, value) in values {
            if let Some(label) = value
                .as_str()
                .filter(|label| valid_label(label, 120) && valid_label(&key, 512))
            {
                names.insert(key, label.to_owned());
            }
        }
    }
    for (id, binding) in &rule.applications {
        names.insert(id.clone(), binding.label.clone());
    }
    names
}

fn application(label: &str, known: &BTreeMap<String, String>) -> Result<NamedSource, String> {
    let normalized_label = normalized(label);
    if let Some((key, name)) = known
        .iter()
        .find(|(key, _)| normalized(key) == normalized_label)
    {
        return Ok(NamedSource::new("APP", key, name));
    }
    let mut hits = known
        .iter()
        .filter(|(_, name)| normalized(name) == normalized_label);
    let first = hits.next();
    if hits.next().is_some() {
        return Err("找到同名应用，请用包名或 Windows 应用标识指定。".into());
    }
    Ok(match first {
        Some((key, name)) => NamedSource::new("APP", key, name),
        None => NamedSource::new("APP", "", label),
    })
}

fn website_label(address: &str, rule: &Rule) -> String {
    if let Some(alias) = rule.website_names.get(address) {
        return alias.label();
    }
    let value = address
        .split_once("://")
        .map(|(_, rest)| rest)
        .unwrap_or_default()
        .split(['?', '#'])
        .next()
        .unwrap_or_default();
    let value = if value.ends_with('/') && value.matches('/').count() == 1 {
        &value[..value.len() - 1]
    } else {
        value
    };
    if value.encode_utf16().count() <= 72 {
        value.into()
    } else {
        format!("{}…", value.chars().take(71).collect::<String>())
    }
}

fn site(label: &str, rule: &Rule) -> Result<NamedSource, String> {
    let wanted = normalized(label);
    let mut hits = rule.configured_feeds.iter().filter(|url| {
        normalized(&website_label(url, rule)) == wanted
            || rule
                .website_names
                .get(*url)
                .is_some_and(|alias| normalized(&alias.publisher) == wanted)
    });
    let first = hits.next();
    if hits.next().is_some() {
        return Err("找到同名网页，请写明要核对的网址。".into());
    }
    Ok(match first {
        Some(address) => NamedSource::new("IMPORT", address, &website_label(address, rule)),
        None => NamedSource::new("IMPORT", "", label),
    })
}

fn literal_kind(phrase: &str) -> Option<String> {
    let mut found = None;
    for (kind, words) in [
        (
            "HOMEWORK",
            &["作业", "课后练习", "习题", "实验报告", "提交实验", "交实验"][..],
        ),
        (
            "EVENT",
            &["报名", "报满", "招募", "名额", "注册截止", "活动"],
        ),
        (
            "REFERENCE",
            &["资料", "文档", "附件", "讲义", "指南", "手册", "教程"],
        ),
        (
            "SCHEDULE",
            &[
                "日程",
                "会议",
                "例会",
                "周会",
                "组会",
                "讨论会",
                "交流会",
                "研讨会",
                "分享会",
                "报告会",
                "答辩",
                "讲座",
                "工作坊",
                "开会",
                "面试",
            ],
        ),
    ] {
        if any(phrase, words) {
            if found.is_some() {
                return None;
            }
            found = Some(kind.to_owned());
        }
    }
    found
}

fn push(found: &mut BTreeMap<(String, String), NamedSource>, source: NamedSource) {
    let key = source.key();
    let id = if key.is_empty() {
        normalized(&source.label)
    } else {
        key
    };
    found.entry((source.source.clone(), id)).or_insert(source);
}

fn ascii_edge(c: char) -> bool {
    c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '!' | '/')
}

fn known_mentions(
    text: &str,
    apps: &BTreeMap<String, String>,
    rule: &Rule,
    found: &mut BTreeMap<(String, String), NamedSource>,
) {
    let mut known: BTreeMap<String, Vec<NamedSource>> = BTreeMap::new();
    let mut add = |label: &str, source: NamedSource| {
        let label = normalized(label);
        if !label.is_empty() {
            known.entry(label).or_default().push(source);
        }
    };
    for (id, label) in apps {
        if matches!(
            normalized(label).as_str(),
            "easyddl"
                | "轻松汇"
                | "qq"
                | "tim"
                | "微信"
                | "wechat"
                | "weixin"
                | "超星学习通"
                | "学习通"
                | "国科大在线"
                | "超星"
        ) {
            continue;
        }
        let target = NamedSource::new("APP", id, label);
        add(id, target.clone());
        add(label, target);
    }
    let qq = QQ.is_match(text);
    let wechat = text.contains("微信");
    for platform in ["QQ", "WECHAT"] {
        if qq != wechat && qq != (platform == "QQ") {
            continue;
        }
        for group in rule.groups(platform).iter().chain(
            rule.chat_additions
                .iter()
                .filter(|a| a.source == platform)
                .flat_map(|a| a.groups.iter()),
        ) {
            add(group, NamedSource::new(platform, group, group));
        }
    }
    for address in &rule.configured_feeds {
        let label = website_label(address, rule);
        let target = NamedSource::new("IMPORT", address, &label);
        add(&label, target.clone());
        if let Some(alias) = rule.website_names.get(address) {
            add(&alias.publisher, target);
        }
    }
    // Prefer the most specific overlapping alias, but keep equally named
    // sources distinct so the user can disambiguate without guessing.
    let mut mentions = Vec::new();
    for (label, targets) in &known {
        for (start, matched) in text.match_indices(label) {
            let end = start + matched.len();
            let left = label.starts_with(ascii_edge) && text[..start].ends_with(ascii_edge);
            let right = label.ends_with(ascii_edge) && text[end..].starts_with(ascii_edge);
            if !left && !right {
                mentions.push((start, end, label.encode_utf16().count(), targets));
            }
        }
    }
    mentions.sort_by_key(|(_, _, len, _)| Reverse(*len));
    let mut selected = Vec::new();
    for (start, end, _, targets) in mentions {
        if selected
            .iter()
            .any(|&(left, right)| left < end && start < right)
        {
            continue;
        }
        selected.push((start, end));
        for source in targets {
            push(found, source.clone());
        }
    }
}

pub fn named_coverage(inbox: &Inbox, raw: &str) -> Result<Option<NamedSource>, String> {
    if raw.len() > 16_384 {
        return Ok(None);
    }
    let bare = normalized(&URL.replace_all(raw, " "));
    let phrase = QUOTED.replace_all(&bare, " ");
    if phrase.encode_utf16().count() > 1_000
        || !allows_read(&phrase)
        || !(STATUS.is_match(&phrase)
            || MISSING.is_match(&phrase)
            || READ_TIME.is_match(&phrase)
            || FEWER.is_match(&phrase))
    {
        return Ok(None);
    }
    let rule = Rule::from_inbox(inbox);
    let apps = app_names(inbox, &rule);
    let mut found = BTreeMap::new();
    for group in GROUP.captures_iter(raw) {
        let label = group[2].trim();
        if !valid_label(label, 120) {
            return Err("请写明要核对的来源名称。".into());
        }
        let source = if group[1].eq_ignore_ascii_case("qq") {
            "QQ"
        } else {
            "WECHAT"
        };
        push(&mut found, NamedSource::new(source, label, label));
    }
    for explicit in CHANNEL.captures_iter(&GROUP.replace_all(raw, " ")) {
        let label = explicit[2].trim();
        if !valid_label(label, 120) {
            return Err("请写明要核对的来源名称。".into());
        }
        let named = if &explicit[1] == "应用" {
            application(label, &apps)?
        } else {
            site(label, &rule)?
        };
        push(&mut found, named);
    }
    let web = any(
        &phrase,
        &[
            "rss", "atom", "网站", "网页", "日历", "跟进", "关注", "追踪", "汇入", "接入",
        ],
    );
    for link in URL.find_iter(raw) {
        let address = link
            .as_str()
            .trim_end_matches(['）', ')', ']', '】', '}', '>', '.', ',', ';', '!', '?']);
        if valid_address(address)
            && (web || FEED_PATH.is_match(address) || rule.configured_feeds.contains(address))
        {
            push(
                &mut found,
                NamedSource::new("IMPORT", address, &website_label(address, &rule)),
            );
        }
    }
    if found.is_empty() {
        known_mentions(&bare, &apps, &rule, &mut found);
    }
    if found.len() > 1 {
        return Err("请用一个准确的群名、应用标识或网页地址指定要核对的来源。".into());
    }
    Ok(found.into_values().next().map(|mut source| {
        source.kind = literal_kind(&phrase.replace(&normalized(&source.label), " "));
        source
    }))
}

/// Old app notifications had delivery proofs but no explicit provenance.
/// Resolve them locally across neighboring calendar days for time-zone moves.
pub fn agenda_receipts<'a>(
    evidence: &Evidence,
    known_apps: impl IntoIterator<Item = &'a str>,
) -> BTreeMap<String, i64> {
    let mut result = receipts(&evidence.provenance, evidence.time);
    if evidence.channel != "APP" || !result.is_empty() {
        return result;
    }
    let Some(day) = local_time(evidence.time).map(|t| t.date_naive()) else {
        return result;
    };
    for id in known_apps.into_iter().filter(|s| !s.is_empty()) {
        for offset in -2..=2 {
            let Some(date) = day.checked_add_signed(Duration::days(offset)) else {
                continue;
            };
            let delivery = digest(&format!("{id}\n{date}\n{}", evidence.body));
            if evidence.key == digest(&format!("live:windows-application:{delivery}")) {
                result.insert(application_key(id), evidence.time);
                return result;
            }
        }
    }
    result
}

pub fn recent_source_original(inbox: &Inbox, named: &NamedSource) -> i64 {
    let key = named.key();
    if key.is_empty() {
        return 0;
    }
    let channel = if named.source == "IMPORT" {
        "WEB"
    } else {
        &named.source
    };
    inbox
        .items
        .iter()
        .filter(|item| {
            !item.sample
                && named.kind.as_ref().is_none_or(|kind| *kind == item.kind)
                && visible(item)
        })
        .flat_map(|item| &item.evidence)
        .filter(|e| {
            !e.approximate
                && e.channel != "IMPORT"
                && e.channel == channel
                && (named.chat_platform()
                    || agenda_receipts(e, [named.identity.as_str()]).contains_key(&key))
        })
        .map(|e| e.time)
        .max()
        .unwrap_or_default()
}

pub fn intake_originals(inbox: &Inbox, since: i64) -> Vec<&Evidence> {
    let mut originals = inbox
        .items
        .iter()
        .filter(|i| !i.sample && visible(i))
        .flat_map(|i| &i.evidence)
        .filter(|e| !e.approximate && e.channel != "IMPORT" && e.time >= since)
        .collect::<Vec<_>>();
    originals.sort_by_key(|e| Reverse(e.time));
    originals.truncate(240);
    originals
}

pub fn retained(time: i64, format: impl FnOnce(i64) -> String) -> String {
    if time > 0 {
        format!("最近留存原文的发送时间 · {}", format(time))
    } else {
        "本机暂无这一个来源的原文记录。".into()
    }
}

pub fn notification_evidence(
    last_body: i64,
    admitted: i64,
    format: impl FnOnce(i64) -> String,
) -> String {
    if last_body < 0 && last_body.saturating_neg() > admitted {
        "最近通知没有可读正文".into()
    } else if admitted > 0 {
        format!("最近收录 {}", format(admitted))
    } else if last_body > 0 {
        READABLE_NOTICE.into()
    } else {
        "尚未读到可筛选的通知".into()
    }
}
