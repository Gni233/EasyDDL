use super::{from_time, local_at, local_millis, Date};
use chrono::{Datelike, Days, Months, NaiveDate};
pub(crate) use easyddl_rules::normalize;
use regex::Regex;

pub(crate) const CALENDAR: &str =
    r"(?:[0-9]{4}[ \t]*[年./-][ \t]*)?[0-9]{1,2}[ \t]*[月./-][ \t]*[0-9]{1,2}[ \t]*[日号]?";
const NUMBER: &str = r"(?:[0-9]{1,2}|[零〇一二两三四五六七八九十]{1,3})";
const PERIOD: &str = r"(?:凌晨|早上|上午|中午|下午|晚上|晚)";
const WEEKDAY: &str = r"([上下本这])?(?:周|星期)([一二三四五六日天])";
const RELATIVE: &str = r"(?:[上下本这])?(?:周|星期)[一二三四五六日天]|今天|今晚|明天|明晚|后天";

pub(crate) fn date_expression() -> String {
    format!("(?:{CALENDAR}|{RELATIVE})")
}

/// A numeric day and a numeric clock must be separated. Accept "12月1日19:00"
/// and "12/1 19:00" but never infer where to split "12/119:00".
pub(crate) fn date_boundary(text: &str, date: regex::Match<'_>) -> bool {
    !date.as_str().ends_with(|c: char| c.is_ascii_digit())
        || !text[date.end()..].starts_with(|c: char| c.is_ascii_digit())
}

pub(crate) fn clock_expression() -> String {
    format!(
        r"{PERIOD}?[ \t]*(?:[0-9]{{1,2}}:[0-9]{{1,2}}(?::[0-9]{{2}})?|{NUMBER}[点时](?:[ \t]*{NUMBER}[ \t]*分?|半|整)?)"
    )
}

pub(crate) fn optional_clock() -> String {
    format!(r"(?:[ \t]*(?:t[ \t]*)?{})?", clock_expression())
}

pub(crate) fn notice_value() -> String {
    format!("({}{})", date_expression(), optional_clock())
}

pub(crate) fn urls() -> &'static Regex {
    pattern!(r#"(?i)https://[^\s\p{Z}<>“”"，。；、！？]+"#)
}

pub(crate) fn plain(raw: &str) -> String {
    normalize(&urls().replace_all(raw, " "))
}

pub(crate) fn question(text: &str) -> bool {
    pattern!(r"请问|我想问|问一下|怎么(?:办|交|提交|补交)|什么情况|有人知道|还有什么办法|(?:能否|是否|还能|可以).{0,8}补交[吗么？?]").is_match(text)
}

pub(crate) fn unclear(text: &str) -> bool {
    pattern!(r"暂定|待定|可能|预计|是否|如果|示例|原定|原先|原来|此前|先前|之前(?:说|通知|发布|定|要求|公布)").is_match(text)
}

pub(crate) fn clauses(text: &str) -> impl Iterator<Item = &str> {
    text.split(['。', ';', '；', ',', '，', '\r', '\n'])
        .map(str::trim)
        .filter(|s| !s.is_empty())
}

pub(crate) fn number(value: &str) -> Option<u32> {
    if !value.is_empty() && value.bytes().all(|b| b.is_ascii_digit()) {
        return value.parse().ok();
    }
    let digit = |ch| match ch {
        '〇' => Some(0),
        '两' => Some(2),
        _ => "零一二三四五六七八九"
            .chars()
            .position(|d| ch == d)
            .map(|i| i as u32),
    };
    if let Some((high, low)) = value.split_once('十') {
        let part = |s: &str, default| match s.chars().count() {
            0 => Some(default),
            1 => digit(s.chars().next()?),
            _ => None,
        };
        return Some(part(high, 1)? * 10 + part(low, 0)?);
    }
    if value.is_empty() {
        return None;
    }
    value
        .chars()
        .try_fold(0u32, |n, ch| n.checked_mul(10)?.checked_add(digit(ch)?))
}

fn calendar() -> &'static Regex {
    pattern!(r"(?:([0-9]{4})\s*[年/.-]\s*)?([0-9]{1,2})\s*[月/.-]\s*([0-9]{1,2})")
}

pub(crate) fn has_calendar(text: &str) -> bool {
    calendar()
        .find_iter(text)
        .any(|m| !text[m.end()..].starts_with(|ch: char| ch.is_ascii_digit()))
}

pub(crate) fn parse_day(text: &str, observed_ms: i64) -> Option<NaiveDate> {
    let today = local_at(observed_ms)?.date();
    let mut dates = calendar().captures_iter(text).filter(|m| {
        m.get(0)
            .is_some_and(|s| !text[s.end()..].starts_with(|ch: char| ch.is_ascii_digit()))
    });
    if let Some(c) = dates.next() {
        if dates.next().is_some() {
            return None;
        }
        let year = c
            .get(1)
            .map_or(Some(today.year()), |s| s.as_str().parse().ok())?;
        let day = NaiveDate::from_ymd_opt(year, c[2].parse().ok()?, c[3].parse().ok()?)?;
        return if c.get(1).is_none() && day < today.checked_sub_days(Days::new(180))? {
            day.checked_add_months(Months::new(12))
        } else {
            Some(day)
        };
    }
    if text.contains("后天") {
        return today.checked_add_days(Days::new(2));
    }
    if text.contains("明天") || text.contains("明晚") {
        return today.checked_add_days(Days::new(1));
    }
    if text.contains("今天") || text.contains("今晚") {
        return Some(today);
    }
    let mut weeks = pattern!(WEEKDAY).captures_iter(text);
    let week = weeks.next()?;
    if weeks.next().is_some() {
        return None;
    }
    let wanted = "一二三四五六日天"
        .chars()
        .position(|d| week[2].starts_with(d))?
        .min(6) as i64;
    let offset = wanted - i64::from(today.weekday().num_days_from_monday());
    let days = match week.get(1).map(|w| w.as_str()) {
        None => offset.rem_euclid(7),
        Some("上") => offset - 7,
        Some("下") => offset + 7,
        _ => offset,
    };
    today.checked_add_signed(chrono::Duration::days(days))
}

/// Calendar part of a literal, relative day, or weekday anchored to its own observation.
pub fn deadline_day(body: &str, observed_ms: i64) -> Option<NaiveDate> {
    parse_day(&plain(body), observed_ms)
}

fn times() -> &'static Regex {
    pattern!(format!(
        r"({PERIOD})?\s*({NUMBER})(?::([0-9]{{1,2}})(?::([0-9]{{2}}))?|[点时](?:\s*({NUMBER})\s*分?|(半)|整)?)"
    ))
}

fn clock_on(text: &str, day: NaiveDate) -> Option<i64> {
    let mut clocks = times().captures_iter(text);
    let c = clocks.next()?;
    if clocks.next().is_some() {
        return None;
    }
    let trailing = &text[c.get(0)?.end()..];
    if trailing.starts_with(|ch: char| ch.is_ascii_digit() || ch == ':') {
        return None;
    }
    let period = c.get(1).map(|m| m.as_str());
    let mut hour = number(&c[2])?;
    let minute = if c.get(6).is_some() {
        30
    } else {
        c.get(3)
            .or_else(|| c.get(5))
            .map_or(Some(0), |m| number(m.as_str()))?
    };
    let second = c.get(4).map_or(Some(0), |m| number(m.as_str()))?;
    if hour < 12
        && (matches!(period, Some("下午" | "晚上" | "晚")) || period == Some("中午") && hour <= 2)
    {
        hour += 12;
    }
    if hour == 12 && period == Some("凌晨") {
        hour = 0;
    }
    if hour == 24 && minute == 0 && second == 0 && period.is_none() {
        return local_millis(day.succ_opt()?.and_hms_opt(0, 0, 0)?);
    }
    local_millis(day.and_hms_opt(hour, minute, second)?)
}

/// Extract one exact clock from a clause selected by the caller, as in Intake.deadline.
pub fn deadline(body: &str, observed_ms: i64) -> Option<i64> {
    let text = plain(body);
    clock_on(&text, parse_day(&text, observed_ms)?)
}

pub(crate) fn reading(value: &str, observed_ms: i64) -> Option<Date> {
    let value = value.replace('t', " ");
    let day = parse_day(&value, observed_ms)?;
    match clock_on(&value, day) {
        Some(ms) => from_time(ms, false),
        None => Some(Date::date_only(day)),
    }
}

/// Strict field value. A malformed explicit clock must not train a date-only rule.
pub fn timing_value(value: &str, observed_ms: i64) -> Option<Date> {
    let text = normalize(value);
    let captures =
        pattern!(format!(r"^{}({})$", date_expression(), optional_clock())).captures(&text)?;
    let date = reading(&text, observed_ms)?;
    (date.time.is_some() || captures[1].trim().is_empty()).then_some(date)
}

/// Prefer a clock when two compatible observations agree.
pub(crate) fn merge_reading(result: &mut Option<Date>, next: Date) -> bool {
    if result.is_some_and(|old| !old.compatible(next)) {
        return false;
    }
    if result.is_none_or(|old| old.time.is_none()) {
        *result = Some(next);
    }
    true
}

/// General intake helper. Chat callers can use notice_deadline when they must
/// insist on explicit submission wording rather than accept a bare literal.
pub fn evaluate(body: &str, observed_ms: i64) -> Option<Date> {
    let text = plain(body);
    if text.is_empty() || question(&text) || text.contains('?') {
        return None;
    }
    if let Some(date) = timing_value(&text, observed_ms) {
        return Some(date);
    }
    if pattern!(r"报名|登记|注册|申报|申请").is_match(&text) {
        return crate::event_deadline(body, observed_ms);
    }
    if crate::revision_cue(&text) {
        return crate::revision(body, observed_ms);
    }
    if unclear(&text) || crate::combined_notice(body) {
        return None;
    }
    if let Some(date) = crate::notice_deadline(body, observed_ms) {
        return Some(date);
    }
    if pattern!(r"(?:作答|提交|开放)(?:时间|日期)").is_match(&text) {
        return crate::detail_date(&text, observed_ms);
    }
    if let Some(date) = crate::countdown(&text, observed_ms) {
        return Some(date);
    }
    if text.starts_with("剩余") {
        let line = text.strip_suffix("(抓取时)").unwrap_or(&text);
        return crate::countdown(&format!("平台\n{line}(抓取时)"), observed_ms);
    }
    None
}
