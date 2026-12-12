use super::*;
use lectures::{Outcome as LectureResult, LECTURE_EXAMPLE};

fn preview() -> lectures::Preview {
    let request = lectures::local_at(LECTURE_EXAMPLE, NOW).unwrap();
    let mut grid = String::from("<table><tr><th>节次</th>");
    for day in "一二三四五六日".chars() {
        grid.push_str(&format!("<th>星期{day}</th>"));
    }
    grid.push_str("</tr>");
    for section in 1..=12 {
        grid.push_str(&format!("<tr><th>{section}</th>"));
        for day in 1..=7 {
            grid.push_str(if section == 2 && day == 1 {
                "<td>模拟课</td>"
            } else {
                "<td></td>"
            });
        }
        grid.push_str("</tr>");
    }
    grid.push_str("</table>");
    let listing="<table><tr><th>主题</th><th>讲座名称</th><th>讲座时间</th></tr>
        <tr><td>科学前沿进展名家系列讲座III</td><td>第一场模拟讲座</td><td>2026-12-05 16:00~17:00</td></tr>
        <tr><td>科学前沿进展名家系列讲座III</td><td>第二场模拟讲座</td><td>2026-12-05 17:00~18:00</td></tr></table>";
    let result = lectures::preview(
        &lectures::Page {
            schedule: grid,
            lectures: listing.into(),
        },
        &request,
        NOW,
    )
    .unwrap();
    assert_eq!(result.selectable_indices().len(), 2, "{}", result.answer);
    result
}

#[test]
fn offline_mode_blocks_all_real_external_routes_even_with_settings_present() {
    let mut f = Fixture::new(true);
    f.configure();
    assert!(!f.chat.configured());
    assert!(f.chat.set_agent(true).is_err());
    f.wechat();
    for text in [LECTURE_EXAMPLE, "汇入应用「模拟应用」的报名通知"] {
        assert!(f.ask(text).is_empty());
        assert!(!f.chat.busy());
        assert_eq!(f.latest().kind, ReplyKind::Error, "{}", f.latest().text);
        assert!(f.latest().text.contains("离线"), "{}", f.latest().text);
    }
    assert!(f.ask("完整补查微信近4个月聊天记录").is_empty());
    assert!(f.press(f.label("补查微信")).is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert_eq!(f.chat.pending_sources(), 0);
    f.no_external_calls();
}

#[test]
fn school_login_occurs_only_on_click_and_import_requires_explicit_selection() {
    let mut f = Fixture::new(false);
    let listing = preview();
    let answer = listing.answer.clone();
    f.script.lectures.lock().unwrap().extend([
        Ok(LectureResult::LoginRequired),
        Ok(LectureResult::Preview(listing)),
    ]);
    f.ask(LECTURE_EXAMPLE);
    assert_eq!(f.latest().kind, ReplyKind::Working);
    assert!(f.poll().is_empty());
    assert_eq!(*f.script.logins.lock().unwrap(), [false]);
    let login = f.label("登录国科大选课系统");
    assert!(f.press(login).is_empty());
    f.poll();
    assert_eq!(*f.script.logins.lock().unwrap(), [false, true]);
    assert_eq!(f.latest().kind, ReplyKind::Preview);
    assert!(f.latest().text.contains(&answer));
    assert!(f.inbox.items.is_empty());
    f.press(f.label("选择场次"));
    let old = f.button(ButtonKind::Confirm);
    assert_eq!(f.latest().kind, ReplyKind::Choice);
    f.press(f.label("取消第 1 场"));
    assert!(f.press(old).is_empty());
    assert!(f.inbox.items.is_empty());
    assert_eq!(f.click(ButtonKind::Confirm), [Effect::Changed]);
    assert_eq!(f.inbox.items.len(), 1);
    assert!(f.inbox.items[0].title.contains("第二场"));
    assert!(f.save().is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Applied);
    assert_eq!(f.press(f.label("查看事项")), [Effect::Items(vec![1])]);
    assert!(f.script.requests.lock().unwrap().is_empty());
}

#[test]
fn cancelling_school_worker_discards_even_an_already_queued_preview() {
    let mut f = Fixture::new(false);
    f.script
        .lectures
        .lock()
        .unwrap()
        .push_back(Ok(LectureResult::Preview(preview())));
    f.ask(LECTURE_EXAMPLE);
    f.click(ButtonKind::Cancel);
    assert!(!f.chat.busy());
    assert!(f.chat.poll(&mut f.inbox, NOW + 5).is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Cancelled);
    assert!(f.inbox.items.is_empty());
}

#[test]
fn agent_lecture_receipt_waits_for_successful_storage() {
    let mut f = Fixture::agent();
    f.queue([
        tool(
            lectures::TOOL_NAME,
            json!({"series":"science_iii","checkSchedule":true,"importItems":true}),
        ),
        answer("核对结束。"),
    ]);
    f.script
        .lectures
        .lock()
        .unwrap()
        .push_back(Ok(LectureResult::Preview(preview())));
    f.ask(LECTURE_EXAMPLE);
    assert!(f.poll().is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Preview, "{}", f.latest().text);
    assert!(!f.buttons().any(|b| b.kind == ButtonKind::Continue));
    let before = f.inbox.clone();
    assert_eq!(f.click(ButtonKind::Confirm), [Effect::Changed]);
    assert_eq!(f.inbox.items.len(), 2);
    assert!(!f.buttons().any(|b| b.kind == ButtonKind::Continue));
    f.inbox = before;
    f.chat.saved(false, NOW + 8);
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert!(!f.buttons().any(|b| b.kind == ButtonKind::Continue));
    assert_eq!(f.click(ButtonKind::Confirm), [Effect::Changed]);
    f.save();
    f.click(ButtonKind::Continue);
    f.poll();
    let requests = f.script.requests.lock().unwrap();
    assert_eq!(requests.len(), 2);
    let last = requests[1]["messages"].as_array().unwrap().last().unwrap();
    let result: Value = serde_json::from_str(last["content"].as_str().unwrap()).unwrap();
    assert_eq!(result["status"], "succeeded");
    assert_eq!(result["added"], 2);
}

#[test]
fn declining_login_resolves_the_agent_slot_without_a_new_lookup() {
    let mut f = Fixture::agent();
    f.queue([tool(
        lectures::TOOL_NAME,
        json!({"series":"science_iii","checkSchedule":true,"importItems":true}),
    )]);
    f.script
        .lectures
        .lock()
        .unwrap()
        .push_back(Ok(LectureResult::LoginRequired));
    f.ask(LECTURE_EXAMPLE);
    f.poll();
    let login = f.label("登录国科大选课系统");
    f.click(ButtonKind::Cancel);
    f.press(login);
    assert_eq!(f.latest().kind, ReplyKind::Cancelled);
    assert!(f.buttons().any(|b| b.kind == ButtonKind::Continue));
    assert_eq!(*f.script.logins.lock().unwrap(), [false]);
    assert!(f.inbox.items.is_empty());
}

#[test]
fn catalog_preview_only_binds_after_approval_and_local_parse_skips_the_model() {
    let mut f = Fixture::agent();
    f.ask("汇入应用「模拟应用」的报名通知");
    assert!(f.chat.busy());
    assert!(f.poll().is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Preview, "{}", f.latest().text);
    assert!(f.latest().text.contains("模拟应用"));
    assert!(easyddl_channels::bindings(&f.inbox).unwrap().is_empty());
    assert_eq!(f.click(ButtonKind::Confirm), [Effect::Changed]);
    f.save();
    let apps = easyddl_channels::bindings(&f.inbox).unwrap();
    assert_eq!(apps["fixture.identity"].label, "模拟应用");
    assert_eq!(f.script.catalogs.load(Ordering::SeqCst), 1);
    assert!(f.script.filters.lock().unwrap().is_empty());
    assert!(f.script.requests.lock().unwrap().is_empty());
}

#[test]
fn unresolved_application_filter_only_uses_agent_when_explicitly_enabled() {
    let mut f = Fixture::new(false);
    f.configure();
    let text = "汇入应用「模拟应用」的需要填写表格才能参加的活动";
    f.ask(text);
    f.poll();
    assert!(f.script.filters.lock().unwrap().is_empty());
    assert!(easyddl_channels::bindings(&f.inbox).unwrap().is_empty());
    f.chat.set_agent(true).unwrap();
    f.ask(text);
    f.poll();
    assert_eq!(f.latest().kind, ReplyKind::Preview, "{}", f.latest().text);
    assert_eq!(
        *f.script.filters.lock().unwrap(),
        ["需要填写表格才能参加的活动"]
    );
    assert!(f.script.requests.lock().unwrap().is_empty());
    assert!(easyddl_channels::bindings(&f.inbox).unwrap().is_empty());
}
