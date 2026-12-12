use super::service::*;
use crate::session::Vault;
use crate::transport::{Reply, Request, Transport, DEVICE, TOKEN};
use crate::{envelope, DesktopSync, Failure, Phase, ACCESS_REQUIRED, CANCELLED, KEY_MISMATCH};
use serde_json::json;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;
use zeroize::Zeroizing;

#[test]
fn device_polling_backs_off_and_refresh_is_durable_before_inbox_io() {
    let site = Site::default();
    let vault = Memory::default();
    assert_eq!(site.session(&vault).status().unwrap().phase, Phase::SignIn);
    {
        let mut service = site.server();
        service.queue("POST", TOKEN, Err(Failure::Network));
        service.once(
            "POST",
            TOKEN,
            reply(200, json!({"error":"authorization_pending"})),
        );
        service.once(
            "POST",
            TOKEN,
            reply(200, json!({"error":"slow_down","interval":12})),
        );
        service.queue("POST", TOKEN, Err(Failure::Network));
    }
    let mut desktop = site.connected(&vault);
    {
        let service = site.server();
        assert_eq!(service.starts, 1);
        assert_eq!(
            service.poll_times,
            [5000, 15000, 20000, 32000, 56000].map(|v| NOW + v)
        );
        assert_eq!(service.count("POST", "/user/repos"), 1);
    }
    let saved = vault.snapshot();
    assert_eq!(saved["version"], 1);
    assert_eq!(saved["lastSuccess"], 0);
    assert_eq!(saved["authorization"]["client"], APP);
    assert!(saved["authorization"]["access"] == credential('a')["access_token"]);
    assert!(saved["authorization"]["refresh"] == credential('a')["refresh_token"]);
    assert!(saved.get("repositoryCheckPending").is_none());
    assert_eq!(saved["repository"]["account"], 23);
    assert_eq!(saved["repository"]["id"], 8271);
    assert_eq!(saved["repository"]["name"], "EasyDDL-sync");
    let mut local = Local::new(initial());
    let success = desktop.sync(FRESH, &mut local).unwrap();
    assert!(success.has_synced());
    assert_eq!(success.last_success, NOW + 56_000);
    site.server().now = saved["authorization"]["expires"].as_i64().unwrap() - 120_000;
    let mut reopened = site.session(&vault);
    local.reject_prepare = true;
    assert_eq!(reopened.sync(FRESH, &mut local).unwrap_err(), "prepare");
    assert_eq!(site.server().rotations, 1);
    assert!(vault.snapshot()["authorization"]["refresh"] == credential('b')["refresh_token"]);
    assert_eq!(
        reopened.status().unwrap().last_success,
        success.last_success
    );
    local.reject_prepare = false;
    reopened.sync(FRESH, &mut local).unwrap();
    assert_eq!(site.server().rotations, 1);
    assert_eq!(site.server().writes, 1);
}

#[test]
fn invalid_or_cancelled_challenge_cannot_authorize() {
    for (field, value) in [
        ("user_code", json!("xxxx-yyyy")),
        ("device_code", json!("short")),
        ("verification_uri", json!("https://example.invalid/login")),
        ("expires_in", json!(3601)),
        ("interval", json!(61)),
        ("interval", json!(0)),
    ] {
        let site = Site::default();
        let mut malformed = challenge();
        malformed[field] = value;
        site.server().once("POST", DEVICE, reply(200, malformed));
        let mut session = site.session(&Memory::default());
        assert!(session
            .connect(FRESH, |_| panic!("invalid code was shown"))
            .is_err());
        assert_eq!(site.server().count("POST", TOKEN), 0);
        assert_eq!(session.status().unwrap().phase, Phase::SignIn);
    }
    let site = Site::default();
    let mut session = site.session(&Memory::default());
    let flag = AtomicBool::new(true);
    assert_eq!(session.connect(&flag, |_| {}).unwrap_err(), CANCELLED);
    assert_eq!(site.server().starts, 0);
    flag.store(false, Ordering::Release);
    assert_eq!(
        session
            .connect(&flag, |_| flag.store(true, Ordering::Release))
            .unwrap_err(),
        CANCELLED
    );
    assert_eq!(site.server().count("POST", TOKEN), 0);
    site.server().once(
        "POST",
        DEVICE,
        redirect("https://github.com/login/device/code"),
    );
    assert!(session.connect(FRESH, |_| {}).is_err());
    assert_eq!(site.server().count("POST", TOKEN), 0);
    for (field, value) in [
        ("access_token", json!("not-an-app-token")),
        ("refresh_token", json!("wrong-refresh-token")),
        ("token_type", json!("basic")),
        ("expires_in", json!(90000)),
        ("refresh_token_expires_in", json!(100)),
    ] {
        let mut malformed = credential('a');
        malformed[field] = value;
        site.server().once("POST", TOKEN, reply(200, malformed));
        assert!(session.connect(FRESH, |_| {}).is_err());
        assert_eq!(session.status().unwrap().phase, Phase::SignIn);
    }
    site.server()
        .once("POST", TOKEN, reply(400, json!({"error":"access_denied"})));
    assert_eq!(
        session.connect(FRESH, |_| {}).unwrap_err(),
        "GitHub 授权已取消。"
    );
    let mut short = challenge();
    short["expires_in"] = json!(5);
    site.server().once("POST", DEVICE, reply(200, short));
    assert_eq!(
        session.connect(FRESH, |_| {}).unwrap_err(),
        "GitHub 验证码已失效，请重新连接。"
    );
    assert_eq!(site.server().count("GET", "/user"), 0);
}

#[test]
fn disconnect_changed_client_and_expiry_preserve_the_private_binding_and_key() {
    let site = Site::default();
    let vault = Memory::default();
    let mut session = site.connected(&vault);
    let key = session.recovery_key().unwrap();
    let binding = vault.snapshot()["repository"].clone();
    session.sync(FRESH, &mut Local::new(initial())).unwrap();
    let status = session.disconnect().unwrap();
    assert!(status.has_recovery_key && !status.has_synced());
    assert_eq!(status.phase, Phase::SignIn);
    assert_eq!(status.label(), "同步已断开");
    assert!(vault.snapshot().get("authorization").is_none());
    assert_eq!(vault.snapshot()["repository"], binding);
    let mut local = Local::new(empty());
    assert!(session.sync(FRESH, &mut local).is_err());
    assert_eq!(local.prepared, 0);
    site.server().account += 1;
    assert_eq!(
        session.connect(FRESH, |_| {}).unwrap_err(),
        "请使用原来绑定的 GitHub 账号。"
    );
    assert_eq!(session.status().unwrap().phase, Phase::SignIn);
    assert!(session.recovery_key().unwrap() == key);
    site.server().account -= 1;
    session.connect(FRESH, |_| {}).unwrap();
    let mut saved = vault.snapshot();
    saved["authorization"]["client"] = json!("another-app");
    vault.set(saved.to_string());
    assert_eq!(session.status().unwrap().phase, Phase::SignIn);
    session.connect(FRESH, |_| {}).unwrap();
    site.server().now = vault.snapshot()["authorization"]["expires"]
        .as_i64()
        .unwrap();
    site.server().once(
        "POST",
        TOKEN,
        reply(400, json!({"error":"bad_refresh_token"})),
    );
    assert!(session.sync(FRESH, &mut local).is_err());
    assert_eq!(session.status().unwrap().phase, Phase::SignIn);
    assert!(session.recovery_key().unwrap() == key);
    session.connect(FRESH, |_| {}).unwrap();
    site.server().now = vault.snapshot()["authorization"]["refreshExpires"]
        .as_i64()
        .unwrap();
    assert!(session.sync(FRESH, &mut local).is_err());
    assert_eq!(site.server().rotations, 1);
    assert_eq!(session.status().unwrap().phase, Phase::SignIn);
    assert_eq!(vault.snapshot()["repository"], binding);
    assert_eq!(site.server().writes, 1);
}

#[test]
fn malformed_local_settings_fail_closed() {
    let site = Site::default();
    let vault = Memory::default();
    let mut session = site.connected(&vault);
    let original = vault.snapshot();
    for (field, value) in [
        ("version", json!(2)),
        ("lastSuccess", json!(-1)),
        ("authorization", json!({"client":APP})),
        ("repository", json!({})),
    ] {
        let mut invalid = original.clone();
        invalid[field] = value;
        vault.set(invalid.to_string());
        assert!(session.status().is_err());
        assert!(session.disconnect().is_err());
        assert!(vault.snapshot() == invalid);
    }
    for name in [".", "..", "../other", "repo/other", "bad?name"] {
        let mut invalid = original.clone();
        invalid["repository"]["name"] = json!(name);
        vault.set(invalid.to_string());
        assert!(session.status().is_err());
    }
    vault.set("not JSON".to_owned());
    assert_eq!(session.status().unwrap_err(), "无法读取本机的同步设置。");
}

#[test]
fn only_a_complete_installation_list_enables_the_install_prompt() {
    let site = Site::default();
    let vault = Memory::default();
    {
        let mut service = site.server();
        service.once("POST", "/user/repos", denied());
        service.once("GET", INSTALLATIONS, missing());
    }
    let mut desktop = site.session(&vault);
    assert!(desktop.connect(FRESH, |_| {}).is_err());
    let wait = desktop.status().unwrap();
    assert_eq!(wait.phase, Phase::InstallApp);
    assert!(!wait.has_recovery_key && !wait.repository_check_pending);
    let mut reopened = site.session(&vault);
    assert_eq!(reopened.status().unwrap(), wait);
    let mut inbox = Local::new(initial());
    assert!(reopened.sync(FRESH, &mut inbox).is_err());
    assert_eq!(inbox.prepared, 0);
    for response in [
        json!({"total_count":26,"installations":[]}),
        json!({"total_count":1,"installations":[{"account":{"id":23}}]}),
        json!({"total_count":1,"installations":[{"account":{"id":0}}]}),
    ] {
        {
            let mut service = site.server();
            service.once("POST", "/user/repos", denied());
            service.once("GET", INSTALLATIONS, reply(200, response));
        }
        assert_eq!(reopened.finish_setup().unwrap_err(), ACCESS_REQUIRED);
        assert_eq!(reopened.status().unwrap().phase, Phase::FinishSetup);
        assert!(site.server().repo.is_none());
    }
    assert_eq!(reopened.finish_setup().unwrap().phase, Phase::Connected);
    assert_eq!(site.server().starts, 1);
    assert_eq!(site.server().writes, 0);
}

#[test]
fn interrupted_provisioning_checkpoints_before_probing_and_never_regenerates_a_known_key() {
    let site = Site::default();
    let vault = Memory::default();
    site.server().once("GET", STATE, reply(503, json!({})));
    let mut session = site.session(&vault);
    assert!(session.connect(FRESH, |_| {}).is_err());
    let pending = session.status().unwrap();
    assert!(pending.repository_check_pending && !pending.has_recovery_key);
    assert_eq!(pending.phase, Phase::FinishSetup);
    assert_eq!(vault.snapshot()["repository"]["id"], 8271);
    assert_eq!(site.server().writes, 0);
    let mut resumed = site.session(&vault);
    assert!(resumed.restore_key("unverified").is_err());
    site.server().once("GET", ROOT, reply(404, json!({})));
    assert_eq!(resumed.finish_setup().unwrap_err(), ACCESS_REQUIRED);
    let unavailable = resumed.status().unwrap();
    assert!(unavailable.repository_check_pending && unavailable.repository_access_required);
    let mut other = site.connected(&Memory::default());
    other.sync(FRESH, &mut Local::new(initial())).unwrap();
    let ready = resumed.finish_setup().unwrap();
    assert_eq!(ready.phase, Phase::RecoveryKey);
    assert!(!ready.repository_access_required && !ready.repository_check_pending);
    let original = site.server().file.take();
    assert_eq!(resumed.finish_setup().unwrap().phase, Phase::RecoveryKey);
    site.server().file = original;
    resumed.restore_key(&other.recovery_key().unwrap()).unwrap();
    let mut restored = Local::new(empty());
    resumed.sync(FRESH, &mut restored).unwrap();
    assert!(easyddl_syncstate::same_revision(&restored.state, &initial()).unwrap());
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert_eq!(site.server().writes, 1);
}

#[test]
fn reinstallation_resumes_existing_workspace_and_queued_edits() {
    let site = Site::default();
    let vault = Memory::default();
    let mut first = site.connected(&vault);
    let old = first.sync(FRESH, &mut Local::new(initial())).unwrap();
    let key = first.recovery_key().unwrap();
    let mut second = site.session(&Memory::default());
    assert_eq!(
        second.connect(FRESH, |_| {}).unwrap().phase,
        Phase::RecoveryKey
    );
    assert_eq!(
        second
            .restore_key(&envelope::new_recovery_key().unwrap())
            .unwrap_err(),
        KEY_MISMATCH
    );
    assert!(!second.status().unwrap().has_recovery_key);
    site.server().once("GET", STATE, denied());
    assert_eq!(second.restore_key(&key).unwrap_err(), ACCESS_REQUIRED);
    assert!(second.status().unwrap().repository_access_required);
    for _ in 0..2 {
        let mut service = site.server();
        service.once("GET", REPO, denied());
        service.once("GET", INSTALLATIONS, missing());
    }
    let mut queued = Local::new(changed());
    assert!(first.sync(FRESH, &mut queued).is_err());
    assert!(second.restore_key(&key).is_err());
    let mut resumed = site.session(&vault);
    assert_eq!(resumed.status().unwrap().phase, Phase::InstallApp);
    assert_eq!(resumed.status().unwrap().last_success, old.last_success);
    assert!(resumed.recovery_key().unwrap() == key);
    assert_eq!(second.status().unwrap().phase, Phase::InstallApp);
    assert!(resumed.sync(FRESH, &mut queued).is_err());
    assert_eq!(queued.prepared, 1);
    assert_eq!(queued.applied, 0);
    assert_eq!(site.server().writes, 1);
    assert_eq!(resumed.finish_setup().unwrap().phase, Phase::Connected);
    assert_eq!(second.finish_setup().unwrap().phase, Phase::RecoveryKey);
    resumed.sync(FRESH, &mut queued).unwrap();
    second.restore_key(&format!(" {key}\n")).unwrap();
    let mut restored = Local::new(empty());
    second.sync(FRESH, &mut restored).unwrap();
    assert!(easyddl_syncstate::same_revision(&restored.state, &changed()).unwrap());
    assert_eq!(site.server().writes, 2);
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert!(!second.status().unwrap().repository_access_required);
}

#[test]
fn permission_repair_preserves_last_success_and_does_not_treat_rate_limits_as_denial() {
    let site = Site::default();
    let vault = Memory::default();
    let mut session = site.connected(&vault);
    let old = session.sync(FRESH, &mut Local::new(initial())).unwrap();
    let mut queued = Local::new(changed());
    site.server().now += 1;
    site.server().once(
        "PUT",
        STATE,
        reply(403, json!({"message":"secondary rate limit"})),
    );
    assert_ne!(
        session.sync(FRESH, &mut queued).unwrap_err(),
        ACCESS_REQUIRED
    );
    assert_eq!(session.status().unwrap(), old);
    site.server().once("PUT", STATE, denied());
    assert_eq!(
        session.sync(FRESH, &mut queued).unwrap_err(),
        ACCESS_REQUIRED
    );
    let mut reopened = site.session(&vault);
    let denied = reopened.status().unwrap();
    assert!(denied.repository_access_required);
    assert_eq!(denied.phase, Phase::Connected);
    assert_eq!(denied.last_success, old.last_success);
    {
        let mut service = site.server();
        service.once("GET", REPO, reply(404, json!({})));
        service.once("GET", LIST, reply(200, json!([])));
    }
    assert_eq!(
        reopened.sync(FRESH, &mut queued).unwrap_err(),
        ACCESS_REQUIRED
    );
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert_eq!(site.server().writes, 1);
    let success = reopened.sync(FRESH, &mut queued).unwrap();
    assert_eq!(success.last_success, old.last_success + 1);
    assert!(!success.repository_access_required);
    assert_eq!(site.server().writes, 2);
    site.server().once("GET", "/user", reply(401, json!({})));
    assert!(reopened.sync(FRESH, &mut queued).is_err());
    assert_eq!(reopened.status().unwrap().phase, Phase::SignIn);
    assert!(reopened.status().unwrap().has_recovery_key);
}

struct InterruptedVault {
    saved: Memory,
    attempt: AtomicUsize,
    fail_at: usize,
}

impl Vault for InterruptedVault {
    fn read(&self) -> Result<Zeroizing<String>, String> {
        self.saved.read()
    }

    fn write(&self, data: &str) -> Result<(), String> {
        if self.attempt.fetch_add(1, Ordering::Relaxed) + 1 == self.fail_at {
            return Err("interrupted write".into());
        }
        self.saved.write(data)
    }
}

fn interrupted(site: &Site, saved: &Memory, fail_at: usize) -> DesktopSync {
    DesktopSync::with_services(
        APP,
        Box::new(site.clone()),
        Box::new(InterruptedVault {
            saved: saved.clone(),
            attempt: AtomicUsize::new(0),
            fail_at,
        }),
        Box::new(site.clone()),
    )
}

#[test]
fn interrupted_local_writes_do_not_duplicate_a_repository_or_acknowledge_an_unsaved_success() {
    let site = Site::default();
    let saved = Memory::default();
    let mut session = interrupted(&site, &saved, 2);
    assert_eq!(
        session.connect(FRESH, |_| {}).unwrap_err(),
        "interrupted write"
    );
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert_eq!(site.server().count("GET", STATE), 0);
    assert_eq!(session.status().unwrap().phase, Phase::FinishSetup);
    let mut resumed = site.session(&saved);
    resumed.finish_setup().unwrap();
    assert_eq!(site.server().count("POST", "/user/repos"), 1);

    let mut session = interrupted(&site, &saved, 1);
    let mut local = Local::new(initial());
    assert_eq!(
        session.sync(FRESH, &mut local).unwrap_err(),
        "interrupted write"
    );
    assert_eq!(local.applied, 1);
    assert_eq!(site.server().writes, 1);
    assert_eq!(session.status().unwrap().last_success, 0);
    assert!(session.sync(FRESH, &mut local).unwrap().has_synced());
    assert_eq!(site.server().writes, 1);

    let mut session = interrupted(&site, &saved, 1);
    site.server().now = saved.snapshot()["authorization"]["expires"]
        .as_i64()
        .unwrap();
    let prepared = local.prepared;
    assert_eq!(
        session.sync(FRESH, &mut local).unwrap_err(),
        "interrupted write"
    );
    assert_eq!(local.prepared, prepared);
    assert_eq!(site.server().rotations, 1);
}

#[test]
fn error_responses_are_bounded_and_never_echo_untrusted_text() {
    let site = Site::default();
    let mut session = site.session(&Memory::default());
    let mut malformed = credential('a');
    malformed["error"] = json!("");
    site.server().once("POST", TOKEN, reply(400, malformed));
    assert!(session.connect(FRESH, |_| {}).is_err());
    assert_eq!(site.server().count("GET", "/user"), 0);
    site.server().once(
        "POST",
        DEVICE,
        reply(200, json!({"large":"x".repeat(16384)})),
    );
    assert_eq!(
        session.connect(FRESH, |_| {}).unwrap_err(),
        "GitHub 授权响应过大。"
    );
    site.server().once(
        "POST",
        TOKEN,
        reply(400, json!({"error":"opaque-value-from-server"})),
    );
    assert!(!session
        .connect(FRESH, |_| {})
        .unwrap_err()
        .contains("opaque-value"));
    site.server().once(
        "GET",
        "/user",
        reply(200, json!({"large":"x".repeat(96*1024)})),
    );
    assert_eq!(
        session.connect(FRESH, |_| {}).unwrap_err(),
        "GitHub 同步响应超出大小限制。"
    );
    assert_eq!(session.status().unwrap().phase, Phase::SignIn);
    assert_eq!(site.server().count("POST", "/user/repos"), 0);
}

#[test]
fn cancelled_setup_or_restore_does_not_refresh_credentials_or_start_requests() {
    let site = Site::default();
    let vault = Memory::default();
    let mut session = site.connected(&vault);
    let previous = vault.snapshot();
    site.server().now = previous["authorization"]["expires"].as_i64().unwrap();
    let calls = site.server().count("GET", "/user");
    let cancelled = AtomicBool::new(true);
    assert_eq!(
        session.finish_setup_cancelled(&cancelled).unwrap_err(),
        CANCELLED
    );
    assert_eq!(
        session
            .restore_key_cancelled("unused", &cancelled)
            .unwrap_err(),
        CANCELLED
    );
    assert_eq!(site.server().rotations, 0);
    assert_eq!(site.server().count("GET", "/user"), calls);
    assert!(vault.snapshot() == previous);
}

struct CancelAfter {
    site: Site,
    path: &'static str,
    flag: Arc<AtomicBool>,
}

impl Transport for CancelAfter {
    fn send(&self, request: Request<'_>) -> crate::SyncResult<Reply> {
        let should_stop = request.url.path() == self.path && request.url.query().is_none();
        let response = self.site.send(request);
        if should_stop {
            self.flag.store(true, Ordering::Release);
        }
        response
    }
}

#[test]
fn cancellation_during_creation_keeps_the_binding_but_during_restore_does_not_change_the_key() {
    let site = Site::default();
    let first = Memory::default();
    let flag = Arc::new(AtomicBool::new(false));
    let interrupted = |saved: &Memory, path| {
        DesktopSync::with_services(
            APP,
            Box::new(CancelAfter {
                site: site.clone(),
                path,
                flag: flag.clone(),
            }),
            Box::new(saved.clone()),
            Box::new(site.clone()),
        )
    };
    let mut creating = interrupted(&first, "/user/repos");
    assert_eq!(creating.connect(&flag, |_| {}).unwrap_err(), CANCELLED);
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert_eq!(site.server().count("GET", STATE), 0);
    assert!(creating.status().unwrap().repository_check_pending);

    let mut ready = site.session(&first);
    ready.finish_setup().unwrap();
    ready.sync(FRESH, &mut Local::new(initial())).unwrap();
    let key = ready.recovery_key().unwrap();
    let second = Memory::default();
    let mut other = site.session(&second);
    assert_eq!(
        other.connect(FRESH, |_| {}).unwrap().phase,
        Phase::RecoveryKey
    );
    flag.store(false, Ordering::Release);
    let mut recovering = interrupted(&second, STATE);
    assert_eq!(
        recovering.restore_key_cancelled(&key, &flag).unwrap_err(),
        CANCELLED
    );
    assert!(!other.status().unwrap().has_recovery_key);
    assert_eq!(other.restore_key(&key).unwrap().phase, Phase::Connected);
    assert_eq!(site.server().count("POST", "/user/repos"), 1);
    assert_eq!(site.server().writes, 1);
}
