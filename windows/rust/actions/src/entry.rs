use crate::{remembered_item, source_closed, status, ItemRef};
use easyddl_action_links::{approval_instance, https, link_key, signup_key, signup_links};
use easyddl_course_links::{assignment_key, course_page, Provider};
use easyddl_domain::{Inbox, Item};

/// Label for the detailed view. A label alone never authorizes opening
/// an address, submitting homework or accepting an approval.
pub fn action_label(item: &Item) -> &'static str {
    let link = &item.link;
    match item.kind.as_str() {
        "EVENT" => "查看报名原文",
        "SCHEDULE" => "打开日程链接",
        "REFERENCE" => "打开资料",
        "OTHER" if approval_instance(link).is_some() => "查看审批",
        "HOMEWORK" if assignment_key(link).is_some() => {
            if item.submitted {
                "查看提交详情"
            } else {
                "作业详情与提交"
            }
        }
        "HOMEWORK"
            if course_page(link) && https(link).is_some_and(|u| matches!(u.path(), "" | "/")) =>
        {
            "打开课程平台"
        }
        "HOMEWORK" => "打开作业原链接",
        _ => "打开原链接",
    }
}

pub fn change_heading(item: &Item) -> &'static str {
    match (item.kind.as_str(), status(item).as_str()) {
        ("SCHEDULE", "REOPENED") => "日程已恢复",
        ("SCHEDULE", _) => "日程时间已更新",
        (_, "REOPENED") => "报名已恢复",
        _ => "截止时间已更新",
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    pub label: String,
    pub address: String,
}

fn has_signup_original(item: &Item) -> bool {
    let Some(form) = signup_key(&item.link) else {
        return false;
    };
    item.evidence.iter().filter(|e| !e.approximate).any(|e| {
        let links = signup_links(&e.body);
        matches!(links.as_slice(), [only] if signup_key(only).as_ref() == Some(&form))
    })
}

/// Quick action for a query or update. Only an unambiguous form in an exact
/// original merits a direct registration label.
pub fn action_entry(item: &Item) -> Option<Entry> {
    if item.sample || source_closed(item) {
        return None;
    }
    link_key(&item.link)?;
    let label = match item.kind.as_str() {
        "HOMEWORK" => {
            if item.submitted {
                return None;
            }
            Provider::for_assignment(&item.link)?;
            assignment_key(&item.link)?;
            "作业详情与提交"
        }
        "EVENT" if has_signup_original(item) => "前往报名",
        "EVENT" | "SCHEDULE" | "REFERENCE" | "OTHER" => action_label(item),
        _ => return None,
    };
    Some(Entry {
        label: label.to_owned(),
        address: item.link.clone(),
    })
}

/// Resolve proof again at click time. A change to either the label or the
/// address requires a new preview, even if a canonical URL key is unchanged.
pub fn entry_current(inbox: &Inbox, reference: &ItemRef, entry: &Entry) -> bool {
    remembered_item(inbox, reference)
        .and_then(action_entry)
        .as_ref()
        == Some(entry)
}
