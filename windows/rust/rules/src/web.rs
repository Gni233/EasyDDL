//! Offline resolution of explicitly requested public sources. This module
//! proposes addresses and scopes only. The feed service owns network checks.
use crate::{links, normalize, unique_push, width, without_links, Rule, Scope, WebsiteName};
use easyddl_course_links::hash;
use easyddl_domain::Inbox;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};
use url::Url;

pub const UCAS_NOTICES: &str = "https://www.ucas.ac.cn/tz/index.htm";

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Target {
    pub label: String,
    pub address: String,
    pub release: bool,
    pub clause: String,
    pub website_name: Option<WebsiteName>,
}
impl Target {
    pub fn remembered(&self) -> bool {
        self.website_name.is_some()
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingWebAddress {
    pub id: String,
    pub scope: Scope,
}

impl PendingWebAddress {
    pub fn new(scope: Scope) -> Self {
        // Local correlation ID only. Use the UUID layout required by the
        // Java reader without giving any private feed URL to a generator.
        static SEQUENCE: AtomicU64 = AtomicU64::new(0);
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_nanos();
        let key = hash(&format!(
            "pending-web:{}:{nanos}:{}",
            std::process::id(),
            SEQUENCE.fetch_add(1, Ordering::Relaxed)
        ));
        let id = format!(
            "{}-{}-4{}-8{}-{}",
            &key[..8],
            &key[8..12],
            &key[13..16],
            &key[17..20],
            &key[20..32]
        );
        Self { id, scope }
    }
}

pub fn calendar_pending(inbox: &Inbox) -> bool {
    inbox
        .get("calendarAddressPending")
        .eq_ignore_ascii_case("true")
}
pub fn pending_addresses(inbox: &Inbox) -> Vec<PendingWebAddress> {
    decode_pending_addresses(inbox.get("pendingWebAddress")).unwrap_or_default()
}

pub fn decode_pending_addresses(raw: &str) -> Result<Vec<PendingWebAddress>, String> {
    if raw.trim().is_empty() {
        return Ok(vec![]);
    }
    if raw.len() > 512_000 {
        return Err("待接入网页内容过长。".into());
    }
    let value: Value = serde_json::from_str(raw).map_err(|_| "无法读取待接入网页。")?;
    if value.is_object() {
        return Ok(vec![PendingWebAddress {
            id: "00000000-0000-0000-0000-000000000001".into(),
            scope: Scope::from_json(&value)?,
        }]);
    }
    let rows = value.as_array().ok_or("待接入网页格式无效。")?;
    let mut pending = Vec::new();
    let mut seen = BTreeSet::new();
    for row in rows {
        let id = row["id"]
            .as_str()
            .filter(|s| pattern!(r"(?i)^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$").is_match(s))
            .ok_or("待接入网页标识无效。")?
            .to_ascii_lowercase();
        if seen.insert(id.clone()) {
            pending.push(PendingWebAddress {
                id,
                scope: Scope::from_json(&row["scope"])?,
            });
        }
    }
    Ok(pending)
}

pub fn encode_pending_addresses(entries: &[PendingWebAddress]) -> Result<String, String> {
    if entries.is_empty() {
        return Ok(String::new());
    }
    let encoded = Value::Array(
        entries
            .iter()
            .map(|e| json!({"id":e.id,"scope":e.scope.json()}))
            .collect(),
    )
    .to_string();
    if decode_pending_addresses(&encoded)? != entries {
        return Err("待接入网页范围无效。".into());
    }
    Ok(encoded)
}

pub fn valid_address(address: &str) -> bool {
    if address.is_empty()
        || address.len() > 8192
        || width(address) > 2048
        || address.chars().any(|c| c.is_whitespace() || c.is_control())
        || address.contains(['\\', '<', '>', '"', '{', '}'])
        || !address
            .get(..8)
            .is_some_and(|s| s.eq_ignore_ascii_case("https://"))
    {
        return false;
    }
    let authority = address[8..]
        .split(['/', '?', '#'])
        .next()
        .unwrap_or_default();
    if authority.is_empty() || authority.contains('@') {
        return false;
    }
    let Ok(url) = Url::parse(address) else {
        return false;
    };
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.fragment().is_some()
    {
        return false;
    }
    // Address parsing is offline. The transport also checks the resolved
    // endpoint at connect time. Never propose obvious loopback/intranet URLs.
    match url.host() {
        Some(url::Host::Domain(domain)) => {
            let domain = domain.trim_end_matches('.');
            domain.contains('.')
                && ![
                    ".localhost",
                    ".local",
                    ".internal",
                    ".lan",
                    ".home",
                    ".corp",
                    ".onion",
                ]
                .iter()
                .any(|suffix| domain.ends_with(suffix))
                && domain.split('.').all(|label| {
                    !label.is_empty()
                        && label.len() <= 63
                        && !label.starts_with('-')
                        && !label.ends_with('-')
                        && label
                            .bytes()
                            .all(|b| b.is_ascii_alphanumeric() || b == b'-')
                })
        }
        Some(url::Host::Ipv4(addr)) => {
            let [a, b, _, _] = addr.octets();
            !addr.is_loopback()
                && !addr.is_private()
                && !addr.is_link_local()
                && !addr.is_broadcast()
                && a != 0
                && a < 224
                && !(a == 100 && (64..=127).contains(&b))
                && !(a == 198 && (18..=19).contains(&b))
        }
        Some(url::Host::Ipv6(addr)) => {
            (addr.segments()[0] & 0xe000) == 0x2000 && !addr.is_loopback() && !addr.is_unspecified()
        }
        None => false,
    }
}

pub(crate) fn addresses(text: &str) -> Result<Vec<String>, String> {
    let mut out = Vec::new();
    for link in links().find_iter(text) {
        let address = link
            .as_str()
            .trim_end_matches(['）', ')', ']', '】', '}', '>', '.', ',', ';', '!', '?']);
        if !valid_address(address) {
            return Err("请输入不含账号和锚点的 HTTPS 网页源地址。".into());
        }
        unique_push(&mut out, address.to_owned());
    }
    if out.len() > 12 {
        return Err("最多添加 12 个网页源。".into());
    }
    Ok(out)
}

pub(crate) fn feeds(inbox: &Inbox) -> Result<Vec<String>, String> {
    let count = inbox
        .fields
        .get("feeds")
        .map(|s| s.parse::<usize>())
        .transpose()
        .map_err(|_| "网页源数量无效。")?
        .unwrap_or_default();
    if count > 12 {
        return Err("最多添加 12 个网页源。".into());
    }
    let mut out = Vec::new();
    for i in 0..count {
        let addr = inbox.get(&format!("feed.{i}"));
        if !valid_address(addr) {
            return Err("已保存的网页源地址无效。".into());
        }
        unique_push(&mut out, addr.to_string());
    }
    Ok(out)
}

pub(crate) fn source_part(clause: &str) -> &str {
    if let Some(exclusion) = pattern!(
        r"(?:不|别|不要|不用|无需)(?:收|跟进|汇入|关注)|(?:取消|关闭|停止)(?:跟进|汇入|关注)|排除"
    )
    .find(clause)
    {
        if clause[exclusion.end()..]
            .trim_matches(|c: char| c.is_whitespace() || "啊吧了呀。！!".contains(c))
            .is_empty()
        {
            return "";
        }
        &clause[..exclusion.start()]
    } else {
        clause
    }
}

fn native(text: &str) -> bool {
    pattern!(r"(?i)(?:^|[^a-z0-9_./-])qq(?:$|[^a-z0-9_./-])|微信|学习通|超星|国科大在线")
        .is_match(text)
}

fn publisher_targets(clause: &str) -> Vec<Target> {
    let source = source_part(clause);
    if native(source) || pattern!(r"私有|群聊|内部|登录后|手动导入").is_match(source) {
        return vec![];
    }
    let mut targets = Vec::new();
    if pattern!(r"公告|公示|通知|报名").is_match(source) {
        for (matched,name,url) in [
            (pattern!(r"(?:北京大学|北大)\s*(?:的\s*)?教务").is_match(source),"北京大学教务部","https://dean.pku.edu.cn/web/notice.php"),
            (pattern!(r"(?:首都师范大学|首都师大|首师大)\s*(?:的\s*)?教务").is_match(source),"首都师范大学教务处","https://jwc.cnu.edu.cn/tzgg/index.htm"),
            (pattern!(r"(?:中国科学院大学|国科大|ucas)\s*(?:的\s*)?(?:本科教育网|本科教务)").is_match(source),"中国科学院大学本科教育网","https://bkjy.ucas.ac.cn/index.php/tzgg"),
            (pattern!(r"(?:中国科学院大学|国科大|ucas)\s*(?:的\s*)?(?:官网|官方)?\s*(?:通知|公告|公示)").is_match(source),"中国科学院大学通知公告",UCAS_NOTICES),
        ] {
            if matched { targets.push(Target{label:name.into(),address:url.into(),release:false,clause:clause.into(),website_name:None}); }
        }
    }
    if pattern!(r"(?:^|[^a-z0-9_./-])github(?:$|[^a-z0-9_./-])").is_match(source)
        && pattern!(r"发布|新版本|版本更新|release").is_match(source)
    {
        for cap in pattern!(
            r"(?:^|[^a-z0-9_.@/:-])([a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?)/([a-z0-9_.-]{1,100})"
        )
        .captures_iter(source)
        {
            let Some(full) = cap.get(0) else { continue };
            if source[full.end()..]
                .starts_with(|c: char| c.is_ascii_alphanumeric() || "_./-".contains(c))
            {
                continue;
            }
            let repo = cap[2].trim_end_matches('.');
            if repo.is_empty() {
                continue;
            }
            let path = format!("{}/{repo}", &cap[1]);
            targets.push(Target {
                label: format!("GitHub {path} 的版本发布"),
                address: format!("https://github.com/{path}/releases.atom"),
                release: true,
                clause: clause.into(),
                website_name: None,
            });
        }
    }
    targets
}

fn remembered(
    clause: &str,
    names: &BTreeMap<String, WebsiteName>,
) -> Result<Option<Target>, String> {
    let source = source_part(clause);
    if names.is_empty()
        || native(source)
        || pattern!(r"私有|群聊|内部|登录后|手动导入|^\s*(?:关键词|包含|排除|屏蔽)")
            .is_match(source)
        || !pattern!(
            r"官网|网站|网页|博客|公告|版本发布|版本更新|新版本|rss|atom|blog|releases|changelog"
        )
        .is_match(source)
    {
        return Ok(None);
    }
    let section = if pattern!(r"博客|blog").is_match(source) {
        "BLOG"
    } else if source.contains("通知公告") {
        "NOTICES"
    } else if source.contains("公告") {
        "NEWS"
    } else if pattern!(r"版本|发布|release|changelog").is_match(source) {
        "RELEASES"
    } else {
        "ANY"
    };
    let mut matched = None;
    for (address, name) in names {
        if section != "ANY" && name.section != section {
            continue;
        }
        let publisher = normalize(&name.publisher);
        let Some((before, after)) = source.split_once(&publisher) else {
            continue;
        };
        let ascii = |c: char| c.is_ascii_alphanumeric() || "_-".contains(c);
        if publisher.starts_with(ascii) && before.ends_with(ascii)
            || publisher.ends_with(ascii) && after.starts_with(ascii)
        {
            continue;
        }
        if matched.is_some() {
            return Err("找到多个匹配的网页源。请写明发布方和栏目，或附上具体地址。".into());
        }
        matched = Some(Target {
            label: name.label(),
            address: address.clone(),
            release: name.section == "RELEASES",
            clause: clause.into(),
            website_name: Some(name.clone()),
        });
    }
    Ok(matched)
}

/// Resolve built-in publishers, user-written addresses and already verified
/// aliases. Links in an unrelated chat/course clause do not become feeds.
pub fn requested(instruction: &str, inbox: &Inbox) -> Result<Vec<Target>, String> {
    requested_for(instruction, &Rule::from_inbox(inbox))
}

pub(crate) fn requested_for(instruction: &str, rule: &Rule) -> Result<Vec<Target>, String> {
    let mut targets = Vec::new();
    let mut found = BTreeSet::new();
    let mut masked = instruction.to_string();
    let mut addresses = addresses(instruction)?;
    let mut by_length: Vec<_> = (0..addresses.len()).collect();
    by_length.sort_by_key(|i| std::cmp::Reverse(addresses[*i].len()));
    for index in by_length {
        masked = masked.replace(&addresses[index], &format!("「网页源 {}」", index + 1));
    }
    let text = normalize(&masked);
    let separated=pattern!(r"(?:以及|并且|和|及)\s*(qq|微信|学习通|超星|国科大在线|网页|网站|github|北京大学|北大|首都师范大学|首都师大|首师大|中国科学院大学|国科大|ucas)").replace_all(&text,"，$1");
    let clauses: Vec<_> = separated
        .split(['，', ',', '、', '。', '；', ';', '\r', '\n'])
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .collect();
    let qualified = |i: usize| {
        let mut clause = clauses[i].to_string();
        for next in &clauses[i + 1..] {
            if !pattern!(r"^(?:(?:只|仅)(?:收|汇入|跟进)|关键词|包含|不限关键词|清除关键词)")
                .is_match(next)
                || next.contains("「网页源 ")
                || native(next) && !next.starts_with("关键词")
                || !publisher_targets(next).is_empty()
            {
                break;
            }
            clause.push('，');
            clause.push_str(next);
        }
        clause
    };
    for (index, address) in addresses.drain(..).enumerate() {
        let marker = format!("「网页源 {}」", index + 1);
        for (i, clause) in clauses.iter().enumerate() {
            if !source_part(clause).contains(&marker) {
                continue;
            }
            let plain = clause.replace(&marker, " ");
            let explicit = pattern!(r"rss|atom|网站|网页|日历|icalendar").is_match(&plain);
            let feed_url = pattern!(
                r"(?i)/(?:rss|atom|feed|feeds)(?:[/.?_-]|$)|\.(?:rss|atom|xml|ics)(?:\?|$)"
            )
            .is_match(&address);
            let follow = pattern!(r"跟进|关注|追踪|监测|汇入|接入|订阅|添加").is_match(&plain);
            if explicit || feed_url || !native(&plain) && (plain.trim().is_empty() || follow) {
                found.insert(address.clone());
                targets.push(Target {
                    address: address.clone(),
                    clause: qualified(i).replace(&marker, " "),
                    ..Target::default()
                });
            }
            break;
        }
    }
    for (i, clause) in clauses.iter().enumerate() {
        if clause.contains("「网页源 ") {
            continue;
        }
        let mut candidates = publisher_targets(&without_links(clause));
        if candidates.is_empty() {
            if let Some(target) = remembered(clause, &rule.website_names)? {
                candidates.push(target);
            }
        }
        for mut target in candidates {
            if found.insert(target.address.clone()) {
                target.clause = qualified(i);
                targets.push(target);
            }
        }
    }
    Ok(targets)
}
