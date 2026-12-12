use super::*;

#[test]
fn configuration_is_opt_in_and_model_changes_expire_approvals() {
    let mut f = Fixture::new(false);
    assert!(f.chat.set_agent(true).is_err());
    f.configure();
    assert!(f.chat.configured() && !f.chat.agent());
    assert_eq!(f.chat.examples().len(), 3);
    f.chat.set_agent(true).unwrap();
    assert_eq!(f.chat.examples().len(), 4);
    f.item();
    f.queue([tool("propose_status", json!({"id":1,"done":true}))]);
    f.ask("把这条标记为已处理");
    f.poll();
    let approve = f.button(ButtonKind::Confirm);
    f.chat
        .env
        .model
        .configure("https://other.invalid/v1", "another", "", false)
        .unwrap();
    f.chat.refresh_model();
    assert!(!f.chat.agent());
    assert!(f.press(approve).is_empty());
    assert!(!f.inbox.items[0].done);
    assert_eq!(f.script.requests.lock().unwrap().len(), 1);
}

#[test]
fn asynchronous_agent_is_single_flight_and_inbox_changes_are_not_overwritten() {
    let mut f = Fixture::agent();
    f.item();
    f.queue([
        tool("propose_status", json!({"id":1,"done":true})),
        answer("已提交作业。"),
    ]);
    let question = "把这条标记为已处理";
    assert!(f.ask(question).is_empty());
    assert!(f.chat.busy());
    assert_eq!(f.latest().kind, ReplyKind::Working);
    assert!(f.chat.set_agent(false).is_err());
    let rev = f.chat.revision();
    assert!(f.ask("不能抢占第一条").is_empty());
    assert_eq!(f.chat.revision(), rev);
    f.item();
    f.inbox.set("parallel", "background");
    f.chat.open(Context::General, "");
    assert!(f.poll().is_empty());
    assert_eq!(f.latest().role, Role::Agent);
    assert_eq!(f.latest().kind, ReplyKind::Preview, "{}", f.latest().text);
    let approve = f.button(ButtonKind::Confirm);
    assert!(!f.inbox.items[0].done);
    assert_eq!(f.press(approve), [Effect::Changed]);
    assert_eq!(f.latest().kind, ReplyKind::Preview);
    assert!(!f.buttons().any(|b| b.kind == ButtonKind::Continue));
    assert!(f.inbox.items[0].done && !f.inbox.items[0].submitted);
    assert_eq!(f.inbox.items.len(), 2);
    assert_eq!(f.inbox.get("parallel"), "background");
    assert!(f.save().is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Applied);
    assert_eq!(f.latest().role, Role::Local);
    assert!(f.press(approve).is_empty());
    let view = f.label("查看事项");
    assert_eq!(f.press(view), [Effect::Items(vec![1])]);
    let resume = f.button(ButtonKind::Continue);
    f.press(resume);
    assert!(f.chat.busy());
    f.poll();
    assert!(!f.latest().text.contains("已提交作业"));
    let requests = f.script.requests.lock().unwrap();
    assert_eq!(requests.len(), 2);
    assert!(requests[1]["messages"].to_string().contains("applied"));
    assert!(!requests[1]["messages"].to_string().contains("不能抢占"));
}

#[test]
fn background_page_receives_the_original_reply_without_moving_the_active_composer() {
    let mut f = Fixture::agent();
    f.queue([answer("模拟回答")]);
    f.ask("你好");
    f.chat.open(Context::Item(9), "保留输入");
    f.poll();
    assert_eq!(f.chat.context(), Context::Item(9));
    assert_eq!(f.chat.draft(), "保留输入");
    assert!(f.chat.transcript().is_empty());
    f.chat.open(Context::General, "");
    assert_eq!(f.latest().text, "模拟回答");
    assert_eq!(f.latest().role, Role::Agent);
}

#[test]
fn cancelling_or_resetting_discards_queued_results_and_receipts() {
    let mut f = Fixture::agent();
    f.queue([answer("旧结果"), answer("旧结果")]);
    f.ask("第一条");
    let cancel = f.button(ButtonKind::Cancel);
    f.press(cancel);
    assert!(!f.chat.busy());
    assert_eq!(f.latest().kind, ReplyKind::Cancelled);
    assert!(f.chat.poll(&mut f.inbox, NOW + 20).is_empty());
    f.ask("第二条");
    f.chat.reset();
    assert!(!f.chat.busy() && f.chat.transcript().is_empty());
    assert!(f.press(cancel).is_empty());
    assert!(f.chat.poll(&mut f.inbox, NOW + 21).is_empty());
    assert!(f.chat.transcript().is_empty());
}

#[test]
fn rollback_does_not_grant_continuation_or_reusable_agent_approval() {
    let mut f = Fixture::agent();
    f.item();
    let before = f.inbox.clone();
    f.queue([
        tool("propose_status", json!({"id":1,"done":true})),
        answer("你好"),
    ]);
    f.ask("把这条标记为已处理");
    f.poll();
    let id = f.button(ButtonKind::Confirm);
    assert_eq!(f.press(id), [Effect::Changed]);
    f.inbox = before.clone();
    f.chat.saved(false, NOW + 11);
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert!(!f.buttons().any(|b| b.kind == ButtonKind::Continue));
    assert!(f.press(id).is_empty());
    assert_eq!(f.inbox, before);
    f.ask("你好");
    f.poll();
    let requests = f.script.requests.lock().unwrap();
    assert_eq!(requests.len(), 2);
    assert!(!requests[1]["messages"].to_string().contains("applied"));
}

#[test]
fn retained_approval_rechecks_current_target_after_sync() {
    let mut f = Fixture::agent();
    f.item();
    f.queue([tool("propose_status", json!({"id":1,"done":true}))]);
    f.ask("把这条标记为已处理");
    f.poll();
    f.inbox.items[0].updated += 1;
    let before = f.inbox.clone();
    assert!(f.click(ButtonKind::Confirm).is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert_eq!(f.inbox, before);
}

#[test]
fn effort_choice_is_the_only_path_to_a_higher_budget() {
    let mut f = Fixture::agent();
    f.queue([
        tool("request_reasoning_effort", json!({"effort":"high"})),
        answer("模拟回复"),
        answer("下一轮"),
    ]);
    f.ask("请深入排查为什么作业没有汇入");
    f.poll();
    let approve = f.button(ButtonKind::Confirm);
    assert!(f.press(approve).is_empty());
    assert!(f.chat.busy());
    f.poll();
    assert!(f.press(approve).is_empty());
    f.ask("谢谢");
    f.poll();
    let requests = f.script.requests.lock().unwrap();
    assert_eq!(requests.len(), 3);
    assert!(requests[0].get("reasoning_effort").is_none());
    assert_eq!(requests[1]["reasoning_effort"], "high");
    assert!(requests[2].get("reasoning_effort").is_none());
}

#[test]
fn appearance_is_an_inert_snapshot_until_approval_and_then_emits_reload() {
    let mut f = Fixture::agent();
    f.queue([tool(easyddl_appearance::TOOL, json!({"text":110}))]);
    f.ask("把界面字号调大一些");
    f.poll();
    let style = f.latest().appearance.as_ref().unwrap();
    assert_eq!(style.after.text, 110);
    assert_eq!(
        easyddl_appearance::context(f.directory.path(), false)["text"],
        100
    );
    let button = f.button(ButtonKind::Confirm);
    assert_eq!(f.press(button), [Effect::AppearanceChanged]);
    assert_eq!(
        easyddl_appearance::context(f.directory.path(), false)["text"],
        110
    );
    assert!(f.press(button).is_empty());
}

#[test]
fn transport_error_is_not_success_and_retry_restores_original_input() {
    let mut f = Fixture::agent();
    f.script
        .replies
        .lock()
        .unwrap()
        .push_back(Err(TransportError::Failed("模拟连接中断。".into())));
    let text = "  你好\r\n";
    f.ask(text);
    f.poll();
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert_eq!(f.latest().text, "模拟连接中断。");
    assert_eq!(
        f.click(ButtonKind::Refine),
        [Effect::Compose {
            context: Context::General,
            text: text.into()
        }]
    );
    assert_eq!(f.chat.draft(), text);
    assert_eq!(f.script.requests.lock().unwrap().len(), 1);
}
