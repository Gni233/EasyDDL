//! Local compiler for compound source, item and reminder instructions.
//! A failed clause discards the entire draft. No command is applied here.
use crate::grammar::{
    adding, apply_filter, clauses, command, filter_clause, literal_kinds, plain, quoted,
    restrictive, source_words, split_sources, stopping,
};
use crate::processing::{default_reminder, process, ItemContext};
use crate::web::{addresses, requested_for};
use crate::{
    compact, implicit_inbox_defaults, normalize, preview_with_sources, set, unique_push, unquote,
    ChatAddition, InstructionMemory, InstructionPlan, ItemRules, PlanSources, Rule, Scope, Target,
    KINDS, STANDARD_SOURCES,
};
use easyddl_domain::Inbox;
use std::collections::{BTreeMap, BTreeSet};

const GROUP_HINT: &str = "请用「」标出完整群名，例如“只汇入 QQ 群「C 语言」的作业”。";
const HELP: &str = "请写明来源、事项类别或具体规则，例如“只收微信的报名通知，截止前一天提醒”。";

/// Resolve unambiguous unquoted group names before either local or assisted
/// planning. A missing or ambiguous name must never become a platform-wide
/// intake rule. Links and quoted literals are not sources.
pub fn intake_targets(raw: &str) -> Result<String, String> {
    if !command(&normalize(raw)) {
        return Ok(raw.to_owned());
    }
    let token = pattern!(
        r#"(?i)https?://[^\s<>「」『』“”"，。；、！？]+|「[^」\r\n]*」|『[^』\r\n]*』|“[^”\r\n]*”|‘[^’\r\n]*’|"[^"\r\n]*"|'[^'\r\n]*'|(?P<group>(?:qq|微信)\s*群(?:聊)?)"#
    );
    let end = pattern!(
        r"(?i)[，,、。；;！？!?\r\n]|(?:和|与|及|以及|还有|同时)\s*(?:指定\s*)?(?:qq|微信|国科大在线|学习通|超星|网页|网站|日历)"
    );
    let linked = pattern!(
        r"^([\p{L}\p{N} +#_.()（）-]{2,60}?)\s*的\s*(?:课程作业|作业|课后练习|习题|实验报告|活动报名|报名|资料|会议|例会|日程|公告|排班|工单|审批|通知|消息)"
    );
    let homework = pattern!(r"^([\p{L}\p{N} +#_.()（）-]{2,60}?)\s*作业(?:通知)?$");
    let mut converted = String::new();
    let mut copied = 0;
    for found in token.captures_iter(raw) {
        let Some(platform) = found.name("group") else {
            continue;
        };
        let prefix = &raw[..platform.start()];
        if platform.start() < copied
            || prefix.ends_with(|c: char| c.is_ascii_alphanumeric() || "_./-".contains(c))
            || pattern!(r"(?:所有|全部|每个|各个|任意|不限)\s*$").is_match(prefix)
        {
            continue;
        }
        // 群聊天 means group chat in general, not a group named 天.
        let token_end =
            if platform.as_str().ends_with("群聊") && raw[platform.end()..].starts_with('天') {
                platform.end() - '聊'.len_utf8()
            } else {
                platform.end()
            };
        let tail = raw[token_end..]
            .trim_start_matches(|c: char| c.is_whitespace() && !matches!(c, '\r' | '\n'));
        let start = raw.len() - tail.len();
        if tail.starts_with(['「', '『', '“', '‘', '"', '\'']) {
            let Some(literal) = quoted().find(tail).filter(|m| m.start() == 0) else {
                return Err(GROUP_HINT.into());
            };
            crate::chat::names(&[unquote(literal.as_str()).trim().to_owned()])?;
            continue;
        }
        let selector = pattern!(r"(?:指定|具体|特定|这个|那个|某个|该)\s*$").find(prefix);
        let clause = tail[..end.find(tail).map_or(tail.len(), |m| m.start())].trim();
        let name_with_topic = linked.captures(clause).and_then(|c| c.get(1));
        let mut name = name_with_topic
            .or_else(|| {
                if selector.is_some() && start > token_end {
                    homework.captures(clause).and_then(|c| c.get(1))
                } else {
                    None
                }
            })
            .map_or("", |m| m.as_str().trim());
        if pattern!(r"^(?:里|中|内|里面|聊天)?(?:最近|刚刚|今天|昨天|刚|新|最新)?(?:发(?:布|来)?|新|最新|所有|全部)?$").is_match(&compact(name)) {name="";}
        if selector.is_none() && name.is_empty() &&
           (clause.is_empty() || pattern!(r"^(?:的|里|中|内|聊天|最近|刚刚|今天|昨天|历史|全体|全部|所有|不限|同时包含|关键词|只收|不收|排除)|^(?:(?:新发布|发布|发(?:布|来)?|新的?)\s*的?\s*)?(?:课程作业|作业|课后练习|习题|实验报告|活动报名|报名|资料|会议|例会|日程|公告|排班|工单|审批|通知|消息)(?:通知|提醒|消息)?(?:$|\s|等|(?:和|与|及)\s*(?:课程作业|作业|课后练习|习题|实验报告|活动报名|报名|资料|会议|例会|日程|公告|排班|工单|审批|通知|消息))").is_match(clause)) {
            continue;
        }
        if crate::width(&compact(name)) < 2
            || pattern!(r"以及|还有|或者|另一个|同时|都收|只收|\p{L}\s*[和与及或]\s*\p{L}")
                .is_match(name)
            || name_with_topic.is_none() && pattern!(r"作业|已提交|新发布|的").is_match(name)
        {
            return Err(GROUP_HINT.into());
        }
        if let Some(selector) = selector {
            converted.push_str(&raw[copied..selector.start()]);
            copied = platform.start();
        }
        converted.push_str(&raw[copied..start]);
        converted.push('「');
        converted.push_str(name);
        converted.push('」');
        if name_with_topic.is_none() {
            converted.push('的');
        }
        copied = start + name.len();
    }
    converted.push_str(&raw[copied..]);
    Ok(converted)
}

#[derive(Default, Debug)]
struct Request {
    sources: BTreeSet<String>,
    kinds: BTreeSet<String>,
    providers: BTreeSet<String>,
    groups: BTreeMap<String, Vec<String>>,
    web: Vec<Target>,
    filters: Vec<String>,
    extra: bool,
    group_addition: bool,
    adjust: bool,
    only: bool,
    current: bool,
    all_groups: bool,
    stop: bool,
    course_only: bool,
}

fn group_names(raw: &str) -> Result<BTreeMap<String, Vec<String>>, String> {
    let mut matched = BTreeMap::<String, Vec<String>>::new();
    let mut cursor = 0;
    let mut last = None;
    for quoted in quoted().find_iter(raw) {
        let prefix = compact(&raw[cursor..quoted.start()]);
        let suffix = compact(&raw[quoted.end()..]);
        let name = unquote(quoted.as_str()).trim();
        let source = if pattern!(r"(?:qq|tim)群(?:聊)?$").is_match(&prefix)
            || prefix.ends_with("qq") && suffix.starts_with('群')
        {
            Some("QQ")
        } else if pattern!(r"(?:微信|wechat)群(?:聊)?$").is_match(&prefix)
            || prefix.ends_with("微信") && suffix.starts_with('群')
        {
            Some("WECHAT")
        } else if matches!(prefix.as_str(), "、" | "和" | "与" | "及" | "以及" | "") {
            last
        } else {
            None
        };
        if let Some(source) = source {
            matched
                .entry(source.to_owned())
                .or_default()
                .push(name.to_string());
        }
        last = source;
        cursor = quoted.end();
    }
    for groups in matched.values_mut() {
        *groups = crate::chat::names(groups)?;
    }
    if !matched.is_empty() {
        return Ok(matched);
    }
    let bare = pattern!(r"(?i)(指定|具体|特定|这个|那个|某个|该)?\s*(qq|微信)\s*群(?:聊)?\s*(.*)$");
    let Some(c) = bare.captures(raw) else {
        return Ok(matched);
    };
    let source = if normalize(&c[2]) == "qq" {
        "QQ"
    } else {
        "WECHAT"
    };
    let tail = c[3].trim();
    let specific = c.get(1).is_some();
    if !specific && (tail.is_empty() || pattern!(r"^(?:的|里|中|内|天的|聊天|最近|刚刚|今天|昨天|历史|全体|全部|所有|不限|发布|新发布|发来|刚发|最新|课程作业|作业|课后练习|习题|实验报告|活动报名|报名|资料|会议|例会|日程|公告|排班|通知|消息|同时|关键词|只收|不收|排除)").is_match(tail)) {
        return Ok(matched);
    }
    let linked = tail
        .split_once('的')
        .filter(|(_, rest)| !literal_kinds(rest).is_empty() || rest.starts_with("通知"));
    let bare = linked.map(|(name, _)| name.trim()).or_else(|| {
        if specific {
            tail.strip_suffix("作业通知")
                .or_else(|| tail.strip_suffix("作业"))
                .map(str::trim)
        } else {
            None
        }
    });
    let Some(name) = bare else {
        return Err(GROUP_HINT.into());
    };
    if pattern!(r"以及|还有|或者|另一个|同时|都收|只收|[和与及或]").is_match(name)
    {
        return Err(GROUP_HINT.into());
    }
    matched.insert(source.into(), crate::chat::names(&[name.to_owned()])?);
    Ok(matched)
}

fn split_filter(raw: &str) -> (&str, Option<&str>) {
    let markers = pattern!(
        r"不限关键词|不限制关键词|清除关键词|清空关键词|取消关键词限制|同时包含|关键词|排除|屏蔽|主题词|专题|包含"
    );
    for m in markers.find_iter(raw) {
        if quoted()
            .find_iter(raw)
            .any(|q| q.start() <= m.start() && q.end() > m.start())
            || crate::links()
                .find_iter(raw)
                .any(|q| q.start() <= m.start() && q.end() > m.start())
        {
            continue;
        }
        if m.start() > 0 {
            return (raw[..m.start()].trim(), Some(raw[m.start()..].trim()));
        }
    }
    (raw, None)
}

fn request(raw: &str, rule: &Rule, append_next: bool, has_base: bool) -> Result<Request, String> {
    let (head, filter) = split_filter(raw);
    let text = plain(head);
    let tight = compact(&text);
    let mut sources = source_words(&text);
    let mut kinds = literal_kinds(&text);
    let stop = stopping(&text);
    let targets = if stop {
        vec![]
    } else {
        requested_for(head, rule)?
    };
    if !targets.is_empty() {
        sources.insert("IMPORT".into());
    }
    if pattern!(r"(?:全部|所有)来源").is_match(&tight) {
        sources = set(STANDARD_SOURCES);
    }
    let groups = group_names(head)?;
    for s in groups.keys() {
        sources.insert(s.clone());
    }
    let current = sources.contains("QQ")
        && !groups.contains_key("QQ")
        && pattern!(r"(?:本|这|当前)学期").is_match(&tight)
        && (kinds.contains("HOMEWORK") || pattern!(r"课程群|上课群|教学群").is_match(&tight));
    if current && kinds.is_empty() {
        kinds.insert("HOMEWORK".into());
    }
    let all_groups = pattern!(r"(?:所有|全部|不限)(?:qq|微信)?群").is_match(&tight);
    let only = restrictive(&text);
    let mut providers = BTreeSet::new();
    if sources.contains("CHAOXING") {
        if tight.contains("国科大在线") || tight.contains("ucas") {
            providers.insert("UCAS".into());
        }
        if tight.contains("学习通") || tight.contains("超星") {
            providers.insert("CHAOXING".into());
        }
    }
    let course_only=pattern!(r"^(?:请|帮我|同时|也|再)*(?:汇入|收录|接入|纳入|加上|加入)(?:学习通|超星|国科大在线|ucas|课程平台|课程)的?作业$").is_match(&tight);
    if course_only {
        sources.insert("CHAOXING".into());
    }
    let adjust = !command(&text)
        && !stop
        && (only || filter.is_some() || pattern!(r"也收|再收|同时收").is_match(&text));
    let extra = adding(&text);
    let group_addition = !groups.is_empty()
        && (extra || append_next && !command(&text) || has_base && !command(&text) && !adjust);
    if sources.is_empty() && kinds.is_empty() {
        return Err(HELP.into());
    }
    if !groups.is_empty() && groups.keys().any(|s| !sources.contains(s)) {
        return Err(GROUP_HINT.into());
    }
    if !command(&text) && !stop && !adjust && !has_base && !append_next && targets.is_empty() && !course_only &&
        !pattern!(r"^(?:所有来源|全部来源|全部类型|全部信息|所有信息|(?:qq|微信|学习通|国科大在线|网页|网站)(?:的|里|群|作业|报名|日程|资料))").is_match(&tight) {
        return Err(HELP.into());
    }
    if text.contains("http://")
        || !addresses(head)?.is_empty() && targets.is_empty() && sources.contains("IMPORT")
    {
        return Err("请为网页源填写明确的 HTTPS 地址。".into());
    }
    if kinds.is_empty() && !targets.is_empty() && targets.iter().all(|t| t.release) {
        kinds.insert("REFERENCE".into());
    }
    Ok(Request {
        sources,
        kinds,
        providers,
        groups,
        web: targets,
        filters: filter.into_iter().map(str::to_string).collect(),
        extra,
        group_addition,
        adjust,
        only,
        current,
        all_groups,
        stop,
        course_only,
    })
}

fn prior_context(memory: &InstructionMemory, items: &ItemRules) -> ItemContext {
    if let Some(last) = items.rules.last().filter(|r| r.application.is_none()) {
        return ItemContext {
            sources: if last.source.is_empty() {
                BTreeSet::new()
            } else {
                set(&[&last.source])
            },
            kinds: if last.kind.is_empty() {
                BTreeSet::new()
            } else {
                set(&[&last.kind])
            },
            contains: last.contains.clone(),
        };
    }
    if let Some(last) = memory.turns.last() {
        let text = plain(&last.requirement);
        return ItemContext {
            sources: source_words(&text),
            kinds: literal_kinds(&text),
            contains: String::new(),
        };
    }
    ItemContext::default()
}

fn remove_request(rule: &mut Rule, req: &Request) -> Result<(), String> {
    if req.sources.is_empty() {
        return Err("请写明要停止汇入的来源。".into());
    }
    for source in &req.sources {
        if let Some(groups) = req.groups.get(source) {
            for group in groups {
                let key = compact(group);
                let matches: Vec<_> = rule
                    .chat_additions
                    .iter()
                    .enumerate()
                    .filter(|(_, a)| {
                        a.source == *source
                            && !a.exclusive
                            && a.groups.iter().any(|g| compact(g) == key)
                            && (req.kinds.is_empty() || !a.scope.kinds.is_disjoint(&req.kinds))
                    })
                    .map(|(i, _)| i)
                    .collect();
                if matches.len() > 1 {
                    return Err("无法确定要停止的范围。请写明群聊与具体事项类别。".into());
                }
                if let Some(&index) = matches.first() {
                    let entry = &mut rule.chat_additions[index];
                    entry.groups.retain(|g| compact(g) != key);
                    if entry.groups.is_empty() {
                        rule.chat_additions.remove(index);
                    }
                } else if let Some(known) = rule
                    .chat_groups
                    .get_mut(source)
                    .filter(|groups| groups.iter().any(|g| compact(g) == key))
                {
                    if !req.kinds.is_empty()
                        && rule.scopes.get(source).map_or(&rule.kinds, |s| &s.kinds) != &req.kinds
                    {
                        return Err("请先选择要停止的完整群聊范围。".into());
                    }
                    known.retain(|g| compact(g) != key);
                    if known.is_empty() {
                        rule.chat_groups.remove(source);
                        rule.sources.remove(source);
                        rule.scopes.remove(source);
                    }
                } else {
                    return Err("这个群没有可停止的追加范围。可以在设置查看已有规则。".into());
                }
            }
        } else {
            if source == "CHAOXING"
                && !req.providers.is_empty()
                && rule.course_providers.len() > req.providers.len()
            {
                rule.course_providers.retain(|p| !req.providers.contains(p));
                continue;
            }
            if !req.kinds.is_empty() {
                let mut scope = rule.local_scope(source);
                scope.kinds.retain(|kind| !req.kinds.contains(kind));
                scope.normalize();
                if !scope.kinds.is_empty() {
                    rule.scopes.insert(source.clone(), scope);
                    continue;
                }
            }
            rule.sources.remove(source);
            rule.scopes.remove(source);
            rule.chat_groups.remove(source);
            rule.chat_additions.retain(|a| a.source != *source);
            if source == "QQ" {
                rule.current_qq_courses = false;
            }
        }
    }
    Ok(())
}

fn scope_for(
    rule: &Rule,
    req: &Request,
    source: &str,
    kinds: &BTreeSet<String>,
) -> Result<Scope, String> {
    let mut scope = if req.group_addition {
        Scope::default()
    } else {
        rule.local_scope(source)
    };
    if !req.kinds.is_empty() {
        scope.kinds = req.kinds.clone();
    } else if !kinds.is_empty() {
        scope.kinds = kinds.clone();
    }
    if scope.kinds.is_empty() {
        scope.kinds = set(KINDS);
    }
    if req.group_addition && req.kinds.is_empty() && req.filters.is_empty() {
        return Err("请写明要追加的群聊和事项类别。".into());
    }
    if !req.web.is_empty()
        && source == "IMPORT"
        && req
            .web
            .iter()
            .any(|t| !t.label.is_empty() && !t.remembered())
    {
        scope.keywords.clear();
        scope.require_all_keywords = false;
    }
    scope.normalize();
    for filter in &req.filters {
        apply_filter(&mut scope, filter)?;
    }
    scope.validate()?;
    Ok(scope)
}

fn adjust_existing(rule: &mut Rule, req: &Request) -> Result<(), String> {
    for source in &req.sources {
        if let Some(groups) = req.groups.get(source) {
            for group in groups {
                let routes = rule.chat_routes_for_group(source, group);
                if routes.is_empty() {
                    return Err("这个群当前没有可核对的汇入范围。".into());
                }
                let mut replacements = Vec::new();
                for route in routes {
                    let mut scope = route.filter_scope();
                    scope
                        .excluded_keywords
                        .retain(|w| !rule.excluded_keywords.contains(w));
                    if !req.kinds.is_empty() {
                        if req.only {
                            scope.kinds = req.kinds.clone();
                        } else {
                            scope.kinds.extend(req.kinds.clone());
                        }
                    }
                    for filter in &req.filters {
                        apply_filter(&mut scope, filter)?;
                    }
                    scope.normalize();
                    let current = route.current_qq_courses && scope.kinds.contains("HOMEWORK");
                    unique_push(&mut replacements, (scope, current));
                }
                rule.replace_group(source, group, replacements)?;
            }
        } else if source == "IMPORT" && !req.web.is_empty() {
            for target in &req.web {
                if !rule.configured_feeds.contains(&target.address) {
                    return Err("请先接入这个网页源，再调整它的范围。".into());
                }
                let mut scope = rule
                    .web_scopes
                    .get(&target.address)
                    .cloned()
                    .unwrap_or_else(|| rule.local_scope("IMPORT"));
                if !req.kinds.is_empty() {
                    scope.kinds = req.kinds.clone();
                }
                scope.normalize();
                for filter in &req.filters {
                    apply_filter(&mut scope, filter)?;
                }
                rule.web_scopes.insert(target.address.clone(), scope);
            }
        } else {
            if !rule.sources.contains(source) {
                return Err("请先接入这个来源，再调整它的范围。".into());
            }
            let mut selected = rule.local_scope(source);
            if !req.kinds.is_empty() {
                if req.only {
                    selected.kinds = req.kinds.clone();
                } else {
                    selected.kinds.extend(req.kinds.iter().cloned());
                }
            }
            selected.normalize();
            for filter in &req.filters {
                apply_filter(&mut selected, filter)?;
            }
            if !selected.kinds.is_subset(&rule.kinds) {
                for other in rule.sources.clone() {
                    if other != *source && !rule.scopes.contains_key(&other) {
                        rule.scopes.insert(other.clone(), rule.local_scope(&other));
                    }
                }
                rule.kinds.extend(selected.kinds.iter().cloned());
            }
            rule.scopes.insert(source.clone(), selected);
        }
    }
    Ok(())
}

fn configure(
    rule: &mut Rule,
    requests: &[Request],
    sources: &mut PlanSources,
    implicit: bool,
) -> Result<(), String> {
    let prior = rule.clone();
    let base: Vec<_> = requests
        .iter()
        .filter(|r| !r.group_addition && !r.stop && !r.adjust)
        .collect();
    let additions: Vec<_> = requests
        .iter()
        .filter(|r| r.group_addition && !r.stop && !r.adjust)
        .collect();
    let strict = base.iter().any(|r| r.only);
    let preserve = !strict
        && !implicit
        && (!additions.is_empty() || base.iter().any(|r| r.extra || r.course_only));
    let mentioned: BTreeSet<_> = base
        .iter()
        .flat_map(|r| r.sources.iter().cloned())
        .collect();
    let kinds: BTreeSet<_> = base.iter().flat_map(|r| r.kinds.iter().cloned()).collect();
    if implicit && !additions.is_empty() && base.is_empty() {
        rule.sources.clear();
        rule.scopes.clear();
        rule.chat_groups.clear();
    }
    if !base.is_empty() {
        let mut selected = if preserve || mentioned.is_empty() {
            prior.sources.clone()
        } else {
            BTreeSet::new()
        };
        selected.extend(mentioned.clone());
        if selected.is_empty() {
            return Err("请写明要汇入的来源。".into());
        }
        let mut by_source = BTreeMap::<String, Scope>::new();
        let mut groups = prior.chat_groups.clone();
        groups.retain(|source, _| selected.contains(source));
        let mut providers = BTreeSet::new();
        for req in &base {
            providers.extend(req.providers.iter().cloned());
            for source in if req.sources.is_empty() {
                &selected
            } else {
                &req.sources
            } {
                let mut scope = scope_for(&prior, req, source, &kinds)?;
                if req.course_only && preserve && prior.sources.contains(source) {
                    scope.kinds.extend(prior.local_scope(source).kinds);
                }
                if let Some(previous) = by_source.get_mut(source) {
                    if previous.keywords != scope.keywords
                        || previous.require_all_keywords != scope.require_all_keywords
                        || previous.excluded_keywords != scope.excluded_keywords
                        || previous.topic_keywords != scope.topic_keywords
                    {
                        return Err(
                            "同一来源的多个范围需要分别设置，请写明群聊名称或网页地址。".into()
                        );
                    }
                    previous.kinds.extend(scope.kinds.iter().cloned());
                } else {
                    by_source.insert(source.clone(), scope.clone());
                }
                if let Some(names) = req.groups.get(source) {
                    groups.insert(source.clone(), names.clone());
                    if source == "QQ" {
                        rule.current_qq_courses = false;
                    }
                } else if req.all_groups || req.current && source == "QQ" {
                    groups.remove(source);
                    if source == "QQ" {
                        rule.current_qq_courses = req.current;
                    }
                }
                if source == "IMPORT" && !req.web.is_empty() {
                    let old = prior.local_scope("IMPORT");
                    if prior.sources.contains("IMPORT") && !old.kinds.is_empty() {
                        for address in &sources.feeds {
                            rule.web_scopes
                                .entry(address.clone())
                                .or_insert_with(|| old.clone());
                        }
                    }
                    for target in &req.web {
                        let mut local = scope.clone();
                        if req.kinds.is_empty() && !target.release && !target.label.is_empty() {
                            local.kinds = set(KINDS);
                        }
                        if target.release && req.kinds.is_empty() {
                            local.kinds = set(&["REFERENCE"]);
                        }
                        if let Some(saved) = prior.web_scopes.get(&target.address) {
                            if req.filters.is_empty() {
                                local.keywords.clone_from(&saved.keywords);
                                local.excluded_keywords.clone_from(&saved.excluded_keywords);
                                local.require_all_keywords = saved.require_all_keywords;
                            }
                        }
                        local.normalize();
                        sources.add(&target.address)?;
                        rule.web_scopes.insert(target.address.clone(), local);
                    }
                }
            }
        }
        for source in &selected {
            by_source
                .entry(source.clone())
                .or_insert_with(|| prior.local_scope(source));
        }
        let all: BTreeSet<_> = by_source
            .values()
            .flat_map(|s| s.kinds.iter().cloned())
            .collect();
        if all.is_empty() {
            return Err("请写明要收录的事项类别。".into());
        }
        rule.kinds = all;
        rule.sources = selected;
        rule.chat_groups = groups;
        rule.scopes.clear();
        if let Some(common) = by_source
            .values()
            .next()
            .filter(|s| by_source.values().all(|other| other == *s))
        {
            rule.keywords.clone_from(&common.keywords);
            rule.topic_keywords.clone_from(&common.topic_keywords);
            rule.require_all_keywords = common.require_all_keywords;
        }
        if !rule.kinds.contains("OTHER") {
            rule.topic_keywords.clear();
        }
        for (source, scope) in by_source {
            if scope.kinds != rule.kinds
                || scope.keywords != rule.keywords
                || scope.require_all_keywords != rule.require_all_keywords
                || !scope.excluded_keywords.is_empty()
                || scope.topic_keywords != rule.topic_keywords
            {
                rule.scopes.insert(source, scope);
            }
        }
        if strict {
            rule.chat_additions
                .retain(|a| !mentioned.contains(&a.source) && rule.sources.contains(&a.source));
        }
        if !providers.is_empty() {
            if !strict && !implicit {
                providers.extend(prior.course_providers.iter().cloned());
            }
            rule.course_providers = providers;
        }
        rule.current_qq_courses &=
            rule.sources.contains("QQ") && rule.for_source("QQ").kinds.contains("HOMEWORK");
    }
    for request in additions {
        for (source, groups) in &request.groups {
            let scope = scope_for(&prior, request, source, &BTreeSet::new())?;
            rule.append_chat(ChatAddition {
                source: source.clone(),
                groups: groups.clone(),
                scope,
                exclusive: false,
                requires_course_match: false,
            })?;
        }
    }
    for req in requests.iter().filter(|r| r.adjust && !r.stop) {
        adjust_existing(rule, req)?;
    }
    for req in requests.iter().filter(|r| r.stop) {
        remove_request(rule, req)?;
    }
    Ok(())
}

fn default_filter(rule: &mut Rule, clause: &str) -> Result<(), String> {
    let mut scope = rule.filter_scope();
    if scope.kinds.is_empty() {
        scope.kinds = set(KINDS);
    }
    apply_filter(&mut scope, clause)?;
    if scope.keywords != rule.keywords || scope.require_all_keywords != rule.require_all_keywords {
        for selected in rule.scopes.values_mut() {
            selected.keywords.clone_from(&scope.keywords);
            selected.require_all_keywords = scope.require_all_keywords;
        }
    }
    rule.keywords = scope.keywords;
    rule.excluded_keywords = scope.excluded_keywords;
    rule.topic_keywords = scope.topic_keywords;
    rule.require_all_keywords = scope.require_all_keywords;
    rule.kinds = scope.kinds;
    Ok(())
}

fn recover_continuations(parts: Vec<String>) -> Vec<String> {
    let mut out = Vec::<String>::new();
    for clause in parts {
        if let Some(previous) = out.last_mut() {
            let text = plain(&clause);
            let deadline=clause.contains("截止") && quoted().is_match(&clause) &&
                pattern!(r#"^(?:并|再|请|把|将|从|在|按|根据)?\s*(?:原文(?:中|里)?\s*)?(?:[「『“‘"]|(?:设置|修改|使用)?截止提示语)"#).is_match(&clause);
            if !command(&plain(previous))
                && (deadline
                    || previous.contains("原文")
                        && pattern!(
                            r"^(?:且|不含|排除|并且|排|放|提前|恢复|标题|取消|别|不用|不再)"
                        )
                        .is_match(&text))
            {
                previous.push_str(&clause);
                continue;
            }
        }
        out.push(clause);
    }
    out
}

/// Parse a supported request and generate a read-only, stale-checked preview.
pub fn preview(inbox: &Inbox, instruction: &str) -> Result<InstructionPlan, String> {
    let original = crate::plan::validate_instruction(instruction)?;
    let command_text =
        pattern!(r"^\s*(?:汇入\s*[·/–—-]\s*)?事项规则\s*[:：]\s*").replace(original, "");
    let text = crate::plan::validate_instruction(&command_text)?;
    let memory = InstructionMemory::try_from_inbox(inbox)?;
    if let Some((next, detail)) = memory.propose(text)? {
        return crate::plan::preview_memory(inbox, original, next, detail);
    }
    let cleaned = plain(text);
    if pattern!(r"(?:自动|代我|帮我|替我|直接|顺便|然后)\s*(?:提交|发送|删除|转发|付款|支付|报名|下载|上传)|(?:执行|运行)(?:脚本|命令)|[；;]\s*(?:提交|发送|删除|转发)").is_match(&cleaned) {
        return Err("规则只能调整汇入、显示、排序和提醒，不能代为提交、发送或删除。".into());
    }
    if pattern!(r"^(?:请|帮我)?(?:查看|查询|查查|看看|列出|有哪些|还有哪些|打开|统计|为什么|多少)|(?:有哪些|有多少|还有哪些|怎么办)[？?。]?$").is_match(&cleaned) {
        return Err("这条要求属于查询，请通过事项查询查看。".into());
    }
    let mut rule = Rule::try_from_inbox(inbox)?;
    let mut items = ItemRules::try_from_inbox(inbox)?;
    let mut sources = PlanSources::from_inbox(inbox)?;
    if crate::address::followup(text, &mut rule, &mut sources)? {
        return preview_with_sources(inbox, original, rule, items, memory, sources);
    }
    let parts = recover_continuations(clauses(&intake_targets(text)?)?);
    let (parts, mut understood) = crate::address::special_sources(parts, &mut rule, &mut sources)?;
    let mut requests = Vec::<Request>::new();
    let mut context = prior_context(&memory, &items);
    let mut append_next = false;
    let mut modified_app = false;
    let mut modified_other = false;
    let mut active: Option<usize> = None;
    for raw in parts {
        let text = plain(&raw);
        if stopping(&text)
            && source_words(&text).is_empty()
            && pattern!(r"任何|所有|全部|一切|自动汇入").is_match(&text)
        {
            return Err("请分别写明要停止的来源，例如「停止汇入微信」。".into());
        }
        if filter_clause(&text) && !(stopping(&text) && !source_words(&text).is_empty()) {
            if let Some(i) = active {
                requests[i].filters.push(raw);
            } else {
                default_filter(&mut rule, &raw)?;
            }
            understood = true;
            continue;
        }
        if pattern!(r"^(?:(?:请|以后|同时|并且|并|默认)\s*)*(?:(?:不|关闭|不用|不要|允许|开启|打开|发送)?(?:发送)?(?:改期|延期|日期变动|截止时间变更)(?:时|后)?(?:也|不|要|都|立即|发送)*(?:通知|提醒)(?:我)?|(?:关闭|开启)改期通知)$").is_match(&compact(&text)) {
            rule.notify_changes = !(text.contains('不') || text.contains("关闭"));
            understood = true;
            active = None;
            continue;
        }
        if let Some(hours) = default_reminder(&raw)? {
            rule.reminder_hours = hours;
            understood = true;
            active = None;
            continue;
        }
        let old = items.clone();
        if process(inbox, &rule, &mut items, &raw, &mut context)? {
            let app = items
                .rules
                .iter()
                .any(|r| r.application.is_some() && !old.rules.contains(r))
                || old
                    .rules
                    .iter()
                    .any(|r| r.application.is_some() && !items.rules.contains(r));
            modified_app |= app;
            modified_other |= !app;
            understood = true;
            active = None;
            continue;
        }
        if pattern!(r"提醒|标题|排序|优先|置顶|放前|放后|排前|排后|截止提示语|自动提交|自动发送")
            .is_match(&text)
        {
            return Err("没有完整识别事项规则，请分别写明范围、标题格式或提前提醒时间。".into());
        }
        for piece in split_sources(&raw) {
            let mut req = request(&piece, &rule, append_next, !requests.is_empty())?;
            if req.sources.is_empty() && !requests.is_empty() && !req.stop {
                if let Some(i) = active {
                    if req.only {
                        requests[i].kinds = req.kinds;
                    } else {
                        requests[i].kinds.extend(req.kinds);
                    }
                    continue;
                }
            }
            if req.sources.is_empty() && !req.stop {
                req.sources = rule.sources.clone();
            }
            append_next = req.group_addition;
            context.sources = req.sources.clone();
            context.kinds = req.kinds.clone();
            context.contains.clear();
            active = Some(requests.len());
            requests.push(req);
            understood = true;
        }
    }
    if modified_app && (modified_other || !requests.is_empty()) {
        return Err("请把应用事项规则与其他要求分开，逐条写明应用名称。".into());
    }
    if !understood {
        return Err(HELP.into());
    }
    configure(
        &mut rule,
        &requests,
        &mut sources,
        implicit_inbox_defaults(inbox),
    )?;
    preview_with_sources(inbox, original, rule, items, memory, sources)
}

impl Rule {
    pub fn interpret(&self, instruction: &str) -> Result<Self, String> {
        let mut inbox = Inbox::default();
        self.write(&mut inbox)?;
        inbox.set("feeds", self.configured_feeds.len());
        for (i, url) in self.configured_feeds.iter().enumerate() {
            inbox.set(&format!("feed.{i}"), url);
        }
        let mut parsed = preview(&inbox, instruction)?.intake;
        parsed.applications.clone_from(&self.applications);
        Ok(parsed)
    }
}
