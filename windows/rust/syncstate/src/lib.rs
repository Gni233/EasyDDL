//! EasyDDL portable state and Windows inbox binding. Domain serialization,
//! merging and observation have no filesystem, network or credential access.
//! Keep the sync journal and inbox in the same atomic persistence transaction.
#![forbid(unsafe_code)]

macro_rules! pattern {
    ($pattern:literal) => {{
        static RE: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
            regex::Regex::new($pattern).expect("valid built-in sync pattern")
        });
        &*RE
    }};
}
mod desktop;
mod identity;
mod journal;
mod model;
mod projection;
mod settings;
mod web;
mod wire;

use easyddl_domain::Inbox;
use journal::Journal;
use model::State;
use serde::Deserialize;
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet};
use uuid::Uuid;

pub use desktop::{apply, attach_restored, prepare, verify};
pub use identity::{restored_action, restored_assignment, restored_identity_for, IdentityContext};

/// Validate the decrypted Android wire object, retaining supported data only.
pub fn decode(input: &[u8]) -> Result<Value, String> {
    if input.len() > 4 * 1024 * 1024 {
        return Err("同步数据过大。".into());
    }
    let raw = wire::parse(input)?;
    State::read(&raw)?.write()
}
/// Canonicalize rows in Java UUID order and choose the smallest compatible version.
pub fn encode(state: &Value) -> Result<Vec<u8>, String> {
    serde_json::to_vec(&State::read(state)?.write()?).map_err(|_| "无法编码同步数据。".into())
}
/// Merge two portable snapshots, honoring per-field counters and tombstones.
pub fn merge(left: &Value, right: &Value) -> Result<Value, String> {
    State::read(left)?.merge(State::read(right)?)?.write()
}
/// Compare logical revisions. Array order of items and redirects is immaterial.
pub fn same_revision(left: &Value, right: &Value) -> Result<bool, String> {
    let first = State::read(left)?;
    if left == right {
        return Ok(true);
    }
    Ok(first == State::read(right)?)
}
/// Validate and re-encode the journal without observing or editing the inbox.
pub fn normalize_journal(raw: &str, workspace: &str) -> Result<String, String> {
    Journal::open(raw, wire::id(workspace)?)?
        .write()
        .map(|v| v.to_string())
}

fn bound_workspace(inbox: &Inbox) -> Option<Uuid> {
    #[derive(Deserialize)]
    struct Binding {
        workspace: Uuid,
    }
    serde_json::from_str::<Binding>(inbox.get(journal::KEY))
        .ok()
        .map(|b| b.workspace)
}
pub fn saved_workspace(inbox: &Inbox) -> Option<String> {
    bound_workspace(inbox).map(|u| u.to_string())
}
fn saved(inbox: &Inbox) -> Option<Journal> {
    let data = wire::parse(inbox.get(journal::KEY).as_bytes()).ok()?;
    Journal::read(&data, wire::uuid(&data["workspace"]).ok()?).ok()
}

/// Earliest observation for each native item by platform. These timestamps
/// can inform views without manufacturing a local message or connection.
pub fn receipt_index(inbox: &Inbox) -> BTreeMap<i64, BTreeMap<String, i64>> {
    let Some(j) = saved(inbox) else {
        return BTreeMap::new();
    };
    j.links
        .iter()
        .filter_map(|(&local, link)| {
            let receipts = &j.state.live(&link.id)?.receipts;
            (!receipts.is_empty()).then(|| (local, receipts.clone()))
        })
        .collect()
}
/// Old restored identities continue to validate previously stored card references.
pub fn action_reference_aliases(inbox: &Inbox) -> BTreeMap<i64, BTreeSet<String>> {
    let mut aliases: BTreeMap<i64, BTreeSet<String>> = BTreeMap::new();
    if let Some(journal) = saved(inbox) {
        let locations: BTreeMap<_, _> = journal
            .links
            .iter()
            .map(|(local, link)| (link.id, *local))
            .collect();
        for (from, to) in journal.state.redirects {
            if let Some(local) = locations.get(&to) {
                aliases
                    .entry(*local)
                    .or_default()
                    .insert(settings::digest(&identity::restored(from)));
            }
        }
    }
    aliases
}
/// Synced approvals do not include chat IDs and require local corroboration.
pub fn cutoff_labels(inbox: &Inbox) -> Vec<(String, String)> {
    saved(inbox)
        .map(|j| j.state.labels.into_iter().collect())
        .unwrap_or_default()
}
