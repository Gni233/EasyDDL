//! Diff and edit at the level of individual actions. Moving a new reminder
//! must not silently move an unrelated priority action in the same row.
use crate::{
    application_key, describe_reminders, kind_label, normalize, priority_label, source_label,
    title_description, unique_push, Application, Facts, ItemRule, ItemRules, OriginalText,
    ITEM_LIMIT,
};
use easyddl_domain::Item;
use std::collections::BTreeMap;

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum ActionType {
    Title,
    Priority,
    Deadline,
    Reminder,
}
const ACTIONS: [ActionType; 4] = [
    ActionType::Title,
    ActionType::Priority,
    ActionType::Deadline,
    ActionType::Reminder,
];

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ActionRemoval {
    pub position: usize,
    pub expected: ItemRule,
    pub action: ActionType,
    pub label: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PreviewItem {
    pub before: Facts,
    pub after: Facts,
    pub reminder_override: Option<i32>,
}

impl ItemRule {
    pub(crate) fn same_scope(&self, other: &Self) -> bool {
        self.kind == other.kind
            && self.source == other.source
            && self.timing == other.timing
            && normalize(&self.contains) == normalize(&other.contains)
            && self.application.as_ref().map(|a| &a.key)
                == other.application.as_ref().map(|a| &a.key)
            && self.original_text.as_ref().map(OriginalText::comparable)
                == other.original_text.as_ref().map(OriginalText::comparable)
    }

    fn scope_label(&self, exact: bool, qualifier: &str) -> String {
        let mut parts = Vec::new();
        if let Some(app) = &self.application {
            parts.push(format!("{}{qualifier}", app.label));
        }
        if !self.kind.is_empty()
            && (exact
                || self.application.is_none()
                || self.kind != "OTHER"
                || self.contains.is_empty())
        {
            parts.push(kind_label(&self.kind).to_owned());
        }
        if !self.source.is_empty() && self.application.is_none() {
            parts.push(source_label(&self.source).to_owned());
        }
        if let Some(words) = &self.original_text {
            let mut required = Vec::new();
            if !self.contains.is_empty() {
                required.push(self.contains.clone());
            }
            for word in &words.all {
                unique_push(&mut required, word.clone());
            }
            let mut phrases = Vec::new();
            if !required.is_empty() {
                phrases.push(format!(
                    "{}包含「{}」",
                    if required.len() > 1 { "同时" } else { "" },
                    required.join("」「")
                ));
            }
            if !words.none.is_empty() {
                phrases.push(format!("不含「{}」", words.none.join("」「")));
            }
            parts.push(format!("同一条原文{}", phrases.join("，")));
        } else if !self.contains.is_empty() {
            parts.push(format!("包含「{}」", self.contains));
        }
        if !self.timing.is_empty() {
            parts.push(if self.timing == "DATED" {
                "有日期".into()
            } else {
                "日期待确认".into()
            });
        }
        if parts.is_empty() {
            "所有事项".into()
        } else {
            parts.join(" · ")
        }
    }

    pub fn actions(&self) -> Vec<ActionType> {
        ACTIONS.into_iter().filter(|a| self.has(*a)).collect()
    }
    pub(crate) fn has(&self, action: ActionType) -> bool {
        match action {
            ActionType::Title => !self.title.is_empty(),
            ActionType::Priority => !self.priority.is_empty(),
            ActionType::Deadline => !self.deadline_marker.is_empty(),
            ActionType::Reminder => self.reminder_minutes.is_some(),
        }
    }
    pub(crate) fn clear(&mut self, action: ActionType) {
        match action {
            ActionType::Title => self.title.clear(),
            ActionType::Priority => self.priority.clear(),
            ActionType::Deadline => self.deadline_marker.clear(),
            ActionType::Reminder => {
                self.reminder_minutes = None;
                self.reminder_offsets.clear();
            }
        }
    }
    fn only(&self, actions: &[ActionType]) -> Self {
        let mut out = self.clone();
        for a in ACTIONS {
            if !actions.contains(&a) {
                out.clear(a);
            }
        }
        out
    }
    pub(crate) fn add_actions(&mut self, other: &Self) {
        if !other.title.is_empty() {
            self.title.clone_from(&other.title);
        }
        if !other.priority.is_empty() {
            self.priority.clone_from(&other.priority);
        }
        if !other.deadline_marker.is_empty() {
            self.deadline_marker.clone_from(&other.deadline_marker);
        }
        if other.reminder_minutes.is_some() {
            self.reminder_minutes = other.reminder_minutes;
            self.reminder_offsets.clone_from(&other.reminder_offsets);
        }
    }

    pub fn description(&self, a: ActionType) -> String {
        match a {
            ActionType::Title => format!("标题用 {}", title_description(&self.title)),
            ActionType::Priority => format!("排序{}", priority_label(&self.priority)),
            ActionType::Deadline => format!("从「{}」后识别截止日期", self.deadline_marker),
            ActionType::Reminder => describe_reminders(&self.reminders()),
        }
    }

    pub fn summary(&self) -> String {
        format!(
            "{} → {}",
            self.scope_label(false, ""),
            self.actions()
                .into_iter()
                .map(|a| self.description(a))
                .collect::<Vec<_>>()
                .join("、")
        )
    }
}

struct Entry<'a> {
    rule: &'a ItemRule,
    action: ActionType,
    label: String,
    description: String,
}
impl Entry<'_> {
    fn same_scope(&self, other: &Self) -> bool {
        self.action == other.action && self.rule.same_scope(other.rule)
    }
    fn identical(&self, other: &Self) -> bool {
        self.same_scope(other) && self.label == other.label && self.description == other.description
    }
    fn affects_order(&self, other: &Self) -> bool {
        self.action == other.action
            && self.description != other.description
            && (self.rule.kind.is_empty()
                || other.rule.kind.is_empty()
                || self.rule.kind == other.rule.kind)
            && (self.rule.timing.is_empty()
                || other.rule.timing.is_empty()
                || self.rule.timing == other.rule.timing)
    }
    fn caption(&self) -> String {
        format!("{} → {}", self.label, self.description)
    }
}

impl ItemRules {
    pub fn summary(&self) -> String {
        if self.rules.is_empty() {
            return "使用原始标题和默认排序".into();
        }
        self.rules
            .iter()
            .map(ItemRule::summary)
            .collect::<Vec<_>>()
            .join("\n")
    }

    fn entries(&self, dedup: bool) -> Vec<Entry<'_>> {
        let mut result = Vec::new();
        for rule in &self.rules {
            for action in rule.actions() {
                let entry = Entry {
                    rule,
                    action,
                    label: rule.scope_label(false, ""),
                    description: rule.description(action),
                };
                if dedup {
                    result.retain(|old: &Entry| !old.identical(&entry));
                }
                result.push(entry);
            }
        }
        result
    }

    pub fn removable_actions(&self, known: &BTreeMap<String, String>) -> Vec<ActionRemoval> {
        let mut choices = Vec::new();
        let mut counts = BTreeMap::new();
        for (position, rule) in self.rules.iter().enumerate() {
            let qualifier = rule
                .application
                .as_ref()
                .and_then(|app| {
                    let name = normalize(&app.label);
                    let ambiguous = known.values().filter(|s| normalize(s) == name).count() > 1
                        || self
                            .rules
                            .iter()
                            .filter_map(|r| r.application.as_ref())
                            .any(|a| a.key != app.key && normalize(&a.label) == name);
                    if !ambiguous {
                        return None;
                    }
                    let id = known
                        .keys()
                        .find(|s| application_key(s) == app.key)
                        .cloned()
                        .unwrap_or_else(|| app.key.chars().take(8).collect());
                    Some(format!("（{id}）"))
                })
                .unwrap_or_default();
            for action in rule.actions() {
                let label = format!(
                    "{} → {}",
                    rule.scope_label(true, &qualifier),
                    rule.description(action)
                );
                *counts.entry(label.clone()).or_insert(0usize) += 1;
                choices.push(ActionRemoval {
                    position,
                    expected: rule.clone(),
                    action,
                    label,
                });
            }
        }
        for choice in &mut choices {
            if counts.get(&choice.label).is_some_and(|n| *n > 1) {
                choice
                    .label
                    .push_str(&format!("（规则 {}）", choice.position + 1));
            }
        }
        choices
    }

    pub fn remove(&self, choice: &ActionRemoval) -> Self {
        let mut result = self.clone();
        if result.rules.get(choice.position) != Some(&choice.expected) {
            return result;
        }
        let row = &mut result.rules[choice.position];
        row.clear(choice.action);
        if row.actions().is_empty() {
            result.rules.remove(choice.position);
        }
        result
    }

    pub fn describe_changes(&self, previous: &Self) -> Vec<String> {
        let before = previous.entries(true);
        let after = self.entries(true);
        let mut used = vec![false; before.len()];
        let mut prior = vec![None; after.len()];
        for (index, entry) in after.iter().enumerate() {
            if let Some(at) = before.iter().position(|e| e.identical(entry)) {
                prior[index] = Some(at);
                used[at] = true;
            }
        }
        let added = prior.clone();
        let mut lines = Vec::new();
        for (i, entry) in after
            .iter()
            .enumerate()
            .filter(|(i, _)| added[*i].is_none())
        {
            let candidates: Vec<_> = before
                .iter()
                .enumerate()
                .filter(|(j, e)| !used[*j] && e.same_scope(entry))
                .collect();
            if candidates.len() == 1
                && after
                    .iter()
                    .enumerate()
                    .filter(|(j, e)| added[*j].is_none() && e.same_scope(entry))
                    .count()
                    == 1
            {
                let (at, old) = candidates[0];
                used[at] = true;
                prior[i] = Some(at);
                if old.label == entry.label {
                    lines.push(format!(
                        "修改  {} · {} → {}",
                        entry.label, old.description, entry.description
                    ));
                } else {
                    lines.push(format!("修改  {} → {}", old.caption(), entry.caption()));
                }
            } else {
                lines.push(format!("新增  {}", entry.caption()));
            }
        }
        for (at, entry) in before.iter().enumerate() {
            if !used[at] {
                lines.push(format!("移除  {}", entry.caption()));
            }
        }
        if lines.is_empty() {
            let mut originals = previous.entries(false);
            let only_removed = self.entries(false).into_iter().all(|entry| {
                if let Some(i) = originals.iter().position(|old| old.identical(&entry)) {
                    originals.remove(i);
                    true
                } else {
                    false
                }
            });
            if only_removed && originals.len() == 1 {
                lines.push(format!("移除  {}", originals[0].caption()));
            }
        }
        let mut sections = Vec::new();
        if !lines.is_empty() {
            sections.push(lines.join("\n"));
        }
        let mut moved = vec![false; after.len()];
        for i in 0..after.len() {
            for j in i + 1..after.len() {
                if prior[j].is_some() && prior[i] > prior[j] && after[i].affects_order(&after[j]) {
                    moved[i] = true;
                    moved[j] = true;
                }
            }
        }
        let order: Vec<_> = after
            .iter()
            .enumerate()
            .filter(|(i, _)| moved[*i])
            .map(|(_, e)| e.caption())
            .collect();
        if !order.is_empty() {
            sections.push(format!("执行顺序（从上到下）\n{}", order.join("\n")));
        }
        sections
    }

    pub fn preview_samples(
        &self,
        previous: &Self,
        samples: impl IntoIterator<Item = PreviewItem>,
    ) -> String {
        let mut sections = self.describe_changes(previous);
        let examples: Vec<_> = samples
            .into_iter()
            .filter_map(|sample| {
                let before = previous.apply(&sample.before);
                let after = self.apply(&sample.after);
                let mut lines = Vec::new();
                if before.priority != after.priority {
                    lines.push(format!(
                        "{} → {}",
                        priority_label(&before.priority),
                        priority_label(&after.priority)
                    ));
                }
                if sample.reminder_override.is_none() && before.reminders != after.reminders {
                    lines.push(format!(
                        "{} → {}",
                        describe_reminders(&before.reminders),
                        describe_reminders(&after.reminders)
                    ));
                }
                if sample.before.date != sample.after.date {
                    let label = |d: Option<chrono::NaiveDate>| {
                        d.map(|v| v.to_string())
                            .unwrap_or_else(|| "日期待确认".to_owned())
                    };
                    lines.push(format!(
                        "{} → {}",
                        label(sample.before.date),
                        label(sample.after.date)
                    ));
                }
                if before.title != after.title {
                    lines.insert(0, format!("{} → {}", before.title, after.title));
                } else if !lines.is_empty() {
                    lines.insert(0, after.title);
                }
                (!lines.is_empty()).then(|| lines.join(" · "))
            })
            .take(4)
            .collect();
        sections.push(if examples.is_empty() {
            "后续事项按确认后的规则处理。".into()
        } else {
            format!("待办示例\n{}", examples.join("\n"))
        });
        sections.join("\n\n")
    }

    pub fn preview(&self, previous: &Self, items: &[Item]) -> String {
        self.preview_samples(
            previous,
            items
                .iter()
                .filter(|i| !i.closed() && !i.sample)
                .map(|item| {
                    let facts = Facts::from_item(item);
                    PreviewItem {
                        before: facts.clone(),
                        after: facts,
                        reminder_override: item.reminder_override,
                    }
                }),
        )
    }

    /// Preserve relative precedence when editing a projected application.
    /// Align unchanged effects first, then isolated edits within the same
    /// condition. Deadline markers stay anchored to their original rows.
    pub fn with_application(&self, app: Application, projected: &Self) -> Result<Self, String> {
        if projected.rules.len() > ITEM_LIMIT || self.rules.len() > ITEM_LIMIT {
            return Err("最多可保存 12 条事项规则。".into());
        }
        let mut requested = projected.clone();
        for rule in &mut requested.rules {
            if !rule.source.is_empty()
                || !rule.deadline_marker.is_empty()
                || rule.application.is_some()
            {
                return Err("这条规则只能调整所选应用的标题、排序或提醒。".into());
            }
            rule.application = Some(app.clone());
            rule.source = "APP".into();
            *rule = rule.clone().checked()?;
        }
        let mut anchors = vec![[None; 4]; requested.rules.len()];
        for action in ACTIONS {
            let indices = |rules: &[ItemRule]| {
                rules
                    .iter()
                    .enumerate()
                    .filter(|(_, r)| {
                        r.application.as_ref().is_some_and(|a| a.key == app.key) && r.has(action)
                    })
                    .map(|(i, _)| i)
                    .collect::<Vec<_>>()
            };
            let old = indices(&self.rules);
            let next = indices(&requested.rules);
            let mut weights = vec![vec![0; next.len()]; old.len()];
            let mut scores = vec![vec![0; next.len() + 1]; old.len() + 1];
            for i in (0..old.len()).rev() {
                for j in (0..next.len()).rev() {
                    let a = &self.rules[old[i]];
                    let b = &requested.rules[next[j]];
                    if a.same_scope(b) {
                        if a.description(action) == b.description(action) {
                            weights[i][j] = next.len() + 1;
                        } else if old.iter().filter(|k| self.rules[**k].same_scope(a)).count() == 1
                            && next
                                .iter()
                                .filter(|k| requested.rules[**k].same_scope(b))
                                .count()
                                == 1
                        {
                            weights[i][j] = 1;
                        }
                    }
                    scores[i][j] = scores[i + 1][j]
                        .max(scores[i][j + 1])
                        .max(weights[i][j] + scores[i + 1][j + 1]);
                }
            }
            let (mut i, mut j) = (0, 0);
            while i < old.len() && j < next.len() {
                if weights[i][j] > 0 && scores[i][j] == weights[i][j] + scores[i + 1][j + 1] {
                    anchors[next[j]][action as usize] = Some(old[i]);
                    i += 1;
                    j += 1;
                } else if scores[i + 1][j] >= scores[i][j + 1] {
                    i += 1;
                } else {
                    j += 1;
                }
            }
        }
        let mut retained: Vec<Option<ItemRule>> = vec![None; self.rules.len()];
        let mut inserts = vec![vec![]; self.rules.len() + 1];
        for (i, rule) in requested.rules.iter().enumerate() {
            let mut added = BTreeMap::<usize, Vec<ActionType>>::new();
            for action in rule.actions() {
                let index = action as usize;
                if let Some(at) = anchors[i][index] {
                    let part = rule.only(&[action]);
                    if let Some(existing) = &mut retained[at] {
                        existing.add_actions(&part);
                    } else {
                        retained[at] = Some(part);
                    }
                } else {
                    let at = anchors[i + 1..]
                        .iter()
                        .find_map(|row| row[index])
                        .unwrap_or(self.rules.len());
                    added.entry(at).or_default().push(action);
                }
            }
            for (at, actions) in added {
                inserts[at].push(rule.only(&actions));
            }
        }
        let mut rules = Vec::new();
        for (index, rule) in self.rules.iter().enumerate() {
            rules.append(&mut inserts[index]);
            if rule.application.as_ref().is_none_or(|a| a.key != app.key) {
                rules.push(rule.clone());
                continue;
            }
            let mut kept = retained[index].take();
            if !rule.deadline_marker.is_empty() {
                let deadline = rule.only(&[ActionType::Deadline]);
                if let Some(existing) = &mut kept {
                    existing.add_actions(&deadline);
                } else {
                    kept = Some(deadline);
                }
            }
            if let Some(row) = kept {
                rules.push(row);
            }
        }
        rules.append(&mut inserts[self.rules.len()]);
        if rules.len() > ITEM_LIMIT {
            return Err("最多可保存 12 条事项规则。".into());
        }
        Ok(Self { rules })
    }

    pub fn for_application(&self, identity: &str) -> Self {
        let key = application_key(identity);
        let rules = self
            .rules
            .iter()
            .filter(|r| r.application.as_ref().is_some_and(|a| a.key == key))
            .filter_map(|r| {
                let mut row = r.clone();
                row.clear(ActionType::Deadline);
                row.application = None;
                row.source.clear();
                (!row.actions().is_empty()).then_some(row)
            })
            .collect();
        Self { rules }
    }
}
