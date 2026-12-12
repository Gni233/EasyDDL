//! Local fallback for common lecture date questions. The model can also
//! supply explicit ISO bounds, validated in intent::request.
use crate::pattern;
use chrono::{Datelike, Months, NaiveDate, TimeDelta};

type Bounds = (Option<NaiveDate>, Option<NaiveDate>);

fn days(date: NaiveDate, delta: i64) -> Option<NaiveDate> {
    date.checked_add_signed(TimeDelta::try_days(delta)?)
}

fn single(text: &str, date: NaiveDate) -> Bounds {
    if pattern!(r"以前|之前|截至|截止到|不晚于|到.*为止").is_match(text) {
        (None, Some(date))
    } else if pattern!(r"以后|之后|日起|号起|从.*(?:起|开始)").is_match(text) {
        (Some(date), None)
    } else {
        (Some(date), Some(date))
    }
}

fn absolute(caps: &regex::Captures<'_>, reference: NaiveDate, later: bool) -> Option<NaiveDate> {
    let month: u32 = caps.get(2)?.as_str().parse().ok()?;
    let day: u32 = caps
        .get(3)
        .map_or("1", |value| value.as_str())
        .parse()
        .ok()?;
    let year = if let Some(c) = caps.get(1) {
        c.as_str().parse().ok()?
    } else if later && reference.month() == 12 && month == 1 {
        reference.year() + 1
    } else {
        reference.year()
    };
    NaiveDate::from_ymd_opt(year, month, day)
}

fn span(start: NaiveDate, end: NaiveDate) -> Option<Bounds> {
    (start <= end).then_some((Some(start), Some(end)))
}

fn joined(start: NaiveDate, end: NaiveDate, separator: &str) -> Option<Bounds> {
    // The tool accepts one inclusive range. Never widen "周一和周五" to
    // include Tuesday through Thursday, particularly on an import request.
    if !pattern!(r"^(?:到|直至|至|~|—|–|-+)$").is_match(separator)
        && end.signed_duration_since(start).num_days() > 1
    {
        return None;
    }
    span(start, end)
}

fn month_end(date: NaiveDate) -> Option<NaiveDate> {
    date.checked_add_months(Months::new(1))?.pred_opt()
}

fn relative_day(text: &str, today: NaiveDate) -> Option<NaiveDate> {
    days(
        today,
        match text {
            "前天" => -2,
            "昨天" | "昨日" => -1,
            "今天" | "今日" | "今晚" | "今早" => 0,
            "明天" | "明日" | "明晚" | "明早" => 1,
            "后天" => 2,
            "大后天" => 3,
            _ => return None,
        },
    )
}

fn week_start(today: NaiveDate, name: &str) -> Option<NaiveDate> {
    let shift = match name {
        "上" | "上个" => -7,
        "下" | "下个" => 7,
        "下下" | "下下个" => 14,
        _ => 0,
    };
    days(
        today,
        shift - i64::from(today.weekday().num_days_from_monday()),
    )
}

fn weekday(monday: NaiveDate, name: &str) -> Option<NaiveDate> {
    let number = "一二三四五六日".chars().position(|s| name.starts_with(s));
    days(monday, if name == "天" { 6 } else { number? as i64 })
}

pub(super) fn bounds(text: &str, today: NaiveDate) -> Option<Bounds> {
    let mut dates = pattern!(r"(?:(20[0-9]{2})[-/年])?([0-9]{1,2})[-/月]([0-9]{1,2})[日号]?")
        .captures_iter(text);
    if let Some(first) = dates.next() {
        let start = absolute(&first, today, false)?;
        if let Some(next) = dates.next() {
            if dates.next().is_some() {
                return None;
            }
            return joined(
                start,
                absolute(&next, start, true)?,
                &text[first.get(0)?.end()..next.get(0)?.start()],
            );
        }
        if let Some(day) = pattern!(r"^(到|至|~|—|–|-+|和|及|、|,)([0-9]{1,2})[日号]")
            .captures(&text[first.get(0)?.end()..])
        {
            return joined(
                start,
                start.with_day(day.get(2)?.as_str().parse().ok()?)?,
                day.get(1)?.as_str(),
            );
        }
        return Some(single(text, start));
    }

    let mut months = pattern!(r"(?:(20[0-9]{2})年)?([0-9]{1,2})月").captures_iter(text);
    if let Some(first) = months.next() {
        let start = absolute(&first, today, false)?;
        if let Some(last) = months.next() {
            let separator = &text[first.get(0)?.end()..last.get(0)?.start()];
            let later = absolute(&last, start, true)?;
            joined(month_end(start)?, later, separator)?;
            return span(start, month_end(later)?);
        }
        return span(start, month_end(start)?);
    }

    let mut relative =
        pattern!(r"大后天|后天|前天|昨天|昨日|今天|今日|今晚|今早|明天|明日|明晚|明早")
            .find_iter(text);
    if let Some(first) = relative.next() {
        let start = relative_day(first.as_str(), today)?;
        if let Some(next) = relative.next() {
            return joined(
                start,
                relative_day(next.as_str(), today)?,
                &text[first.end()..next.start()],
            );
        }
        return Some(single(text, start));
    }

    if let Some(length) = pattern!(r"(?:未来|接下来|近)([0-9]{1,3}|[一两二三四五六七八九十])天")
        .captures(text)
        .and_then(|c| c.get(1))
    {
        let count = match length.as_str() {
            "两" => 2,
            value => value.parse::<i64>().ok().or_else(|| {
                "一二三四五六七八九十"
                    .chars()
                    .position(|ch| value.starts_with(ch))
                    .map(|i| i as i64 + 1)
            })?,
        };
        return span(today, days(today, count - 1)?);
    }
    if pattern!(r"(?:未来|接下来|近)一周").is_match(text) {
        return span(today, days(today, 6)?);
    }

    let mut weeks =
        pattern!(r"(下下个?|下个?|上个?|这(?:个)?|本)?(?:周|星期)([一二三四五六日天末])?")
            .captures_iter(text);
    if let Some(first) = weeks.next() {
        let shift = first.get(1).map_or("", |s| s.as_str());
        let monday = week_start(today, shift)?;
        match first.get(2).map(|s| s.as_str()) {
            Some("末") => return span(days(monday, 5)?, days(monday, 6)?),
            Some(start) => {
                let start = weekday(monday, start)?;
                if let Some(next) = weeks.next() {
                    let later = week_start(today, next.get(1).map_or(shift, |s| s.as_str()))?;
                    return joined(
                        start,
                        weekday(later, next.get(2)?.as_str())?,
                        &text[first.get(0)?.end()..next.get(0)?.start()],
                    );
                }
                return Some(single(text, start));
            }
            None if !shift.is_empty() => return span(monday, days(monday, 6)?),
            _ => {}
        }
    }

    if let Some(month) = pattern!(r"(?:这|本|上|下)个?月").find(text) {
        let current = today.with_day(1)?;
        let first = if month.as_str().starts_with('上') {
            current.checked_sub_months(Months::new(1))?
        } else if month.as_str().starts_with('下') {
            current.checked_add_months(Months::new(1))?
        } else {
            current
        };
        return span(first, month_end(first)?);
    }
    Some((None, None))
}
