use super::*;
use easyddl_sources::Action;

fn extract(effects: &[Effect]) -> (&Action, Receipt) {
    let [Effect::Source { action, receipt }] = effects else {
        panic!("missing source effect");
    };
    (action, *receipt)
}

#[test]
fn ordinary_history_requires_dialog_and_retires_old_handles_only() {
    let mut f = Fixture::new(false);
    f.wechat();
    assert!(f.ask("完整补查微信近4个月聊天记录").is_empty());
    let before = f.chat.transcript().len();
    let button = f.label("补查微信");
    let effects = f.press(button);
    let (action, receipt) = extract(&effects);
    assert!(matches!(action,Action::History{source,index:0,full:true} if source=="WECHAT"));
    assert_eq!(f.chat.pending_sources(), 1);
    assert_eq!(f.chat.transcript().len(), before + 1);
    assert_eq!(f.latest().kind, ReplyKind::Working);
    assert!(f.press(button).is_empty());
    let sources = f.label("查看来源");
    assert_eq!(
        f.press(sources),
        [Effect::Sources {
            source: String::new()
        }]
    );
    f.chat.finish(receipt, Outcome::Cancelled, "", NOW + 8);
    assert_eq!(f.latest().kind, ReplyKind::Cancelled);
    assert_eq!(f.chat.pending_sources(), 0);
    let rev = f.chat.revision();
    f.chat.finish(
        receipt,
        Outcome::Succeeded { added: 12 },
        "伪造的重复回执",
        NOW + 9,
    );
    assert_eq!(f.chat.revision(), rev);
    assert_eq!(f.latest().kind, ReplyKind::Cancelled);
    assert!(f.press(button).is_empty());
    assert_ne!(f.label("补查微信"), button);
    f.no_external_calls();
}

#[test]
fn source_check_completion_has_matching_items_and_no_editor_side_effects() {
    let mut f = Fixture::new(false);
    f.item();
    f.chat.set_connections(vec![Connection {
        key: "course:UCAS".into(),
        label: "国科大在线".into(),
        configured: true,
        ..Default::default()
    }]);
    let before = f.inbox.clone();
    assert!(f.ask("看看汇入状态").is_empty());
    let effects = f.press(f.label("检查全部"));
    let (action, receipt) = extract(&effects);
    assert_eq!(action, &Action::CheckAll);
    let progress = f.latest().id;
    f.chat.open(Context::Item(1), "保留草稿");
    let result = Checked {
        request: 51,
        target: "ALL".into(),
        outcome: Outcome::Partial { added: 1 },
        text: "模拟部分检查结果".into(),
        ids: vec![1],
    };
    f.chat.finish_checked(receipt, &result, NOW + 45);
    assert!(f.chat.transcript().is_empty());
    assert_eq!(f.chat.draft(), "保留草稿");
    f.chat.open(Context::General, "");
    assert_eq!(f.latest().id, progress);
    assert_eq!(f.latest().at, NOW + 45);
    assert_eq!(f.latest().text, result.text);
    assert_ne!(f.latest().kind, ReplyKind::Applied);
    assert_eq!(f.press(f.label("查看事项")), [Effect::Items(vec![1])]);
    assert_eq!(f.inbox, before);
    f.no_external_calls();
}

#[test]
fn completed_source_cannot_reactivate_superseded_buttons() {
    let mut f = Fixture::new(false);
    f.wechat();
    f.ask("完整补查微信近4个月聊天记录");
    let effects = f.press(f.label("补查微信"));
    let (_, receipt) = extract(&effects);
    let pending = f.latest().id;
    f.ask("帮助");
    let latest = f.latest().clone();
    f.chat
        .finish(receipt, Outcome::Failed, "模拟检查失败", NOW + 25);
    assert_eq!(f.latest(), &latest);
    let completed = f
        .chat
        .transcript()
        .iter()
        .find(|m| m.id == pending)
        .unwrap();
    assert!(completed.buttons.is_empty());
    assert_eq!(completed.kind, ReplyKind::Error);
    assert_eq!(completed.text, "模拟检查失败");
    assert_eq!(f.chat.pending_sources(), 0);
    f.no_external_calls();
}

#[test]
fn explicit_agent_approval_emits_confirmed_history_only_once_then_receives_bounded_status() {
    let mut f = Fixture::agent();
    f.wechat();
    f.queue([
        tool("propose_chat_check", json!({"source":"微信"})),
        answer("已完成全部补查。"),
    ]);
    assert!(f
        .ask("查找10月17日微信群布置的模拟作业，之前没有汇入")
        .is_empty());
    assert!(f.poll().is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Preview, "{}", f.latest().text);
    assert!(f.latest().text.contains("实验课程"));
    let approve = f.button(ButtonKind::Confirm);
    let effects = f.press(approve);
    let (action, receipt) = extract(&effects);
    assert!(
        matches!(action,Action::HistoryConfirmed{source,full:true,index:0} if source=="WECHAT")
    );
    assert!(f.press(approve).is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Working);
    assert!(!f.buttons().any(|b| b.kind == ButtonKind::Continue));
    let local_only = "模拟部分成功，仅本地可见的原文标记";
    f.chat
        .finish(receipt, Outcome::Partial { added: 2 }, local_only, NOW + 13);
    assert_eq!(f.latest().text, local_only);
    let resume = f.button(ButtonKind::Continue);
    let before = f.chat.revision();
    f.chat
        .finish(receipt, Outcome::Succeeded { added: 9 }, "重复", NOW + 14);
    assert_eq!(f.chat.revision(), before);
    f.press(resume);
    f.poll();
    assert!(!f.latest().text.contains("完成全部"));
    let requests = f.script.requests.lock().unwrap();
    assert_eq!(requests.len(), 2);
    let messages = &requests[1]["messages"].to_string();
    assert!(messages.contains("partial"));
    assert!(!messages.contains(local_only));
}

#[test]
fn agent_history_without_approval_never_reaches_the_host() {
    let mut f = Fixture::agent();
    f.wechat();
    f.queue([tool(
        "propose_chat_check",
        json!({"source":"微信","group":"实验课程"}),
    )]);
    f.ask("请补查微信群「实验课程」的作业");
    assert!(f.poll().is_empty());
    let old = f.button(ButtonKind::Confirm);
    assert!(f.click(ButtonKind::Cancel).is_empty());
    assert!(f.press(old).is_empty());
    assert_eq!(f.chat.pending_sources(), 0);
    assert_eq!(f.latest().kind, ReplyKind::Cancelled);
}

#[test]
fn reset_discards_source_callbacks_even_when_next_question_is_same() {
    let mut f = Fixture::new(false);
    f.wechat();
    let text = "完整补查微信近4个月聊天记录";
    f.ask(text);
    let first = f.press(f.label("补查微信"));
    let (_, old) = extract(&first);
    f.chat.reset();
    f.ask(text);
    let second = f.press(f.label("补查微信"));
    let (_, current) = extract(&second);
    assert_ne!(old, current);
    f.chat
        .finish(old, Outcome::Succeeded { added: 3 }, "旧回执", NOW + 12);
    assert_eq!(f.latest().kind, ReplyKind::Working);
    assert_eq!(f.chat.pending_sources(), 1);
    f.chat.finish(current, Outcome::Failed, "", NOW + 13);
    assert_eq!(f.latest().kind, ReplyKind::Error);
    f.no_external_calls();
}
