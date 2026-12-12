use super::*;

#[test]
fn chinese_reminder_intent_distinguishes_prior_query_item_and_global_rule() {
    let edit = AgendaReminder::local("请给刚才查到的作业提前两小时提醒我。")
        .unwrap()
        .unwrap();
    assert_eq!(edit.kind.as_deref(), Some("HOMEWORK"));
    assert_eq!(edit.minutes, Some(120));
    assert_eq!(edit.description(), "提前 2 小时提醒");
    for (input, kind, minutes) in [
        ("给这些报名提前半小时提醒", Some("EVENT"), Some(30)),
        (
            "上次查到的资料到期前 ２４ 小时提醒我！",
            Some("REFERENCE"),
            Some(1440),
        ),
        ("取消上述日程的提醒", Some("SCHEDULE"), Some(0)),
        ("帮我恢复这批事项的默认提醒", None, None),
        ("这些待办别再提醒我", None, Some(0)),
        ("查询结果中的任务截止时间前七天提醒", None, Some(10080)),
    ] {
        let edit = AgendaReminder::local(input).unwrap().unwrap();
        assert!(AgendaReminder::refers(input));
        assert_eq!(edit.kind.as_deref(), kind);
        assert_eq!(edit.minutes, minutes);
    }
    for input in [
        "看看这些事项的提醒",
        "上次查到的作业还有多少提醒？",
        "给这条提前两小时提醒",
        "所有作业提前两小时提醒",
        "收录这些作业并提前三小时提醒",
    ] {
        assert!(!AgendaReminder::refers(input), "{input}");
        assert!(AgendaReminder::local(input).unwrap().is_none(), "{input}");
    }
    assert!(AgendaReminder::local("这些事项提前0分钟提醒").is_err());
    assert!(AgendaReminder::local("这些事项提前8天提醒").is_err());
}

#[test]
fn item_phrases_support_restore_mute_half_hour_and_numerals() {
    for (phrase, minutes) in [
        ("提前３０分钟提醒。", Some(30)),
        ("到期前半个小时提醒我吧", Some(30)),
        ("截止前二十五分钟提醒", Some(25)),
        ("提前十分钟提醒一下", Some(10)),
        ("提前七日提醒", Some(10080)),
        ("关闭截止提醒", Some(0)),
        ("不用再提醒我", Some(0)),
        ("恢复原来的提醒", None),
        ("恢复默认提醒", None),
    ] {
        assert!(AgendaReminder::item_cue(phrase));
        let edit = AgendaReminder::local_item(phrase, Some("EVENT"))
            .unwrap()
            .unwrap();
        assert_eq!(edit.kind.as_deref(), Some("EVENT"));
        assert_eq!(edit.minutes, minutes);
    }
    assert!(!AgendaReminder::item_cue("查看提醒记录"));
    assert!(!AgendaReminder::item_cue("把这条标记为已处理"));
    assert!(AgendaReminder::local_item("提前半天提醒", None)
        .unwrap()
        .is_none());
    assert!(AgendaReminder::local_item("提前2小时提醒并标完成", None)
        .unwrap()
        .is_none());
    assert!(AgendaReminder::new(Some(-1), None).is_err());
    assert!(AgendaReminder::new(Some(10081), None).is_err());
}

#[test]
fn model_may_never_select_targets_or_omit_minutes() {
    assert_eq!(
        AgendaReminder::parse_model(r#"{"minutes":80}"#, None)
            .unwrap()
            .description(),
        "提前 1 小时 20 分钟提醒"
    );
    assert_eq!(
        AgendaReminder::parse_model(r#"{"minutes":0}"#, None)
            .unwrap()
            .description(),
        "关闭截止提醒"
    );
    assert_eq!(
        AgendaReminder::parse_model(r#"{"minutes":null}"#, None)
            .unwrap()
            .description(),
        "恢复按现行规则计算提醒"
    );
    for invalid in [
        "{}",
        "null",
        "[120]",
        r#"{"minutes":"5"}"#,
        r#"{"minutes":true}"#,
        r#"{"minutes":-1}"#,
        r#"{"minutes":10081}"#,
        r#"{"minutes":1.25}"#,
        r#"{"minutes":0,"id":9}"#,
        r#"{"minutes":0,"minutes":20}"#,
        r#"{"unsupported":true}"#,
        r#"{"minutes":0} extra"#,
    ] {
        assert!(
            AgendaReminder::parse_model(invalid, None).is_err(),
            "{invalid}"
        );
    }
}

#[test]
fn confirmed_changes_apply_atomically_and_preserve_already_sent_receipts() {
    let now = local(15, 11, 0);
    let mut book = inbox(vec![
        item(1, "HOMEWORK", now + 4 * HOUR),
        item(2, "HOMEWORK", now + 5 * HOUR),
    ]);
    book.items[0].reminded = book.items[0].due;
    let targets: Vec<_> = book
        .items
        .iter()
        .filter_map(|i| reminder_target(&book, i, now))
        .collect();
    assert_eq!(targets.len(), 2);
    let edit = AgendaReminder::new(Some(45), Some("HOMEWORK".into())).unwrap();
    let wrong = AgendaReminder::new(Some(45), Some("EVENT".into())).unwrap();
    assert!(!apply_reminder(&mut book, &targets, &wrong, now).unwrap());
    assert!(!apply_reminder(&mut book, &[], &edit, now).unwrap());
    assert!(!apply_reminder(&mut book, &targets, &edit, now + 4 * HOUR).unwrap());
    book.items[1].title.push('!');
    let stale = book.clone();
    assert!(!apply_reminder(&mut book, &targets, &edit, now).unwrap());
    assert_eq!(book, stale);
    book.items[1].title.pop();
    assert!(apply_reminder(&mut book, &targets, &edit, now).unwrap());
    assert!(book.items.iter().all(|i| i.reminder_override == Some(45)));
    assert_eq!(book.items[0].reminded, book.items[0].due);
    assert_eq!(pending(&book, &Progress::default(), now)[0].id, 2);
    assert!(!apply_reminder(&mut book, &targets, &edit, now).unwrap());
    let reset = AgendaReminder::new(None, None).unwrap();
    assert!(!apply_reminder(&mut book, &targets, &reset, now).unwrap());
    let fresh: Vec<_> = targets
        .iter()
        .filter_map(|t| reminder_target_ref(&book, &t.reference(), now))
        .collect();
    assert!(apply_reminder(&mut book, &fresh, &reset, now).unwrap());
    assert!(book.items.iter().all(|i| i.reminder_override.is_none()));
}

#[test]
fn edits_require_current_exact_live_targets_even_when_unmuting() {
    let now = local(15, 10, 0);
    let mut book = homework();
    book.items[0].reminder_override = Some(0);
    let target = reminder_target(&book, &book.items[0], now).unwrap();
    assert_eq!(target.previous, Some(0));
    let edit = AgendaReminder::new(None, None).unwrap();
    book.items[0].sample = true;
    assert!(reminder_target(&book, &book.items[0], now).is_none());
    book.items[0].sample = false;
    book.items[0].evidence[0].key = "b".repeat(64);
    assert!(!apply_reminder(&mut book, &[target], &edit, now).unwrap());
    book.items[0].local_deadline = format!("2027-01-17\t\t{now}");
    assert!(reminder_target(&book, &book.items[0], now).is_none());
    assert_eq!(book.items[0].reminder_override, Some(0));
}
