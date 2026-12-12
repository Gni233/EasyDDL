use crate::{html::tables, normalize, pattern};
use chrono::{Datelike, NaiveDateTime, Timelike};
use scraper::Html;

// Minutes since midnight. The grid has no reliable campus or teaching week.
// For each of the 12 sections, use the union of the two campus periods.
const PERIODS: [(u32, u32); 12] = [
    (480, 560),   // 08:00–09:20
    (530, 610),   // 08:50–10:10
    (600, 680),   // 10:00–11:20
    (650, 730),   // 10:50–12:10
    (810, 860),   // 13:30–14:20
    (860, 910),   // 14:20–15:10
    (910, 980),   // 15:10–16:20
    (970, 1030),  // 16:10–17:10
    (1090, 1140), // 18:10–19:00
    (1140, 1190), // 19:00–19:50
    (1200, 1260), // 20:00–21:00
    (1250, 1310), // 20:50–21:50
];

fn weekday(text: &str) -> Option<usize> {
    let name = text
        .strip_prefix('周')
        .or_else(|| text.strip_prefix("星期"))?
        .trim();
    match name {
        "一" => Some(0),
        "二" => Some(1),
        "三" => Some(2),
        "四" => Some(3),
        "五" => Some(4),
        "六" => Some(5),
        "日" | "天" => Some(6),
        _ => None,
    }
}

#[derive(Default)]
pub(crate) struct Week {
    occupied: [[bool; PERIODS.len()]; 7],
}

impl Week {
    pub(crate) fn parse(schedule: &str) -> Option<Self> {
        for table in tables(&Html::parse_fragment(schedule)) {
            let mut week = Self::default();
            let mut header = None;
            let mut found = [false; PERIODS.len()];
            for row in table {
                let Some(first) = row.first() else { continue };
                let Some(ref map) = header else {
                    let mut seen = [0_u32; 7];
                    let days: Vec<_> = row.iter().map(|cell| weekday(&cell.text)).collect();
                    for day in days.iter().flatten() {
                        seen[*day] += 1;
                    }
                    if seen == [1; 7] {
                        if days[0].is_some() || row.iter().any(|cell| cell.ambiguous) {
                            return None;
                        }
                        header = Some(days);
                    }
                    continue;
                };
                let number = normalize(&first.text);
                let Some(caps) = pattern!(r"^(?:第\s*)?([0-9]{1,2})(?:\s*节)?$").captures(&number)
                else {
                    continue;
                };
                let section = caps
                    .get(1)?
                    .as_str()
                    .parse::<usize>()
                    .ok()?
                    .checked_sub(1)?;
                if section >= PERIODS.len()
                    || found[section]
                    || row.len() != map.len()
                    || row.iter().any(|cell| cell.ambiguous)
                {
                    return None;
                }
                found[section] = true;
                for (day, cell) in map.iter().zip(&row) {
                    if let Some(day) = day {
                        // An icon-only timetable can encode a course without
                        // any text. Its blank-looking cells are not evidence.
                        if cell.opaque && cell.text.is_empty() {
                            return None;
                        }
                        week.occupied[*day][section] = !cell.text.is_empty();
                    }
                }
            }
            // Do not infer a free day from a clipped page or an unsupported
            // merged grid, even if some individual sections were readable.
            if header.is_some() {
                return found.iter().all(|seen| *seen).then_some(week);
            }
        }
        None
    }

    pub(crate) fn possible_conflict(&self, start: NaiveDateTime, end: NaiveDateTime) -> bool {
        let day = start.weekday().num_days_from_monday() as usize;
        let start = start.hour() * 60 + start.minute();
        let end = end.hour() * 60 + end.minute();
        PERIODS.iter().enumerate().any(|(index, &(from, through))| {
            self.occupied[day][index] && start < through && from < end
        })
    }
}
