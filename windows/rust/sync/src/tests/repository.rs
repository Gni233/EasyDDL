use super::service::*;
use crate::{envelope, Phase, ACCESS_REQUIRED, CANCELLED, KEY_MISMATCH};
use serde_json::json;
use std::sync::{atomic::AtomicBool, Arc};

#[test]
fn safe_read_redirects_are_bounded_and_writes_are_never_redirected() {
    for location in [
        "https://example.invalid/steal",
        "//github.com/redirect",
        "http://api.github.com/user",
        "https://api.github.com:8443/user",
        "https://foo@api.github.com/user",
        "/user#fragment",
    ] {
        let site = Site::default();
        site.server().once("GET", "/user", redirect(location));
        let mut session = site.session(&Memory::default());
        assert!(session.connect(FRESH, |_| {}).is_err());
        assert_eq!(session.status().unwrap().phase, Phase::SignIn);
        assert_eq!(site.server().count("GET", "/user"), 1);
    }
    let site = Site::default();
    for _ in 0..3 {
        site.server().once("GET", "/user", redirect("/user"));
    }
    let mut session = site.session(&Memory::default());
    assert!(session.connect(FRESH, |_| {}).is_err());
    assert_eq!(site.server().count("GET", "/user"), 3);
    site.server().once("GET", "/user", redirect("/user/moved"));
    site.server().once(
        "GET",
        "/user/moved",
        reply(200, json!({"id":23,"login":"sample-owner","type":"User"})),
    );
    session.connect(FRESH, |_| {}).unwrap();
    site.server().once("PUT", STATE, redirect(STATE));
    assert!(session.sync(FRESH, &mut Local::new(initial())).is_err());
    assert_eq!(site.server().count("PUT", STATE), 1);
    assert_eq!(site.server().writes, 0);
}

#[test]
fn discovery_requires_complete_unique_pages_and_preserves_a_legacy_repository() {
    let site = Site::default();
    let mut session = site.session(&Memory::default());
    let next = LIST.replace("page=1", "page=2");
    site.server().once("GET", LIST, reply(200, page()));
    site.server().once("GET", &next, reply(403, json!({})));
    assert!(session.connect(FRESH, |_| {}).is_err());
    site.server().once("GET", LIST, reply(200, page()));
    site.server().once("GET", &next, reply(200, page()));
    assert!(session.finish_setup().is_err());
    let mut too_many = page();
    too_many.as_array_mut().unwrap().push(json!({"id":126}));
    site.server().once("GET", LIST, reply(200, too_many));
    assert!(session.finish_setup().is_err());
    let legacy = repository("qingsonghui-sync", WORKSPACE);
    let mut duplicate = repository("another-copy", WORKSPACE);
    duplicate["id"] = json!(984);
    site.server()
        .once("GET", LIST, reply(200, json!([legacy, duplicate])));
    assert!(session.finish_setup().is_err());
    site.server().repo = Some(legacy);
    site.server().once("GET", LIST, reply(200, page()));
    assert_eq!(session.finish_setup().unwrap().phase, Phase::Connected);
    assert_eq!(site.server().count("POST", "/user/repos"), 0);
    assert_eq!(site.server().count("GET", &next), 3);
    session.sync(FRESH, &mut Local::new(initial())).unwrap();
    assert_eq!(site.server().writes, 1);
}

#[test]
fn rename_uses_numeric_binding_even_when_the_old_name_has_been_claimed() {
    let site = Site::default();
    let vault = Memory::default();
    let mut desktop = site.connected(&vault);
    desktop.sync(FRESH, &mut Local::new(initial())).unwrap();
    let mut replacement = site.server().repo.clone().unwrap();
    replacement["id"] = json!(983);
    replacement["description"] = json!("unrelated project");
    site.server().repo.as_mut().unwrap()["name"] = json!("renamed-study");
    site.server().once("GET", REPO, reply(200, replacement));
    site.server().once("GET", LIST, reply(200, page()));
    let mut local = Local::new(empty());
    desktop.sync(FRESH, &mut local).unwrap();
    assert_eq!(vault.snapshot()["repository"]["name"], "renamed-study");
    assert!(easyddl_syncstate::same_revision(&local.state, &initial()).unwrap());
    let mut second = site.session(&Memory::default());
    site.server().once("GET", LIST, reply(200, page()));
    assert_eq!(
        second.connect(FRESH, |_| {}).unwrap().phase,
        Phase::RecoveryKey
    );
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert_eq!(site.server().writes, 1);
}

#[test]
fn concurrent_creation_verifies_the_winning_marker_and_rejects_an_unrelated_project() {
    let site = Site::default();
    let vault = Memory::default();
    let mut desktop = site.session(&vault);
    site.server().repo = Some(repository("EasyDDL-sync", WORKSPACE));
    site.server().once("GET", LIST, reply(200, json!([])));
    site.server().once("GET", REPO, reply(404, json!({})));
    site.server()
        .once("POST", "/user/repos", reply(422, json!({})));
    assert_eq!(
        desktop.connect(FRESH, |_| {}).unwrap().phase,
        Phase::Connected
    );
    assert_eq!(vault.snapshot()["repository"]["workspace"], WORKSPACE);
    site.server().repo.as_mut().unwrap()["description"] = json!("unrelated project");
    let mut other = site.session(&Memory::default());
    assert!(other.connect(FRESH, |_| {}).is_err());
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert_eq!(site.server().writes, 0);
}

#[test]
fn ownership_privacy_and_marker_are_reverified_before_writing() {
    let site = Site::default();
    let mut session = site.connected(&Memory::default());
    let mut local = Local::new(initial());
    let reads = site.server().count("GET", REPO);
    site.server().account = 24;
    assert!(session.sync(FRESH, &mut local).is_err());
    assert_eq!(site.server().count("GET", REPO), reads);
    site.server().account = 23;
    let original = site.server().repo.clone().unwrap();
    for (field, value) in [
        ("private", json!(false)),
        ("visibility", json!("public")),
        ("disabled", json!(true)),
        ("archived", json!(true)),
        ("fork", json!(true)),
        ("description", json!(format!("{MARKER}{A}"))),
        (
            "description",
            json!(format!("{MARKER}{}", A.to_uppercase())),
        ),
        ("owner", json!({"id":23,"login":"wrong-login"})),
        ("owner", json!({"id":24,"login":"sample-owner"})),
        ("name", json!("../wrong")),
    ] {
        let mut invalid = original.clone();
        invalid[field] = value;
        site.server()
            .once("GET", REPO, reply(200, original.clone()));
        site.server().once("GET", REPO, reply(200, invalid));
        assert!(session.sync(FRESH, &mut local).is_err());
    }
    assert_eq!(site.server().count("PUT", STATE), 0);
    assert_eq!(local.applied, 0);
    assert_eq!(local.verified, 10);
}

#[test]
fn untrusted_or_unreadable_content_is_never_treated_as_an_empty_remote() {
    let site = Site::default();
    let mut session = site.connected(&Memory::default());
    session.sync(FRESH, &mut Local::new(initial())).unwrap();
    let bytes = site.server().file.clone().unwrap();
    let blob = format!("{REPO}/git/blobs/{}", hash(&bytes));
    let mut mismatch = file(&bytes);
    mismatch["content"] = json!("aW52YWxpZA==");
    site.server()
        .once("GET", STATE, reply(200, mismatch.clone()));
    let mut restored = Local::new(empty());
    session.sync(FRESH, &mut restored).unwrap();
    assert!(easyddl_syncstate::same_revision(&restored.state, &initial()).unwrap());
    assert_eq!(site.server().count("GET", &blob), 1);
    let mut raw = file(&bytes);
    raw["encoding"] = json!("none");
    raw["content"] = json!("");
    site.server().once("GET", STATE, reply(200, raw.clone()));
    session.sync(FRESH, &mut restored).unwrap();
    assert_eq!(site.server().count("GET", &blob), 2);
    site.server().once("GET", STATE, reply(200, raw));
    site.server().once("GET", &blob, reply(200, mismatch));
    let mut local = Local::new(changed());
    assert!(session.sync(FRESH, &mut local).is_err());
    for (field, value) in [
        ("size", json!(0)),
        ("size", json!(envelope::MAX_BYTES + 1)),
        ("path", json!("other")),
        ("type", json!("symlink")),
        ("encoding", json!("raw")),
        ("sha", json!("abc")),
        ("sha", json!("A".repeat(40))),
    ] {
        let mut malformed = file(&bytes);
        malformed[field] = value;
        site.server().once("GET", STATE, reply(200, malformed));
        assert!(session.sync(FRESH, &mut local).is_err());
    }
    site.server().once("GET", STATE, reply(404, json!({})));
    site.server().once("GET", ROOT, reply(404, json!({})));
    assert_eq!(
        session.sync(FRESH, &mut local).unwrap_err(),
        ACCESS_REQUIRED
    );
    site.server().once("GET", STATE, reply(404, json!({})));
    assert_eq!(
        session.sync(FRESH, &mut local).unwrap_err(),
        "同步文件存在但暂时无法读取。"
    );
    site.server().once("GET", STATE, reply(404, json!({})));
    site.server()
        .once("GET", ROOT, reply(200, json!({"entries":[{}]})));
    assert!(session.sync(FRESH, &mut local).is_err());
    assert_eq!(site.server().writes, 1);
    assert_eq!(local.applied, 0);
}

#[test]
fn retries_combine_all_seen_revisions_and_stop_after_four_conflicts() {
    let site = Site::default();
    let mut desktop = site.connected(&Memory::default());
    desktop.sync(FRESH, &mut Local::new(initial())).unwrap();
    let key = desktop.recovery_key().unwrap();
    let workspace = site.server().workspace();
    let mut reminder = initial();
    reminder["clock"] = json!(3);
    reminder["items"][0]["reminder"] = json!([3, B, 90]);
    for (status, state) in [(422, completed()), (409, reminder)] {
        let bytes = envelope::seal(&workspace, &key, &state).unwrap();
        site.server().competitions.push_back((status, bytes));
    }
    let mut local = Local::new(changed());
    desktop.sync(FRESH, &mut local).unwrap();
    assert_eq!(local.verified, 3);
    assert_eq!(local.applied, 1);
    assert_eq!(local.state["items"][0]["completion"][2][0], "DONE");
    assert_eq!(local.state["items"][0]["deadline"][2][0], NOW + 200_000);
    assert_eq!(local.state["items"][0]["reminder"][2], 90);
    assert_eq!(site.server().count("PUT", STATE), 4);
    assert_eq!(site.server().writes, 2);
    let mut next = local.state.clone();
    next["clock"] = json!(4);
    next["items"][0]["reminder"] = json!([4, A, 180]);
    let mut queued = Local::new(next);
    for _ in 0..4 {
        site.server().once("PUT", STATE, reply(409, json!({})));
    }
    assert_eq!(
        desktop.sync(FRESH, &mut queued).unwrap_err(),
        "同步文件仍在其他设备更新，稍后重试。"
    );
    assert_eq!(queued.verified, 4);
    assert_eq!(queued.applied, 0);
    assert_eq!(site.server().count("PUT", STATE), 8);
    // An unchanged SHA after 422 is a validation failure, not another race.
    site.server().once("PUT", STATE, reply(422, json!({})));
    assert!(desktop
        .sync(FRESH, &mut queued)
        .unwrap_err()
        .contains("422"));
    assert_eq!(site.server().count("PUT", STATE), 9);
    assert_eq!(site.server().writes, 2);
}

#[test]
fn conflicting_values_at_one_revision_are_not_uploaded() {
    let site = Site::default();
    let mut session = site.connected(&Memory::default());
    session.sync(FRESH, &mut Local::new(initial())).unwrap();
    let mut conflict = initial();
    conflict["items"][0]["summary"][2][1] = json!("冲突标题");
    let mut local = Local::new(conflict);
    assert_eq!(
        session.sync(FRESH, &mut local).unwrap_err(),
        "同步版本冲突，已有数据保留。"
    );
    assert_eq!(site.server().writes, 1);
    assert_eq!(local.verified, 0);
    assert_eq!(local.applied, 0);
}

#[test]
fn initial_device_race_requires_the_winners_key() {
    let site = Site::default();
    let mut first = site.connected(&Memory::default());
    let mut second = site.connected(&Memory::default());
    let key = first.recovery_key().unwrap();
    assert!(second.recovery_key().unwrap() != key);
    first.sync(FRESH, &mut Local::new(initial())).unwrap();
    let mut local = Local::new(empty());
    assert_eq!(second.sync(FRESH, &mut local).unwrap_err(), KEY_MISMATCH);
    assert_eq!(local.applied, 0);
    assert_eq!(site.server().writes, 1);
    second.restore_key(&key).unwrap();
    second.sync(FRESH, &mut local).unwrap();
    assert_eq!(local.applied, 1);
    assert!(easyddl_syncstate::same_revision(&local.state, &initial()).unwrap());
    assert_eq!(site.server().writes, 1);
}

#[test]
fn latest_writer_checks_and_cancellation_guard_both_upload_and_success() {
    let site = Site::default();
    let mut session = site.connected(&Memory::default());
    let mut local = Local::new(initial());
    let cancelled = Arc::new(AtomicBool::new(false));
    local.cancel_on_verify = Some(cancelled.clone());
    assert_eq!(session.sync(&cancelled, &mut local).unwrap_err(), CANCELLED);
    assert_eq!(site.server().writes, 0);
    assert_eq!(session.sync(&cancelled, &mut local).unwrap_err(), CANCELLED);
    assert_eq!(local.prepared, 1);
    local.cancel_on_verify = None;
    local.reject_verify = true;
    assert_eq!(session.sync(FRESH, &mut local).unwrap_err(), "verify");
    assert_eq!(site.server().writes, 0);
    local.reject_verify = false;
    local.reject_apply = true;
    assert_eq!(session.sync(FRESH, &mut local).unwrap_err(), "apply");
    assert_eq!(site.server().writes, 1);
    assert_eq!(session.status().unwrap().last_success, 0);
    local.reject_verify = true;
    assert_eq!(session.sync(FRESH, &mut local).unwrap_err(), "verify");
    local.reject_verify = false;
    local.reject_apply = false;
    let status = session.sync(FRESH, &mut local).unwrap();
    assert!(status.has_synced());
    assert_eq!(local.applied, 1);
    assert_eq!(site.server().writes, 1);
}
