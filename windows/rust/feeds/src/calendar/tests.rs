use super::*;
use chrono::DateTime;

const ADDRESS: &str = "https://cal.example.org/share?token=SyntheticExample";
fn at(iso: &str) -> i64 {
    DateTime::parse_from_rfc3339(iso)
        .unwrap()
        .timestamp_millis()
}
fn parse(inside: &str) -> Calendar {
    let data = format!("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n{inside}\r\nEND:VCALENDAR");
    parse_calendar(
        ADDRESS,
        data.as_bytes(),
        at("2026-12-04T00:00:00Z"),
        "Asia/Shanghai",
    )
    .unwrap()
}
fn event(inside: &str) -> String {
    format!("BEGIN:VEVENT\n{inside}\nEND:VEVENT")
}

#[test]
fn reads_folding_alarms_duration_and_time_zones() {
    let cal=parse(&format!("X-WR-CALNAME:课表\n{}",event("UID:course\nDTSTART:20261205T140000Z\nDURATION:PT1H30M\nLOCATION:一教\\, 2层\nSUMMARY:课程\r\n 一\r\nDESCRIPTION:第一行\\n第二行\nURL:https://calendar.example.org/a\nBEGIN:VALARM\nDESCRIPTION:忽略\nEND:VALARM")));
    assert!(cal.coverage.can_check_absences);
    assert!(cal.coverage.incomplete_series.is_empty());
    assert_eq!(cal.entries.len(), 1);
    let e = &cal.entries[0];
    assert_eq!(e.title, "课程一");
    assert_eq!(e.evidence.origin, "课表");
    assert_eq!(e.evidence.body,"课程一\n开始 2026-12-05 22:00\n结束 2026-12-05 23:30\n地点 一教, 2层\n第一行\n第二行\nhttps://calendar.example.org/a");
    assert_eq!(e.due, Some(at("2026-12-05T14:00:00Z")));
    assert_eq!(e.extra["end"], at("2026-12-05T15:30:00Z").to_string());
    assert_eq!(e.extra["reference"], key(&format!("{ADDRESS}\ncourse\n")));
    assert_eq!(
        e.extra["calendar"],
        format!(
            "calendar:0::{}:{}:0",
            key(ADDRESS),
            series(ADDRESS, "course")
        )
    );
    assert!(!e.evidence.body.contains("SyntheticExample"));
    assert!(!e.evidence.key.contains("SyntheticExample"));
}
#[test]
fn master_exclusions_and_moved_instances_keep_occurrence_identity() {
    let mut raw=event("UID:X\nSEQUENCE:1\nDTSTART;TZID=\"Asia/Shanghai\":20261207T103000\nDTEND;TZID=Asia/Shanghai:20261207T120000\nRRULE:FREQ=WEEKLY;COUNT=4;BYDAY=MO,WE\nSUMMARY:报告会\nEXDATE;TZID=Asia/Shanghai:20261209T103000\nRDATE;TZID=Asia/Shanghai:20261212T103000");
    raw.push('\n');
    raw.push_str(&event("UID:X\nRECURRENCE-ID:20261214T023000Z\nDTSTART:20261215T033000Z\nSEQUENCE:2\nSUMMARY:延期场"));
    raw.push('\n');
    raw.push_str(&event(
        "UID:X\nRECURRENCE-ID:20261214T023000Z\nDTSTART:20261213T033000Z\nSEQUENCE:1\nSUMMARY:过时",
    ));
    let cal = parse(&raw);
    assert_eq!(cal.entries.len(), 5);
    assert_eq!(cal.entries[1].status, "CANCELLED");
    assert_eq!(cal.entries[3].title, "延期场");
    assert_eq!(
        cal.entries[3].extra["reference"],
        key(&format!("{ADDRESS}\nX\n{}", at("2026-12-14T02:30:00Z")))
    );
    assert_eq!(cal.entries[3].due, Some(at("2026-12-15T03:30:00Z")));
    assert_eq!(
        cal.entries[3].extra["end"],
        at("2026-12-15T05:00:00Z").to_string()
    );
    assert_eq!(cal.entries[4].due, Some(at("2026-12-16T02:30:00Z")));
}
#[test]
fn handles_all_day_and_last_weekday() {
    let cal=parse(&event("UID:holiday\nSUMMARY:假期\nDTSTART;VALUE=DATE:20261130\nDTEND;VALUE=DATE:20261204\nRRULE:FREQ=MONTHLY;BYDAY=-1MO"));
    assert_eq!(cal.entries.len(), 2);
    assert_eq!(
        cal.entries[1].evidence.body,
        "假期\n开始 2026-12-28 全天\n至 2026-12-31"
    );
    assert!(cal.entries[1].extra["calendar"].starts_with("calendar:0:2026-12-28:"));
    assert!(!cal.entries[1].extra.contains_key("end"));
    let by_month = parse(&event(
        "UID:last\nDTSTART;VALUE=DATE:20261130\nRRULE:FREQ=MONTHLY;BYMONTHDAY=-1;UNTIL=20261231",
    ));
    assert_eq!(by_month.entries.len(), 2);
    assert!(by_month.entries[1]
        .evidence
        .body
        .contains("2026-12-31 全天"));
}
#[test]
fn handles_dst_gaps_without_counting_missing_wall_clock() {
    let data="BEGIN:VCALENDAR\nVERSION:2.0\nBEGIN:VEVENT\nUID:morning\nDTSTART;TZID=America/New_York:20260307T023000\nRRULE:FREQ=DAILY;COUNT=3\nEND:VEVENT\nEND:VCALENDAR";
    let cal = parse_calendar(
        ADDRESS,
        data.as_bytes(),
        at("2026-03-06T00:00:00Z"),
        "America/New_York",
    )
    .unwrap();
    assert_eq!(cal.entries.len(), 3);
    assert_eq!(cal.entries[0].due, Some(at("2026-03-07T07:30:00Z")));
    assert_eq!(cal.entries[1].due, Some(at("2026-03-09T06:30:00Z")));
    assert_eq!(cal.entries[2].due, Some(at("2026-03-10T06:30:00Z")));
}
#[test]
fn rejects_incomplete_or_invalid_structure_and_never_infers_absence() {
    for bad in [
        "",
        "BEGIN:VCALENDAR\n",
        "BEGIN:VCALENDAR\nBEGIN:VEVENT\nEND:VCALENDAR",
    ] {
        assert!(parse_calendar(ADDRESS, bad.as_bytes(), 1, "UTC").is_err());
    }
    let event_bad = event("UID:x\nDTSTART:20261205T090000Z\nRRULE:FREQ=MONTHLY;BYSETPOS=-1");
    let partial = parse(&event_bad);
    assert!(partial
        .coverage
        .incomplete_series
        .contains(&series(ADDRESS, "x")));
    assert_eq!(partial.entries.len(), 1);
    for data in [
        "METHOD:REQUEST",
        "BEGIN:VEVENT\nDTSTART:20261207T103000\nEND:VEVENT",
        "INVALID",
        "VERSION:2.0",
    ] {
        assert!(!parse(data).coverage.can_check_absences, "{data}");
    }
    let unknown_zone = parse(&event("UID:x\nDTSTART;TZID=Unknown/Zone:20261207T103000"));
    assert!(unknown_zone
        .coverage
        .incomplete_series
        .contains(&series(ADDRESS, "x")));
    let invalid_uid = parse(&event("DTSTART:20261205T090000Z"));
    assert!(!invalid_uid.coverage.can_check_absences);
    assert!(invalid_uid.entries.is_empty());
}
#[test]
fn requires_two_confirmed_absences_and_clear_when_reappears() {
    let current = parse(&event("UID:exam\nDTSTART:20261210T100000Z"));
    let e = &current.entries[0];
    let mut item = Item {
        kind: "SCHEDULE".to_owned(),
        due: e.due,
        general: format!(
            "{}\t{}\t{}\t{}\tOPEN",
            e.extra["reference"], e.extra["publisher"], e.evidence.time, e.extra["calendar"]
        ),
        ..Item::default()
    };
    let mut missing = parse("").coverage;
    let original = item.general.clone();
    assert!(missing.reconcile(&mut item));
    assert!(!item.done);
    assert!(current.coverage.reconcile(&mut item));
    assert_eq!(item.general, original);
    assert!(missing.reconcile(&mut item));
    missing.checked_at += 599_999;
    assert!(!missing.reconcile(&mut item));
    missing.checked_at += 1;
    missing.can_check_absences = false;
    assert!(!missing.reconcile(&mut item));
    missing.can_check_absences = true;
    missing.incomplete_series.insert(series(ADDRESS, "exam"));
    assert!(!missing.reconcile(&mut item));
    missing.incomplete_series.clear();
    assert!(missing.reconcile(&mut item));
    assert!(item.done);
    assert!(item.general.ends_with("\tSOURCE_MISSING"));
    assert_eq!(item.completed_at, Some(missing.checked_at));
}
#[test]
fn expansion_and_output_are_bounded() {
    let data = (0..12)
        .map(|i| {
            event(&format!(
                "UID:{i}\nDTSTART:20261127T120000Z\nRRULE:FREQ=DAILY"
            ))
        })
        .collect::<Vec<_>>()
        .join("\n");
    let cal = parse(&data);
    assert_eq!(cal.entries.len(), 512);
    assert!(!cal.coverage.can_check_absences);
    let huge = vec![0; MAX_BYTES + 1];
    assert_eq!(
        parse_calendar(ADDRESS, &huge, 0, "UTC").unwrap_err(),
        TOO_BIG
    );
}
