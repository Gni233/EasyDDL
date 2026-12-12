use crate::{Axis, DeadlineStatus, Entry, NaiveDate};
use chrono::{DateTime, Local};
use easyddl_dates::{self as dates, Date, DeadlineResolver};
use easyddl_domain::{Inbox, Item};
use std::collections::HashMap;

impl Axis {
    /// Use ids in list order, before applying a day filter. In particular,
    /// include processed items in this set so their history is still reachable.
    pub fn set_inbox(&mut self, inbox: &Inbox, ids: &[i64], now: i64) {
        self.set_inbox_with_actions(inbox, ids, now, |_| String::new());
    }

    /// Attach known course actions such as an open resubmission. Only call
    /// the lookup for actual, open homework, never for demos or closed items.
    pub fn set_inbox_with_actions(
        &mut self,
        inbox: &Inbox,
        ids: &[i64],
        now: i64,
        mut action: impl FnMut(&Item) -> String,
    ) {
        let Some(today) = local_day(now) else { return };
        let resolver = DeadlineResolver::from_inbox(inbox);
        let by_id: HashMap<_, _> = inbox.items.iter().map(|i| (i.id, i)).collect();
        let entries = ids.iter().filter_map(|id| {
            let &item = by_id.get(id)?;
            let date = if !item.closed() && item.kind == "OTHER" && item.due.is_none() {
                let basis = resolver.explain(item);
                if basis.application_conflict() {
                    return None;
                }
                basis.date
            } else {
                resolver.effective(item)
            };
            let day = dates::all_day(item).or_else(|| date.map(|d| d.day));
            let title = resolver.rules.display_on(item, day).title;
            let entry = Entry::resolved(item, date, title, now, today)?;
            if item.kind == "HOMEWORK" && !item.sample && !entry.completed && !entry.historical {
                Some(entry.with_action(&action(item)))
            } else {
                Some(entry)
            }
        });
        self.set_items(today, entries);
    }
}

impl Entry {
    /// Build a row from already resolved item rules and dates. The caller
    /// should omit unresolved application conflicts from the pending list.
    pub fn from_item(item: &Item, date: Option<Date>, title: String, now: i64) -> Option<Self> {
        Self::resolved(item, date, title, now, local_day(now)?)
    }

    fn resolved(
        item: &Item,
        date: Option<Date>,
        title: String,
        now: i64,
        today: NaiveDate,
    ) -> Option<Self> {
        if item.id <= 0 {
            return None;
        }
        // A cancelled or withdrawn calendar entry is archived in the agenda
        // even if the user never marked it done. Its trace opens that same
        // archived list and keeps the source's actual state as its caption.
        if item.closed() || dates::source_closed(item) {
            let caption = match source_status(item) {
                "CANCELLED" => "已取消",
                "SOURCE_MISSING" => "日历未显示",
                _ if item.submitted => "已提交",
                _ => "已处理",
            };
            return Some(Self {
                id: item.id,
                day: processed_day(item, date, today),
                title,
                caption: caption.into(),
                status: DeadlineStatus::Past,
                historical: true,
                completed: true,
            });
        }

        let all_day = dates::all_day(item);
        let date = all_day.map(Date::date_only).or(date);
        // Undated homework and withdrawn deadlines belong in the waiting
        // section, never on the day the program happened to receive them.
        if date.is_none() && (item.kind == "HOMEWORK" || dates::awaiting_deadline(item)) {
            return None;
        }
        let day = date.map(|d| d.day).or_else(|| local_day(item.updated))?;
        let review = item.attention && dates::corrected(item).is_none();
        let status = if review {
            DeadlineStatus::Undated
        } else {
            dates::deadline_status(item, date, now)
        };
        let prefix = if review {
            "待确认 · "
        } else if item.amended || source_status(item) == "RESCHEDULED" {
            "已改期 · "
        } else {
            ""
        };
        let time = if all_day.is_some() {
            "全天".to_string()
        } else if let Some(date) = date {
            if let Some(clock) = date.time.and_then(clock) {
                let approx = if date.approximate { "约 " } else { "" };
                let suffix = if matches!(item.kind.as_str(), "OTHER" | "SCHEDULE") {
                    ""
                } else {
                    " 截止"
                };
                format!("{approx}{clock}{suffix}")
            } else {
                dates::TIME_PENDING.into()
            }
        } else {
            format!("{} 收录", clock(item.updated)?)
        };
        Some(Self {
            id: item.id,
            day,
            title: preview_title(item, title),
            caption: format!("{prefix}{time}"),
            status,
            historical: false,
            completed: false,
        })
    }
}

fn source_status(item: &Item) -> &str {
    item.general.rsplit('\t').next().unwrap_or_default()
}

fn local_day(ms: i64) -> Option<NaiveDate> {
    dates::from_time(ms, false).map(|stamp| stamp.day)
}

fn clock(ms: i64) -> Option<String> {
    // Validate the supported range before asking Windows for a local offset.
    local_day(ms)?;
    Some(
        DateTime::from_timestamp_millis(ms)?
            .with_timezone(&Local)
            .format("%H:%M")
            .to_string(),
    )
}

fn processed_day(item: &Item, resolved: Option<Date>, today: NaiveDate) -> NaiveDate {
    // Legacy records may lack a completion instant. Never let a future due
    // date move a completed assignment into the actionable part of the line.
    let due = if dates::corrected(item).is_some() {
        resolved.map(Date::order)
    } else {
        item.due
    };
    let fallback = due.map_or(item.updated, |t| t.min(item.updated));
    item.completed_at
        .and_then(local_day)
        .or_else(|| local_day(fallback))
        .unwrap_or(today)
        .min(today)
}

fn preview_title(item: &Item, title: String) -> String {
    // Only shorten an untouched official event headline. A title supplied
    // by an item rule is already the user's preferred wording.
    if item.kind != "EVENT"
        || title != item.title
        || !item
            .general
            .split('\t')
            .nth(3)
            .is_some_and(|s| s == "article" || s.starts_with("article-day:"))
    {
        return title;
    }
    if let Some(notice) = title
        .strip_suffix("的通知")
        .or_else(|| title.strip_suffix("的公告"))
    {
        for (index, _) in notice.match_indices("关于") {
            if notice[..index].chars().count() > 40 {
                break;
            }
            let rest = &notice[index + "关于".len()..];
            if let Some(subject) = ["举办", "举行", "承办", "召开", "开展"]
                .iter()
                .find_map(|p| rest.strip_prefix(p))
            {
                let subject = subject.trim();
                if (2..=80).contains(&subject.chars().count()) {
                    return subject.to_string();
                }
            }
        }
    }
    title
}
