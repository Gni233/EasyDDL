use super::*;
use chrono::Months;

fn compact(text: &str) -> String {
    normalized(text)
        .chars()
        .filter(|c| c.is_alphanumeric() || matches!(c, '+' | '#'))
        .collect::<String>()
        .replace("高等数学", "高数")
        .replace("计算机组成原理", "计组")
}
fn course(text: &str) -> String {
    rx!(r"(?:课程)?(?:作业|课程)$")
        .replace(&compact(text), "")
        .trim_end_matches('的')
        .to_string()
}

fn terms(raw: &str) -> Option<Vec<String>> {
    let text = normalized(raw);
    if text.encode_utf16().count() > 400
        || rx!(r"再把|再给|设为|标为|改为|记为|标记|提醒我|删除|停止汇入").is_match(&text)
    {
        return None;
    }
    let after = rx!(concat!(
        r"^我?(?:刚刚?|已经|已)?(?:提交|上交|交)完?了?\s*(.+?)[,，。；;\s]*",
        r"(?:(?:一起|同时)\s*)?(?:(?:请问|我想知道|帮我(?:查|看)(?:一下)?|查(?:一下)?|核对(?:一下)?|看一下|看看|告诉我)\s*)?",
        r"(?:easyddl|轻松汇|软件|应用|平台)[上里中]?\s*(?:都|已经|是否|有没有)?(?:自动)?(?:更新|同步|显示|核对到|确认)",
        r"(?:提交状态|提交记录|已提交)?了?(?:吗|没|没有|呢)$"
    ));
    let named = rx!(concat!(
        r"^(?:(?:一起|同时)\s*)?(?:(?:请问|我想知道|帮我(?:查|看)(?:一下)?|查(?:一下)?|核对(?:一下)?|检查|看一下|看看|告诉我)\s*)?(.+?)\s*",
        r"(?:的?(?:提交状态|提交结果)(?:怎么样|如何|是什么|呢)?|(?:都|是否|有)?(?:已经|已)?(?:提交|交)(?:了吗|过了吗|了没|没有|没|成功了吗|成功没有)",
        r"|都?是否(?:已|已经)?提交|都?有?提交记录(?:吗|呢))$"
    ));
    let text = trim_end(&text);
    let matched = after.captures(text).or_else(|| named.captures(text))?;
    let mut terms = Vec::new();
    let mut unique = HashSet::new();
    for name in rx!(r"\s*(?:、|，|,|以及|还有)\s*").split(&matched[1]) {
        let name = unquote(name);
        let key = course(name);
        if name.encode_utf16().count()>80||key.encode_utf16().count()<2||terms.len()>=8
            ||name.chars().any(char::is_control)||name.contains(['?','？','。',',','；',';','、'])
            ||rx!(r"^(?:这些|那些|这份|那份|本次|这次|那次|这条|那条|这项|那项|两份|全部|所有|一份|几份|哪些|作业|刚才|最近)(?:的|交的|提交的|作业)?$").is_match(name){
            return None;
        }
        if unique.insert(key) {
            terms.push(name.to_string());
        }
    }
    (!terms.is_empty()).then_some(terms)
}

struct Homework<'a> {
    item: &'a Item,
    text: String,
    proof: easyddl_ingest::Proof,
}

fn find<'a>(name: &str, candidates: &[Homework<'a>]) -> Vec<&'a Item> {
    let joined = name.split_whitespace().collect::<String>();
    let ordinal=rx!(concat!(
        r"(?:第?[0-9一二两三四五六七八九十零〇]+(?:次|份|章)?作业(?:\([0-9一二两三四五六七八九十]+\))?",
        r"|作业第?[0-9一二两三四五六七八九十零〇]+|(?:期中|中期)作业|(?:第[0-9一二两三四五六七八九十]+次?实验|实验[0-9一二两三四五六七八九十]+)(?:报告)?)$"
    )).find(&joined);
    let signatures = ordinal
        .map(|m| easyddl_ingest::signatures(m.as_str()))
        .unwrap_or_default();
    let key = if signatures.is_empty() {
        course(name)
    } else {
        course(&joined[..ordinal.map_or(0, |o| o.start())])
    };
    candidates
        .iter()
        .filter(|row| {
            let matched = row.text.contains(&key)
                || row.proof.courses.iter().any(|c| compact(c).contains(&key));
            if signatures.is_empty() {
                key.encode_utf16().count() >= 2 && matched
            } else {
                row.proof.signatures == signatures && (key.is_empty() || matched)
            }
        })
        .map(|row| row.item)
        .collect()
}

pub(crate) fn submission_question(
    inbox: &mut Inbox,
    raw: &str,
    now: i64,
) -> Result<Option<Draft>, String> {
    let Some(names) = terms(raw) else {
        return Ok(None);
    };
    let cutoff = day(now)
        .and_then(|d| d.checked_sub_months(Months::new(4)))
        .ok_or("无法核对近期作业时间。")?;
    let candidates = inbox
        .items
        .iter()
        .filter(|item| {
            item.kind == "HOMEWORK"
                && !item.sample
                && actions::visible(item)
                && day(item.updated.max(item.due.unwrap_or_default()))
                    .is_some_and(|date| date >= cutoff)
        })
        .map(|item| {
            let mut text = compact(&item.title);
            if let Some(course) = item.extra.get("course") {
                text.push('\n');
                text.push_str(&compact(course));
            }
            for e in &item.evidence {
                if e.approximate {
                    continue;
                }
                if let Some(course) = e.extra.get("course") {
                    text.push('\n');
                    text.push_str(&compact(course));
                }
                if e.channel == "CHAOXING" {
                    text.push('\n');
                    text.push_str(&compact(&e.origin));
                }
            }
            Homework {
                item,
                text,
                proof: easyddl_ingest::describe(item, inbox),
            }
        })
        .collect::<Vec<_>>();
    let mut results = Vec::new();
    let mut seen = HashSet::new();
    for name in &names {
        let mut remaining = name.trim();
        while !remaining.is_empty() {
            let full = find(remaining, &candidates);
            let mut split = None;
            if full.is_empty() {
                for (at, word) in remaining
                    .char_indices()
                    .filter(|(i, c)| *i > 0 && matches!(c, '和' | '与' | '及'))
                {
                    if at + word.len_utf8() >= remaining.len() {
                        continue;
                    }
                    let prefix = &remaining[..at];
                    let matched = find(prefix, &candidates);
                    if !matched.is_empty() || (split.is_none() && word == '和') {
                        split = Some((prefix, matched, &remaining[at + word.len_utf8()..]));
                    }
                }
            }
            let (term, options, rest) = split.unwrap_or((remaining, full, ""));
            if seen.insert(course(term)) {
                results.push((term.trim().to_string(), options));
            }
            if results.len() > 8 {
                return Err("一次最多核对八个作业名称。".into());
            }
            remaining = rest.trim();
        }
    }
    if results.len() == 1 && results[0].1.len() == 1 {
        let target = memory::checked_ref(inbox, results[0].1[0].id)?;
        return answer(inbox, &Entry::from(target), vec![Field::Submission], now).map(Some);
    }
    let mut draft = Draft::answer("作业提交状态");
    let mut chosen = HashSet::new();
    for (name, options) in results {
        draft.reply.text.push_str(&format!("\n\n「{name}」"));
        match options.as_slice() {
            [] => draft.reply.text.push_str("暂无能匹配的作业"),
            [one] => draft.reply.text.push_str(&format!(
                "{}\n{}",
                one_line(&one.title, 90),
                submission(one)
            )),
            _ => {
                draft.reply.kind = ReplyKind::Choice;
                draft.reply.text.push_str(&format!(
                    "匹配到 {} 份作业，请选择要核对的一份。",
                    options.len()
                ));
            }
        }
        for item in options {
            let Some(reference) = actions::item_ref(inbox, item.id) else {
                continue;
            };
            if !chosen.insert(item.id) {
                continue;
            }
            draft.reply.ids.push(item.id);
            draft = draft.with(
                one_line(&item.title, 32),
                ActionKind::Select,
                Op::Discussion(Entry::from(reference), vec![Field::Submission]),
            );
        }
    }
    Ok(Some(
        draft
            .host("重新核对课程作业", Effect::Recheck("UCAS".into()))
            .page(0),
    ))
}
