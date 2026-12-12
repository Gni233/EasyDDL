use crate::auth::{App, Authorization, Token};
use crate::github::{Binding, GitHub};
use crate::transport::{Https, Transport};
use crate::{check, envelope, Clock, Failure, Inbox, Phase, Status, SyncResult, WallClock};
use serde::{Deserialize, Serialize};
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use zeroize::Zeroizing;

const BAD_SETTINGS: &str = "无法读取本机的同步设置。";
const SAVE_FAILED: &str = "无法保存本机的同步设置。";
const REFRESH_MARGIN: i64 = 120_000;
static NEVER_CANCEL: AtomicBool = AtomicBool::new(false);

pub(super) trait Vault: Send + Sync {
    fn read(&self) -> Result<Zeroizing<String>, String>;
    fn write(&self, data: &str) -> Result<(), String>;
}

struct ProtectedSettings(PathBuf);

impl Vault for ProtectedSettings {
    fn read(&self) -> Result<Zeroizing<String>, String> {
        easyddl_osbridge::read_key(&self.0)
            .map(Zeroizing::new)
            .map_err(|_| "Windows 暂时无法读取同步设置。".into())
    }

    fn write(&self, data: &str) -> Result<(), String> {
        easyddl_osbridge::write_key(&self.0, data)
            .map_err(|_| "Windows 暂时无法保存同步设置。".into())
    }
}

fn absent(value: &bool) -> bool {
    !value
}

/// Exactly the v1 JSON stored by GitHubSyncSession. Keep the binding and
/// recovery key when access expires or the user disconnects this device.
#[derive(Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Saved {
    version: i32,
    last_success: i64,
    #[serde(skip_serializing_if = "Option::is_none")]
    authorization: Option<Token>,
    #[serde(skip_serializing_if = "Option::is_none")]
    repository: Option<Binding>,
    #[serde(skip_serializing_if = "Option::is_none")]
    key: Option<Zeroizing<String>>,
    #[serde(default, skip_serializing_if = "absent")]
    repository_access_required: bool,
    #[serde(default, skip_serializing_if = "absent")]
    repository_check_pending: bool,
    #[serde(default, skip_serializing_if = "absent")]
    app_installation_required: bool,
}

impl Saved {
    fn decode(text: &str, client: &str) -> SyncResult<Self> {
        if text.is_empty() {
            return Ok(Self {
                version: 1,
                ..Self::default()
            });
        }
        let mut saved: Self = serde_json::from_str(text).map_err(|_| BAD_SETTINGS)?;
        if saved.version != 1
            || saved.last_success < 0
            || saved.repository.as_ref().is_some_and(|repo| !repo.valid())
        {
            return Err(BAD_SETTINGS.into());
        }
        if let Some(token) = &saved.authorization {
            if token.client != client {
                saved.authorization = None;
            } else if !token.valid() {
                return Err(BAD_SETTINGS.into());
            }
        }
        saved.repository_access_required &= saved.repository.is_some();
        saved.repository_check_pending &= saved.repository.is_some() && saved.key.is_none();
        Ok(saved)
    }

    fn status(&self) -> Status {
        let phase = if self.authorization.is_none() {
            Phase::SignIn
        } else if self.app_installation_required {
            Phase::InstallApp
        } else if self.repository.is_none() || self.repository_check_pending {
            Phase::FinishSetup
        } else if self.key.is_none() {
            Phase::RecoveryKey
        } else {
            Phase::Connected
        };
        let checks_enabled = self.authorization.is_some() && !self.app_installation_required;
        Status {
            phase,
            last_success: self.last_success,
            has_recovery_key: self.key.is_some(),
            repository_access_required: checks_enabled && self.repository_access_required,
            repository_check_pending: checks_enabled && self.repository_check_pending,
        }
    }
}

/// One blocking session per desktop writer. Every operation reopens the vault.
/// No refresh credentials or recovery key are retained in a sleeping worker.
pub struct DesktopSync {
    client: &'static str,
    transport: Box<dyn Transport>,
    vault: Box<dyn Vault>,
    clock: Box<dyn Clock>,
}

impl DesktopSync {
    pub fn new(directory: &Path) -> Result<Self, String> {
        let app = App::configured()?;
        Ok(Self::with_services(
            app.client,
            Box::new(Https::new()),
            Box::new(ProtectedSettings(directory.join("github-sync.dpapi"))),
            Box::new(WallClock),
        ))
    }

    pub(super) fn with_services(
        client: &'static str,
        transport: Box<dyn Transport>,
        vault: Box<dyn Vault>,
        clock: Box<dyn Clock>,
    ) -> Self {
        Self {
            client,
            transport,
            vault,
            clock,
        }
    }

    fn authorization(&self) -> Authorization<'_> {
        Authorization {
            client: self.client,
            clock: &*self.clock,
            transport: &*self.transport,
        }
    }

    fn github<'a>(&'a self, token: &'a Token, cancelled: &'a AtomicBool) -> GitHub<'a> {
        GitHub {
            token: &token.access,
            transport: &*self.transport,
            cancelled,
        }
    }

    fn read(&self) -> SyncResult<Saved> {
        Saved::decode(&self.vault.read()?, self.client)
    }

    fn write(&self, saved: &Saved) -> SyncResult<()> {
        // The legacy vault accepts 2048 UTF-16 units. A single buffer avoids
        // leaving old allocations behind when serializing the two credentials.
        let mut text = Zeroizing::new(Vec::with_capacity(2048));
        serde_json::to_writer(&mut *text, saved).map_err(|_| SAVE_FAILED)?;
        self.vault
            .write(std::str::from_utf8(&text).map_err(|_| SAVE_FAILED)?)?;
        Ok(())
    }

    pub fn status(&self) -> Result<Status, String> {
        Ok(self.read()?.status())
    }

    pub fn recovery_key(&self) -> Result<String, String> {
        self.read()?
            .key
            .map(|key| key.as_str().to_owned())
            .ok_or_else(|| "本机还没有恢复密钥。".into())
    }

    pub fn disconnect(&mut self) -> Result<Status, String> {
        let mut saved = self.read()?;
        saved.authorization = None;
        self.write(&saved)?;
        Ok(saved.status())
    }

    /// Called only after explicit sign-in. The callback receives the user-facing
    /// code. The opaque device code remains in the worker and is submitted by POST.
    pub fn connect(
        &mut self,
        cancelled: &AtomicBool,
        on_code: impl FnMut(&str),
    ) -> Result<Status, String> {
        let token = self.authorization().login(cancelled, on_code)?;
        let mut saved = self.read()?;
        self.github(&token, cancelled)
            .check_account(saved.repository.as_ref())?;
        check(cancelled)?;
        saved.authorization = Some(token);
        saved.app_installation_required = false;
        self.write(&saved)?;
        self.finish_setup_cancelled(cancelled)
    }

    pub fn finish_setup(&mut self) -> Result<Status, String> {
        self.finish_setup_cancelled(&NEVER_CANCEL)
    }

    /// Resume provisioning on a cancellable desktop worker. Preserve any new
    /// repository binding even when cancellation races the create response.
    pub fn finish_setup_cancelled(&mut self, cancelled: &AtomicBool) -> Result<Status, String> {
        self.authorized(cancelled, |saved| {
            let token = saved.authorization.as_ref().ok_or(Failure::SignIn)?;
            let api = self.github(token, cancelled);
            let binding = api.connect(saved.repository.as_ref())?;
            if saved.repository.is_none() {
                // Checkpoint before probing content. Even a crash here must never
                // lead to a second repository or a replacement key on restart.
                saved.repository = Some(binding.clone());
                saved.key = None;
                saved.repository_access_required = false;
                saved.repository_check_pending = true;
                saved.app_installation_required = false;
                self.write(saved)?;
            }
            if saved.repository_check_pending {
                let head = api.bound_head(&binding)?;
                check(cancelled)?;
                if head.is_none() {
                    saved.key = Some(Zeroizing::new(envelope::new_recovery_key()?));
                }
                saved.repository_access_required = false;
            }
            check(cancelled)?;
            saved.repository = Some(binding);
            saved.repository_check_pending = false;
            saved.app_installation_required = false;
            Ok(())
        })
        .map_err(Into::into)
    }

    pub fn restore_key(&mut self, key: &str) -> Result<Status, String> {
        self.restore_key_cancelled(key, &NEVER_CANCEL)
    }

    pub fn restore_key_cancelled(
        &mut self,
        key: &str,
        cancelled: &AtomicBool,
    ) -> Result<Status, String> {
        self.authorized(cancelled, |saved| {
            if saved.app_installation_required {
                return Err(Failure::Install);
            }
            let token = saved.authorization.as_ref().ok_or(Failure::SignIn)?;
            let binding = saved
                .repository
                .as_ref()
                .filter(|_| !saved.repository_check_pending)
                .ok_or("请先完成 GitHub 仓库连接。")?;
            let head = self
                .github(token, cancelled)
                .bound_head(binding)?
                .ok_or("同步仓库还没有可恢复的事项。")?;
            check(cancelled)?;
            let key = key.trim();
            envelope::open(&binding.workspace.to_string(), key, &head.ciphertext)?;
            check(cancelled)?;
            saved.key = Some(Zeroizing::new(key.to_owned()));
            saved.repository_access_required = false;
            Ok(())
        })
        .map_err(Into::into)
    }

    pub fn sync(
        &mut self,
        cancelled: &AtomicBool,
        inbox: &mut impl Inbox,
    ) -> Result<Status, String> {
        self.authorized(cancelled, |saved| {
            if saved.app_installation_required {
                return Err(Failure::Install);
            }
            let token = saved.authorization.as_ref().ok_or(Failure::SignIn)?;
            let (Some(binding), Some(key)) = (&saved.repository, &saved.key) else {
                return Err("请先完成跨设备同步设置。".into());
            };
            let workspace = binding.workspace.to_string();
            let local = inbox.prepare(&workspace)?;
            let (current, incoming) = self
                .github(token, cancelled)
                .exchange(binding, key, local, inbox)?;
            check(cancelled)?;
            inbox.apply(&workspace, &incoming)?;
            saved.repository = Some(current);
            saved.repository_access_required = false;
            saved.last_success = self.clock.now();
            Ok(())
        })
        .map_err(Into::into)
    }

    fn authorized(
        &self,
        cancelled: &AtomicBool,
        operation: impl FnOnce(&mut Saved) -> SyncResult<()>,
    ) -> SyncResult<Status> {
        check(cancelled)?;
        let mut saved = self.read()?;
        let token = saved.authorization.as_ref().ok_or(Failure::SignIn)?;
        if token.expires.saturating_sub(self.clock.now()) <= REFRESH_MARGIN {
            match self.authorization().refresh(token) {
                Ok(renewed) => {
                    // Ensure a rotated refresh token is durable before any other IO.
                    saved.authorization = Some(renewed);
                    self.write(&saved)?;
                }
                Err(error) => return self.remember_failure(saved, error),
            }
        }
        check(cancelled)?;
        if let Err(error) = operation(&mut saved) {
            return self.remember_failure(saved, error);
        }
        self.write(&saved)?;
        Ok(saved.status())
    }

    fn remember_failure(&self, mut saved: Saved, error: Failure) -> SyncResult<Status> {
        match error {
            Failure::SignIn => {
                saved.authorization = None;
                self.write(&saved)?;
            }
            Failure::Install | Failure::Access => {
                let missing = error == Failure::Install;
                let denied = !missing && saved.repository.is_some();
                if saved.app_installation_required != missing
                    || saved.repository_access_required != denied
                {
                    saved.app_installation_required = missing;
                    saved.repository_access_required = denied;
                    self.write(&saved)?;
                }
            }
            _ => {}
        }
        Err(error)
    }
}
