use crate::{
    net::{source_url, verified_url, Failure},
    source::{commit, discover, list},
    time::chinese_date,
    MAX_SOURCES, TOO_MANY,
};
use easyddl_domain::Inbox;
use easyddl_rules::{normalize, website_key, InstructionMemory, Rule, Scope, WebsiteName};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use uuid::Uuid;

const INVALID: &str = "无法读取待接入网页。";
const STALE: &str = "这条网页接入请求已改变，请从汇入状态重新打开。";
const DUPLICATE: &str = "此地址已有汇入范围，请核对要更正的栏目地址。";
const MANUAL: i64 = -1;

pub(crate) fn names_publisher(raw: &str, publisher: &str) -> bool {
    let name = normalize(publisher);
    if name.is_empty() {
        return false;
    }
    let text = normalize(raw);
    if !name.starts_with(|c: char| c.is_ascii_alphanumeric())
        || !name.ends_with(|c: char| c.is_ascii_alphanumeric())
    {
        return text.contains(&name);
    }
    text.match_indices(&name).any(|(offset, _)| {
        !text[..offset]
            .chars()
            .next_back()
            .is_some_and(|c| c.is_ascii_alphanumeric())
            && !text[offset + name.len()..]
                .chars()
                .next()
                .is_some_and(|c| c.is_ascii_alphanumeric())
    })
}

pub(crate) fn matches_section(raw: &str, section: &str) -> bool {
    match section {
        "BLOG" => re!(r"(?i)博客|\b(?:blogs?|weblog)\b").is_match(raw),
        "NEWS" => re!(r"(?i)新闻|公告|资讯|动态|\b(?:news|announcements|press)\b").is_match(raw),
        "NOTICES" => re!(r"(?i)公告|通知公示|官网通知|网站通知|\b(?:notices?|announcements?)\b")
            .is_match(raw),
        "RELEASES" => re!(r"(?i)发布|版本|\b(?:releases?|changelog|versions?)\b").is_match(raw),
        "ANY" => true,
        _ => false,
    }
}

pub(crate) fn requested_section(raw: &str) -> &'static str {
    ["BLOG", "NOTICES", "NEWS", "RELEASES"]
        .into_iter()
        .find(|section| matches_section(raw, section))
        .unwrap_or("ANY")
}

pub(crate) struct Verified {
    pub address: String,
    pub discovery: String,
}
const FIRST_RETRY: i64 = 15 * 60_000;
const MAX_RETRY: i64 = 6 * 60 * 60_000;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Pending {
    pub id: String,
    pub publisher: String,
    pub address: String,
    pub scope: Scope,
    pub section: String,
    pub attempts: i32,
    pub next: i64,
    pub problem: String,
}

fn web_request(text: &str) -> bool {
    re!(r"(?i)官网|官方网站|官方网页|官方博客|官方公告|公开网页|公开公告|网页|网站|博客|版本发布|版本更新|新版本|rss|atom|blog|releases|changelog").is_match(text)
}

fn check_candidate(
    publisher: &str,
    address: &str,
    scope: &Scope,
    section: &str,
) -> Result<(), String> {
    if !re!(r"^[\p{L}\p{N}][\p{L}\p{N} .+&_-]{1,47}$").is_match(publisher)
        || web_request(publisher)
        || !matches!(section, "ANY" | "BLOG" | "NEWS" | "NOTICES" | "RELEASES")
    {
        return Err("需要明确的网页发布方和栏目。".into());
    }
    let url = verified_url(address)?;
    if url.query().is_some() || url.path().len() > 500 || scope.calendar {
        return Err("网页建议需要使用公开栏目的 HTTPS 地址。".into());
    }
    scope.validate()
}

pub(crate) fn equivalent(first: &str, second: &str) -> bool {
    first == second || matches!((source_url(first),source_url(second)),(Ok(a),Ok(b)) if a==b)
}

impl Pending {
    fn fresh(publisher: &str, address: &str, scope: Scope, section: &str) -> Result<Self, String> {
        let publisher = publisher.trim();
        check_candidate(publisher, address, &scope, section)?;
        let address = verified_url(address)?.to_string();
        Ok(Self {
            id: Uuid::new_v4().to_string(),
            publisher: publisher.into(),
            address,
            scope,
            section: section.into(),
            attempts: 0,
            next: 0,
            problem: String::new(),
        })
    }

    pub fn summary(&self, enabled: bool) -> String {
        let state = if !enabled {
            "已暂停".into()
        } else if self.problem.is_empty() {
            "等待核对".into()
        } else if self.next == MANUAL {
            format!("{} · 可手动重试", self.problem)
        } else {
            format!("{} · 下次检查 {}", self.problem, chinese_date(self.next))
        };
        format!("{} · {state}", self.publisher)
    }

    pub fn json(&self) -> Value {
        json!({"id":self.id,"publisher":self.publisher,"address":self.address,
            "scope":self.scope.json(),"section":self.section,"attempts":self.attempts,"next":self.next,"problem":self.problem})
    }

    pub fn from_json(value: &Value) -> Result<Self, String> {
        let get = |name: &str| value.get(name).and_then(Value::as_str).ok_or(INVALID);
        let id = get("id")?;
        if !Uuid::parse_str(id).is_ok_and(|parsed| parsed.to_string() == id) {
            return Err(INVALID.into());
        }
        let publisher = get("publisher")?;
        let address = get("address")?;
        let scope = Scope::from_json(&value["scope"])?;
        let section = get("section")?;
        check_candidate(publisher, address, &scope, section)?;
        let attempts = value["attempts"]
            .as_i64()
            .filter(|n| (0..=6).contains(n))
            .ok_or(INVALID)? as i32;
        let next = value["next"]
            .as_i64()
            .filter(|n| *n >= MANUAL)
            .ok_or(INVALID)?;
        let problem = get("problem")?;
        if problem.encode_utf16().count() > 240 {
            return Err(INVALID.into());
        }
        Ok(Self {
            id: id.into(),
            publisher: publisher.into(),
            address: address.into(),
            scope,
            section: section.into(),
            attempts,
            next,
            problem: crate::safe_message(problem),
        })
    }
}

pub(crate) fn decode(inbox: &Inbox) -> Result<Vec<Pending>, String> {
    let raw = inbox.get("pendingWebsites");
    if raw.trim().is_empty() {
        return Ok(Vec::new());
    }
    if raw.len() > 512_000 {
        return Err(INVALID.into());
    }
    let values: Vec<Value> = serde_json::from_str(raw).map_err(|_| INVALID)?;
    if values.len() > MAX_SOURCES {
        return Err(TOO_MANY.into());
    }
    let mut ids = BTreeSet::new();
    let mut waiting = Vec::new();
    for value in values {
        let row = Pending::from_json(&value)?;
        if !ids.insert(row.id.clone()) {
            return Err(INVALID.into());
        }
        waiting.push(row)
    }
    Ok(waiting)
}

pub(crate) fn encode(rows: &[Pending]) -> Result<String, String> {
    if rows.len() > MAX_SOURCES {
        return Err(TOO_MANY.into());
    }
    if rows.is_empty() {
        return Ok(String::new());
    }
    Ok(Value::Array(rows.iter().map(Pending::json).collect()).to_string())
}

pub fn pending(inbox: &Inbox) -> Vec<Pending> {
    decode(inbox).unwrap_or_default()
}

pub fn propose(
    inbox: &mut Inbox,
    publisher: &str,
    address: &str,
    scope: Scope,
    section: &str,
) -> Result<(), String> {
    let proposed = Pending::fresh(publisher, address, scope, section)?;
    let active = list(inbox);
    if active.iter().any(|v| equivalent(v, &proposed.address)) {
        return Err(DUPLICATE.into());
    }
    let mut waiting = decode(inbox)?;
    if let Some(old) = waiting
        .iter_mut()
        .find(|p| equivalent(&p.address, &proposed.address))
    {
        *old = proposed;
    } else {
        waiting.push(proposed)
    }
    if active.len() + waiting.len() > MAX_SOURCES {
        return Err(TOO_MANY.into());
    }
    inbox.set("pendingWebsites", encode(&waiting)?);
    Ok(())
}

pub fn edit_pending(inbox: &mut Inbox, id: &str, retry: bool) -> Result<(), String> {
    let mut waiting = decode(inbox)?;
    let index = waiting.iter().position(|v| v.id == id).ok_or(STALE)?;
    if retry {
        let old = &waiting[index];
        waiting[index] = Pending::fresh(
            &old.publisher,
            &old.address,
            old.scope.clone(),
            &old.section,
        )?;
    } else {
        waiting.remove(index);
    }
    inbox.set("pendingWebsites", encode(&waiting)?);
    Ok(())
}

fn replacement(inbox: &Inbox, id: &str, address: &str) -> Result<Pending, String> {
    let waiting = decode(inbox)?;
    let old = waiting.iter().find(|v| v.id == id).ok_or(STALE)?;
    let url = verified_url(address)?;
    if url.query().is_some() {
        return Err("请填写不带查询参数的公开栏目地址。".into());
    }
    if equivalent(&old.address, address) {
        return Err("地址未变化。可用「重试」重新核对原地址。".into());
    }
    if list(inbox).iter().any(|v| equivalent(v, address))
        || waiting.iter().any(|p| equivalent(&p.address, address))
    {
        return Err(DUPLICATE.into());
    }
    Pending::fresh(
        &old.publisher,
        url.as_str(),
        old.scope.clone(),
        &old.section,
    )
}

pub fn correct(inbox: &mut Inbox, id: &str, address: &str) -> Result<(), String> {
    let row = replacement(inbox, id, address)?;
    let mut waiting = decode(inbox)?;
    let old = waiting.iter_mut().find(|p| p.id == id).ok_or(STALE)?;
    *old = row;
    inbox.set("pendingWebsites", encode(&waiting)?);
    Ok(())
}

/// Identify one explicit correction request without connecting or changing
/// settings. Confirmation can then replace exactly this pending UUID.
pub fn correction(inbox: &Inbox, instruction: &str) -> Result<Option<(String, String)>, String> {
    let Some(c)=re!(r"^(?:请\s*)?(?:把\s*)?(.+?)\s*的?(?:地址|网址|链接)\s*(?:改|换|更正|更新)(?:成|为)\s*[:：]?\s*((?i:https?://)[^\s，；。！？]+)[。！]?$")
        .captures(instruction.trim()) else{return Ok(None)};
    let compact = |text: &str| normalize(text).replace(' ', "");
    let target = compact(c[1].trim_matches(['「', '」', '“', '”']));
    let waiting = decode(inbox)?;
    let matches=if re!(r"(?:刚才|方才|上次|之前|前面)(?:说的|提到的|确认的|接入的|汇入的|设置的)?(?:那个|这个|那条|这一条|该)?(?:网页源?|网站|栏目|博客)").is_match(&target){
        let memory=InstructionMemory::try_from_inbox(inbox)?;
        let last=memory.turns.iter().rev().find(|v|!v.website_ids.is_empty()).map(|v|v.website_ids.as_slice()).unwrap_or_default();
        if last.len()>1{return Err("上次确认了多个网页，请写明要更正的发布方和栏目。".into())}
        waiting.iter().filter(|p|last.first().is_some_and(|id|id==&website_key(&p.address))).collect::<Vec<_>>()
    }else{
        let matched=waiting.iter().filter(|p|{
            let publisher=compact(&p.publisher);
            let label=compact(&WebsiteName{publisher:p.publisher.clone(),section:p.section.clone(),discovery_address:String::new()}.label());
            target==publisher || target==format!("{publisher}官网") || target==label
                || label.strip_prefix(&publisher).is_some_and(|name|target==format!("{publisher}官网{name}"))
        }).collect::<Vec<_>>();
        if matched.is_empty()&&!web_request(&target)&&!target.contains("栏目")&&!target.contains("通知公告"){return Ok(None)}
        matched
    };
    let [only] = matches.as_slice() else {
        return Err(if matches.is_empty() {
            "没有找到对应的待接入网页。可在「设置 → 网页汇入」核对来源。"
        } else {
            "有多个待接入网页对应这个名称，请写明栏目，或从「待接入网页」选择。"
        }
        .into());
    };
    let replacement = replacement(inbox, &only.id, &c[2])?;
    Ok(Some((only.id.clone(), replacement.address)))
}

/// Bind an optional model suggestion to the publisher and section literally
/// named by the user. It stays untrusted until the confirmed plan is applied
/// and a later public verification succeeds.
pub fn suggestion(
    inbox: &Inbox,
    instruction: &str,
    publisher: &str,
    address: &str,
    scope: Scope,
) -> Result<Option<Pending>, String> {
    let name = publisher.trim();
    let known = discover(instruction, inbox)?;
    let masked =
        re!(r#"(?i)https?://[^\s\p{Z}<>“”"，。；、！？]+"#).replace_all(instruction, "「网页源」");
    let normalized = normalize(&masked);
    let mut remembered = false;
    for clause in re!(r"[，,、。；;\r\n]|以及|并且").split(&normalized) {
        let source = re!(r"(?:只|仅)(?:收|汇入|看|关注)|关键词|不限关键词|清除关键词|排除|屏蔽")
            .split(clause)
            .next()
            .unwrap_or_default();
        if !web_request(source)||!names_publisher(source,name)||source.contains("「网页源」")
            || re!(r"(?i)私有|群聊|内部|登录后|手动导入|\bqq\b|微信|学习通|超星|国科大在线|(?:不要|别|不|不用|无需|取消|关闭|停止)(?:收|跟进|汇入|接入|关注)").is_match(source){continue}
        let section = requested_section(source);
        if known.iter().any(|target| {
            target.website_name.as_ref().is_some_and(|website| {
                normalize(&website.publisher) == normalize(name)
                    && requested_section(&target.clause) == section
            })
        }) {
            remembered = true;
            continue;
        }
        if !discover(source, inbox)?.is_empty() {
            continue;
        }
        return Pending::fresh(name, address, scope, section).map(Some);
    }
    if remembered {
        return Ok(None);
    }
    Err("模型建议超出了这次要求的公开网页范围。".into())
}

pub(crate) fn complete(
    inbox: &mut Inbox,
    expected: &Pending,
    checked: Result<Verified, Failure>,
    now: i64,
) -> Result<Option<Result<String, String>>, String> {
    let mut waiting = decode(inbox)?;
    let mut rule = Rule::try_from_inbox(inbox)?;
    let Some(index) = waiting.iter().position(|p| p == expected) else {
        return Ok(None);
    };
    if !rule.sources.contains("IMPORT") {
        return Ok(None);
    }
    let mut active = list(inbox);
    let failure = match checked {
        Ok(verified) => {
            let address = verified.address;
            if active.iter().any(|v| equivalent(v, &address))
                || waiting
                    .iter()
                    .any(|p| p.id != expected.id && equivalent(&p.address, &address))
            {
                Failure::from("找到了已接入的栏目，请核对这条来源的地址。")
            } else if active.len() >= MAX_SOURCES {
                Failure::from(TOO_MANY)
            } else {
                let known = verified_url(&expected.address)?;
                if verified_url(&address)?.origin() != known.origin()
                    || verified_url(&verified.discovery)?.origin() != known.origin()
                {
                    return Err("核对到的栏目与原站点不一致。".into());
                }
                active.push(address.clone());
                rule.web_scopes
                    .insert(address.clone(), expected.scope.clone());
                rule.verified_websites.insert(address.clone());
                rule.website_names.insert(
                    address.clone(),
                    WebsiteName {
                        publisher: expected.publisher.clone(),
                        section: expected.section.clone(),
                        discovery_address: verified.discovery,
                    },
                );
                waiting.remove(index);
                commit(inbox, &active, rule, &waiting)?;
                return Ok(Some(Ok(address)));
            }
        }
        Err(err) => err,
    };
    let row = &mut waiting[index];
    row.attempts = (row.attempts + 1).min(6);
    row.next = if failure.retryable {
        now.saturating_add((FIRST_RETRY << (row.attempts - 1)).min(MAX_RETRY))
    } else {
        MANUAL
    };
    row.problem = crate::safe_message(&failure.message);
    let problem = row.problem.clone();
    inbox.set("pendingWebsites", encode(&waiting)?);
    Ok(Some(Err(problem)))
}
