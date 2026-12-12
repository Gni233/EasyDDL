//! Interpret only explicit publisher statements. A date-only announcement is
//! useful evidence but is not a clock, and several conflicting dates are not
//! permission to move a previously established deadline.
use crate::time::Zone;
use chrono::Datelike;
use easyddl_dates::{deadline, from_time, timing_value, Date};
use easyddl_ingest::Candidate;
use easyddl_rules::normalize;
use regex::Regex;

const NUMBER: &str = r"(?:(?:[一二三四五六七八九十0-9]+[.、)]|\([一二三四五六七八九十0-9]+\))\s*)?";
const PREVIOUS: &str = r"^(?:原定的?|原来的?|原|旧的?|之前的?|此前的?)";
const EVENT: &str = r"(?:报名|登记|注册|申报|申请)";
const COLLECTION: &str = r"(?:(?:(?:资料|材料|文件|讲义|指南|手册|文档)的?)?(?:领取|下载|取件)|(?:申请)?材料的?(?:提交|上传)|(?:业务)?办理|(?:意见)?反馈)";
const BOUND: &str = r"(?:截止(?:时间|日期|时刻|日)?|截至|期限)";
const UNCERTAIN: &str = r"暂定|待定|预计|拟于|以.{0,10}(?:另行通知|为准)|示例";
const UPDATE: &str = r"(?:(?:更新|最新通知|重要通知|活动变更):\s*)?";
const THIS_EVENT: &str =
    r"(?:本次|本场|此次)(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)";

fn date_expression() -> &'static Regex {
    re!(
        r"(?:[0-9]{4}[ \t]*[年./-][ \t]*)?[0-9]{1,2}[ \t]*[月./-][ \t]*[0-9]{1,2}[ \t]*[日号]?|(?:[上下本这])?(?:周|星期)[一二三四五六日天]|今天|今晚|明天|明晚|后天"
    )
}
fn event_label() -> &'static Regex {
    re!(&format!(
        r"^{NUMBER}(?:新的?|调整后的)?{EVENT}(?:时间|截止(?:时间|日期|日)?|截至|期限)"
    ))
}
fn field_label(event: bool) -> &'static Regex {
    if event {
        re!(&format!(
            r"^{NUMBER}(?:(?:新的?|调整后的)?{EVENT}的?{BOUND}|(?:新的?|调整后的){BOUND})"
        ))
    } else {
        re!(&format!(
            r"^{NUMBER}(?:(?:新的?|调整后的)?{COLLECTION}的?{BOUND}|(?:新的?|调整后的){BOUND})"
        ))
    }
}
fn previous(event: bool) -> &'static Regex {
    if event {
        re!(&format!(r"{PREVIOUS}{EVENT}(?:时间|截止|截至|期限)"))
    } else {
        re!(&format!(r"{PREVIOUS}{COLLECTION}"))
    }
}
fn label_only(text: &str) -> bool {
    text.trim_matches(|ch: char| ch == ':' || ch.is_whitespace())
        .is_empty()
}
fn clauses(text: &str) -> impl Iterator<Item = &str> {
    text.split(['\r', '\n', '。', '；', ';', ',', '，'])
        .map(str::trim)
        .filter(|s| !s.is_empty())
}
fn bound(clause: &str) -> bool {
    re!(r"截止(?:时间|日期)?|截至|最晚|之前|以前|前|之内")
        .find_iter(clause)
        .any(|m| {
            let tail = &clause[m.end()..];
            !((m.as_str() == "前" && tail.starts_with(['往', '期']))
                || (m.as_str().starts_with("截止")
                    && (tail.starts_with('后')
                        || tail.starts_with("以后")
                        || tail.starts_with("之后"))))
        })
}
fn expand_year(value: &str, observed: i64) -> String {
    let Some(day) = Zone::System.day(observed) else {
        return value.into();
    };
    let century = day.year().div_euclid(100) * 100;
    re!(r"(^|[^0-9])([0-9]{2})年(\s*[0-9]{1,2}月)")
        .replace_all(value, |c: &regex::Captures<'_>| {
            format!(
                "{}{}年{}",
                &c[1],
                century + c[2].parse::<i32>().unwrap_or_default(),
                &c[3]
            )
        })
        .into_owned()
}

fn labelled(text: &str, observed: i64, event: bool) -> Result<Option<Date>, ()> {
    let mut result: Option<Date> = None;
    let mut carried = false;
    for clause in clauses(text) {
        let marker = field_label(event).find(clause);
        let value = marker.map_or(clause, |m| clause[m.end()..].trim());
        let relevant = marker.is_some() || carried;
        carried = marker.is_some() && label_only(value);
        if !relevant
            || previous(event).is_match(clause)
            || re!(UNCERTAIN).is_match(clause)
            || value.starts_with('后') && !value.starts_with("后天")
            || value.starts_with("之后")
            || value.starts_with("以后")
            || value.contains('?')
            || !date_expression().is_match(value)
        {
            continue;
        }
        let time =
            re!(r"^[:=\s]*(?:调整为|延期至|延后至|推迟至|改为|改至|不晚于|不迟于|为|是|至|到)?\s*")
                .replace(value, "");
        let time = re!(r"\s*(?:为止|以前|之前|前|止)$").replace(&time, "");
        let cleaned=re!(r"\s*\((?:(?:周|星期)[一二三四五六日天]|具体的?(?:时刻|时间)将?(?:另行(?:通知|公布)|待确认))\)").replace_all(&time,"");
        let expanded = expand_year(&cleaned, observed);
        let date = timing_value(&expanded, observed)
            .or_else(|| {
                if event && !time.starts_with('原') {
                    deadline(&expanded, observed).and_then(|v| from_time(v, false))
                } else {
                    None
                }
            })
            .ok_or(())?;
        if result.is_some_and(|old| !old.compatible(date)) {
            return Err(());
        }
        if result.is_none_or(|old| old.time.is_none()) {
            result = Some(date)
        }
    }
    Ok(result)
}

fn retained(text: &str, observed: i64, event: bool, stated_day: bool) -> Option<String> {
    let unchanged = if event {
        re!(&format!(
            r"^(?:原定的?|此前公布的|已公布的)?(?:{EVENT}的?)?截止日期(?:保持)?不变$"
        ))
    } else {
        re!(&format!(
            r"^(?:原定的?|此前公布的|已公布的)?(?:{COLLECTION}的?)?截止日期(?:保持)?不变$"
        ))
    };
    let clock = if event {
        re!(&format!(
            r"^(?:新的?|具体的?)?(?:{EVENT}的?)?(?:截止(?:时刻|时间)|时刻)\s*(?:[:=]|为|是)?\s*(.+)$"
        ))
    } else {
        re!(&format!(
            r"^(?:新的?|具体的?)?(?:{COLLECTION}的?)?(?:截止(?:时刻|时间)|时刻)\s*(?:[:=]|为|是)?\s*(.+)$"
        ))
    };
    let mut keeps = stated_day;
    let mut value = None;
    let mut time = None;
    for clause in clauses(text) {
        keeps |= unchanged.is_match(clause);
        let Some(c) = clock.captures(clause) else {
            continue;
        };
        let raw = &c[1];
        if date_expression().is_match(raw)
            || !re!(r"^(?:[0-9零〇一二两三四五六七八九十]|上午|中午|下午|晚上|凌晨|晚)")
                .is_match(raw)
        {
            continue;
        }
        let millis = timing_value(&format!("2000-01-01 {raw}"), observed)?.exact_time()?;
        if time.is_some_and(|old| old != millis) {
            return None;
        }
        time = Some(millis);
        value = Some(raw.to_owned());
    }
    if keeps {
        value
    } else {
        None
    }
}

fn pending_pattern(action: &str, optional: bool) -> String {
    let opt = if optional { "?" } else { "" };
    format!(
        r"^{UPDATE}(?:原定?的?)?{action}(?:的?截止(?:时间|日期|时刻)?){opt}(?:已|现已|因故)?(?:延期|推迟|延后|取消|作废|失效)\s*[,。;\n]+\s*(?:新的?|具体的?)?(?:(?:{action})?截止(?:时间|日期|时刻)?|时间|日期)(?:将|会)?(?:另行(?:通知|公布)|待(?:公布|通知))(?:$|[。!])"
    )
}
fn pending(lines: &[&str], index: usize, event: bool) -> bool {
    let marker = if event {
        re!(&pending_pattern("(?:报名|登记)", true))
    } else {
        re!(&pending_pattern(COLLECTION, false))
    };
    marker.is_match(lines[index])
        || lines
            .get(index + 1)
            .is_some_and(|next| marker.is_match(&format!("{}\n{next}", lines[index])))
}

fn current_event_time(body: &str) -> bool {
    let mut carry = false;
    for clause in clauses(body) {
        let label = field_label(true)
            .find(clause)
            .or_else(|| event_label().find(clause));
        let relevant = carry || label.is_some() || re!(EVENT).is_match(clause) && bound(clause);
        carry = label.is_some_and(|m| label_only(&clause[m.end()..]));
        if !previous(true).is_match(clause)
            && !re!(UNCERTAIN).is_match(clause)
            && relevant
            && date_expression().is_match(clause)
        {
            return true;
        }
    }
    false
}

fn event_status(body: &str) -> Option<&'static str> {
    let (mut cancelled, mut reopened, mut withdrawn) = (false, false, false);
    let lines = body.lines().map(str::trim).collect::<Vec<_>>();
    for (index, line) in lines.iter().enumerate() {
        if re!(UNCERTAIN).is_match(line)||re!(r"请问|我想问|问一下|有人知道|是否(?:已经|还可以|能)?报名|还能报名吗|怎么报名|如何取消报名|\?").is_match(line){continue}
        cancelled |= re!(&format!(
            r"^{UPDATE}{THIS_EVENT}(?:已|已经|现已|将|决定)?取消(?:举办|举行)?(?:$|[。!,;\s])"
        ))
        .is_match(line);
        reopened|=re!(&format!(r"^{UPDATE}(?:{THIS_EVENT}\s*)?(?:恢复报名|重新开放报名|报名(?:已|现已)?(?:重新开放|恢复))(?:$|[。!,;\s])")).is_match(line);
        withdrawn |= pending(&lines, index, true);
    }
    if cancelled && reopened || withdrawn && (cancelled || reopened || current_event_time(body)) {
        return None;
    }
    Some(if withdrawn {
        "DEADLINE_PENDING"
    } else if cancelled {
        "CANCELLED"
    } else if reopened {
        "REOPENED"
    } else {
        "OPEN"
    })
}

fn cutoff(body: &str, event: bool, observed: i64) -> Option<i64> {
    let marker = if event {
        event_label()
    } else {
        re!(&format!(
            r"^{NUMBER}(?:作业|提交|上传|交作业)(?:时间|截止(?:时间|日期)?|截至|期限)"
        ))
    };
    let action = if event {
        re!(EVENT)
    } else {
        re!(r"作业|提交|交(?:齐|上|至)?|上传")
    };
    let mut carried = false;
    let mut result = None;
    for clause in clauses(body) {
        if event && previous(true).is_match(clause) {
            carried = false;
            continue;
        }
        let label = marker.find(clause);
        let after = label.map(|m| clause[m.end()..].trim()).unwrap_or_default();
        let relevant = carried || label.is_some() || action.is_match(clause);
        carried = label.is_some() && label_only(after);
        if carried
            || after.starts_with('后')
            || after.starts_with("之后")
            || after.starts_with("以后")
            || re!(UNCERTAIN).is_match(clause)
        {
            continue;
        }
        let due_label =
            label.is_some_and(|m| m.as_str().contains("截止") || m.as_str().contains("截至"));
        if !(due_label || relevant && bound(clause)) {
            continue;
        }
        let Some(time) = deadline(&expand_year(clause, observed), observed) else {
            continue;
        };
        if result.is_some_and(|old| old != time) {
            return None;
        }
        result = Some(time);
    }
    result
}

#[derive(Debug)]
pub(super) struct Decision {
    pub due: Option<i64>,
    pub day: Option<String>,
    pub clock: Option<String>,
    pub status: &'static str,
    pub authoritative: bool,
    pub revised: bool,
}

pub(super) fn read(
    original: &str,
    base: &Candidate,
    edition: i64,
    revision: bool,
    has_reference: bool,
    topic: bool,
    continued: bool,
) -> Decision {
    let body = normalize(original);
    let event = !topic && base.kind == "EVENT";
    let generic = topic || base.kind == "REFERENCE";
    let field = if event || generic {
        labelled(&body, edition, event)
    } else {
        Ok(None)
    };
    let mut status = if event {
        event_status(&body)
    } else if generic {
        let lines = body.lines().map(str::trim).collect::<Vec<_>>();
        if (0..lines.len()).any(|i| pending(&lines, i, false)) {
            if field == Ok(None) {
                Some("DEADLINE_PENDING")
            } else {
                None
            }
        } else {
            Some("OPEN")
        }
    } else {
        Some("OPEN")
    };
    if field.is_err() && status != Some("CANCELLED") {
        status = None
    }
    let date = field.unwrap_or_default();
    let day_only = date.is_some_and(|d| d.time.is_none());
    let clock = if (event || generic) && (date.is_none() || day_only) && status == Some("OPEN") {
        retained(&body, edition, event, day_only)
    } else {
        None
    };
    let revised = revision
        && (event || generic)
        && status.is_some()
        && (!generic || status == Some("DEADLINE_PENDING") || date.is_some() || clock.is_some());
    let initial = !revised
        && event
        && day_only
        && clock.is_none()
        && status == Some("OPEN")
        && !base.is_change
        && has_reference;
    let authoritative = revised || initial;
    let mut day = None;
    let mut due = None;
    if status.is_some() && status != Some("DEADLINE_PENDING") {
        if let Some(value) = date {
            due = if let Some(clock) = &clock {
                deadline(&format!("{} {clock}", value.day), edition)
            } else {
                value.exact_time()
            };
            if authoritative && due.is_none() && status != Some("CANCELLED") {
                day = Some(value.day.to_string())
            }
        } else if generic {
            if topic && clock.is_none() {
                due = easyddl_dates::topic_time(original, edition).or_else(|| {
                    if base.kind == "EVENT" {
                        cutoff(&body, true, edition)
                    } else {
                        None
                    }
                });
            }
        } else if clock.is_none() {
            due = cutoff(&body, event, edition)
        }
        if !generic && !revised && due.is_none() {
            due = base.due
        }
    }
    if continued && !revised {
        due = None
    }
    Decision {
        due,
        day,
        clock: if revised && date.is_none() {
            clock
        } else {
            None
        },
        status: if revised {
            status.unwrap_or("OPEN")
        } else {
            "OPEN"
        },
        authoritative,
        revised,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    const WHEN: i64 = 1_796_169_600_000;
    fn parse(kind: &str, body: &str, revised: bool) -> Decision {
        read(
            body,
            &Candidate {
                kind: kind.into(),
                ..Candidate::default()
            },
            WHEN,
            revised,
            true,
            false,
            false,
        )
    }
    #[test]
    fn no_registration_deadline_invented_from_meeting_time() {
        let event = parse(
            "EVENT",
            "时间：2026-12-10 17:00\n会议时间：2026-12-10 18:00\n签到 16:30",
            false,
        );
        assert!(event.due.is_none());
        let day = parse(
            "EVENT",
            "（二）报名截止日\n2026-12-05\n会议时间：2026-12-05 09:00",
            false,
        );
        assert_eq!(day.day.as_deref(), Some("2026-12-05"));
        assert!(day.authoritative && day.due.is_none());
        let mixed = parse(
            "EVENT",
            "原报名截止 2026-12-05 10:00\n新报名截止：2026-12-06 16:30",
            true,
        );
        assert_eq!(mixed.due, deadline("2026-12-06 16:30", WHEN));
        assert!(mixed.due.is_some() && mixed.revised);
        let conflict = parse(
            "EVENT",
            "报名截止 2026-12-05 10:00\n报名截止 2026-12-05 19:00",
            true,
        );
        assert!(conflict.due.is_none() && !conflict.revised);
    }
    #[test]
    fn changes_require_dated_unambiguous_evidence() {
        for (raw, status) in [
            ("本次活动已取消。", "CANCELLED"),
            ("报名已重新开放！", "REOPENED"),
            ("报名延期，新的截止时间另行公布。", "DEADLINE_PENDING"),
        ] {
            assert_eq!(parse("EVENT", raw, true).status, status, "{raw}");
            assert_eq!(parse("EVENT", raw, false).status, "OPEN");
        }
        for raw in [
            "是否本次活动已取消？",
            "本次活动取消方式另行公布",
            "本次活动已取消。\n报名已重新开放！",
            "报名延期，新的截止时间另行公布。\n报名截止 2026-12-05 19:00",
        ] {
            assert_eq!(parse("EVENT", raw, true).status, "OPEN", "{raw}");
        }
        let pending = parse(
            "REFERENCE",
            "材料提交截止时间已延期。\n具体时间另行通知。",
            true,
        );
        assert_eq!(pending.status, "DEADLINE_PENDING");
        let keep = parse(
            "EVENT",
            "报名截止日期保持不变。\n新的截止时刻为 18:30。",
            true,
        );
        assert_eq!(keep.clock.as_deref(), Some("18:30"));
        assert!(parse("EVENT", "新的截止时刻为 18:30。", true)
            .clock
            .is_none());
    }
}
