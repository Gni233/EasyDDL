//! Separate only self-contained sections. A source's delivery key is retained
//! for unparsed messages and old unsplit imports to keep replay idempotent.
use crate::classify::{classified, opening, parse, valid_kind};
use crate::matching::signatures;
use crate::patterns::{self, Patterns};
use crate::util::*;
use chrono::{Local, NaiveDate, TimeZone};
use easyddl_course_links::{assigned_work_identity, assignment_key, matches_assignment};
use easyddl_domain::{Evidence, Inbox, Input};
use easyddl_rules::Rule;
use std::collections::{BTreeMap, BTreeSet};
use unicode_normalization::UnicodeNormalization;

struct Heading<'a> {
    start: usize,
    label: &'a str,
    at: usize,
    content: usize,
}

fn headings<'a>(body: &'a str, pattern: &regex::Regex) -> Vec<Heading<'a>> {
    pattern
        .captures_iter(body)
        .filter_map(|cap| {
            let whole = cap.get(0)?;
            let label = cap.name("label")?;
            let after = body[whole.end()..].chars().next();
            if cap.name("hw").is_some() {
                if after.is_some_and(|ch| !ch.is_whitespace() && !"：:，,。；;、".contains(ch))
                {
                    return None;
                }
            } else if after.is_none_or(char::is_whitespace) {
                return None;
            }
            Some(Heading {
                start: whole.start(),
                label: label.as_str(),
                at: label.start(),
                content: whole.end(),
            })
        })
        .collect()
}

fn homework_headings(body: &str) -> Vec<Heading<'_>> {
    headings(
        body,
        re!(
            r"(?m)(?:^|[；;])[ \t　]*(?:[0-9０-９一二两三四五六七八九十零〇]{1,4}[.．、）)][ \t　]*)?(?<hw>(?<label>第[0-9０-９一二两三四五六七八九十零〇]{1,4}(?:次|份)?作业|作业[ \t　]*[0-9０-９一二两三四五六七八九十零〇]{1,4}|第[0-9０-９一二两三四五六七八九十零〇]{1,4}(?:次)?实验报告|实验[ \t　]*[0-9０-９一二两三四五六七八九十零〇]{1,4}报告|期中作业))"
        ),
    )
}

pub(crate) fn distinct_headings(body: &str) -> bool {
    if !body.contains(['\n', '；', ';']) || body.encode_utf16().count() > 12000 {
        return false;
    }
    let mut found = BTreeSet::new();
    for heading in homework_headings(body) {
        let names = signatures(heading.label);
        if names.len() == 1 {
            found.extend(names);
        }
        if found.len() > 1 {
            return true;
        }
    }
    false
}

fn fragment(input: &Input, body: &str, kind: &str) -> Input {
    let mut e = input.evidence.clone();
    e.body = body.to_string();
    e.link.clear();
    if let Some(protocol) = history(&e.key) {
        e.key = history_key(protocol, &e.origin, &e.body, e.time, false);
    } else if !e.key.is_empty() {
        let suffix = if kind == "HOMEWORK" {
            "homework-part"
        } else {
            "notice-part"
        };
        e.key = format!("{}:{suffix}:{}", input.evidence.key, digest(body));
    }
    Input {
        evidence: e,
        kind: kind.to_string(),
        extra: input.extra.clone(),
        sample: input.sample,
        ..Default::default()
    }
}

fn homework_parts(input: &Input) -> Option<Vec<Input>> {
    let e = &input.evidence;
    let body = &e.body;
    let marks = homework_headings(body);
    if marks.len() < 2 {
        return None;
    }
    let intro=re!(r"(?s)^(【[^】\r\n]{2,40}】)?\s*(?:(?:本周|本次|课程)?(?:作业|实验报告)(?:安排|如下|布置|通知){0,3}[：:]?)?\s*$").captures(body[..marks[0].start].trim())?;
    let context = intro
        .get(1)
        .map(|m| m.as_str())
        .filter(|s| !re!(r"^【(?:群公告|课程通知|作业(?:安排|通知)?|通知|公告)】$").is_match(s))
        .unwrap_or_default();
    let plain = without_links(body);
    if patterns::question(&plain)||easyddl_dates::revision_cue(&normalize(&plain))
      ||re!(r"以上(?:两|多|各|所有|全部)?(?:项|份|次)?(?:作业|报告|任务)|(?:两项|所有|全部|各项)(?:作业|报告)(?:均|都|统一|共用)").is_match(&plain){return None;}
    let mut actions = BTreeSet::new();
    let mut numbers = BTreeSet::new();
    let mut split = vec![];
    for (index, mark) in marks.iter().enumerate() {
        let end = marks.get(index + 1).map_or(body.len(), |m| m.start);
        let text = format!(
            "{}{}",
            context,
            body[mark.at..end].trim().trim_end_matches(['；', ';'])
        );
        let signature = signatures(mark.label);
        if signature.len() != 1
            || !numbers.insert(signature.first()?.clone())
            || signature != signatures(&without_links(&text))
        {
            return None;
        }
        let addresses = assignment_links(&text);
        if addresses.len() > 1 {
            return None;
        }
        let mut complete = false;
        if let Some(url) = addresses.first() {
            let key = assignment_key(url)?;
            complete = assigned_work_identity(&key);
            if matches_assignment(&key, &actions) {
                return None;
            }
            actions.insert(key);
        }
        let part = fragment(input, &text, "HOMEWORK");
        let candidate = parse(&part, "")?;
        if candidate.kind != "HOMEWORK" || candidate.is_change {
            return None;
        }
        let date = easyddl_dates::notice_deadline(&text, e.time)
            .or_else(|| easyddl_dates::evaluate(&text, e.time));
        if date.is_none() && !complete
            || candidate.due.is_some() && date.and_then(|d| d.exact_time()) != candidate.due
        {
            return None;
        }
        split.push(part);
    }
    Some(split)
}

pub(crate) fn all_linked(parts: &[Input]) -> bool {
    if parts.len() < 2 {
        return false;
    }
    let mut actions = BTreeSet::new();
    parts.iter().all(|part| {
        if part.kind != "HOMEWORK" {
            return false;
        }
        let addresses = assignment_links(&part.evidence.body);
        if addresses.len() != 1 {
            return false;
        }
        assignment_key(&addresses[0]).is_some_and(|key| {
            assigned_work_identity(&key)
                && !matches_assignment(&key, &actions)
                && actions.insert(key)
        })
    })
}

fn general_parts(input: &Input) -> Option<Vec<Input>> {
    let body = &input.evidence.body;
    let marks = headings(
        body,
        re!(
            r"(?m)^[ \t　]*(?:[0-9０-９一二三四五六七八九十]{1,3}[.．、）)][ \t　]*)?(?<label>活动报名|报名通知|报名|会议安排|会议|日程安排|日程|资料下载|资料|材料下载|附件)[ \t　]*[：:｜|][ \t　]*"
        ),
    );
    if marks.len() < 2 {
        return None;
    }
    let intro=re!(r"(?m)^[ \t　]*(?:原文)?发布(?:日期|时间)[ \t　]*[:：][ \t　]*[0-9年月日号:/ .-]+[ \t　]*\r?$").replace_all(&body[..marks[0].start],"");
    let plain = without_links(body);
    if !re!(r"^(?:【[^】\r\n]{2,40}】)?\s*(?:(?:本周|近期|今日|本次|活动)?(?:安排|通知|事项|事项汇总)(?:如下)?[：:]?)?\s*$").is_match(intro.trim())
        || !opening(&plain)
        || re!(r"[?？]|暂定|待定|预计|拟于|改期|延期|推迟|顺延|改到|改为|或(?:者)?\s*(?:明|今|后|[本下这]?周|\d{1,4}[年月/.-])|以上(?:各|两|多|所有|全部)?(?:项|条|活动|安排)|(?:所有|各项)(?:活动|事项).{0,8}(?:统一|都|共用)").is_match(&plain){ return None; }
    let mut actions = BTreeMap::new();
    let mut subjects = BTreeSet::new();
    let mut result = vec![];
    for (index, mark) in marks.iter().enumerate() {
        let kind = match mark.label {
            "活动报名" | "报名通知" | "报名" => "EVENT",
            "会议安排" | "会议" | "日程安排" | "日程" => "SCHEDULE",
            _ => "REFERENCE",
        };
        let end = marks.get(index + 1).map_or(body.len(), |h| h.start);
        let text = body[mark.content..end].trim();
        if compact(&without_links(text.lines().next()?))
            .chars()
            .count()
            < 2
        {
            return None;
        }
        let (input, candidate) = [text, body[mark.at..end].trim()]
            .into_iter()
            .find_map(|s| {
                let part = fragment(input, s, kind);
                let candidate = parse(&part, "")?;
                (candidate.kind == kind && !candidate.is_change).then_some((part, candidate))
            })?;
        let raw = &input.evidence.body;
        let action = link_key(&candidate.link);
        if urls()
            .find_iter(raw)
            .any(|m| action.is_none() || link_key(cleaned_url(m.as_str())) != action)
        {
            return None;
        }
        if let Some(ref id) = action {
            if actions
                .insert(id.to_owned(), kind)
                .is_some_and(|old| kind != "SCHEDULE" || old != kind)
            {
                return None;
            }
        }
        if !subjects.insert((kind, normalize(&candidate.title), candidate.due)) {
            return None;
        }
        let supported = match kind {
            "EVENT" => {
                let forms = signup_links(raw);
                let distinct =
                    re!(r"(?m)^\s*(?:报名|登记|注册|申请|申报)(?:的)?(?:截止|截至|期限|结束)")
                        .is_match(raw);
                let learnable=re!(r"(?m)^\s*(?:报名关门时间|报名入口关闭时间|报名窗口关闭|登记窗口关闭|停止报名时间|停止登记时间|报名表关闭时间|报名通道关闭)\s*[:：]").is_match(raw);
                forms.len() == 1
                    && action.is_some()
                    && link_key(&forms[0]) == action
                    && (candidate.due.is_some() && distinct
                        || candidate.due.is_none() && !distinct && learnable)
            }
            "SCHEDULE" => candidate.due.is_some(),
            _ => action.is_some() && assignment_key(&candidate.link).is_none(),
        };
        if !supported {
            return None;
        }
        result.push(input);
    }
    Some(result)
}

/// Empty means the entire original must remain on the single-message path.
pub fn split_chat(input: &Input) -> Vec<Input> {
    let e = &input.evidence;
    if !chat(&e.channel)
        || e.time <= 0
        || e.body.encode_utf16().count() > 12000
        || !e.body.contains(['\n', '；', ';'])
    {
        return vec![];
    }
    homework_parts(input)
        .or_else(|| general_parts(input))
        .unwrap_or_default()
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Pasted {
    pub inputs: Vec<Input>,
    pub dated: bool,
    pub ignored: usize,
    pub too_old: usize,
}

impl Pasted {
    pub fn receipt(&self, captured: usize, repeats: usize, skipped: usize) -> String {
        let mut parts = vec![];
        if captured > 0 {
            parts.push(format!("已收录 {captured} 条原文"));
        }
        if repeats > 0 {
            parts.push(format!("已去重 {repeats} 条"));
        }
        if self.ignored + skipped > 0 {
            parts.push(format!("略过 {} 条", self.ignored + skipped));
        }
        if self.too_old > 0 {
            parts.push(format!("略过 {} 条四个月前的作业", self.too_old));
        }
        if parts.is_empty() {
            "没有可收录的事项".into()
        } else {
            parts.join(" · ")
        }
    }
}

fn sender(raw: &str) -> bool {
    re!(r"^[^\[\]：:\d][^\[\]：:，。；！？\r\n]{0,48}$").is_match(raw)
        && !re!(r"截止|截至|作业|报名|提交|开始|结束|(?:会议|活动|上课)时间|延期|改到|发布")
            .is_match(raw)
}

/// None means ordinary message content. A recognized but impossible timestamp
/// reports an error, instead of attaching its message to a previous sender.
fn header(line: &str, allow_before: bool, now: i64) -> Result<Option<i64>, String> {
    let line = line.trim().nfkc().collect::<String>();
    let Some(cap)=re!(r"([0-9]{4})[-/.年]([0-9]{1,2})[-/.月]([0-9]{1,2})[日号]?[ T]+([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?").captures(&line)else{return Ok(None);};
    let whole = cap.get(0).unwrap();
    let before = &line[..whole.start()];
    let after = &line[whole.end()..];
    let square = before
        .strip_suffix('[')
        .zip(after.strip_prefix(']'))
        .is_some_and(|(before, after)| {
            let (before, after) = (before.trim(), after.trim());
            before.is_empty() && (after.is_empty() || sender(after))
                || after.is_empty() && sender(before)
        });
    if !square
        && !(after.is_empty()
            && (before.is_empty()
                || before.trim_end() == "发送时间:"
                || allow_before && before.ends_with(char::is_whitespace) && sender(before.trim())))
    {
        return Ok(None);
    }
    let number = |i| {
        cap.get(i)
            .and_then(|s| s.as_str().parse::<u32>().ok())
            .unwrap_or(0)
    };
    let year = number(1) as i32;
    let value = NaiveDate::from_ymd_opt(year, number(2), number(3))
        .and_then(|d| d.and_hms_opt(number(4), number(5), number(6)))
        .and_then(|d| Local.from_local_datetime(&d).single())
        .map(|d| d.timestamp_millis())
        .filter(|t| *t <= now && year >= 1900)
        .ok_or("聊天记录里的发送时间无效或晚于现在，请核对后再收录。")?;
    Ok(Some(value))
}

fn create(channel: &str, origin: &str, body: &str, kind: &str, time: i64) -> Input {
    Input {
        kind: kind.into(),
        evidence: Evidence {
            channel: channel.into(),
            origin: origin.trim().into(),
            body: body.trim().into(),
            time,
            ..Default::default()
        },
        ..Default::default()
    }
}

/// Validates a pasted log before importing any of it. For an ordinary undated
/// paste the chosen kind applies to the whole text. For a log it acts as a filter.
pub fn pasted(
    inbox: &Inbox,
    channel: &str,
    origin: &str,
    body: &str,
    kind: &str,
    time: i64,
) -> Result<Pasted, String> {
    let text = body.trim();
    let text = text.strip_suffix("\n自动处理").unwrap_or(text).trim();
    if text.is_empty() {
        return Err("先填写一段文字或链接。".into());
    }
    if text.encode_utf16().count() > 12000 {
        return Err("内容超过 12,000 字，请分段导入。".into());
    }
    if !kind.is_empty() && !valid_kind(kind) {
        return Err("请选择有效的事项类型。".into());
    }
    let mut platform = match channel.trim() {
        "" | "手动导入" => "IMPORT",
        "微信" => "WECHAT",
        "学习通" => "CHAOXING",
        value @ ("QQ" | "WECHAT" | "CHAOXING" | "IMPORT" | "APP" | "WEB") => value,
        _ => return Err("请选择有效的原文来源。".into()),
    };
    let text = text
        .replace("\r\n", "\n")
        .replace(['\r', '\u{2028}', '\u{2029}'], "\n");
    let lines: Vec<_> = text.split('\n').collect();
    let normalized = lines[0].trim().nfkc().collect::<String>();
    let banner = re!(r"(?i)^(?:(QQ|微信)[ \t]*)?聊天记录(?:[ \t]*:[ \t]*(.{1,240}))?$")
        .captures(&normalized);
    let first = if banner.is_some() {
        (1..lines.len())
            .find(|&i| !lines[i].trim().is_empty())
            .unwrap_or(lines.len())
    } else {
        0
    };
    let current = if let Some(line) = lines.get(first) {
        header(line, true, time)?
    } else {
        None
    };
    let Some(mut timestamp) = current else {
        if banner.is_some() {
            return Err("聊天记录需要保留发送时间。可用 2026-11-01 18:30 这样的单独一行。".into());
        }
        let mut row = create(platform, origin, &text, kind, time);
        row.extra.insert("manual".into(), "true".into());
        return Ok(Pasted {
            inputs: vec![row],
            ..Default::default()
        });
    };
    let mut origin = origin.trim();
    if let Some(banner) = &banner {
        if platform == "IMPORT" {
            if let Some(source) = banner.get(1) {
                platform = if source.as_str() == "微信" {
                    "WECHAT"
                } else {
                    "QQ"
                };
            }
        }
        if origin.is_empty() {
            origin = banner.get(2).map_or("", |m| m.as_str().trim());
        }
    }
    let mut blocks = Vec::new();
    let mut start = first + 1;
    for index in (first + 1)..=lines.len() {
        let next = if index < lines.len() {
            header(lines[index], lines[index - 1].trim().is_empty(), time)?
        } else {
            None
        };
        if index == lines.len() || next.is_some() {
            let raw = lines[start..index].join("\n");
            if raw.trim().is_empty() {
                return Err("发送时间后需要附上消息原文。".into());
            }
            blocks.push(create(platform, origin, &raw, "", timestamp));
            if let Some(at) = next {
                timestamp = at;
            }
            start = index + 1;
        }
    }
    let force = if blocks.len() == 1 { kind } else { "" };
    let patterns = Patterns::read(inbox);
    let rule = Rule::from_inbox(inbox);
    let known: BTreeSet<_> = inbox
        .items
        .iter()
        .flat_map(|i| &i.evidence)
        .map(|e| e.key.as_str())
        .collect();
    let mut out = Pasted {
        dated: true,
        ..Default::default()
    };
    let since = cutoff(time);
    for mut block in blocks {
        let mut parts = if known.contains(evidence_key(&block).as_str()) {
            vec![]
        } else {
            split_chat(&block)
        };
        let independent = !parts.is_empty();
        if !independent {
            block.kind = force.into();
            parts.push(block);
        }
        for mut part in parts {
            let Some(parsed) = classified(&part, &rule, &patterns) else {
                out.ignored += 1;
                continue;
            };
            if !kind.is_empty() && parsed.kind != kind
                || parsed.kind == "OTHER" && force.is_empty() && !rule.accepts_topic(&part)
            {
                out.ignored += 1;
                continue;
            }
            if parsed.kind == "HOMEWORK" {
                if part.evidence.time < since {
                    out.too_old += 1;
                    continue;
                }
                let body = &part.evidence.body;
                if (independent || force.is_empty())
                    && !patterns::announcement(body)
                    && (patterns::question(body) || patterns.keys(body).is_empty())
                {
                    out.ignored += 1;
                    continue;
                }
            }
            part.kind = parsed.kind;
            part.due = parsed.due;
            part.title = parsed.title;
            part.identity = parsed.key;
            part.evidence.link = parsed.link;
            part.extra.insert("pasted".into(), "true".into());
            out.inputs.push(part);
        }
    }
    out.inputs.sort_by_key(|i| i.evidence.time);
    Ok(out)
}

/// For interactive input use pasted() to report malformed log headers to the user.
pub fn manual(channel: &str, origin: &str, body: &str, kind: &str, time: i64) -> Vec<Input> {
    pasted(&Inbox::default(), channel, origin, body, kind, time)
        .map(|p| p.inputs)
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    const NOW: i64 = 1_797_000_000_000;
    fn qq(body: &str) -> Input {
        create("QQ", "C语言课程群", body, "", NOW)
    }
    #[test]
    fn standalone_assignments_split_and_keep_course() {
        let body="【C语言】作业安排如下：\n1. 第五次作业：链表，截止时间：明天 20:00。\n2. 第六次作业：队列，截止时间：后天 21:00。";
        let parts = split_chat(&qq(body));
        assert_eq!(parts.len(), 2);
        assert_eq!(
            parts[0].evidence.body,
            "【C语言】第五次作业：链表，截止时间：明天 20:00。"
        );
        assert_ne!(
            crate::candidate(&parts[0]).unwrap().due,
            crate::candidate(&parts[1]).unwrap().due
        );
        assert_eq!(
            split_chat(&qq("第1次实验报告：截止明天；第2次实验报告：截止后天")).len(),
            2
        );
        for text in [
            format!("{body}\n以上作业统一在平台提交。"),
            body.replace("后天 21:00", "待定"),
            body.replace("六", "五"),
            format!("请问怎么交？\n{body}"),
        ] {
            assert!(split_chat(&qq(&text)).is_empty(), "{text}");
        }
        assert!(distinct_headings(body));
        assert!(!distinct_headings(
            "第五次作业：可以参考上次与第六次作业的说明。"
        ));
    }

    #[test]
    fn one_delivery_different_actionable_kinds() {
        let raw="【园区学生会】本周安排如下：\n1. 报名：校园开放日\n报名截止：明天 20:00\n报名入口：https://forms.example.edu/apply/135\n2. 会议：课题组周会\n会议时间：后天 14:30\n参会链接：https://meeting.example.edu/room/19\n3. 资料：实验室参观手册\n下载：https://docs.example.edu/handbook.pdf";
        let mut input = qq(raw);
        input.evidence.key = "windows-notification:12345".into();
        input.extra.insert("confirmedRoute".into(), "kept".into());
        let split = split_chat(&input);
        assert_eq!(
            split.iter().map(|p| p.kind.as_str()).collect::<Vec<_>>(),
            ["EVENT", "SCHEDULE", "REFERENCE"]
        );
        assert!(split.iter().all(|p| p.extra == input.extra
            && p.evidence
                .key
                .starts_with("windows-notification:12345:notice-part:")));
        for ambiguous in [
            raw.replace("后天", "暂定后天"),
            format!("{raw}\n备用地址：https://docs.example.edu/other.pdf"),
            raw.replace("后天", "明天或后天"),
            format!("{raw}\n以上各项统一取消"),
        ] {
            assert!(split_chat(&qq(&ambiguous)).is_empty());
        }
    }

    #[test]
    fn headers_anchor_dates_without_stealing_content() {
        let raw="QQ聊天记录：高数群\r\n[2026-11-30 16:00] 王老师\r\n第二次作业，明天 20:00 截止\r\n\r\n小李 2026-11-28 19:00\r\n环节资料已上传\r\n发布时间 2026-11-27 18:00";
        let prepared = pasted(&Inbox::default(), "IMPORT", "", raw, "", NOW).unwrap();
        assert_eq!(prepared.inputs.len(), 2);
        assert!(prepared
            .inputs
            .iter()
            .all(|p| p.evidence.channel == "QQ" && p.evidence.origin == "高数群"));
        assert!(prepared.inputs[0].evidence.body.contains("发布时间"));
        assert!(prepared.inputs[0].evidence.time < prepared.inputs[1].evidence.time);
        for malformed in [
            "聊天记录\n没有时间",
            "2099-12-01 09:00\n作业",
            "2026-02-30 09:00\n作业",
            "2026-11-30 09:00\n2026-11-30 10:00\n作业",
        ] {
            assert!(pasted(&Inbox::default(), "QQ", "", malformed, "", NOW).is_err());
        }
    }
}
