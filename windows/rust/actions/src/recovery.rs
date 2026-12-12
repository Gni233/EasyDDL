//! Local device recovery uses the configured intake scopes. A synchronized
//! rule itself grants no access to another machine's notification or login.
use crate::NamedSource;
use easyddl_course_links::{Provider, ACTIVE_PROVIDERS};
use easyddl_rules::{kind_label, Rule};
use std::collections::BTreeSet;

fn configured_base(rule: &Rule, source: &str) -> bool {
    let default = Rule::default();
    rule.sources != default.sources
        || rule.for_source(source).filter_scope() != default.filter_scope()
}

pub fn recovery_chat_routes(rule: &Rule, source: &str) -> Vec<Rule> {
    if !matches!(source, "QQ" | "WECHAT") {
        return Vec::new();
    }
    let base = rule.for_source(source);
    let configured =
        configured_base(rule, source) || !base.groups(source).is_empty() || base.current_qq_courses;
    rule.chat_routes(source)
        .into_iter()
        .filter(|route| !route.kinds.is_empty() && (configured || *route != base))
        .collect()
}

pub fn recovery_targets(
    rule: &Rule,
    course_missing: impl Fn(&str) -> bool,
    chat_missing: impl Fn(&str, &Rule) -> bool,
) -> BTreeSet<String> {
    let mut targets = BTreeSet::new();
    let mut needs_catalog = false;
    for source in ["QQ", "WECHAT"] {
        let routes = recovery_chat_routes(rule, source);
        needs_catalog |= source == "QQ" && routes.iter().any(|route| route.current_qq_courses);
        if routes.iter().any(|route| chat_missing(source, route)) {
            targets.insert(source.to_owned());
        }
    }
    if rule.course_homework("")
        && rule.course_providers.is_empty()
        && configured_base(rule, "CHAOXING")
        && !needs_catalog
        && ACTIVE_PROVIDERS
            .iter()
            .all(|provider| course_missing(provider.name()))
    {
        targets.insert("COURSES".to_owned());
    }
    for &provider in ACTIVE_PROVIDERS {
        let name = provider.name();
        let named = rule.course_homework(name) && rule.course_providers.contains(name);
        if (named || provider == Provider::Ucas && needs_catalog) && course_missing(name) {
            targets.insert(name.to_owned());
        }
    }
    targets
}

pub fn recovery_available(last_success: i64) -> bool {
    last_success > 0
}
pub fn recovery_label(sources: usize) -> String {
    format!("恢复来源 · {sources} 项")
}

pub fn restored_course_provider(rule: &Rule, receipts: &BTreeSet<String>) -> Option<&'static str> {
    if !receipts.contains("CHAOXING")
        || !rule.course_homework("")
        || rule.course_providers.len() != 1
    {
        return None;
    }
    Provider::parse(rule.course_providers.first()?)
        .filter(|p| p.active())
        .map(Provider::name)
}

pub fn named_chat_routes(rule: &Rule, named: &NamedSource) -> Vec<Rule> {
    if !named.chat() {
        return Vec::new();
    }
    if named.chat_platform() {
        return recovery_chat_routes(rule, &named.source);
    }
    rule.chat_routes_for_group(&named.source, &named.identity)
        .into_iter()
        .filter(|route| {
            named
                .kind
                .as_deref()
                .is_none_or(|kind| route.kinds.contains(kind))
        })
        .collect()
}

fn summary(route: &Rule) -> String {
    let mut text = route.filter_scope().summary();
    if route.current_qq_courses {
        text.push_str(" · 作业按本学期课程群匹配");
    }
    text
}

pub fn chat_range(route: &Rule, source: &str) -> String {
    let groups = route.groups(source);
    let name = if groups.is_empty() {
        "默认范围".into()
    } else {
        format!("群聊「{}」", groups.join("」「"))
    };
    if route.kinds.is_empty() {
        format!("{name} · 当前未选事项类型")
    } else {
        format!("{name} · {}", summary(route))
    }
}

pub fn named_chat_range(routes: &[Rule], named: &NamedSource) -> String {
    if named.chat_platform() {
        if routes.is_empty() {
            return format!("当前未汇入{}。", named.heading());
        }
        let mut seen = BTreeSet::new();
        return routes
            .iter()
            .map(|route| chat_range(route, &named.source))
            .filter(|s| seen.insert(s.clone()))
            .collect::<Vec<_>>()
            .join("\n");
    }
    if routes.is_empty() {
        return match named.kind.as_deref() {
            Some(kind) => format!("当前规则未涵盖这个群的{}。", kind_label(kind)),
            None => "当前规则未涵盖这个群。".to_owned(),
        };
    }
    routes.iter().map(summary).collect::<Vec<_>>().join("\n")
}
