use super::*;
use crate::test_support::{chat_inbox, Temp};
use easyddl_rules::{ChatAddition, Scope};
use easyddl_store::{read_properties, write_properties};
use plan::{build, Pass, Query};
use state::WechatCoverage;

fn date(s: &str) -> NaiveDate {
    s.parse().unwrap()
}

#[test]
fn local_mode_never_reuses_a_model_term_and_consent_is_one_shot() {
    use crate::bridge::Cancel;
    let temp = Temp::new();
    let inbox = chat_inbox("QQ", &["HOMEWORK"], &[]);
    let ctx = Context::all(temp.path(), &inbox, "QQ", now()).remove(0);
    let saved = State {
        plan: Some(build(&ctx, &["自测提示词".into()], &[], true, 1)),
        ..Default::default()
    };
    let local = plan::select(temp.path(), &ctx, &saved, 10, &Cancel::default()).unwrap();
    assert!(!local.used_model);
    assert!(!local.base.contains(&Query::new("自测提示词", true)));
    // Cached lookups require consent too. This path never reads a credential.
    ctx.model.store(true, Ordering::Release);
    let remote = plan::select(temp.path(), &ctx, &saved, 10, &Cancel::default()).unwrap();
    assert!(remote.used_model);
    assert!(remote.base.contains(&Query::new("自测提示词", true)));
    let mut service = History::default();
    service.set_model_enabled(true);
    assert!(service
        .start(
            temp.path(),
            Path::new(""),
            &inbox,
            Choice::Index("QQ", 9),
            HistoryMode::Append
        )
        .is_err());
    assert!(!service.next_model);
}

#[test]
fn java_homework_window_handles_month_end_future_and_overlap() {
    let today = date("2026-12-04");
    assert_eq!(homework_start(today, None), date("2026-08-04"));
    assert_eq!(
        homework_start(today, Some(date("2026-11-29"))),
        date("2026-11-27")
    );
    assert_eq!(
        homework_start(today, Some(date("2026-07-04"))),
        date("2026-08-04")
    );
    assert_eq!(
        homework_start(today, Some(date("2026-12-05"))),
        date("2026-08-04")
    );
    assert_eq!(homework_start(date("2024-06-30"), None), date("2024-02-29"));
    assert_eq!(homework_start(date("2026-03-31"), None), date("2025-11-30"));
}

#[test]
fn java_evidence_keys_keep_word_boundaries_and_match_legacy() {
    let protocol = "wechat-copy";
    let a = evidence_key(
        protocol,
        " 工 程 制图 ",
        " 第3次作业已发布\n配套文件  AB C ",
        123,
    );
    assert_eq!(
        a,
        "wechat-copy:2:工程制图\n123\n第3次作业已发布 配套文件 AB C"
    );
    assert_ne!(
        a,
        evidence_key(protocol, "工程制图", "第3次作业已发布\n配套文件 A BC", 123)
    );
    assert_eq!(
        legacy_evidence_key(protocol, "工 程制图", "AB C", 123),
        legacy_evidence_key(protocol, "工程制图", "A BC", 123)
    );
    assert_eq!(
        evidence_key("qq-history", "A\tB", "公式\u{3000}a\u{000b}b", 123),
        "qq-history:2:AB\n123\n公式\u{3000}a b"
    );
}

#[test]
fn plan_uses_required_terms_limits_model_and_learning() {
    let dir = Temp::new();
    let inbox = chat_inbox(
        "WECHAT",
        &["HOMEWORK", "EVENT", "REFERENCE"],
        &["工程制图讨论群"],
    );
    let mut ctx = Context::all(dir.path(), &inbox, "WECHAT", now()).remove(0);
    assert_eq!(
        ctx.scope,
        "4\n[HOMEWORK, EVENT, REFERENCE]\n\n\n工程制图讨论群"
    );
    let local = build(&ctx, &[], &[], false, 100);
    assert_eq!(
        local
            .base
            .iter()
            .map(|q| q.term.as_str())
            .collect::<Vec<_>>(),
        [
            "作业",
            "报名",
            "资料",
            "论文",
            "实验报告",
            "补交",
            "取消",
            "改期"
        ]
    );
    assert!(!local.used_model);
    assert_eq!(local.retry_after, 0);
    let fallback = build(&ctx, &["\u{1f}".into(), "x".repeat(11)], &[], true, 100);
    assert_eq!(fallback.retry_after, 3_600_100);
    ctx.learned.insert("第{n}次课后练习".into());
    let remote = build(
        &ctx,
        &["小测".into(), "过长建议".repeat(6)],
        &["活动".into()],
        true,
        100,
    );
    assert!(remote.used_model);
    assert_eq!(remote.retry_after, 0);
    assert!(remote.base.contains(&Query::new("小测", true)));
    assert!(remote.base.contains(&Query::new("活动", false)));
    assert_eq!(remote.base.len(), 8);
    let learned = remote.terms(&[
        "论文".into(),
        "课后练习".into(),
        "课程报告".into(),
        "课程任务".into(),
    ]);
    assert_eq!(learned.len(), 10);
    assert_eq!(learned.last().unwrap(), &Query::new("课程报告", true));
    assert_eq!(
        remote
            .terms(&patterns::search_cues_for(&remote.learned))
            .len(),
        9
    );
}

#[test]
fn saved_properties_round_trip_and_reject_damaged_plan() {
    let dir = Temp::new();
    let inbox = chat_inbox("WECHAT", &["HOMEWORK"], &["工程制图"]);
    let ctx = Context::all(dir.path(), &inbox, "WECHAT", now()).remove(0);
    let stamp = now();
    let plan = build(&ctx, &[], &[], false, stamp);
    let mut pass = Pass::new(date("2026-12-04"), "2026-08-04".into(), plan.base.len());
    pass.record(true, true);
    pass.record(false, true);
    let state = State {
        plan: Some(plan),
        checked_at: stamp,
        bindings: BTreeMap::from([("工程制图".into(), "工程制图".into())]),
        ambiguous: BTreeSet::from(["重名群".into()]),
        missing: BTreeSet::from(["失联群".into()]),
        newest: stamp - 300_000,
        covered: Some(date("2026-12-01")),
        pass: Some(pass),
        next_at: stamp + 120_000,
        state: "FOCUS".into(),
        checked_groups: 3,
        partial: true,
        wechat: Some(WechatCoverage {
            originals: 15,
            unread: 2,
            unclear: 1,
        }),
        foreground_only: true,
    };
    state.save(&ctx.path).unwrap();
    let mut props = read_properties(&ctx.path).unwrap();
    assert_eq!(props["pass.depths"], "-1,6,3,3");
    assert_eq!(props["pass.next"], "2");
    assert_eq!(props["wechat.unclearRooms"], "1");
    assert_eq!(State::read(&ctx.path), state);
    assert!(!state.due(&ctx, stamp));
    assert!(state.due(&ctx, stamp + 120_000));
    assert!(state.due(&ctx, stamp - 1_900_000));
    props.insert("pass.next".into(), "0".into());
    write_properties(&ctx.path, &props).unwrap();
    let state = State::read(&ctx.path);
    assert!(state.pass.is_none());
    assert_eq!(state.checked_at, stamp);
    props.insert("term.1".into(), "x\nbroken".into());
    write_properties(&ctx.path, &props).unwrap();
    assert_eq!(State::read(&ctx.path), State::default());
}

#[test]
fn separate_rules_isolate_coverage_and_prompt_token() {
    let dir = Temp::new();
    let mut inbox = chat_inbox("QQ", &["HOMEWORK"], &[]);
    let mut full = Rule::from_inbox(&inbox);
    full.append_chat(ChatAddition {
        source: "QQ".into(),
        groups: vec!["活动组".into()],
        scope: Scope::new(&["EVENT"]),
        ..Default::default()
    })
    .unwrap();
    full.write(&mut inbox).unwrap();
    let contexts = Context::all(dir.path(), &inbox, "QQ", now());
    assert_eq!(contexts.len(), 2);
    assert!(contexts[0].path.ends_with("qq-history.properties"));
    let suffix = hash("4\n[EVENT]\n\n\n活动组");
    assert!(contexts[1]
        .path
        .ends_with(format!("qq-history.properties.{suffix}")));
    let state = State {
        plan: Some(build(&contexts[1], &[], &[], false, 1)),
        checked_at: 1000,
        state: "LOGIN_REQUIRED".into(),
        ..Default::default()
    };
    state.save(&contexts[1].path).unwrap();
    let list = history(dir.path(), &inbox, "QQ");
    assert_eq!(list[0].checked_at, 0);
    assert!(list[1].needs_client);
    assert_eq!(list[1].groups, ["活动组"]);
    assert!(list[1].detail.contains("登录"));
    assert!(
        list[0].full_prompt.contains("作业日期范围")
            && !list[1].full_prompt.contains("作业日期范围")
    );
    let old = list[0].token.clone();
    assert!(set_qq_course(dir.path(), &"新".repeat(61)).is_err());
    assert!(set_qq_course(dir.path(), "新\n课").is_err());
    set_qq_course(dir.path(), " 物理实验 ").unwrap();
    let list = history(dir.path(), &inbox, "QQ");
    assert_ne!(list[0].token, old);
    assert_eq!(list[1].checked_at, 1000);
    assert_eq!(qq_course(dir.path()), "物理实验");
}

#[test]
fn course_receipts_require_fresh_confirmed_unambiguous_proof() {
    let temp = Temp::new();
    let stamp = now();
    let mut inbox = chat_inbox("QQ", &["HOMEWORK"], &[]);
    let mut full = Rule::from_inbox(&inbox);
    full.current_qq_courses = true;
    full.write(&mut inbox).unwrap();
    let mut roster = Roster::verified("2026-2027秋季学期", &["工程制图".into()], stamp).unwrap();
    roster
        .targets
        .insert("工程制图".into(), "course/class".into());
    roster.save(temp.path()).unwrap();
    let ctx = Context::all(temp.path(), &inbox, "QQ", stamp).remove(0);
    let title = "26秋工程制图课程群";
    let mut state = State {
        plan: Some(build(&ctx, &[], &[], false, stamp)),
        checked_at: stamp,
        state: "DONE".into(),
        bindings: BTreeMap::from([("工程制图".into(), title.into())]),
        ..Default::default()
    };
    state.save(&ctx.path).unwrap();
    let expected = BTreeMap::from([(group_key("QQ", title), "course/class".into())]);
    assert_eq!(verified_course_groups(temp.path(), &inbox, stamp), expected);
    assert_eq!(
        verified_course_groups_with(temp.path(), &inbox, &roster, stamp),
        expected
    );
    assert!(verified_course_groups_for(temp.path(), &inbox, "WECHAT", stamp).is_empty());
    assert!(
        verified_course_groups(temp.path(), &inbox, stamp + 8 * 24 * 60 * 60 * 1000).is_empty()
    );
    let mut other = roster.clone();
    other.term = "2027-2028秋季学期".into();
    assert!(verified_course_groups_with(temp.path(), &inbox, &other, stamp).is_empty());
    state.ambiguous.insert("工程制图".into());
    state.save(&ctx.path).unwrap();
    assert!(verified_course_groups(temp.path(), &inbox, stamp).is_empty());
    state.ambiguous.clear();
    state.missing.insert("工程制图".into());
    state.save(&ctx.path).unwrap();
    assert!(verified_course_groups(temp.path(), &inbox, stamp).is_empty());
}
