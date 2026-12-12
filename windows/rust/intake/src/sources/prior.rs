use super::*;
use easyddl_rules::{compact, RememberedGroup, Scope};

fn prior_group(
    rule: &Rule,
    memory: &InstructionMemory,
    requested: Option<&str>,
) -> Result<RememberedGroup, String> {
    const AMBIGUOUS: &str = "上次确认了多个群聊范围，请写明来源与群名。";
    const MISSING: &str = "记忆里没有能核对的这个群聊。请写明来源与群名。";
    let available = rule.configured_groups();
    for turn in memory.turns.iter().rev() {
        if turn.chat_ids.len() > 1 {
            return Err(AMBIGUOUS.into());
        }
        let matches = if let Some(id) = turn.chat_ids.first() {
            available
                .iter()
                .filter(|group| group.identity() == *id)
                .collect::<Vec<_>>()
        } else {
            if !turn.applied.contains("汇入范围") {
                continue;
            }
            let text = compact(&turn.requirement);
            let rows = available
                .iter()
                .filter(|g| {
                    text.contains(&compact(&g.group))
                        && text.contains(&normalized(source_name(&g.source)))
                })
                .collect::<Vec<_>>();
            if rows.is_empty() {
                continue;
            }
            rows
        };
        return match matches.as_slice() {
            [] => Err(MISSING.into()),
            [group] if requested.is_none_or(|source| source == group.source) => {
                Ok((*group).clone())
            }
            [_] => Err(MISSING.into()),
            _ => Err(AMBIGUOUS.into()),
        };
    }
    Err(MISSING.into())
}

fn prior_web(inbox: &Inbox, rule: &Rule, memory: &InstructionMemory) -> Result<String, String> {
    const MISSING: &str = "记忆里没有能核对的这个网页。请写明发布方和栏目，或附上地址。";
    let active = target::feeds(inbox);
    for turn in memory.turns.iter().rev() {
        let mut ids = turn.website_ids.clone();
        if ids.is_empty() {
            if !turn.applied.contains("汇入范围") {
                continue;
            }
            if turn.requirement.contains("〈网址〉") {
                return Err(MISSING.into());
            }
            ids = rules::requested(&turn.requirement, inbox)?
                .iter()
                .filter(|s| active.contains(&s.address.as_str()))
                .map(|s| rules::website_key(&s.address))
                .collect();
        }
        if ids.is_empty() {
            continue;
        }
        if ids.len() > 1 {
            return Err("上次确认了多个网页。请写明要修改的发布方和栏目，或附上地址。".into());
        }
        let candidates = active
            .iter()
            .filter(|a| {
                rules::website_key(a) == ids[0]
                    || rule
                        .website_names
                        .get(**a)
                        .is_some_and(|v| rules::website_key(&v.discovery_address) == ids[0])
            })
            .collect::<Vec<_>>();
        if let [address] = candidates.as_slice() {
            return Ok(address.to_string());
        }
        if easyddl_feeds::pending(inbox)
            .iter()
            .any(|p| rules::website_key(&p.address) == ids[0])
        {
            return Err("刚才的网页仍在核对。接入后就可以修改它的范围。".into());
        }
        return Err(MISSING.into());
    }
    Err(MISSING.into())
}

pub(super) fn plan(inbox: &Inbox, text: &str) -> Result<Option<InstructionPlan>, String> {
    let group = rx!(concat!(
        r"(?i)(?:刚才|方才|上次|之前|前面)(?:\s*(?:说的|提到的|确认的|接入的|汇入的|追加的|设置的|的))?",
        r"\s*(?:那个|这个|那条|这一条|该)?\s*(qq|微信)?\s*(?:群聊|群)(?:的汇入范围)?"
    ));
    let web = rx!(concat!(
        r"(?:刚才|方才|上次|之前|前面)(?:\s*(?:说的|提到的|确认的|接入的|汇入的|设置的|的))?",
        r"\s*(?:那个|这个|那条|这一条|该)?\s*(?:网页源?|网站|栏目|博客)"
    ));
    if !group.is_match(text) && !web.is_match(text) {
        return Ok(None);
    }
    if group.find_iter(text).count() + web.find_iter(text).count() != 1 {
        return Err("请一次调整一个已确认的群聊或网页。".into());
    }
    let mut rule = Rule::try_from_inbox(inbox)?;
    let items = ItemRules::try_from_inbox(inbox)?;
    let memory = InstructionMemory::try_from_inbox(inbox)?;
    let clean = |value: &str| {
        let value =
            rx!(r"^(?:(?:请|帮我|把|将|让|再把|再将|的|以后|今后)\s*)*").replace(value.trim(), "");
        value
            .trim_start_matches(['，', ',', '：', ':', ' '])
            .to_string()
    };
    if let Some(reference) = group.captures(text) {
        let source = reference.get(1).map(|s| {
            if s.as_str().eq_ignore_ascii_case("qq") {
                "QQ"
            } else {
                "WECHAT"
            }
        });
        let previous = prior_group(&rule, &memory, source)?;
        let change = clean(&group.replace(text, ""));
        let scope = rules::adjust_scope(&previous.scope, &change)?;
        let by_course = previous
            .addition
            .as_ref()
            .is_some_and(|a| a.requires_course_match)
            && scope.kinds.contains("HOMEWORK");
        rule.replace_group(&previous.source, &previous.group, vec![(scope, by_course)])?;
    } else {
        let address = prior_web(inbox, &rule, &memory)?;
        let current = rule.web_scopes.get(&address).cloned().unwrap_or_else(|| {
            let defaults = rule.for_source("IMPORT");
            Scope {
                kinds: if defaults.kinds.is_empty() {
                    rule.kinds.clone()
                } else {
                    defaults.kinds
                },
                keywords: defaults.keywords,
                topic_keywords: defaults.topic_keywords,
                require_all_keywords: defaults.require_all_keywords,
                ..Scope::default()
            }
        });
        let scope = rules::adjust_scope(&current, &clean(&web.replace(text, "")))?;
        rule.web_scopes.insert(address, scope);
    }
    rules::preview_changes(inbox, text, rule, items, memory).map(Some)
}
