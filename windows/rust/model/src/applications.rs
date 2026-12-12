//! Split an intake request using only names the user actually typed. The
//! model sees no installed-app inventory or device identity. It can only
//! return positions and verbatim, complete, non-overlapping source clauses.
use crate::{guidance, scope_with, Configuration, DesktopModel};
use easyddl_rules::{compact, normalize, redact, InstructionMemory, Scope};
use serde_json::{json, Value};
use std::{collections::HashSet, ops::Range};

const INVALID: &str = "请重新说明要跟进的来源和各自的范围。";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppRequest {
    pub name: String,
    pub filters: String,
    pub explicit: bool,
    pub clause: String,
}

pub(crate) struct Masked {
    pub text: String,
    pub links: Vec<(String, String)>,
}

impl Masked {
    pub fn new(raw: &str) -> Self {
        let mut text = String::new();
        let mut links = Vec::new();
        let mut cursor = 0;
        for url in pattern!(r#"(?i)https?://[^\s<>「」『』“”"，。；、！？]+"#).find_iter(raw)
        {
            let mut marker = format!("【链接{}】", links.len() + 1);
            while raw.contains(&marker) {
                marker = format!("【{marker}】");
            }
            text.push_str(&raw[cursor..url.start()]);
            text.push_str(&marker);
            links.push((marker, url.as_str().to_owned()));
            cursor = url.end();
        }
        text.push_str(&raw[cursor..]);
        Self {
            text: redact(&text),
            links,
        }
    }

    pub fn restore(&self, fragment: &str) -> String {
        self.links
            .iter()
            .fold(fragment.to_owned(), |s, (label, link)| {
                s.replace(label, link)
            })
    }
}

#[derive(Debug)]
struct Mention {
    // The numbered candidate covers the typed label. A source can include
    // surrounding quotation marks or a literal, separately quoted group name.
    range: Range<usize>,
    source: Range<usize>,
    connector: bool,
}

impl Mention {
    fn new(text: &str, range: Range<usize>, connector: bool) -> Self {
        let mut source = range.clone();
        let opening = text[..range.start].chars().next_back();
        let closing = text[range.end..].chars().next();
        if let Some((open, close)) = opening
            .zip(closing)
            .filter(|p| matches!(p, ('「', '」') | ('『', '』') | ('“', '”') | ('"', '"')))
        {
            source.start -= open.len_utf8();
            source.end += close.len_utf8();
        } else if connector {
            if let Some(group) =
                pattern!(r#"(?i)^(?:qq|微信)\s*群(?:聊)?\s*[「『“"][^」』”"]+[」』”"]"#)
                    .find(&text[range.start..])
            {
                source.end = range.start + group.end();
            }
        }
        Self {
            range,
            source,
            connector,
        }
    }

    fn key(&self, text: &str) -> String {
        let mut name = normalize(&text[self.range.clone()]);
        if self.connector
            && self.source.start == self.range.start
            && self.source.end > self.range.end
        {
            if let Some(group) =
                pattern!(r#"[「『“"]([^」』”"]+)[」』”"]"#).captures(&text[self.source.clone()])
            {
                name.push('\n');
                name.push_str(&compact(&group[1]));
            }
        }
        name
    }
}

fn connector(label: &str) -> bool {
    matches!(
        normalize(label).as_str(),
        "qq" | "tim"
            | "微信"
            | "wechat"
            | "weixin"
            | "超星学习通"
            | "学习通"
            | "国科大在线"
            | "超星"
            | "课程平台"
            | "网页"
            | "网站"
            | "日历"
    )
}

fn whole_label(text: &str, range: &Range<usize>) -> bool {
    fn identifier(ch: Option<char>) -> bool {
        ch.is_some_and(|c| c.is_ascii_alphanumeric() || "_./!-".contains(c))
    }
    !(identifier(text[..range.start].chars().next_back())
        && identifier(text[range.start..].chars().next())
        || identifier(text[..range.end].chars().next_back())
            && identifier(text[range.end..].chars().next()))
}

fn mentions(text: &str, local_names: &[String]) -> Vec<Mention> {
    let excluded:Vec<_>=pattern!(r#"(?i)(?:qq|微信)\s*群(?:聊)?\s*([「『“"][^」』”"]+[」』”"])|[，,；;]\s*(?:关键词|(?:关键词\s*)?(?:需要|要求|须|必须)?同时包含)[^，,；;\r\n]*|【链接[0-9]+】"#)
        .captures_iter(text).filter_map(|m|m.get(1).or_else(||m.get(0))).map(|m|m.range()).collect();
    let typed = text.to_ascii_lowercase();
    let mut names = Vec::new();
    for label in local_names {
        if label.trim().is_empty()
            || label.encode_utf16().count() > 512
            || label.chars().any(char::is_control)
            || connector(label)
            || matches!(normalize(label).as_str(), "easyddl" | "轻松汇")
        {
            continue;
        }
        for (start, s) in typed.match_indices(&label.to_ascii_lowercase()) {
            let range = start..start + s.len();
            if whole_label(text, &range) && !excluded.iter().any(|r| r.contains(&start)) {
                names.push(Mention::new(text, range, false));
            }
        }
    }
    for token in pattern!(
        r"(?i)qq|tim|wechat|weixin|微信|国科大在线|超星学习通|学习通|超星|课程平台|日历|网页|网站"
    )
    .find_iter(text)
    {
        let range = token.range();
        if !whole_label(text, &range) || excluded.iter().any(|r| r.contains(&range.start)) {
            continue;
        }
        if token.as_str() == "微信"
            && (text[range.end..].starts_with("读书") || text[range.end..].starts_with("支付"))
        {
            continue;
        }
        names.push(Mention::new(text, range, true));
    }
    names.sort_by_key(|m| (m.range.start, std::cmp::Reverse(m.range.end)));
    let mut through = 0;
    names.retain(|m| {
        if m.range.start < through {
            return false;
        }
        through = m.range.end;
        true
    });
    names
}

fn route_index(value: &Value, count: usize) -> Result<usize, String> {
    value
        .as_u64()
        .and_then(|n| usize::try_from(n).ok())
        .filter(|n| (1..=count).contains(n))
        .map(|n| n - 1)
        .ok_or_else(|| INVALID.into())
}

fn route_indices(route: &Value, count: usize) -> Result<Vec<usize>, String> {
    if let Some(source) = route.get("source") {
        return Ok(vec![route_index(source, count)?]);
    }
    let rows = route["sources"].as_array().ok_or(INVALID)?;
    if !(2..=count).contains(&rows.len()) {
        return Err(INVALID.into());
    }
    rows.iter().map(|v| route_index(v, count)).collect()
}

fn between(text: &str) -> bool {
    pattern!(r"^(?:[\s，,、。；;！!？?]|也|再|和|与|以及|还有|另外|同时|并且?|又|请|帮我|我想|我希望|我需要|希望|想要|需要)*$").is_match(text)
}

fn joined(text: &str, left: &Mention, right: &Mention) -> bool {
    left.source.end <= right.source.start
        && pattern!(r"^\s*(?:和|与|及|以及|、)\s*$")
            .is_match(&text[left.source.end..right.source.start])
}

fn simple_prefix(prefix: &str) -> bool {
    pattern!(r"^(?:\s|请|帮我|我想|我希望|以后|今后|后续|持续|一直|再|也|一起|汇入|接入|留意|留心|跟进|关注|收录|收集|收一下|盯着|从|把|另外|同时)*$").is_match(prefix)
}

/// A connector in a shared list can only use a supported category. Arbitrary
/// application-specific topics cannot silently widen the other connector.
fn shared_connector(text: &str, hint: &Mention, tail: &str) -> bool {
    let (topic, qualifiers) = tail
        .split_once(['，', ',', '；', ';'])
        .unwrap_or((tail, ""));
    if !qualifiers.is_empty() && hint.source.end == hint.range.end {
        return false;
    }
    let start = pattern!(
        r"^\s*(?:(?:里面|里|上|中)?的|都(?:只收|有|要|收集|收录|汇入|收进来))?\s*(?:新的?)?\s*"
    )
    .replace(topic, "");
    let topic=pattern!(r"\s*(?:(?:(?:也(?:都)?|就|都)\s*(?:一起|帮我)?\s*(?:汇入|收进来|收下来|收起来|收下|收一下|跟进|收录|收))|我也想跟进)?[。！!\s]*$").replace(&start,"");
    let label = normalize(&text[hint.range.clone()]);
    pattern!(r"\s*(?:以及|和|与|及|、)\s*")
        .split(&topic)
        .all(|part| {
            let subject = part
                .strip_suffix("通知")
                .or_else(|| part.strip_suffix("提醒"))
                .unwrap_or(part);
            match label.as_str() {
                "日历" => matches!(subject, "会议" | "日程"),
                "国科大在线" | "超星学习通" | "学习通" | "超星" | "课程平台" => {
                    subject == "作业"
                }
                _ => matches!(
                    subject,
                    "作业" | "会议" | "日程" | "报名" | "活动报名" | "资料"
                ),
            }
        })
}

fn app_request(
    masked: &Masked,
    hint: &Mention,
    fragment: &str,
    tail: &str,
) -> Result<AppRequest, String> {
    let name = masked.text[hint.range.clone()].to_owned();
    let clause = if hint.connector {
        masked.restore(fragment)
    } else {
        fragment.to_owned()
    };
    let plain = masked
        .links
        .iter()
        .fold(tail.to_owned(), |s, (marker, _)| s.replace(marker, " "));
    let filters = if pattern!(r"需要|来自|如果|通过后|负责人|只看|仅看|都要|不同").is_match(&plain)
    {
        plain.trim().to_owned()
    } else {
        pattern!(r#"^\s*[」』”"]?\s*(?:里面的|里的|上的|中的|有新的?|发来的?|发布的|发的|收到的?|都有新|都只收|都要|的)?\s*"#)
            .replace(&plain,"").trim().to_owned()
    };
    if !hint.connector
        && (filters.is_empty() || filters.chars().all(|ch| "。！？!，；".contains(ch)))
    {
        return Err(INVALID.into());
    }
    Ok(AppRequest {
        name,
        filters,
        explicit: !hint.connector,
        clause,
    })
}

fn routes(masked: &Masked, hints: &[Mention], reply: &Value) -> Result<Vec<AppRequest>, String> {
    let routes = reply["routes"].as_array().ok_or(INVALID)?;
    if !reply.as_object().is_some_and(|m| m.len() == 1) || routes.len() > hints.len() {
        return Err(INVALID.into());
    }
    if routes.is_empty() {
        return if hints.iter().all(|h| h.connector) {
            Err(INVALID.into())
        } else {
            Ok(Vec::new())
        };
    }
    let text = &masked.text;
    let mut offset = 0;
    let mut covered = HashSet::new();
    let mut requests = Vec::new();
    for route in routes {
        if !route.as_object().is_some_and(|m| m.len() == 2) {
            return Err(INVALID.into());
        }
        let fragment = route["text"]
            .as_str()
            .filter(|s| !s.trim().is_empty())
            .ok_or(INVALID)?;
        let indices = route_indices(route, hints.len())?;
        let first = indices[0];
        let hint = &hints[first];
        let start = offset + text[offset..].find(fragment).ok_or(INVALID)?;
        let end = start + fragment.len();
        if start > hint.range.start
            || hint.range.end > end
            || !between(&text[offset..start])
            || first > 0 && joined(text, &hints[first - 1], hint)
        {
            return Err(INVALID.into());
        }
        let shared = indices.len() > 1;
        for (i, part) in hints
            .iter()
            .enumerate()
            .filter(|(_, h)| h.range.start < end && start < h.range.end)
        {
            if shared && !indices.contains(&i)
                || !shared
                    && (part.connector != hint.connector
                        || !text[part.range.clone()]
                            .eq_ignore_ascii_case(&text[hint.range.clone()]))
            {
                return Err(INVALID.into());
            }
            covered.insert(i);
        }
        if shared {
            let mut names = HashSet::new();
            if !indices
                .windows(2)
                .all(|w| w[1] == w[0] + 1 && joined(text, &hints[w[0]], &hints[w[1]]))
                || !indices.iter().all(|i| names.insert(hints[*i].key(text)))
            {
                return Err(INVALID.into());
            }
            let tail_start = hints[*indices.last().ok_or(INVALID)?].source.end;
            if start > hint.source.start
                || tail_start >= end
                || !simple_prefix(&text[start..hint.source.start])
            {
                return Err(INVALID.into());
            }
            let tail = &text[tail_start..end];
            if !pattern!(r"^\s*(?:(?:里面|里|上|中)?的|都(?:只收|有|要|收集|收录|汇入|收进来))|都\s*(?:一起|帮我)?\s*(?:汇入|收进来|收下来|收起来|收下|收一下|跟进|收录|收)[。！!\s]*$").is_match(tail.split(['，',',','；',';']).next().unwrap_or_default())
                || masked.links.iter().any(|(marker,_)|tail.contains(marker)) {return Err(INVALID.into());}
            for i in indices {
                let h = &hints[i];
                if h.connector && !shared_connector(text, h, tail) {
                    return Err(INVALID.into());
                }
                requests.push(app_request(
                    masked,
                    h,
                    &format!("{}{tail}", &text[h.source.clone()]),
                    tail,
                )?);
            }
        } else {
            let clause = if hint.connector {
                &text[hint.range.start..end]
            } else {
                fragment
            };
            let scope = if hint.connector
                || start <= hint.source.start && simple_prefix(&text[start..hint.source.start])
            {
                &text[hint.range.end..end]
            } else {
                fragment
            };
            requests.push(app_request(masked, hint, clause, scope)?);
        }
        offset = end;
    }
    if covered.len() != hints.len() || !between(&text[offset..]) {
        return Err(INVALID.into());
    }
    Ok(requests)
}

impl DesktopModel {
    /// Only use after a local intent check and a user-authorized model turn.
    /// Empty means the request must remain on its ordinary local route.
    pub fn application_intake(
        &self,
        config: &Configuration,
        instruction: &str,
        local_names: &[String],
    ) -> Result<Vec<AppRequest>, String> {
        let checked = easyddl_rules::intake_targets(instruction)?;
        let masked = Masked::new(&checked);
        let plain = normalize(&masked.text);
        if plain.is_empty() || plain.encode_utf16().count()>1000
            || !pattern!(r"汇入|接入|收集|收录|跟进|留意|留心|关注|盯着|收进|收下|收起来|收一下|都\s*收|以后.*通知|有新.*就").is_match(&plain)
            || pattern!(r"有哪些|还有哪些|还有什么|有多少|有没有|是否|之前.{0,8}收了|^事项规则|^(?:(?:请|帮我)\s*)?(?:查看|看看|列出|打开|(?:停止|暂停|取消|不再)\s*(?:自动)?(?:汇入|收录|收集|跟进|关注))").is_match(&plain) {
            return Ok(Vec::new());
        }
        if masked.text.contains("〈凭据〉") {
            return Err("规则要求中包含凭据，请移除后重试。".into());
        }
        let hints = mentions(&masked.text, local_names);
        if hints.is_empty() {
            return Ok(Vec::new());
        }
        let candidates = hints
            .iter()
            .enumerate()
            .map(|(i, h)| {
                json!({
                    "source":i+1,
                    "mention":&masked.text[h.range.clone()],
                    "start":masked.text[..h.range.start].encode_utf16().count(),
                    "kind":if h.connector {"connector"}else{"application"},
                })
            })
            .collect::<Vec<_>>();
        let data = json!({"instruction":masked.text,"candidates":candidates});
        let reply = self.ask(config, guidance::APPLICATIONS, &data.to_string(), 1400)?;
        routes(&masked, &hints, &reply)
    }

    pub fn app_notice_scope(
        &self,
        config: &Configuration,
        text: &str,
        existing: Option<&Scope>,
        memory: &InstructionMemory,
    ) -> Result<Scope, String> {
        let baseline = Scope::new(&["OTHER"]);
        let scope = scope_with(
            &config.model,
            text,
            existing.unwrap_or(&baseline),
            memory,
            |request| self.complete(config, request),
        )?;
        if scope.kinds.contains("OTHER")
            && scope.keywords.is_empty()
            && scope.topic_keywords.is_empty()
            && !pattern!(r"全部通知|所有通知|不限关键词").is_match(&normalize(text))
        {
            return Err("请给出要收录的主题或关键词。".into());
        }
        Ok(scope)
    }
}
