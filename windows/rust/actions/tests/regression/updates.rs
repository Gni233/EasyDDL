use super::*;
use serde_json::json;

#[test]
fn android_activity_and_update_wire_names_recover_valid_lines() {
    let mut item = Item {
        id: 9,
        ..Default::default()
    };
    item.extra.insert(
        "activity".into(),
        concat!(
            "RECEIVED\tQQ\t1\n",
            "RESCHEDULED\tWEB\t124\tA2026-11-30\tD2026-12-02\n",
            "UNKNOWN_NEWER\tWEB\t125\n",
            "REOPENED\tQQ\tbroken\n",
            "RESCHEDULED\tMAIL\t16\n",
            "CANCELLED\tQQ\t0\n",
            "RESCHEDULED\tWECHAT\t126\tD2026-02-31\tP\n",
            "SUBMITTED\tCHAOXING\t128",
        )
        .into(),
    );
    let history = activity(&item);
    assert_eq!(history.len(), 3);
    assert_eq!(
        history[0].change(),
        "2026-11-30 全天 → 2026-12-02（时刻待确认）"
    );
    assert!(history[0].description().contains("改期 · 网页"));
    assert_eq!(history[1].before, None);
    assert_eq!(history[1].change(), "新截止待公布");
    assert_eq!(history[1].encode(), "RESCHEDULED\tWECHAT\t126\t\tP");
    assert_eq!(history[2].label(), "已提交");
    assert_eq!(history[2].key().encode(), "SUBMITTED:CHAOXING:128");
    assert_eq!(activity_answer(&item, None).unwrap(), history[2]);
    let received = ActivityKey::stored("RECEIVED:QQ:11").unwrap();
    assert_eq!(
        activity_answer(&item, Some(&received)).unwrap().label(),
        "新收录"
    );
    assert!(activity_answer(&item, Some(&ActivityKey::new("REOPENED", "QQ", 11))).is_none());
    assert!(!record_activity(&mut item, history[0].clone()));
    assert!(!record_activity(
        &mut item,
        Activity::new("RECEIVED", "QQ", 12)
    ));
    assert!(!record_activity(
        &mut item,
        Activity::new("REOPENED", "QQ", 0)
    ));
    assert!(record_activity(
        &mut item,
        Activity::new("REOPENED", "CHAOXING", 130)
    ));
    assert!(item.extra["activity"].contains("UNKNOWN_NEWER"));
    assert_eq!(last_course_submission(&item), 128);
    assert_eq!(last_reopen(&item), 130);
    for raw in [
        "",
        "-1",
        "0",
        "x",
        "42\t",
        "3\tBROKEN",
        "1\tSUBMITTED:XX:42",
        "3\tCANCELLED:QQ:-1",
        "1\tCANCELLED:QQ:1:x",
    ] {
        assert!(Update::stored(9, raw).is_none(), "{raw}");
    }
    let mark = Update::stored(9, "21\tRESCHEDULED:WEB:124").unwrap();
    assert_eq!(mark.encode(), "21\tRESCHEDULED:WEB:124");
    assert_eq!(mark.label(), "改期");
    assert_eq!(
        mark.caption(&item, true),
        "关注 · 改期 · 2026-11-30 全天 → 2026-12-02（时刻待确认）"
    );
    assert_eq!(
        Update::stored(9, "22").unwrap().caption(&item, false),
        "新收录"
    );
    assert!(mark.event(&Item::default()).is_none());
    assert_eq!(
        display_moment(&format!("T{}", at("2026-12-12T15:07") + 37_000)),
        "2026-12-12 15:07:37"
    );
    assert!(display_moment("D2026-02-29").is_empty());
    assert!(display_moment("T9223372036854775807").is_empty());
}

#[test]
fn incoming_changes_coalesce_and_read_through_does_not_hide_later_updates() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let id = inbox.insert(row("作业", "QQ", now));
    let other = inbox.insert(row("课题", "WECHAT", now));
    let mut closed = row("在平台完成", "CHAOXING", now);
    closed.done = true;
    closed.submitted = true;
    inbox.insert(closed);
    load_sample(&mut inbox, now).unwrap();
    mark_changes(&Inbox::default(), &mut inbox, now);
    let pending = updates(&inbox);
    assert_eq!(pending.len(), 2);
    assert_eq!((pending[0].item_id, pending[0].sequence), (other, 2));
    assert_eq!(pending[1].item_id, id);
    assert_eq!(update_position(&pending, id, 0), Some(1));
    assert_eq!(update_position(&pending, 99, 5), Some(1));
    assert_eq!(update_position(&[], id, 0), None);
    let focused = focused_updates(&inbox, |i| {
        assert!(!i.sample && !i.closed());
        i.id == id
    });
    assert_eq!(focused[0].item_id, id);
    let before = inbox.clone();
    let item = inbox.item_mut(id).unwrap();
    item.evidence.push(original("WECHAT", "延期", now + 10));
    item.updated = now + 10;
    item.amended = true;
    item.due = Some(at("2026-12-14T19:45"));
    mark_changes(&before, &mut inbox, now + 20);
    assert_eq!(update_count(&inbox), 2);
    let mark = &updates(&inbox)[0];
    assert_eq!(mark.item_id, id);
    assert_eq!(mark.sequence, 3);
    assert_eq!(mark.encode(), format!("3\tRESCHEDULED:WECHAT:{}", now + 10));
    assert_eq!(
        mark.caption(inbox.item(id).unwrap(), false),
        "改期 · 2026-12-12 15:00 → 2026-12-14 19:45"
    );
    let saved = inbox.clone();
    mark_changes(&before, &mut inbox, now + 20);
    assert_eq!(inbox, saved);
    assert_eq!(review_updates(&mut inbox, 0), 0);
    assert_eq!(review_updates(&mut inbox, 2), 1);
    assert_eq!(updates(&inbox)[0].sequence, 3);
    assert_eq!(review_updates(&mut inbox, i64::MAX), 1);
    assert_eq!(inbox.get("updates.sequence"), "3");
    let snapshot = inbox.clone();
    let item = inbox.item_mut(id).unwrap();
    item.evidence.push(original("QQ", "转发相同通知", now + 30));
    mark_changes(&snapshot, &mut inbox, now + 35);
    assert!(updates(&inbox).is_empty());
    assert_eq!(activity(inbox.item(id).unwrap()).len(), 1);
    let old = inbox.clone();
    inbox.insert(row("新作业", "QQ", now + 40));
    mark_changes(&old, &mut inbox, now + 40);
    assert_eq!(updates(&inbox)[0].sequence, 4);
}

#[test]
fn transfer_retains_unique_changes_and_history_without_republishing() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let a = inbox.insert(row("甲", "QQ", now));
    let b = inbox.insert(row("乙", "WECHAT", now));
    let c = inbox.insert(row("丙", "QQ", now));
    mark_changes(&Inbox::default(), &mut inbox, now);
    let old_ref = item_ref(&inbox, b).unwrap();
    let first = Activity::new("RESCHEDULED", "WECHAT", now + 1);
    let mut before = inbox.clone();
    record_activity(inbox.item_mut(b).unwrap(), first.clone());
    mark_changes(&before, &mut inbox, now + 2);
    assert_eq!(updates(&inbox)[0].sequence, 4);
    inbox.set("duplicate.separate", format!("{b}:{c}\n{a}:{b}"));
    before = inbox.clone();
    let duplicate = inbox.items.remove(1);
    inbox
        .item_mut(a)
        .unwrap()
        .evidence
        .extend(duplicate.evidence);
    inbox.set(&format!("merged.{b}"), a);
    mark_sync_changes(&before, &mut inbox, now + 3);
    let survivor = inbox.item(a).unwrap();
    assert_eq!(activity(survivor), vec![first]);
    assert_eq!(inbox.get("duplicate.separate"), format!("{a}:{c}"));
    assert_eq!(remembered_item(&inbox, &old_ref).unwrap().id, a);
    assert_eq!(updates(&inbox)[0].item_id, a);
    assert_eq!(updates(&inbox)[0].sequence, 4);
    assert_eq!(source_history(&inbox).items.len(), 2);
    let old = inbox.clone();
    let duplicate = inbox.items.remove(1);
    inbox
        .item_mut(a)
        .unwrap()
        .evidence
        .extend(duplicate.evidence);
    inbox.set(&format!("merged.{c}"), a);
    mark_sync_changes(&old, &mut inbox, now + 4);
    assert_eq!(updates(&inbox).len(), 1);
    assert_eq!(updates(&inbox)[0].sequence, 4);
    assert_eq!(inbox.get("duplicate.separate"), "");
    assert_eq!(source_history(&inbox).items.len(), 1);
}

#[test]
fn merged_copy_cannot_revive_an_already_reviewed_event() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let a = inbox.insert(row("原文", "WEB", now));
    let event = Activity::new("REOPENED", "WEB", now);
    record_activity(inbox.item_mut(a).unwrap(), event.clone());
    mark_changes(&Inbox::default(), &mut inbox, now);
    review_updates(&mut inbox, i64::MAX);
    let mut before = inbox.clone();
    let b = inbox.insert(row("重复", "WEB", now + 1));
    record_activity(inbox.item_mut(b).unwrap(), event.clone());
    mark_changes(&before, &mut inbox, now + 1);
    assert_eq!(update_count(&inbox), 1);
    before = inbox.clone();
    inbox.items.retain(|i| i.id != b);
    inbox.set(&format!("merged.{b}"), a);
    mark_sync_changes(&before, &mut inbox, now + 2);
    assert_eq!(update_count(&inbox), 0);
    assert_eq!(activity(inbox.item(a).unwrap()), vec![event]);
}

#[test]
fn general_calendar_and_signup_transitions_retain_date_precision() {
    let now = at("2026-12-12T14:00");
    let mut first = row("会议", "WEB", now);
    first.kind = "SCHEDULE".into();
    first.due = None;
    first.general = "x\ty\t1\tcalendar:1:2026-12-15:a:b:0\tOPEN".into();
    let mut next = first.clone();
    next.general = "x\ty\t2\tcalendar:2:2026-12-16:a:b:0\tOPEN".into();
    assert_eq!(
        transition(&first, &next, "WEB", now).unwrap().change(),
        "2026-12-15 全天 → 2026-12-16 全天"
    );
    first = next.clone();
    next.general = "x\ty\t3\tcalendar:2:2026-12-16:a:b:3\tSOURCE_MISSING".into();
    assert_eq!(
        transition(&first, &next, "WEB", now).unwrap().kind,
        "SOURCE_MISSING"
    );
    assert!(transition(&next, &next, "WEB", now).is_none());
    first = next.clone();
    next.general = "x\ty\t4\tcalendar:3:2026-12-17:a:b:0\tREOPENED".into();
    let event = transition(&first, &next, "WEB", now).unwrap();
    assert_eq!(event.kind, "REOPENED");
    assert_eq!(event.change(), "2026-12-16 全天 → 2026-12-17 全天");
    first.kind = "EVENT".into();
    first.general = "x\ty\t5\tarticle-day:2026-12-16\tOPEN".into();
    next = first.clone();
    next.general = "x\ty\t6\tarticle\tDEADLINE_PENDING".into();
    let pending = transition(&first, &next, "QQ", now).unwrap();
    assert_eq!(pending.kind, "RESCHEDULED");
    assert_eq!(pending.change(), "2026-12-16（时刻待确认） → 新截止待公布");
    first = next.clone();
    next.general = "x\ty\t7\tarticle\tRESCHEDULED".into();
    next.due = Some(at("2026-12-18T20:00"));
    assert_eq!(
        transition(&first, &next, "QQ", now).unwrap().change(),
        "新截止待公布 → 2026-12-18 20:00"
    );
    first = next.clone();
    next.general = "x\ty\t8\tarticle\tCANCELLED".into();
    assert_eq!(
        transition(&first, &next, "WEB", now).unwrap().kind,
        "CANCELLED"
    );
    next.sample = true;
    assert!(transition(&first, &next, "WEB", now).is_none());
}

#[test]
fn sync_only_alias_proofs_and_merged_references_survive_local_identity_change() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let from = "00000000-0000-0000-0000-000000000001";
    let to = "00000000-0000-0000-0000-000000000002";
    let sync = inbox.insert(Item {
        identity: format!("live:sync:{to}"),
        title: "远端收录".into(),
        kind: "EVENT".into(),
        ..Item::default()
    });
    inbox.set(
        "sync.journal",
        json!({"links":[[sync,to,{}]],"state":{"actionRedirects":[[from,to]]}}),
    );
    let own = item_ref(&inbox, sync).unwrap();
    assert_eq!(own.key, hash(&format!("live:sync:{to}")));
    let alias = ItemRef {
        id: sync,
        key: hash(&format!("live:sync:{from}")),
    };
    assert_eq!(remembered_item(&inbox, &alias).unwrap().id, sync);
    let fake = ItemRef {
        id: sync,
        key: hash("unrelated"),
    };
    assert!(remembered_item(&inbox, &fake).is_none());
    let local = inbox.insert(row("本机项目", "QQ", now));
    let old = inbox.clone();
    inbox.items.retain(|i| i.id != sync);
    inbox.set(&format!("merged.{sync}"), local);
    mark_sync_changes(&old, &mut inbox, now);
    assert_eq!(remembered_item(&inbox, &own).unwrap().id, local);
    let target = status_target_ref(&inbox, &own).unwrap();
    assert_eq!(target.reference.id, local);
    assert!(apply_status(
        &mut inbox,
        &[target],
        &StatusEdit {
            done: true,
            kind: None
        },
        now
    )
    .unwrap());
    let journal = inbox.get("sync.journal").to_owned();
    assert!(delete(&mut inbox, local, now + 1));
    assert!(remembered_item(&inbox, &own).is_none());
    assert_eq!(inbox.get("sync.journal"), journal);
    assert!(!inbox.fields.contains_key("mergedProof.1"));
    assert!(!delete(&mut inbox, local, now + 2));
    assert_eq!(inbox.insert(row("新项目", "QQ", now + 3)), local + 1);
}

#[test]
fn moved_original_chain_has_priority_and_invalid_merges_cannot_loop() {
    let now = at("2026-12-12T14:00");
    let mut inbox = Inbox::default();
    let a = inbox.insert(row("甲", "QQ", now));
    let b = inbox.insert(row("乙", "QQ", now));
    let c = inbox.insert(row("丙", "QQ", now));
    let proof = item_ref(&inbox, a).unwrap();
    let e = inbox.item_mut(a).unwrap().evidence.remove(0);
    inbox
        .item_mut(a)
        .unwrap()
        .evidence
        .push(original("QQ", "保留", now));
    inbox.item_mut(c).unwrap().evidence.push(e);
    inbox.set(&format!("movedOriginal.{a}.{}", proof.key), b);
    inbox.set(&format!("movedOriginal.{b}.{}", proof.key), c);
    inbox.set("merged.4", 5);
    inbox.set("merged.5", 4);
    inbox.set("merged.6", 7);
    inbox.set("merged.7", a);
    inbox.set("merged.99", b);
    inbox.next_id = 8;
    normalize_references(None, &mut inbox);
    assert_eq!(inbox.get("merged.4"), "");
    assert_eq!(inbox.get("merged.6"), "1");
    assert_eq!(inbox.get("merged.99"), "");
    assert_eq!(remembered_item(&inbox, &proof).unwrap().id, c);
    assert!(delete(&mut inbox, c, now + 1));
    assert!(remembered_item(&inbox, &proof).is_none());
    assert!(inbox
        .fields
        .keys()
        .all(|k| !k.starts_with("movedOriginal.")));
}

#[test]
fn focus_is_ordering_only_and_names_are_unquoted() {
    assert_eq!(
        focus_request("请优先显示常用查询：「近期作业」的更新。"),
        Some(FocusRequest::Follow("近期作业".into()))
    );
    assert_eq!(
        focus_request("将实验通知设为关注清单"),
        Some(FocusRequest::Follow("实验通知".into()))
    );
    assert_eq!(
        focus_request("更新恢复按时间排列"),
        Some(FocusRequest::ByTime)
    );
    assert!(focus_request("把全部事项设为已处理").is_none());
}
