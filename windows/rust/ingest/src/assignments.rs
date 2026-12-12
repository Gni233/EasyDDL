//! Compare task URLs only within buckets that share an assignment field. This
//! also keeps a placeholder answer from silently attaching to whichever of
//! several incompatible answers was delivered first.
use crate::util::links;
use easyddl_course_links::{ambiguous_assignment, assignment_key, assignment_match};
use easyddl_domain::{Inbox, Input, Item};
use std::collections::{BTreeSet, HashMap};

/// Every non-exact match supported by assignment_match shares at least one
/// work, relation or answer field and a course on the same host.
pub(crate) fn buckets(key: &str) -> impl Iterator<Item = String> + '_ {
    let (host, fields) = key.split_once('|').unwrap_or((key, ""));
    let course = fields
        .split('&')
        .find(|field| field.starts_with("courseid="))
        .unwrap_or_default();
    fields
        .split('&')
        .filter_map(move |field| {
            let (name, value) = field.split_once('=')?;
            if matches!(name, "courseid" | "classid" | "clazzid")
                || matches!(value, "" | "0" | "-1" | "undefined" | "null")
            {
                return None;
            }
            Some(format!("l{host}|{course}&{field}"))
        })
        .chain(std::iter::once(format!(
            "e{}",
            key.replace("clazzid=", "classid=")
        )))
}

#[derive(Default)]
pub(crate) struct Assignments {
    by_item: HashMap<i64, String>,
    by_field: HashMap<String, BTreeSet<String>>,
}

impl Assignments {
    pub(crate) fn observe(&mut self, key: &str) {
        for bucket in buckets(key) {
            self.by_field
                .entry(bucket)
                .or_default()
                .insert(key.to_owned());
        }
    }

    pub(crate) fn record(&mut self, item: &Item) {
        if item.kind != "HOMEWORK" || item.sample {
            return;
        }
        if let Some(key) = assignment_key(&item.link) {
            self.observe(&key);
            self.by_item.insert(item.id, key);
        } else {
            self.by_item.remove(&item.id);
        }
    }

    pub(crate) fn batch(inbox: &Inbox, inputs: &[Input]) -> Self {
        let mut out = Self::default();
        for item in &inbox.items {
            out.record(item);
        }
        // These keys can only *prevent* a weak match. No observation, grant,
        // receipt or decision is attached until a delivery has been accepted.
        for input in inputs {
            if input.sample || !matches!(input.kind.as_str(), "" | "HOMEWORK") {
                continue;
            }
            let source = &input.evidence;
            if let Some(key) = assignment_key(&source.link) {
                out.observe(&key);
            }
            if source.body.contains("://") {
                for key in links(&source.body).filter_map(assignment_key) {
                    out.observe(&key);
                }
            }
        }
        out
    }

    fn variants(&self, key: &str) -> BTreeSet<String> {
        buckets(key)
            .filter_map(|bucket| self.by_field.get(&bucket))
            .flatten()
            .cloned()
            .collect()
    }

    pub(crate) fn allows(&self, first: &str, other: &str) -> bool {
        !ambiguous_assignment(first, &self.variants(first), Some(other))
            && !ambiguous_assignment(other, &self.variants(other), Some(first))
    }

    pub(crate) fn candidates(&self, key: &str) -> HashMap<String, u8> {
        let mut out = HashMap::new();
        for variant in self.variants(key) {
            let strength = assignment_match(&variant, key);
            if strength > 1 || strength == 1 && self.allows(key, &variant) {
                out.insert(variant, strength);
            }
        }
        out
    }

    pub(crate) fn key(&self, id: i64) -> Option<&str> {
        self.by_item.get(&id).map(String::as_str)
    }
}
