use super::*;

const FORM: &str = "https://example.org/form/23";

#[test]
fn restored_approval_needs_matching_visual_title_and_receipt_for_manual_history() {
    let now = at("2026-06-01T14:00");
    let mut inbox = Inbox::default();
    inbox.set("application.names", serde_json::json!({"test.app":"飞书"}));
    let mut item = row("审批", "APP", now);
    item.kind = "OTHER".into();
    item.done = true;
    item.completed_at = Some(now);
    item.evidence[0].body = format!("飞书审批通知\n审批实例状态：待审批\n审批详情：{APPROVAL}");
    item.evidence[0].origin = "飞书 · 飞书审批通知".into();
    item.evidence[0].provenance = easyddl_rules::application_key("test.app");
    let mut wrong_app = item.clone();
    wrong_app.evidence[0].provenance = easyddl_rules::application_key("other.app");
    let mut wrong_title = item.clone();
    wrong_title.evidence[0].origin = "飞书".into();
    let mut forwarded = item.clone();
    forwarded.evidence[0].body.push_str("\n审批事项：同事转发");
    let mut future = item.clone();
    future.evidence[0].body = format!("飞书审批通知\n审批实例状态：已通过\n审批完成时间：2027-06-01T09:00:00+08:00\n审批详情：{APPROVAL}");
    for invalid in [wrong_app, wrong_title, forwarded, future] {
        let id = inbox.insert(invalid);
        assert!(set_done(&mut inbox, id, false, now + 1).unwrap());
        assert!(activity(inbox.item(id).unwrap()).is_empty());
    }
    let id = inbox.insert(item);
    let target = status_target(&inbox, id).unwrap();
    let edit = StatusEdit {
        done: false,
        kind: None,
    };
    assert!(apply_status(&mut inbox, &[target], &edit, now + 1).unwrap());
    assert_eq!(
        activity(inbox.item(id).unwrap())[0].kind,
        "MANUAL_REOPENED_APPROVAL"
    );
}
const LINK: &str = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=12&clazzId=5&workId=33";
const APPROVAL: &str = "https://applink.feishu.cn/client/mini_program/open?appId=cli_9cb844403dbb9108&path=pages%2Fdetail%2Findex%3FinstanceId%3D42";

#[test]
fn direct_registration_requires_exact_unambiguous_form() {
    let mut event = row("活动", "APP", at("2026-06-01T14:00"));
    event.kind = "EVENT".into();
    event.link = FORM.into();
    let generic = "查看报名原文";
    assert_eq!(action_label(&event), generic);
    assert_eq!(action_entry(&event).unwrap().label, generic);
    event.evidence[0].body = format!("报名入口：{FORM}\n报名入口：{FORM}0");
    assert_eq!(action_entry(&event).unwrap().label, generic);
    event.evidence[0].body = format!("报名链接：{FORM}0");
    assert_eq!(action_entry(&event).unwrap().label, generic);
    event.evidence[0].body = format!("报名链接：{FORM}?utm_source=feed");
    event.evidence[0].approximate = true;
    assert_eq!(action_entry(&event).unwrap().label, generic);
    event.evidence[0].approximate = false;
    let entry = action_entry(&event).unwrap();
    assert_eq!(entry.label, "前往报名");
    assert_eq!(entry.address, FORM);
    let mut inbox = Inbox::default();
    let id = inbox.insert(event);
    let reference = item_ref(&inbox, id).unwrap();
    assert!(entry_current(&inbox, &reference, &entry));
    inbox
        .item_mut(id)
        .unwrap()
        .link
        .push_str("?utm_medium=email");
    assert!(!entry_current(&inbox, &reference, &entry));
    inbox.item_mut(id).unwrap().link = FORM.into();
    inbox.item_mut(id).unwrap().evidence[0].body.clear();
    assert!(!entry_current(&inbox, &reference, &entry));
    inbox.item_mut(id).unwrap().general = "\t\t1\tCANCELLED".into();
    assert!(action_entry(inbox.item(id).unwrap()).is_none());
}

#[test]
fn assignment_entries_require_a_verified_assignment_and_no_submission() {
    let mut work = row("作业", "CHAOXING", at("2026-06-01T14:00"));
    work.link = "https://mooc.mooc.ucas.edu.cn/".into();
    assert_eq!(action_label(&work), "打开课程平台");
    assert!(action_entry(&work).is_none());
    work.link = "https://mooc.mooc.ucas.edu.cn/study/page".into();
    assert_eq!(action_label(&work), "打开作业原链接");
    assert!(action_entry(&work).is_none());
    work.link = LINK.into();
    assert_eq!(action_label(&work), "作业详情与提交");
    assert_eq!(action_entry(&work).unwrap().address, LINK);
    work.submitted = true;
    assert_eq!(action_label(&work), "查看提交详情");
    assert!(action_entry(&work).is_none());
}

#[test]
fn approval_label_requires_real_approval_route_and_entries_reject_invalid_links() {
    let mut item = row("审批", "APP", at("2026-06-01T14:00"));
    item.kind = "OTHER".into();
    item.link = APPROVAL.into();
    assert_eq!(action_entry(&item).unwrap().label, "查看审批");
    item.link.push_str("&appId=wrong");
    assert_eq!(action_label(&item), "打开原链接");
    for link in [
        "",
        "http://example.org/doc",
        "https://example.org/",
        "https://user:pass@example.org/doc",
        "file:///d:/test",
        "https://example.org/doc\n",
    ] {
        item.link = link.into();
        assert!(action_entry(&item).is_none());
    }
    item.link = "https://example.org/doc.pdf".into();
    item.kind = "REFERENCE".into();
    assert_eq!(action_entry(&item).unwrap().label, "打开资料");
    item.kind = "SCHEDULE".into();
    assert_eq!(action_entry(&item).unwrap().label, "打开日程链接");
    assert_eq!(change_heading(&item), "日程时间已更新");
    item.general = "\t\t42\tREOPENED".into();
    assert_eq!(change_heading(&item), "日程已恢复");
    item.sample = true;
    assert!(action_entry(&item).is_none());
}
