use super::*;

const LINK: &str = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=12&clazzId=5&workId=33";

fn course_inbox(now: i64) -> Inbox {
    let mut inbox = Inbox::default();
    let mut assignment = row("报告", "CHAOXING", now);
    assignment.link = LINK.into();
    assignment.evidence[0].link = LINK.into();
    assignment.reminded = assignment.due;
    assignment.reminder_override = Some(90);
    inbox.insert(assignment);
    mark_changes(&Inbox::default(), &mut inbox, now);
    inbox
}

#[test]
fn fresh_submission_and_rework_require_monotonic_verified_receipts() {
    let now = at("2026-12-12T14:00");
    let mut inbox = course_inbox(now);
    let submit = CourseReceipt::new("SUBMITTED", now + 1, None);
    assert!(apply_course_receipt(&mut inbox, 1, &submit, now + 10).unwrap());
    let done = inbox.item(1).unwrap();
    assert!(done.submitted && done.done);
    assert_eq!(done.completed_at, Some(now + 10));
    assert_eq!(last_course_submission(done), now + 1);
    assert_eq!(state(done), "已提交");
    assert_eq!(update_count(&inbox), 0);
    let saved = inbox.clone();
    assert!(!apply_course_receipt(&mut inbox, 1, &submit, now + 11).unwrap());
    assert!(!set_done(&mut inbox, 1, false, now + 11).unwrap());
    for state in ["PENDING", "CLOSED", "RETRY", "MAKEUP"] {
        let stale = CourseReceipt::new(state, now + 1, Some(now + 1));
        assert!(!apply_course_receipt(&mut inbox, 1, &stale, now + 12).unwrap());
    }
    let pending = CourseReceipt::new("PENDING", now + 5, Some(now + 1));
    assert!(!apply_course_receipt(&mut inbox, 1, &pending, now + 12).unwrap());
    assert_eq!(inbox, saved);
    let retry = CourseReceipt::new("RETRY", now + 13, Some(now + 1));
    assert!(apply_course_receipt(&mut inbox, 1, &retry, now + 14).unwrap());
    let reopened = inbox.item(1).unwrap();
    assert!(!reopened.closed());
    assert_eq!(reopened.completed_at, None);
    assert_eq!(reopened.reminded, None);
    assert_eq!(reopened.reminder_override, Some(90));
    assert_eq!(last_course_reopen(reopened), now + 13);
    assert_eq!(updates(&inbox)[0].label(), "恢复");
    assert_eq!(updates(&inbox)[0].sequence, 2);
    let stale = CourseReceipt::new("SUBMITTED", now + 13, None);
    let saved = inbox.clone();
    assert!(!apply_course_receipt(&mut inbox, 1, &stale, now + 20).unwrap());
    assert!(!apply_course_receipt(&mut inbox, 1, &submit, now + 20).unwrap());
    assert!(!apply_course_receipt(&mut inbox, 1, &retry, now + 20).unwrap());
    assert_eq!(inbox, saved);
    let again = CourseReceipt::new("SUBMITTED", now + 21, None);
    assert!(apply_course_receipt(&mut inbox, 1, &again, now + 22).unwrap());
    assert_eq!(update_count(&inbox), 0);
    assert_eq!(last_course_submission(inbox.item(1).unwrap()), now + 21);
    assert_eq!(activity(inbox.item(1).unwrap()).len(), 3);
    assert_eq!(source_history(&inbox).items.len(), 1);
}

#[test]
fn old_format_completion_remains_evidence_after_reopening() {
    let now = at("2026-12-12T14:00");
    for prior in [Some(now + 3), None] {
        let mut inbox = course_inbox(now);
        let item = inbox.item_mut(1).unwrap();
        assert!(with_done(item, true, true, now + 1));
        assert!(activity(item).is_empty());
        let at = prior.unwrap_or(now + 1);
        let equal = CourseReceipt::new("MAKEUP", at, prior);
        assert!(!apply_course_receipt(&mut inbox, 1, &equal, now + 4).unwrap());
        let reopen = CourseReceipt::new("MAKEUP", now + 5, prior);
        assert!(apply_course_receipt(&mut inbox, 1, &reopen, now + 6).unwrap());
        let item = inbox.item(1).unwrap();
        assert_eq!(
            activity(item),
            vec![
                Activity::new("SUBMITTED", "CHAOXING", at),
                Activity::new("REOPENED", "CHAOXING", now + 5)
            ]
        );
        assert!(!item.closed());
    }
}

#[test]
fn invalid_or_unverified_course_receipts_leave_inbox_untouched() {
    let now = at("2026-12-12T14:00");
    let mut inbox = course_inbox(now);
    for time in [0, at("2026-08-11T23:59"), now + 1] {
        let proof = CourseReceipt::new("SUBMITTED", time, None);
        assert!(!apply_course_receipt(&mut inbox, 1, &proof, now).unwrap());
    }
    let mut bad = CourseReceipt::new("SUBMITTED", now, None);
    bad.reopens = true;
    assert!(apply_course_receipt(&mut inbox, 1, &bad, now).is_err());
    assert!(apply_course_receipt(
        &mut inbox,
        1,
        &CourseReceipt::new("NOT_VERIFIED", now, None),
        now
    )
    .is_err());
    assert_eq!(inbox, course_inbox(now));
    let submit = CourseReceipt::new("SUBMITTED", now, None);
    assert!(apply_course_receipt(&mut inbox, 1, &submit, now).unwrap());
    for link in [
        "",
        "https://example.org/work/task?courseId=1&clazzId=1&workId=1",
        "https://mooc.mooc.ucas.edu.cn/work/task?courseId=1&workId=1",
    ] {
        inbox.item_mut(1).unwrap().link = link.into();
        let saved = inbox.clone();
        assert!(!apply_course_receipt(
            &mut inbox,
            1,
            &CourseReceipt::new("RETRY", now + 1, None),
            now + 1
        )
        .unwrap());
        assert_eq!(inbox, saved);
    }
    let sample = load_sample(&mut inbox, now).unwrap();
    inbox.item_mut(sample).unwrap().link = LINK.into();
    let unchanged = inbox.clone();
    assert!(!apply_course_receipt(&mut inbox, sample, &submit, now).unwrap());
    assert_eq!(inbox, unchanged);
}

#[test]
fn manual_done_cannot_claim_submission_but_keeps_first_completion_date() {
    let now = at("2026-12-12T14:00");
    let mut inbox = course_inbox(now);
    assert!(set_done(&mut inbox, 1, true, now + 1).unwrap());
    assert!(!inbox.item(1).unwrap().submitted);
    let review = CourseReceipt::new("MAKEUP", now + 2, None);
    assert!(!apply_course_receipt(&mut inbox, 1, &review, now + 3).unwrap());
    assert!(inbox.item(1).unwrap().done);
    let submission = CourseReceipt::new("SUBMITTED", now + 5, None);
    assert!(apply_course_receipt(&mut inbox, 1, &submission, now + 6).unwrap());
    let submitted = inbox.item(1).unwrap();
    assert_eq!(submitted.completed_at, Some(now + 1));
    assert_eq!(last_course_submission(submitted), now + 5);
}
