use crate::{
    checked_text, compact, merge_words, normalize, ordered, set, unique_push, validate_words,
    width, ChatAddition, Rule, Scope, KINDS,
};
use easyddl_course_links::hash;
use std::collections::BTreeSet;

pub(crate) fn chat_source(source: &str) -> bool {
    matches!(source, "QQ" | "WECHAT")
}

pub(crate) fn names(values: &[String]) -> Result<Vec<String>, String> {
    if values.len() > 8 {
        return Err("每个来源最多指定八个群。".into());
    }
    let mut result = Vec::new();
    let mut seen = BTreeSet::new();
    for value in values {
        let name = value.trim();
        let key = compact(name);
        if width(&key) < 2 || !checked_text(name, 2, 60) {
            return Err("群聊名称需要 2 至 60 字。".into());
        }
        if seen.insert(key) {
            result.push(name.to_string());
        }
    }
    Ok(result)
}

impl ChatAddition {
    pub fn validate(&self) -> Result<(), String> {
        if !chat_source(&self.source) || names(&self.groups)?.is_empty() {
            return Err("请写明要追加的 QQ 或微信群名。".into());
        }
        if self.exclusive && self.groups.len() != 1 {
            return Err("专属群聊范围需要一个明确的群名。".into());
        }
        if self.requires_course_match
            && (self.source != "QQ" || !self.scope.kinds.contains("HOMEWORK"))
        {
            return Err("本学期课程核对只适用于 QQ 作业。".into());
        }
        if self.scope.calendar {
            return Err("群聊不能使用日历范围。".into());
        }
        self.scope.validate()
    }
    fn covers(&self, source: &str, group: &str) -> bool {
        self.source == source
            && self
                .groups
                .iter()
                .any(|name| compact(name) == compact(group))
    }
}

impl Rule {
    pub fn groups(&self, source: &str) -> &[String] {
        self.chat_groups
            .get(source)
            .map(Vec::as_slice)
            .unwrap_or_default()
    }

    pub fn allows_group(&self, source: &str, group: &str) -> bool {
        let names = self.groups(source);
        names.is_empty()
            || !group.trim().is_empty() && names.iter().any(|n| compact(n) == compact(group))
    }

    pub fn has_exclusive_chat_scope(&self, source: &str) -> bool {
        self.chat_additions
            .iter()
            .any(|a| a.source == source && a.exclusive)
    }

    pub fn chat_override_index(&self, source: &str, group: &str) -> Option<usize> {
        self.chat_additions
            .iter()
            .position(|a| a.exclusive && a.covers(source, group))
    }

    fn chat_route(&self, a: &ChatAddition) -> Self {
        self.route(&a.source, &a.scope, &a.groups, a.requires_course_match)
    }

    pub fn chat_routes(&self, source: &str) -> Vec<Self> {
        let mut routes = Vec::new();
        if self.sources.contains(source) {
            routes.push(self.for_source(source));
        }
        for (index, a) in self.chat_additions.iter().enumerate() {
            if a.source != source {
                continue;
            }
            if !a.exclusive
                && a.groups.iter().all(|g| {
                    self.chat_override_index(source, g)
                        .is_some_and(|i| i > index)
                })
            {
                continue;
            }
            unique_push(&mut routes, self.chat_route(a));
        }
        routes
    }

    pub fn chat_routes_for_group(&self, source: &str, group: &str) -> Vec<Self> {
        if let Some(first) = self.chat_override_index(source, group) {
            let mut routes = Vec::new();
            for a in self
                .chat_additions
                .iter()
                .skip(first)
                .filter(|a| a.covers(source, group))
            {
                unique_push(&mut routes, self.chat_route(a));
            }
            return routes;
        }
        if group.trim().is_empty() && self.has_exclusive_chat_scope(source) {
            return vec![];
        }
        self.chat_routes(source)
            .into_iter()
            .filter(|route| route.allows_group(source, group))
            .collect()
    }

    pub fn accepts_chat_route(&self, source: &str, confirmed_group: &str, route: &Self) -> bool {
        // Only the reader's original base QQ selection may refer to a longer
        // verified group title. Never bypass an exclusive override for it.
        if source == "QQ"
            && !confirmed_group.trim().is_empty()
            && *route == self.for_source(source)
            && self.chat_override_index(source, confirmed_group).is_none()
        {
            return self.chat_routes(source).contains(route);
        }
        self.chat_routes_for_group(source, confirmed_group)
            .contains(route)
    }

    pub fn uses_automatic_qq_courses(&self) -> bool {
        self.current_qq_courses
            || self
                .chat_routes("QQ")
                .iter()
                .any(|route| route.current_qq_courses)
    }

    pub fn named_homework_groups(&self, source: &str) -> BTreeSet<String> {
        if !chat_source(source) {
            return BTreeSet::new();
        }
        let mut groups = BTreeSet::new();
        for route in self.chat_routes(source) {
            if route.kinds.contains("HOMEWORK") && !route.current_qq_courses {
                groups.extend(route.groups(source).iter().cloned());
            }
        }
        groups.retain(|group| {
            self.chat_routes_for_group(source, group).iter().any(|r| {
                r.kinds.contains("HOMEWORK")
                    && !r.current_qq_courses
                    && !r.groups(source).is_empty()
            })
        });
        groups
    }

    pub fn course_group(&self, source: &str, group: &str) -> bool {
        chat_source(source)
            && !group.trim().is_empty()
            && self.chat_routes_for_group(source, group).iter().any(|r| {
                r.kinds.contains("HOMEWORK")
                    && (r.current_qq_courses || !r.groups(source).is_empty())
            })
    }

    pub fn append_chat(&mut self, mut addition: ChatAddition) -> Result<(), String> {
        addition.groups = names(&addition.groups)?;
        addition.scope.normalize();
        addition.validate()?;
        let overridden = addition
            .groups
            .iter()
            .any(|g| self.chat_override_index(&addition.source, g).is_some());
        if !overridden
            && (self.chat_additions.contains(&addition)
                || self.for_source(&addition.source) == self.chat_route(&addition))
        {
            return Ok(());
        }
        let mut proposed = self.clone();
        if overridden {
            proposed.chat_additions.retain(|a| a != &addition);
        }
        proposed.chat_additions.push(addition);
        proposed.validate()?;
        self.chat_additions = proposed.chat_additions;
        Ok(())
    }

    /// Set just the selected kinds' words. Preserve any unrestricted base
    /// route for other groups and preserve the independent course check on
    /// homework even when other categories share the same route.
    pub fn filter_group(
        &mut self,
        source: &str,
        group: &str,
        kinds: &BTreeSet<String>,
        keywords: Option<&[String]>,
        require_all_keywords: bool,
        exclusions: &[String],
    ) -> Result<(), String> {
        if !chat_source(source) || kinds.is_empty() || keywords.is_none() && exclusions.is_empty() {
            return Err("请写明群聊、类别及关键词或排除词条件。".into());
        }
        let group = group.trim();
        let groups = names(&[group.to_owned()])?;
        validate_words(keywords.unwrap_or_default())?;
        validate_words(exclusions)?;
        let routes = self.chat_routes_for_group(source, group);
        let mut missing = kinds.clone();
        let mut changed = false;
        for r in &routes {
            if r.kinds.is_disjoint(kinds) {
                continue;
            }
            missing.retain(|kind| !r.kinds.contains(kind));
            changed |= keywords.is_some_and(|words| {
                r.keywords != words || r.require_all_keywords != require_all_keywords
            }) || exclusions.iter().any(|w| {
                !r.excluded_keywords
                    .iter()
                    .any(|s| normalize(s) == normalize(w))
            });
        }
        let mut extra = Scope {
            kinds: missing,
            keywords: keywords.unwrap_or_default().to_vec(),
            excluded_keywords: exclusions.to_vec(),
            require_all_keywords,
            ..Scope::default()
        };
        extra.normalize();
        if !changed {
            if extra.kinds.is_empty() {
                return Ok(());
            }
            return self.append_chat(ChatAddition {
                source: source.into(),
                groups,
                scope: extra,
                ..ChatAddition::default()
            });
        }

        let mut replacements = Vec::new();
        for selected in [true, false] {
            for route in &routes {
                let mut scope = route.filter_scope();
                scope.kinds.retain(|k| kinds.contains(k) == selected);
                if scope.kinds.is_empty() {
                    continue;
                }
                scope
                    .excluded_keywords
                    .retain(|w| !self.excluded_keywords.contains(w));
                if selected {
                    if let Some(words) = keywords {
                        scope.keywords = words.to_vec();
                        scope.require_all_keywords = require_all_keywords;
                    }
                    scope.excluded_keywords = merge_words(&scope.excluded_keywords, exclusions);
                    scope
                        .excluded_keywords
                        .retain(|w| !self.excluded_keywords.contains(w));
                }
                if route.current_qq_courses && scope.kinds.remove("HOMEWORK") {
                    let mut courses = scope.clone();
                    courses.kinds = set(&["HOMEWORK"]);
                    courses.normalize();
                    unique_push(&mut replacements, (courses, true));
                }
                if !scope.kinds.is_empty() {
                    scope.normalize();
                    unique_push(&mut replacements, (scope, false));
                }
            }
            if selected && !extra.kinds.is_empty() {
                unique_push(&mut replacements, (extra.clone(), false));
            }
        }
        self.replace_group(source, group, replacements)
    }

    pub fn replace_group(
        &mut self,
        source: &str,
        group: &str,
        replacements: Vec<(Scope, bool)>,
    ) -> Result<(), String> {
        let groups = names(&[group.to_owned()])?;
        if replacements.is_empty() {
            return Err("群聊需要至少一条有效范围。".into());
        }
        let mut proposed = self.clone();
        for old in &mut proposed.chat_additions {
            if old.source == source {
                old.groups.retain(|g| compact(g) != compact(group));
            }
        }
        proposed.chat_additions.retain(|a| !a.groups.is_empty());
        for (index, (mut scope, requires_course_match)) in replacements.into_iter().enumerate() {
            scope.normalize();
            proposed.chat_additions.push(ChatAddition {
                source: source.into(),
                groups: groups.clone(),
                scope,
                exclusive: index == 0,
                requires_course_match,
            });
        }
        proposed.validate()?;
        self.chat_additions = proposed.chat_additions;
        Ok(())
    }

    /// Identifiers for confirmed history include the scope (unlike agenda
    /// receipt keys, which deliberately track just the source).
    pub fn configured_groups(&self) -> Vec<RememberedGroup> {
        let mut out = Vec::new();
        for source in ["QQ", "WECHAT"] {
            let route = self.for_source(source);
            if route.kinds.is_empty() {
                continue;
            }
            let mut scope = route.filter_scope();
            scope.excluded_keywords = self
                .scopes
                .get(source)
                .map(|s| s.excluded_keywords.clone())
                .unwrap_or_default();
            for group in self.groups(source) {
                if self.chat_override_index(source, group).is_none() {
                    out.push(RememberedGroup {
                        source: source.to_owned(),
                        group: group.clone(),
                        scope: scope.clone(),
                        addition: None,
                    });
                }
            }
        }
        for (i, a) in self.chat_additions.iter().enumerate() {
            for group in &a.groups {
                if self
                    .chat_override_index(&a.source, group)
                    .is_none_or(|first| first <= i)
                {
                    out.push(RememberedGroup {
                        source: a.source.clone(),
                        group: group.clone(),
                        scope: a.scope.clone(),
                        addition: Some(a.clone()),
                    });
                }
            }
        }
        out
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RememberedGroup {
    pub source: String,
    pub group: String,
    pub scope: Scope,
    pub addition: Option<ChatAddition>,
}

impl RememberedGroup {
    pub fn identity(&self) -> String {
        let scope = &self.scope;
        let kinds = ordered(&scope.kinds, KINDS).join(", ");
        hash(&format!(
            "chat-scope\n{}\n{}\n{}\n[{kinds}]\n{}\t{}\t{}{}{}",
            self.source,
            compact(&self.group),
            self.addition.is_some(),
            scope.keywords.join("\n"),
            scope.excluded_keywords.join("\n"),
            scope.topic_keywords.join("\n"),
            if scope.require_all_keywords {
                "\nall-keywords"
            } else {
                ""
            },
            if self
                .addition
                .as_ref()
                .is_some_and(|a| a.requires_course_match)
            {
                "\ncurrent-course"
            } else {
                ""
            }
        ))
    }
}
