//! Insertion order matches the rendered cards. Checkpoint keys use a stable
//! sorted order so a changing layout does not invalidate completed courses.
use crate::{
    urls::is_official,
    wire::{encode, hash, scope, Goal, Request, COURSE_LIMIT},
};
use serde::Deserialize;
use serde_json::json;
use std::collections::BTreeSet;

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
pub(crate) struct CourseView {
    pub state: String,
    pub term: String,
    pub empty: bool,
    pub partial: bool,
    pub next: String,
    pub courses: Vec<Course>,
    pub current_term: bool,
    pub all_terms: bool,
}

impl CourseView {
    pub(crate) fn decode(raw: &str, action: &str) -> Option<Self> {
        let page = serde_json::from_str::<Self>(raw).ok()?;
        let accepted = match page.state.as_str() {
            "work" => action == "work",
            "portal" | "term-wait" => action == "list",
            "list" => {
                action != "work"
                    && (page.empty || !page.courses.is_empty())
                    && (action != "review-all" || page.all_terms)
            }
            _ => false,
        };
        accepted.then_some(page)
    }
}

#[derive(Deserialize, Default)]
#[serde(default)]
pub(crate) struct Course {
    pub key: String,
    pub url: String,
    pub title: String,
    pub scope: Option<String>,
    #[serde(skip)]
    pub supplemental: bool,
}

impl Course {
    fn matches(&self, target: &str) -> bool {
        let Some(observed) = self.scope.as_deref().filter(|s| !s.is_empty()) else {
            return false;
        };
        if let Some(required) = target.strip_prefix('@') {
            return required == observed;
        }
        !target.is_empty()
            && (target == observed
                || (!target.contains('/')
                    && observed.split_once('/').is_some_and(|(id, _)| id == target))
                || (!observed.contains('/')
                    && target.split_once('/').is_some_and(|(id, _)| id == observed)))
    }
}

pub(crate) struct Catalog {
    pub term: String,
    pub empty: bool,
    pub partial: bool,
    pub courses: Vec<Course>,
    current: bool,
}

impl Catalog {
    pub(crate) fn new(first: &CourseView) -> Self {
        Self {
            term: first.term.clone(),
            empty: first.empty,
            partial: false,
            current: true,
            courses: Vec::new(),
        }
    }

    fn insert(&mut self, course: Course) {
        if let Some(existing) = self
            .courses
            .iter_mut()
            .find(|entry| entry.key == course.key)
        {
            *existing = course;
        } else if self.courses.len() < COURSE_LIMIT {
            self.courses.push(course);
        } else {
            self.partial = true;
        }
    }

    pub(crate) fn absorb(&mut self, page: CourseView, only: Option<&BTreeSet<String>>) {
        self.partial |= page.partial;
        self.current &= page.current_term && self.term == page.term;
        for mut course in page.courses {
            if !is_official(&course.url, false)
                || course.key.trim().is_empty()
                || course.key.encode_utf16().count() > 400
            {
                self.partial = true;
                continue;
            }
            if course
                .scope
                .as_deref()
                .is_some_and(|s| !s.is_empty() && !scope(s))
            {
                course.scope = None;
            }
            if only.is_some_and(|wanted| !wanted.iter().any(|target| course.matches(target))) {
                continue;
            }
            course.key = hash(&course.key);
            self.insert(course);
        }
    }

    pub(crate) fn verified(&self) -> bool {
        self.current && !self.partial && self.courses.iter().all(|c| !c.title.trim().is_empty())
    }

    pub(crate) fn catalog_line(&self) -> Option<String> {
        let payload = json!({
            "term":self.term,
            "titles":self.courses.iter().map(|c| &c.title).collect::<Vec<_>>(),
            "targets":self.courses.iter().map(|c| &c.scope).collect::<Vec<_>>(),
        });
        let line = format!("CHAO_CATALOG\t{}", encode(&payload));
        // The desktop reader cannot accept a truncated class roster.
        (line.len() < 90_000).then_some(line)
    }

    pub(crate) fn filter_for_review(&mut self, tracked: &BTreeSet<String>, verified: bool) {
        self.courses.retain(|course| {
            tracked
                .iter()
                .any(|target| (!target.starts_with('@') || verified) && course.matches(target))
        });
    }

    pub(crate) fn missing(&self, tracked: &BTreeSet<String>) -> BTreeSet<String> {
        tracked
            .iter()
            .filter(|t| !t.starts_with('@') && !self.courses.iter().any(|course| course.matches(t)))
            .cloned()
            .collect()
    }

    pub(crate) fn supplement(&mut self, older: Self) {
        self.partial |= older.partial;
        for mut course in older.courses {
            if self.courses.len() >= COURSE_LIMIT {
                self.partial = true;
                break;
            }
            course.supplemental = true;
            self.insert(course);
        }
    }

    pub(crate) fn sort_for_deadlines(&mut self, priority: &[String]) {
        if priority.is_empty() {
            return;
        }
        self.courses.sort_by_key(|course| {
            if course.supplemental {
                return usize::MAX;
            }
            priority
                .iter()
                .position(|target| Some(target) == course.scope.as_ref())
                .unwrap_or(usize::MAX)
        });
    }

    pub(crate) fn checkpoint_key(&self, request: &Request, verified: bool) -> Option<String> {
        if request.goal == Goal::Review && verified {
            let key = review_key(request.provider(), &self.term, &request.tracked);
            if key.is_some() {
                return key;
            }
        }
        if self.partial {
            return None;
        }
        let mut keys: Vec<_> = self.courses.iter().map(|c| c.key.as_str()).collect();
        keys.sort_unstable();
        Some(hash(&format!(
            "{}\n{}\n{}",
            request.provider(),
            self.term,
            keys.join("\n")
        )))
    }
}

fn review_key(provider: &str, term: &str, requested: &BTreeSet<String>) -> Option<String> {
    if term.trim().is_empty() || requested.is_empty() {
        return None;
    }
    let classes: BTreeSet<_> = requested
        .iter()
        .map(|v| v.strip_prefix('@').unwrap_or(v.as_str()))
        .collect();
    if !classes.iter().all(|v| v.contains('/') && scope(v)) {
        return None;
    }
    let classes = classes.into_iter().collect::<Vec<_>>().join("\n");
    Some(hash(&format!(
        "review-plan-v1\n{provider}\n{term}\n{classes}"
    )))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::urls::UCAS_COURSES;

    fn page(scopes: &[&str]) -> CourseView {
        CourseView {
            state: "list".to_owned(),
            current_term: true,
            term: "秋季学期".to_owned(),
            courses: scopes
                .iter()
                .map(|v| Course {
                    key: (*v).to_owned(),
                    title: format!("课程 {v}"),
                    scope: Some((*v).to_owned()),
                    url: UCAS_COURSES.to_owned(),
                    supplemental: false,
                })
                .collect(),
            ..CourseView::default()
        }
    }

    fn catalog(scopes: &[&str]) -> Catalog {
        let first = page(scopes);
        let mut result = Catalog::new(&first);
        result.absorb(first, None);
        result
    }

    fn scopes(catalog: &Catalog) -> Vec<&str> {
        catalog
            .courses
            .iter()
            .filter_map(|c| c.scope.as_deref())
            .collect()
    }

    #[test]
    fn script_states_are_specific_to_the_operation() {
        for (raw, action, accepted) in [
            (r#"{"state":"list","empty":true}"#, "list", true),
            (r#"{"state":"list","empty":true}"#, "review-all", false),
            (
                r#"{"state":"list","empty":true,"allTerms":true}"#,
                "review-all",
                true,
            ),
            (r#"{"state":"list","courses":[]}"#, "list", false),
            (r#"{"state":"portal"}"#, "list", true),
            (r#"{"state":"term-wait"}"#, "list", true),
            (r#"{"state":"work"}"#, "work", true),
            (r#"{"state":"work"}"#, "list", false),
        ] {
            assert_eq!(CourseView::decode(raw, action).is_some(), accepted);
        }
    }

    #[test]
    fn the_roster_is_never_sent_truncated_or_over_the_pipe_limit() {
        let mut cards = catalog(&["A/1", "B/2"]);
        assert!(cards.catalog_line().unwrap().starts_with("CHAO_CATALOG\t"));
        cards.courses[0].title = "题".repeat(25_000);
        assert!(cards.catalog_line().is_none());
    }

    #[test]
    fn current_targets_require_verified_exact_classes() {
        let mut cards = catalog(&["A/1", "A/2", "B", "C/1"]);
        let requested = BTreeSet::from(["@A/1".to_owned(), "B/4".to_owned(), "D".to_owned()]);
        let verified = cards.verified();
        assert!(verified);
        cards.filter_for_review(&requested, verified);
        assert_eq!(scopes(&cards), ["A/1", "B"]);
        assert_eq!(cards.missing(&requested), BTreeSet::from(["D".to_owned()]));
        cards.filter_for_review(&requested, false);
        assert_eq!(scopes(&cards), ["B"]);
        assert_eq!(cards.missing(&requested), BTreeSet::from(["D".to_owned()]));
    }

    #[test]
    fn deadlines_reorder_only_matching_current_courses_and_keep_other_order() {
        let mut cards = catalog(&["A/1", "B/1", "C/1", "D/2"]);
        cards.supplement(catalog(&["X/2"]));
        cards.sort_for_deadlines(&["X/2".to_owned(), "D/2".to_owned(), "B/1".to_owned()]);
        assert_eq!(scopes(&cards), ["D/2", "B/1", "A/1", "C/1", "X/2"]);
        assert!(cards.courses.last().unwrap().supplemental);
    }

    #[test]
    fn review_hash_deduplicates_current_markers_and_sorts_classes() {
        let mut tracked = BTreeSet::from(["@C/2".to_owned(), "C/2".to_owned(), "B/1".to_owned()]);
        assert_eq!(
            review_key("UCAS", "秋季学期", &tracked),
            Some(hash("review-plan-v1\nUCAS\n秋季学期\nB/1\nC/2"))
        );
        tracked.insert("Z".to_owned());
        assert!(review_key("UCAS", "秋季学期", &tracked).is_none());
    }

    #[test]
    fn duplicate_pages_deduplicate_and_incomplete_cards_do_not_verify() {
        let mut cards = catalog(&["A/1", "A/1", "B/2"]);
        assert_eq!(cards.courses.len(), 2);
        assert!(cards.verified());
        let mut later = page(&["A/1", "C/3"]);
        later.term = "春季学期".to_owned();
        cards.absorb(later, None);
        assert!(!cards.verified());
        assert_eq!(scopes(&cards), ["A/1", "B/2", "C/3"]);
        let mut bad = page(&["E/5"]);
        bad.courses[0].url = "https://invalid.example/".to_owned();
        cards.absorb(bad, None);
        assert!(cards.partial);
        assert_eq!(cards.courses.len(), 3);
        let mut cards = catalog(&[]);
        for i in 0..121 {
            cards.absorb(page(&[&format!("A/{i}")]), None);
        }
        assert_eq!(cards.courses.len(), 120);
        assert!(cards.partial);
    }
}
