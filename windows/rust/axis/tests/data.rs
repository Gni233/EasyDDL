use chrono::{Duration, Local, NaiveDate, TimeZone};
use easyddl_axis::{Axis, DeadlineStatus, Entry, Focus};
use easyddl_dates::{self as dates, Date};
use easyddl_domain::{Evidence, Inbox, Item};

fn day(n: i64) -> NaiveDate {
    NaiveDate::from_ymd_opt(2026, 12, 10).unwrap() + Duration::days(n)
}
fn at(days: i64, h: u32, m: u32) -> i64 {
    Local
        .from_local_datetime(&day(days).and_hms_opt(h, m, 0).unwrap())
        .earliest()
        .unwrap()
        .timestamp_millis()
}
fn example(id: i64, kind: &str) -> Item {
    Item {
        id,
        kind: kind.into(),
        title: format!("事项 {id}"),
        updated: at(-1, 9, 30),
        ..Item::default()
    }
}
fn resolve(item: &Item, date: Option<Date>) -> Option<Entry> {
    Entry::from_item(item, date, item.title.clone(), at(0, 12, 0))
}

#[test]
fn pending_and_unknown_dates_are_distinguished_from_a_date_without_a_clock() {
    let homework = example(1, "HOMEWORK");
    assert!(resolve(&homework, None).is_none());
    let withdrawn = Item {
        general: "ref\tpub\t1234\tDEADLINE_PENDING".into(),
        ..example(2, "EVENT")
    };
    assert!(resolve(&withdrawn, None).is_none());
    let article = resolve(&example(3, "REFERENCE"), None).unwrap();
    assert_eq!(article.day, day(-1));
    assert_eq!(article.caption, "09:30 收录");
    assert_eq!(article.status, DeadlineStatus::Undated);
    let today = resolve(&homework, Some(Date::date_only(day(0)))).unwrap();
    assert_eq!(today.caption, dates::TIME_PENDING);
    assert_eq!(today.status, DeadlineStatus::Urgent);
    let later = resolve(&homework, Some(Date::date_only(day(1)))).unwrap();
    assert_eq!(later.status, DeadlineStatus::Future);
    let schedule = Item {
        general: format!("cal\tpub\t1234\tcalendar:1:{}\tOPEN", day(3)),
        ..example(4, "SCHEDULE")
    };
    let full = resolve(&schedule, None).unwrap();
    assert_eq!(full.day, day(3));
    assert_eq!(full.caption, "全天");
    assert_eq!(full.status, DeadlineStatus::Future);
}

#[test]
fn captions_keep_precision_changes_and_platform_state() {
    let homework = example(1, "HOMEWORK");
    let exact = dates::from_time(at(0, 20, 0), false);
    let urgent = resolve(&homework, exact).unwrap();
    assert_eq!(urgent.caption, "20:00 截止");
    assert_eq!(urgent.status, DeadlineStatus::Urgent);
    let tomorrow = resolve(&homework, dates::from_time(at(1, 12, 0), false)).unwrap();
    assert_eq!(tomorrow.status, DeadlineStatus::Urgent);
    let future = resolve(&homework, dates::from_time(at(1, 12, 1), false)).unwrap();
    assert_eq!(future.status, DeadlineStatus::Future);
    let overdue = resolve(&homework, dates::from_time(at(0, 11, 59), false)).unwrap();
    assert_eq!(overdue.status, DeadlineStatus::Past);
    assert!(!overdue.historical);
    for kind in ["SCHEDULE", "OTHER"] {
        assert_eq!(resolve(&example(2, kind), exact).unwrap().caption, "20:00");
    }
    let review = Item {
        attention: true,
        amended: true,
        ..homework.clone()
    };
    let uncertain = resolve(&review, dates::from_time(at(0, 10, 0), true)).unwrap();
    assert_eq!(uncertain.caption, "待确认 · 约 10:00 截止");
    assert_eq!(uncertain.status, DeadlineStatus::Undated);
    let changed = Item {
        general: "ref\tpub\t1234\tRESCHEDULED".into(),
        ..homework
    };
    assert_eq!(
        resolve(&changed, exact).unwrap().caption,
        "已改期 · 20:00 截止"
    );
    let closed = Item {
        general: "ref\tpub\t1234\tCANCELLED".into(),
        ..example(3, "EVENT")
    };
    let closed = resolve(&closed, exact).unwrap();
    assert!(closed.historical && closed.completed);
    assert_eq!(closed.caption, "已取消");
    assert_eq!(closed.status, DeadlineStatus::Past);
    assert_eq!(closed.clone().with_action("补交"), closed);
}

#[test]
fn processed_records_use_the_completion_time_or_the_earlier_old_timestamp() {
    let base = Item {
        done: true,
        due: Some(at(4, 12, 0)),
        ..example(1, "HOMEWORK")
    };
    let old = resolve(&base, None).unwrap();
    assert!(old.historical && old.completed);
    assert_eq!(old.day, day(-1));
    let earlier = Item {
        due: Some(at(-12, 18, 0)),
        ..base.clone()
    };
    assert_eq!(resolve(&earlier, None).unwrap().day, day(-12));
    let given = Item {
        completed_at: Some(at(-2, 18, 0)),
        ..earlier
    };
    assert_eq!(resolve(&given, None).unwrap().day, day(-2));
    let future = Item {
        completed_at: Some(at(3, 18, 0)),
        ..base
    };
    assert_eq!(resolve(&future, None).unwrap().day, day(0));
    let submitted = Item {
        submitted: true,
        completed_at: Some(at(0, 8, 40)),
        ..example(2, "HOMEWORK")
    };
    let entry = resolve(&submitted, None).unwrap();
    assert_eq!(entry.caption, "已提交");
    assert!(entry.completed);
    let event = Item {
        done: true,
        general: "ref\tpub\t1234\tCANCELLED".into(),
        ..example(3, "EVENT")
    };
    assert_eq!(resolve(&event, None).unwrap().caption, "已取消");
}

#[test]
fn official_event_title_shortening_never_rewrites_explicit_display_titles() {
    let title = "研究生院关于举办跨学科讲座的通知";
    let item = Item {
        title: title.into(),
        general: "ref\tpub\t1234\tarticle\tOPEN".into(),
        ..example(1, "EVENT")
    };
    let date = Some(Date::date_only(day(2)));
    assert_eq!(resolve(&item, date).unwrap().title, "跨学科讲座");
    let custom = "专题 · 研究生院关于举办跨学科讲座的通知";
    let formatted = Entry::from_item(&item, date, custom.into(), at(0, 12, 0)).unwrap();
    assert_eq!(formatted.title, custom);
    let manual = Item {
        general: String::new(),
        ..item
    };
    assert_eq!(resolve(&manual, date).unwrap().title, title);
}

#[test]
fn agenda_resolves_corrected_days_rules_and_keeps_presentation_order() {
    let original = at(4, 19, 0);
    let now = at(0, 12, 0);
    let corrected = Item {
        attention: true,
        due: Some(original),
        local_deadline: format!("{}\t{}\t{now}", day(0), at(0, 20, 0)),
        ..example(1, "HOMEWORK")
    };
    let received = Item {
        due: Some(at(0, 21, 0)),
        sample: true,
        ..example(2, "HOMEWORK")
    };
    let complete = Item {
        done: true,
        completed_at: Some(now),
        ..example(3, "HOMEWORK")
    };
    let omitted = Item {
        due: Some(at(0, 22, 0)),
        ..example(4, "HOMEWORK")
    };
    let mut inbox = Inbox {
        items: vec![
            corrected,
            received,
            complete,
            omitted,
            example(5, "HOMEWORK"),
        ],
        ..Inbox::default()
    };
    inbox.set(
        "rule.itemRules",
        r#"{"rules":[{"kind":"HOMEWORK","title":"{title} · {date}"}]}"#,
    );
    let mut a = Axis::default();
    let mut lookups = vec![];
    a.set_inbox_with_actions(&inbox, &[2, 1, 3, 5, 999], now, |item| {
        lookups.push(item.id);
        "补交".into()
    });
    assert_eq!(lookups, vec![1]);
    assert_eq!(a.day_for(1), Some(day(0)));
    assert_eq!(a.day_for(4), None);
    assert_eq!(a.day_for(5), None);
    assert_eq!(a.completed(day(0)), &[3]);
    let f = a.frame(620.0, 215.0, 0, Focus::default());
    assert_eq!(f.rows.iter().map(|r| r.id).collect::<Vec<_>>(), [2, 1]);
    assert_eq!(f.rows[0].caption, "21:00 截止");
    assert_eq!(f.rows[1].caption, "补交 · 20:00 截止");
    assert_eq!(f.rows[1].title, format!("事项 1 · {}", day(0)));
    assert_eq!(f.nodes[0].status, Some(DeadlineStatus::Urgent));
    assert_eq!(inbox.item(1).unwrap().due, Some(original));
    a.set_inbox(&inbox, &[1, 1, 2, 3, 3], now);
    let f = a.frame(620.0, 215.0, 100, Focus::default());
    assert_eq!(f.rows.len(), 2);
    assert_eq!(a.completed(day(0)), &[3]);
    assert_eq!(f.rows[0].caption, "20:00 截止");
}

#[test]
fn empty_or_invalid_inputs_never_create_an_actionable_date() {
    let invalid = Item {
        updated: i64::MAX,
        ..example(1, "REFERENCE")
    };
    assert!(resolve(&invalid, None).is_none());
    assert!(resolve(&example(0, "OTHER"), None).is_none());
    let mut a = Axis::default();
    let inbox = Inbox {
        items: vec![example(1, "HOMEWORK")],
        ..Inbox::default()
    };
    a.set_inbox(&inbox, &[1], at(0, 12, 0));
    assert_eq!(a.frame(620.0, 215.0, 0, Focus::default()).height, 0.0);
    a.set_items(day(0), [resolve(&example(2, "REFERENCE"), None).unwrap()]);
    for bad in [f32::NAN, f32::INFINITY, -1.0, 0.0] {
        assert_eq!(a.frame(bad, 200.0, 0, Focus::default()).height, 0.0);
        assert_eq!(a.frame(620.0, bad, 0, Focus::default()).height, 0.0);
    }
    assert!(a.frame(f32::MAX, 200.0, 0, Focus::default()).dots.len() < 1000);
}

#[test]
fn unresolved_application_conflicts_stay_off_axis_until_a_personal_correction() {
    let receipt = "a".repeat(64);
    let original = |time: &str| Evidence {
        channel: "APP".into(),
        provenance: receipt.clone(),
        time: at(-1, 8, 0),
        key: time.into(),
        body: format!("校内审批通知\n最晚送签：明天 {time}"),
        ..Evidence::default()
    };
    let mut item = example(1, "OTHER");
    item.evidence = vec![original("18:05"), original("20:05")];
    let mut inbox = Inbox {
        items: vec![item],
        ..Inbox::default()
    };
    inbox.set("rule.itemRules", r#"{"rules":[{"kind":"OTHER","source":"APP","application":{"label":"校务","key":"@KEY@"},"contains":"审批","deadlineMarker":"最晚送签"}]}"#.replace("@KEY@",&receipt));
    let now = at(0, 12, 0);
    let mut a = Axis::default();
    a.set_inbox(&inbox, &[1], now);
    assert_eq!(a.day_for(1), None);
    inbox.items[0].local_deadline = format!("{}\t\t{now}", day(1));
    a.set_inbox(&inbox, &[1], now);
    assert_eq!(a.day_for(1), Some(day(1)));
    let corrected = a.frame(620.0, 215.0, 0, Focus::default());
    assert_eq!(corrected.rows[0].caption, dates::TIME_PENDING);
    inbox.items[0].local_deadline.clear();
    inbox.items[0].done = true;
    inbox.items[0].completed_at = Some(now);
    a.set_inbox(&inbox, &[1], now);
    assert_eq!(a.completed(day(0)), &[1]);
    assert!(!a.has_pending(day(0)));
}

#[test]
fn a_source_closed_item_uses_the_archived_day_filter_without_marking_it_done() {
    let cancelled = Item {
        general: "ref\tpub\t1234\tCANCELLED".into(),
        due: Some(at(4, 10, 0)),
        ..example(1, "EVENT")
    };
    let removed = Item {
        general: "ref\tpub\t1234\tSOURCE_MISSING".into(),
        due: Some(at(4, 11, 0)),
        ..example(2, "SCHEDULE")
    };
    let inbox = Inbox {
        items: vec![cancelled, removed],
        ..Inbox::default()
    };
    let mut a = Axis::default();
    a.set_inbox(&inbox, &[1, 2], at(0, 12, 0));
    assert_eq!(a.completed(day(-1)), &[1, 2]);
    assert!(!a.has_pending(day(4)));
    assert!(a.frame(840.0, 300.0, 0, Focus::default()).rows.is_empty());
    assert!(inbox.items.iter().all(|item| !item.done && !item.submitted));
}
