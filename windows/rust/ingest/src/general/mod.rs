mod peer;
mod state;
use crate::capture::{insert, Delivery, Prepared};
use crate::classify::automatic;
use crate::homework::add_original;
use crate::transfer::{blocked, separations};
use crate::util::*;
use easyddl_actions as actions;
use easyddl_dates as dates;
use easyddl_domain::{Inbox, Item};
use easyddl_rules::{Exclusion, Rule};
use peer::{adopt, chat_change, schedule_peer, shares_action, signup_target, Signup};
pub(crate) use peer::{
    forms, published_pair, schedule_key, signup_title, CopyProof, COPY_WINDOW, SIGNUP_WINDOW,
};
use state::Feed;
pub(crate) use state::State;
use std::collections::BTreeMap;

fn same_page(item: &Item, feed: &Feed, entry: &Prepared) -> bool {
    let key = link_key(&entry.candidate.link);
    key.is_some() && State::of(item).same(feed) && link_key(&item.link) == key
}

fn continued(inbox: &Inbox, entry: &Prepared, rule: &Rule, feed: &Feed) -> Option<usize> {
    let e = &entry.evidence;
    let source = &entry.source;
    let address = get(&entry.input.extra, "webAddress");
    let web = rule.for_web(address);
    if !automatic(&entry.input)
        || !rule.authorizes(&entry.input)
        || source.is_empty()
        || !feed.topic
        || !e.origin.ends_with(ARTICLE_SUFFIX)
        || web
            .admission("IMPORT", "OTHER", &e.origin, &e.body, "")
            .exclusion
            != Some(Exclusion::Topic)
    {
        return None;
    }
    let expected = get(&entry.input.extra, "continued");
    let page = link_key(&entry.candidate.link)?;
    let mut found = None;
    for (index, item) in inbox.items.iter().enumerate() {
        if item.kind != "OTHER" || item.sample || !same_page(item, feed, entry) {
            continue;
        }
        let original = item.evidence.iter().any(|p| {
            !p.approximate
                && p.channel == "WEB"
                && p.origin.ends_with(ARTICLE_SUFFIX)
                && receipts(&p.provenance, p.time).contains_key(source)
                && link_key(&p.link).as_ref() == Some(&page)
                && web.accepts("IMPORT", "OTHER", &p.origin, &p.body, "")
        });
        if !original {
            continue;
        }
        if found.is_some() || !expected.is_empty() && expected.parse::<i64>().ok() != Some(item.id)
        {
            return None;
        }
        found = Some(index);
    }
    found
}

#[derive(Default)]
struct Choice {
    index: Option<usize>,
    preview: Option<usize>,
    old_topic: Option<usize>,
    legacy: bool,
}

fn choice(items: &[Item], entry: &Prepared, known: Option<usize>, feed: &Feed) -> Choice {
    if let Some(index) = known {
        return Choice {
            index: Some(index),
            ..Default::default()
        };
    }
    let e = &entry.evidence;
    let c = &entry.candidate;
    let mut strongest = 0;
    let mut previews = 0;
    let mut selection = Choice::default();
    let key = if feed.slot.is_some() {
        None
    } else {
        link_key(&c.link)
    };
    for (i, item) in items.iter().enumerate() {
        if item.sample != entry.input.sample {
            continue;
        }
        if feed.web
            && item.general.is_empty()
            && item.kind == c.kind
            && item.evidence.iter().any(|p| {
                p.channel == "WEB" && p.body == e.body && p.time == e.time && p.origin == e.origin
            })
        {
            return Choice {
                index: Some(i),
                legacy: true,
                ..Default::default()
            };
        }
        if feed.web && item.kind != c.kind && same_page(item, feed, entry) {
            if c.kind == "REFERENCE" && item.kind == "OTHER" {
                selection.old_topic = Some(i);
            }
            if feed.topic && item.kind == "REFERENCE" {
                previews += 1;
                selection.preview = Some(i);
            }
        }
        if item.kind != c.kind {
            continue;
        }
        let state = State::of(item);
        let restored = !entry.restored.is_empty()
            && item.identity == entry.restored
            && item.evidence.iter().all(|p| p.approximate);
        let strength = if c.kind == "SCHEDULE" {
            if (feed.schedule_publication || feed.slot.is_some() && state.calendar())
                && state.same(feed)
                && state.publisher == feed.publisher
            {
                3
            } else {
                u8::from(restored)
            }
        } else {
            let same = if feed.topic || c.kind == "OTHER" && feed.web && !c.key.is_empty() {
                same_page(item, feed, entry)
            } else {
                state.same(feed)
            };
            if same {
                3
            } else if key.as_ref().is_some_and(|k| shares_action(item, k)) {
                2
            } else {
                u8::from(
                    restored
                        || item.sample
                            && !entry.identity.is_empty()
                            && item.identity == entry.identity,
                )
            }
        };
        if strength > strongest {
            selection.index = Some(i);
            strongest = strength;
        } else if strength == strongest && strength > 0 {
            selection.index = None;
        }
    }
    if previews != 1 {
        selection.preview = None;
    }
    selection
}

fn can_refresh(item: &Item, feed: &Feed) -> bool {
    let state = State::of(item);
    if state == State::default() {
        return feed.web;
    }
    if !state.same(feed) {
        return false;
    }
    if let (Some(_), Some(slot)) = (&feed.slot, &state.slot) {
        return state.publisher == feed.publisher
            && (slot.source.is_empty() || slot.missing_since != 0);
    }
    item.kind == "EVENT"
        && feed.article
        && feed.dated
        && feed.day.is_some()
        && feed.status == "OPEN"
        && !state.article
        && (state.publisher.is_empty() || state.publisher == feed.publisher)
}

fn combine(item: &mut Item, other: &Item) {
    let state = State::of(item);
    if !state.incomplete() {
        item.attention |=
            !item.closed() && !other.closed() && item.due.is_none() && other.attention;
        item.due = item.due.or(other.due);
    } else {
        item.due = None;
    }
    item.done |= other.done;
    item.submitted |= other.submitted;
    item.completed_at = item.completed_at.or(other.completed_at);
    item.reminder_override = item.reminder_override.or(other.reminder_override);
    if let Some(local) = dates::Saved::newer(
        dates::decode_saved(&item.local_deadline),
        dates::decode_saved(&other.local_deadline),
    ) {
        item.local_deadline = local.encode();
    }
    for source in &other.evidence {
        add_original(item, source);
    }
    for event in actions::activity(other) {
        actions::record_activity(item, event);
    }
}

fn permitted(rule: &Rule, entry: &Prepared, prior: Option<&Item>) -> bool {
    !automatic(&entry.input)
        || rule.accepts_input(
            &entry.input,
            &entry.candidate.kind,
            prior.map_or("", |i| i.title.as_str()),
        )
}

pub(crate) fn ingest(
    inbox: &mut Inbox,
    entry: &Prepared,
    known: Option<usize>,
    rule: &Rule,
    now: i64,
    changes: &mut BTreeMap<i64, i64>,
) -> Result<Delivery, String> {
    let Some(feed) = Feed::new(entry) else {
        return Ok(Delivery::skipped());
    };
    let c = &entry.candidate;
    let e = &entry.evidence;
    let continuation = if feed.topic && !rule.accepts_topic(&entry.input) {
        let Some(index) = continued(inbox, entry, rule, &feed) else {
            return Ok(Delivery::skipped());
        };
        Some(index)
    } else {
        None
    };
    let items = &inbox.items;
    let selection = choice(items, entry, known, &feed);
    let mut parent = selection.index;
    if let Some(i) = selection.old_topic {
        return Ok(if permitted(rule, entry, Some(&items[i])) {
            Delivery::existing(items[i].id, false)
        } else {
            Delivery::skipped()
        });
    }
    let repeated = known.is_some() || selection.legacy;
    let copy = CopyProof::incoming(entry, &feed);
    let signup = Signup::incoming(entry, &feed);
    let mut copy_replay = false;
    let mut signup_replay = false;
    if let Some(i) = parent.filter(|_| repeated) {
        let item = &items[i];
        copy_replay = copy
            .as_ref()
            .is_some_and(|proof| proof.confirmed(item, &feed));
        signup_replay = signup
            .as_ref()
            .is_some_and(|proof| proof.replay(item, &feed));
        if !copy_replay && !signup_replay && !can_refresh(item, &feed) {
            return Ok(
                if permitted(rule, entry, Some(item))
                    || continuation == parent && continuation.is_some()
                {
                    Delivery::existing(item.id, false)
                } else {
                    Delivery::skipped()
                },
            );
        }
    }
    if parent.is_none() && !entry.input.sample {
        if let Some(proof) = &copy {
            let peers = proof.candidates(items, entry, None);
            if let Some(&i) = peers.first() {
                if proof.page.is_none() {
                    if !permitted(rule, entry, Some(&items[i])) {
                        return Ok(Delivery::skipped());
                    }
                    let other = &mut inbox.items[i];
                    add_original(other, e);
                    return Ok(Delivery::added(other.id, &e.key, false));
                }
                parent = Some(i);
            }
        }
        if c.kind == "SCHEDULE" {
            parent = schedule_peer(items, entry, &feed);
        }
    }
    let mut chat_outcome = None;
    if let Some(i) = parent.filter(|_| c.kind == "EVENT" && !feed.web && !entry.input.sample) {
        let prior = &items[i];
        if chat(&e.channel) {
            let mut altered = prior.clone();
            if let Some(alert) = chat_change(&mut altered, entry, now) {
                chat_outcome = Some((altered, alert));
            }
        }
        if chat_outcome.is_none()
            && State::of(prior).publisher.is_empty()
            && prior.due.is_some()
            && c.due.is_some()
            && prior.due != c.due
        {
            parent = None;
        }
    }
    let peers = signup
        .as_ref()
        .map(|proof| proof.peers(items, parent, &feed))
        .unwrap_or_default();
    if parent.is_none() && !feed.web {
        parent = peers.first().copied();
    }
    if let Some(expected) = continuation {
        if parent != Some(expected) {
            return Ok(Delivery::skipped());
        }
    } else if !permitted(rule, entry, parent.map(|i| &items[i])) {
        return Ok(Delivery::skipped());
    }
    let signup_match = if feed.slot.is_none() && !copy_replay && !feed.topic {
        signup_target(items, parent, entry, &feed, signup_replay)
    } else {
        None
    };
    if let Some(p) = parent {
        if feed.web && State::of(&items[p]).unbound_revision() && signup_match != Some((p, true)) {
            parent = None;
        }
    }
    let mut duplicates = Vec::new();
    if let Some(exact) = if feed.topic && !copy_replay {
        selection.preview
    } else {
        signup_match.map(|(i, _)| i)
    } {
        if parent != Some(exact) {
            duplicates.push(exact);
        }
    }
    if feed.web {
        for other in peers {
            if parent != Some(other) && !duplicates.contains(&other) {
                duplicates.push(other);
            }
        }
    }
    if copy_replay {
        if let Some(proof) = &copy {
            duplicates.extend(proof.candidates(items, entry, parent));
        }
    }
    let separate = separations(inbox);
    let mut accepted = parent.into_iter().collect::<Vec<_>>();
    duplicates.retain(|&i| {
        if accepted
            .iter()
            .any(|&a| a == i || blocked(&separate, changes, items[a].id, items[i].id))
        {
            return false;
        }
        accepted.push(i);
        true
    });
    if (copy_replay || signup_replay) && duplicates.is_empty() {
        if let Some(i) = parent {
            return Ok(Delivery::existing(items[i].id, false));
        }
    }
    if parent.is_none() && !duplicates.is_empty() {
        parent = Some(duplicates.remove(0));
    }
    if parent.is_none()
        && (feed.slot.is_some() || feed.schedule_publication)
        && feed.status == "CANCELLED"
    {
        return Ok(Delivery::skipped());
    }

    let mut item = parent.map(|i| items[i].clone()).unwrap_or_else(|| Item {
        kind: c.kind.clone(),
        title: c.title.clone(),
        identity: entry.identity.clone(),
        updated: e.time,
        sample: entry.input.sample,
        ..Default::default()
    });
    for &i in &duplicates {
        combine(&mut item, &items[i]);
    }
    if let Some((i, true)) = signup_match.filter(|(i, _)| accepted.contains(i)) {
        adopt(&mut item, &items[i], entry, &feed);
    }
    let previous = item.clone();
    let before = State::of(&previous);
    let chat_change = chat_outcome.is_some();
    let alert = if let Some((revision, alert)) = chat_outcome {
        item.due = revision.due;
        item.general = revision.general;
        item.attention = revision.attention;
        alert
    } else if copy_replay {
        false
    } else {
        state::apply(&mut item, parent.is_some(), entry, &feed, now)
    };
    let after = State::of(&item);
    let replaced = item.due.is_none()
        && (after.status == "DEADLINE_PENDING" && before.status != "DEADLINE_PENDING"
            || after.day.is_some() && after.day != before.day);
    if !repeated {
        add_original(&mut item, e);
    }
    if parent.is_none() {
        if entry.input.due.is_some()
            && item.due.is_none()
            && !feed.web
            && !c.is_change
            && c.kind == "REFERENCE"
        {
            item.due = entry.input.due;
        }
        let id = insert(inbox, item)?;
        return Ok(Delivery::added(id, &e.key, false));
    }
    let Some(index) = parent else {
        return Ok(Delivery::skipped());
    };
    if !item.sample && (feed.web || chat_change) {
        let publisher_time =
            chat_change || replaced || before.incomplete() || c.kind != "EVENT" && after.article;
        let stamp = if publisher_time { e.time } else { now };
        if let Some(mut event) = actions::transition(&previous, &item, &e.channel, stamp) {
            if event.before.is_none() && (replaced || chat_change) {
                event.before = dates::source_in(inbox, &previous)
                    .filter(|d| !d.approximate)
                    .map(|d| {
                        d.exact_time()
                            .map_or_else(|| format!("D{}", d.day), |t| format!("T{t}"))
                    });
            }
            actions::record_activity(&mut item, event);
        }
    }
    let first_publisher =
        before.publisher.is_empty() && !after.publisher.is_empty() && after.status == "OPEN"
            || before.reference.is_empty() && !feed.signup.is_empty();
    let calendar_change = feed.slot.is_some()
        && after.status != "CANCELLED"
        && (before != after || previous.due != item.due);
    if (first_publisher || feed.topic || calendar_change) && !flag(&item.extra, "titleEdited") {
        item.title.clone_from(&c.title);
    }
    item.kind.clone_from(&c.kind);
    if feed.topic && !item.identity.starts_with("live:sync:") {
        item.identity.clone_from(&entry.identity);
    }
    if alert || replaced {
        item.updated = item.updated.max(e.time);
        if dates::corrected(&item).is_none() {
            item.reminded = None;
        }
    }
    let deadline = match dates::corrected(&item) {
        Some(d) => d.exact_time(),
        None => item.due,
    };
    if deadline.is_some() && duplicates.iter().any(|&i| items[i].reminded == deadline) {
        item.reminded = deadline;
    }
    if copy_replay && deadline.is_none() && dates::corrected(&item).is_none() {
        let recovered = dates::effective_in(inbox, &item).and_then(|d| d.exact_time());
        if recovered.is_some() && duplicates.iter().any(|&i| items[i].reminded == recovered) {
            item.reminded = recovered;
        }
    }
    let id = item.id;
    let changed_evidence = !duplicates.is_empty() || repeated && item.general != previous.general;
    for &other in &duplicates {
        changes.insert(items[other].id, id);
    }
    inbox.items[index] = item;
    duplicates.sort_unstable();
    for other in duplicates.into_iter().rev() {
        inbox.items.remove(other);
    }
    let mut result = if repeated {
        Delivery::existing(id, changed_evidence)
    } else {
        Delivery::added(id, &e.key, alert)
    };
    result.changed = alert;
    result.evidence_changed = changed_evidence;
    Ok(result)
}
