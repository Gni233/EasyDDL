//! GitHub App device login and encrypted Android-compatible workspace exchange.
//! Run a single DesktopSync on a worker. Inbox callbacks marshal to the local writer.

#![forbid(unsafe_code)]

mod auth;
pub mod envelope;
mod exchange;
mod github;
mod session;
mod transport;

use chrono::{DateTime, Local, Utc};
use serde_json::Value;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

pub use auth::{install_page, VERIFY};
pub use session::DesktopSync;

pub const INTERVAL_MS: i64 = 300_000;
const START_DELAY_MS: i64 = 5_000;
pub const KEY_MISMATCH: &str = "无法验证同步数据，请核对恢复密钥。";
pub const ACCESS_REQUIRED: &str =
    "暂时无法访问同步仓库，请检查仓库状态和EasyDDL的 GitHub 仓库授权。";
pub const CANCELLED: &str = "已取消同步。";

/// The writer must prepare and commit against the latest inbox, even when the
/// user makes local edits while a request or conflict retry is in flight.
pub trait Inbox {
    fn prepare(&mut self, workspace: &str) -> Result<Value, String>;
    fn verify(&mut self, workspace: &str, incoming: &Value) -> Result<(), String>;
    fn apply(&mut self, workspace: &str, incoming: &Value) -> Result<(), String>;
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    SignIn,
    InstallApp,
    FinishSetup,
    RecoveryKey,
    Connected,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Status {
    pub phase: Phase,
    pub last_success: i64,
    pub has_recovery_key: bool,
    pub repository_access_required: bool,
    pub repository_check_pending: bool,
}

impl Status {
    pub fn has_synced(self) -> bool {
        self.phase == Phase::Connected && self.last_success > 0
    }

    pub fn label(self) -> String {
        match self.phase {
            Phase::SignIn if self.has_recovery_key => "同步已断开".into(),
            Phase::SignIn => "使用 GitHub 私有仓库加密同步事项".into(),
            Phase::InstallApp if self.last_success == 0 => "GitHub 已登录 · 待安装同步应用".into(),
            Phase::InstallApp => "同步暂停 · 待重新安装同步应用".into(),
            Phase::FinishSetup => "GitHub 已登录，等待仓库连接".into(),
            Phase::RecoveryKey => "输入另一台设备的恢复密钥".into(),
            Phase::Connected => DateTime::from_timestamp_millis(self.last_success)
                .filter(|_| self.has_synced())
                .map(|time| {
                    time.with_timezone(&Local)
                        .format("上次同步 · %-m 月 %-d 日 %H:%M")
                        .to_string()
                })
                .unwrap_or_else(|| "已连接 · 等待首次同步".into()),
        }
    }
}

pub fn first_delay(status: Status, now: i64, resuming: bool) -> i64 {
    if !resuming || !status.has_synced() || status.last_success > now {
        return START_DELAY_MS;
    }
    START_DELAY_MS.max(INTERVAL_MS - (now - status.last_success))
}

/// -1 keeps the app awake during setup, i64::MAX indicates no sync wakeup.
pub fn standby_check(status: Option<Status>, scheduled: i64) -> i64 {
    match status {
        Some(s) if s.repository_check_pending || s.repository_access_required => -1,
        Some(s) if s.phase == Phase::SignIn => i64::MAX,
        Some(s) if s.has_synced() && scheduled > 0 => scheduled,
        _ => -1,
    }
}

/// Only typed errors trigger credential or repository state transitions.
/// API responses, URLs, tokens and raw IO errors never become display messages.
#[derive(Debug, PartialEq, Eq)]
enum Failure {
    SignIn,
    Install,
    Access,
    Network,
    Cancelled,
    Message(String),
}

impl From<&str> for Failure {
    fn from(message: &str) -> Self {
        Self::Message(message.into())
    }
}

impl From<String> for Failure {
    fn from(message: String) -> Self {
        Self::Message(message)
    }
}

impl From<Failure> for String {
    fn from(failure: Failure) -> Self {
        match failure {
            Failure::SignIn => "GitHub 授权已失效，请重新连接。".into(),
            Failure::Install => "安装后返回EasyDDL继续连接。".into(),
            Failure::Access => ACCESS_REQUIRED.into(),
            Failure::Network => "暂时无法完成同步，请检查网络后重试。".into(),
            Failure::Cancelled => CANCELLED.into(),
            Failure::Message(message) => message,
        }
    }
}

type SyncResult<T> = Result<T, Failure>;

fn check(cancelled: &AtomicBool) -> SyncResult<()> {
    if cancelled.load(Ordering::Acquire) {
        return Err(Failure::Cancelled);
    }
    Ok(())
}

trait Clock: Send + Sync {
    fn now(&self) -> i64;
    fn pause(&self, millis: i64, cancelled: &AtomicBool) -> SyncResult<()>;
}

struct WallClock;

impl Clock for WallClock {
    fn now(&self) -> i64 {
        Utc::now().timestamp_millis()
    }

    fn pause(&self, mut millis: i64, cancelled: &AtomicBool) -> SyncResult<()> {
        while millis > 0 {
            check(cancelled)?;
            let step = millis.min(100);
            std::thread::sleep(Duration::from_millis(step as u64));
            millis -= step;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests;
