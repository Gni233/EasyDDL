//! Comparison of existing in-memory calendar snapshots. The user-facing
//! lookup always uses the official tables, without asking for file contents.
use easyddl_domain::{Evidence, Input};
use easyddl_feeds::{parse_calendar, Calendar};

const TIMETABLE_ID: &str = "https://sep.ucas.ac.cn/";
const LISTINGS_ID: &str = "https://calendar.ucas.ac.cn/index/monthIndex.do?classificationId=1";

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct CalendarCheck {
    pub free: Vec<Input>,
    pub overlaps: usize,
    pub unverified: usize,
}

impl CalendarCheck {
    pub fn summary(&self) -> String {
        format!(
            "按所提供的课表核对\n可汇入 {} 场 · 撞课 {} 场 · 待核对 {} 场",
            self.free.len(),
            self.overlaps,
            self.unverified
        )
    }

    /// Preserve the same manual schedule evidence as a confirmed portal
    /// import. The calendar feed metadata must not create a subscription.
    pub fn to_import(&self, humanities: bool) -> Vec<Input> {
        let origin = if humanities {
            "国科大 · 人文讲座"
        } else {
            "国科大 · 科沿三"
        };
        self.free
            .iter()
            .map(|entry| Input {
                evidence: Evidence {
                    channel: "IMPORT".into(),
                    origin: origin.into(),
                    body: entry.evidence.body.clone(),
                    time: entry.evidence.time,
                    link: entry.evidence.link.clone(),
                    ..Evidence::default()
                },
                kind: "SCHEDULE".into(),
                title: entry.title.clone(),
                due: entry.due,
                ..Input::default()
            })
            .collect()
    }
}

fn interval(entry: &Input) -> Option<(i64, i64)> {
    let start = entry.due?;
    // Only exact timed feed entries carry an explicit end. All-day dates,
    // malformed and zero-duration intervals cannot establish availability.
    let end: i64 = entry.extra.get("end")?.parse().ok()?;
    (end > start).then_some((start, end))
}

fn active(entry: &&Input) -> bool {
    !matches!(entry.status.as_str(), "CANCELLED" | "SOURCE_MISSING")
}

pub fn compare_snapshots(timetable: &Calendar, listings: &[Input], now: i64) -> CalendarCheck {
    let mut checked = CalendarCheck::default();
    let occupied = timetable
        .entries
        .iter()
        .filter(active)
        .map(interval)
        .collect::<Option<Vec<_>>>();
    let occupied = occupied.filter(|ranges| {
        !ranges.is_empty()
            && timetable.coverage.can_check_absences
            && timetable.coverage.incomplete_series.is_empty()
    });
    for lecture in listings.iter().filter(active) {
        if lecture.due.is_some_and(|due| due < now) {
            continue;
        }
        let (Some((start, end)), Some(ranges)) = (interval(lecture), &occupied) else {
            checked.unverified += 1;
            continue;
        };
        if !timetable.coverage.covers(start) {
            checked.unverified += 1;
        } else if ranges.iter().any(|&(from, to)| start < to && from < end) {
            checked.overlaps += 1;
        } else {
            checked.free.push(lecture.clone());
        }
    }
    checked
}

/// Offline adapter for existing iCalendar sources. The source identifiers
/// provide stable identities to the parser and are never fetched.
pub fn compare_calendars(
    classes: &str,
    lectures: &str,
    now: i64,
    timezone: &str,
) -> Result<CalendarCheck, String> {
    let timetable = parse_calendar(TIMETABLE_ID, classes.trim().as_bytes(), now, timezone)?;
    let listings = parse_calendar(LISTINGS_ID, lectures.trim().as_bytes(), now, timezone)?;
    Ok(compare_snapshots(&timetable, &listings.entries, now))
}
