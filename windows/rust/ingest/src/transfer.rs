use easyddl_domain::Inbox;
use std::collections::{BTreeMap, BTreeSet};

pub(crate) fn target(mut id: i64, redirects: &BTreeMap<i64, i64>) -> i64 {
    for _ in 0..redirects.len() {
        let Some(next) = redirects.get(&id) else {
            break;
        };
        if *next == id {
            break;
        }
        id = *next;
    }
    id
}

pub(crate) fn pair(first: i64, other: i64) -> (i64, i64) {
    (first.min(other), first.max(other))
}

pub(crate) fn separations(inbox: &Inbox) -> BTreeSet<(i64, i64)> {
    inbox
        .get("duplicate.separate")
        .lines()
        .filter_map(|line| {
            let (a, b) = line.split_once(':')?;
            let (a, b) = pair(a.parse().ok()?, b.parse().ok()?);
            (a > 0 && b > a).then_some((a, b))
        })
        .collect()
}

pub(crate) fn blocked(
    decisions: &BTreeSet<(i64, i64)>,
    redirects: &BTreeMap<i64, i64>,
    first: i64,
    other: i64,
) -> bool {
    if decisions.is_empty() {
        return false;
    }
    let expected = pair(target(first, redirects), target(other, redirects));
    if redirects.is_empty() {
        return decisions.contains(&expected);
    }
    decisions
        .iter()
        .any(|&(from, to)| pair(target(from, redirects), target(to, redirects)) == expected)
}

pub fn kept_apart(inbox: &Inbox, a: i64, b: i64) -> bool {
    let resolve = |id| {
        inbox
            .get(&format!("merged.{id}"))
            .parse::<i64>()
            .unwrap_or(id)
    };
    separations(inbox).contains(&pair(resolve(a), resolve(b)))
}

/// Commit redirects only after removing merged rows. Source-specific moves,
/// old proof-bound selection references and remembered separations share the
/// same normalization pass used by deletion and the activity journal.
pub fn transfer(inbox: &mut Inbox, changes: &BTreeMap<i64, i64>) {
    for (&from, &to) in changes {
        if from > 0 && to > 0 && from != to {
            inbox.set(&format!("merged.{from}"), to);
        }
    }
    easyddl_actions::normalize_references(None, inbox);
}

#[cfg(test)]
mod tests {
    use super::*;
    use easyddl_domain::{Evidence, Item};
    #[test]
    fn redirect_chains_and_evidence_bound_moves_survive() {
        let key = "a".repeat(64);
        let mut inbox = Inbox {
            next_id: 9,
            items: vec![
                Item {
                    id: 4,
                    evidence: vec![Evidence {
                        key: key.clone(),
                        ..Default::default()
                    }],
                    ..Default::default()
                },
                Item {
                    id: 5,
                    ..Default::default()
                },
            ],
            ..Default::default()
        };
        inbox.set("merged.1", 2);
        inbox.set("duplicate.separate", "2:5\n2:3\nabc");
        inbox.set(&format!("movedOriginal.6.{key}"), 2);
        transfer(
            &mut inbox,
            &BTreeMap::from([(2, 3), (3, 4), (7, 8), (8, 7)]),
        );
        assert_eq!(inbox.get("merged.1"), "4");
        assert!(inbox.get("merged.7").is_empty());
        assert_eq!(inbox.get(&format!("movedOriginal.6.{key}")), "4");
        assert!(kept_apart(&inbox, 1, 5));
        assert_eq!(inbox.get("duplicate.separate"), "4:5");
    }
}
