use super::*;
use chrono::{Days, Timelike};
use serde_json::json;
use std::collections::BTreeSet;

#[test]
fn original_demo_civil_times_extension_and_complete_clear() {
    for anchor in [
        "2026-12-12T14:00",
        "2026-12-12T20:59",
        "2026-12-12T21:00",
        "2026-12-31T23:30",
        "2028-02-29T00:00",
    ] {
        let now = at(anchor);
        let local = Local.timestamp_millis_opt(now).unwrap();
        let day = local.date_naive() + Days::new(u64::from(local.hour() >= 21));
        let mut inbox = Inbox::default();
        let live_id = inbox.insert(row("真实示例隔离", "QQ", now));
        inbox.set("sync.journal", "synthetic-baseline");
        let live = inbox.item(live_id).unwrap().clone();
        let fields = inbox.fields.clone();
        let first = load_sample(&mut inbox, now).unwrap();
        assert_eq!(first, live_id + 1);
        assert_eq!(inbox.items.len(), 6);
        let rows = items(&inbox)
            .into_iter()
            .filter(|i| i.sample)
            .collect::<Vec<_>>();
        assert_eq!(rows.len(), 5);
        let clocks = rows
            .iter()
            .map(|i| {
                assert_eq!(i.kind, "HOMEWORK");
                assert!(i.link.is_empty() && i.reminded.is_none() && i.reminder_override.is_none());
                let ts = i.due.unwrap();
                assert!(ts > now);
                Local.timestamp_millis_opt(ts).unwrap()
            })
            .collect::<Vec<_>>();
        assert_eq!(
            clocks.iter().map(|t| t.date_naive()).collect::<Vec<_>>(),
            vec![
                day,
                day,
                day + Days::new(1),
                day + Days::new(1),
                day + Days::new(3)
            ]
        );
        assert_eq!(
            clocks
                .iter()
                .map(|t| (t.hour(), t.minute()))
                .collect::<Vec<_>>(),
            vec![(22, 0), (23, 59), (18, 0), (21, 0), (23, 0)]
        );
        assert_eq!(
            rows.iter().map(|i| i.title.as_str()).collect::<Vec<_>>(),
            vec![
                "第 6 次作业 多元函数微分",
                "小组作业 英文摘要",
                "第 4 次作业 指针与数组",
                "驻波实验报告",
                "第 8 次作业 图与树"
            ]
        );
        let proofs = rows.iter().flat_map(|i| &i.evidence).collect::<Vec<_>>();
        assert_eq!(proofs.len(), 6);
        assert_eq!(
            proofs
                .iter()
                .map(|e| e.channel.as_str())
                .collect::<Vec<_>>(),
            vec!["QQ", "WECHAT", "WECHAT", "QQ", "WECHAT", "QQ"]
        );
        for (index, e) in proofs.iter().enumerate() {
            assert_eq!(e.time, now - 5000 + (index as i64) * 1000);
            assert_eq!(e.key, hash(&format!("sample:demo-{}", e.time)));
            assert!(e.link.is_empty() && !e.approximate && e.provenance.is_empty());
        }
        assert!(sample_can_change(rows[0]));
        assert!(!sample_can_change(rows[1]));
        assert_eq!(sample_status(""), "示例 · 不发送通知");
        assert_eq!(sample_status("已处理"), "已处理 · 示例");
        assert_eq!(sample_change(&mut inbox, now + 1).unwrap(), first);
        let math = inbox.item(first).unwrap();
        assert!(math.amended);
        assert_eq!(math.evidence.len(), 3);
        let until = Local.timestamp_millis_opt(math.due.unwrap()).unwrap();
        assert_eq!(until.date_naive(), local.date_naive() + Days::new(5));
        assert_eq!((until.hour(), until.minute()), (22, 0));
        assert!(math.evidence[2].body.contains("延期到"));
        assert_eq!(
            sample_instructions(math),
            "完成第 6 章第 3、5、8 题，写出求偏导的过程。\n第 3、5、8 题请合并成一个 PDF。"
        );
        assert!(activity(math).is_empty());
        let current = inbox.clone();
        assert_eq!(sample_change(&mut inbox, now + 1).unwrap(), first);
        assert_eq!(load_sample(&mut inbox, now + 2).unwrap(), first);
        assert_eq!(inbox, current);
        assert!(updates(&inbox).is_empty());
        assert!(source_history(&inbox).items.is_empty());
        assert_eq!(clear_samples(&mut inbox, now + 3), 5);
        assert!(sample_change(&mut inbox, now + 4).is_err());
        assert_eq!(inbox.items, vec![live]);
        assert_eq!(inbox.next_id, 7);
        assert_eq!(inbox.fields, fields);
        assert_eq!(clear_samples(&mut inbox, now + 4), 0);
    }
}

#[test]
fn java_demo_proofs_and_same_millisecond_extension() {
    let mut inbox = Inbox::default();
    let now = 1_797_055_200_000;
    let first = load_sample(&mut inbox, now).unwrap();
    let keys = inbox
        .items
        .iter()
        .flat_map(|i| i.evidence.iter().map(|e| e.key.as_str()))
        .collect::<Vec<_>>();
    // Captured by a headless Java .173 fixture using the same epoch.
    assert_eq!(
        keys,
        vec![
            "f5bebcf7933f7aa190828e3f1a12162a6b757c870fcb67972ef8050666e3b5d1",
            "ca2a4d0e0a43ab0d68806a3280035b782059e9aa1fb5526266578681d0bdbd33",
            "ea90ce03ca289abf4e15346e9ecdb7d403f32145b0b7298fd0f52db8227fc35e",
            "12b78924ff90f4f95da80230c7f1678066d43b9c8d10be54bb61beaabd38cf81",
            "2684b83fb7d7bf10d1a90ad1a7bed3e57b6843788e80905ddf0f863a4557aaa5",
            "714850bcccb96ce0c0d724d1d4c22a8a8b4a6903eb4a5b63108b143f900b8dcc",
        ]
    );
    assert_eq!(
        inbox
            .items
            .iter()
            .map(|i| i.identity.as_str())
            .collect::<Vec<_>>(),
        vec![
            "sample:course:高数:work:6",
            "",
            "sample:course:c 语言:work:4",
            "",
            "sample:course:离散数学:work:8"
        ]
    );
    assert_eq!(sample_change(&mut inbox, now).unwrap(), first);
    assert_eq!(
        inbox
            .items
            .iter()
            .flat_map(|i| i.evidence.iter().map(|e| &e.key))
            .collect::<BTreeSet<_>>()
            .len(),
        7
    );
    assert_eq!(sample_change(&mut inbox, now).unwrap(), first);
    assert_eq!(inbox.item(first).unwrap().evidence.len(), 3);
}

#[test]
fn invalid_clock_or_exhausted_id_never_partially_loads_demo() {
    let mut inbox = Inbox::default();
    for now in [i64::MIN, 0, i64::MAX] {
        assert!(load_sample(&mut inbox, now).is_err());
        assert_eq!(inbox, Inbox::default());
    }
    inbox.next_id = i64::MAX - 2;
    let saved = inbox.clone();
    assert!(load_sample(&mut inbox, at("2026-12-12T14:00")).is_err());
    assert_eq!(saved, inbox);
}

#[test]
fn completion_undo_uses_fresh_projection_and_keeps_source_clock() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let id = inbox.insert(row("实验报告", "QQ", now));
    mark_changes(&Inbox::default(), &mut inbox, now);
    let before = status_target(&inbox, id).unwrap();
    let edit = StatusEdit {
        done: true,
        kind: Some("HOMEWORK".into()),
    };
    assert!(edit.applies(&before));
    let undo = apply_status_with_undo(&mut inbox, std::slice::from_ref(&before), &edit, now + 1)
        .unwrap()
        .unwrap();
    assert!(!apply_status(
        &mut inbox,
        std::slice::from_ref(&before),
        &edit.reverse(),
        now + 2
    )
    .unwrap());
    let done = inbox.item(id).unwrap();
    assert_eq!(done.updated, now);
    assert_eq!(done.completed_at, Some(now + 1));
    assert_eq!(state(done), "已处理");
    assert_eq!(update_count(&inbox), 0);
    assert!(!set_done(&mut inbox, id, true, now + 2).unwrap());
    assert!(undo.apply(&mut inbox, now + 3).unwrap());
    assert_eq!(inbox.item(id).unwrap().completed_at, None);
    assert!(!undo.apply(&mut inbox, now + 4).unwrap());
    assert!(updates(&inbox).is_empty());
    assert_eq!(edit.undo_label(), "撤销");
    assert_eq!(edit.undo_description(), "恢复为待办");
    assert_eq!(edit.undo_applied(2), "已恢复 2 项待办");
}

#[test]
fn stale_batch_rejects_entire_action_including_changed_deadline() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let a = inbox.insert(row("甲", "QQ", now));
    let b = inbox.insert(row("乙", "QQ", now));
    let edit = StatusEdit {
        done: true,
        kind: None,
    };
    let refs = [
        item_ref(&inbox, a).unwrap(),
        item_ref(&inbox, b).unwrap(),
        item_ref(&inbox, a).unwrap(),
    ];
    let targets = status_targets(&inbox, &refs, &edit);
    assert_eq!(targets.len(), 2);
    assert!(!apply_status(&mut inbox, &[], &edit, now).unwrap());
    inbox.item_mut(b).unwrap().local_deadline = "2027-01-01\t\t21".into();
    assert_eq!(status_target(&inbox, b).unwrap().due, None);
    let changed = inbox.clone();
    assert!(!apply_status(&mut inbox, &targets, &edit, now).unwrap());
    assert_eq!(inbox, changed);
    inbox.item_mut(b).unwrap().local_deadline = "~\t\t25".into();
    assert_eq!(status_target(&inbox, b).unwrap().due, targets[1].due);
    let undo = apply_status_with_undo(&mut inbox, &targets, &edit, now + 1)
        .unwrap()
        .unwrap();
    assert!(set_done(&mut inbox, b, false, now + 2).unwrap());
    let changed = inbox.clone();
    assert!(!undo.apply(&mut inbox, now + 3).unwrap());
    assert_eq!(inbox, changed);
    assert!(inbox.item(a).unwrap().done && !inbox.item(b).unwrap().done);
}

#[test]
fn source_closed_submitted_and_unknown_targets_resist_manual_edits() {
    let now = at("2026-12-12T14:00");
    for (encoded, submitted, label) in [
        ("ref\tpublisher\t11\tCANCELLED", false, "已取消"),
        (
            "ref\tpublisher\t12\tcalendar:2:2026-12-06:source:series:1\tSOURCE_MISSING",
            false,
            "日历未显示",
        ),
        ("", true, "已提交"),
    ] {
        let mut inbox = Inbox::default();
        let mut item = row("班会", "WEB", now);
        item.submitted = submitted;
        item.done = true;
        item.general = encoded.into();
        let id = inbox.insert(item);
        let before = inbox.clone();
        assert!(status_target(&inbox, id).is_none());
        assert!(!set_done(&mut inbox, id, false, now).unwrap());
        assert!(!set_done(&mut inbox, 999, true, now).unwrap());
        assert_eq!(state(inbox.item(id).unwrap()), label);
        assert_eq!(inbox, before);
    }
    let mut item = row("班会", "WEB", now);
    item.kind = "SCHEDULE".into();
    item.general = "ref\tpublisher\t10\tcalendar:2:\tREOPENED".into();
    assert_eq!(state(&item), "已恢复");
    item.general = "ref\tpublisher\t10\tcalendar:bad:\tCANCELLED".into();
    assert_eq!(status(&item), "OPEN");
}

#[test]
fn manual_reopen_protects_approval_and_preserves_user_notice_choice() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let mut approval = row("审批", "APP", now);
    approval.kind = "OTHER".into();
    approval.done = true;
    record_activity(
        &mut approval,
        Activity::new("APPROVAL_CONFIRMED", "APP", now),
    );
    let id = inbox.insert(approval);
    set_done(&mut inbox, id, false, now + 1).unwrap();
    assert_eq!(last_manual_reopen(inbox.item(id).unwrap()), now + 1);
    let mut notice = row("班级通知", "WECHAT", now);
    notice.extra.insert("noticeEnvelope".into(), "true".into());
    let id = inbox.insert(notice);
    set_done(&mut inbox, id, true, now + 2).unwrap();
    set_done(&mut inbox, id, false, now + 3).unwrap();
    let history = activity(inbox.item(id).unwrap());
    assert_eq!(history.len(), 2);
    assert!(history
        .iter()
        .all(|e| e.kind == "NOTICE_STATUS_CHOSEN" && !e.appears_in_updates()));
    assert!(updates(&inbox).is_empty());
}

#[test]
fn action_intents_are_narrow_and_model_outputs_cannot_select_rows() {
    let done = parse_status("请帮我把刚才查到的作业都标记为已处理。")
        .unwrap()
        .unwrap();
    assert!(done.done);
    assert_eq!(done.kind.as_deref(), Some("HOMEWORK"));
    let restored = parse_status("请恢复这些资料为待办！").unwrap().unwrap();
    assert!(!restored.done);
    assert_eq!(restored.kind.as_deref(), Some("REFERENCE"));
    assert!(parse_status("把这些事项移入已完成").unwrap().unwrap().done);
    assert!(
        !parse_item_status("放回待办", "SCHEDULE")
            .unwrap()
            .unwrap()
            .done
    );
    assert!(
        parse_item_status("我已处理", "EVENT")
            .unwrap()
            .unwrap()
            .done
    );
    assert!(parse_status("看看这些已完成的资料").unwrap().is_none());
    for raw in [
        "不要把这些作业标记为已完成",
        "把这些作业前两项标记为完成",
        "把这些作业标记为完成并提交",
        "把这些作业资料标记为完成",
    ] {
        assert!(parse_status(raw).is_err());
        assert!(status_from_model(raw, None, &json!({"operation":"COMPLETE"})).is_err());
    }
    let text = "可以把刚才查到的资料归到已处理那边吗";
    for question in [
        "这些作业完成标准是什么",
        "这些作业设置完成了吗？",
        "为什么这条被标为已处理了？",
        "并非让你把这些标记为完成",
        "把这些作业和资料归入已处理",
        "如果把这些标为已处理会怎样",
    ] {
        assert!(
            status_from_model(question, None, &json!({"operation":"COMPLETE"})).is_err(),
            "{question}"
        );
    }
    assert!(
        status_from_model(
            "归到已处理那边吧",
            Some("EVENT"),
            &json!({"operation":"COMPLETE"})
        )
        .unwrap()
        .done
    );
    assert!(
        !status_from_model(
            "挪回待办那边",
            Some("EVENT"),
            &json!({"operation":"RESTORE"})
        )
        .unwrap()
        .done
    );
    assert_eq!(
        status_from_model(text, None, &json!({"operation":"COMPLETE"}))
            .unwrap()
            .kind
            .as_deref(),
        Some("REFERENCE")
    );
    for bad in [
        json!({"operation":"RESTORE"}),
        json!({"operation":"COMPLETE","ids":[1]}),
        json!({"unsupported":true}),
        json!({"operation":"SUBMIT"}),
    ] {
        assert!(status_from_model(text, None, &bad).is_err());
    }
    assert!(
        status_from_model("标为已处理", Some("EVENT"), &json!({"operation":"RESTORE"})).is_err()
    );
}

#[test]
fn copied_wechat_question_and_approximate_record_are_not_visible_tasks() {
    let now = 125;
    let body = "请问 作业怎么交？";
    let mut item = row("问题", "WECHAT", now);
    item.evidence[0].origin = "测试 班".into();
    item.evidence[0].body = body.into();
    item.evidence[0].key = hash(&format!("live:wechat-copy:2:测试班\n{now}\n{body}"));
    assert!(!visible(&item));
    assert!(!visible_with(&item, |_| true));
    item.evidence[0].key = hash(&format!("live:wechat-copy:测试班\n{now}\n请问作业怎么交？"));
    assert!(!visible(&item));
    item.evidence[0].body = "任务书".into();
    item.evidence[0].key = hash(&format!("live:wechat-copy:2:测试班\n{now}\n任务书"));
    assert!(!visible(&item));
    assert!(visible_with(&item, |s| s == "任务书"));
    item.evidence[0]
        .extra
        .insert("recognizedHomework".into(), "true".into());
    assert!(visible(&item));
    item.evidence[0].approximate = true;
    assert!(!visible(&item));
    item.evidence.push(original("QQ", "直接证据", now));
    assert!(visible(&item));
}
