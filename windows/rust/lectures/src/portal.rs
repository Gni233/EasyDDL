use crate::{
    html::{tables, Cell},
    intent::third,
    lectures, normalize, pattern, timestamp,
    timetable::Week,
    Availability, Preview, Request, Row,
};
use chrono::{NaiveDate, NaiveDateTime, NaiveTime};
use easyddl_domain::{Evidence, Input};
use regex::Regex;
use scraper::Html;
use std::collections::HashSet;

/// Ephemeral official tables. A listing-only query never uses the timetable.
#[derive(Clone, Default, PartialEq, Eq)]
pub struct Page {
    pub schedule: String,
    pub lectures: String,
}

struct Columns {
    title: usize,
    start: usize,
    day: Option<usize>,
    end: Option<usize>,
    location: Option<usize>,
    status: Option<usize>,
}

impl Columns {
    fn identify(cells: &[Cell]) -> Option<Self> {
        if cells.len() < 2 || cells.iter().any(|cell| cell.ambiguous) {
            return None;
        }
        let labels: Vec<_> = cells
            .iter()
            .map(|c| normalize(&c.text).replace(' ', ""))
            .collect();
        let column = |pattern: &Regex| labels.iter().position(|text| pattern.is_match(text));
        let title = column(pattern!(
            r"^(?:(?:讲座|报告)?(?:名称|题[目名]|标题)|讲座内容)$"
        ))
        .or_else(|| column(pattern!(r"^(?:讲座|报告)?(?:主题|专题)$")))?;
        let day = column(pattern!(
            r"^(?:讲座|报告|开讲|活动|举办|开课|上课)?(?:开始|起止)?日期$"
        ));
        let start = column(pattern!(
            r"^(?:讲座|报告|开讲|活动|举办|开课|上课)?(?:开始|起止)?时间$"
        ))
        .or(day)?;
        Some(Self {
            title,
            start,
            day: day.filter(|day| *day != start),
            end: column(pattern!(r"^(?:讲座|报告|活动)?结束时间$")),
            location: column(pattern!(
                r"^(?:讲座|报告|活动|举办)?(?:地点|地?址|场地|教室)$"
            )),
            status: column(pattern!(r"^(?:讲座|报告|活动)?(?:状态|情况)$")),
        })
    }
}

fn cell(cells: &[Cell], column: Option<usize>) -> &str {
    column
        .and_then(|i| cells.get(i))
        .map_or("", |cell| cell.text.as_str())
}

fn parse_time(text: &str, fallback: Option<NaiveDate>) -> Option<(NaiveDateTime, usize)> {
    let day = match pattern!(
        r"(?:^|[^0-9])(20[0-9]{2})\s*[-/年]\s*([0-9]{1,2})\s*[-/月]\s*([0-9]{1,2})(?:$|[^0-9])"
    )
    .captures(text)
    {
        Some(date) => NaiveDate::from_ymd_opt(
            date.get(1)?.as_str().parse().ok()?,
            date.get(2)?.as_str().parse().ok()?,
            date.get(3)?.as_str().parse().ok()?,
        )?,
        None => fallback?,
    };
    let clock = pattern!(r"(?:^|[^0-9])([0-9]{1,2}):([0-9]{2})(?:$|[^0-9])").captures(text)?;
    let minute = clock.get(2)?;
    let time = NaiveTime::from_hms_opt(
        clock.get(1)?.as_str().parse().ok()?,
        minute.as_str().parse().ok()?,
        0,
    )?;
    Some((day.and_time(time), minute.end()))
}

fn times(shown: &str, separate: &str) -> (Option<NaiveDateTime>, Option<NaiveDateTime>) {
    let text = normalize(shown);
    let Some((start, end_of_clock)) = parse_time(&text, None) else {
        return (None, None);
    };
    let remaining = &text[end_of_clock..];
    let separate = normalize(separate);
    let end_text = if !separate.is_empty() {
        Some(separate.as_str())
    } else {
        pattern!(r"^(?::00)?\s*(?:~|至|到|–|—|−|-+)\s*(.+)$")
            .captures(remaining)
            .and_then(|parts| parts.get(1).map(|c| c.as_str()))
    };
    let end = end_text
        .filter(|value| !pattern!(r"次日|次天|翌日|第二天").is_match(value))
        .and_then(|value| {
            let (end, pos) = parse_time(value, Some(start.date()))?;
            // Several sessions in one cell do not prove availability for
            // the entire listing. Retain it for manual verification.
            (!pattern!(r"[0-9]{1,2}:[0-9]{2}").is_match(&value[pos..])).then_some(end)
        });
    (Some(start), end)
}

struct Lecture {
    title: String,
    start: Option<NaiveDateTime>,
    end: Option<NaiveDateTime>,
    shown_time: String,
    location: String,
    detail: String,
    closed: bool,
}

impl Lecture {
    fn parse(
        columns: &Columns,
        cells: &[Cell],
        request: &Request,
        keyword: &str,
        now: i64,
    ) -> Option<Self> {
        let title = cells.get(columns.title)?.text.as_str();
        let time = cells.get(columns.start)?.text.as_str();
        if title.is_empty() || cells.iter().any(|cell| cell.ambiguous) {
            return None;
        }
        let detail = cells
            .iter()
            .map(|cell| cell.text.as_str())
            .filter(|text| !text.is_empty())
            .collect::<Vec<_>>()
            .join(" ");
        if (request.series == "science_iii" && !third(&detail))
            || (!keyword.is_empty() && !normalize(&detail).contains(keyword))
        {
            return None;
        }
        let date = cell(cells, columns.day);
        let shown_time = if date.is_empty() {
            time.to_owned()
        } else {
            format!("{date} {time}")
        };
        let (start, end) = times(&shown_time, cell(cells, columns.end));
        if request.from.is_some() || request.through.is_some() {
            let day = start?.date();
            if request.from.is_some_and(|from| day < from)
                || request.through.is_some_and(|through| day > through)
            {
                return None;
            }
        } else if start.is_some_and(|start| timestamp(start) < now) {
            return None;
        }
        let status = cell(cells, columns.status);
        let closed = pattern!(r"已取消|已结束|已停开|改期|延期|^取消$|^停办$").is_match(status)
            || pattern!(r"[\[【(（](?:已?取消|已?改期|已?延期)[\]】)）]").is_match(title)
            || start.is_some_and(|start| timestamp(start) < now);
        Some(Self {
            title: title.to_owned(),
            start,
            end,
            shown_time,
            location: cell(cells, columns.location).to_owned(),
            detail,
            closed,
        })
    }

    fn timing(&self) -> String {
        let Some(start) = self.start else {
            return if self.shown_time.is_empty() {
                "时间待公布".into()
            } else {
                self.shown_time.clone()
            };
        };
        let mut value = start.format("%-m月%-d日 %H:%M").to_string();
        if let Some(end) = self.end {
            let format = if end.date() == start.date() {
                "–%H:%M"
            } else {
                "–%-m月%-d日 %H:%M"
            };
            value.push_str(&end.format(format).to_string());
        }
        value
    }

    fn availability(&self, request: &Request, week: Option<&Week>) -> Availability {
        if self.closed {
            return Availability::Closed;
        }
        if !request.check_schedule {
            return Availability::Unchecked;
        }
        let (Some(start), Some(end), Some(week)) = (self.start, self.end, week) else {
            return Availability::Unverified;
        };
        if end.date() != start.date() || end <= start {
            Availability::Unverified
        } else if week.possible_conflict(start, end) {
            Availability::PossibleConflict
        } else {
            Availability::Free
        }
    }

    fn input(&self, request: &Request) -> Option<Input> {
        let start = self.start?;
        let end = self.end?;
        let at = timestamp(start);
        let origin = if request.humanities() {
            "国科大 · 人文讲座"
        } else if request.series == "science_iii" || third(&self.detail) {
            "国科大 · 科沿三"
        } else {
            "国科大 · 科学前沿讲座"
        };
        let link = lectures(request.humanities());
        // Retain the old pasted-message body and blank evidence key so the
        // normal IMPORT digest can match previously captured originals.
        let body = format!(
            "{}\n开始 {}\n结束 {}\n{}\n{link}",
            self.title,
            start.format("%Y-%m-%d %H:%M"),
            end.format("%Y-%m-%d %H:%M"),
            self.detail,
        );
        Some(Input {
            kind: "SCHEDULE".into(),
            title: self.title.clone(),
            due: Some(at),
            evidence: Evidence {
                channel: "IMPORT".into(),
                origin: origin.into(),
                body,
                time: at,
                link: link.into(),
                ..Evidence::default()
            },
            ..Input::default()
        })
    }

    fn into_row(self, availability: Availability) -> Row {
        Row {
            timing: self.timing(),
            title: self.title,
            location: self.location,
            detail: self.detail,
            start: self.start.map(timestamp),
            end: self.end.map(timestamp),
            availability,
        }
    }
}

fn listings(html: &str, request: &Request, now: i64) -> (bool, Vec<Lecture>) {
    let mut recognized = false;
    let mut items = Vec::new();
    let mut seen = HashSet::new();
    let keyword = normalize(&request.keyword);
    for rows in tables(&Html::parse_fragment(html)) {
        let mut columns = None;
        for cells in rows {
            if let Some(header) = Columns::identify(&cells) {
                columns = Some(header);
                recognized = true;
                continue;
            }
            if let Some(item) = columns
                .as_ref()
                .and_then(|columns| Lecture::parse(columns, &cells, request, &keyword, now))
            {
                if seen.insert((item.title.clone(), item.shown_time.clone())) {
                    items.push(item);
                }
            }
        }
    }
    items.sort_by_key(|item| (item.start.is_none(), item.start));
    (recognized, items)
}

/// Parse only tables acquired for this request. A missing, abbreviated or
/// unreadable timetable leaves all candidate lectures unavailable for import.
pub fn preview(page: &Page, request: &Request, now: i64) -> Result<Preview, String> {
    request.validate()?;
    let schedule = if request.check_schedule {
        &page.schedule[..]
    } else {
        ""
    };
    if schedule.len().saturating_add(page.lectures.len()) > 2_175_000 {
        return Err("选课系统返回的页面过大，请稍后重试。".into());
    }
    let week = if schedule.is_empty() {
        None
    } else {
        Week::parse(schedule)
    };
    let (recognized, items) = listings(&page.lectures, request, now);
    let mut rows = Vec::with_capacity(items.len());
    let mut eligible = Vec::new();
    for lecture in items {
        let availability = lecture.availability(request, week.as_ref());
        if request.import_items && availability == Availability::Free {
            if let Some(input) = lecture.input(request) {
                eligible.push((rows.len(), input));
            }
        }
        rows.push(lecture.into_row(availability));
    }
    Ok(Preview::build(
        request,
        week.is_some(),
        recognized,
        rows,
        eligible,
    ))
}
