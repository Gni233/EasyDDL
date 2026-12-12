//! Bounded pipe reader and the lifetime owner of each EasyDDLBridge child.
//! No UI work, terminal or command shell is involved in starting a child.
use std::{
    io::{BufRead, BufReader, Write},
    path::Path,
    process::{Child, Command, Stdio},
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc,
    },
    thread,
    time::{Duration, Instant},
};

const UNAVAILABLE: &str = "无法加载 EasyDDL Windows 接入组件。";
const PIPE: &str = "接入组件连接已中断，请重试。";
pub(crate) const CANCELLED: &str = "已取消。";

#[derive(Default, Clone)]
pub(crate) struct Cancel(Arc<AtomicBool>);
impl Cancel {
    pub(crate) fn request(&self) {
        self.0.store(true, Ordering::Release);
    }
    pub(crate) fn requested(&self) -> bool {
        self.0.load(Ordering::Acquire)
    }
    pub(crate) fn check(&self) -> Result<(), String> {
        if self.requested() {
            Err(CANCELLED.into())
        } else {
            Ok(())
        }
    }
}

pub(crate) struct Task<T> {
    token: Cancel,
    result: mpsc::Receiver<Result<T, String>>,
}
impl<T: Send + 'static> Task<T> {
    pub(crate) fn spawn(
        name: &str,
        work: impl FnOnce(Cancel) -> Result<T, String> + Send + 'static,
    ) -> Result<Self, String> {
        let (tx, result) = mpsc::sync_channel(1);
        let token = Cancel::default();
        let cancel = token.clone();
        thread::Builder::new()
            .name(format!("easyddl-{name}"))
            .spawn(move || {
                let _ = tx.send(work(cancel));
            })
            .map_err(|_| "无法创建接入任务，请稍后重试。")?;
        Ok(Self { token, result })
    }

    pub(crate) fn cancel(&self) {
        self.token.request()
    }
    pub(crate) fn cancelled(&self) -> bool {
        self.token.requested()
    }

    pub(crate) fn poll(&self) -> Option<Result<T, String>> {
        match self.result.try_recv() {
            Ok(value) => Some(self.token.check().and(value)),
            Err(mpsc::TryRecvError::Disconnected) => Some(Err(PIPE.into())),
            Err(mpsc::TryRecvError::Empty) => None,
        }
    }

    pub(crate) fn stop_and_wait(&self, timeout: Duration) {
        self.cancel();
        let _ = self.result.recv_timeout(timeout);
    }
}

impl<T> Drop for Task<T> {
    fn drop(&mut self) {
        self.token.request()
    }
}

#[derive(Clone, Copy)]
pub(crate) enum Mode {
    Open,
    Watch,
    Snapshot,
    Automatic,
    Manual,
}

impl Mode {
    fn timeout(self) -> Option<Duration> {
        Some(Duration::from_secs(match self {
            Self::Open => 8,
            Self::Watch => return None,
            Self::Snapshot => 15,
            Self::Automatic => 5 * 60,
            Self::Manual => 20 * 60,
        }))
    }
    fn history(self) -> bool {
        matches!(self, Self::Automatic | Self::Manual)
    }
}

struct Owner(Child);

impl Drop for Owner {
    fn drop(&mut self) {
        if self.0.try_wait().ok().flatten().is_none() {
            let _ = self.0.kill();
            let _ = self.0.wait();
        }
    }
}

fn monitor(
    mut child: Owner,
    mode: Mode,
    cancel: Cancel,
    abort: mpsc::Receiver<()>,
) -> Result<i32, String> {
    let start = Instant::now();
    let mut stopping: Option<Instant> = None;
    let mut signalled = false;
    let mut stopped_reading = false;
    loop {
        let timeout = mode.timeout().is_some_and(|limit| start.elapsed() >= limit);
        let stopping_now = cancel.requested() || timeout || stopped_reading;
        if let Some(exit) = child.0.try_wait().map_err(|_| PIPE)? {
            cancel.check()?;
            if timeout {
                return Err("接入组件响应超时，请重试。".into());
            }
            return exit.code().ok_or_else(|| PIPE.into());
        }
        if stopping_now {
            // Give a history worker time to restore the clipboard and return focus.
            // Retry briefly if cancellation arrived before its event was created.
            let at = stopping.get_or_insert_with(Instant::now);
            if mode.history() && at.elapsed() < Duration::from_secs(5) {
                if !signalled {
                    signalled = easyddl_chatbridge::cancel_scan(child.0.id());
                }
            } else {
                cancel.check()?;
                return Err(if timeout {
                    "接入组件响应超时，请重试。"
                } else {
                    PIPE
                }
                .into());
            }
        }
        let interval = Duration::from_millis(if mode.history() || stopping_now {
            40
        } else {
            80
        });
        if stopped_reading {
            thread::park_timeout(interval);
        } else {
            stopped_reading = !matches!(
                abort.recv_timeout(interval),
                Err(mpsc::RecvTimeoutError::Timeout)
            );
        }
    }
}

pub(crate) fn run(
    bridge: &Path,
    args: &[String],
    request: &str,
    mode: Mode,
    cancel: &Cancel,
    mut receive: impl FnMut(&str) -> Result<(), String>,
) -> Result<i32, String> {
    cancel.check()?;
    if !bridge.is_absolute()
        || !bridge.is_file()
        || !bridge
            .file_name()
            .and_then(|s| s.to_str())
            .is_some_and(|s| s.eq_ignore_ascii_case("EasyDDLBridge.exe"))
    {
        return Err(UNAVAILABLE.into());
    }
    let mut command = Command::new(bridge);
    command
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    let mut child = Owner(command.spawn().map_err(|_| UNAVAILABLE)?);
    let mut stdin = child.0.stdin.take().ok_or(PIPE)?;
    let stdout = child.0.stdout.take().ok_or(PIPE)?;
    let (stop, abort) = mpsc::channel();
    let token = cancel.clone();
    let watcher = thread::Builder::new()
        .name("easyddl-bridge-guard".into())
        .spawn(move || monitor(child, mode, token, abort))
        .map_err(|_| UNAVAILABLE)?;
    let write = stdin.write_all(request.as_bytes());
    drop(stdin);
    let parsed = write.map_err(|_| PIPE.to_owned()).and_then(|_| {
        read_lines(BufReader::new(stdout), |line| {
            cancel.check()?;
            receive(line)
        })
    });
    if parsed.is_err() {
        let _ = stop.send(());
    }
    let result = watcher.join().map_err(|_| PIPE)?;
    // A read error is normally a broken pipe after cancellation or timeout.
    cancel.check()?;
    let code = result?;
    parsed?;
    Ok(code)
}

/// Read without allocating an unbounded line for a truncated or damaged pipe.
/// A malformed line is surfaced to parsers as an invalid record. Each parser
/// decides whether that invalidates a snapshot, a history pass, or one toast.
pub(crate) fn read_lines(
    mut input: impl BufRead,
    mut read: impl FnMut(&str) -> Result<(), String>,
) -> Result<(), String> {
    const LIMIT: usize = 75_001; // includes an optional trailing CR
    let mut line = Vec::new();
    let mut too_long = false;
    loop {
        let available = input.fill_buf().map_err(|_| PIPE)?;
        let end = available.is_empty();
        let count = available
            .iter()
            .position(|&c| c == b'\n')
            .unwrap_or(available.len());
        let newline = count < available.len();
        if !too_long {
            too_long = line.len() + count > LIMIT;
            if !too_long {
                line.extend_from_slice(&available[..count]);
            }
        }
        input.consume(count + usize::from(newline));
        if newline || end && (!line.is_empty() || too_long) {
            let bytes = line.strip_suffix(b"\r").unwrap_or(&line);
            let text = if too_long || bytes.len() >= LIMIT {
                None
            } else {
                std::str::from_utf8(bytes).ok()
            };
            read(text.unwrap_or(""))?;
            line.clear();
            too_long = false;
        }
        if end {
            return Ok(());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bounded_lines_resynchronize_on_next_record() {
        let raw = format!("{}\r\n{}\nOK\n尾", "a".repeat(75_000), "b".repeat(75_002));
        let mut rows = Vec::new();
        read_lines(BufReader::with_capacity(13, raw.as_bytes()), |line| {
            rows.push(line.to_owned());
            Ok(())
        })
        .unwrap();
        assert_eq!(
            rows,
            ["a".repeat(75_000), "".into(), "OK".into(), "尾".into()]
        );
        let mut lines = Vec::new();
        read_lines(&b"x\x81\n\nhello\r\n"[..], |line| {
            lines.push(line.to_owned());
            Ok(())
        })
        .unwrap();
        assert_eq!(lines, ["", "", "hello"]);
    }
}
