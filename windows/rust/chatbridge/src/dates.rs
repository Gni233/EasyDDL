use chrono::{Datelike, Days, NaiveDate, NaiveDateTime};
use regex::Captures;

pub(crate) fn iso(value: &str) -> Option<NaiveDate> {
    if value.len() != 10
        || !value.as_bytes().iter().enumerate().all(|(i, &b)| {
            if i == 4 || i == 7 {
                b == b'-'
            } else {
                b.is_ascii_digit()
            }
        })
    {
        return None;
    }
    NaiveDate::parse_from_str(value, "%Y-%m-%d")
        .ok()
        .filter(|day| day.year() > 0)
}

pub(crate) fn wire_time(when: NaiveDateTime) -> String {
    when.format("%Y-%m-%dT%H:%M").to_string()
}

// A date older than the cutoff is conclusive only in a descending view. Pinned
// records and mixed ordering must not stop pagination.
pub(crate) fn reached_start(
    dates: impl IntoIterator<Item = NaiveDateTime>,
    since: Option<NaiveDate>,
) -> bool {
    let Some(since) = since else { return false };
    let mut last = None;
    for date in dates {
        if last.is_some_and(|prior| prior < date.date()) {
            return false;
        }
        last = Some(date.date());
    }
    last.is_some_and(|day| day < since)
}

fn number(parts: &Captures<'_>, name: &str) -> Option<u32> {
    parts.name(name)?.as_str().parse().ok()
}

fn at(parts: &Captures<'_>, day: NaiveDate) -> Option<(NaiveDateTime, usize)> {
    if day.year() < 1 {
        return None;
    }
    let time = day.and_hms_opt(
        number(parts, "hour").unwrap_or(0),
        number(parts, "minute").unwrap_or(0),
        0,
    )?;
    Some((time, parts.get(0)?.start()))
}

/// Return the timestamp at the end of a client label and its UTF-8 byte offset.
/// The prefix of the same label may be a WeChat sender name.
pub(crate) fn timestamp(label: &str, today: NaiveDate) -> Option<(NaiveDateTime, usize)> {
    let calendar = pattern!(
        r"(?x)
        (?:(?P<year>[0-9]{4})\s*[-/.年]\s*)?
        (?P<month>[0-9]{1,2})\s*[-/.月]\s*(?P<day>[0-9]{1,2})
        (?:(?:\s*[日号]\s*|\s+)(?:(?P<hour>[0-9]{1,2})\s*[:：]\s*(?P<minute>[0-9]{2}))?)?
        \s*\z"
    );
    if let Some(parts) = calendar.captures(label) {
        let before = label[..parts.get(0)?.start()].chars().next_back();
        if !matches!(before, Some('0'..='9' | '/' | '.' | '月')) {
            let month = number(&parts, "month")?;
            let day = number(&parts, "day")?;
            let year = match number(&parts, "year") {
                Some(year) => year as i32,
                None if (month, day) > (today.month(), today.day()) => today.year() - 1,
                None => today.year(),
            };
            let date = NaiveDate::from_ymd_opt(year, month, day)?;
            return if date > today { None } else { at(&parts, date) };
        }
    }
    let relative = pattern!(
        r"(?x)
        (?P<relative>刚\s*刚|今\s*天|昨\s*天|前\s*天|(?:星\s*期|周)\s*[一二三四五六日天])
        \s*(?:(?P<hour>[0-9]{1,2})\s*[:：]\s*(?P<minute>[0-9]{2}))?\s*\z"
    );
    if let Some(parts) = relative.captures(label) {
        let relative: String = parts
            .name("relative")?
            .as_str()
            .split_whitespace()
            .collect();
        let ago = match relative.as_str() {
            "昨天" => 1,
            "前天" => 2,
            "今天" | "刚刚" => 0,
            _ => {
                let last = relative.chars().next_back()?;
                let day = "日一二三四五六天".chars().position(|c| c == last)? as u32 % 7;
                (today.weekday().num_days_from_sunday() + 7 - day) % 7
            }
        };
        return at(&parts, today.checked_sub_days(Days::new(ago.into()))?);
    }
    let clock = pattern!(r"(?P<hour>[0-9]{1,2})\s*[:：]\s*(?P<minute>[0-9]{2})\s*\z");
    let parts = clock.captures(label)?;
    let before = label[..parts.get(0)?.start()].chars().next_back();
    if matches!(before, Some('0'..='9' | ':' | '：')) {
        return None;
    }
    at(&parts, today)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_client_dates_around_year_boundary() {
        let today = iso("2026-01-03").unwrap();
        for (label, expected, prefix) in [
            ("王老师 12月31日 22：15", "2025-12-31T22:15", "王老师 "),
            ("1/2", "2026-01-02T00:00", ""),
            ("课代表前 天10:00", "2026-01-01T10:00", "课代表"),
            ("刚 刚", "2026-01-03T00:00", ""),
            ("星 期 六 8 ： 05", "2026-01-03T08:05", ""),
            ("星期天", "2025-12-28T00:00", ""),
            ("周一 18:19", "2025-12-29T18:19", ""),
            ("助教昨天", "2026-01-02T00:00", "助教"),
            ("今天 09:40", "2026-01-03T09:40", ""),
            ("2024.02.29 8:00", "2024-02-29T08:00", ""),
            ("2025年 3 月 4 号", "2025-03-04T00:00", ""),
            ("值日生19:30  ", "2026-01-03T19:30", "值日生"),
        ] {
            let (when, offset) = timestamp(label, today).unwrap();
            assert_eq!(wire_time(when), expected, "{label}");
            assert_eq!(&label[..offset], prefix);
        }
    }

    #[test]
    fn rejects_malformed_or_future_dates() {
        let today = iso("2026-01-03").unwrap();
        for label in [
            "2026-01-04 12:00",
            "2025-02-29",
            "23:60",
            "24:00",
            "123:00",
            "9:9",
            "10:12:15",
            "刚才",
            "2024-12-12 作业",
            "0000-01-01",
            "99月1号",
        ] {
            assert_eq!(timestamp(label, today), None, "{label}");
        }
        for date in [
            "2025-02-29",
            "2026-1-03",
            "0000-01-03",
            "2026-01-03\n",
            "2026-01- 3",
        ] {
            assert!(iso(date).is_none());
        }
    }

    #[test]
    fn stopping_is_strict_descending_by_day() {
        let today = iso("2026-01-03").unwrap();
        let when = |text| timestamp(text, today).unwrap().0;
        let cutoff = iso("2026-01-02");
        assert!(reached_start(
            [when("今天"), when("昨天"), when("昨天 17:00"), when("前天")],
            cutoff
        ));
        assert!(!reached_start([when("今天"), when("昨天")], cutoff));
        assert!(!reached_start(
            [when("昨天"), when("今天"), when("前天")],
            cutoff
        ));
        assert!(!reached_start([], cutoff));
        assert!(!reached_start([when("前天")], None));
    }
}
