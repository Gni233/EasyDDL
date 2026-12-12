use super::*;

#[test]
fn estimated_values_are_explainable_and_never_schedule_reminders() {
    let now = time("2026-11-25 13:00");
    let guess = from_time(time("2026-11-25 14:20"), true).unwrap();
    assert_eq!(guess.exact_time(), None);
    assert_eq!(display(Some(guess)), "约 2026-11-25 14:20");
    assert_eq!(
        card(guess, now, true),
        Card {
            time: "今天约 14:20".into(),
            remaining: "".into()
        }
    );
    assert_eq!(
        row(guess, now, true),
        Row {
            time: "约 14:20".into(),
            note: "今天".into()
        }
    );
    assert_eq!(nearest(&[guess], now), "最近的截止时间约为今天 14:20。");
    assert_eq!(reminder_notice(Some(guess), now), APPROXIMATE_REMINDER);
    let rough = Date {
        time: None,
        ..guess
    };
    assert_eq!(card(rough, now, true).time, "今天（估算）");
    assert_eq!(nearest(&[rough], now), "最近的截止日期约为今天。");
    assert_eq!(
        row(rough, now, true),
        Row {
            time: "今天".into(),
            note: TIME_PENDING.into()
        }
    );
    assert_eq!(reminder_notice(Some(rough), now), DATE_ONLY_REMINDER);
    let only = date("2026-12-20");
    assert_eq!(display(Some(only)), "2026-12-20 · 时刻待确认");
    assert_eq!(nearest(&[only], now), "最近的截止日期是12月20日。");
    assert_eq!(display(None), "时间待确认");
    assert_eq!(reminder_notice(None, now), MISSING_REMINDER);
}

#[test]
fn precision_and_urgency_are_independent() {
    let now = time("2026-11-25 13:00");
    let evening = clock("2026-11-25 20:00");
    let past = clock("2026-11-25 11:00");
    let today = date("2026-11-25");
    assert_eq!(today.order(), time("2026-11-26 00:00") - 1);
    assert_eq!(
        nearest(&[today, evening, past], now),
        "最近的截止时间是今晚 20:00。"
    );
    assert_eq!(nearest(&[past], now), "");
    assert_eq!(
        card(evening, now, true),
        Card {
            time: "今天 20:00".into(),
            remaining: "剩余 7 小时".into()
        }
    );
    assert_eq!(
        row(evening, now, true),
        Row {
            time: "20:00".into(),
            note: "剩余 7 小时".into()
        }
    );
    assert_eq!(row(clock("2026-11-25 23:59"), now, true).note, "今晚截止");
    assert_eq!(
        display(Some(clock("2026-11-25 20:00:11"))),
        "2026-11-25 20:00:11"
    );
    assert_eq!(
        card(evening, evening.time.unwrap(), true).remaining,
        "即将截止"
    );
    assert_eq!(
        card(evening, evening.time.unwrap() - 1, true).remaining,
        "剩余 1 分钟"
    );
    assert_eq!(card(evening, now, false).remaining, "");
    assert_eq!(reminder_notice(Some(past), now), PAST_REMINDER);
    assert_eq!(reminder_notice(Some(evening), now), "");
    assert_eq!(
        reminder_notice(Some(evening), evening.time.unwrap()),
        PAST_REMINDER
    );
}

#[test]
fn nearest_uses_stable_id_and_omits_history() {
    let now = first();
    let entry = |id, deadline| Entry {
        id,
        evidence_key: format!("e{id}"),
        activity: String::new(),
        deadline,
    };
    let afternoon = clock("2026-11-25 14:20");
    let mut entries = vec![
        entry(1, date("2026-11-25")),
        entry(20, afternoon),
        entry(4, afternoon),
        entry(2, clock("2026-11-25 11:00")),
        entry(0, clock("2026-11-25 13:00")),
    ];
    let choice = nearest_item(&entries, now).unwrap();
    assert_eq!(choice.entry.id, 4);
    assert_eq!(choice.summary, "最近的截止时间是今天 14:20。");
    entries.reverse();
    assert_eq!(nearest_item(&entries, now), Some(choice));
    assert!(nearest_item(&entries, next()).is_none());
}

#[test]
fn all_day_pending_completed_and_cancelled_have_distinct_states() {
    let mut item = homework(vec![]);
    let date = Some(clock("2026-11-25 14:00"));
    assert_eq!(
        deadline_status(&item, date, first()),
        DeadlineStatus::Urgent
    );
    item.done = true;
    assert_eq!(
        deadline_status(&item, date, first()),
        DeadlineStatus::Completed
    );
    item.general = "\t\t1\tCANCELLED".into();
    assert_eq!(deadline_status(&item, date, first()), DeadlineStatus::Past);
    assert_eq!(eligible(&item, date), None);
    item.done = false;
    item.general = "\t\t1\tDEADLINE_PENDING".into();
    assert_eq!(
        deadline_status(&item, date, first()),
        DeadlineStatus::Undated
    );
    assert!(awaiting_deadline(&item));
    item.general = "ref\tpublisher\t1\tcalendar:3:2026-11-26:source:series:0\tOPEN".into();
    assert_eq!(all_day(&item), Some(day("2026-11-26")));
    assert_eq!(eligible(&item, date), Some(super::date("2026-11-26")));
    item.kind = "SCHEDULE".into();
    assert_eq!(eligible(&item, date), None);
    item.kind = "HOMEWORK".into();
    item.general.clear();
    item.attention = true;
    assert_eq!(eligible(&item, date), None);
    correct(&mut item, "改到明晚八点", first()).unwrap();
    assert_eq!(
        eligible(&item, effective(&item)),
        Some(clock("2026-11-26 20:00"))
    );
}
