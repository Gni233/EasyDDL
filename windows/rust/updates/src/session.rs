use crate::{
    files,
    install::{self, Authenticator, PrepareError},
    lock,
    net::{Https, Transport},
    release::{self, newer, Kind, Release},
    windows::{self, Authenticode},
    InstallAction, VERSION,
};
use std::{
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc::{self, Receiver, RecvTimeoutError, Sender},
        Arc, Mutex,
    },
    thread,
    time::{Duration, Instant},
};

#[cfg(test)]
mod tests;

pub const NOTICE_MILLIS: u64 = 8000;
const START_DELAY: Duration = Duration::from_millis(750);
const INTERVAL: Duration = Duration::from_secs(60 * 60);
const FAILED_CHECK: &str = "暂时无法检查更新，请稍后重试。";
const FAILED_DOWNLOAD: &str = "下载未完成或校验未通过，请重新下载。";
const EXPIRED: &str = "安装包已失效，请重新下载。";
const MUTE_ERROR: &str = "暂时无法保存提醒设置。";

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum Phase {
    #[default]
    Idle,
    Checking,
    Current,
    Available,
    Downloading,
    Ready,
    Verifying,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct Screen {
    pub phase: Phase,
    pub release: Option<Release>,
    pub received: u64,
    pub feedback: String,
}

impl Screen {
    pub fn busy(&self) -> bool {
        matches!(
            self.phase,
            Phase::Checking | Phase::Downloading | Phase::Verifying
        )
    }

    pub fn percent(&self) -> u8 {
        self.release
            .as_ref()
            .and_then(|r| self.received.saturating_mul(100).checked_div(r.bytes))
            .unwrap_or(0)
            .min(100) as u8
    }

    pub fn action(&self) -> &'static str {
        match self.phase {
            Phase::Available => "下载更新",
            Phase::Ready => "安装更新",
            Phase::Downloading => "下载中…",
            Phase::Verifying => "正在准备…",
            Phase::Checking => "正在检查…",
            Phase::Idle | Phase::Current => "检查更新",
        }
    }

    pub fn message(&self) -> String {
        if !self.feedback.is_empty() {
            return self.feedback.clone();
        }
        let version = self.release.as_ref().map_or("", |r| r.version.as_str());
        match self.phase {
            Phase::Idle => "可检查 GitHub 上是否有新版。".into(),
            Phase::Checking => "正在检查更新…".into(),
            Phase::Current => "当前已是最新版本。".into(),
            Phase::Available => format!("发现新版 {version}"),
            Phase::Downloading => format!("正在下载 {version} · {}%", self.percent()),
            Phase::Ready => format!("新版 {version} 已下载并通过校验。"),
            Phase::Verifying => "正在核对安装文件…".into(),
        }
    }
}

#[derive(Default)]
struct State {
    screen: Screen,
    started: bool,
    announce: bool,
    last_notice: Option<String>,
    install: Option<InstallAction>,
}

enum Work {
    Start,
    Check { automatic: bool, previous: Screen },
    Download { release: Release, install: bool },
    Verify(Release),
    Stop,
}

impl State {
    fn check(&mut self, automatic: bool) -> Option<Work> {
        if self.screen.busy() || self.install.is_some() {
            return None;
        }
        let previous = self.screen.clone();
        if !automatic {
            self.announce = false;
        }
        self.screen.phase = Phase::Checking;
        self.screen.received = 0;
        self.screen.feedback.clear();
        Some(Work::Check {
            automatic,
            previous,
        })
    }

    fn begin_download(&mut self, install: bool) -> Option<Work> {
        if self.install.is_some() {
            return None;
        }
        let release = self.screen.release.clone()?;
        let work = match self.screen.phase {
            Phase::Available => {
                self.screen.phase = Phase::Downloading;
                self.screen.received = 0;
                Work::Download { release, install }
            }
            Phase::Ready if install => {
                self.screen.phase = Phase::Verifying;
                Work::Verify(release)
            }
            _ => return None,
        };
        self.screen.feedback.clear();
        Some(work)
    }
}

struct Worker {
    data: PathBuf,
    kind: Kind,
    client: Arc<dyn Transport>,
    auth: Arc<dyn Authenticator>,
    state: Mutex<State>,
    cancelled: AtomicBool,
}

impl Worker {
    fn run(&self, jobs: Receiver<Work>) {
        let mut next: Option<Instant> = None;
        while !self.cancelled.load(Ordering::Acquire) {
            let task = if let Some(deadline) = next {
                match jobs.recv_timeout(deadline.saturating_duration_since(Instant::now())) {
                    Ok(task) => task,
                    Err(RecvTimeoutError::Disconnected) => break,
                    Err(RecvTimeoutError::Timeout) => {
                        next = Some(Instant::now() + INTERVAL);
                        let Some(task) = lock(&self.state).check(true) else {
                            continue;
                        };
                        task
                    }
                }
            } else {
                let Ok(task) = jobs.recv() else { break };
                task
            };
            match task {
                Work::Start => {
                    next.get_or_insert_with(|| Instant::now() + START_DELAY);
                }
                Work::Check {
                    automatic,
                    previous,
                } => self.check(automatic, previous),
                Work::Download { release, install } => self.download(release, install),
                Work::Verify(release) => self.verify(release),
                Work::Stop => break,
            }
        }
    }

    fn check(&self, automatic: bool, mut previous: Screen) {
        let result = release::check(
            self.client.as_ref(),
            &self.data,
            self.kind,
            VERSION,
            automatic,
            &self.cancelled,
        );
        match result {
            Ok(release) => {
                let cached = release
                    .as_ref()
                    .is_some_and(|r| release::verified(&self.data, r, &self.cancelled));
                let phase = if release.is_none() {
                    Phase::Current
                } else if cached {
                    Phase::Ready
                } else {
                    Phase::Available
                };
                let received = if cached {
                    release.as_ref().map_or(0, |r| r.bytes)
                } else {
                    0
                };
                let mut state = lock(&self.state);
                state.announce = automatic && release.is_some();
                state.screen = Screen {
                    phase,
                    release,
                    received,
                    feedback: String::new(),
                };
            }
            Err(_) => {
                if !automatic {
                    previous.feedback = FAILED_CHECK.into();
                }
                lock(&self.state).screen = previous;
            }
        }
    }

    fn download(&self, release: Release, install: bool) {
        let result = release::download(
            self.client.as_ref(),
            &self.data,
            &release,
            &self.cancelled,
            |bytes| lock(&self.state).screen.received = bytes,
        );
        {
            let mut state = lock(&self.state);
            if result.is_err() {
                state.screen.phase = Phase::Available;
                state.screen.received = 0;
                state.screen.feedback = FAILED_DOWNLOAD.into();
                return;
            }
            state.screen.received = release.bytes;
            state.screen.phase = if install {
                Phase::Verifying
            } else {
                Phase::Ready
            };
        }
        if install {
            self.verify(release);
        }
    }

    fn verify(&self, release: Release) {
        let action = install::prepare(&self.data, &release, &self.cancelled, self.auth.as_ref());
        let mut state = lock(&self.state);
        if self.cancelled.load(Ordering::Acquire) {
            return;
        }
        state.screen.phase = Phase::Ready;
        match action {
            Ok(action) => state.install = Some(action),
            Err(PrepareError::Expired) => {
                state.screen.phase = Phase::Available;
                state.screen.received = 0;
                state.screen.feedback = EXPIRED.into();
            }
            Err(PrepareError::Failed(error)) => state.screen.feedback = error,
        }
    }
}

/// A single serial worker backs settings and foreground notices. An automatic
/// check may announce a release, but can never download or install one.
pub struct UpdateSession {
    worker: Arc<Worker>,
    sender: Sender<Work>,
}

impl UpdateSession {
    pub fn new(data: impl AsRef<Path>) -> Self {
        let kind = windows::installation_kind(std::env::current_exe().ok().as_deref());
        Self::with_services(data.as_ref(), kind, Arc::new(Https), Arc::new(Authenticode))
    }

    fn with_services(
        data: &Path,
        kind: Kind,
        client: Arc<dyn Transport>,
        auth: Arc<dyn Authenticator>,
    ) -> Self {
        let worker = Arc::new(Worker {
            data: std::path::absolute(data).unwrap_or_else(|_| data.to_owned()),
            kind,
            client,
            auth,
            state: Mutex::default(),
            cancelled: AtomicBool::new(false),
        });
        let (sender, receiver) = mpsc::channel();
        let background = Arc::clone(&worker);
        if thread::Builder::new()
            .name("easyddl-update".into())
            .spawn(move || background.run(receiver))
            .is_err()
        {
            lock(&worker.state).screen.feedback = FAILED_CHECK.into();
        }
        Self { worker, sender }
    }

    pub fn kind(&self) -> Kind {
        self.worker.kind
    }

    pub fn screen(&self) -> Screen {
        lock(&self.worker.state).screen.clone()
    }

    pub fn busy(&self) -> bool {
        lock(&self.worker.state).screen.busy()
    }

    fn closed(&self) -> bool {
        self.worker.cancelled.load(Ordering::Acquire)
    }

    /// Enable the initial delayed check and hourly refresh. Idempotent.
    pub fn start(&self) {
        let mut state = lock(&self.worker.state);
        if !self.closed() && !state.started {
            state.started = self.sender.send(Work::Start).is_ok();
        }
    }

    pub fn reopen(&self) {
        if self.closed() {
            return;
        }
        {
            let mut state = lock(&self.worker.state);
            state.last_notice = None;
            if state.screen.release.is_some() {
                state.announce = true;
            }
        }
        self.check(true);
    }

    fn enqueue(&self, work: impl FnOnce(&mut State) -> Option<Work>) {
        let mut state = lock(&self.worker.state);
        if self.closed() {
            return;
        }
        let previous = state.screen.clone();
        if let Some(task) = work(&mut state) {
            if self.sender.send(task).is_err() {
                state.screen = previous;
                state.screen.feedback = FAILED_CHECK.into();
            }
        }
    }

    pub fn check(&self, automatic: bool) {
        self.enqueue(|state| state.check(automatic));
    }

    pub fn act(&self) {
        self.enqueue(|state| match state.screen.phase {
            Phase::Idle | Phase::Current => state.check(false),
            Phase::Available => state.begin_download(false),
            Phase::Ready => state.begin_download(true),
            _ => None,
        });
    }

    pub fn download(&self) {
        self.enqueue(|state| state.begin_download(false));
    }

    pub fn download_and_install(&self) {
        self.enqueue(|state| state.begin_download(true));
    }

    pub fn take_install(&self) -> Option<InstallAction> {
        if self.closed() {
            return None;
        }
        lock(&self.worker.state).install.take()
    }

    /// Only call this when the focused window can actually display a notice.
    pub fn take_notice(&self) -> Option<Release> {
        let mut state = lock(&self.worker.state);
        if self.closed() || !state.announce || state.screen.busy() || state.install.is_some() {
            return None;
        }
        let release = state.screen.release.clone()?;
        state.announce = false;
        if state
            .last_notice
            .as_ref()
            .is_some_and(|old| !newer(&release.version, old))
        {
            return None;
        }
        state.last_notice = Some(release.version.clone());
        let file = self.worker.data.join(self.kind().muted_file());
        if let Ok(bytes) =
            files::directory(&self.worker.data).and_then(|_root| files::read_small(&file, 32))
        {
            if let Ok(value) = std::str::from_utf8(&bytes) {
                let version = value.trim();
                if release::valid_version(version) && !newer(&release.version, version) {
                    return None;
                }
            }
        }
        Some(release)
    }

    pub fn mute_notice(&self) -> Result<(), String> {
        let mut state = lock(&self.worker.state);
        if self.closed() || state.screen.busy() {
            return Ok(());
        }
        let Some(release) = &state.screen.release else {
            return Ok(());
        };
        let root = &self.worker.data;
        let _root = files::ensure_directory(root).map_err(|_| MUTE_ERROR)?;
        files::atomic_write(
            &root.join(self.kind().muted_file()),
            release.version.as_bytes(),
        )
        .map_err(|_| MUTE_ERROR)?;
        state.announce = false;
        Ok(())
    }

    pub fn close(&self) {
        if !self.worker.cancelled.swap(true, Ordering::AcqRel) {
            let _ = self.sender.send(Work::Stop);
            lock(&self.worker.state).install = None;
        }
    }
}

impl Drop for UpdateSession {
    fn drop(&mut self) {
        self.close();
    }
}
