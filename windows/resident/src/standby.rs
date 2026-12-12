//! While the Java window is gone, wait on directory changes or the next scheduled
//! check. Only launch the app installed alongside this binary. The lease contains
//! no executable path, arguments, inbox data or commands from disk.
use super::{wide, AllowSetForegroundWindow, HANDLE, HWND, INVALID_HANDLE_VALUE, TICK};
use std::{
    ffi::OsStr,
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    os::windows::ffi::OsStrExt,
    path::{Path, PathBuf},
    process::Command,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use windows_sys::Win32::{Storage::FileSystem::*, UI::WindowsAndMessaging::*};

pub fn valid_token(token: &str) -> bool {
    token.len() == 32
        && token
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

fn timestamp() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

#[derive(Debug, PartialEq, Clone, Copy)]
pub enum Action {
    Background,
    Open,
    Row(u8),
    Answer(u8),
    Close,
    Move(i32, i32),
}

impl Action {
    fn foreground(&self) -> bool {
        matches!(self, Self::Open | Self::Row(_) | Self::Answer(_))
    }
    // Only a fixed verb, the current lease and numeric slots or coordinates may cross
    // the handoff. Nothing read from disk is ever passed to Command.
    fn args(self, token: &str) -> Vec<String> {
        match self {
            Self::Background => vec!["--background".into()],
            Self::Open => vec![],
            Self::Row(i) => vec!["--resident-row".into(), token.into(), i.to_string()],
            Self::Answer(i) => vec!["--resident-answer".into(), token.into(), i.to_string()],
            Self::Close => vec!["--resident-close".into(), token.into()],
            Self::Move(x, y) => vec![
                "--resident-move".into(),
                token.into(),
                x.to_string(),
                y.to_string(),
            ],
        }
    }
    pub fn from_message(message: &str) -> Option<Self> {
        match message {
            "open" => Some(Self::Open),
            "exit" => None,
            _ => {
                let index = message.split('\t').nth(2)?.parse::<u8>().ok()?;
                (index < 3 && message.starts_with("row\t")).then_some(Self::Row(index))
            }
        }
    }
}

pub struct Standby {
    card: Option<crate::card::Card>,
    token: String,
    exe: PathBuf,
    directory: PathBuf,
    watch: HANDLE,
    wake: u64,
    started: Option<(Instant, Action)>,
    active: bool,
}

impl Drop for Standby {
    fn drop(&mut self) {
        unsafe {
            FindCloseChangeNotification(self.watch);
        }
    }
}

impl Standby {
    pub fn prepare(
        exe: &OsStr,
        directory: &Path,
        token: String,
        wake: u64,
        frame: Option<&str>,
        owner: u32,
    ) -> Option<Self> {
        if !valid_token(&token) || !directory.is_absolute() || (wake > 0 && wake <= timestamp()) {
            return None;
        }
        let sibling = std::env::current_exe().ok()?.with_file_name("EasyDDL.exe");
        if !sibling.is_file()
            || sibling.canonicalize().ok()? != Path::new(exe).canonicalize().ok()?
        {
            return None;
        }
        let card = match frame {
            Some(data) => Some(crate::card::Card::prepare(data, owner)?),
            None => None,
        };
        let path: Vec<u16> = directory.as_os_str().encode_wide().chain(Some(0)).collect();
        let watch =
            unsafe { FindFirstChangeNotificationW(path.as_ptr(), 0, FILE_NOTIFY_CHANGE_FILE_NAME) };
        if watch == INVALID_HANDLE_VALUE || watch.is_null() {
            return None;
        }
        Some(Self {
            card,
            token,
            exe: sibling,
            directory: directory.to_owned(),
            watch,
            wake,
            started: None,
            active: false,
        })
    }

    pub fn active(&self) -> bool {
        self.active
    }

    fn marker(&self) -> PathBuf {
        self.directory.join("standby.view")
    }

    fn owned(&self) -> bool {
        let mut header = [0; 33];
        File::open(self.marker())
            .and_then(|mut f| f.read_exact(&mut header))
            .is_ok()
            && &header[..32] == self.token.as_bytes()
            && header[32] == b'\n'
    }

    // EOF alone is never a request to stay running. Java writes the one-time
    // token atomically only after its second check for active editors and work.
    pub fn enter(&mut self, hwnd: HWND) -> bool {
        if !self.owned() {
            return false;
        }
        self.active = true;
        if self.card.as_ref().is_some_and(|c| !c.show()) {
            return self.launch(hwnd, Action::Background);
        }
        self.tick(hwnd, false)
    }

    pub fn process_card(&mut self, hwnd: HWND, msg: &MSG) -> bool {
        let Some(card) = self.card.as_mut().filter(|card| card.owns(msg.hwnd)) else {
            return false;
        };
        if let Some(action) = card.input(msg) {
            if self.owned() {
                self.launch(hwnd, action);
            }
        }
        true
    }

    pub fn activate(&mut self, hwnd: HWND, message: &str) -> bool {
        if !self.owned() {
            return false;
        }
        if let Some(action) = Action::from_message(message) {
            self.launch(hwnd, action)
        } else if message == "exit" {
            if self.started.is_none() {
                let _ = fs::remove_file(self.marker());
                return false;
            }
            true
        } else {
            true
        }
    }

    fn launch(&mut self, hwnd: HWND, action: Action) -> bool {
        if let Some((at, previous)) = self.started {
            if at.elapsed() < Duration::from_secs(15) {
                if previous == action || action == Action::Background {
                    return true;
                }
                // A timer may already have launched a Java owner when the student
                // clicks the still-visible card. Starting a competing JVM would
                // turn that click into a generic "focus" and lose the exact row.
                if self.forward(action) {
                    self.started = Some((at, action));
                    if action == Action::Close {
                        if let Some(card) = &self.card {
                            card.hide();
                        }
                    }
                    return true;
                }
                if previous.foreground() || !action.foreground() {
                    return true;
                }
            }
        }
        let mut app = Command::new(&self.exe);
        if let Some(dir) = self.exe.parent() {
            app.current_dir(dir);
        }
        app.args(action.args(&self.token));
        match app.spawn() {
            Ok(child) => {
                self.started = Some((Instant::now(), action));
                if action == Action::Close {
                    if let Some(card) = &self.card {
                        card.hide();
                    }
                }
                if action.foreground() {
                    unsafe {
                        AllowSetForegroundWindow(child.id());
                    }
                }
            }
            Err(_) => {
                if action.foreground() {
                    unsafe {
                        MessageBoxW(
                            hwnd,
                            wide("暂时无法打开 EasyDDL，请检查安装目录。").as_ptr(),
                            wide("EasyDDL").as_ptr(),
                            MB_OK | MB_ICONWARNING,
                        );
                    }
                }
            }
        }
        // Normally the directory change signals takeover instantly. Retry only
        // while the old token is still present (failed cold start, locked file).
        unsafe { SetTimer(hwnd, TICK, 15_000, None) != 0 }
    }

    fn forward(&self, action: Action) -> bool {
        let temp = self.directory.join(format!("activate-{}.tmp", self.token));
        let Ok(mut file) = OpenOptions::new().write(true).create_new(true).open(&temp) else {
            return false;
        };
        let written = file
            .write_all(action.args(&self.token).join(" ").as_bytes())
            .is_ok();
        drop(file);
        if written && fs::rename(&temp, self.directory.join("activate.request")).is_ok() {
            return true;
        }
        let _ = fs::remove_file(temp);
        false
    }

    pub fn tick(&mut self, hwnd: HWND, clock_changed: bool) -> bool {
        if !self.owned() {
            return false;
        }
        let now = timestamp();
        if let Some((_, action)) = self.started {
            return self.launch(hwnd, action);
        }
        if self.directory.join("activate.request").exists() {
            return self.launch(hwnd, Action::Open);
        }
        if clock_changed || self.wake != 0 && self.wake <= now {
            return self.launch(hwnd, Action::Background);
        }
        let ms = if self.wake == 0 {
            3_600_000
        } else {
            (self.wake - now).min(3_600_000) as u32
        };
        unsafe { SetTimer(hwnd, TICK, ms.max(100), None) != 0 }
    }

    pub fn wait(&mut self, hwnd: HWND) -> bool {
        // Never spin on tray events. WM_TIMER and WM_POWERBROADCAST are handled
        // by the normal Win32 pump. New owners delete the marker after startup.
        unsafe {
            loop {
                match MsgWaitForMultipleObjectsEx(
                    1,
                    &self.watch,
                    u32::MAX,
                    QS_ALLINPUT,
                    MWMO_INPUTAVAILABLE,
                ) {
                    0 => {
                        if FindNextChangeNotification(self.watch) == 0 {
                            self.launch(hwnd, Action::Background);
                            return false;
                        }
                        if !self.tick(hwnd, false) {
                            return false;
                        }
                    }
                    1 => return true,
                    _ => {
                        self.launch(hwnd, Action::Background);
                        return false;
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn fixed_actions_only() {
        assert_eq!(
            Action::Row(1).args("lease"),
            ["--resident-row", "lease", "1"]
        );
        assert_eq!(
            Action::Answer(2).args("lease"),
            ["--resident-answer", "lease", "2"]
        );
        assert_eq!(
            Action::Move(-712, 15).args("lease"),
            ["--resident-move", "lease", "-712", "15"]
        );
        assert!(Action::Open.args("lease").is_empty());
        assert_eq!(Action::from_message("open"), Some(Action::Open));
        assert_eq!(Action::from_message("row\t123\t2"), Some(Action::Row(2)));
        assert_eq!(Action::from_message("row\t123\t3"), None);
        assert_eq!(Action::from_message("start\tfile\t0"), None);
        assert_eq!(Action::from_message("exit"), None);
        assert!(valid_token("a123456789abcdef0123456789abcdef"));
        assert!(!valid_token("A123456789abcdef0123456789abcdef"));
        assert!(!valid_token("../..\t7"));
    }
}
