//! Shared lexical helpers for the local Chinese instruction grammar.
//! Keep source names, titles, literal filters and addresses intact when
//! dividing a compound request into independently checkable clauses.
use crate::{
    compact, links, normalize, set, unique_push, unquote, validate_words, without_links, Scope,
    KINDS,
};
use std::collections::BTreeSet;

pub(crate) fn quoted() -> &'static regex::Regex {
    pattern!(r#"「[^」\r\n]*」|『[^』\r\n]*』|“[^”\r\n]*”|‘[^’\r\n]*’|"[^"\r\n]*"|'[^'\r\n]*'"#)
}

pub(crate) fn plain(text: &str) -> String {
    normalize(&quoted().replace_all(&without_links(text), " "))
}

pub(crate) fn command(text: &str) -> bool {
    pattern!(r"^(?:(?:请|帮我|我想|我希望|以后|今后|另外|也|再|还|仅|只|并且|并|同时|顺便|然后|以及|继续|自动)\s*)*(?:汇入|接入|收录|收集|同步|导入|跟进|添加|新增|追加|纳入|加上|加入|保留|关注|订阅|收)").is_match(text)
}

pub(crate) fn adding(text: &str) -> bool {
    pattern!(r"^(?:(?:请|帮我|我想|并且|并)\s*)*(?:(?:再|也|还|另外|顺便|继续)\s*(?:帮我\s*)?(?:收|汇入|接入|同步|关注)|追加|新增|加上|加入|纳入)").is_match(text)
}

pub(crate) fn restrictive(text: &str) -> bool {
    pattern!(r"(?:只|仅)\s*(?:汇入|收|保留|接入|跟进|关注)").is_match(text)
}

pub(crate) fn stopping(text: &str) -> bool {
    pattern!(r"^(?:(?:请|帮我|以后|今后|并且|并|同时)\s*)*(?:停止|暂停|取消|关闭|不再|不要|不|别)\s*(?:自动\s*)?(?:从\s*(?:qq|微信|学习通|国科大在线|网页|网站)\s*)?(?:汇入|收录|收集|同步|跟进|接入|关注|收)").is_match(text)
}

pub(crate) fn filter_clause(text: &str) -> bool {
    pattern!(r"^(?:并且?|另外|同时|且|再)?\s*(?:关键词|同时包含|包含|不限关键词|不限制关键词|取消关键词限制|清除关键词|关键词不限|(?:新增|添加|增加|加上|去掉|移除|删除|取消|清空|清除)(?:关键词|排除词)|排除|屏蔽|不收|别收|不要收|主题词|专题)").is_match(text)
}

pub(crate) fn source_words(text: &str) -> BTreeSet<String> {
    let mut out = BTreeSet::new();
    if pattern!(r"(?i)(?:^|[^a-z0-9_./-])(?:qq|tim)(?:$|[^a-z0-9_./-])").is_match(text) {
        out.insert("QQ".to_string());
    }
    if pattern!(r"微信|wechat").is_match(text) {
        out.insert("WECHAT".to_string());
    }
    if pattern!(r"学习通|超星|国科大在线|课程平台|(?:^|[^a-z0-9_./-])ucas(?:$|[^a-z0-9_./-])")
        .is_match(text)
    {
        out.insert("CHAOXING".to_string());
    }
    if pattern!(r"导入|分享|网页|网站|rss|atom").is_match(text) {
        out.insert("IMPORT".to_string());
    }
    out
}

pub(crate) fn literal_kinds(text: &str) -> BTreeSet<String> {
    if pattern!(r"(?:全部|所有|任意)(?:类型|类别|信息|事项)").is_match(text) {
        return set(KINDS);
    }
    let mut out = BTreeSet::new();
    if pattern!(r"作业|课后练习|习题|实验报告|提交实验|交实验").is_match(text) {
        out.insert("HOMEWORK".into());
    }
    if pattern!(r"报名|报满|招募|名额|注册截止|活动").is_match(text) {
        out.insert("EVENT".into());
    }
    if pattern!(r"资料|文档|附件|讲义|指南|手册|教程").is_match(text) {
        out.insert("REFERENCE".into());
    }
    if pattern!(r"日程|会议|例会|周会|组会|排班|约课|课表").is_match(text) {
        out.insert("SCHEDULE".into());
    }
    if pattern!(r"其他主题|其他事项|其它事项|专题|主题词").is_match(text) {
        out.insert("OTHER".into());
    }
    out
}

pub(crate) fn number(raw: &str) -> Option<i32> {
    let input = normalize(raw);
    if !input.is_empty() && input.bytes().all(|b| b.is_ascii_digit()) {
        return input.parse().ok();
    }
    let mut total = 0i32;
    let mut digit = None;
    let mut previous = 10000;
    for c in input.chars() {
        let multiplier = match c {
            '十' => 10,
            '百' => 100,
            '千' => 1000,
            _ => 0,
        };
        if multiplier != 0 {
            if multiplier >= previous {
                return None;
            }
            let value = match digit.take() {
                Some(n) if n > 0 => n,
                None if total == 0 && multiplier == 10 => 1,
                _ => return None,
            };
            total += value * multiplier;
            previous = multiplier;
        } else {
            let n = match c {
                '零' | '〇' => 0,
                '一' => 1,
                '二' | '两' => 2,
                '三' => 3,
                '四' => 4,
                '五' => 5,
                '六' => 6,
                '七' => 7,
                '八' => 8,
                '九' => 9,
                _ => return None,
            };
            if digit.is_some_and(|v| v != 0) {
                return None;
            }
            digit = Some(n);
        }
    }
    if total == 0 && digit.is_none() {
        return None;
    }
    Some(total + digit.unwrap_or_default())
}

fn join_boundary(text: &str) -> Option<usize> {
    let join = pattern!(
        r"^(?:并且|同时|另外|然后|再|也|以及|顺便|还|并|还有|且)(?:请|帮我)?\s*(?:把|将|让|给|查查|看看|查看|关闭|开启|修改|汇入|接入|同步|跟进|添加|收录|追加|新增|设置|排在|放在|提前|标题|收\s*(?:qq|微信|网页|网站|一个|新))"
    );
    if join.is_match(text) {
        return Some(0);
    }
    let cap=pattern!(r#"(?i)^(以及|还有|和|与|、|及)\s*(?:(?:qq|微信)\s*群(?:聊)?\s*[「『“"]|(?:一个|另一个|新)(?:新的?)?(?:网页|网站)|(?:我的|个人|这个|这份)?(?:日历|icalendar)|(?:网页|网站|rss|atom)[^，,。；;]{0,15}https://)"#).captures(text)?;
    cap.get(1).map(|m| m.end())
}

fn ends_in_duration(piece: &str, rest: &str) -> bool {
    let normalized = compact(piece);
    pattern!(r"(?:提前|截止(?:时间)?前|到期前)[^，,。；;]*?(?:个?小时|分钟|天|日|[0-9])$")
        .is_match(&normalized)
        && !normalized.ends_with("提醒")
        && pattern!(r"^\s*[0-9０-９半零一二两三四五六七八九十百千]+").is_match(rest)
}

fn add_clause(parts: &mut Vec<String>, value: &str) {
    let text = value.trim();
    if !text.is_empty() {
        parts.push(text.to_string());
    }
}

pub(crate) fn clauses(raw: &str) -> Result<Vec<String>, String> {
    let mut parts = Vec::new();
    let mut depth = Vec::new();
    let mut start = 0;
    let mut next = 0;
    let mut urls = links().find_iter(raw).peekable();
    for (at, c) in raw.char_indices() {
        if at < next {
            continue;
        }
        while urls.peek().is_some_and(|m| m.end() <= at) {
            urls.next();
        }
        if let Some(url) = urls.peek().filter(|u| u.start() == at) {
            next = url.end();
            continue;
        }
        if depth.last() == Some(&c) {
            depth.pop();
            continue;
        }
        let close = match c {
            '「' => '」',
            '『' => '』',
            '“' => '”',
            '‘' => '’',
            '【' => '】',
            '《' => '》',
            '（' => '）',
            '(' => ')',
            '"' => '"',
            _ => '\0',
        };
        if close != '\0' {
            depth.push(close);
            continue;
        }
        if !depth.is_empty() || at < start {
            continue;
        }
        if "，,；;。\n\r".contains(c) {
            let end = at + c.len_utf8();
            if matches!(c, '，' | ',') && ends_in_duration(&raw[start..at], &raw[end..]) {
                continue;
            }
            add_clause(&mut parts, &raw[start..at]);
            start = end;
        } else if at > start && "并同另然再也以顺还且和与、及".contains(c) {
            if let Some(skip) = join_boundary(&raw[at..]) {
                // "并且" is a single connector; avoid an empty "并" clause.
                if raw[start..at].trim().is_empty() || c == '且' && raw[..at].ends_with('并') {
                    continue;
                }
                add_clause(&mut parts, &raw[start..at]);
                start = at + skip;
                next = start;
            }
        }
    }
    if !depth.is_empty() {
        return Err("请补全规则中的引号或括号。".into());
    }
    add_clause(&mut parts, &raw[start..]);
    if parts.is_empty() || parts.len() > 24 {
        return Err("请把这次规则要求整理成 1 至 24 小句。".into());
    }
    Ok(parts)
}

/// In a list like “QQ 的报名、微信的资料”, split only after a
/// category has already attached to the leading source. Shared objects such
/// as “微信和 QQ 的作业” keep a single scope.
pub(crate) fn split_sources(piece: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut start = 0;
    let mut quotes = quoted().find_iter(piece).peekable();
    for connector in pattern!(r"(?i)(以及|还有|和|与|、|及)\s*(?:qq|微信|学习通|超星|国科大在线|网页|网站|手动导入|课程平台)").captures_iter(piece) {
        let Some(join)=connector.get(1) else {continue;};
        while quotes.peek().is_some_and(|m|m.end()<=join.start()) {quotes.next();}
        if quotes.peek().is_some_and(|m|m.start()<=join.start()) {continue;}
        let prior=&piece[start..join.start()];
        let context=plain(prior);
        if source_words(&context).is_empty() || literal_kinds(&context).is_empty() {continue;}
        out.push(prior.trim().to_owned());
        start=join.end();
    }
    add_clause(&mut out, &piece[start..]);
    out
}

pub(crate) fn word_list(raw: &str) -> Result<Vec<String>, String> {
    let normalized = raw.trim().trim_end_matches(['。', '!', '！']);
    let quoted_words: Vec<_> = quoted()
        .find_iter(normalized)
        .map(|m| unquote(m.as_str()).trim().to_string())
        .collect();
    let mut words = Vec::new();
    if !quoted_words.is_empty() {
        let rest = quoted().replace_all(normalized, " ");
        let leftovers=pattern!(r"(?:同时|包含|含有|关键词|以及|并且|且有|或者|所有|通知|内容|消息|资料|报名|事项|作业|日程|的|都|和|与|或|及|且|[,，、\s])").replace_all(&rest,"");
        if !leftovers.is_empty() {
            return Err("请把每个关键词分别用「」标明。".into());
        }
        for word in quoted_words {
            unique_push(&mut words, word);
        }
    } else {
        for word in pattern!(r"(?:以及|并且|或者|[、，,]|或|与|和)").split(normalized) {
            let word = word
                .trim()
                .trim_matches(['「', '」', '『', '』', '“', '”', '"', '\'', '‘', '’']);
            if !word.is_empty() {
                unique_push(&mut words, word.to_owned());
            }
        }
    }
    if words.is_empty() {
        return Err("请写明要匹配的关键词。".into());
    }
    validate_words(&words)?;
    Ok(words)
}

pub(crate) fn apply_filter(scope: &mut Scope, raw: &str) -> Result<(), String> {
    let text=pattern!(r"^(?:(?:请|同时|并且|并|另外|且|把|将)\s*)*(?:(?:这个群|本群|这个网页|这个来源|此来源)(?:的)?\s*)?").replace(raw.trim(),"");
    let text = text.trim().trim_end_matches(['。', '!', '！']);
    if pattern!(r"^(?:不限关键词|不限制关键词|取消关键词限制|清除关键词|清空关键词|关键词不限)$").is_match(text) {
        scope.keywords.clear();
        scope.require_all_keywords=false;
    } else if pattern!(r"^(?:清空|清除|取消)排除词$").is_match(text) {
        scope.excluded_keywords.clear();
    } else if let Some(caps)=pattern!(r"^(?:去掉|移除|删除|取消)\s*排除词\s*[:：]?\s*(.+)$").captures(text) {
        let words=word_list(&caps[1])?;
        scope.excluded_keywords.retain(|w|!words.iter().any(|s|normalize(w)==normalize(s)));
    } else if let Some(caps)=pattern!(r"^(?:(?:新增|添加|加上|增加)\s*排除词|排除(?:词)?|屏蔽|不收|别收|不要收)\s*(?:(?:正文|内容|标题)(?:里|中)?\s*)?(?:(?:包含|含有|含)\s*)?[:：]?\s*(.+)$").captures(text) {
        scope.excluded_keywords=crate::merge_words(&scope.excluded_keywords,&word_list(&caps[1])?);
    } else if let Some(caps)=pattern!(r"^(?:主题词|专题)(?:是|为|改为|设为)?\s*[:：]?\s*(.+)$").captures(text) {
        scope.topic_keywords=word_list(&caps[1])?;
        scope.kinds.insert("OTHER".into());
    } else if let Some(caps)=pattern!(r"^((?:添加|新增|加上|增加)?\s*关键词(?:改为|设为|设成|加上|添加|是|为)?|(?:原文|标题|内容)?(?:须|必须)?(?:同时)?(?:包含|含有))\s*[:：]?\s*(.+)$").captures(text) {
        let all=caps[1].contains("同时") || caps[2].starts_with("同时包含");
        let terms=caps[2].strip_prefix("同时包含").unwrap_or(&caps[2]);
        let words=word_list(terms)?;
        if pattern!(r"添加|新增|加上|增加").is_match(&caps[1]) {
            scope.keywords=crate::merge_words(&scope.keywords,&words);
        } else {
            scope.keywords=words;
            scope.require_all_keywords=all;
        }
    } else if let Some(caps)=pattern!(r"^(只收|仅收|也收|再收|同时收|只汇入|仅汇入|只要|仅要)\s*(.+)$").captures(text) {
        let picked=literal_kinds(&plain(&caps[2]));
        if picked.is_empty() {return Err("请写明要收录的事项类别。".into());}
        if caps[1].starts_with(['只','仅']) {scope.kinds=picked;}else{scope.kinds.extend(picked);}
    } else {return Err("请写明要修改的类别、关键词或排除词。".into());}
    scope.normalize();
    scope.validate()
}

pub fn adjust_scope(current: &Scope, requirement: &str) -> Result<Scope, String> {
    let mut scope = current.clone();
    for clause in clauses(requirement)? {
        apply_filter(&mut scope, &clause)?;
    }
    Ok(scope)
}
