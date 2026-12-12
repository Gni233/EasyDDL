use super::*;

#[test]
fn literal_edits_preserve_date_only_and_midnight_rollover() {
    for (raw, expected) in [
        (
            "请把这条事项的截止时间改到明天晚上十点。",
            clock("2026-11-26 22:00"),
        ),
        ("设置为明晚八点半", clock("2026-11-26 20:30")),
        ("提前到今晚 10:00", clock("2026-11-25 22:00")),
        ("改到下周五", date("2026-12-04")),
        ("2026-11-30T24:00", clock("2026-12-01 00:00")),
        ("12月31日 23:59:55", clock("2026-12-31 23:59:55")),
        ("2024-11-25", date("2024-11-25")),
        ("2028-11-25", date("2028-11-25")),
    ] {
        assert_eq!(
            parse_edit(raw, first()).unwrap().date(),
            Some(expected),
            "{raw}"
        );
    }
    for raw in [
        "请恢复来源时间。",
        "使用原来的截止日期",
        "恢复原始时间",
        "恢复原截止时间",
    ] {
        assert_eq!(parse_edit(raw, first()).unwrap(), DeadlineEdit::default());
    }
    for raw in [
        "",
        "改到昨晚",
        "改到明天 24:01",
        "改到2024-11-24",
        "改到2028-11-26",
        "改到2月30日",
        "如果明天",
        "晚上八点",
        "明晚或后天",
        "周一？",
    ] {
        assert!(parse_edit(raw, first()).is_err(), "{raw}");
    }
    assert!(literal_edit(&"一".repeat(201), first()).is_err());
    assert_eq!(literal_edit("调整至本月底", first()), Ok(None));
}

#[test]
fn model_responses_allow_only_the_explicit_schema() {
    for (response, expected) in [
        (
            json!({"date":"2026-12-01","time":null}),
            Some(date("2026-12-01")),
        ),
        (
            json!({"date":"2026-12-01","time":"20:01:59"}),
            Some(clock("2026-12-01 20:01:59")),
        ),
        (
            json!({"date":"2026-12-01","time":"07:01"}),
            Some(clock("2026-12-01 07:01")),
        ),
        (json!({"reset":true}), None),
    ] {
        assert_eq!(model_edit(&response, first()).unwrap().date(), expected);
    }
    for response in [
        json!({}),
        json!({"reset":false}),
        json!({"reset":true,"date":null}),
        json!({"date":"2026-12-01"}),
        json!({"time":"20:00"}),
        json!({"date":"2026-02-29","time":null}),
        json!({"date":"2026-12-01","time":"9:00"}),
        json!({"date":"2026-12-01","time":"19:10:60"}),
        json!({"date":"2026-12-01","time":"24:00"}),
        json!({"date":"2026-12-01","time":null,"title":"附加操作"}),
        json!({"date":"2030-01-01","time":null}),
        json!({"date":"2026-12-01","time":1700000000000i64}),
    ] {
        assert_eq!(
            model_edit(&response, first()).unwrap_err(),
            INVALID_EDIT,
            "{response}"
        );
    }
}

#[test]
fn local_and_automatic_registers_change_independently() {
    let mut item = homework(vec![original("QQ", "作业截止明晚八点", first(), "base")]);
    item.due = Some(time("2026-11-26 20:00"));
    item.reminded = item.due;
    assert!(!correct(&mut item, "恢复来源时间", first()).unwrap());
    assert!(correct(&mut item, "12月1日", first()).unwrap());
    assert_eq!(item.local_deadline, format!("2026-12-01\t\t{}", first()));
    assert_eq!(effective(&item), Some(date("2026-12-01")));
    assert_eq!(exact(&item), None);
    assert_eq!(source(&item), Some(clock("2026-11-26 20:00")));
    assert!(!correct(&mut item, "12月1日", next()).unwrap());
    let old = decode_saved(&item.local_deadline);
    assert_eq!(old.unwrap().confirmed_at, first());
    item.evidence.push(original(
        "WECHAT",
        "作业延期至12月2日21:00",
        next(),
        "revised",
    ));
    assert!(reconcile(&mut item));
    assert_eq!(item.due, Some(time("2026-12-02 21:00")));
    assert_eq!(item.reminded, Some(time("2026-11-26 20:00")));
    assert_eq!(effective(&item), Some(date("2026-12-01")));
    let reset = parse_edit("恢复来源时间", later()).unwrap();
    assert_eq!(
        preview(&item, reset),
        "第八次作业\n\n当前 · 2026-12-01 · 时刻待确认\n恢复来源 · 2026-12-02 21:00"
    );
    assert!(apply_edit(&mut item, reset, later()).unwrap());
    assert_eq!(item.local_deadline, format!("~\t\t{}", later()));
    assert_eq!(effective(&item), Some(clock("2026-12-02 21:00")));
    let fresh = decode_saved(&item.local_deadline);
    assert_eq!(Saved::newer(old, fresh), fresh);
    assert_eq!(Saved::newer(fresh, old), fresh);
    assert_eq!(fresh.unwrap().encode(), item.local_deadline);
    assert_eq!(corrected(&item), None);
    for raw in [
        "",
        "2026-12-01",
        "~\t1\t20",
        "2026-12-01\t\tbad",
        "2026-1-2\t\t1",
        "2026-02-29\t\t1",
        "~\t\t1\t2",
    ] {
        assert_eq!(decode_saved(raw), None, "{raw}");
    }
}

#[test]
fn stale_confirmation_or_an_ineligible_item_cannot_apply() {
    let mut inbox = Inbox::default();
    let id = inbox.insert(homework(vec![original(
        "QQ",
        "作业截止明晚八点",
        first(),
        "evidence",
    )]));
    let target = deadline_target(&inbox, inbox.item(id).unwrap()).unwrap();
    let edit = parse_edit("12月1日", first()).unwrap();
    assert!(target
        .preview(edit)
        .contains("本机校正 · 2026-12-01 · 时刻待确认"));
    inbox.item_mut(id).unwrap().evidence[0].key = "another".into();
    assert!(!apply_deadline(&mut inbox, &target, edit, next()).unwrap());
    assert!(inbox.item(id).unwrap().local_deadline.is_empty());
    let target = deadline_target(&inbox, inbox.item(id).unwrap()).unwrap();
    assert!(apply_deadline(&mut inbox, &target, edit, next()).unwrap());
    assert!(!apply_deadline(&mut inbox, &target, edit, next()).unwrap());
    let item = inbox.item_mut(id).unwrap();
    item.submitted = true;
    assert!(apply_edit(item, edit, next()).is_err());
    item.submitted = false;
    item.general = "\t\t0\tcalendar:1:2026-12-01\tOPEN".into();
    assert!(!editable(item));
    item.general = "\t\t0\tCANCELLED".into();
    assert!(!editable(item));
    item.general.clear();
    item.kind = "SCHEDULE".into();
    assert!(!editable(item));
}

#[test]
fn agent_requires_a_change_request_and_not_a_question() {
    for raw in [
        "帮我把它的截止时间改到周五",
        "改到明晚十点",
        "把截止时间调到明天晚上八点",
        "推到周五",
        "推至下周",
        "改去周日",
        "顺手延到周日",
        "延期到下周",
        "顺延到周一",
        "恢复来源时间",
    ] {
        assert!(requested(raw), "{raw}");
    }
    for raw in [
        "这周有什么作业？",
        "它改到几号了",
        "截止时间改了吗",
        "上次改过的作业有哪些",
        "它什么时候截止",
        "截止时间是什么",
        "把它改到哪天",
        "改到几点了？",
    ] {
        assert!(!requested(raw), "{raw}");
    }
}

#[test]
fn contextual_follow_ups_distinguish_opened_queried_and_current_items() {
    let read = |raw, scoped| follow_up(raw, scoped).unwrap().unwrap();
    let first_request = read(
        "请帮我把刚才查到的第二条作业的截止时间改到明晚八点。",
        false,
    );
    assert_eq!(
        first_request.reference,
        AgendaReference {
            query: true,
            ordinal: 2,
            kind: Some("HOMEWORK".into()),
            current: false,
        }
    );
    assert_eq!(
        parse_edit(&first_request.phrase, first()).unwrap().date(),
        Some(clock("2026-11-26 20:00"))
    );
    let recent = read("恢复刚才打开的那条报名的来源时间", false);
    assert!(!recent.reference.query && !recent.reference.current);
    assert_eq!(recent.reference.kind.as_deref(), Some("EVENT"));
    assert_eq!(recent.phrase, "恢复来源时间");
    for raw in [
        "那么请帮我把它改到周五",
        "改到明晚十点",
        "这条的截止时间改到周五",
        "恢复它的原始时间",
    ] {
        assert!(read(raw, true).reference.current, "{raw}");
    }
    assert!(follow_up("改到明晚十点", false).unwrap().is_none());
    assert!(follow_up("查看这条截止时间", true).unwrap().is_none());
    for raw in [
        "第0条改到明天",
        "第一条改到明天，并把它标为完成",
        "第一条改到明天然后删除",
        "刚才那条改到",
    ] {
        assert!(follow_up(raw, false).is_err(), "{raw}");
    }
}

#[test]
fn ordinal_resolution_deduplicates_and_refuses_expired_context() {
    let reference = |raw| follow_up(raw, false).unwrap().unwrap().reference;
    let find = |id: &i64| {
        (*id > 0).then(|| DeadlineTarget {
            id: *id,
            evidence_key: format!("e{id}"),
            title: "作业".into(),
            kind: "HOMEWORK".into(),
            source: None,
            previous: None,
        })
    };
    let rows = reference("刚才查到的作业改到明天")
        .resolve(None, None, &[4, 0, 4, 9], first(), find)
        .unwrap();
    assert!(rows.choose);
    assert_eq!(
        rows.choices
            .iter()
            .map(|(n, t)| (*n, t.id))
            .collect::<Vec<_>>(),
        [(1, 4), (4, 9)]
    );
    let second = reference("第二条作业改到明天");
    assert_eq!(
        second
            .resolve(None, None, &[4, 9], first(), find)
            .unwrap()
            .choices[0]
            .1
            .id,
        9
    );
    assert!(second.resolve(None, None, &[4], first(), find).is_err());
    let recent = reference("这条改到明天");
    assert!(recent
        .resolve(None, Some((&4, first())), &[], next(), find)
        .is_err());
    assert!(recent
        .resolve(None, Some((&4, first() + 1)), &[], next(), find)
        .is_ok());
}
