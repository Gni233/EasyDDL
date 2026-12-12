//! Compile literal item actions without a model. The app/source binding and
//! the requested action are independently checked before changing a rule.
use crate::grammar::{literal_kinds, number, plain, quoted, source_words, word_list};
use crate::{
    application_key, checked_text, compact, normalize, normalize_leads, set, unquote, ActionType,
    Application, ItemRule, ItemRules, OriginalText, Rule, MAX_MINUTES,
};
use easyddl_domain::Inbox;
use serde_json::Value;
use std::collections::BTreeSet;

#[derive(Default)]
pub(crate) struct ItemContext {
    pub sources: BTreeSet<String>,
    pub kinds: BTreeSet<String>,
    pub contains: String,
}

#[derive(Clone, Debug)]
enum Op {
    Title(String),
    Priority(String),
    Reminder(Vec<i32>),
    ResetReminder,
    Marker(String),
}
impl Op {
    fn action(&self) -> ActionType {
        match self {
            Self::Title(_) => ActionType::Title,
            Self::Priority(_) => ActionType::Priority,
            Self::Reminder(_) | Self::ResetReminder => ActionType::Reminder,
            Self::Marker(_) => ActionType::Deadline,
        }
    }
}

fn duration(raw: &str) -> Result<i32, String> {
    let text = compact(raw)
        .replace("个半小时", "小时半")
        .replace("个小时", "小时");
    let bad = "请写明提前多久，例如「提前两小时」或「提前半小时」。";
    let mut total = 0i32;
    let mut consumed = 0;
    let mut previous = MAX_MINUTES + 1;
    let parts = pattern!(
        r"([0-9]{1,5}(?:\.[0-9]{1,3})?|[零〇一二两三四五六七八九十百千]{1,9}|半)(小时|分钟|天|日)(半?)"
    );
    for part in parts.captures_iter(&text) {
        let full = part.get(0).ok_or(bad)?;
        if full.start() != consumed {
            return Err(bad.into());
        }
        consumed = full.end();
        let unit = match &part[2] {
            "天" | "日" => 1440,
            "小时" => 60,
            _ => 1,
        };
        if unit >= previous {
            return Err("请用「和」分隔多个不同的提前提醒时间。".into());
        }
        previous = unit;
        let amount = &part[1];
        let mut value = if amount == "半" && unit > 1 {
            unit / 2
        } else if let Some((whole, fraction)) = amount.split_once('.') {
            let scale = 10i32.pow(fraction.len() as u32);
            let fraction = number(fraction).ok_or(bad)? * unit;
            if fraction % scale != 0 {
                return Err("提醒时间需要填写整数分钟。".into());
            }
            number(whole).ok_or(bad)? * unit + fraction / scale
        } else {
            number(amount).ok_or(bad)?.checked_mul(unit).ok_or(bad)?
        };
        if !part[3].is_empty() {
            if amount == "半" || unit == 1 {
                return Err(bad.into());
            }
            value += unit / 2;
        }
        total = total.checked_add(value).ok_or(bad)?;
    }
    if consumed != text.len() || consumed == 0 {
        return Err(bad.into());
    }
    if !(1..=MAX_MINUTES).contains(&total) {
        return Err("提前提醒时间应在 1 分钟至 7 天之间。".into());
    }
    Ok(total)
}

pub fn parse_reminder_leads(raw: &str) -> Result<Vec<i32>, String> {
    let text = compact(raw);
    let text = pattern!(r"^(?:截止(?:时间)?前|到期前|提前)").replace(&text, "");
    let text =
        pattern!(r"(?:(?:都|各|分别|各自)?提醒(?:我)?(?:一次)?|各一次|分别提醒一次)?[。!！?？]*$")
            .replace(&text, "");
    if text.contains('或') {
        return Err("请选定提醒时间，多个时间可以用「和」连接。".into());
    }
    let mut leads = Vec::new();
    let mut unit = "";
    let parts = pattern!(r"以及|并且|和|与|及|、|,|，")
        .split(&text)
        .collect::<Vec<_>>();
    for raw in parts.into_iter().rev() {
        let part = raw.strip_prefix("提前").unwrap_or(raw);
        if part.is_empty() {
            return Err("请补全每个提醒时间。".into());
        }
        if let Some(suffix) = pattern!(r"(小时|分钟|天|日)$").find(part) {
            unit = suffix.as_str();
        }
        let span = if !unit.is_empty() && number(part).is_some() {
            format!("{part}{unit}")
        } else {
            part.to_string()
        };
        leads.push(duration(&span)?);
    }
    normalize_leads(leads)
}

fn title_template(raw: &str) -> Result<String, String> {
    let value=pattern!(r"^(?:都|统一|格式|一律|：|:|\s)*(?:采用|使用|改为|改成|设为|设置为|换成|显示为|按|用|为|是)?\s*").replace(raw.trim(),"");
    let value = pattern!(r"(?:的格式|格式|显示|排列)?[。！!]*$").replace(&value, "");
    let input = unquote(value.trim()).trim();
    if pattern!(r"^(?:前面?|开头)?加(?:上)?(?:截止)?日期$").is_match(input) {
        return Ok("{date} · {title}".into());
    }
    if pattern!(r"^(?:前面?|开头)?加(?:上)?(?:学科|课程)(?:名称)?$").is_match(input) {
        return Ok("{course}：{title}".into());
    }
    if pattern!(r"^(?:前面?|开头)?加(?:上)?来源$").is_match(input) {
        return Ok("{source} · {title}".into());
    }
    if input.contains('{') {
        return Ok(input.to_string());
    }
    let mut out = String::new();
    let mut start = 0;
    let words = pattern!(
        r"原始标题|原标题|原题|课程名称|学科名|课程名|作业标题|作业名称|章节|章次|学科|科目|课程|作业|标题|内容|来源|日期|类别|类型"
    );
    for word in words.find_iter(input) {
        let literal = &input[start..word.start()];
        if literal.chars().any(char::is_alphanumeric) {
            return Err("请使用学科、章次、内容、原始标题、来源、日期或类别设置标题。".into());
        }
        out.push_str(literal);
        out.push_str(match word.as_str() {
            "学科" | "科目" | "课程" | "学科名" | "课程名" | "课程名称" => {
                "{course}"
            }
            "章次" | "章节" => "{chapter}",
            "内容" => "{content}",
            "来源" => "{source}",
            "日期" => "{date}",
            "类别" | "类型" => "{kind}",
            _ => "{title}",
        });
        start = word.end();
    }
    if input[start..].chars().any(char::is_alphanumeric) || out.is_empty() {
        return Err("请写明标题格式，例如「学科:章次/内容」。".into());
    }
    out.push_str(&input[start..]);
    if out == "{course}:{title}" {
        out = "{course}：{title}".into();
    }
    Ok(out)
}

fn marker(raw: &str) -> Option<(&str, String)> {
    let text = raw.trim();
    let quoted = quoted().find_iter(text).last()?;
    let before = text[..quoted.start()].trim();
    let after = compact(&text[quoted.end()..]);
    let field = unquote(quoted.as_str()).trim().to_string();
    if pattern!(r"^(?:(?:后面|之后|后)(?:的?(?:日期|时间|时刻|值))?)?(?:就是|是|为|作为|当作|设为|取作|提取|读取|查找|找|识别|解析)截止(?:时间|日期|时刻|字段)?$").is_match(&after) {
        let rest=pattern!(r"(?:中|里|原文(?:中|里)?)?\s*(?:[，,]\s*)?(?:在|从)?\s*(?:原文(?:中|里)?的?)?\s*$");
        if let Some(prefix)=rest.find(before) {return Some((before[..prefix.start()].trim(),field));}
    }
    if after.is_empty() {
        let head = pattern!(
            r"(?:的)?(?:(?:设置|修改|使用)?截止提示语\s*(?:就是|是|为|设为|改为|用|使用|[:：])?|截止(?:日期|时间|时刻)?\s*(?:取自|读取自|提取自|从|按|根据)\s*(?:原文(?:中|里)?的?)?)\s*$"
        );
        if let Some(prefix) = head.find(before) {
            return Some((before[..prefix.start()].trim(), field));
        }
    }
    None
}

fn action(raw: &str) -> Result<Option<(&str, Op)>, String> {
    let text = raw
        .trim()
        .trim_end_matches(['。', '！', '!', '？', '?'])
        .trim();
    let text = text
        .strip_suffix("吧")
        .or_else(|| text.strip_suffix("一下"))
        .unwrap_or(text)
        .trim();
    if let Some((scope, field)) = marker(text) {
        return Ok(Some((scope, Op::Marker(field))));
    }
    let order = pattern!(
        r"(?:都)?\s*((?:排|放)(?:在|到)?(?:最)?[前后](?:面|边)?|往[前后]排|靠[前后]|优先(?:显示|排序)?|置顶|降低优先级|(?:设为|改为|恢复)(?:普通|正常|默认)排序)$"
    );
    if let Some(c) = order.captures(text) {
        let lead = &text[..c.get(0).map_or(0, |s| s.start())];
        let value = if pattern!(r"普通|正常|默认").is_match(&c[1]) {
            "NORMAL"
        } else if c[1].contains('后') || c[1].contains("降低") {
            "LOW"
        } else {
            "HIGH"
        };
        return Ok(Some((lead.trim(), Op::Priority(value.into()))));
    }
    let front = pattern!(
        r"^(?:请|帮我|以后|今后)?\s*(关闭|取消|恢复)\s*(.+?)(?:的)?(?:默认|原来的?|截止)?提醒(?:我)?$"
    );
    if let Some(c) = front.captures(text) {
        let scope = c.get(2).map(|s| s.as_str()).unwrap_or_default();
        return Ok(Some((
            scope,
            if &c[1] == "恢复" {
                Op::ResetReminder
            } else {
                Op::Reminder(vec![0])
            },
        )));
    }
    let mute = pattern!(
        r"(?:都)?\s*((?:关闭|取消|不用|不再|不需要|不要|不|别|无需)(?:再|发)?(?:截止|到期)?|恢复(?:默认|原来的?))\s*提醒(?:我)?$"
    );
    if let Some(m) = mute.find(text) {
        return Ok(Some((
            text[..m.start()].trim(),
            if m.as_str().contains("恢复") {
                Op::ResetReminder
            } else {
                Op::Reminder(vec![0])
            },
        )));
    }
    if let Some(start) = pattern!(r"(?:提前|截止(?:时间)?前|到期前)").find(text) {
        let request = &text[start.start()..];
        if request.contains("提醒") || pattern!(r"(?:小时|分钟|天|日)$").is_match(request) {
            return Ok(Some((
                text[..start.start()].trim(),
                Op::Reminder(parse_reminder_leads(request)?),
            )));
        }
    }
    if let Some(word) = pattern!(
        r"标题(?:都|采用|使用|改|设|调整|前|开头|加|用|按|格式|为|显示为|统一|[:：]|\s+[「『“])"
    )
    .find(text)
    {
        return Ok(Some((
            text[..word.start()].trim(),
            Op::Title(title_template(&text[word.start() + "标题".len()..])?),
        )));
    }
    Ok(None)
}

pub(crate) fn default_reminder(text: &str) -> Result<Option<i32>, String> {
    let stripped = compact(text);
    let explicit = stripped.contains("默认提醒")
        || stripped.contains("统一提醒")
        || stripped.contains("默认截止提醒");
    let has_target = !literal_kinds(&stripped).is_empty()
        || !source_words(&stripped).is_empty()
        || pattern!(r"事项|通知|这类|那类|它们|这些|群").is_match(&stripped);
    if has_target {
        return Ok(None);
    }
    if pattern!(r"^(?:请|帮我|以后|今后)?(?:关闭|取消|不|不要|不用|别)(?:再|发)?(?:默认|统一)?(?:截止|到期)?提醒(?:我)?$").is_match(&stripped) {
        return Ok(Some(0));
    }
    let Some(lead)=pattern!(r"^(?:(?:请|帮我|以后|今后|把|将|同时|并且|并|再|默认|统一|提醒时间|提醒|截止提醒|改为|改成|设为|设置为|:)*)(提前|截止(?:时间)?前|到期前)").find(&stripped) else {
        return Ok(None)
    };
    let start = pattern!(r"提前|截止(?:时间)?前|到期前")
        .find(lead.as_str())
        .map(|m| m.start())
        .unwrap_or(0);
    let leads = parse_reminder_leads(&stripped[start..])?;
    if leads.len() == 1 && leads[0] % 60 == 0 {
        return Ok(Some(leads[0] / 60));
    }
    if explicit {
        return Err("默认提醒支持整小时。可按事项类别设置多次或分钟级提醒。".into());
    }
    Ok(None)
}

fn strip_lead(text: &str) -> &str {
    let prefix = pattern!(
        r"^(?:(?:事项规则\s*[:：]?|请|帮我|我想|我希望|以后|今后|将来|同时|另外|并且|并|把|将|让|只给|给|再|所有|全部)\s*)+"
    );
    prefix.find(text).map_or(text, |p| &text[p.end()..]).trim()
}

/// Resolve the leading app label or identity against the confirmed bindings.
/// The remainder excludes polite command prefixes and the app selector.
pub fn app_scope<'a>(
    inbox: &Inbox,
    rule: &Rule,
    text: &'a str,
) -> Result<(Option<Application>, &'a str), String> {
    let text = strip_lead(text.trim());
    let marked = text.starts_with("应用");
    let text = if marked {
        text.trim_start_matches("应用程序")
            .trim_start_matches("应用")
            .trim()
    } else {
        text
    };
    let explicit = quoted().find(text).filter(|m| m.start() == 0);
    let identities: Value =
        serde_json::from_str(inbox.get("application.bindings")).unwrap_or(Value::Null);
    let mut matches = Vec::new();
    for (key, app) in &rule.applications {
        let id = identities
            .as_object()
            .and_then(|m| m.keys().find(|id| application_key(id) == *key))
            .map(String::as_str)
            .unwrap_or("");
        for label in [app.label.as_str(), id] {
            if label.is_empty() {
                continue;
            }
            let end = if let Some(m) = explicit {
                if normalize(unquote(m.as_str())) != normalize(label) {
                    continue;
                }
                m.end()
            } else {
                let Some(head) = text.get(..label.len()) else {
                    continue;
                };
                if normalize(head) != normalize(label) {
                    continue;
                }
                label.len()
            };
            let tail = text[end..].trim_start();
            if explicit.is_none() && !tail.is_empty() &&
                !pattern!(r"^(?:的|里面的|里边的|中的|上的|里的|审批|报销|签到|作业|活动报名|报名|资料|会议|日程|通知|事项|原文|都)").is_match(tail) {continue;}
            matches.push((
                end,
                Application {
                    key: key.clone(),
                    label: app.label.clone(),
                },
            ));
            break;
        }
    }
    let Some(longest) = matches.iter().map(|(end, _)| *end).max() else {
        if marked {
            return Err("还没有确认这项应用通知来源，请先接入该应用。".into());
        }
        return Ok((None, text));
    };
    matches.retain(|(len, _)| *len == longest);
    if matches.len() != 1 {
        return Err("同名应用有多个，请写明应用全名或已绑定的标识。".into());
    }
    let (_, app) = matches.remove(0);
    let tail = text[longest..].trim();
    let remaining = pattern!(r"^(?:里面的|里边的|中的|上的|里的|的)\s*")
        .find(tail)
        .map_or(tail, |m| &tail[m.end()..]);
    Ok((Some(app), remaining))
}

fn original_scope(text: &str) -> Result<(&str, Option<OriginalText>), String> {
    let Some((head, words)) = text.split_once("原文") else {
        return Ok((text, None));
    };
    let words = words.trim().trim_start_matches(['里', '中']).trim();
    let words =
        pattern!(r"[，,、\s]*(?:时|的事项|的通知|的消息)?(?:就|则)?\s*$").replace(words, "");
    let words = words.trim();
    if words.is_empty() {
        return Ok((head.trim(), None));
    }
    if pattern!(r"或|任一|任选").is_match(&quoted().replace_all(words, "")) {
        return Err("请明确同一条原文必须同时包含和排除的字词。".into());
    }
    let excluded =
        pattern!(r"[，,、\s]*(?:并且|而且|且|并)?(?:不包含|不含|不包括|排除)\s*").find(words);
    let required = excluded.map_or(words, |m| &words[..m.start()]);
    let required = pattern!(r"^(?:同时)?(?:包含|含有|含|有)\s*").replace(required, "");
    let all = if required.trim().is_empty() {
        vec![]
    } else {
        word_list(&required)?
    };
    let none = if let Some(exclusion) = excluded {
        word_list(&words[exclusion.end()..])?
    } else {
        vec![]
    };
    Ok((head.trim(), Some(OriginalText { all, none })))
}

fn scope_rows(
    inbox: &Inbox,
    rule: &Rule,
    raw: &str,
    op: &Op,
    ctx: &ItemContext,
) -> Result<Vec<ItemRule>, String> {
    let text = raw.trim_end_matches(['都', '的', '，', ',', '、']).trim();
    let (app, text) = app_scope(inbox, rule, text)?;
    let (scope, original) = original_scope(text)?;
    if app.is_none() && original.is_some() {
        return Err("组合原文条件需要明确的应用。".into());
    }
    let scope = scope
        .trim()
        .trim_end_matches(['里', '中', '的', '都'])
        .trim();
    let normalized = plain(scope);
    let context = pattern!(r"这类|那类|它们|这些|上述|刚才|之前|上次").is_match(&normalized);
    if context && ctx.kinds.is_empty() && ctx.sources.is_empty() {
        return Err("请写明要调整的是哪类事项。".into());
    }
    let mut kinds = literal_kinds(&normalized);
    let mut sources = source_words(&normalized);
    if normalized.contains("网页") || normalized.contains("网站") {
        sources.remove("IMPORT");
        sources.insert("WEB".into());
    }
    if normalized.contains("所有事项") || normalized.contains("全部事项") {
        kinds.clear();
    }
    let mut contains = String::new();
    let mut timing = String::new();
    if let Some(app) = app {
        if !sources.is_empty() {
            return Err("请把应用事项规则与其他要求分开。".into());
        }
        if kinds.len() > 1 {
            return Err("请只指定一种应用事项类别。".into());
        }
        if kinds.is_empty() {
            let topic = scope
                .strip_suffix("通知")
                .or_else(|| scope.strip_suffix("事项"))
                .unwrap_or(scope)
                .trim();
            let topic = unquote(topic).trim();
            if !matches!(topic, "" | "通知" | "消息" | "事项" | "所有" | "全部") {
                if !checked_text(topic, 1, 40)
                    || pattern!(r"以及|或者|同时|除了|或|和|与|的|都|只|通常|暂时").is_match(topic)
                {
                    return Err("请写明应用通知中的一个明确主题。".into());
                }
                contains = topic.into();
            }
        }
        if matches!(op, Op::Marker(_)) {
            if !kinds.is_empty() && !kinds.contains("OTHER") {
                return Err("应用原文的截止提示语需要指定其他事项。".into());
            }
            kinds = set(&["OTHER"]);
        }
        return Ok(vec![ItemRule {
            source: "APP".into(),
            kind: kinds.into_iter().next().unwrap_or_default(),
            application: Some(app),
            original_text: original,
            contains,
            ..ItemRule::default()
        }]);
    }
    if context {
        if kinds.is_empty() {
            kinds = ctx.kinds.clone();
        }
        if sources.is_empty() {
            sources = ctx.sources.clone();
        }
        contains = ctx.contains.clone();
    }
    if pattern!(r"(?:没有|无|没)(?:明确)?(?:截止)?(?:日期|时间)|日期待确认").is_match(&normalized)
    {
        timing = "UNDATED".into();
    } else if pattern!(r"有(?:明确)?(?:截止)?(?:日期|时间)").is_match(&normalized) {
        timing = "DATED".into();
    }
    if let Some(word)=quoted().find(scope) {
        if pattern!(r"群|群聊").is_match(&normalized) {return Err("事项规则暂不支持按单个群聊设置，请指定平台和类别。".into());}
        contains=unquote(word.as_str()).trim().into();
    } else if let Some(word)=pattern!(r"(?:标题|课程|学科)(?:里|中)?(?:包含|带有|带|含有|含)(.+?)(?:的)?(?:作业|报名|资料|日程|事项)?$").captures(scope) {
        contains=word[1].trim().to_owned();
    } else if kinds.contains("HOMEWORK") && sources.is_empty() && !context && timing.is_empty() {
        if let Some((course,_))=scope.split_once("作业") {
            let course=course.trim_end_matches('的').trim();
            if !matches!(course,""|"课程"|"所有"|"全部"|"每个"|"每份"|"每次"|"所有的") {
                if pattern!(r"未|已|群|这周|本周|本学期|今天|明天|过期|截止|完成|提交|应用|通知|刚才").is_match(course) {
                    return Err("请指定作业类别、已接入的应用或明确的课程名称。".into());
                }
                contains=course.into();
            }
        }
    }
    if kinds.is_empty()
        && matches!(op,Op::Title(t) if t.contains("{course}")||t.contains("{chapter}"))
    {
        kinds.insert("HOMEWORK".into());
    }
    if kinds.is_empty()
        && sources.is_empty()
        && contains.is_empty()
        && timing.is_empty()
        && !matches!(
            compact(scope).as_str(),
            "" | "事项"
                | "消息"
                | "通知"
                | "这些事项"
                | "全部事项"
                | "所有事项"
                | "每个事项"
                | "全部"
                | "所有"
                | "统一"
        )
    {
        return Err("还没有确认该应用或事项范围，请写明应用全名、来源或类别。".into());
    }
    if kinds.is_empty() {
        kinds.insert(String::new());
    }
    if sources.is_empty() {
        sources.insert(String::new());
    }
    let mut rows = Vec::new();
    for source in sources {
        for kind in &kinds {
            rows.push(ItemRule {
                kind: kind.clone(),
                source: source.clone(),
                contains: contains.clone(),
                timing: timing.clone(),
                ..ItemRule::default()
            });
        }
    }
    Ok(rows)
}

fn edit(rows: &mut ItemRules, mut changed: ItemRule, op: &Op) -> Result<(), String> {
    match op {
        Op::Title(t) => changed.title = t.clone(),
        Op::Priority(p) => changed.priority = p.clone(),
        Op::Reminder(leads) => changed.set_reminders(leads.clone())?,
        Op::Marker(marker) => changed.deadline_marker = marker.clone(),
        Op::ResetReminder => {}
    }
    let reset = matches!(op, Op::ResetReminder);
    if !reset {
        changed = changed.checked()?;
    }
    if !reset && changed.application.is_none() {
        return rows.append(changed);
    }
    let action = op.action();
    let at = rows
        .rules
        .iter()
        .enumerate()
        .filter(|(_, r)| r.same_scope(&changed) && r.has(action))
        .map(|(i, _)| i)
        .next_back();
    for (index, row) in rows.rules.iter_mut().enumerate() {
        if !row.same_scope(&changed) {
            continue;
        }
        row.clear(action);
        if Some(index) == at && !reset {
            row.add_actions(&changed);
        }
    }
    rows.rules.retain(|row| !row.actions().is_empty());
    if at.is_none() && !reset {
        rows.append(changed)?;
    }
    Ok(())
}

pub(crate) fn process(
    inbox: &Inbox,
    intake: &Rule,
    rows: &mut ItemRules,
    raw: &str,
    ctx: &mut ItemContext,
) -> Result<bool, String> {
    let text = raw.trim();
    if pattern!(r"^(?:清除|清空|删除|重置)(?:所有|全部)?事项规则[。!！]?$").is_match(&compact(text))
    {
        rows.rules.clear();
        return Ok(true);
    }
    let Some((scope, op)) = action(text)? else {
        return Ok(false);
    };
    if crate::grammar::command(&plain(scope)) {
        return Err("请用逗号分开汇入范围与标题、排序或提醒设置。".into());
    }
    let changes = scope_rows(inbox, intake, scope, &op, ctx)?;
    let mut next = rows.clone();
    for row in &changes {
        edit(&mut next, row.clone(), &op)?;
    }
    if let Some(first) = changes.first() {
        ctx.kinds = changes
            .iter()
            .map(|r| r.kind.clone())
            .filter(|s| !s.is_empty())
            .collect();
        ctx.sources = changes
            .iter()
            .map(|r| r.source.clone())
            .filter(|s| !s.is_empty())
            .collect();
        ctx.contains = first.contains.clone();
    }
    *rows = next;
    Ok(true)
}

impl ItemRules {
    pub fn with_application_deadline_marker(
        &self,
        application: Application,
        topic: &str,
        marker: &str,
        condition: Option<OriginalText>,
    ) -> Result<Self, String> {
        let mut next = self.clone();
        let row = ItemRule {
            kind: "OTHER".into(),
            source: "APP".into(),
            contains: topic.to_owned(),
            application: Some(application),
            original_text: condition,
            ..ItemRule::default()
        };
        edit(&mut next, row, &Op::Marker(marker.trim().to_string()))?;
        Ok(next)
    }

    pub fn local(&self, instruction: &str) -> Result<Self, String> {
        let mut next = self.clone();
        let mut ctx = ItemContext::default();
        for part in crate::grammar::clauses(instruction)? {
            if !process(
                &Inbox::default(),
                &Rule::default(),
                &mut next,
                &part,
                &mut ctx,
            )? {
                return Err("当前无法识别这条事项规则。".into());
            }
        }
        Ok(next)
    }
}
