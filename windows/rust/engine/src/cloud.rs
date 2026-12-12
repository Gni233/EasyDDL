//! The transport thread never reads a copy of the inbox from before a
//! network wait. Every phase is serialized with local edits by the actor.
use super::{Event, Input, Outbox, Sync, SyncView};
use easyddl_sync::{self as cloud, DesktopSync, Phase, Status};
use serde_json::Value;
use std::{
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc,
    },
    thread,
    time::Duration,
};

pub(crate) enum Call {
    Prepare,
    Verify(Value),
    Apply(Value),
}
pub(crate) struct Request {
    pub workspace: String,
    pub operation: Call,
    pub response: mpsc::Sender<Result<Value, String>>,
}
pub(crate) enum Update {
    Request(Request),
    Code(String),
    Done {
        state: Option<Status>,
        outcome: Result<String, String>,
        reveal: Option<String>,
        manual: bool,
    },
}
struct Remote {
    tx: mpsc::Sender<Input>,
    cancel: Arc<AtomicBool>,
}
impl Remote {
    fn call(&mut self, workspace: &str, operation: Call) -> Result<Value, String> {
        self.active()?;
        let (response, rx) = mpsc::channel();
        let request = Request {
            workspace: workspace.to_owned(),
            operation,
            response,
        };
        self.tx
            .send(Input::Cloud(Update::Request(request)))
            .map_err(|_| cloud::CANCELLED)?;
        loop {
            self.active()?;
            match rx.recv_timeout(Duration::from_millis(150)) {
                Ok(reply) => return reply,
                Err(mpsc::RecvTimeoutError::Timeout) => (),
                Err(_) => return Err(cloud::CANCELLED.into()),
            }
        }
    }
    fn active(&self) -> Result<(), String> {
        if self.cancel.load(Ordering::Acquire) {
            Err(cloud::CANCELLED.into())
        } else {
            Ok(())
        }
    }
}
impl cloud::Inbox for Remote {
    fn prepare(&mut self, workspace: &str) -> Result<Value, String> {
        self.call(workspace, Call::Prepare)
    }
    fn verify(&mut self, workspace: &str, state: &Value) -> Result<(), String> {
        self.call(workspace, Call::Verify(state.clone())).map(drop)
    }
    fn apply(&mut self, workspace: &str, state: &Value) -> Result<(), String> {
        self.call(workspace, Call::Apply(state.clone())).map(drop)
    }
}
pub(crate) struct Cloud {
    root: PathBuf,
    worker: Option<(Arc<AtomicBool>, thread::JoinHandle<()>)>,
    tx: mpsc::Sender<Input>,
    out: Outbox,
    state: Option<Status>,
    message: String,
    next: i64,
    offline: bool,
}
impl Cloud {
    pub fn new(dir: &Path, offline: bool, tx: mpsc::Sender<Input>, out: Outbox, now: i64) -> Self {
        let initial = DesktopSync::new(dir).and_then(|s| s.status());
        let (state, message) = match initial {
            Ok(s) => (Some(s), String::new()),
            Err(e) => (None, e),
        };
        let mut me = Self {
            root: dir.to_owned(),
            worker: None,
            tx,
            out,
            state,
            message,
            next: i64::MAX,
            offline,
        };
        if let Some(state) =
            state.filter(|s| s.phase == Phase::Connected || s.repository_check_pending)
        {
            me.next = now.saturating_add(cloud::first_delay(state, now, false));
        }
        me
    }
    pub fn snapshot(&self) {
        self.out.send(Event::Sync(SyncView {
            status: self.state,
            busy: self.worker.is_some(),
            message: self.message.clone(),
        }));
    }
    pub fn poll(&mut self, now: i64) {
        if !self.offline && self.worker.is_none() && self.next <= now {
            self.next = now.saturating_add(cloud::INTERVAL_MS);
            let op = if self.state.is_some_and(|s| s.repository_check_pending) {
                Sync::FinishSetup
            } else {
                Sync::SyncNow
            };
            if let Err(message) = self.begin(op, false) {
                self.message = message;
                self.snapshot();
            }
        }
    }
    pub fn cancel(&mut self) {
        if let Some((token, _)) = &self.worker {
            token.store(true, Ordering::Release);
        }
    }
    pub fn cancelled(&self) -> bool {
        self.worker
            .as_ref()
            .is_none_or(|w| w.0.load(Ordering::Acquire))
    }
    pub fn begin(&mut self, cmd: Sync, manual: bool) -> Result<(), String> {
        if matches!(cmd, Sync::Cancel) {
            self.cancel();
            return Ok(());
        }
        if self.offline {
            return Err("当前未开启联网同步。".into());
        }
        if self.worker.is_some() {
            return Err("正在处理上一次同步，请稍候。".into());
        }
        self.message = match cmd {
            Sync::Connect => "正在连接 GitHub…",
            Sync::Restore(_) => "正在验证恢复密钥…",
            Sync::Disconnect => "正在断开连接…",
            _ => "正在同步…",
        }
        .into();
        let tx = self.tx.clone();
        let root = self.root.clone();
        let cancel = Arc::new(AtomicBool::new(false));
        let mut remote = Remote {
            tx: tx.clone(),
            cancel: cancel.clone(),
        };
        let job = thread::Builder::new()
            .name("easyddl-github".into())
            .spawn(move || {
                let update = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                    run(&root, cmd, manual, &mut remote)
                }))
                .unwrap_or_else(|_| Update::Done {
                    state: None,
                    outcome: Err("同步中断，请稍后重试。".into()),
                    reveal: None,
                    manual,
                });
                let _ = tx.send(Input::Cloud(update));
            })
            .map_err(|_| "无法启动同步，请稍后重试。")?;
        self.worker = Some((cancel, job));
        self.snapshot();
        Ok(())
    }
    pub fn signal(&mut self, change: Update, now: i64) {
        match change {
            Update::Code(code) if !self.cancelled() => self.out.send(Event::DeviceCode(code)),
            Update::Done {
                state,
                outcome,
                reveal,
                manual,
            } => {
                let cancelled = self.cancelled();
                if let Some((_, j)) = self.worker.take() {
                    let _ = j.join();
                }
                self.state = state;
                let mismatch = outcome
                    .as_deref()
                    .err()
                    .is_some_and(|s| s == cloud::KEY_MISMATCH);
                self.next = if !mismatch
                    && state
                        .is_some_and(|s| s.phase == Phase::Connected || s.repository_check_pending)
                {
                    now.saturating_add(cloud::INTERVAL_MS)
                } else {
                    i64::MAX
                };
                if cancelled {
                    self.message = cloud::CANCELLED.into();
                } else {
                    if let Some(key) = reveal {
                        self.out.send(Event::RecoveryKey(key));
                    }
                    self.message = match outcome {
                        Ok(message) => {
                            if manual && !message.is_empty() {
                                self.out.send(Event::Status(message.clone()));
                            }
                            message
                        }
                        Err(error) => {
                            if manual {
                                self.out.send(Event::Error(error.clone()));
                            }
                            error
                        }
                    };
                }
                self.snapshot();
            }
            _ => (),
        }
    }
}
impl Drop for Cloud {
    fn drop(&mut self) {
        self.cancel();
        // Do not release the workspace instance lock while a sync worker
        // could still modify the local credential binding.
        if let Some((_, worker)) = self.worker.take() {
            let _ = worker.join();
        }
    }
}
fn run(root: &Path, cmd: Sync, manual: bool, remote: &mut Remote) -> Update {
    let mut reveal = None;
    let mut session = DesktopSync::new(root);
    let outcome = match &mut session {
        Ok(sync) => (|| -> Result<String, String> {
            remote.active()?;
            let phase = match cmd {
                Sync::Connect => sync.connect(&remote.cancel, |code| {
                    let _ = remote.tx.send(Input::Cloud(Update::Code(code.to_owned())));
                })?,
                Sync::FinishSetup => sync.finish_setup_cancelled(&remote.cancel)?,
                Sync::Restore(key) => sync.restore_key_cancelled(&key, &remote.cancel)?,
                Sync::SyncNow => sync.status()?,
                Sync::Disconnect => {
                    sync.disconnect()?;
                    return Ok("已断开 GitHub 同步，本机事项保留".into());
                }
                Sync::RevealKey => {
                    reveal = Some(sync.recovery_key()?);
                    return Ok(String::new());
                }
                Sync::Cancel => return Err(cloud::CANCELLED.into()),
            }
            .phase;
            if phase != Phase::Connected {
                return Ok(String::new());
            }
            remote.active()?;
            let cancel = remote.cancel.clone();
            sync.sync(&cancel, remote)?;
            Ok("同步完成".into())
        })(),
        Err(e) => Err(e.clone()),
    };
    let state = session.ok().and_then(|s| s.status().ok());
    Update::Done {
        state,
        outcome,
        reveal,
        manual,
    }
}
