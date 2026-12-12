use super::common::{rows, text, Checks};
use easyddl_actions as actions;
use easyddl_domain::Inbox;
use easyddl_reminders::AgendaReminder;
use easyddl_rules::{self as rules, ItemRules, Rule};
use serde_json::{json, Value};

#[test]
fn commands_change_local_status_or_reminders_only_when_explicit() {
    let mut checks = Checks::default();
    for row in rows(include_str!("commands.json")) {
        let phrase = text(&row[0]);
        let single = row[1].as_bool().expect("scope");
        let status = if single {
            actions::parse_item_status(phrase, "HOMEWORK")
        } else {
            actions::parse_status(phrase)
        };
        let reminder = if single {
            AgendaReminder::local_item(phrase, Some("HOMEWORK"))
        } else {
            AgendaReminder::local(phrase)
        };
        // Invalid and unrecognized instructions both prohibit a mutation.
        let mark = status
            .ok()
            .flatten()
            .map(|s| json!([s.done, s.kind.unwrap_or_default()]));
        let edit = reminder
            .ok()
            .flatten()
            .map(|r| json!([r.minutes, r.kind.unwrap_or_default()]));
        checks.check(phrase, &row[2], json!(mark));
        checks.check(phrase, &row[3], json!(edit));
    }
    checks.finish();
}

const KINDS: [&str; 5] = ["HOMEWORK", "EVENT", "REFERENCE", "OTHER", "SCHEDULE"];

/// Compare the decisions a saved plan produces. Grammar and preview copy can
/// evolve without changing the authorized set of sources, items and alerts.
fn projection(inbox: &Inbox) -> Value {
    let rule = Rule::try_from_inbox(inbox).unwrap();
    let mut groups = Vec::new();
    for source in ["QQ", "WECHAT"] {
        for group in ["算法交流", "活动讨论", "高数班群", "其它群"] {
            let routes = rule.chat_routes_for_group(source, group);
            let mut verdict = String::new();
            for kind in KINDS {
                for body in ["期末作业与报名", "学习资料 广告", "课程会议", "普通通知"]
                {
                    let included = routes
                        .iter()
                        .any(|r| r.accepts(source, kind, group, body, ""));
                    verdict.push(if included { 'Y' } else { '-' });
                }
            }
            groups.push(verdict);
        }
    }
    let imports = KINDS
        .map(|kind| {
            if rule.accepts("IMPORT", kind, "手动", "期末作业与报名", "") {
                'Y'
            } else {
                '-'
            }
        })
        .into_iter()
        .collect::<String>();
    json!([
        rule.reminder_hours,
        rule.notify_changes,
        rule.uses_automatic_qq_courses(),
        rule.course_homework("UCAS"),
        rule.course_homework("CHAOXING"),
        groups,
        imports,
        ItemRules::try_from_inbox(inbox).unwrap().json()
    ])
}

#[test]
fn applied_rule_sequences_preserve_scope_and_item_actions() {
    let mut checks = Checks::default();
    for row in rows(include_str!("plans.json")) {
        let mut inbox = Inbox::default();
        for command in row[0].as_array().unwrap() {
            let phrase = text(command);
            let plan =
                rules::preview(&inbox, phrase).unwrap_or_else(|error| panic!("{phrase} {error}"));
            rules::apply(&mut inbox, &plan).unwrap_or_else(|error| panic!("{phrase} {error}"));
        }
        checks.check(&row[0].to_string(), &row[1], projection(&inbox));
    }
    checks.finish();
}
