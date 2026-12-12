//! Status receipts are evidence from a completed, verified course check.
//! No action here launches a browser, submits coursework or writes to disk.
use crate::{
    day_start, history::trim_after_edit, last_course_reopen, last_course_submission, local_time,
    record_activity, source_closed, updates::publish_event, with_done, Activity,
};
use chrono::Months;
use easyddl_course_links::{assignment_course_target, assignment_key, exact_class};
use easyddl_domain::Inbox;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CourseReceipt {
    pub status: String,
    pub checked_at: i64,
    /// The last *verified* submitted timestamp available in the course check
    /// cache, before that entry is replaced. A local completion is not proof.
    pub previous_submitted_at: Option<i64>,
    pub reopens: bool,
}

impl CourseReceipt {
    pub fn new(status: &str, checked_at: i64, previous_submitted_at: Option<i64>) -> Self {
        Self {
            status: status.to_owned(),
            checked_at,
            previous_submitted_at,
            reopens: matches!(status, "MAKEUP" | "RETRY"),
        }
    }
}

/// The caller verifies the provider, target identity, and freshness of the
/// underlying course check. This layer also enforces local submission/rework
/// ordering, exact class for rework, and the four-month review boundary.
/// Returns true iff the inbox changed, including new historical evidence.
pub fn apply_course_receipt(
    inbox: &mut Inbox,
    id: i64,
    receipt: &CourseReceipt,
    now: i64,
) -> Result<bool, String> {
    let status = receipt.status.as_str();
    if !matches!(
        status,
        "SUBMITTED" | "PENDING" | "MAKEUP" | "RETRY" | "CLOSED"
    ) || receipt.reopens != matches!(status, "MAKEUP" | "RETRY")
    {
        return Err("无法识别课程核对状态。".into());
    }
    let cutoff = local_time(now)
        .and_then(|t| t.date_naive().checked_sub_months(Months::new(4)))
        .and_then(day_start)
        .ok_or_else(|| "无法核对课程检查时间。".to_owned())?;
    let at = receipt.checked_at;
    if at <= 0 || at > now || at < cutoff {
        return Ok(false);
    }
    let Some(item) = inbox.item_mut(id) else {
        return Ok(false);
    };
    if item.sample
        || item.kind != "HOMEWORK"
        || source_closed(item)
        || assignment_key(&item.link).is_none()
    {
        return Ok(false);
    }
    if receipt.reopens
        && !assignment_course_target(&item.link).is_some_and(|target| exact_class(&target))
    {
        return Ok(false);
    }
    let last_reopen = last_course_reopen(item);
    let last_submission = last_course_submission(item);
    let historical = receipt
        .previous_submitted_at
        .filter(|time| *time > 0)
        .unwrap_or_default();
    let reopens = item.submitted && receipt.reopens;
    let missing_submission = item.submitted && last_submission <= last_reopen;
    let mut submitted_at = last_submission.max(historical);
    if reopens && missing_submission && historical == 0 {
        submitted_at = submitted_at.max(item.completed_at.unwrap_or_default());
    }
    if at < historical
        || at == historical && status != "SUBMITTED"
        || reopens && at <= submitted_at.max(last_reopen)
        || status == "SUBMITTED" && !item.submitted && at <= last_reopen
    {
        return Ok(false);
    }

    let mut changed = false;
    if missing_submission && submitted_at > last_reopen {
        changed |= record_activity(item, Activity::new("SUBMITTED", "CHAOXING", submitted_at));
    }
    if reopens && with_done(item, false, false, now) {
        let event = Activity::new("REOPENED", "CHAOXING", at);
        if record_activity(item, event.clone()) {
            publish_event(inbox, id, event.key());
        }
        changed = true;
    } else if status == "SUBMITTED" && with_done(item, true, true, now) {
        record_activity(item, Activity::new("SUBMITTED", "CHAOXING", at));
        changed = true;
    }
    if changed {
        trim_after_edit(inbox, now);
    }
    Ok(changed)
}
