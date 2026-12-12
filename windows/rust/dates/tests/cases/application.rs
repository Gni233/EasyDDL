use super::*;
use easyddl_rules::application_key;

fn now() -> i64 {
    time("2026-12-02 12:00")
}
fn earlier() -> i64 {
    time("2026-12-01 10:00")
}
fn recent() -> i64 {
    time("2026-12-02 08:00")
}

fn app(body: &str, at: i64, key: &str) -> Evidence {
    Evidence {
        provenance: application_key("test.checkin"),
        ..original("APP", body, at, key)
    }
}

fn book() -> Inbox {
    let mut inbox = Inbox::default();
    for e in [
        app(
            "培训签到\n内部说明不要展示\n- 有效期至：12月2日 19:00\n发送时间：12月1日 10:00",
            earlier(),
            "brief-a",
        ),
        app(
            "体测签到\n有效期至 2026-12-03 20:00\n开始时间：2026-12-03 09:00",
            recent(),
            "brief-b",
        ),
    ] {
        inbox.insert(Item {
            kind: "OTHER".into(),
            updated: e.time,
            evidence: vec![e],
            ..Item::default()
        });
    }
    inbox
}

fn suggest(inbox: &Inbox) -> Option<AppDeadlineSuggestion> {
    suggest_application_deadline(inbox, &application_key("test.checkin"), "签到", now())
}

#[test]
fn suggestions_reveal_two_fields_only_and_do_not_mutate_originals() {
    let mut inbox = book();
    let before = inbox.clone();
    let suggestion = suggest(&inbox).unwrap();
    assert_eq!(inbox, before);
    assert_eq!(suggestion.marker, "有效期至");
    assert_eq!(
        suggestion.previews,
        [
            AppDeadlinePreview {
                item_id: 2,
                evidence_key: "brief-b".into(),
                field: "有效期至：2026-12-03 20:00".into(),
                exact_time: time("2026-12-03 20:00")
            },
            AppDeadlinePreview {
                item_id: 1,
                evidence_key: "brief-a".into(),
                field: "有效期至：12月2日 19:00".into(),
                exact_time: time("2026-12-02 19:00")
            },
        ]
    );
    inbox.items.reverse();
    assert_eq!(suggest(&inbox), Some(suggestion));
    assert!(suggest_application_deadline(
        &inbox,
        &application_key("test.checkin"),
        "\u{00a0}",
        now()
    )
    .is_none());
    assert!(
        suggest_application_deadline(&inbox, &application_key("test.other"), "签到", now())
            .is_none()
    );
}

#[test]
fn forwarded_uncertain_or_ambiguous_examples_cannot_authorize_a_marker() {
    for raw in [
        "培训资料\n有效期至：12月3日 20:00",
        "培训签到\n转发消息：\n有效期至：12月3日 20:00",
        "培训签到\n【引用原文】\n有效期至：12月3日 20:00",
        "培训签到\n转发自办公室\n有效期至：12月3日 20:00",
        "培训签到\n转发的通知\n有效期至：12月3日 20:00",
        "培训签到\n> 有效期至：12月3日 20:00",
        "培训签到\nForwarded message:\n有效期至：12月3日 20:00",
        "培训签到\n有效期至：12月3日 20:00？",
        "培训签到\n有效期至：12月3日 20:00\n暂定",
        "培训签到\n有效期至：12月3日 20:00\n请问这个时间还会改吗",
        "培训签到\n有效期至：12月3日\n有效期至：明天 20:00",
        "培训签到\n有效期至：明天 20:00",
        "培训签到\n有效期至：12月3日",
        "培训签到\n有效期至：12月32日 20:00",
        "培训签到\n有效期至：12月3日 20:00\n延后至12月4日 21:00",
        "培训签到\n提醒时间：12月3日 20:00",
        "培训签到\n开始截止时间：12月3日 20:00",
        "培训签到\n提交截止提醒：12月3日 20:00",
        "培训签到\n原截止时间：12月3日 20:00",
    ] {
        let mut inbox = book();
        inbox.items[1].evidence[0].body = raw.into();
        assert!(suggest(&inbox).is_none(), "{raw}");
    }
    let mut foreign = book();
    foreign.items[1].evidence[0].provenance = application_key("test.foreign");
    assert!(suggest(&foreign).is_none());
    let mut imported = book();
    imported.items[1].evidence[0].channel = "IMPORT".into();
    assert!(suggest(&imported).is_none());
    let mut approximate = book();
    approximate.items[1].evidence[0].approximate = true;
    assert!(suggest(&approximate).is_none());
}

#[test]
fn independence_and_conflicts_are_checked_per_item_key_and_copy() {
    for extra in [
        "培训签到\n有效期至：12月4日 20:00",
        "培训签到\n有效期至：12月4日",
        "培训签到\n有效期至明天 20:00",
        "会议签到\n有效期至：12月3日 09:00\n有效期至：12月3日 10:00",
        "会议签到\n最晚签到：12月5日 21:00",
    ] {
        let mut inbox = book();
        inbox.items[0].evidence.push(app(extra, earlier(), "extra"));
        assert!(suggest(&inbox).is_none(), "{extra}");
    }
    let mut same = book();
    same.items[1].evidence[0].time = earlier();
    assert!(suggest(&same).is_none());
    same.items[1].evidence[0].time = recent();
    same.items[1].evidence[0].key = "brief-a".into();
    assert!(suggest(&same).is_none());
    let mut same_date = book();
    same_date.items[1].evidence[0].body = "会议签到\n有效期至：12月2日 19:00".into();
    assert!(suggest(&same_date).is_none());
    let mut pivot = book();
    pivot.items.push(Item {
        id: 3,
        kind: "OTHER".into(),
        updated: recent(),
        evidence: vec![app("考勤签到\n有效期至：12月2日 19:00", recent(), "pivot")],
        ..Item::default()
    });
    assert!(suggest(&pivot).is_some());
}

#[test]
fn four_calendar_month_window_is_inclusive_and_excludes_future_observations() {
    let boundary = time("2026-08-02 00:00");
    assert_eq!(learning_since(now()), Some(boundary));
    let mut inbox = book();
    for (at, accepted) in [(boundary, true), (boundary - 1, false), (now() + 1, false)] {
        inbox.items[0].evidence[0] = app("夏季签到\n有效期至：2026-08-03 19:00", at, "summer");
        assert_eq!(suggest(&inbox).is_some(), accepted);
    }
}
