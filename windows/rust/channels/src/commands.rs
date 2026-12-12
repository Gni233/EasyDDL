//! Strict, local Chinese application-scope parsing. A request alone is never
//! a binding. Resolve it against the catalog and show the entire preview first.
use crate::{apps::built_in, common::*};
use easyddl_rules::Scope;
use std::collections::BTreeSet;

macro_rules! re {
    ($s:literal) => {{
        static EXPRESSION: std::sync::LazyLock<regex::Regex> =
            std::sync::LazyLock::new(|| regex::Regex::new($s).expect("literal expression"));
        &*EXPRESSION
    }};
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppRequest {
    pub name: String,
    pub filters: String,
    pub explicit: bool,
    pub clause: String,
}

impl AppRequest {
    pub fn dedicated(&self) -> bool {
        if self.explicit {
            return false;
        }
        let name = normalize(&self.name);
        (built_in(&name) && !matches!(name.as_str(), "easyddl" | "轻松汇"))
            || matches!(
                name.as_str(),
                "网页" | "网站" | "日历" | "我的日历" | "课程平台"
            )
            || connector(&self.clause)
    }
}

fn connector(phrase: &str) -> bool {
    re!(r"(?i)^(?:(?:本|这|当前)学期\s*的?\s*)?(?:(?:qq|微信)\s*(?:群|课程群)|(?:qq|tim|wechat|weixin|微信|学习通|超星学习通|超星|国科大在线|课程平台|网页|网站)\s*(?:本学期|在?里面|里|中|上)?(?:的|有|发来|发布了?)?\s*(?:新的?\s*)?(?:作业|课程群|报名|资料|日程|会议|通知)|(?:我的)?日历(?:\s+|[。！!]?$))").is_match(phrase.trim())
}

fn unquote(s: &str) -> Option<&str> {
    for (open, close) in [
        ('「', '」'),
        ('『', '』'),
        ('“', '”'),
        ('"', '"'),
        ('‘', '’'),
    ] {
        if let Some(value) = s.strip_prefix(open).and_then(|v| v.strip_suffix(close)) {
            if !value.contains(close) {
                return Some(value);
            }
        }
    }
    None
}

fn protected(s: &str) -> bool {
    s.starts_with(['「', '『', '“', '"', '‘'])
        || s.starts_with("https://")
        || s.starts_with("http://")
}

fn separators(s: &str) -> impl Iterator<Item = regex::Match<'_>> {
    re!(r#"(?:「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*"|‘[^’]*’|https?://[^\s，。；、！？,;]+)|[，,；;、。\r\n]+\s*(?:以及|还有|另外|并且|然后)?|以及|还有|并且|另外|和|与|及|并"#)
        .find_iter(s).filter(|m|!protected(m.as_str()))
}

fn lead(text: &str) -> Option<&str> {
    let words = re!(
        r"^(?:(?:请|帮我|我想|我希望|以后|今后|之后|后续|一直|持续|另外|同时|一起|再|也|只|仅|从|把)\s*)*(?:汇入|接入|收集|收录|跟进|留意|留心|关注|盯着|收进来|收进|收下|收起来|收一下|收)\s*"
    );
    words.find(text).map(|m| text[m.end()..].trim())
}

fn relation(text: &str) -> Option<(usize, usize)> {
    let found=re!(r#"(?:「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*"|‘[^’]*’|https?://[^\s，。；、！？,;]+)|里面的|里的|上的|中的|有新的?|发来的?|发布的|发的|收到的?|都有新|都只收|都要|的"#)
        .find_iter(text).find(|m|!protected(m.as_str()))?;
    Some((found.start(), found.end()))
}

fn parse_clause(text: &str) -> Option<Vec<AppRequest>> {
    let phrase = lead(text.trim()).unwrap_or(text.trim());
    if phrase.is_empty() || re!(r"^(?:只|仅|都|要|去掉|过滤|排除|不要|不收|忽略|去重|筛选|其中|包含|关键词|标题|备注|来自|带有|有|把|给|按|除了|比如|例如|但|同时包含)").is_match(phrase) {return None;}
    let single = || {
        Some(vec![AppRequest {
            name: String::new(),
            filters: String::new(),
            explicit: false,
            clause: phrase.into(),
        }])
    };
    let Some((start, end)) = relation(phrase) else {
        return if connector(phrase) { single() } else { None };
    };
    let source = phrase[..start].trim();
    let filters = phrase[end..].trim();
    if filters.is_empty() || source.is_empty() {
        return None;
    }
    let mut names = Vec::new();
    let mut position = 0;
    for boundary in separators(source) {
        if !matches!(boundary.as_str(), "和" | "与" | "及" | "以及" | "、") {
            return if connector(phrase) { single() } else { None };
        }
        names.push(source[position..boundary.start()].trim());
        position = boundary.end();
    }
    names.push(source[position..].trim());
    let shared = names.len() > 1;
    let mut requests = Vec::new();
    for raw in names {
        let explicit = raw.starts_with("应用");
        let label = raw.strip_prefix("应用").unwrap_or(raw).trim();
        let name = unquote(label).unwrap_or(label).trim();
        if !valid(name, 120)
            || !explicit
                && !connector(name)
                && unquote(label).is_none()
                && name.contains(['「', '」', '『', '』', '“', '”', '"'])
        {
            return None;
        }
        if !explicit && re!(r"^(?:排除|只收|关键词|同时包含|不要|不收|去掉|还有)").is_match(name)
        {
            return None;
        }
        let clause = if shared {
            format!("{raw}的{filters}")
        } else {
            phrase.to_owned()
        };
        requests.push(AppRequest {
            name: name.to_owned(),
            filters: filters.to_owned(),
            explicit,
            clause,
        });
    }
    Some(requests)
}

pub fn app_requests(spoken: &str) -> Vec<AppRequest> {
    let text = spoken.trim();
    if text.is_empty() || text.encode_utf16().count()>1000
        || re!(r"有哪些|还有什么|有多少|有没有|是否|之前.{0,8}收了|^(?:(?:请|帮我)\s*)?(?:查看|看看|列出|打开|停止|暂停|取消|不再)").is_match(text) {return vec![];}
    let text = if let Some(body) = lead(text) {
        body
    } else if re!(r"都\s*(?:一起|帮我)?(?:收|汇入)|也一起收进来|有新.{1,28}就收").is_match(text)
    {
        text
    } else {
        return vec![];
    };
    let mut result = Vec::new();
    let mut start = 0;
    for boundary in separators(text) {
        let here = &text[start..boundary.start()];
        let rest = &text[boundary.end()..];
        if let Some(parts) = parse_clause(here) {
            if parse_clause(rest).is_some() {
                result.extend(parts);
                start = boundary.end();
            }
        }
    }
    if let Some(last) = parse_clause(&text[start..]) {
        result.extend(last);
    } else {
        return vec![];
    }
    result
}

pub fn dedicated_instruction(requests: &[AppRequest]) -> String {
    requests
        .iter()
        .filter(|r| r.dedicated())
        .map(|r| {
            let alias = match normalize(&r.name).as_str() {
                "tim" => Some("QQ"),
                "wechat" | "weixin" => Some("微信"),
                _ => None,
            };
            let clause =
                alias.map_or_else(|| r.clause.clone(), |name| format!("{name}的{}", r.filters));
            if re!(r"(?i)^(?:qq|微信)\s*群").is_match(&clause) {
                format!("再收 {clause}")
            } else {
                format!("汇入 {clause}")
            }
        })
        .collect::<Vec<_>>()
        .join("，")
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Words {
    All,
    Any,
    Exclusion,
}

fn word_list(text: &str, mode: Words) -> Option<Vec<String>> {
    let mut values = Vec::new();
    let mut seen = BTreeSet::new();
    let mut start = 0;
    let pieces = re!(
        r#"(?:「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*"|‘[^’]*’)|以及|并且|或者|和|与|及|且|或|、"#
    )
    .find_iter(text)
    .filter(|m| !protected(m.as_str()));
    let mut append = |raw: &str| -> Option<()> {
        let raw = raw.trim();
        let word = unquote(raw).unwrap_or(raw).trim();
        if !valid(word, 24) || word.contains(['、', ',', '，']) {
            return None;
        }
        if unquote(raw).is_none() && (!re!(r"^[\p{L}\p{N}_ -]+$").is_match(word)
            || re!(r"不要|不收|停止|取消|暂停|排除|忽略|过滤|除了|所有|回复|提交|删除|转发给|提醒我|全部|汇入|跟进|关注|留意|帮我|需要|来自|或者|只收|仅收|关键词|同时").is_match(word)) {return None;}
        if seen.insert(normalize(word)) {
            values.push(word.to_owned());
        }
        (values.len() <= 8).then_some(())
    };
    for part in pieces {
        let connector = part.as_str();
        if !match mode {
            Words::All => matches!(connector, "以及" | "并且" | "且" | "和" | "与" | "、"),
            Words::Any => matches!(connector, "或者" | "或" | "、"),
            Words::Exclusion => matches!(connector, "以及" | "和" | "与" | "及" | "、"),
        } {
            return None;
        }
        append(&text[start..part.start()])?;
        start = part.end();
    }
    append(&text[start..])?;
    Some(values)
}

fn category(text: &str) -> Option<&'static str> {
    let text = text.trim();
    let subject = text
        .strip_suffix("通知")
        .or_else(|| text.strip_suffix("提醒"))
        .unwrap_or(text);
    Some(match subject {
        "作业" => "HOMEWORK",
        "会议" | "日程" => "SCHEDULE",
        "报名" | "活动报名" => "EVENT",
        "资料" => "REFERENCE",
        "其他主题" => "OTHER",
        _ => return None,
    })
}

fn categories(phrase: &str) -> Option<BTreeSet<String>> {
    re!(r"\s*(?:以及|和|与|及|、)\s*")
        .split(phrase)
        .map(|s| category(s).map(str::to_owned))
        .collect()
}

fn choose_subject(scope: &mut Scope, clause: &str) -> Option<bool> {
    let clause = re!(r"^(?:新的|新|有新的|有新|所有的|全部的)").replace(clause, "");
    let text=re!(r"\s*(?:(?:也都?|就|都)\s*(?:一起|帮我)?\s*(?:汇入|收进来|收下来|收起来|收下|收一下|跟进|收录|收)|我也想跟进)$").replace(&clause,"");
    let text = text.trim();
    let subject = text
        .strip_prefix("全部")
        .or_else(|| text.strip_prefix("所有"))
        .unwrap_or(text);
    let mut next = Scope {
        excluded_keywords: scope.excluded_keywords.clone(),
        ..Scope::default()
    };
    if matches!(text, "全部通知" | "所有通知") {
        next.kinds = KINDS.into_iter().map(str::to_owned).collect();
    } else if let Some(typed) = categories(subject) {
        next.kinds = typed;
    } else {
        let topic = subject
            .strip_suffix("通知")
            .or_else(|| subject.strip_suffix("提醒"))
            .unwrap_or(subject);
        if !re!(r"^[\p{L}\p{N}_ -]{2,24}$").is_match(topic)
            || re!(r"的|来自|只收|仅收|不要|以及|或者|转发|发给|发送|回复|删除|替我|提交|授权|登录|屏蔽|排除|提醒我|停止|暂停|取消|全部|还有|通过后|跟进|帮我|如果|需要|都要|不同|收集|汇入|收录|只看|关键词|同时|通知$").is_match(topic)
            || topic==subject && !re!(r"审批|公告|提醒|会议|例会|组会|周会|日程|排班|工单|故障").is_match(topic) {
            return None;
        }
        if re!(r"(?:会议|例会|周会|组会)$").is_match(topic) {
            next.kinds.insert("SCHEDULE".into());
            next.keywords.push(topic.to_owned());
        } else {
            next.kinds.insert("OTHER".into());
            next.topic_keywords.push(topic.to_owned());
        }
    }
    let meeting = !next.keywords.is_empty();
    *scope = next;
    Some(meeting)
}

/// Apply one source's filter changes only. Unknown or conflicting clauses
/// abort the whole draft, never broadening a source as a fallback.
pub fn local_scope(requirement: &str, before: Option<&Scope>) -> Option<Scope> {
    let text = normalize(requirement);
    let mut scope = before.cloned().unwrap_or_else(|| Scope::new(&["OTHER"]));
    let mut subject = false;
    let mut specific_meeting = false;
    let mut keywords = false;
    let mut changed = false;
    for clause in text.split([';', ',', '\n']) {
        let plain = clause.trim().trim_end_matches(['。', '!']).trim();
        if plain.is_empty() {
            continue;
        }
        let edit =
            re!(r"^(?:请\s*)?(?:把|将)?\s*(?:(?:这个群|本群|这个网页|这个来源|此来源)的?\s*)?")
                .replace(plain, "");
        let clause = edit.trim();
        if matches!(clause,"不限关键词"|"不限制关键词"|"清空关键词"|"去掉关键词"|"取消关键词限制"|"不要关键词限制") {
            if keywords || specific_meeting {return None;}
            keywords=true;
            scope.keywords.clear();
            scope.require_all_keywords=false;
        } else if let Some(c)=re!(r"^(?:关键词\s*)?(?:(?:需要|要求|须|必须)\s*)?同时包含\s*(.+)$").captures(clause) {
            if keywords {return None;}
            keywords=true;
            let words=word_list(&c[1],Words::All)?;
            if !specific_meeting {scope.keywords.clear();}
            for word in words {unique(&mut scope.keywords,word);}
            scope.require_all_keywords=true;
        } else if let Some(c)=re!(r"^(关键词(?:改为|设为|设成|加上|添加|是|为|包含|:)|(?:添加|加上|增加)\s*关键词)\s*(.+)$").captures(clause) {
            if keywords || specific_meeting {return None;}
            keywords=true;
            if !["加上","添加","增加"].iter().any(|s|c[1].contains(s)) {
                scope.keywords.clear();
                scope.require_all_keywords=false;
            }
            for word in word_list(&c[2],Words::Any)? {unique(&mut scope.keywords,word);}
        } else if let Some(c)=re!(r"^(?:去掉|移除|删除|取消)\s*排除词\s*(.+)$").captures(clause) {
            for word in word_list(&c[1],Words::Exclusion)? {scope.excluded_keywords.retain(|s|normalize(s)!=normalize(&word));}
        } else if let Some(c)=re!(r"^(?:(?:新增|添加|加上|增加)\s*排除词|排除|不收|不要)\s*(.+)$").captures(clause) {
            for word in word_list(&c[1],Words::Exclusion)? {unique(&mut scope.excluded_keywords,word);}
        } else if let Some(c)=re!(r"^(只收|仅收|也收|再收|同时收)\s*(.+)$").captures(clause) {
            let typed=categories(&c[2])?;
            if matches!(&c[1],"只收"|"仅收") {scope.kinds=typed;}
            else {scope.kinds.extend(typed);}
            if !scope.kinds.contains("OTHER") {scope.topic_keywords.clear();}
            subject=true;
        } else {
            if subject || changed {return None;}
            specific_meeting=choose_subject(&mut scope,clause)?;
            subject=true;
        }
        changed = true;
    }
    if !changed || !subject && before.is_none() && scope.keywords.is_empty() || scope.calendar {
        return None;
    }
    scope.validate().ok()?;
    Some(scope)
}

#[cfg(test)]
mod tests;
