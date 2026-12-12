use super::*;
use easyddl_channels as channels;

const SEMESTER:&str="汇入国科大在线、微信和QQ本学期所有作业通知，标题采用“学科:章次/内容”；所有作业提前 24 小时和2小时都提醒一次。";

#[test]
fn semester_example_is_explicit_reversible_and_never_starts_a_scan() {
    let mut f = Fixture::default();
    assert_eq!(INTAKE_EXAMPLE, SEMESTER);
    let before = f.db.clone();
    let draft = f.preview(SEMESTER);
    assert!(
        draft.text.contains("2026-08-12") && draft.text.contains("2026-12-12"),
        "{draft:?}"
    );
    assert!(draft.text.contains("24") && draft.text.contains('2'));
    assert!(
        draft.text.contains("国科大在线")
            && draft.text.contains("微信")
            && draft.text.contains("QQ")
    );
    let refine = f.label("修改要求");
    assert_eq!(
        f.session.effect_for(refine),
        Some(&Effect::Compose {
            context: Context::General,
            text: SEMESTER.into()
        })
    );
    let old = f.by(ActionKind::Confirm);
    assert_eq!(f.cancel().kind, ReplyKind::Cancelled);
    assert_eq!(f.press(old).kind, ReplyKind::Error);
    assert_eq!(f.db, before);
    let approved = f.approve(SEMESTER);
    assert!(approved.effect.is_none());
    let rule = Rule::from_inbox(&f.db);
    assert!(rule.course_homework("UCAS"));
    for source in ["CHAOXING", "QQ", "WECHAT"] {
        let route = rule.for_source(source);
        assert!(route.kinds.contains("HOMEWORK"));
        assert!(!route.kinds.contains("EVENT"));
    }
    let items = ItemRules::from_inbox(&f.db);
    assert!(items
        .rules
        .iter()
        .any(|r| r.reminder_offsets == [1440, 120]));
    assert!(items.rules.iter().any(|r| !r.title.is_empty()));
    assert!(!InstructionMemory::from_inbox(&f.db).turns.is_empty());
    let stored = f.db.clone();
    let undo = f.by(ActionKind::Undo);
    assert_eq!(f.tap("登录国科大在线").effect, Some(Effect::LoginUcas));
    assert_eq!(f.tap("授权通知").effect, Some(Effect::Notifications));
    for (label, code) in [("完整补查微信", "WECHAT"), ("完整补查QQ", "QQ")] {
        let reply = f.tap(label);
        assert_eq!(
            reply.effect,
            Some(Effect::ChatHistory {
                source: code.into(),
                index: 0,
                full: true
            })
        );
        assert!(!reply.changed);
    }
    assert_eq!(stored, f.db);
    assert_eq!(f.press(undo).kind, ReplyKind::Applied);
    assert_eq!(f.db, before);
}

#[test]
fn previews_and_history_buttons_guard_reconfigured_sources() {
    let mut f = Fixture::default();
    f.preview(SEMESTER);
    let changed = rules::preview(&f.db, "只收QQ的报名通知").unwrap();
    rules::apply(&mut f.db, &changed).unwrap();
    let prior = f.db.clone();
    assert_eq!(f.confirm().kind, ReplyKind::Error);
    assert_eq!(prior, f.db);
    let mut f = Fixture::default();
    f.approve(SEMESTER);
    let action = f.label("完整补查微信");
    let changed = rules::preview(&f.db, "只收QQ的报名通知").unwrap();
    rules::apply(&mut f.db, &changed).unwrap();
    let reply = f.press(action);
    assert_eq!(reply.kind, ReplyKind::Error, "{reply:?}");
    assert!(!reply.changed && reply.effect.is_none());
}

#[test]
fn direct_source_health_is_read_only_and_uses_stored_connections() {
    let mut f = Fixture::default();
    let empty = f.ask("看看汇入状态");
    assert_eq!(empty.kind, ReplyKind::Answer, "{empty:?}");
    assert!(empty.buttons.iter().any(|b| b.label.contains("示例")));
    f.approve(SEMESTER);
    let before = f.db.clone();
    let reply = f.ask("看看汇入状态");
    assert_eq!(reply.kind, ReplyKind::Answer, "{reply:?}");
    assert!(!reply.changed && reply.effect.is_none());
    assert_eq!(f.tap("查看来源").effect, Some(Effect::Sources));
    let history = f.ask("完整补查微信历史");
    assert_eq!(history.kind, ReplyKind::Choice, "{history:?}");
    assert!(history.effect.is_none());
    assert!(matches!(
        f.tap("完整补查微信").effect,
        Some(Effect::ChatHistory { full: true, .. })
    ));
    assert_eq!(before, f.db);
}

#[test]
fn item_rule_removal_is_independent_of_the_other_actions() {
    let mut f = Fixture::default();
    f.approve(SEMESTER);
    let shown = f.ask("查看汇入规则");
    assert_eq!(shown.kind, ReplyKind::Answer, "{shown:?}");
    assert_eq!(f.tap("移除一项规则").kind, ReplyKind::Choice);
    let choice = f.tap("提醒");
    assert_eq!(choice.kind, ReplyKind::Preview, "{choice:?}");
    assert_eq!(f.confirm().kind, ReplyKind::Applied);
    let items = ItemRules::from_inbox(&f.db);
    assert!(items.rules.iter().all(|r| r.reminder_offsets.is_empty()));
    assert!(items.rules.iter().any(|r| !r.title.is_empty()));
    assert_eq!(f.ask("撤销上次规则").kind, ReplyKind::Preview);
    assert_eq!(f.confirm().kind, ReplyKind::Applied);
    assert!(ItemRules::from_inbox(&f.db)
        .rules
        .iter()
        .any(|r| r.reminder_offsets == [1440, 120]));
}

#[test]
fn original_probe_does_not_import_even_with_unknown_source() {
    let mut f = Fixture::agenda();
    let before = f.db.clone();
    let reply = f.ask("核对QQ群「工程群」原文：电路 · 实验一\n请同学们完成并提交，详见课程说明。");
    assert_eq!(reply.ids, [1], "{reply:?}");
    let reply = f.ask("请核对原文：课程作业要求于明天晚上9点前提交实验报告。");
    assert_eq!(reply.kind, ReplyKind::Choice, "{reply:?}");
    assert!(f.tap("微信").text.contains("原文核对结果"));
    let probe = f.ask("请检查QQ原文：");
    assert_eq!(probe.kind, ReplyKind::Answer, "{probe:?}");
    assert_eq!(before, f.db);
}

#[test]
fn direct_manual_capture_preserves_user_text_and_makes_placeholders_harmless() {
    let mut f = Fixture::default();
    for text in [PASTE_EXAMPLE, PASTE_PLACEHOLDER, "【粘贴一段内容】自动处理"] {
        let reply = f.ask(text);
        assert_eq!(reply.kind, ReplyKind::Answer, "{reply:?}");
        assert!(!reply.changed && f.db.items.is_empty());
    }
    let body = "数学作业，请在周日 17:00 前提交第三章习题。";
    let reply = f.ask(&format!("{body}\r\n自动处理"));
    assert_eq!(reply.kind, ReplyKind::Applied, "{reply:?}");
    assert_eq!(f.db.items[0].evidence[0].body, body);
    assert_eq!(reply.ids, [1]);
    let duplicate = f.ask(&format!("{body}\n自动处理"));
    assert_eq!(f.db.items.len(), 1, "{duplicate:?}");
    let saved = f.db.clone();
    assert_eq!(
        f.session
            .manual(&mut f.db, "QQ", "工程群", "", "", now())
            .kind,
        ReplyKind::Error
    );
    assert_eq!(
        f.session
            .manual(&mut f.db, "UNKNOWN", "工程群", body, "", now())
            .kind,
        ReplyKind::Error
    );
    assert_eq!(f.db, saved);
}

#[test]
fn application_catalog_is_checked_and_combined_with_dedicated_setup() {
    let mut f = Fixture::default();
    let apps = channels::installed(vec![("Test.App".into(), "钉钉".into())]);
    assert_eq!(apps[0].identity, "test.app");
    let before = f.db.clone();
    let waiting = f.ask("汇入QQ作业，钉钉的审批通知");
    let Some(Effect::AppCatalog { turn }) = waiting.effect else {
        panic!("{waiting:?}");
    };
    let preview = f.session.catalog(&f.db, turn, Ok(apps.clone())).unwrap();
    assert_eq!(preview.kind, ReplyKind::Preview, "{preview:?}");
    assert!(
        preview.text.contains("钉钉") && preview.text.contains("QQ"),
        "{preview:?}"
    );
    assert_eq!(f.db, before);
    let approved = f.confirm();
    assert_eq!(approved.kind, ReplyKind::Applied, "{approved:?}");
    assert!(channels::bindings(&f.db).unwrap().contains_key("test.app"));
    assert!(Rule::from_inbox(&f.db).uses_source("QQ"));
    assert!(f.session.catalog(&f.db, turn, Ok(vec![])).is_none());
    let previous = f.db.clone();
    f.approve("停止汇入钉钉的通知");
    assert!(channels::bindings(&f.db).unwrap().is_empty());
    assert_eq!(f.tap("撤销本次更改").kind, ReplyKind::Applied);
    assert_eq!(
        f.db.get("application.bindings"),
        previous.get("application.bindings")
    );
}

#[test]
fn application_scope_callback_cannot_swap_application_identity() {
    let mut f = Fixture::default();
    let text = "汇入钉钉的审批通知";
    let apps = channels::installed(vec![("Test.App".into(), "钉钉".into())]);
    let Some(Effect::AppCatalog { turn }) = f.ask(text).effect else {
        panic!()
    };
    let mut proposed = channels::prepare_apps(&f.db, &apps, &channels::app_requests(text)).unwrap();
    proposed[0].after.as_mut().unwrap().identity = "Another.App".into();
    let reply = f
        .session
        .catalog_with_changes(&f.db, turn, apps, Ok(proposed))
        .unwrap();
    assert_eq!(reply.kind, ReplyKind::Error);
    assert_eq!(f.db, Inbox::default());
}

#[test]
fn local_agent_only_requests_and_context_changes_never_invoke_external_tools() {
    let mut f = Fixture::agenda();
    let before = f.db.clone();
    let local = examples(false);
    assert_eq!(local.len(), 3);
    assert_eq!(examples(true).len(), 4);
    for (text, context) in [
        ("界面改成黄绿色系层级色", Context::General),
        ("查看汇入规则", Context::Item(1)),
        ("查询科沿三讲座", Context::Item(1)),
        ("自动提交所有作业", Context::General),
        ("汇入QQ作业；执行脚本", Context::General),
        ("记住我是张三", Context::Deadline(2)),
    ] {
        let reply = f.in_context(text, context);
        assert_eq!(reply.kind, ReplyKind::Error, "{text} => {reply:?}");
        assert!(reply.effect.is_none());
    }
    assert_eq!(before, f.db);
}

#[test]
fn history_only_first_intake_keeps_login_and_replay_without_notification_prompt() {
    let mut f = Fixture::default();
    f.session.restrict_to_history();
    let answer = f.approve(SEMESTER);
    assert!(answer.text.contains("通知版"), "{answer:?}");
    assert_eq!(answer.buttons.first().unwrap().label, "登录国科大在线");
    assert_eq!(answer.buttons.last().unwrap().action.kind, ActionKind::Undo);
    assert!(!answer.buttons.iter().any(|b| b.label.contains("授权通知")));
    assert_eq!(f.tap("登录国科大在线").effect, Some(Effect::LoginUcas));
    for label in ["完整补查微信", "完整补查QQ"] {
        let _ = f.label(label);
    }
    f.session.reset();
    let status = f.ask("看看汇入状态");
    assert!(!status.buttons.iter().any(|b| b.label.contains("授权通知")));
    let repeated = f.ask(SEMESTER);
    assert!(!repeated
        .buttons
        .iter()
        .any(|b| b.label.contains("授权通知")));
    assert!(repeated
        .buttons
        .iter()
        .any(|b| b.label.contains("登录国科大在线")));
}
