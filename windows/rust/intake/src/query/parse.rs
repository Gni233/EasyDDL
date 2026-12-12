use super::*;
use target::{Catalog, Head, Subject};

pub(crate) fn reads(text: &str) -> bool {
    let text = normalized(text);
    let plain = quotes().replace_all(&text, " ");
    if rx!(r"^(?:(?:请|帮我|我想)\s*)*(?:把|将|汇入|收录|只收|停止|暂停|开启|关闭|设置|修改|调整|删除|接入)").is_match(&plain){return false;}
    rx!(concat!(
        r"^(?:(?:请|帮我|我想|现在)\s*)*(?:查(?:一下|一查|查|看|询)?|看看|列出|给我看|看一下|显示|只看|再看)",
        r"|有哪些|有哪几|还有什么|有什么|有啥|有没有|还有多少|有多少|有几[条项个场]|还剩(?:哪些|多少)|发生了什么|哪些.*(?:改期|延期|推迟|取消|重新开放|恢复|日历缺席|移除)"
    )).is_match(&plain)
    ||rx!(r"^(?:今天|明天|昨天|这周|本周|下周|最近|逾期|待办|已完成|已处理|未完成|全部)\s*的?\s*(?:作业|报名|资料|日程|事项|待办)[?。!]*$").is_match(&plain)
}

fn quotes() -> &'static regex::Regex {
    rx!(r#"[「『“"‘《]([^」』”"’》\n]+)[」』”"’》]"#)
}

fn periods() -> &'static regex::Regex {
    rx!(
        r"过期|逾期|今天|今日|昨天|明天|明日|本周|这周|下周|(?:未来|接下来)(?:[七7]天|[一1]周)|最近(?:[七7]天)?|(?:过去|近)[七7]天|日期待确认|暂无截止时间|无截止时间|没有截止日期|没有日期"
    )
}

fn states() -> &'static regex::Regex {
    rx!(
        r"已提交|日历未显示|从日历消失|已取消|还未完成|未完成|待做|待办|待处理|要交|已完成|已处理|未处理|已办"
    )
}

fn event_words() -> &'static regex::Regex {
    rx!(r"改期|延期|推迟|取消|重新开放|恢复报名|恢复日程|恢复|日历缺席|从日历移除")
}

fn platform_words() -> &'static regex::Regex {
    rx!(r"qq|微信|学习通|国科大在线|ucas|网页|手动导入|应用通知")
}

fn kind_words() -> &'static regex::Regex {
    rx!(r"作业|报名|资料|日程|其他")
}

pub(crate) fn named_period(value: &str) -> Option<Period> {
    match value {
        "过期" | "逾期" => Some(Period::Overdue),
        "今天" | "今日" => Some(Period::Today),
        "昨天" => Some(Period::Yesterday),
        "明天" | "明日" => Some(Period::Tomorrow),
        "本周" | "这周" => Some(Period::ThisWeek),
        "下周" => Some(Period::NextWeek),
        "最近" | "最近七天" | "最近7天" | "过去七天" | "过去7天" | "近七天" | "近7天" => {
            Some(Period::LastSeven)
        }
        "日期待确认" | "暂无截止时间" | "无截止时间" | "没有截止日期" | "没有日期" => {
            Some(Period::NoDate)
        }
        _ if value.starts_with("未来") || value.starts_with("接下来") => {
            Some(Period::NextSeven)
        }
        _ => None,
    }
}

pub(crate) fn named_status(value: &str) -> Status {
    match value {
        "已提交" => Status::Submitted,
        "日历未显示" | "从日历消失" => Status::SourceMissing,
        "已取消" => Status::Cancelled,
        "已完成" | "已处理" | "已办" => Status::Done,
        "所有" | "全部" => Status::All,
        _ => Status::Open,
    }
}

fn event(value: &str) -> &'static str {
    match value {
        "改期" | "延期" | "推迟" => "RESCHEDULED",
        "取消" => "CANCELLED",
        "日历缺席" | "从日历移除" => "SOURCE_MISSING",
        _ => "REOPENED",
    }
}

pub(crate) fn platform(word: &str) -> Option<&'static str> {
    match word {
        "qq" => Some("QQ"),
        "微信" => Some("WECHAT"),
        "学习通" | "国科大在线" | "ucas" => Some("CHAOXING"),
        "网页" => Some("WEB"),
        "手动导入" => Some("IMPORT"),
        "应用通知" => Some("APP"),
        _ => None,
    }
}

fn shared(lead: &str, text: &str) -> String {
    let mut value = String::new();
    if !periods().is_match(text) {
        if let Some(part) = periods().find(lead) {
            value.push_str(part.as_str());
        }
    }
    if !states().is_match(text) {
        if let Some(part) = states().find(lead) {
            value.push_str(part.as_str());
        }
    }
    value.push_str(text);
    value
}

fn split_sources(text: &str, catalog: &Catalog) -> Result<Vec<(String, Option<Subject>)>, String> {
    let Some(first) = catalog.head(text)? else {
        return Ok(vec![(text.to_string(), None)]);
    };
    let shared_lead = first.prefix.clone();
    let quotes = quotes()
        .find_iter(text)
        .map(|m| m.range())
        .collect::<Vec<_>>();
    let mut cuts = vec![(0, first)];
    let mut prior_end = cuts[0].1.end;
    for separator in rx!(r"以及|、|和|与|[，,；;]").find_iter(text) {
        if separator.start() <= prior_end
            || quotes
                .iter()
                .any(|range| range.contains(&separator.start()))
        {
            continue;
        }
        let after = &text[separator.end()..];
        if let Some(next) = catalog.head(after)? {
            prior_end = separator.end() + next.end;
            cuts.push((separator.end(), next));
        }
    }
    if cuts.len() > 4 {
        return Err(TOO_MANY.into());
    }
    if cuts.len() == 1 {
        let (_, head) = cuts.remove(0);
        return Ok(vec![(head.prefix + &head.rest, Some(head.subject))]);
    }
    let mut result = Vec::new();
    for (i, (start, _)) in cuts.iter().enumerate() {
        let end = cuts.get(i + 1).map_or(text.len(), |(n, _)| *n);
        let fragment = text[*start..end]
            .trim_end_matches(['、', '和', '与', '，', ',', '；', ';'])
            .trim_end_matches("以及");
        let Head {
            prefix,
            rest,
            subject,
            ..
        } = catalog.head(fragment)?.ok_or(SPECIFIC)?;
        result.push((shared(&shared_lead, &(prefix + &rest)), Some(subject)));
    }
    Ok(result)
}

fn explicit_days(text: &str, now: i64) -> Result<(String, Option<(String, String)>), String> {
    let dates = rx!(
        r"(?:[0-9]{4}[-/.年])?[0-9]{1,2}[-/.月][0-9]{1,2}[日号]?|后天|前天|(?:下|本|这)?(?:周|星期)[一二三四五六日天]"
    );
    let hits = dates.find_iter(text).collect::<Vec<_>>();
    if hits.is_empty() {
        return Ok((text.to_string(), None));
    }
    if hits.len() > 2 {
        return Err(SPECIFIC.into());
    }
    if hits.len() == 2 {
        let sep = text[hits[0].end()..hits[1].start()].trim();
        if !matches!(sep, "到" | "至" | "~" | "-" | "—") {
            return Err(SPECIFIC.into());
        }
    }
    let parse = |word: &str| -> Result<String, String> {
        if let Ok(day) = word.parse::<NaiveDate>() {
            return Ok(day.to_string());
        }
        easyddl_dates::deadline_day(word, now)
            .map(|date| date.to_string())
            .ok_or_else(|| "请核对查询日期。".into())
    };
    let start = parse(hits[0].as_str())?;
    let last = hits.last().ok_or(INVALID)?;
    let end = if hits.len() == 2 {
        parse(last.as_str())?
    } else {
        start.clone()
    };
    let mut rest = text.to_string();
    rest.replace_range(hits[0].start()..last.end(), "");
    Ok((rest, Some((start, end))))
}

fn parse_part(text: &str, subject: Option<Subject>, now: i64) -> Result<Filter, String> {
    let mut filter = Filter::default();
    if let Some(selected) = subject {
        match selected {
            Subject::Platform(source) => {
                filter.sources.insert(source);
            }
            Subject::Specific(target) => {
                filter.sources.insert(target.platform.clone());
                filter.target = Some(target);
            }
            Subject::Course(keyword) => filter.keywords.push(keyword),
        }
    }
    let app = filter.target.as_ref().is_some_and(|t| t.platform == "APP");
    for matched in quotes().captures_iter(text) {
        filter.keywords.push(matched[1].trim().to_string());
    }
    let plain = quotes().replace_all(text, " ");
    let (text, range) = explicit_days(&plain, now)?;
    let status_set = states()
        .find_iter(&text)
        .map(|m| named_status(m.as_str()))
        .collect::<BTreeSet<_>>();
    let periods_set = periods()
        .find_iter(&text)
        .filter_map(|m| named_period(m.as_str()))
        .collect::<BTreeSet<_>>();
    if status_set.len() > 1 || periods_set.len() + usize::from(range.is_some()) > 1 {
        return Err(SPECIFIC.into());
    }
    let no_state = states().replace_all(&text, " ");
    let basis_text = periods().replace_all(&no_state, " ");
    let activity = rx!(r"变化|变动|动态|发生了什么").is_match(&basis_text)
        || event_words().is_match(&basis_text);
    let received = rx!(r"新收录|刚收录|新汇入|刚汇入|收到的|按收录日").is_match(&basis_text);
    let deadline = basis_text.contains("截止") || basis_text.contains("到期");
    let all = rx!(r"全部|所有|不论状态|不限状态").is_match(&basis_text);
    if let Some((from, through)) = range {
        filter.period = Period::Range;
        filter.from = Some(from);
        filter.through = Some(through);
    } else {
        filter.period = periods_set.first().copied().unwrap_or(if activity {
            Period::LastSeven
        } else {
            Period::Any
        });
    }
    let app_receipt = app
        && !deadline
        && !matches!(
            filter.period,
            Period::Overdue | Period::Tomorrow | Period::NextWeek | Period::NextSeven
        );
    filter.status =
        status_set
            .first()
            .copied()
            .unwrap_or(if activity || received || app_receipt || all {
                Status::All
            } else {
                Status::Open
            });
    filter.date_by = if activity {
        Basis::Activity
    } else if received || app_receipt && matches!(filter.status, Status::Open | Status::All) {
        Basis::Received
    } else if deadline || matches!(filter.status, Status::Open | Status::All) {
        Basis::Deadline
    } else {
        Basis::Completed
    };
    if activity {
        filter.activity_types = event_words()
            .find_iter(&basis_text)
            .map(|m| event(m.as_str()).into())
            .collect();
        if received && !filter.activity_types.is_empty() {
            filter.activity_types.insert("RECEIVED".into());
        }
    }
    let rest = event_words().replace_all(&basis_text, " ");
    for source in platform_words()
        .find_iter(&rest)
        .filter_map(|m| platform(m.as_str()))
    {
        filter.sources.insert(source.into());
    }
    let rest = platform_words().replace_all(&rest, " ");
    for word in kind_words().find_iter(&rest) {
        if let Some(kind) = named_kind(word.as_str()) {
            filter.kinds.insert(kind);
        }
    }
    if filter.sources.len() > 1 && filter.kinds.len() > 1 {
        return Err(SPECIFIC.into());
    }
    let rest = kind_words().replace_all(&rest, " ");
    let remainder=rx!(concat!(
        r"请问|请|帮我|我想|现在|查一下|查一查|查查|查看|查询|查|看看|看一下|再看|列出|给我看|显示|只看|",
        r"还有哪些|有哪些|还有什么|有什么|有没有|还有多少|有多少|还?有几[条项个场]?|有哪几[条项个场]?|还剩哪些|还剩多少|",
        r"已(?:经)?汇入|已收录|新收录|刚收录|新汇入|刚汇入|收到的|按收录日|变化|变动|动态|发生了什么|有啥|哪些|的|和|与|以及|了|",
        r"标题包含|标题含|标题中有|含有|关键词[为是]?|包含|有关|关于|来自|从|截止(?:日期|时间)?|到期|不论状态|不限状态|",
        r"全部|所有|事项库|本地事项|本地记录|事项里|事项中|事项|通知|提醒|任务|还有|要做|需做|分别|[\s？?！!。,.，、；;]"
    )).replace_all(&rest,"");
    if !remainder.is_empty() {
        if rx!(r"^(?:和|或)|或者|除了|不要|不含|排除|同时|至少|最多|仅限|之前|之后|以内|早于|晚于|前[一二三四五六七八九十0-9]|删除|汇入|设置|修改|标为|更改|取消|提醒|提醒我|把|执行|都要").is_match(&remainder)
            ||!rx!(r"^[\p{L}\p{N}_·+#.-]{1,48}$").is_match(&remainder){return Err(SPECIFIC.into());}
        // A local literal narrows results. Never discard unsupported qualifiers
        // and run a broader query than the one requested.
        filter.keywords.push(remainder.to_string());
    }
    filter.validate()?;
    Ok(filter)
}

fn follow(inbox: &Inbox, text: &str, catalog: &Catalog) -> Result<Option<AgendaQuery>, String> {
    let text = trim_end(text);
    let intro = rx!(
        r"^(?:(?:那就|那么|那|换成|改查|只看|再看|接着看)\s*|(?:刚才查到的|上次查到的|这批|其中|刚才那些|这些)\s*[里中]?\s*)"
    );
    let suffix = rx!(r"\s*的?(?:呢|有哪些|还有哪些)$");
    if !intro.is_match(text) && !text.ends_with('呢') {
        return Ok(None);
    }
    let tail = intro.replace(text, "");
    let tail = suffix.replace(&tail, "");
    let word = tail.trim().trim_end_matches('的');
    if word.is_empty() {
        return Ok(None);
    }
    let period = periods()
        .find(word)
        .filter(|m| m.as_str() == word)
        .and_then(|m| named_period(m.as_str()));
    let status = states()
        .find(word)
        .filter(|m| m.as_str() == word)
        .map(|m| named_status(m.as_str()));
    let event = event_words()
        .find(word)
        .filter(|m| m.as_str() == word)
        .map(|m| event(m.as_str()));
    let subject = catalog.exact(word)?;
    let kind = named_kind(word).filter(|k| kind_name(k) == word);
    if period.is_none()
        && status.is_none()
        && event.is_none()
        && subject.is_none()
        && kind.is_none()
    {
        return Ok(None);
    }
    let prior = memory::recent_query(inbox).ok_or(PREVIOUS)?;
    let combined = prior.filters.len() > 1;
    let mut next = Vec::new();
    for mut filter in prior.filters {
        if let Some(period) = period {
            filter.period = period;
            filter.from = None;
            filter.through = None;
        } else if let Some(status) = status {
            filter.status = status;
        } else if let Some(event) = event {
            if filter.date_by != Basis::Activity {
                continue;
            }
            filter.activity_types = BTreeSet::from([event.to_string()]);
        } else if let Some(kind) = kind.as_ref() {
            if combined && !filter.kinds.is_empty() && !filter.kinds.contains(kind) {
                continue;
            }
            filter.kinds = BTreeSet::from([kind.clone()]);
        } else if let Some(subject) = subject.as_ref() {
            match subject {
                Subject::Course(name) => {
                    if !filter.keywords.contains(name) {
                        filter.keywords.push(name.clone());
                    }
                }
                Subject::Platform(platform) => {
                    if combined && !filter.sources.is_empty() && !filter.sources.contains(platform)
                    {
                        continue;
                    }
                    filter.sources = BTreeSet::from([platform.clone()]);
                    if !combined
                        || filter
                            .target
                            .as_ref()
                            .is_some_and(|t| t.platform != *platform)
                    {
                        filter.target = None;
                    }
                }
                Subject::Specific(target) => {
                    if !filter.sources.is_empty() && !filter.sources.contains(&target.platform)
                        || filter.target.as_ref().is_some_and(|t| t.key != target.key)
                    {
                        continue;
                    }
                    filter.sources = BTreeSet::from([target.platform.clone()]);
                    filter.target = Some(target.clone());
                }
            }
        }
        next.push(filter);
    }
    if next.is_empty() {
        return Err(if event.is_some() {
            "请先问「最近有什么变化」，再按变化类型追问。"
        } else {
            "上次查询没有包含这个来源或类别，请重新说明要查的事项。"
        }
        .into());
    }
    AgendaQuery::combine(next).map(Some)
}

impl AgendaQuery {
    pub fn read(inbox: &Inbox, raw: &str, now: i64) -> Result<Option<Self>, String> {
        let text = normalized(raw);
        if text.is_empty() || text.encode_utf16().count() > 1000 {
            return Ok(None);
        }
        let followable=rx!(r"^(?:那|换成|改查|只看|再看|接着看|刚才查到的|上次查到的|这批|其中|刚才那些|这些)|呢[?。!]*$").is_match(&text);
        if !reads(&text) && !followable {
            return Ok(None);
        }
        let catalog = Catalog::new(inbox);
        if followable {
            if let Some(query) = follow(inbox, &text, &catalog)? {
                return Ok(Some(query));
            }
        }
        if !reads(&text) {
            return Ok(None);
        }
        let parts = split_sources(&text, &catalog)?;
        let filters = parts
            .into_iter()
            .map(|(phrase, subject)| parse_part(&phrase, subject, now))
            .collect::<Result<Vec<_>, _>>()?;
        Self::combine(filters).map(Some)
    }

    pub(crate) fn compile(inbox: &Inbox, raw: &str, now: i64) -> Result<Self, String> {
        let phrase = if reads(raw) {
            raw.to_owned()
        } else {
            format!("查看 {raw}")
        };
        Self::read(inbox, &phrase, now)?.ok_or_else(|| SPECIFIC.into())
    }
}
