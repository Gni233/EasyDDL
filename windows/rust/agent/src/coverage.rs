//! Only the saved coverage summaries are visible to the model. History search
//! is represented by a typed, revalidated proposal for the UI service.

use crate::records::{local, string, text, when};
use easyddl_channels::{history, homework_start};
use easyddl_courses::{coverage, Provider};
use easyddl_domain::Inbox;
use easyddl_rules::{compact, CourseRoster as Roster, Rule};
use regex::Regex;
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::path::Path;
use std::sync::LazyLock;

static DAY: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?:\d{4}[年./-])?\d{1,2}[月./-]\d{1,2}(?:[日号]|[^\d]|$)").expect("notice day")
});
static DECLINED: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
    concat!(
        r"(?:不要|不用|不必|无需|别|先不|暂不|暂停|不许|禁止|取消|停止|不想)[^。！？!?]{0,12}(?:补查|补收|重查|重新检查|检查聊天历史|查找|查历史|汇入)",
        r"|(?:只|仅)(?:看|查|查看|核对)[^。！？!?]{0,24}(?:覆盖|状态|结果|进度)",
        r"|(?:补查|补收|重查|重新检查)(?:是否|的?状态|的?进度|的?结果|过|到哪|完了|失败|成功|[^。！？!?]{0,18}(?:了吗|过吗|了没|怎么样|是否完成))"
    )
).expect("negated check")
});
static MISSED: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"没汇入|漏收|漏了|找不到|没找到|帮我找|查找|汇入|补查|补收").expect("missed notice")
});
static CHECK: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"补查|补收|重新检查|重查|检查聊天历史").expect("explicit check"));
static NAMED: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r#"(qq|微信)群(?:聊)?[「『“"]([^」』”"]{1,60})[」』”"]"#).expect("named chat")
});

fn source(value: &str) -> Result<&'static str, String> {
    match compact(value).as_str() {
        "qq" => Ok("QQ"),
        "wechat" | "微信" => Ok("WECHAT"),
        _ => Err("请指定 QQ 或微信。".into()),
    }
}

pub(crate) fn label(channel: &str) -> &'static str {
    if channel == "QQ" {
        "QQ"
    } else {
        "微信"
    }
}

pub fn missing_dated_chat_notice(instruction: &str) -> Option<&'static str> {
    let t = compact(instruction);
    if DECLINED.is_match(&t) || !DAY.is_match(&t) || !MISSED.is_match(&t) {
        return None;
    }
    match (t.contains("qq"), t.contains("微信")) {
        (true, false) => Some("QQ"),
        (false, true) => Some("WECHAT"),
        _ => None,
    }
}

pub fn requests_chat_check(channel: &str, instruction: &str) -> bool {
    let Ok(channel) = source(channel) else {
        return false;
    };
    let t = compact(instruction);
    let mentioned = t.contains(if channel == "QQ" { "qq" } else { "微信" });
    mentioned
        && !DECLINED.is_match(&t)
        && (CHECK.is_match(&t) || missing_dated_chat_notice(&t) == Some(channel))
}

/// A course roster may remain textually identical after receiving a new
/// timestamp. Compare its scope and exact targets, not its last refresh time.
#[derive(Clone, PartialEq, Eq)]
pub(crate) struct Chat {
    pub source: String,
    pub index: usize,
    pub full: bool,
    pub prompt: String,
    token: String,
    route: Rule,
    roster: Option<Roster>,
}

impl Chat {
    pub fn proposal(
        directory: &Path,
        inbox: &Inbox,
        args: &Value,
        instruction: &str,
        now: i64,
    ) -> Result<Self, String> {
        let channel = source(string(args, "source", "")?)?;
        if !requests_chat_check(channel, instruction) {
            return Err("请根据用户指定的来源和漏收线索提出补查。".into());
        }
        let mut group = compact(string(args, "group", "")?);
        let t = compact(instruction);
        let named: BTreeSet<_> = NAMED
            .captures_iter(&t)
            .filter(|c| source(&c[1]).ok() == Some(channel))
            .map(|c| c[2].to_owned())
            .collect();
        if let Some(name) = named.first() {
            if named.len() != 1 || (!group.is_empty() && &group != name) {
                return Err("请按用户指定的单个群名提出补查。".into());
            }
            // The model must never widen a named group by omitting it.
            group.clone_from(name);
        }
        if !group.is_empty() && !t.contains(&group) {
            return Err("请由用户指定群名。".into());
        }
        let mut choices = history(directory, inbox, channel)
            .into_iter()
            .filter(|row| {
                group.is_empty() || (row.groups.len() == 1 && compact(&row.groups[0]) == group)
            });
        let invalid = "请从来源页选择一个已配置的补查范围。";
        let selected = choices.next().ok_or(invalid)?;
        if choices.next().is_some() {
            return Err(invalid.into());
        }
        let rules = Rule::try_from_inbox(inbox)?;
        let route = rules
            .chat_routes(channel)
            .into_iter()
            .nth(selected.index)
            .ok_or(invalid)?;
        let full = missing_dated_chat_notice(instruction) == Some(channel);
        let prompt = if full {
            selected.full_prompt
        } else {
            selected.prompt
        };
        if prompt.trim().is_empty() {
            return Err(invalid.into());
        }
        let mut roster = if route.current_qq_courses || !route.groups(channel).is_empty() {
            Roster::read(directory, now)
        } else {
            None
        };
        if let Some(roster) = roster.as_mut() {
            roster.verified_at = 0;
        }
        Ok(Self {
            source: channel.into(),
            index: selected.index,
            full,
            prompt,
            token: selected.token,
            route,
            roster,
        })
    }

    pub fn validate(
        &self,
        directory: &Path,
        inbox: &Inbox,
        instruction: &str,
        now: i64,
    ) -> Result<(), String> {
        let group = match self.route.groups(&self.source) {
            [name] if compact(instruction).contains(&compact(name)) => name.as_str(),
            _ => "",
        };
        let args = json!({"source":self.source,"group":group});
        let updated = Self::proposal(directory, inbox, &args, instruction, now);
        if updated.as_ref().ok() != Some(self) {
            return Err("聊天范围或检查进度已变化，请重新核对后确认。".into());
        }
        Ok(())
    }
}

pub(crate) fn read(
    directory: &Path,
    inbox: &Inbox,
    args: &Value,
    now: i64,
    history_only: bool,
) -> Result<Value, String> {
    let requested = compact(string(args, "source", "all")?);
    let group = compact(string(args, "group", "")?);
    let all = requested == "all";
    let campus = matches!(requested.as_str(), "国科大在线" | "ucas");
    let channels = if all {
        vec!["WECHAT", "QQ"]
    } else if campus {
        Vec::new()
    } else {
        vec![source(&requested)?]
    };
    let mut rows = Vec::new();
    if (all && group.is_empty()) || campus {
        let saved = coverage(directory, inbox, Provider::Ucas, now);
        rows.push(json!({
            "source":"国科大在线", "configured":saved.configured,
            "coverage":text(&saved.coverage,280),"needsLogin":saved.needs_login,
            "partial":saved.partial, "checkedAt":(saved.last_checked>0).then(|| when(saved.last_checked)).flatten()
        }));
    }
    let start = homework_start(local(now)?.date_naive(), None);
    let roster = Roster::read(directory, now);
    for channel in channels {
        let routes = history(directory, inbox, channel);
        let mut scopes = Vec::new();
        let mut groups = BTreeSet::new();
        for route in &routes {
            if !group.is_empty() && !route.groups.iter().any(|name| compact(name) == group) {
                continue;
            }
            groups.extend(
                route
                    .groups
                    .iter()
                    .chain(route.confirmed.values())
                    .map(String::as_str),
            );
            scopes.push(json!({
                "state":text(&route.state,60),
                "checkedAt":(route.checked_at>0).then(||when(route.checked_at)).flatten(),
                "coveredThrough":(!route.covered_through.is_empty()).then_some(&route.covered_through),
                "partial":route.partial || route.checked_at<=0,
                "checkedGroups":route.checked_groups.max(0),
                "pendingGroups":route.ambiguous.len()+route.missing.len()
            }));
        }
        let mut candidates = Vec::new();
        if let Some(roster) = &roster {
            for evidence in inbox.items.iter().flat_map(|i| &i.evidence) {
                if evidence.channel == channel
                    && !evidence.approximate
                    && !evidence.origin.trim().is_empty()
                    && local(evidence.time).is_ok_and(|d| d.date_naive() >= start)
                {
                    groups.insert(&evidence.origin);
                }
            }
            for name in groups {
                if !group.is_empty() && compact(name) != group {
                    continue;
                }
                if let Some(matched) = roster.course_for_group(name) {
                    candidates.push(json!({"group":text(name,120),"course":text(matched,60)}));
                    if candidates.len() >= 15 {
                        break;
                    }
                }
            }
        }
        rows.push(json!({
            "source":channel,"configured":!routes.is_empty(),
            "scopes":scopes, "observedCourseGroupCandidates":candidates,
            "homeworkHistoryStart":start.to_string(),
            "notificationsSupported":!history_only,
            "notificationsEnabled":!history_only && easyddl_channels::enabled(directory)
        }));
    }
    Ok(json!({"sources":rows}))
}
