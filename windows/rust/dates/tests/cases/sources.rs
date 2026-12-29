use super::*;
use ProofKind::*;

fn course_day() -> Evidence {
    original(
        "CHAOXING",
        "第八次作业\n截止时间 2026-12-01",
        first(),
        "course-date",
    )
}

fn chat_clock() -> Evidence {
    original(
        "QQ",
        "第八次作业\n截止时间：12月1日 20:00",
        next(),
        "group-clock",
    )
}

fn extension() -> Evidence {
    original(
        "WECHAT",
        "第八次作业\n截止时间由12月1日 20:00调整到12月2日 21:00",
        next(),
        "extension",
    )
}

#[test]
fn compatible_clocks_keep_both_proofs_and_unrelated_days_do_not_leak() {
    let item = homework(vec![course_day(), chat_clock()]);
    let reading = explain(&item);
    assert_eq!(reading.date, Some(clock("2026-12-01 20:00")));
    assert_eq!(
        reading.proofs,
        [
            Proof::new(CourseList, "CHAOXING", "course-date"),
            Proof::new(Notice, "QQ", "group-clock"),
        ]
    );
    let foreign = original("QQ", "作业截止12月2日 21:00", next(), "foreign");
    let day_only = explain(&homework(vec![course_day(), foreign.clone()]));
    assert_eq!(day_only.date, Some(date("2026-12-01")));
    assert_eq!(
        day_only.proofs,
        [Proof::new(CourseList, "CHAOXING", "course-date")]
    );
    let conflicting = explain(&homework(vec![chat_clock(), foreign]));
    assert!(conflicting.conflict());
    assert!(!conflicting.application_conflict());
    assert_eq!(conflicting.date, None);
    let mut uncertain = chat_clock();
    uncertain.approximate = true;
    assert_eq!(effective(&homework(vec![uncertain])), None);
}

#[test]
fn latest_transition_wins_over_amendment_but_unchanged_refresh_does_not() {
    let same = original(
        "CHAOXING",
        "第八次作业\n截止时间 2026-12-01",
        later(),
        "unchanged-list",
    );
    let new = original(
        "CHAOXING",
        "第八次作业\n截止时间 2026-12-03 22:00",
        later(),
        "new-list",
    );
    let mut amended = homework(vec![course_day(), extension(), same.clone()]);
    let reading = explain(&amended);
    assert_eq!(reading.date, Some(clock("2026-12-02 21:00")));
    assert_eq!(
        reading.proofs,
        [Proof::new(Revision, "WECHAT", "extension")]
    );
    assert!(reconcile(&mut amended));
    assert!(amended.amended);
    assert_eq!(amended.due, Some(time("2026-12-02 21:00")));
    assert!(!reconcile(&mut amended));
    assert!(!reobserved_course_change(
        &[course_day()],
        &same.body,
        later()
    ));
    assert!(reobserved_course_change(
        &[course_day()],
        &new.body,
        later()
    ));
    amended.evidence.pop();
    amended.evidence.push(new);
    assert!(reconcile(&mut amended));
    assert_eq!(
        explain(&amended).proofs,
        [Proof::new(CourseList, "CHAOXING", "new-list")]
    );
    assert_eq!(amended.due, Some(time("2026-12-03 22:00")));
    assert!(amended.amended);
}

#[test]
fn simultaneous_conflicts_and_reposted_relative_revisions_are_conservative() {
    let competitor = original("QQ", "第八次作业\n延期到12月3日 21:00", next(), "competing");
    let mut item = homework(vec![chat_clock(), extension(), competitor]);
    item.due = Some(first());
    let decision = revision_decision(&item.evidence).unwrap();
    assert!(decision.conflict);
    assert!(reconcile(&mut item));
    assert!(item.attention && item.due.is_none());
    assert!(explain(&item).conflict());
    let e = original("WECHAT", "第八次作业延期到明晚八点", next(), "original");
    let copy = original("QQ", &e.body, later(), "copy");
    let revised = revision_decision(&[copy, e.clone(), chat_clock()]).unwrap();
    assert_eq!(revised.changed_at, next());
    assert_eq!(revised.evidence_key, "original");
    assert_eq!(revised.exact_time(), Some(time("2026-11-27 20:00")));
    assert_eq!(revision_decision(&[e]), None);
    for raw in [
        "延期到明天？",
        "能否延期到下周五",
        "据说延期到明晚八点",
        "不延期到12月3日",
        "延期到明天或后天",
    ] {
        assert!(revision(raw, first()).is_none(), "{raw}");
    }
    let mut only_day = homework(vec![
        chat_clock(),
        original("WECHAT", "新的截止日期为12月5日", later(), "day"),
    ]);
    only_day.due = Some(time("2026-12-01 20:00"));
    assert!(reconcile(&mut only_day));
    assert_eq!(only_day.due, None);
    assert_eq!(effective(&only_day), Some(date("2026-12-05")));
}

#[test]
fn verified_detail_fills_only_compatible_formal_dates_and_never_overrides_revision() {
    let exact = time("2026-12-01 23:59");
    let mut item = homework(vec![course_day()]);
    item.work = Some(Work {
        deadline: Some(exact),
        overview: "截止时间 2026-12-03 12:00".into(),
        ..Work::default()
    });
    assert_eq!(course_detail_time(&item.evidence, Some(exact)), Some(exact));
    assert_eq!(
        explain(&item).proofs,
        [Proof::new(CourseDetail, "CHAOXING", "")]
    );
    item.evidence.push(extension());
    assert_eq!(course_detail_time(&item.evidence, Some(exact)), None);
    assert_eq!(
        explain(&item).proofs,
        [Proof::new(Revision, "WECHAT", "extension")]
    );
    item.evidence.pop();
    item.evidence.push(original(
        "CHAOXING",
        "作业\n截止时间 2026-12-03 22:00",
        later(),
        "new",
    ));
    assert_eq!(course_detail_time(&item.evidence, Some(exact)), None);
    assert_eq!(
        explain(&item).proofs,
        [Proof::new(CourseList, "CHAOXING", "new")]
    );
    let countdown = original(
        "CHAOXING",
        "第八次作业\n剩余2小时20分钟(抓取时)",
        first(),
        "relative",
    );
    item.evidence = vec![countdown];
    assert_eq!(effective(&item), Some(clock("2026-12-01 23:59")));
    item.work = None;
    assert!(effective(&item).unwrap().approximate);
    assert_eq!(
        explain(&item).proofs,
        [Proof::new(Countdown, "CHAOXING", "relative")]
    );
    assert_eq!(super::exact(&item), None);
}

#[test]
fn stored_and_restored_values_do_not_misattribute_stale_evidence() {
    let mut item = homework(vec![chat_clock()]);
    item.due = Some(time("2026-12-01 20:00"));
    assert_eq!(source_basis(&item).proofs[0].kind, Notice);
    item.due = Some(time("2026-12-04 20:00"));
    assert_eq!(source_basis(&item).proofs[0].kind, Stored);
    item.identity = "live:sync:fixture".into();
    item.evidence.clear();
    assert_eq!(source_basis(&item).proofs[0].kind, Synced);
    item.general = "\t\t0\tarticle-day:2026-12-04\tOPEN".into();
    item.due = None;
    assert_eq!(source_basis(&item).date, Some(date("2026-12-04")));
    assert_eq!(source_basis(&item).proofs[0].kind, Synced);
    assert_eq!(exact(&item), None);
}

#[test]
fn explicit_markers_are_literal_and_scoped() {
    let custom = original(
        "WECHAT",
        "本校实验室预约\n• 关门(二)：12月1日 19:00之前",
        next(),
        "rule",
    );
    let marker = DeadlineMarker {
        source: Some("WECHAT".into()),
        text: "关门(二)：".into(),
    };
    let basis = explain_marked(std::slice::from_ref(&custom), std::slice::from_ref(&marker));
    assert_eq!(basis.date, Some(clock("2026-12-01 19:00")));
    assert_eq!(basis.proofs, [Proof::new(Rule, "WECHAT", "rule")]);
    let mut unrelated = custom.clone();
    unrelated.channel = "QQ".into();
    assert!(explain_marked(&[unrelated], std::slice::from_ref(&marker))
        .proofs
        .is_empty());
    let mut second = custom.clone();
    second.body = second.body.replace("19:00", "21:00");
    assert!(explain_marked(&[custom, second], &[marker]).conflict());
}

#[test]
fn application_conditions_cannot_cross_originals_or_receipts() {
    let selected = "a".repeat(64);
    let mut inbox = Inbox::default();
    inbox.set("rule.itemRules", json!({"rules":[{
        "kind":"OTHER","source":"APP","application":{"label":"校务","key":selected},
        "contains":"审批","deadlineMarker":"最晚送签","originalText":{"all":["校内","竞赛"],"none":["广告"]}
    }]}));
    let app = |body: &str, key: &str, receipt: &str| Evidence {
        provenance: receipt.into(),
        ..original("APP", body, first(), key)
    };
    let clean = app(
        "审批面向校内竞赛\n最晚送签：明天 19:05",
        "selected",
        &selected,
    );
    let mut item = Item {
        kind: "OTHER".into(),
        evidence: vec![
            app(
                "审批面向校内竞赛\n最晚送签：明天 18:05",
                "foreign",
                &"b".repeat(64),
            ),
            app("审批面向校内\n最晚送签：明天 18:05", "split", &selected),
            app("审批竞赛", "word", &selected),
            app(
                "审批面向校内竞赛的广告\n最晚送签：明天 06:10",
                "ad",
                &selected,
            ),
            app("审批面向校内竞赛\n最晚送签：明天 06:10", "unknown", ""),
        ],
        ..Item::default()
    };
    let resolver = DeadlineResolver::from_inbox(&inbox);
    assert_eq!(resolver.effective(&item), None);
    item.evidence.push(clean);
    assert_eq!(resolver.effective(&item), Some(clock("2026-11-26 19:05")));
    assert_eq!(
        resolver.explain(&item).proofs,
        [Proof::new(Rule, "APP", "selected")]
    );
    item.evidence.push(app(
        "审批面向校内竞赛\n最晚送签：明天 21:05",
        "conflict",
        &selected,
    ));
    assert!(resolver.application_conflict(&item));
    assert_eq!(
        resolver.explain(&item).proofs,
        [
            Proof::new(Conflict, "APP", "selected"),
            Proof::new(Conflict, "APP", "conflict"),
        ]
    );
    assert!(correct(&mut item, "明天", first()).unwrap());
    assert!(!resolver.application_conflict(&item));
    assert_eq!(resolver.explain(&item).proofs[0].kind, Manual);
    assert!(resolver.source_basis(&item).application_conflict());
}

#[test]
fn empty_signup_field_repair_requires_the_original_decision_and_no_web_source() {
    let mut item = Item {
        kind: "EVENT".into(),
        general: format!("\t\t{}\tOPEN", first()),
        due: Some(time("2026-11-27 14:30")),
        reminded: Some(time("2026-11-27 14:30")),
        evidence: vec![original(
            "QQ",
            "校园开放日报名通知\n报名截止：\n开场：后天 14:30",
            first(),
            "event",
        )],
        ..Item::default()
    };
    assert!(!repair_signup_deadline(&mut item, true));
    item.evidence[0].time += 1;
    assert!(!repair_signup_deadline(&mut item, false));
    item.evidence[0].time = first();
    assert!(repair_signup_deadline(&mut item, false));
    assert_eq!(item.due, None);
    assert_eq!(item.reminded, None);
    assert!(!repair_signup_deadline(&mut item, false));
    item.evidence[0].body = "校园开放日报名通知\n报名截止：周五\n开场：后天 14:30".into();
    assert_eq!(effective(&item), Some(date("2026-11-27")));
    assert_eq!(exact(&item), None);
}

#[test]
fn simultaneous_formal_batches_are_order_independent_and_reobserve_exact_resolution() {
    let early = original(
        "CHAOXING",
        "合成作业\n截止时间 2026-12-01 18:00",
        later(),
        "a",
    );
    let late = original(
        "CHAOXING",
        "合成作业\n截止时间 2026-12-01 20:00",
        later(),
        "b",
    );
    let day_only = original("CHAOXING", "合成作业\n截止时间 2026-12-01", later(), "day");
    let later_day = original("CHAOXING", &day_only.body, later() + 1000, "later-day");
    let confirmed = original("CHAOXING", &late.body, later() + 2000, "confirmed");
    for (a, b) in [(early.clone(), late.clone()), (late.clone(), early.clone())] {
        for evidence in [
            vec![a.clone(), b.clone(), day_only.clone()],
            vec![day_only.clone(), a.clone(), b.clone()],
            vec![a.clone(), later_day.clone(), b.clone()],
            vec![extension(), a.clone(), b.clone(), later_day.clone()],
        ] {
            let mut item = homework(evidence);
            item.due = Some(time("2026-12-01 18:00"));
            let decision = revision_decision(&item.evidence).unwrap();
            assert!(decision.conflict && decision.exact_time().is_none());
            assert!(reconcile(&mut item));
            assert!(item.attention && item.due.is_none());
            assert!(explain(&item).conflict());
            assert!(effective(&item).is_none());
            assert!(reobserved_course_change(
                &item.evidence,
                &confirmed.body,
                confirmed.time
            ));
            item.evidence.push(confirmed.clone());
            assert!(reconcile(&mut item));
            assert!(!item.attention);
            assert_eq!(item.due, Some(time("2026-12-01 20:00")));
            assert_eq!(
                revision_decision(&item.evidence).unwrap().evidence_key,
                "confirmed"
            );
        }
    }
    for rows in [
        vec![early.clone(), day_only.clone()],
        vec![day_only.clone(), early.clone()],
    ] {
        let item = homework(rows.clone());
        assert_eq!(revision_decision(&rows), None); // ordinary evidence is not an amendment
        let basis = explain(&item);
        assert_eq!(basis.date, Some(clock("2026-12-01 18:00")));
        assert_eq!(basis.proofs, [Proof::new(CourseList, "CHAOXING", "a")]);
        let mut amended = rows;
        amended.push(extension());
        let decision = revision_decision(&amended).unwrap();
        assert!(!decision.conflict && !decision.revised);
        assert_eq!(decision.exact_time(), Some(time("2026-12-01 18:00")));
    }
}
