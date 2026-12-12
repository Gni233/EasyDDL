use crate::grammar::{apply_filter, clauses, filter_clause, literal_kinds, number, plain};
use crate::web::addresses;
use crate::{
    compact, normalize, unique_push, without_links, PendingWebAddress, PlanSources, Rule, Scope,
    KINDS,
};
use std::collections::BTreeSet;
use url::Url;

fn calendar_suffix(address: &str) -> bool {
    Url::parse(address).is_ok_and(|url| url.path().to_lowercase().ends_with(".ics"))
}

fn add_calendar(rule: &mut Rule, sources: &mut PlanSources, urls: &[String]) -> Result<(), String> {
    if urls.is_empty() {
        sources.calendar_address_pending = true;
        return Ok(());
    }
    for address in urls {
        sources.add(address)?;
        let prior = rule.web_scopes.get(address).cloned().unwrap_or_default();
        rule.web_scopes.insert(
            address.clone(),
            Scope {
                calendar: true,
                keywords: prior.keywords,
                excluded_keywords: prior.excluded_keywords,
                require_all_keywords: prior.require_all_keywords,
                ..Scope::new(&["SCHEDULE"])
            },
        );
    }
    Ok(())
}

fn address_index(entries: &[PendingWebAddress], ordinal: Option<&str>) -> Result<usize, String> {
    if entries.is_empty() {
        return Err("当前没有等待填写地址的网页。".into());
    }
    if let Some(position) = ordinal {
        return number(position)
            .and_then(|n| usize::try_from(n).ok())
            .and_then(|n| n.checked_sub(1))
            .filter(|index| *index < entries.len())
            .ok_or_else(|| "请核对网页同步状态中的序号。".into());
    }
    if entries.len() != 1 {
        return Err("有多个网页等待填写地址，请说「第几个网页」，或从网页同步状态选择。".into());
    }
    Ok(0)
}

/// Address-only follow-ups are resolved against the original list, so the
/// ordinal of a later request is never shifted by an earlier one in a batch.
pub(crate) fn followup(
    raw: &str,
    rule: &mut Rule,
    sources: &mut PlanSources,
) -> Result<bool, String> {
    let compact_text = compact(raw);
    let pending = !sources.pending_web_addresses.is_empty();
    if pattern!(r"^取消(?:待接入|待填写地址)的?日历[。!]*$").is_match(&compact_text) {
        if !sources.calendar_address_pending {
            return Err("当前没有等待填写地址的日历。".into());
        }
        sources.calendar_address_pending = false;
        return Ok(true);
    }
    if let Some(c) = pattern!(
        r"^取消(?:第([0-9一二两三四五六七八九十]+)[个条项])?(?:待填(?:写)?地址|待接入)的网页[。!]*$"
    )
    .captures(&compact_text)
    {
        let index = address_index(&sources.pending_web_addresses, c.get(1).map(|m| m.as_str()))?;
        sources.pending_web_addresses.remove(index);
        return Ok(true);
    }
    let is_bare = compact_text.starts_with("https://") && without_links(raw).trim().is_empty();
    let starts = pattern!(
        r"^(?:(?:这个|这份|我的|新|(?:刚才|上次)(?:的|那个|这个)?|第[0-9一二两三四五六七八九十]+[个条项])?)(?:(?:待填写地址的)?(?:网页源?|网站)的?(?:地址|链接)|日历的?(?:共享|订阅)?(?:地址|链接))"
    );
    if !starts.is_match(&compact_text) && !is_bare {
        return Ok(false);
    }
    if is_bare && !pending && !sources.calendar_address_pending {
        return Ok(false);
    }
    if !pending
        && !sources.calendar_address_pending
        && !compact_text.starts_with('第')
        && !compact_text.starts_with("日历")
    {
        return Ok(false);
    }

    let split=pattern!(r"(?:同时|然后|以及|还有|另外|并且|并|和)((?:第\s*[0-9０-９一二两三四五六七八九十]+\s*[个条项]\s*)?(?:网页源?|网站|日历)(?:的)?(?:共享|订阅)?(?:地址|链接))").replace_all(raw,"；$1");
    let mut pieces: Vec<String> = Vec::new();
    for clause in clauses(&split)? {
        if !pieces.is_empty() && without_links(&clause).trim().is_empty() {
            if let Some(previous) = pieces.last_mut() {
                previous.push('\n');
                previous.push_str(&clause);
            }
        } else {
            pieces.push(clause);
        }
    }
    let mut resolved = BTreeSet::new();
    let mut used = BTreeSet::new();
    let mut calendar = false;
    let mut web = false;
    let activate =
        !rule.sources.contains("IMPORT") && sources.feeds.iter().all(|url| rule.calendar_feed(url));
    for part in pieces {
        let urls = addresses(&part)?;
        if urls.is_empty() {
            return Err("请为每个待接入来源填写 HTTPS 地址。".into());
        }
        let prefix = compact(&without_links(&part));
        let hint=pattern!(r"^(?:(?:这个|新|(?:刚才|上次)(?:的|那个|这个)?|第([0-9一二两三四五六七八九十]+)[个条项])?)(?:待填写地址的)?(?:网页源?|网站)的?(?:地址|链接)(?:是|为)?:?$").captures(&prefix);
        let cal = pattern!(r"^(?:这个|这份|我的)?日历的?(?:共享|订阅)?(?:地址|链接)(?:是|为)?:?$")
            .is_match(&prefix)
            || prefix.is_empty()
                && sources.calendar_address_pending
                && urls.iter().all(|u| calendar_suffix(u));
        if !cal && hint.is_none() && !prefix.is_empty() {
            return Err("请单独填写每个网页或日历的 HTTPS 地址。".into());
        }
        for address in &urls {
            if sources.feeds.contains(address) || !used.insert(address.clone()) {
                return Err("这个地址已接入或对应多个来源，请核对每条地址。".into());
            }
        }
        if cal {
            if !sources.calendar_address_pending || calendar {
                return Err("当前没有等待填写地址的日历，或重复指定了日历地址。".into());
            }
            add_calendar(rule, sources, &urls)?;
            calendar = true;
        } else {
            if hint.is_none() && sources.calendar_address_pending {
                return Err("请说明这是网页地址还是日历地址。".into());
            }
            let index = address_index(
                &sources.pending_web_addresses,
                hint.as_ref().and_then(|c| c.get(1)).map(|m| m.as_str()),
            )?;
            if !resolved.insert(index) {
                return Err("同一个待接入网页出现了多次，请核对序号。".into());
            }
            let scope = sources.pending_web_addresses[index].scope.clone();
            for url in urls {
                sources.add(&url)?;
                rule.web_scopes.insert(url, scope.clone());
            }
            web = true;
        }
    }
    for index in resolved.into_iter().rev() {
        sources.pending_web_addresses.remove(index);
    }
    if calendar {
        sources.calendar_address_pending = false;
    }
    if web && activate {
        rule.sources.insert("IMPORT".into());
    }
    Ok(calendar || web)
}

pub(crate) fn special_sources(
    parts: Vec<String>,
    rule: &mut Rule,
    sources: &mut PlanSources,
) -> Result<(Vec<String>, bool), String> {
    let mut rest = Vec::new();
    let mut used = false;
    let mut pieces = parts.into_iter().peekable();
    while let Some(raw) = pieces.next() {
        let text = compact(&plain(&raw));
        let calendar=pattern!(r"^(?:(?:请|帮我|并且|并|也|同时|另外|然后|再|以及|我想|添加|收录|汇入|接入|同步|跟进|收|订阅)\s*)*(?:我的|个人|这个|这份|这些|以下|下列)?(?:日历(?:里|的|里的)?(?:全部)?(?:日程)?|icalendar(?:日历)?|日程)[:!。]*$").is_match(&text);
        let mut urls = addresses(&raw)?;
        if calendar
            || !urls.is_empty()
                && urls.iter().all(|s| calendar_suffix(s))
                && !text.contains("网页")
                && !text.contains("网站")
        {
            while let Some(next) = pieces.peek().filter(|v| without_links(v).trim().is_empty()) {
                for addr in addresses(next)? {
                    unique_push(&mut urls, addr);
                }
                pieces.next();
            }
            add_calendar(rule, sources, &urls)?;
            used = true;
            continue;
        }
        let normalized = normalize(&raw);
        if urls.is_empty() {
            if let Some(c)=pattern!(r"^(?:(?:请|帮我|我想|再|也|另外|然后|同时|以及|并且|并|汇入|接入|跟进|添加|追加|收录|新增|收)\s*)*(?:(?:一个|另一个)\s*(?:新(?:的)?\s*)?|新(?:的)?\s*)(?:网页|网站)\s*(?:的\s*)?(.*)$").captures(&normalized) {
                let mut scope=Scope::new(KINDS);
                let tail=c[1].trim();
                if !tail.is_empty() {
                    if filter_clause(tail) || tail.starts_with("只收") || tail.starts_with("仅收") {apply_filter(&mut scope,tail)?;}
                    else {
                        let picked=literal_kinds(tail);
                        if picked.is_empty() {return Err("请说明新网页要汇入的事项类别。".into());}
                        scope.kinds=picked;
                    }
                }
                while let Some(next)=pieces.peek().filter(|v|filter_clause(&plain(v)) || v.starts_with("只收") || v.starts_with("仅收")) {
                    apply_filter(&mut scope,next)?;
                    pieces.next();
                }
                sources.pending_web_addresses.push(PendingWebAddress::new(scope));
                used=true;
                continue;
            }
        }
        rest.push(raw);
    }
    Ok((rest, used))
}
