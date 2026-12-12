use super::*;

#[test]
fn calendar_and_chinese_clocks_share_local_instants() {
    let cases = [
        ("2026年12月1日19:00", "2026-12-01 19:00"),
        ("２０２６／１２／０１　１９：０５", "2026-12-01 19:05"),
        ("2026-12-01T23:59:18", "2026-12-01 23:59:18"),
        ("12.1 晚十点半", "2026-12-01 22:30"),
        ("12月1号 早上七点整", "2026-12-01 07:00"),
        ("11月25日 24:00", "2026-11-26 00:00"),
        ("今天中午一点二十分", "2026-11-25 13:20"),
        ("今晚十点", "2026-11-25 22:00"),
        ("明晚八点半", "2026-11-26 20:30"),
        ("明天凌晨十二点", "2026-11-26 00:00"),
        ("后天下午两点十五分", "2026-11-27 14:15"),
        ("本周一下午三时", "2026-11-23 15:00"),
        ("周一 9:05", "2026-11-30 09:05"),
        ("周三 10:00", "2026-11-25 10:00"),
        ("上周日 10:00", "2026-11-22 10:00"),
        ("这星期天 下午四点", "2026-11-29 16:00"),
        ("下周五晚上十点", "2026-12-04 22:00"),
        ("下星期六 晚上八点零五分", "2026-12-05 20:05"),
        ("1月2日 09:00", "2027-01-02 09:00"),
        ("2028-02-29 00:00", "2028-02-29 00:00"),
    ];
    for (raw, expected) in cases {
        let wanted = Some(clock(expected));
        assert_eq!(timing_value(raw, first()), wanted, "{raw}");
        assert_eq!(evaluate(raw, first()), wanted, "{raw}");
        assert_eq!(
            deadline(raw, first()),
            wanted.and_then(Date::exact_time),
            "{raw}"
        );
    }
}

#[test]
fn strict_value_rejects_invalid_calendar_clock_and_multiple_dates() {
    assert_eq!(deadline("今天 20:30:7", first()), None);
    assert_eq!(
        notice_deadline("作业截止：今天 20:30:7", first()),
        Some(date("2026-11-25"))
    );
    assert_eq!(
        revision("作业延期至今天 20:30:7", first()),
        Some(date("2026-11-25"))
    );
    assert_eq!(notice_deadline("请于今天 20:30:7前提交作业", first()), None);
    for raw in ["2026-12-0119:05:18", "11/2919:05:18", "12.319:05:18"] {
        assert!(parse_edit(raw, first()).is_err());
        assert_eq!(
            chat_signup_cutoff(&format!("报名截止：{raw}"), first()),
            Some(DeadlineField::default())
        );
    }
    for raw in [
        "",
        "2026-02-29 19:00",
        "13月31日",
        "2026年12月000日",
        "11月31日",
        "明天 24:01",
        "今晚 25:00",
        "明天23:59:60",
        "后天 12:00:001",
        "周一或周二 19:00",
        "明天 08:00 或 09:00",
        "今天下午",
        "晚上八点",
        "11月20日或11月21日",
        "https://example.org/2026-12-01",
    ] {
        assert!(timing_value(raw, first()).is_none(), "{raw}");
    }
    assert_eq!(deadline_day("10月15日、10月16日", first()), None);
    assert_eq!(deadline_day("周一周二", first()), None);
    assert_eq!(deadline("11月25日", first()), None);
    assert_eq!(deadline("明天8:00或9:00", first()), None);
    assert_eq!(
        deadline_day("链接 https://example.org/archive/1-15 明晚八点", first()),
        Some(day("2026-11-26"))
    );
    assert_eq!(deadline_day("今天", i64::MAX), None);
    assert_eq!(from_time(i64::MIN, false), None);
}

#[test]
fn homework_submission_date_does_not_borrow_a_presentation_clock() {
    let body = "期末论文作业\n保留纸质版，电子版在12月15日前发送至课程指定邮箱。\n课堂展示日期分别为11月17日、11月24日和12月1日。";
    let at = time("2026-10-13 12:00");
    let expected = Some(date("2026-12-15"));
    assert_eq!(notice_deadline(body, at), expected);
    let item = homework(vec![original("WECHAT", body, at, "notice")]);
    assert_eq!(effective(&item), expected);
    assert_eq!(exact(&item), None);
    assert_eq!(
        notice_deadline("请于12月20日23:00前提交纸质版", at),
        Some(clock("2026-12-20 23:00"))
    );
    for body in [
        "请大家11月10日来教室上课",
        "作业12月15日20:00截止，12月16日20:00前上交",
        "作业截止时间暂定为12月20日",
        "原定截止12月20日 20:00",
        "请问作业截止12月20日 20:00？",
        "作业截止时间延期至明晚八点",
        "第1次作业：截止明天 20:00\n第2次作业：请查看题目",
    ] {
        assert_eq!(notice_deadline(body, at), None, "{body}");
    }
}

#[test]
fn separate_headings_and_distinct_assignment_links_gate_a_single_task() {
    let one = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=5&clazzId=2&workId=8";
    let alias = one.replace("clazzId", "classId");
    let other = one.replace("workId=8", "workId=9");
    assert!(combined_notice(&format!("作业截止明天\n{one}\n{other}")));
    assert!(!combined_notice(&format!("作业截止明天\n{one}\n{alias}")));
    assert!(combined_notice(
        "【课程】\n１．第一份作业：截止周一；２．第二份作业：截止周二"
    ));
    assert!(!combined_notice(
        "第2次作业：明日查看\n第二次作业：截止周一"
    ));
    assert_eq!(
        revision(&format!("作业延期到明天\n{one}\n{other}"), first()),
        None
    );
    assert_eq!(
        revision("第三次作业、第四次作业均延期到明天", first()),
        None
    );
    assert_eq!(
        revision("第3次作业延期到下周二晚十点", first()),
        Some(clock("2026-12-01 22:00"))
    );
}

#[test]
fn platform_list_and_windows_have_separate_meanings() {
    assert_eq!(
        list_time("标题\n截止时间 2026-12-01 23:59:16", first()),
        Some(time("2026-12-01 23:59:16"))
    );
    assert_eq!(
        list_time("截止时间 2026-12-01 23:59:16\n无日期", first()),
        None
    );
    assert_eq!(
        list_date("标题\n截止时间 2026-12-01", first()),
        Some(date("2026-12-01"))
    );
    assert_eq!(list_time("标题\n截止时间 2026-12-01", first()), None);
    assert_eq!(
        detail_time("作答时间：2026-12-01 09:00 至 2026-12-04 20:30", first()),
        Some(time("2026-12-04 20:30"))
    );
    assert_eq!(
        detail_date("开放日期 11月1日～12月3日", first()),
        Some(date("2026-12-03"))
    );
    assert_eq!(
        detail_date("结束时间为2026-12-03T19:01", first()),
        Some(clock("2026-12-03 19:01"))
    );
    assert_eq!(
        detail_date("截止12月3日 19:00，截止12月3日 20:00", first()),
        None
    );
}

#[test]
fn captured_countdown_is_approximate_capped_and_deduplicated() {
    let at = time("2026-11-25 12:00:43");
    let body = "第八次作业\n剩余 2小时20分钟（抓取时）";
    let old = countdown(body, at).unwrap();
    assert_eq!(old.time, Some(time("2026-11-25 14:20")));
    assert!(old.approximate);
    assert_eq!(old.exact_time(), None);
    assert_eq!(evaluate("剩余 2小时20分钟", at), Some(old));
    assert_eq!(deduplication_text(body), "第八次作业\n倒计时");
    assert_eq!(deduplication_text("剩余 1小时"), "剩余 1小时");
    assert!(has_countdown("剩余时间：2 天 3 个小时 20 分钟 1 秒"));
    assert!(!has_countdown("截止 2026-12-01"));
    for (message, expected) in [
        ("剩余2天", "2026-11-27"),
        ("剩余 5小时", "2026-11-25"),
        ("剩余1天3小时", "2026-11-26"),
    ] {
        let date = countdown(&format!("标题\n{message}(抓取时)"), at).unwrap();
        assert!(date.approximate);
        assert_eq!(date.day, day(expected));
        assert_eq!(date.time, None);
    }
    for value in [
        "剩余 1分钟",
        "剩余0秒(抓取时)",
        "剩余126天(抓取时)",
        "剩余时间(抓取时)",
    ] {
        assert!(countdown(&format!("标题\n{value}"), at).is_none());
    }
    assert!(countdown("作业\n剩余 125天(抓取时)", i64::MAX).is_none());
    assert!(!newer_countdown(body, at, body, at + 120_000));
    assert!(newer_countdown(body, at, body, at + 180_000));
    assert!(!newer_countdown(body, at, body, at - 120_000));
    assert_eq!(observed_at(at, at + 300_000), at);
    assert_eq!(observed_at(at, at + 300_001), at + 300_001);
    assert_eq!(observed_at(at + 1, at), at);
}

#[test]
fn signup_cutoffs_never_borrow_a_meeting_time() {
    let at = first();
    for raw in [
        "校园开放日报名通知\n报名截止：\n开场：后天 14:30",
        "报名截止时间：待定\n活动开始：明晚八点",
        "请问报名截止时间：明天 20:00",
        "报名截止：明天 20:00\n报名截止：后天 20:00",
        "报名截止：明天 20:00？",
        "活动时间：明天 20:00",
    ] {
        assert_eq!(event_deadline(raw, at), None, "{raw}");
    }
    for (raw, expected) in [
        (
            "校园开放日报名通知\n报名截止时间延期至明晚八点\n活动开始：后天 14:30",
            clock("2026-11-26 20:00"),
        ),
        ("报名截止：\n明晚八点", clock("2026-11-26 20:00")),
        ("（二）报名截止日\n12月1日（周二）", date("2026-12-01")),
        ("报名截止 26年12月1日19:30", clock("2026-12-01 19:30")),
        ("截止日期：周六（具体时间另行通知）", date("2026-11-28")),
        ("请在明晚八点前报名", clock("2026-11-26 20:00")),
    ] {
        assert_eq!(event_deadline(raw, at), Some(expected), "{raw}");
    }
    assert_eq!(
        topic_time("开始维护 明天上午八点", at),
        Some(time("2026-11-26 08:00"))
    );
    assert_eq!(topic_time("预计开始维护 明天上午八点", at), None);
    assert_eq!(topic_time("开始于明晚八点；生效于明晚九点", at), None);
}
