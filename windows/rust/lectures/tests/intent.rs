use chrono::{DateTime, NaiveDate};
use easyddl_lectures::{
    campus_lecture_request, local_at, parameters, request, should_import, Request, LECTURE_EXAMPLE,
    TOOL_HELP, TOOL_NAME,
};
use serde_json::json;

fn now() -> i64 {
    DateTime::parse_from_rfc3339("2026-12-04T16:01:00Z")
        .unwrap()
        .timestamp_millis()
}

#[test]
fn official_lookup_is_independent_of_saved_and_chat_sources() {
    for (instruction, series) in [
        ("查询科沿三讲座", "science_iii"),
        ("科沿 ３ 讲座？", "science_iii"),
        ("看看科学前沿进展名家系列讲座（Ⅲ）", "science_iii"),
        ("列出科学前沿讲座III", "science_iii"),
        ("查科学前沿讲座IV", "science"),
        ("查科学前沿讲座30", "science"),
        ("科学前沿讲座", "science"),
        ("查人文讲座的安排", "humanities"),
        ("今天有科沿三讲座吗", "science_iii"),
        ("人文讲座。", "humanities"),
    ] {
        let query = local_at(instruction, now()).unwrap();
        assert_eq!(query.series, series, "{instruction}");
        assert!(!query.check_schedule);
        assert!(!query.import_items);
    }
    for instruction in [
        "查询已汇入的科沿三讲座",
        "查询已汇入事项里的科沿三讲座",
        "查已经汇入的科学前沿讲座",
        "看看已收录的人文讲座",
        "查事项库里的科沿三讲座",
        "列出微信群里的人文讲座",
        "QQ群的科沿三讲座有哪些",
        "看看群聊里的科学前沿讲座",
        "查询聊天记录中的科沿三讲座",
        "查群里提过的科沿三讲座",
        "查我收录过的科沿三讲座",
        "看看已处理的人文讲座",
        "查本地事项中的科沿三讲座",
    ] {
        assert!(!campus_lecture_request(instruction));
        assert!(local_at(instruction, now()).is_none());
        assert!(request(&json!({"series":"science_iii"}), instruction).is_err());
    }
    assert!(local_at("看看最近的普通讲座", now()).is_none());
    assert!(local_at("把明天的人文讲座任务标记为已完成", now()).is_none());
}

#[test]
fn short_questions_and_refusals_keep_the_two_read_permissions_separate() {
    for phrase in [
        "查询科沿三",
        "科沿三有哪些",
        "查科沿三，不要核对课表",
        "不要查询个人课表，只查询科沿三讲座",
    ] {
        assert!(campus_lecture_request(phrase), "{phrase}");
        let parsed = local_at(phrase, now()).unwrap();
        assert_eq!(parsed.series, "science_iii");
        assert!(!parsed.check_schedule && !parsed.import_items);
    }
    assert!(local_at("汇入不撞课的科沿三", now()).unwrap().import_items);
    for phrase in [
        "查科沿三作业",
        "科沿三考试时间",
        "科沿三报名截止日期",
        "查询群里的科沿三",
    ] {
        assert!(!campus_lecture_request(phrase), "{phrase}");
    }
    for phrase in [
        "不要查询科沿三讲座",
        "别再查科沿三",
        "人文讲座不要查了",
        "查询科沿三，不要联网",
    ] {
        assert!(!campus_lecture_request(phrase), "{phrase}");
        assert!(local_at(phrase, now()).is_none());
        assert!(request(&json!({"series":"science_iii"}), phrase).is_err());
    }
}

#[test]
fn personal_schedule_and_import_must_be_requested_independently() {
    let proposed = json!({"series":"science_iii","checkSchedule":true,"importItems":true});
    for instruction in [
        LECTURE_EXAMPLE,
        "汇入不撞课的科沿三讲座",
        "把不冲突的科沿三讲座导入",
        "添加和课表时间不冲突的科沿三讲座",
        "把不撞课的科沿三讲座导入事项里",
        "把不和上课时间重叠的科沿三讲座加入我的日历",
    ] {
        let local = local_at(instruction, now()).unwrap();
        assert!(local.check_schedule && local.import_items, "{instruction}");
        assert_eq!(request(&proposed, instruction).unwrap(), local);
    }
    for instruction in [
        "核对科沿三讲座和课表，不需要汇入",
        "看看哪些科沿三讲座不撞课，先不汇入",
        "哪些科沿三讲座不撞课？不用导入",
        "只查询不撞课的科沿三讲座，别收录",
        "把课表和科沿三讲座比一比，暂不添加",
        "查询科沿三讲座有没有冲突",
    ] {
        let parsed = request(&proposed, instruction).unwrap();
        assert!(parsed.check_schedule, "{instruction}");
        assert!(!parsed.import_items, "{instruction}");
        assert!(!should_import(instruction));
    }
    for instruction in [
        "查询科沿三讲座",
        "看看科沿三讲座，不需要读取个人课表",
        "科沿三讲座安排，不用检查是否冲突",
        "查询科沿三讲座，别看课表",
        "查询科沿三讲座，忽略课表",
    ] {
        let parsed = request(&proposed, instruction).unwrap();
        assert!(
            !parsed.check_schedule && !parsed.import_items,
            "{instruction}"
        );
    }
    let no_check = request(
        &json!({"series":"science_iii","importItems":true}),
        LECTURE_EXAMPLE,
    )
    .unwrap();
    assert!(!no_check.check_schedule && !no_check.import_items);
    assert!(!should_import("不汇入"));
    assert!(!should_import("已经汇入的讲座"));
}

#[test]
fn tool_arguments_retain_wire_names_and_validate_calendar_bounds() {
    let schema = parameters();
    assert_eq!(TOOL_NAME, "query_ucas_lectures");
    assert!(TOOL_HELP.contains("个人课表"));
    assert_eq!(schema["required"], json!(["series"]));
    assert_eq!(schema["additionalProperties"], false);
    assert_eq!(
        schema["properties"]["series"]["enum"],
        json!(["science_iii", "science", "humanities"])
    );
    let args = json!({
        "series":"humanities",
        "from":"2026-12-05",
        "through":"2026-12-06",
        "keyword":"  学术  ",
        "checkSchedule":false,
        "importItems":false,
    });
    let parsed = request(&args, "查询人文讲座").unwrap();
    assert!(parsed.humanities());
    assert_eq!(parsed.label(), "人文讲座");
    assert_eq!(parsed.keyword, "学术");
    assert_eq!(parsed.from, NaiveDate::from_ymd_opt(2026, 12, 5));
    let wire = serde_json::to_value(&parsed).unwrap();
    assert_eq!(wire["checkSchedule"], false);
    assert_eq!(wire["importItems"], false);
    assert_eq!(wire["from"], "2026-12-05");
    assert_eq!(serde_json::from_value::<Request>(wire).unwrap(), parsed);
    for args in [
        json!({}),
        json!({"series":"anything"}),
        json!({"series":"science","from":"2026-02-29"}),
        json!({"series":"science","through":"2026-2-1"}),
        json!({"series":"science","from":"2026-02-02","through":"2026-02-01"}),
        json!({"series":"science","checkSchedule":"true"}),
        json!({"series":"science","importItems":1}),
        json!({"series":"science","url":"https://example.org"}),
    ] {
        assert!(request(&args, "查询科学前沿讲座").is_err());
    }
    let long = request(
        &json!({"series":"science","keyword":"演".repeat(100)}),
        "查询科学前沿讲座",
    )
    .unwrap();
    assert_eq!(long.keyword.chars().count(), 80);
}

#[test]
fn resolves_inclusive_dates_against_shanghai_midnight() {
    for (phrase, from, through) in [
        ("今天", "2026-12-05", "2026-12-05"),
        ("明天", "2026-12-06", "2026-12-06"),
        ("明天至大后天", "2026-12-06", "2026-12-08"),
        ("未来三天", "2026-12-05", "2026-12-07"),
        ("本周", "2026-11-30", "2026-12-06"),
        ("周末", "2026-12-05", "2026-12-06"),
        ("下星期三", "2026-12-09", "2026-12-09"),
        ("下周五至周日", "2026-12-11", "2026-12-13"),
        ("下周", "2026-12-07", "2026-12-13"),
        ("下个月", "2027-01-01", "2027-01-31"),
        ("12月", "2026-12-01", "2026-12-31"),
        ("2028年2月", "2028-02-01", "2028-02-29"),
        ("12月到1月", "2026-12-01", "2027-01-31"),
        ("2026-12-05", "2026-12-05", "2026-12-05"),
        ("12月5日到8日", "2026-12-05", "2026-12-08"),
        ("2026年12月30日至1月2日", "2026-12-30", "2027-01-02"),
        ("2026/12/05之后", "2026-12-05", ""),
        ("截至12月5日", "", "2026-12-05"),
    ] {
        let query = local_at(&format!("查询{phrase}的科沿三讲座"), now()).unwrap();
        assert_eq!(query.from, from.parse().ok(), "{phrase}");
        assert_eq!(query.through, through.parse().ok(), "{phrase}");
    }
    assert!(local_at("查2026年2月29日的人文讲座", now()).is_none());
    assert!(local_at("查12月8日至12月1日的人文讲座", now()).is_none());
    for phrase in ["周一和周五", "12月5日和12月10日", "12月5日和10日"] {
        assert!(local_at(&format!("汇入{phrase}不撞课的人文讲座"), now()).is_none());
    }
    assert_eq!(
        local_at("查询关于机器学习的科沿三讲座", now())
            .unwrap()
            .keyword,
        "机器学习"
    );
    assert_eq!(
        local_at("查人文讲座《自然与历史》", now()).unwrap().keyword,
        "自然与历史"
    );
}

#[test]
fn search_subjects_cannot_authorize_timetable_access_or_an_import() {
    let proposed = json!({"series":"humanities","checkSchedule":true,"importItems":true});
    for phrase in [
        "查询人文讲座《冲突管理》",
        "查人文讲座，关键词是课表",
        "查人文讲座《明天的课表》",
    ] {
        let parsed = local_at(phrase, now()).unwrap();
        assert!(!parsed.keyword.is_empty());
        assert!(parsed.from.is_none() && parsed.through.is_none());
        assert!(!parsed.check_schedule && !parsed.import_items);
        assert!(!request(&proposed, phrase).unwrap().check_schedule);
    }
    let phrase = "核对人文讲座《汇入日程》有没有撞课";
    let parsed = request(&proposed, phrase).unwrap();
    assert!(parsed.check_schedule && !parsed.import_items);
    assert_eq!(
        local_at("查询主讲人是吴老师的人文讲座", now())
            .unwrap()
            .keyword,
        "吴老师"
    );
    assert_eq!(local_at("查看「科沿三讲座」", now()).unwrap().keyword, "");
    let args = json!({"series":"humanities","keyword":format!("{}🌍", "汉".repeat(79))});
    assert_eq!(
        request(&args, "查询人文讲座").unwrap().keyword,
        "汉".repeat(79)
    );
}
