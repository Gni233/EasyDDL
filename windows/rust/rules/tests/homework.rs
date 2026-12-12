use easyddl_domain::{Evidence, Inbox, Input, Item};
use easyddl_rules::*;

fn homework(title: &str) -> Item {
    Item {
        id: 7,
        kind: "HOMEWORK".into(),
        title: title.into(),
        due: Some(1_800_000_000_000),
        evidence: vec![Evidence {
            channel: "CHAOXING".into(),
            origin: "离散数学".into(),
            ..Evidence::default()
        }],
        ..Item::default()
    }
}

#[test]
fn first_run_combines_semester_sources_formatting_and_two_alerts() {
    let mut inbox = Inbox::default();
    let original = inbox.clone();
    let plan = preview(&inbox, INTAKE_EXAMPLE).unwrap();
    assert_eq!(inbox, original);
    assert!(requests_rule_plan(INTAKE_EXAMPLE));
    assert_eq!(
        plan.intake.sources,
        ["CHAOXING", "QQ", "WECHAT"].map(String::from).into()
    );
    assert_eq!(plan.intake.kinds, ["HOMEWORK".to_owned()].into());
    assert!(plan.intake.keywords.is_empty());
    assert!(plan.intake.current_qq_courses);
    assert!(plan.intake.course_homework("UCAS"));
    assert!(!plan.intake.course_homework("CHAOXING"));
    assert_eq!(plan.intake.course_providers, ["UCAS".to_owned()].into());
    assert!(plan.intake.scopes.is_empty());
    assert_eq!(plan.items.rules.len(), 2);
    assert_eq!(plan.items.rules[0].title, "{course}:{chapter}/{content}");
    assert_eq!(plan.items.rules[1].reminder_offsets, [1440, 120]);
    assert!(
        plan.preview.contains("国科大在线、微信、QQ 的作业"),
        "{}",
        plan.preview
    );
    assert!(plan.preview.contains("学科:章次/内容"));
    assert!(plan.preview.contains("提前 24 小时、2 小时各提醒一次"));
    assert!(!plan.preview.contains("默认提前"));
    assert!(plan.preview.contains("合并"));
    apply(&mut inbox, &plan).unwrap();
    assert_eq!(Rule::from_inbox(&inbox), plan.intake);
    assert_eq!(ItemRules::from_inbox(&inbox), plan.items);
    assert_eq!(
        Rule::decode_intake(&plan.intake.encode_intake()).unwrap(),
        plan.intake
    );
    assert_eq!(
        ItemRules::stored(&plan.items.json().to_string()).unwrap(),
        plan.items
    );
    for (title, expected) in [
        ("离散数学第8章 关系与函数", "离散数学:第8章/关系与函数"),
        ("关系与函数", "离散数学:关系与函数"),
        ("第8章", "离散数学:第8章"),
        ("第2章 - 第3章", "离散数学:第2章 - 第3章"),
    ] {
        let item = homework(title);
        assert_eq!(formatted_title(&inbox, &item), expected);
        assert_eq!(reminder_leads(&inbox, &item), [1440, 120]);
        assert_eq!(item.title, title);
    }
    let mut item = homework("练习");
    item.reminder_override = Some(0);
    assert_eq!(reminder_leads(&inbox, &item), [0]);
    assert!(apply(&mut inbox, &plan).is_err());
    let token = undo_token(&inbox).unwrap();
    assert!(undo_confirmed(&mut inbox, "wrong").is_err());
    assert_eq!(undo_token(&inbox), Some(token));
    undo_last(&mut inbox).unwrap();
    assert_eq!(inbox, original);
    assert!(undo_last(&mut inbox).is_err());
}

#[test]
fn titles_only_use_unambiguous_originals() {
    let plan = preview(&Inbox::default(), r"作业标题采用“学科:章次\内容”").unwrap();
    let mut item = homework("课程:离散数学");
    item.evidence=vec![Evidence{channel:"WECHAT".into(),origin:"通知群".into(),body:"课程：离散数学\n章节：第八章\n作业标题：关系与函数，证明题\n提交截止时间：2026-12-06 20:00".into(),..Evidence::default()}];
    assert_eq!(
        plan.items.display(&item).title,
        r"离散数学:第八章\关系与函数，证明题"
    );
    item.evidence.push(Evidence {
        channel: "QQ".into(),
        origin: "群组".into(),
        body: "学科：计算机组成原理\n章次：第二章".into(),
        ..Evidence::default()
    });
    assert!(Facts::from_item(&item).course.is_empty());
    assert!(Facts::from_item(&item).chapter.is_empty());
    item.evidence.push(Evidence {
        channel: "CHAOXING".into(),
        origin: "离散数学".into(),
        ..Evidence::default()
    });
    assert_eq!(
        plan.items.display(&item).title,
        "离散数学:关系与函数，证明题"
    );
    item.evidence[1].approximate = true;
    assert_eq!(
        plan.items.display(&item).title,
        r"离散数学:第八章\关系与函数，证明题"
    );
    let mut unrelated = homework("作业标题：三角函数");
    unrelated.evidence[0].origin = "国科大在线".into();
    assert_eq!(plan.items.display(&unrelated).title, unrelated.title);
    assert!(
        explicit_homework_title("作业标题：共享标题\n第1次作业：分析\n第2次作业：实验").is_empty()
    );
}

#[test]
fn other_phrasings_and_kinds_are_composable() {
    let mut inbox = Inbox::default();
    let p=preview(&inbox,"只汇入本学期 QQ 课程群作业；作业标题改成「课程：章节/内容」；所有作业提前一天和半小时各提醒一次").unwrap();
    assert_eq!(p.intake.sources, ["QQ".to_owned()].into());
    assert!(p.intake.current_qq_courses);
    assert_eq!(p.items.reminder_leads(&homework("练习"), 0), [1440, 30]);
    apply(&mut inbox, &p).unwrap();
    let p = preview(&inbox, "以后所有报名提前两小时提醒；所有作业取消提醒").unwrap();
    assert_eq!(p.intake, Rule::from_inbox(&inbox));
    assert_eq!(p.items.reminder_leads(&homework("报告"), 10), [0]);
    assert_eq!(
        p.items.reminder_leads(
            &Item {
                kind: "EVENT".into(),
                ..Item::default()
            },
            10
        ),
        [120]
    );
    assert_eq!(
        p.items.reminder_leads(
            &Item {
                kind: "SCHEDULE".into(),
                ..Item::default()
            },
            10
        ),
        [10]
    );
    assert_eq!(
        parse_reminder_leads("提前 2 小时、24小时和 2小时都提醒一次").unwrap(),
        [1440, 120]
    );
    assert_eq!(
        parse_reminder_leads("截止前一小时二十分钟提醒我").unwrap(),
        [80]
    );
    assert_eq!(parse_reminder_leads("提前一个半小时提醒").unwrap(), [90]);
    for bad in [
        "提前0分钟提醒",
        "提前8天提醒",
        "提前两小时或一小时提醒",
        "提前两次提醒",
        "提前三十秒提醒",
        "提前99999999天提醒",
    ] {
        assert!(parse_reminder_leads(bad).is_err(), "{bad}");
    }
}

#[test]
fn direct_admission_is_separate_from_course_verification() {
    let rule = preview(&Inbox::default(), INTAKE_EXAMPLE).unwrap().intake;
    let mut input = Input {
        kind: "HOMEWORK".into(),
        evidence: Evidence {
            channel: "QQ".into(),
            origin: "课程群".into(),
            body: "课程作业".into(),
            ..Evidence::default()
        },
        ..Input::default()
    };
    assert!(!rule.accepts_input(&input, "HOMEWORK", ""));
    input.extra.insert("courseMatch".into(), "true".into());
    assert!(rule.authorizes(&input));
    assert!(rule.accepts_input(&input, "HOMEWORK", ""));
    assert!(!rule.accepts_input(&input, "EVENT", ""));
    input.evidence.channel = "CHAOXING".into();
    input.extra.insert("provider".into(), "CHAOXING".into());
    assert!(!rule.authorizes(&input));
    input.extra.insert("provider".into(), "UCAS".into());
    assert!(rule.accepts_input(&input, "HOMEWORK", ""));
}
