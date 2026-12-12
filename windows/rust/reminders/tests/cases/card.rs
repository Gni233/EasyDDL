use super::*;

fn ids(rows: &[CardRow]) -> Vec<i64> {
    rows.iter().map(|r| r.id).collect()
}

#[test]
fn desktop_shows_only_confirmed_addressable_deadlines_and_fills_three() {
    let now = local(15, 10, 0);
    let noon = local(15, 12, 0);
    let mut floating = item(3, "REFERENCE", noon);
    floating.local_deadline = format!("2027-01-15\t\t{now}");
    let mut book = inbox(vec![
        item(10, "HOMEWORK", local(16, 8, 0)),
        floating,
        item(2, "EVENT", local(15, 16, 0)),
        item(1, "HOMEWORK", noon),
        item(101, "SCHEDULE", noon),
        item(102, "OTHER", noon),
        item(103, "HOMEWORK", now - 1),
    ]);
    for id in 104..=114 {
        let mut invalid = item(id, "HOMEWORK", noon);
        match id {
            104 => invalid.due = None,
            105 => invalid.done = true,
            106 => invalid.submitted = true,
            107 => invalid.sample = true,
            108 => invalid.attention = true,
            109 => invalid.general = "\t\t0\tCANCELLED".into(),
            110 => invalid.general = "\t\t0\tSOURCE_MISSING".into(),
            111 => invalid.general = "\t\t0\tDEADLINE_PENDING".into(),
            112 => invalid.evidence[0].approximate = true,
            113 => invalid.evidence[0].key = " \t".into(),
            _ => {
                invalid.identity = "live:sync:00000000-0000-0000-0000-000000000114".into();
                invalid.evidence.clear();
            }
        }
        book.items.push(invalid);
    }
    let rows = card_rows(&book, now);
    assert_eq!(ids(&upcoming(&book, now)), [1, 2, 3, 10]);
    assert_eq!(ids(&rows), [1, 2, 3]);
    assert_eq!(rows[0].deadline_label, "今天 12:00");
    assert_eq!(rows[1].deadline_label, "今天 16:00");
    assert_eq!(rows[2].deadline_label, "今天");
    assert!(rows.iter().all(|r| r.tone() == Tone::Urgent));
    assert_eq!(card_rows(&book, noon)[0].id, 1);
    assert_eq!(ids(&card_rows(&book, noon + 1)), [2, 3, 10]);
    book.item_mut(1).unwrap().done = true;
    assert_eq!(ids(&card_rows(&book, now)), [2, 3, 10]);
    assert_eq!(ids(&card_rows(&book, local(16, 0, 0))), [10]);
}

#[test]
fn ordering_is_stable_across_replays_ties_and_duplicate_originals() {
    let now = local(15, 10, 0);
    let end = local(16, 0, 0) - 1;
    let mut known = item(4, "HOMEWORK", end);
    known.title = "  制图\n作业\t 第六章 \u{3000} ".into();
    let mut alias = item(7, "HOMEWORK", end);
    alias.evidence[0].key.clone_from(&known.evidence[0].key);
    let mut same_day = item(3, "REFERENCE", end);
    same_day.local_deadline = format!("2027-01-15\t\t{now}");
    let tied = item(5, "HOMEWORK", end);
    let mut book = inbox(vec![same_day, alias, tied, known.clone(), known]);
    let rows = card_rows(&book, now);
    assert_eq!(ids(&rows), [4, 5, 3]);
    assert_eq!(rows[0].title, "制图 作业 第六章");
    book.items.reverse();
    assert_eq!(card_rows(&book, now), rows);
}

#[test]
fn arrow_action_rechecks_evidence_completion_and_source_state() {
    let now = local(15, 10, 0);
    let mut book = homework();
    book.items[0].link = "https://example.test/work/1".into();
    let row = card_rows(&book, now).remove(0);
    assert!(row.can_submit);
    assert!(can_submit(resolve_row(&book, &row).unwrap()));
    book.items[0].submitted = true;
    assert!(!can_submit(resolve_row(&book, &row).unwrap()));
    book.items[0].submitted = false;
    book.items[0].done = true;
    assert!(!can_submit(resolve_row(&book, &row).unwrap()));
    book.items[0].done = false;
    book.items[0].general = "\t\t0\tCANCELLED".into();
    assert!(!can_submit(resolve_row(&book, &row).unwrap()));
    book.items[0].general.clear();
    book.items[0].link = "  ".into();
    assert!(!can_submit(resolve_row(&book, &row).unwrap()));
    book.items[0].evidence[0].key = "b".repeat(64);
    assert!(resolve_row(&book, &row).is_none());
    let mut merged = item(2, "HOMEWORK", now + DAY);
    merged.evidence[0].key.clone_from(&row.evidence_key);
    book.items.push(merged);
    book.set("merged.1", 2);
    assert_eq!(resolve_row(&book, &row).unwrap().id, 2);
    book.items.clear();
    assert!(resolve_row(&book, &row).is_none());
}

#[test]
fn countdown_rollover_wake_and_urgency_are_independent_of_notifications() {
    let now = local(15, 10, 0);
    let at = now + 2 * HOUR + 4 * MINUTE;
    let mut book = inbox(vec![item(1, "HOMEWORK", at)]);
    book.set("rule.hours", 0);
    let journal = Progress::default();
    let rows = card_rows(&book, now);
    assert_eq!(countdown(&rows, now), "2小时");
    assert_eq!(next_wake(&book, &journal, &[], now), None);
    assert_eq!(next_wake(&book, &journal, &rows, now), Some(now + 240_001));
    assert_eq!(countdown(&rows, now + 240_000), "2小时");
    assert_eq!(countdown(&rows, now + 240_001), "1小时");
    assert_eq!(countdown(&rows, at - HOUR + 1), "不到1小时");
    assert_eq!(countdown(&rows, at), "不到1小时");
    assert_eq!(next_card_change(&rows, at), Some(at + 1));
    assert!(countdown(&rows, at + 1).is_empty());
    assert!(countdown(&[], now).is_empty());
    assert_eq!(next_card_change(&[], now), None);
    book.items[0].due = Some(now + 52 * HOUR);
    let far = card_rows(&book, now);
    assert_eq!(countdown(&far, now), "2天4小时");
    assert_eq!(far[0].tone(), Tone::Muted);
    book.items[0].due = Some(now + DAY + 750);
    let tomorrow = card_rows(&book, now);
    assert!(!tomorrow[0].urgent);
    assert_eq!(next_card_change(&tomorrow, now), Some(now + 750));
    assert!(card_rows(&book, now + 750)[0].urgent);
    book.items[0].reminder_override = Some(1440);
    assert_eq!(next_wake(&book, &journal, &tomorrow, now), Some(now + 750));
}

#[test]
fn date_only_uses_calendar_days_and_midnight_not_a_fake_clock() {
    let now = local(15, 23, 55);
    let mut book = homework();
    book.items[0].local_deadline = format!("2027-01-17\t\t{now}");
    let rows = card_rows(&book, now);
    assert_eq!(rows[0].tone(), Tone::Muted);
    assert_eq!(rows[0].deadline_label, "1月17日");
    assert_eq!(countdown(&rows, now), "2天");
    assert_eq!(next_card_change(&rows, now), Some(local(16, 0, 0)));
    assert_eq!(countdown(&rows, local(16, 0, 0)), "1天");
    assert_eq!(countdown(&rows, local(17, 0, 0)), "今天");
    assert_eq!(countdown(&rows, local(18, 0, 0)), "");
    assert!(card_rows(&book, local(18, 0, 0)).is_empty());
}

#[test]
fn exact_correction_uses_current_local_day_even_after_a_zone_change() {
    let now = local(15, 10, 0);
    let corrected = local(15, 22, 0);
    let mut book = homework();
    book.items[0].attention = true;
    book.items[0].local_deadline = format!("2027-01-16\t{corrected}\t{now}");
    let rows = card_rows(&book, now);
    assert_eq!(rows[0].deadline_label, "今天 22:00");
    assert_eq!(rows[0].deadline.day.to_string(), "2027-01-15");
}
