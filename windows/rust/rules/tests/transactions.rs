use easyddl_domain::{Inbox, Item};
use easyddl_rules::*;
use serde_json::json;

#[test]
fn stale_plan_is_rejected_without_partial_application() {
    let mut i = Inbox::default();
    i.set("agenda.recent", "unrelated");
    let plan = preview(&i, INTAKE_EXAMPLE).unwrap();
    let mut changed = plan.clone();
    changed.intake.sources.insert("IMPORT".into());
    let baseline = i.clone();
    assert!(apply(&mut i, &changed).is_err());
    assert_eq!(i, baseline);
    let mut changed = plan.clone();
    changed.preview = "意外篡改".into();
    assert!(apply(&mut i, &changed).is_err());
    i.set("rule.hours", 5);
    let before = i.clone();
    assert!(apply(&mut i, &plan).is_err());
    assert_eq!(i, before);
    let p = preview(&i, "所有作业提前2小时提醒").unwrap();
    let added = i.insert(Item {
        title: "等待期间收录的事项".into(),
        ..Item::default()
    });
    i.set("updates.sequence", 9);
    p.apply(&mut i).unwrap();
    i.set("agenda.recent", "new");
    assert!(undo_token(&i).is_some());
    undo_last(&mut i).unwrap();
    assert_eq!(i.get("updates.sequence"), "9");
    assert_eq!(i.get("agenda.recent"), "new");
    assert_eq!(i.item(added).unwrap().title, "等待期间收录的事项");
    assert_eq!(i.get("rule.hours"), "5");
}

#[test]
fn previous_confirmation_and_undo_cannot_overwrite_later_edits() {
    let mut i = Inbox::default();
    preview(&i, "只收微信的报名")
        .unwrap()
        .apply(&mut i)
        .unwrap();
    let first = undo_token(&i).unwrap();
    let previous = Rule::from_inbox(&i);
    preview(&i, "也汇入QQ作业").unwrap().apply(&mut i).unwrap();
    let second = undo_token(&i).unwrap();
    assert_ne!(first, second);
    assert!(undo_confirmed(&mut i, &first).is_err());
    undo_confirmed(&mut i, &second).unwrap();
    assert_eq!(Rule::from_inbox(&i), previous);
    assert!(undo_token(&i).is_none());
    preview(&i, "也汇入QQ作业").unwrap().apply(&mut i).unwrap();
    i.set("rule.hours", 10);
    assert!(undo_token(&i).is_none());
    let before = i.clone();
    assert!(undo_last(&mut i).is_err());
    assert_eq!(i, before);
}

#[test]
fn notes_are_bounded_and_model_context_excludes_local_metadata() {
    let mut memory = InstructionMemory::default();
    let id = website_key("https://example.org/feed?access=secret");
    for n in 0..12 {
        memory.remember(
            &format!("要求 {n} https://example.org/?key=secret"),
            "Bearer pretendtoken",
            &[id.clone(), id.clone()],
            &["invalid".into()],
        );
    }
    assert_eq!(memory.turns.len(), 8);
    assert_eq!(memory.turns[0].requirement, "要求 4 〈网址〉");
    assert_eq!(memory.turns[0].website_ids, std::slice::from_ref(&id));
    assert_eq!(memory.turns[0].applied, "〈凭据〉");
    assert!(memory.turns[0].chat_ids.is_empty());
    let legacy = memory.encoded().unwrap();
    assert!(legacy.starts_with('['));
    assert_eq!(InstructionMemory::stored(&legacy).unwrap(), memory);
    assert!(memory.edit_note("偏好  短句", false).unwrap());
    assert!(!memory.edit_note("偏好 短句", false).unwrap());
    assert!(memory.edit_note(&"甲".repeat(241), false).is_err());
    assert!(memory.edit_note("不存在", true).is_err());
    memory
        .saved_queries
        .push(json!({"name":"晨间作业","query":{"kinds":["HOMEWORK"]}}));
    memory.follow_updates("晨间作业").unwrap();
    memory.agenda_defaults = json!({"HOMEWORK":{"kinds":["HOMEWORK"]}});
    memory
        .agenda_habits
        .push(json!({"kind":"EVENT","key":"abc","days":["2026-12-01"]}));
    let raw = memory.encoded().unwrap();
    assert!(raw.starts_with('{'));
    assert!(raw.contains(&id));
    assert!(!raw.contains("secret") && !raw.contains("pretendtoken"));
    assert_eq!(InstructionMemory::stored(&raw).unwrap(), memory);
    let context = memory.model_context().to_string();
    assert!(
        !context.contains(&id)
            && !context.contains("晨间作业")
            && !context.contains("agendaHabits")
    );
    assert!(context.contains("userMemory") && context.contains("confirmedHistory"));
}

#[test]
fn explicit_alias_preview_edit_and_read_are_distinct_operations() {
    let mut i = Inbox::default();
    let p = preview(&i, "以后我说程设，就是 C 语言程序设计课").unwrap();
    assert_eq!(p.memory.notes, ["「程设」是 课程「C 语言程序设计」的简称"]);
    assert!(InstructionMemory::from_inbox(&i).notes.is_empty());
    p.apply(&mut i).unwrap();
    preview(&i, "以后我说程设就是指 QQ 群「程序设计」")
        .unwrap()
        .apply(&mut i)
        .unwrap();
    assert_eq!(
        InstructionMemory::from_inbox(&i).notes,
        ["「程设」是 QQ 群「程序设计」的简称"]
    );
    let before = i.clone();
    let read = preview(&i, "看看长期记忆").unwrap();
    assert!(read.preview.contains("程序设计"));
    read.apply(&mut i).unwrap();
    assert_eq!(i, before);
    preview(&i, "记住：我喜欢短句")
        .unwrap()
        .apply(&mut i)
        .unwrap();
    preview(&i, "忘记「我喜欢短句」")
        .unwrap()
        .apply(&mut i)
        .unwrap();
    assert_eq!(InstructionMemory::from_inbox(&i).notes.len(), 1);
    assert!(preview(&i, "记住：口令=example-only").is_err());
    assert!(preview(&i, "记住：https://example.org/private").is_err());
}

#[test]
fn new_observations_survive_confirm_and_undo() {
    let mut i = Inbox::default();
    let p = preview(&i, "所有资料提前一小时提醒").unwrap();
    let observation = json!({"kind":"EVENT","key":"abc","days":["2026-12-01"]});
    let mut memory = InstructionMemory::default();
    memory.agenda_habits.push(observation.clone());
    memory.write(&mut i).unwrap();
    p.apply(&mut i).unwrap();
    let mut after = InstructionMemory::from_inbox(&i);
    assert_eq!(after.agenda_habits, vec![observation]);
    after.agenda_habits[0]["days"] = json!(["2026-12-01", "2026-12-02"]);
    after.write(&mut i).unwrap();
    undo_last(&mut i).unwrap();
    assert_eq!(
        InstructionMemory::from_inbox(&i).agenda_habits,
        after.agenda_habits
    );
}

#[test]
fn channel_changes_share_a_single_confirmation_and_undo() {
    let mut i = Inbox::default();
    let baseline = i.clone();
    let p = preview(&i, "汇入QQ的作业").unwrap();
    let mut channel = i.clone();
    channel.set(
        "application.bindings",
        json!({"app.demo":{"label":"协作应用","scope":{"kinds":["OTHER"],"keywords":["审批"]}}}),
    );
    channel.set("application.names", json!({"app.demo":"协作应用"}));
    channel.set("agenda.query", "not part of the approved plan");
    let unified = preview_with_applications(&i, &p, &channel).unwrap();
    assert!(unified.changed_sources.contains("APP"));
    assert!(unified.preview.contains("协作应用"));
    unified.apply(&mut i).unwrap();
    assert_eq!(
        i.get("application.bindings"),
        channel.get("application.bindings")
    );
    assert_eq!(i.get("agenda.query"), "");
    assert_eq!(Rule::from_inbox(&i).applications.len(), 1);
    undo_last(&mut i).unwrap();
    assert_eq!(i, baseline);
}
