use super::*;
use easyddl_course_links::{assignment_key, group_key};

fn homework_rule() -> TimingRule {
    TimingRule {
        kind: "HOMEWORK".into(),
        group: "a".repeat(64),
        marker: "作答关门时间".into(),
    }
}

fn event_rule() -> TimingRule {
    TimingRule {
        kind: "EVENT".into(),
        group: "a".repeat(64),
        marker: "报名窗口关闭".into(),
    }
}

fn message(body: &str, at: i64, key: &str) -> Evidence {
    Evidence {
        provenance: "a".repeat(64),
        ..original("QQ", body, at, key)
    }
}

#[test]
fn verification_binds_a_single_actual_conversation_to_the_original_post() {
    let group = "a".repeat(64);
    let display = "同名活动群";
    let named = group_key("WECHAT", display);
    let receipts = format!("{named}:{}\n{group}:{}", first(), first());
    assert_eq!(verified_group("WECHAT", &receipts, first(), display), group);
    assert_eq!(verified_group("WECHAT", &receipts, first(), "其他群"), "");
    assert_eq!(verified_group("WECHAT", &receipts, first(), ""), "");
    assert_eq!(
        verified_group(
            "WECHAT",
            &format!("{receipts}\n{}", "b".repeat(64)),
            first(),
            display
        ),
        ""
    );
    assert_eq!(
        verified_group("WECHAT", &format!("{group}:{}", first()), next(), ""),
        ""
    );
    assert_eq!(verified_group("QQ", &group, next(), ""), group);
    assert_eq!(verified_group("APP", &group, next(), ""), "");
    assert_eq!(verified_group("QQ", &"z".repeat(64), first(), ""), "");
}

#[test]
fn labels_round_trip_in_java_order_without_leaking_group_bindings() {
    let home = homework_rule();
    let event = event_rule();
    let labels = encode_labels(&[event.label(), home.label()]).unwrap();
    assert_eq!(
        labels,
        json!([["HOMEWORK", "作答关门时间"], ["EVENT", "报名窗口关闭"]])
    );
    assert_eq!(
        decode_labels(&labels).unwrap(),
        vec![home.label(), event.label()]
    );
    for raw in [
        json!([["EVENT", "提交时间"]]),
        json!([["HOMEWORK", "未批准标签"]]),
        json!([["EVENT", "报名窗口关闭"], ["EVENT", "报名窗口关闭"]]),
        json!([["EVENT", "报名窗口关闭", "extra"]]),
        json!({"kind":"EVENT","marker":"报名窗口关闭"}),
        json!([[1, 2]]),
    ] {
        assert!(decode_labels(&raw).is_err(), "{raw}");
    }
    let timing = encode_timing(&[home.clone(), event.clone()]).unwrap();
    assert!(timing[0].get("kind").is_none());
    assert_eq!(timing[1]["kind"], "EVENT");
    let raw = json!({"fingerprint":"1\n", "rules":[], "timing":timing, "cutoffMemory":[["HOMEWORK","统一收作业"]]}).to_string();
    assert_eq!(decode_timing(&raw), vec![home, event]);
    let mut inbox = Inbox::default();
    inbox.set("homework.patterns", raw);
    assert_eq!(cutoff_labels(&inbox).len(), 3);
    assert!(decode_timing("malformed").is_empty());
}

#[test]
fn only_two_independent_exact_assignments_teach_a_label() {
    let first_originals = [
        message(
            "私有课程第一份作业\n作答关门时间：12月1日 21:00",
            first(),
            "one",
        ),
        original(
            "CHAOXING",
            "第一份作业\n剩余5天9小时(抓取时)",
            first(),
            "clock",
        ),
    ];
    let second_originals = [
        message(
            "私有课程第二份作业\n作答关门时间：12月4日 22:00",
            next(),
            "two",
        ),
        original("CHAOXING", "第二份作业\n截止时间 2026-12-04", next(), "day"),
    ];
    let base = "https://mooc.mooc.ucas.edu.cn/work/detail?courseId=438&clazzId=39&workId=";
    let first_key = assignment_key(&format!("{base}11")).unwrap();
    let alias = assignment_key(&format!("{base}11").replace("clazzId", "classId")).unwrap();
    let second_key = assignment_key(&format!("{base}12")).unwrap();
    let first_clock = Some(time("2026-12-01 21:00"));
    let second_clock = Some(time("2026-12-04 22:00"));
    assert!(homework_samples(&first_key, &first_originals, None, first()).is_empty());
    assert!(homework_samples(&first_key, &first_originals[..1], first_clock, first()).is_empty());
    assert!(homework_samples(&second_key, &second_originals, first_clock, first()).is_empty());
    assert!(homework_samples(&first_key, &first_originals, first_clock, first() + 1).is_empty());
    let mut stale = first_originals.to_vec();
    stale.push(original(
        "WECHAT",
        "第一份作业延期到12月2日21:00",
        next(),
        "later",
    ));
    assert!(homework_samples(&first_key, &stale, first_clock, first()).is_empty());
    let mut samples = homework_samples(&first_key, &first_originals, first_clock, first());
    assert_eq!(samples.len(), 1);
    assert!(timing_candidates(&samples).is_empty());
    let mut duplicate = samples.clone();
    duplicate.extend(homework_samples(
        &alias,
        &second_originals,
        second_clock,
        first(),
    ));
    assert!(timing_candidates(&duplicate).is_empty());
    samples.extend(homework_samples(
        &second_key,
        &second_originals,
        second_clock,
        first(),
    ));
    assert_eq!(timing_candidates(&samples), [homework_rule()]);
    assert!(timing_conflicts(&samples).is_empty());
    samples[0].reported = clock("2026-12-01 21:01");
    assert_eq!(timing_conflicts(&samples), [homework_rule()]);
    assert!(timing_candidates(&samples).is_empty());
    let mut inbox = Inbox::default();
    for (index, (originals, stamp)) in [
        (first_originals, first_clock),
        (second_originals, second_clock),
    ]
    .into_iter()
    .enumerate()
    {
        let mut item = homework(originals.into());
        item.identity = format!("live:chaoxing:{index}");
        item.link = format!("{base}{}", index + 11);
        item.work = Some(Work {
            deadline: stamp,
            ..Work::default()
        });
        inbox.insert(item);
    }
    assert_eq!(
        timing_candidates(&timing_samples(&inbox, first())),
        [homework_rule()]
    );
}

#[test]
fn replayed_relative_time_is_bound_to_its_earliest_verified_post() {
    let raw = "第八次作业\n作答关门时间：明晚八点";
    let original_post = message(raw, first(), "first");
    let replay = message(raw, next(), "replay");
    let rule = homework_rule();
    let read =
        |e: &[Evidence]| explain_homework(e, "", None, next(), &[], std::slice::from_ref(&rule));
    let initial = read(std::slice::from_ref(&original_post));
    assert_eq!(initial.date, Some(clock("2026-11-26 20:00")));
    assert_eq!(
        initial.proofs,
        [Proof::new(ProofKind::LearnedNotice, "QQ", "first")]
    );
    assert_eq!(read(&[replay.clone(), original_post.clone()]), initial);
    let official = original(
        "CHAOXING",
        "第八次作业\n截止时间 2026-11-26 20:00",
        first(),
        "official",
    );
    let examples = [replay, official, original_post.clone()];
    assert_eq!(homework_samples("work1", &examples, None, first()).len(), 1);
    assert!(homework_samples("work1", &examples, None, first() + 1).is_empty());
    let changed = message(&raw.replace("八点", "九点"), next(), "changed");
    let conflict = read(&[original_post.clone(), changed]);
    assert!(conflict.conflict());
    assert_eq!(
        conflict
            .proofs
            .iter()
            .map(|p| p.evidence_key.as_str())
            .collect::<Vec<_>>(),
        ["first", "changed"]
    );
    let stale = message(raw, first() + 3 * 86_400_000 + 1, "late");
    assert!(read(&[stale, original_post.clone()]).conflict());
    let mut other = original_post.clone();
    other.provenance = "b".repeat(64);
    assert_eq!(read(&[other]).date, None);
    let mut inbox = Inbox::default();
    inbox.set(
        "homework.patterns",
        json!({"rules":[], "fingerprint":"", "timing":encode_timing(&[homework_rule()]).unwrap()}),
    );
    let item = homework(vec![
        original_post,
        original("CHAOXING", "作业\n截止时间 2026-11-26", next(), "list"),
    ]);
    assert_eq!(effective(&item), Some(date("2026-11-26")));
    assert_eq!(effective_in(&inbox, &item), initial.date);
    assert_eq!(
        explain_in(&inbox, &item).proofs,
        [
            Proof::new(ProofKind::CourseList, "CHAOXING", "list"),
            Proof::new(ProofKind::LearnedNotice, "QQ", "first"),
        ]
    );
}

#[test]
fn signup_learning_requires_matching_inspected_articles_forms_and_titles() {
    let mut inbox = Inbox::default();
    for (i, (title, stamp)) in [
        ("图像创作交流工作坊", "2026-12-01 19:00"),
        ("声音设计体验工作坊", "2026-12-02 20:00"),
    ]
    .into_iter()
    .enumerate()
    {
        let page = format!("https://www.example.org/notice/{i}.htm");
        let form = format!("https://example.org/forms/{i}");
        let article = Evidence {
            origin: "官网 · 公告正文".into(),
            link: page.clone(),
            ..original(
                "WEB",
                &format!("{title}报名通知\n{page}\n报名入口 {form}\n报名截止时间：{stamp}"),
                first(),
                "article",
            )
        };
        let chat = message(
            &format!("{title}报名通知\n报名窗口关闭：{stamp}\n报名入口：{form}"),
            first(),
            "chat",
        );
        inbox.insert(Item {
            kind: "EVENT".into(),
            updated: first(),
            due: Some(time(stamp)),
            link: form,
            general: format!("page{i}\thttps://www.example.org\t{}\tOPEN", first()),
            evidence: vec![article, chat],
            ..Item::default()
        });
    }
    let samples = timing_samples(&inbox, first());
    assert_eq!(samples.len(), 2);
    assert_eq!(timing_candidates(&samples), [event_rule()]);
    inbox.items[0].evidence[1].body = inbox.items[0].evidence[1]
        .body
        .replace("forms/0", "forms/1");
    assert_eq!(timing_samples(&inbox, first()).len(), 1);
    inbox.items[1].evidence[0].origin = "网页汇入".into();
    assert!(timing_samples(&inbox, first()).is_empty());
    let msg = "项目交流晚会报名通知\n报名窗口关闭：明晚八点";
    let post = message(msg, next(), "original");
    let copy = message(msg, later(), "copy");
    let expected = signup_deadline(&[copy, post.clone()], &[event_rule()]);
    assert_eq!(expected.date, Some(clock("2026-11-27 20:00")));
    assert_eq!(expected.proofs[0].evidence_key, "original");
    let changed = message(&msg.replace("八点", "九点"), next(), "changed");
    assert!(signup_deadline(&[post, changed], &[event_rule()]).conflict());
    assert!(signup_deadline(
        &[message(&format!("{msg}？"), next(), "question")],
        &[event_rule()]
    )
    .date
    .is_none());
}
