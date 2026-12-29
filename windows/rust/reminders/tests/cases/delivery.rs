use super::*;

#[test]
fn scoped_marker_and_display_rules_use_the_effective_date() {
    let now = local(15, 19, 30);
    let mut book = inbox(vec![item(1, "EVENT", now - DAY)]);
    book.set("rule.hours", 0);
    book.set(
        "rule.itemRules",
        r#"{"rules":[
        {"kind":"EVENT","source":"IMPORT","deadlineMarker":"登记时限"},
        {"kind":"EVENT","timing":"DATED","title":"{date} · {title}","reminderMinutes":30}
    ]}"#,
    );
    book.items[0].due = None;
    book.items[0].evidence[0].body = "登记时限：2027年1月15日 20:00".into();
    let progress = Progress::default();
    let alerts = due(&book, &progress, now);
    assert_eq!(alerts.len(), 1);
    assert_eq!(alerts[0].message, "2027-01-15 · 待办 1 · 1 月 15 日 20:00");
    assert_eq!(card_rows(&book, now)[0].title, "2027-01-15 · 待办 1");
    let corrected = local(16, 20, 0);
    book.items[0].due = Some(now - DAY);
    book.items[0].local_deadline = format!("2027-01-16\t{corrected}\t{now}");
    assert!(due(&book, &progress, now).is_empty());
    assert_eq!(
        next_reminder(&book, &progress, now),
        Some(corrected - 30 * MINUTE)
    );
    assert_eq!(card_rows(&book, now)[0].title, "2027-01-16 · 待办 1");
}

#[test]
fn a_previous_multi_stage_receipt_suppresses_earlier_single_leads_only() {
    let mut book = homework();
    let mut journal = Progress::default();
    let deadline = local(15, 20, 0);
    let first = deadline - DAY;
    assert!(journal.record(1, deadline, first));
    for (minutes, expected) in [(2880, None), (1440, None), (60, Some(deadline - HOUR))] {
        book.items[0].reminder_override = Some(minutes);
        assert_eq!(next_reminder(&book, &journal, first), expected);
    }
    let sent = due(&book, &journal, deadline - HOUR).remove(0);
    assert!(!sent.repeated);
    assert!(acknowledge(&mut book, &mut journal, &sent, deadline - HOUR));
    assert_eq!(book.items[0].reminded, Some(deadline));
    assert_eq!(journal.through(1, deadline), deadline - HOUR);
}

#[test]
fn java_tsv_is_local_ordered_resilient_and_scoped_by_deadline() {
    let tsv = concat!(
        "12\t500\t300\r\n",
        "corrupt\n5\t400\tnope\n9\t300\t0\n",
        "0\t500\t90\n-10\t500\t90\n12\t500\t500\n",
        "1\t50\t45\n5\t390\t333\textra\n",
        "2\t380\t150\n3\t320\t99\r",
        "5\t9223372036854775808\t254\n",
    );
    let mut progress = Progress::parse(tsv, 100);
    assert_eq!(PROGRESS_FILE, "reminder-progress.tsv");
    assert_eq!(
        progress.encode(100),
        "2\t380\t150\r\n3\t320\t99\r\n12\t500\t300\r\n"
    );
    assert_eq!(progress.through(12, 500), 300);
    assert_eq!(progress.through(12, 501), 0);
    assert!(!progress.record(12, 500, 200));
    assert!(!progress.record(12, 500, 600));
    assert!(progress.record(12, 399, 180));
    assert_eq!(progress.through(12, 500), 0);
    assert_eq!(progress.encode(380), "12\t399\t180\r\n");
    progress.prune(399);
    assert!(progress.is_empty());
}

#[test]
fn repeated_journal_rows_cannot_reopen_a_delivered_stage() {
    let mut book = homework();
    repeated(&mut book);
    let deadline = local(15, 20, 0);
    let early = deadline - DAY;
    let later = deadline - 2 * HOUR;
    let now = later + 5000;
    for (a, b) in [(later, early), (early, later)] {
        let tsv = format!("1\t{deadline}\t{a}\r\n1\t{deadline}\t{b}\n");
        let journal = Progress::parse(&tsv, now);
        assert_eq!(journal.through(1, deadline), later);
        assert!(due(&book, &journal, now).is_empty());
        assert_eq!(
            Progress::parse(&journal.encode(now), now).through(1, deadline),
            later,
        );
    }

    let changed = deadline - MINUTE;
    let tsv = format!("1\t{deadline}\t{later}\n1\t{changed}\t{early}\n");
    let journal = Progress::parse(&tsv, now);
    assert_eq!(journal.through(1, deadline), 0);
    assert_eq!(journal.through(1, changed), early);
}

#[test]
fn checked_schedule_uses_latest_missed_then_first_future() {
    const END: i64 = 1_800_000_000_000;
    assert_eq!(at(None, 120), None);
    assert_eq!(at(Some(END), 0), None);
    assert_eq!(at(Some(END), MAX_MINUTES + 1), None);
    assert_eq!(at(Some(i64::MIN), 1), None);
    assert_eq!(at(Some(END), MAX_MINUTES), Some(END - 7 * DAY));
    assert_eq!(
        times(Some(END), &[0, 120, -1, 1440, 120]),
        [END - DAY, END - 2 * HOUR]
    );
    let leads = [1, 20, 45, 120, 240, 1440, 4320, MAX_MINUTES];
    let all = times(Some(END), &leads);
    assert_eq!(all.len(), MAX_LEADS);
    // Exercise all boundaries with and without a persisted receipt. Include
    // a rollback to a time before the recorded send.
    for through in [0].iter().chain(&all).copied() {
        for boundary in all.iter().chain(&[END]).copied() {
            for now in [boundary - 1, boundary, boundary + 1] {
                let after: Vec<_> = all
                    .iter()
                    .copied()
                    .filter(|&at| at > through && now < END)
                    .collect();
                let expected = after
                    .iter()
                    .rev()
                    .find(|&&t| t <= now)
                    .or_else(|| after.first())
                    .copied();
                assert_eq!(next_occurrence(Some(END), &leads, through, now), expected);
            }
        }
    }
}

#[test]
fn single_delivery_requires_success_and_survives_reload_and_rule_change() {
    let mut book = homework();
    let mut journal = Progress::default();
    let deadline = local(15, 20, 0);
    let at = deadline - 2 * HOUR;
    assert_eq!(reminder_times(&book, &book.items[0]), [at]);
    assert_eq!(next_reminder(&book, &journal, at - 1), Some(at));
    assert!(due(&book, &journal, at - 1).is_empty());
    let alert = due(&book, &journal, at).remove(0);
    assert_eq!(alert.title, "EasyDDL · 即将截止");
    assert_eq!(alert.message, "待办 1 · 1 月 15 日 20:00");
    assert_eq!(
        alert.key(),
        ReminderKey {
            id: 1,
            at,
            deadline
        }
    );
    assert!(!alert.repeated);
    // An unavailable tray never calls acknowledge. Repeated reads and a
    // reload must leave the exact same reminder available for retry.
    let raw = serde_json::to_string(&book).unwrap();
    assert_eq!(
        due(&book, &journal, at + 1).as_slice(),
        std::slice::from_ref(&alert)
    );
    book = serde_json::from_str(&raw).unwrap();
    assert!(!acknowledge(&mut book, &mut journal, &alert, at - 1));
    assert!(acknowledge(&mut book, &mut journal, &alert, at + 5000));
    assert!(!acknowledge(&mut book, &mut journal, &alert, at + 5001));
    assert_eq!(book.items[0].reminded, Some(deadline));
    assert_eq!(journal.through(1, deadline), at);
    book = serde_json::from_str(&serde_json::to_string(&book).unwrap()).unwrap();
    journal = Progress::parse(&journal.encode(at), at - HOUR);
    repeated(&mut book);
    assert_eq!(next_reminder(&book, &journal, at), None);
    book.items[0].due = Some(deadline + DAY);
    assert_eq!(next_reminder(&book, &journal, at), Some(deadline));
}

#[test]
fn multi_stage_restarts_sleep_and_clock_rollback() {
    let mut book = homework();
    repeated(&mut book);
    let mut journal = Progress::default();
    let deadline = local(15, 20, 0);
    let first = deadline - DAY;
    let last = deadline - 2 * HOUR;
    assert_eq!(reminder_times(&book, &book.items[0]), [first, last]);
    assert_eq!(next_reminder(&book, &journal, first - 1), Some(first));
    assert_eq!(due(&book, &journal, last + 5000)[0].at, last);
    let alert = due(&book, &journal, first).remove(0);
    assert!(alert.repeated);
    assert!(!acknowledge(&mut book, &mut journal, &alert, last));
    assert!(acknowledge(&mut book, &mut journal, &alert, first + 5000));
    assert_eq!(journal.through(1, deadline), first);
    assert_eq!(book.items[0].reminded, None);
    journal = Progress::parse(&journal.encode(first), first - DAY);
    assert!(due(&book, &journal, first + 6000).is_empty());
    assert_eq!(next_reminder(&book, &journal, first - DAY), Some(last));
    let alert = due(&book, &journal, last + 5000).remove(0);
    assert!(acknowledge(&mut book, &mut journal, &alert, last + 6000));
    journal = Progress::parse(&journal.encode(last), last);
    assert_eq!(journal.through(1, deadline), last);
    assert!(pending(&book, &journal, last - HOUR).is_empty());
    assert_eq!(next_reminder(&book, &journal, last), None);
    assert!(journal.encode(deadline).is_empty());
    book.items[0].due = Some(deadline + DAY);
    assert_eq!(next_reminder(&book, &journal, last), Some(deadline));
}

#[test]
fn callbacks_never_consume_a_replacement_or_expired_reminder() {
    let mut book = homework();
    let mut journal = Progress::default();
    let now = local(15, 19, 0);
    let alert = due(&book, &journal, now).remove(0);
    let original = book.items[0].clone();
    book.items[0].done = true;
    assert!(!acknowledge(&mut book, &mut journal, &alert, now));
    book.items[0] = original.clone();
    book.items[0].due = Some(alert.deadline + 15 * MINUTE);
    assert!(!acknowledge(&mut book, &mut journal, &alert, now));
    assert_eq!(due(&book, &journal, now)[0].at, alert.at + 15 * MINUTE);
    book.items[0] = original.clone();
    book.items[0].reminder_override = Some(90);
    assert!(!acknowledge(&mut book, &mut journal, &alert, now));
    book.items[0] = original;
    assert!(!acknowledge(
        &mut book,
        &mut journal,
        &alert,
        alert.deadline
    ));
    assert!(due(&book, &journal, alert.deadline).is_empty());
    assert!(pending(&book, &journal, alert.deadline + DAY).is_empty());
    assert_eq!(book.items[0].reminded, None);
    repeated(&mut book);
    assert!(!acknowledge(&mut book, &mut journal, &alert, now));
    book.items.clear();
    assert!(!acknowledge(&mut book, &mut journal, &alert, now));
    assert!(journal.is_empty());
}

#[test]
fn available_alerts_keep_inbox_order_and_localized_tray_headings() {
    let now = local(15, 18, 0);
    let mut book = inbox(vec![
        item(6, "EVENT", now + 2 * HOUR),
        item(9, "SCHEDULE", now + HOUR),
        item(4, "OTHER", now + 30 * MINUTE),
        item(2, "REFERENCE", now + 4 * HOUR),
    ]);
    let mut progress = Progress::default();
    let alerts = due(&book, &progress, now);
    assert_eq!(alerts.iter().map(|r| r.id).collect::<Vec<_>>(), [6, 9, 4]);
    assert_eq!(alerts[0].title, "EasyDDL · 即将截止");
    assert_eq!(alerts[1].title, "EasyDDL · 日程即将开始");
    assert_eq!(alerts[2].title, "EasyDDL · 事项时间将至");
    assert_eq!(
        next_reminder(&book, &progress, now),
        Some(now - 90 * MINUTE)
    );
    assert!(acknowledge(&mut book, &mut progress, &alerts[1], now));
    assert_eq!(
        due(&book, &progress, now),
        [alerts[0].clone(), alerts[2].clone()]
    );
    assert_eq!(pending(&book, &progress, now).last().unwrap().id, 2);
}

#[test]
fn completion_platform_state_and_approximate_origins_filter_notifications() {
    let now = local(15, 19, 0);
    let mut book = inbox(
        (1..=14)
            .map(|id| item(id, "HOMEWORK", now + HOUR))
            .collect(),
    );
    book.items[0].sample = true;
    book.items[1].done = true;
    book.items[2].submitted = true;
    book.items[3].attention = true;
    book.items[4].general = "\t\t0\tCANCELLED".into();
    book.items[5].general = "\t\t0\tSOURCE_MISSING".into();
    book.items[6].general = "\t\t0\tDEADLINE_PENDING".into();
    book.items[7].general = "\t\t0\tcalendar:1:2027-01-15\tOPEN".into();
    book.items[8].evidence[0].approximate = true;
    book.items[9].evidence.clear();
    book.items[10].general = "\t\t0\tRESCHEDULED".into();
    book.items[11].general = "\t\t0\tREOPENED".into();
    book.items[12].reminder_override = Some(0);
    book.items[13].evidence.clear();
    book.items[13].identity = "live:sync:00000000-0000-0000-0000-000000000014".into();
    let journal = Progress::default();
    let ids: Vec<_> = pending(&book, &journal, now).iter().map(|r| r.id).collect();
    assert_eq!(ids, [11, 12, 14]);
    assert!(detail(&book, &book.items[0], now - DAY).starts_with("示例提醒"));
    let edited = local(15, 20, 30);
    book.items[3].local_deadline = format!("2027-01-15\t{edited}\t{now}");
    assert_eq!(due(&book, &journal, now)[0].deadline, edited);
    book.items[3].local_deadline = format!("~\t\t{now}");
    assert_eq!(due(&book, &journal, now)[0].id, 11);
}

#[test]
fn estimates_and_date_only_do_not_synthesize_reminder_instants() {
    let now = local(15, 13, 0);
    let mut book = homework();
    book.items[0].due = None;
    book.items[0].evidence[0].channel = "CHAOXING".into();
    book.items[0].evidence[0].time = now;
    book.items[0].evidence[0].body = "高等数学作业\n剩余 2 小时 30 分钟 (抓取时)".into();
    assert!(reminder_times(&book, &book.items[0]).is_empty());
    assert!(pending(&book, &Progress::default(), now).is_empty());
    assert!(card_rows(&book, now).is_empty());
    assert_eq!(
        detail(&book, &book.items[0], now),
        easyddl_dates::APPROXIMATE_REMINDER
    );
    book.items[0].local_deadline = format!("2027-01-16\t\t{now}");
    assert!(!has_reminder_plan(&book, &book.items[0]));
    assert!(pending(&book, &Progress::default(), now).is_empty());
    assert_eq!(
        detail(&book, &book.items[0], now),
        easyddl_dates::DATE_ONLY_REMINDER
    );
    assert_eq!(card_rows(&book, now)[0].deadline_label, "明天");
}

#[test]
fn scoped_defaults_explicit_overrides_and_detail_copy() {
    let mut book = homework();
    let early = local(13, 12, 0);
    let later = local(15, 19, 0);
    let journal = Progress::default();
    assert_eq!(
        detail(&book, &book.items[0], early),
        "提醒时间  1 月 15 日 18:00"
    );
    assert!(detail(&book, &book.items[0], later).starts_with("默认提醒时刻已过"));
    assert_eq!(
        detail(&book, &book.items[0], later + HOUR),
        easyddl_dates::PAST_REMINDER
    );
    book.set("rule.hours", 0);
    assert!(pending(&book, &journal, early).is_empty());
    assert!(!has_reminder_plan(&book, &book.items[0]));
    repeated(&mut book);
    assert_eq!(
        detail(&book, &book.items[0], early),
        "提醒时间  1 月 14 日 20:00、1 月 15 日 18:00"
    );
    assert_eq!(
        detail(&book, &book.items[0], local(14, 20, 0)),
        "提醒时间  1 月 15 日 18:00"
    );
    assert!(detail(&book, &book.items[0], later).starts_with("提醒时刻已过"));
    book.items[0].reminder_override = Some(0);
    assert!(pending(&book, &journal, later).is_empty());
    assert_eq!(
        detail(&book, &book.items[0], early),
        "此事项的时间提醒已关闭"
    );
    book.items[0].reminder_override = Some(30);
    assert_eq!(
        next_reminder(&book, &journal, later),
        Some(local(15, 19, 30))
    );
    assert!(!pending(&book, &journal, later)[0].repeated);
}

#[test]
fn single_receipt_allows_newer_threshold_after_plan_edit_and_restart() {
    let deadline = local(15, 20, 0);
    let first = deadline - DAY;
    let last = deadline - 2 * HOUR;
    let mut book = homework();
    book.set("rule.hours", 24);
    let mut journal = Progress::default();
    let alert = due(&book, &journal, first).remove(0);
    assert!(acknowledge(&mut book, &mut journal, &alert, first));
    journal = Progress::parse(&journal.encode(first), first);
    let before = book.clone();
    repeated(&mut book);
    assert!(!seed_changed_plans(
        &before,
        &book,
        &mut journal,
        first + MINUTE
    ));
    assert_eq!(next_reminder(&book, &journal, first + MINUTE), Some(last));
    assert!(due(&book, &journal, first + MINUTE).is_empty());
    let alert = due(&book, &journal, last).remove(0);
    assert!(acknowledge(&mut book, &mut journal, &alert, last));
    assert_eq!(next_reminder(&book, &journal, last), None);
}

#[test]
fn legacy_receipt_seeds_only_real_plan_change_without_replaying_old_plan() {
    let deadline = local(15, 20, 0);
    let first = deadline - DAY;
    let last = deadline - 2 * HOUR;
    let mut old = homework();
    old.set("rule.hours", 24);
    old.items[0].reminded = Some(deadline);
    let mut journal = Progress::default();
    assert_eq!(next_reminder(&old, &journal, first), None);
    assert!(!seed_changed_plans(&old, &old, &mut journal, first));
    let mut changed = old.clone();
    repeated(&mut changed);
    assert!(seed_changed_plans(
        &old,
        &changed,
        &mut journal,
        first - MINUTE
    ));
    // The journal is written first. If saving the changed inbox fails, the old
    // plan remains suppressed even when the clock has moved backward.
    assert_eq!(next_reminder(&old, &journal, first - MINUTE), None);
    journal = Progress::parse(&journal.encode(first - MINUTE), first - MINUTE);
    assert_eq!(
        next_reminder(&changed, &journal, first - MINUTE),
        Some(last)
    );
    assert!(!seed_changed_plans(
        &old,
        &changed,
        &mut journal,
        first + MINUTE
    ));
}

#[test]
fn old_mixed_single_marker_and_earlier_multi_receipt_never_replays_after_upgrade() {
    let deadline = local(15, 20, 0);
    let first = deadline - DAY;
    let last = deadline - HOUR;
    let mut book = homework();
    book.items[0].reminder_override = Some(60);
    book.items[0].reminded = Some(deadline);
    let mut old = Progress::default();
    assert!(old.record(1, deadline, first));
    let raw = old.encode(last);
    assert!(!raw.contains("v2"));
    let mut upgraded = Progress::parse(&raw, last);
    assert!(due(&book, &upgraded, last).is_empty());
    assert_eq!(next_reminder(&book, &upgraded, last), None);
    let mut changed = book.clone();
    changed.items[0].reminder_override = Some(15);
    assert!(seed_changed_plans(&book, &changed, &mut upgraded, last));
    assert!(upgraded.encode(last).contains("\tv2\r\n"));
    upgraded = Progress::parse(&upgraded.encode(last), last);
    assert_eq!(
        next_reminder(&changed, &upgraded, last),
        Some(deadline - 15 * MINUTE)
    );
    assert!(due(&book, &upgraded, last).is_empty());
}

#[test]
fn verified_course_rework_at_same_deadline_restarts_a_new_delivery_cycle() {
    let deadline = local(15, 20, 0);
    let at = deadline - 2 * HOUR;
    let mut book = homework();
    let mut progress = Progress::default();
    let alert = due(&book, &progress, at).remove(0);
    assert!(acknowledge(&mut book, &mut progress, &alert, at));
    assert!(progress.record(2, deadline, at));
    assert!(easyddl_actions::with_done(
        &mut book.items[0],
        true,
        true,
        at
    ));
    let submitted = book.clone();
    assert!(due(&book, &progress, at).is_empty());
    assert!(easyddl_actions::with_done(
        &mut book.items[0],
        false,
        false,
        at
    ));
    assert_eq!(book.items[0].reminded, None);
    assert!(reset_reopened_receipts(&submitted, &book, &mut progress));
    assert_eq!(progress.through(2, deadline), at);
    progress = Progress::parse(&progress.encode(at), at);
    assert!(due(&submitted, &progress, at).is_empty()); // failed inbox write remains closed
    assert_eq!(due(&book, &progress, at)[0].id, 1);
    assert!(!reset_reopened_receipts(&book, &book, &mut progress));
}
