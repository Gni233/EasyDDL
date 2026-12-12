//! Exercise the actual local journal through the transport callbacks, including
//! edits made between a worker's upload decision and the writer's final apply.

use super::service::*;
use crate::{envelope, Inbox};
use easyddl_domain::{Evidence, Inbox as Native, Item};
use serde_json::Value;

#[derive(Default)]
struct Writer {
    live: Native,
    before_apply: Option<fn(&mut Native)>,
}

impl Inbox for Writer {
    fn prepare(&mut self, workspace: &str) -> Result<Value, String> {
        easyddl_syncstate::prepare(&mut self.live, workspace)
    }

    fn verify(&mut self, workspace: &str, incoming: &Value) -> Result<(), String> {
        easyddl_syncstate::verify(&self.live, workspace, incoming)
    }

    fn apply(&mut self, workspace: &str, incoming: &Value) -> Result<(), String> {
        if let Some(edit) = self.before_apply.take() {
            edit(&mut self.live);
        }
        easyddl_syncstate::apply(&mut self.live, workspace, incoming)?;
        Ok(())
    }
}

#[test]
fn local_edit_during_download_survives_and_is_observed_on_the_next_exchange() {
    let site = Site::default();
    let mut session = site.connected(&Memory::default());
    let mut peer = Local::new(initial());
    session.sync(FRESH, &mut peer).unwrap();
    let mut writer = Writer::default();
    session.sync(FRESH, &mut writer).unwrap();
    assert_eq!(writer.live.items.len(), 1);
    let id = writer.live.items[0].id;
    assert!(writer.live.items[0].evidence.is_empty());
    peer.state = changed();
    session.sync(FRESH, &mut peer).unwrap();
    writer.before_apply = Some(|latest| {
        latest.items[0].done = true;
        latest.items[0].completed_at = Some(NOW + 10_000);
    });
    session.sync(FRESH, &mut writer).unwrap();
    let merged = writer.live.item(id).unwrap();
    assert_eq!(merged.due, Some(NOW + 200_000));
    assert!(merged.done);
    assert_eq!(merged.completed_at, Some(NOW + 10_000));
    session.sync(FRESH, &mut writer).unwrap();
    session.sync(FRESH, &mut peer).unwrap();
    assert_eq!(peer.state["items"][0]["completion"][2][0], "DONE");
    assert_eq!(peer.state["items"][0]["deadline"][2][0], NOW + 200_000);
    writer.before_apply = Some(|latest| latest.items.clear());
    session.sync(FRESH, &mut writer).unwrap();
    assert!(writer.live.items.is_empty());
    session.sync(FRESH, &mut writer).unwrap();
    session.sync(FRESH, &mut peer).unwrap();
    assert!(peer.state["items"][0]["deleted"].is_array());
    assert!(!peer.state.to_string().contains(TITLE));
}

#[test]
fn only_portable_fields_are_present_even_after_decryption() {
    let site = Site::default();
    let mut session = site.connected(&Memory::default());
    let mut writer = Writer::default();
    let mut local = Item {
        kind: "HOMEWORK".into(),
        title: TITLE.into(),
        updated: NOW,
        identity: "local-only-identity".into(),
        due: Some(NOW + 60_000),
        link: "https://example.invalid/local-only-source".into(),
        evidence: vec![Evidence {
            channel: "IMPORT".into(),
            time: NOW,
            body: "local-only-message".into(),
            origin: "local-only-origin".into(),
            key: "local-only-key".into(),
            ..Evidence::default()
        }],
        ..Item::default()
    };
    local
        .extra
        .insert("custom".into(), "local-only-detail".into());
    writer.live.insert(local);
    writer.live.set(
        "model.endpoint",
        "https://example.invalid/local-only-service",
    );
    session.sync(FRESH, &mut writer).unwrap();
    let remote = site.server();
    let data = envelope::open(
        &remote.workspace(),
        &session.recovery_key().unwrap(),
        remote.file.as_ref().unwrap(),
    )
    .unwrap();
    assert_eq!(data["items"][0]["summary"][2][1], TITLE);
    assert_eq!(data["items"][0]["receipts"]["IMPORT"], NOW);
    assert!(!data.to_string().contains("local-only"));
    assert_eq!(writer.live.items[0].evidence[0].body, "local-only-message");
    assert_eq!(writer.live.items[0].identity, "local-only-identity");
}
