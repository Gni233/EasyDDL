use chrono::{DateTime, NaiveDate};
use easyddl_feeds::parse_calendar;
use easyddl_lectures::{compare_calendars, compare_snapshots};

const ZONE: &str = "Asia/Shanghai";
const CLASSES: &str = "BEGIN:VCALENDAR
VERSION:2.0
BEGIN:VEVENT
UID:class
DTSTART:20261205T140000Z
DTEND:20261205T150000Z
SUMMARY:课程
END:VEVENT
END:VCALENDAR";
const LECTURES: &str = "BEGIN:VCALENDAR
VERSION:2.0
BEGIN:VEVENT
UID:collides
DTSTART:20261205T143000Z
DTEND:20261205T153000Z
SUMMARY:重叠讲座
END:VEVENT
BEGIN:VEVENT
UID:touches
DTSTART:20261205T150000Z
DTEND:20261205T160000Z
SUMMARY:可参加讲座
END:VEVENT
BEGIN:VEVENT
UID:missing-time
DTSTART:20261205T150000Z
SUMMARY:须核实时间
END:VEVENT
END:VCALENDAR";

fn now() -> i64 {
    DateTime::parse_from_rfc3339("2026-12-04T12:00:00Z")
        .unwrap()
        .timestamp_millis()
}

#[test]
fn calendar_intersections_are_exact_and_touching_does_not_overlap() {
    let checked = compare_calendars(CLASSES, LECTURES, now(), ZONE).unwrap();
    assert_eq!(checked.free.len(), 1);
    assert_eq!(checked.overlaps, 1);
    assert_eq!(checked.unverified, 1);
    assert_eq!(checked.free[0].title, "可参加讲座");
    assert_eq!(
        checked.summary(),
        "按所提供的课表核对\n可汇入 1 场 · 撞课 1 场 · 待核对 1 场"
    );
    let imported = checked.to_import(true);
    assert!(imported[0]
        .evidence
        .body
        .contains("开始 2026-12-05 23:00\n结束 2026-12-06 00:00"));
    assert_eq!(imported[0].evidence.channel, "IMPORT");
    assert_eq!(imported[0].evidence.origin, "国科大 · 人文讲座");
    assert_eq!(
        checked.to_import(false)[0].evidence.origin,
        "国科大 · 科沿三"
    );
    assert!(imported[0].evidence.key.is_empty() && imported[0].extra.is_empty());
}

#[test]
fn incomplete_or_empty_timetables_never_prove_absence() {
    for classes in [
        CLASSES.replace("DTEND:20261205T150000Z\n", ""),
        CLASSES.replace("DTEND:20261205T150000Z", "DTEND:20261205T140000Z"),
        CLASSES.replace("DTSTART:20261205T140000Z", "DTSTART;VALUE=DATE:20261205"),
        CLASSES.replace("SUMMARY:课程", "SUMMARY:课程\nSTATUS:CANCELLED"),
        CLASSES.replace("VERSION:2.0", "VERSION:2.0\nMETHOD:PUBLISH"),
    ] {
        let result = compare_calendars(&classes, LECTURES, now(), ZONE).unwrap();
        assert_eq!(result.unverified, 3);
        assert!(result.free.is_empty());
    }
    assert!(compare_calendars("not a calendar", LECTURES, now(), ZONE).is_err());
    assert!(compare_calendars(CLASSES, &"a".repeat(2 * 1024 * 1024 + 1), now(), ZONE).is_err());
}

#[test]
fn closed_or_expired_lectures_are_excluded() {
    let modified = LECTURES
        .replace("SUMMARY:重叠讲座", "SUMMARY:重叠讲座\nSTATUS:CANCELLED")
        .replace(
            "UID:missing-time\nDTSTART:20261205T150000Z",
            "UID:missing-time\nDTSTART:20261204T110000Z",
        );
    let checked = compare_calendars(CLASSES, &modified, now(), ZONE).unwrap();
    assert_eq!(checked.free.len(), 1);
    assert_eq!((checked.overlaps, checked.unverified), (0, 0));
}

#[test]
fn coverage_expiry_and_incomplete_series_reject_all_candidates() {
    let mut classes =
        parse_calendar("https://example.org/grid", CLASSES.as_bytes(), now(), ZONE).unwrap();
    let lectures =
        parse_calendar("https://example.org/list", LECTURES.as_bytes(), now(), ZONE).unwrap();
    classes.coverage.incomplete_series.insert("example".into());
    let checked = compare_snapshots(&classes, &lectures.entries, now());
    assert_eq!(checked.unverified, 3);
    classes.coverage.incomplete_series.clear();
    classes.coverage.through = NaiveDate::from_ymd_opt(2026, 12, 4).unwrap();
    let checked = compare_snapshots(&classes, &lectures.entries, now());
    assert_eq!(checked.unverified, 3);
    assert_eq!(checked.overlaps, 0);
    assert!(checked.free.is_empty());
}
