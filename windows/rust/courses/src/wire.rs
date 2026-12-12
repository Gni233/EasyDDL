//! Narrow protocol for the signed companion next to the application. We never
//! run a command string, consult PATH, log a document, or pass credentials.
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::Value;
use std::ffi::OsString;
use std::io::{BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::mpsc::{self, Receiver, SyncSender, TryRecvError};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc,
};
use std::thread;
use std::time::{Duration, Instant};

const BRIDGE: &str = "EasyDDLBridge.exe";
const START_FAILED: &str = "课程组件启动失败，请确认安装完整。";
const DISCONNECTED: &str = "课程窗口已关闭，请重新打开。";
const MAX_LINE: u64 = 1_000_000;
const MAX_CONTENT: u64 = 150_000;

#[derive(Clone, Debug)]
pub(crate) struct Bridge {
    pub root: PathBuf,
    executable: Option<PathBuf>,
}

impl Bridge {
    pub fn new(root: &Path) -> Self {
        Self {
            root: root.to_owned(),
            executable: std::env::current_exe()
                .ok()
                .and_then(|p| p.parent().map(|d| d.join(BRIDGE))),
        }
    }
    #[cfg(test)]
    pub fn fixture(root: &Path, program: &Path) -> Self {
        Self {
            root: root.to_owned(),
            executable: Some(program.to_owned()),
        }
    }
    pub fn profile(&self) -> OsString {
        self.root.join("chaoxing-webview").into_os_string()
    }
    fn command(&self, args: &[OsString]) -> Result<Command, String> {
        let executable = self
            .executable
            .as_ref()
            .filter(|p| p.is_absolute() && p.is_file())
            .ok_or(START_FAILED)?;
        let mut cmd = Command::new(executable);
        cmd.args(args)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            cmd.creation_flags(0x08000000); // CREATE_NO_WINDOW
        }
        Ok(cmd)
    }
    pub fn open(&self, args: &[OsString], content: bool) -> Result<Pipe, String> {
        let mut child = self
            .command(args)?
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .spawn()
            .map_err(|_| START_FAILED)?;
        let start = Pipe::attach(&mut child, content);
        match start {
            Ok(mut pipe) => {
                pipe.child = Some(child);
                Ok(pipe)
            }
            Err(e) => {
                terminate(child);
                Err(e)
            }
        }
    }
    pub fn transfer(
        &self,
        mode: &str,
        address: &str,
        output: &Path,
        timeout: Duration,
    ) -> Result<(), String> {
        let args = [
            "course-media".into(),
            mode.into(),
            self.profile(),
            address.into(),
            output.into(),
        ];
        let mut child = self
            .command(&args)?
            .env("EASYDDL_MEDIA_PARENT_PID", std::process::id().to_string())
            .spawn()
            .map_err(|_| START_FAILED)?;
        let start = Instant::now();
        loop {
            match child.try_wait() {
                Ok(Some(status)) if status.success() => return Ok(()),
                Ok(Some(_)) => return Err("附件读取失败，可以重试。".into()),
                Ok(None) if start.elapsed() < timeout => thread::sleep(Duration::from_millis(40)),
                _ => {
                    terminate(child);
                    return Err("附件读取超时，可以重试。".into());
                }
            }
        }
    }
}

fn terminate(mut child: Child) {
    let _ = child.kill();
    let _ = child.wait();
}

pub(crate) enum Message {
    Line(String),
    Oversize,
    Failed,
    Closed(bool),
}

pub(crate) struct Pipe {
    child: Option<Child>,
    commands: Option<SyncSender<String>>,
    messages: Receiver<Message>,
    write_failed: Arc<AtomicBool>,
    resize_queued: Arc<AtomicBool>,
    disconnected: Option<Instant>,
    last_output: Instant,
}

impl Pipe {
    fn attach(child: &mut Child, content: bool) -> Result<Self, String> {
        let mut input = child.stdin.take().ok_or(START_FAILED)?;
        let output = child.stdout.take().ok_or(START_FAILED)?;
        let (tx, rx) = mpsc::sync_channel::<String>(24);
        let (messages, receiver) = mpsc::sync_channel(8);
        let write_failed = Arc::new(AtomicBool::new(false));
        let errors = write_failed.clone();
        let resize_queued = Arc::new(AtomicBool::new(false));
        let resize = resize_queued.clone();
        thread::Builder::new()
            .name("easyddl-course-write".into())
            .spawn(move || {
                while let Ok(line) = rx.recv() {
                    // The companion reads the current HWND size on receipt.
                    // One more resize may queue while a write is in flight.
                    if line == "resize" {
                        resize.store(false, Ordering::Release);
                    }
                    if input
                        .write_all(line.as_bytes())
                        .and_then(|_| input.write_all(b"\n"))
                        .and_then(|_| input.flush())
                        .is_err()
                    {
                        errors.store(true, Ordering::Release);
                        break;
                    }
                }
            })
            .map_err(|_| START_FAILED)?;
        thread::Builder::new()
            .name("easyddl-course-read".into())
            .spawn(move || {
                let mut output = BufReader::new(output);
                if content {
                    let mut data = String::new();
                    let msg = match output.take(MAX_CONTENT + 1).read_to_string(&mut data) {
                        Ok(n) if n > 0 && n <= MAX_CONTENT as usize => {
                            Message::Line(data.trim().to_owned())
                        }
                        _ => Message::Failed,
                    };
                    let _ = messages.send(msg);
                    return;
                }
                loop {
                    let mut bytes = Vec::new();
                    let count = match output
                        .by_ref()
                        .take(MAX_LINE + 1)
                        .read_until(b'\n', &mut bytes)
                    {
                        Ok(0) => break,
                        Ok(n) => n,
                        Err(_) => {
                            let _ = messages.send(Message::Failed);
                            break;
                        }
                    };
                    if count > MAX_LINE as usize {
                        if !bytes.ends_with(b"\n") && output.skip_until(b'\n').is_err() {
                            break;
                        }
                        if messages.send(Message::Oversize).is_err() {
                            break;
                        }
                        continue;
                    }
                    if bytes.last() == Some(&b'\n') {
                        bytes.pop();
                    }
                    if bytes.last() == Some(&b'\r') {
                        bytes.pop();
                    }
                    match String::from_utf8(bytes) {
                        Ok(line) => {
                            if messages.send(Message::Line(line)).is_err() {
                                break;
                            }
                        }
                        Err(_) => {
                            let _ = messages.send(Message::Failed);
                            break;
                        }
                    }
                }
            })
            .map_err(|_| START_FAILED)?;
        Ok(Self {
            child: None,
            commands: Some(tx),
            messages: receiver,
            write_failed,
            resize_queued,
            disconnected: None,
            last_output: Instant::now(),
        })
    }

    pub fn send(&self, line: String) -> Result<(), String> {
        let commands = self.commands.as_ref().ok_or(DISCONNECTED)?;
        let resize = line == "resize";
        if resize && self.resize_queued.swap(true, Ordering::AcqRel) {
            return Ok(());
        }
        commands.try_send(line).map_err(|e| {
            if resize {
                self.resize_queued.store(false, Ordering::Release);
            }
            match e {
                mpsc::TrySendError::Full(_) => crate::COMMAND_RETRY.to_owned(),
                mpsc::TrySendError::Disconnected(_) => DISCONNECTED.to_string(),
            }
        })
    }

    pub fn poll(&mut self) -> Option<Message> {
        match self.messages.try_recv() {
            Ok(message) => {
                self.last_output = Instant::now();
                Some(message)
            }
            Err(err) => {
                // A writer may outlive stdout. Once the child exits, dropping
                // our sender lets it finish. Drain every queued line before EOF.
                let result = self.child.as_mut().map(Child::try_wait);
                match result {
                    Some(Ok(Some(exit))) => {
                        self.commands.take();
                        if err == TryRecvError::Disconnected {
                            self.child.take();
                            Some(Message::Closed(exit.success()))
                        } else {
                            None
                        }
                    }
                    Some(Ok(None)) if self.write_failed.load(Ordering::Acquire) => {
                        Some(Message::Failed)
                    }
                    Some(Ok(None)) if err == TryRecvError::Empty => None,
                    Some(Ok(None)) => {
                        self.commands.take();
                        let since = self.disconnected.get_or_insert_with(Instant::now);
                        (since.elapsed() > Duration::from_secs(8)).then_some(Message::Failed)
                    }
                    _ => Some(Message::Closed(false)),
                }
            }
        }
    }
    pub fn timed_out(&self, seconds: u64) -> bool {
        self.last_output.elapsed() >= Duration::from_secs(seconds)
    }
    pub fn close_input(&mut self) {
        self.commands.take();
    }
}

impl Drop for Pipe {
    fn drop(&mut self) {
        self.commands.take();
        let Some(mut child) = self.child.take() else {
            return;
        };
        if matches!(child.try_wait(), Ok(Some(_))) {
            return;
        }
        // EOF is the normal close request, including for embedded editors.
        // Only this process's own child is eligible for the fallback timeout.
        let _ = thread::Builder::new()
            .name("easyddl-course-close".into())
            .spawn(move || {
                let start = Instant::now();
                while start.elapsed() < Duration::from_secs(8) {
                    if matches!(child.try_wait(), Ok(Some(_))) {
                        return;
                    }
                    thread::sleep(Duration::from_millis(40));
                }
                terminate(child);
            });
    }
}

pub(crate) fn json(encoded: &str) -> Option<Value> {
    serde_json::from_slice(&STANDARD.decode(encoded.as_bytes()).ok()?).ok()
}
pub(crate) fn encode(s: &str) -> String {
    STANDARD.encode(s.as_bytes())
}
pub(crate) fn text<'a>(obj: &'a Value, key: &str) -> &'a str {
    obj.get(key).and_then(Value::as_str).unwrap_or_default()
}
pub(crate) fn flag(obj: &Value, key: &str) -> bool {
    obj.get(key).and_then(Value::as_bool).unwrap_or(false)
}
pub(crate) fn number(obj: &Value, key: &str) -> i64 {
    obj.get(key)
        .and_then(|v| {
            v.as_i64()
                .or_else(|| v.as_str().and_then(|s| s.parse().ok()))
        })
        .unwrap_or_default()
}
pub(crate) fn truncate(s: &str, max: usize) -> String {
    let mut count = 0;
    s.chars()
        .take_while(|c| {
            count += c.len_utf16();
            count <= max
        })
        .collect()
}
pub(crate) fn field(obj: &Value, key: &str, max: usize) -> String {
    let raw = text(obj, key).replace(
        |ch: char| ch.is_ascii_control() || matches!(ch, '\u{2028}' | '\u{2029}'),
        " ",
    );
    truncate(raw.trim(), max)
}
