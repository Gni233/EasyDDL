#![cfg_attr(not(test), windows_subsystem = "windows")]
// The shell owns the tray, its menu, and Windows wake/time-change events.
// Handoffs only ever restart the installed sibling. No inbox or credentials.
mod card;
mod standby;
use standby::Standby;
use std::{
    io::{self, BufRead, Write},
    os::windows::ffi::OsStrExt,
    ptr::null_mut,
    sync::mpsc,
    thread,
};
use windows_sys::Win32::UI::HiDpi::{
    SetProcessDpiAwarenessContext, DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2,
};
use windows_sys::Win32::{
    Foundation::*,
    System::LibraryLoader::GetModuleHandleW,
    UI::{Shell::*, WindowsAndMessaging::*},
};

const TRAY: u32 = WM_APP + 1;
const PIPE: u32 = WM_APP + 2;
const WAKE: u32 = WM_APP + 3;
const REINSTALL: u32 = WM_APP + 4;
const CLICK: u32 = WM_APP + 5;
const CLOSE_CARD: u32 = WM_APP + 6;
static TASKBAR_CREATED: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
const TICK: usize = 1;
const OPEN: u32 = 1;
const EXIT: u32 = 2;
const ROW: u32 = 10;

#[derive(Debug, PartialEq)]
enum Command {
    Agenda(u64, Vec<String>),
    Notify(u64, String, String),
    Park(String, u64, Option<String>),
    Unpark,
    Stop,
}
fn parse(line: &str) -> Option<Command> {
    let mut fields = line.split('\t');
    match fields.next()? {
        "agenda" => Some(Command::Agenda(
            fields.next()?.parse().ok()?,
            fields
                .take(3)
                .filter(|s| !s.is_empty())
                .map(str::to_string)
                .collect(),
        )),
        "notice" => Some(Command::Notify(
            fields.next()?.parse().ok()?,
            fields.next()?.to_owned(),
            fields.next()?.to_owned(),
        )),
        "park" => {
            let token = fields.next()?;
            let wake = fields.next()?.parse::<u64>().ok()?;
            let card = fields.next();
            (standby::valid_token(token) && fields.next().is_none())
                .then(|| Command::Park(token.to_owned(), wake, card.map(str::to_owned)))
        }
        "unpark" if fields.next().is_none() => Some(Command::Unpark),
        "stop" => Some(Command::Stop),
        _ => None,
    }
}
fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(Some(0)).collect()
}
fn field(dst: &mut [u16], text: &str) {
    let mut cursor = 0;
    for c in text.chars() {
        if cursor + c.len_utf16() >= dst.len() || c == '\0' {
            break;
        }
        cursor += c.encode_utf16(&mut dst[cursor..]).len();
    }
    dst[cursor] = 0;
}
fn reply(msg: &str) -> bool {
    let mut out = io::stdout().lock();
    writeln!(out, "{msg}").and_then(|_| out.flush()).is_ok()
}
// DefWindowProc may call back while TrackPopupMenu runs. Only the outer pump
// owns mutable state. All shell callbacks and time changes are posted to it.
unsafe extern "system" fn window(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    match msg {
        TRAY => {
            PostMessageW(hwnd, CLICK, w, l);
            0
        }
        id if id != 0 && id == TASKBAR_CREATED.load(std::sync::atomic::Ordering::Relaxed) => {
            PostMessageW(hwnd, REINSTALL, 0, 0);
            0
        }
        WM_TIMECHANGE | WM_POWERBROADCAST | WM_DISPLAYCHANGE => {
            PostMessageW(hwnd, WAKE, 0, 0);
            1
        }
        WM_DESTROY => {
            PostQuitMessage(0);
            0
        }
        _ => DefWindowProcW(hwnd, msg, w, l),
    }
}
struct Resident {
    hwnd: HWND,
    icon: HICON,
    owner: u32,
    generation: u64,
    rows: Vec<String>,
    app: std::ffi::OsString,
    directory: std::path::PathBuf,
    standby: Option<Standby>,
}
impl Resident {
    fn data(&self) -> NOTIFYICONDATAW {
        NOTIFYICONDATAW {
            cbSize: std::mem::size_of::<NOTIFYICONDATAW>() as _,
            hWnd: self.hwnd,
            uID: 1,
            ..Default::default()
        }
    }
    fn publish(&self, mode: u32) -> bool {
        let mut data = self.data();
        data.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
        data.uCallbackMessage = TRAY;
        data.hIcon = self.icon;
        let tip = match self.rows.first() {
            Some(row) => format!("EasyDDL\n最近截止 · {row}"),
            None => "EasyDDL".to_string(),
        };
        field(&mut data.szTip, &tip);
        unsafe { Shell_NotifyIconW(mode, &data) != 0 }
    }
    fn accept(&mut self, cmd: Command) -> bool {
        match cmd {
            Command::Stop => false,
            Command::Unpark => {
                // The user might have reopened an editor while a frame was in transit.
                // Drop both the pixel buffer and the directory watch immediately.
                if self.sleeping().is_none() {
                    self.standby = None;
                }
                true
            }
            Command::Park(token, wake, frame) => {
                self.standby = Standby::prepare(
                    &self.app,
                    &self.directory,
                    token.clone(),
                    wake,
                    frame.as_deref(),
                    self.owner,
                );
                let state = if self.standby.is_some() {
                    "armed"
                } else {
                    "unavailable"
                };
                reply(&format!("{state}\t{token}"))
            }
            Command::Agenda(g, rows) => {
                self.generation = g;
                self.rows = rows;
                self.publish(NIM_MODIFY) || self.publish(NIM_ADD)
            }
            Command::Notify(id, title, text) => {
                let mut data = self.data();
                data.uFlags = NIF_INFO;
                data.dwInfoFlags = NIIF_INFO;
                field(&mut data.szInfoTitle, &title);
                field(&mut data.szInfo, &text);
                let ok = unsafe { Shell_NotifyIconW(NIM_MODIFY, &data) != 0 };
                let status = if ok { "ok" } else { "failed" };
                reply(&format!("{status}\t{id}"))
            }
        }
    }
    fn sleeping(&mut self) -> Option<&mut Standby> {
        self.standby.as_mut().filter(|s| s.active())
    }
    fn activate(&mut self, action: &str) -> bool {
        let hwnd = self.hwnd;
        if let Some(standby) = self.sleeping() {
            return standby.activate(hwnd, action);
        }
        unsafe {
            AllowSetForegroundWindow(self.owner);
        }
        reply(action)
    }
    // TrackPopupMenu has its own message loop. A posted PIPE message may
    // already have been dispatched when it returns, so drain the actual
    // queue, rather than relying on one wake-up per message.
    fn drain(&mut self, rx: &mpsc::Receiver<Command>) -> bool {
        loop {
            match rx.try_recv() {
                Ok(cmd) => {
                    if !self.accept(cmd) {
                        return false;
                    }
                }
                Err(mpsc::TryRecvError::Disconnected) => {
                    return self
                        .standby
                        .as_mut()
                        .is_some_and(|s| s.active() || s.enter(self.hwnd));
                }
                Err(mpsc::TryRecvError::Empty) => return true,
            }
        }
    }
    unsafe fn menu(&mut self) -> bool {
        let menu = CreatePopupMenu();
        if menu.is_null() {
            return self.activate("open");
        }
        AppendMenuW(menu, MF_STRING, OPEN as _, wide("打开 EasyDDL").as_ptr());
        if !self.rows.is_empty() {
            AppendMenuW(menu, MF_SEPARATOR, 0, null_mut());
            for (i, row) in self.rows.iter().enumerate() {
                AppendMenuW(
                    menu,
                    MF_STRING,
                    ROW as usize + i,
                    wide(&row.replace('&', "&&")).as_ptr(),
                );
            }
        }
        AppendMenuW(menu, MF_SEPARATOR, 0, null_mut());
        AppendMenuW(
            menu,
            MF_STRING,
            EXIT as _,
            wide("退出 EasyDDL（停止卡片和提醒）").as_ptr(),
        );
        let mut p = POINT::default();
        GetCursorPos(&mut p);
        SetForegroundWindow(self.hwnd);
        let choice = TrackPopupMenu(
            menu,
            TPM_RETURNCMD | TPM_NONOTIFY | TPM_RIGHTBUTTON | TPM_BOTTOMALIGN | TPM_CENTERALIGN,
            p.x,
            p.y,
            0,
            self.hwnd,
            null_mut(),
        ) as u32;
        PostMessageW(self.hwnd, WM_NULL, 0, 0);
        DestroyMenu(menu);
        match choice {
            OPEN => self.activate("open"),
            EXIT => self.activate("exit"),
            id if id >= ROW && id < ROW + self.rows.len() as u32 => {
                self.activate(&format!("row\t{}\t{}", self.generation, id - ROW))
            }
            _ => true,
        }
    }
    unsafe fn run(&mut self, rx: mpsc::Receiver<Command>) {
        TASKBAR_CREATED.store(
            RegisterWindowMessageW(wide("TaskbarCreated").as_ptr()),
            std::sync::atomic::Ordering::Relaxed,
        );
        if !self.publish(NIM_ADD) {
            return;
        }
        if SetTimer(self.hwnd, TICK, 30000, None) != 0 && reply("ready") {
            let mut msg = MSG::default();
            loop {
                let hwnd = self.hwnd;
                if let Some(standby) = self.sleeping() {
                    if !standby.wait(hwnd) {
                        break;
                    }
                    if PeekMessageW(&mut msg, null_mut(), 0, 0, PM_REMOVE) == 0 {
                        continue;
                    }
                    if msg.message == WM_QUIT {
                        break;
                    }
                } else if GetMessageW(&mut msg, null_mut(), 0, 0) <= 0 {
                    break;
                }
                if let Some(standby) = self.sleeping() {
                    if standby.process_card(hwnd, &msg) {
                        continue;
                    }
                }
                let keep = match msg.message {
                    PIPE => self.drain(&rx),
                    // If Explorer is still coming online, hand timers back to the
                    // application rather than silently dropping the only reminder owner.
                    REINSTALL => {
                        self.publish(NIM_ADD)
                            || self.publish(NIM_MODIFY)
                            || self
                                .sleeping()
                                .is_some_and(|standby| standby.tick(hwnd, true))
                    }
                    CLICK => match msg.lParam as u32 {
                        WM_LBUTTONUP | NIN_BALLOONUSERCLICK | NIN_SELECT => self.activate("open"),
                        WM_RBUTTONUP => {
                            // The modal menu can swallow a due WM_TIMER. Re-evaluate
                            // after dispatching the user's choice and any handoff.
                            self.menu()
                                && self.drain(&rx)
                                && match self.sleeping() {
                                    Some(standby) => standby.tick(hwnd, false),
                                    None => reply("tick") || self.drain(&rx),
                                }
                        }
                        _ => true,
                    },
                    WAKE | WM_TIMER => match self.sleeping() {
                        Some(standby) => standby.tick(hwnd, msg.message == WAKE),
                        None => reply("tick") || self.drain(&rx),
                    },
                    _ => {
                        TranslateMessage(&msg);
                        DispatchMessageW(&msg);
                        true
                    }
                };
                if !keep {
                    break;
                }
            }
        }
        KillTimer(self.hwnd, TICK);
        Shell_NotifyIconW(NIM_DELETE, &self.data());
    }
}
fn main() {
    let mut args = std::env::args_os().skip(1);
    if args.next().as_deref() != Some(std::ffi::OsStr::new("--tray")) {
        return;
    }
    let Some(owner) = args
        .next()
        .and_then(|pid| pid.to_str()?.parse::<u32>().ok())
        .filter(|p| *p != 0)
    else {
        return;
    };
    let Some(exe) = args.next() else {
        return;
    };
    let directory = args
        .next()
        .map(std::path::PathBuf::from)
        .unwrap_or_default();
    unsafe {
        SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        let class = wide("EasyDDL.Resident");
        let instance = GetModuleHandleW(null_mut());
        let wc = WNDCLASSW {
            lpfnWndProc: Some(window),
            hInstance: instance,
            lpszClassName: class.as_ptr(),
            ..Default::default()
        };
        if RegisterClassW(&wc) == 0 {
            return;
        }
        let hwnd = CreateWindowExW(
            0,
            class.as_ptr(),
            class.as_ptr(),
            WS_POPUP,
            0,
            0,
            0,
            0,
            null_mut(),
            null_mut(),
            instance,
            null_mut(),
        );
        if hwnd.is_null() {
            return;
        }
        let path: Vec<u16> = exe.encode_wide().chain(Some(0)).collect();
        let mut icon = null_mut();
        ExtractIconExW(path.as_ptr(), 0, null_mut(), &mut icon, 1);
        let owned = !icon.is_null();
        if !owned {
            icon = LoadIconW(null_mut(), IDI_APPLICATION);
        }
        let (tx, rx) = mpsc::sync_channel(32);
        let address = hwnd as usize;
        thread::spawn(move || {
            for line in io::stdin().lock().lines().map_while(Result::ok) {
                let Some(cmd) = parse(&line) else {
                    continue;
                };
                if tx.send(cmd).is_err() || PostMessageW(address as HWND, PIPE, 0, 0) == 0 {
                    return;
                }
            }
            drop(tx);
            PostMessageW(address as HWND, PIPE, 0, 0);
        });
        let mut resident = Resident {
            hwnd,
            icon,
            owner,
            generation: 0,
            rows: Vec::new(),
            app: exe,
            directory,
            standby: None,
        };
        resident.run(rx);
        DestroyWindow(hwnd);
        if owned {
            DestroyIcon(icon);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn truncate_utf16_safely() {
        let mut buf = [0; 5];
        field(&mut buf, "课表🙂新");
        assert_eq!(String::from_utf16(&buf[..4]).unwrap(), "课表🙂");
        field(&mut buf, "课表一🙂");
        assert_eq!(buf[3], 0);
    }
    #[test]
    fn bounded_snapshot() {
        assert_eq!(
            parse("agenda\t7\t一\t二\t三\t四"),
            Some(Command::Agenda(
                7,
                vec!["一".into(), "二".into(), "三".into()]
            ))
        );
        assert_eq!(parse("agenda\t8"), Some(Command::Agenda(8, Vec::new())));
        assert_eq!(
            parse("notice\t3\t标题\t正文"),
            Some(Command::Notify(3, "标题".into(), "正文".into()))
        );
        assert_eq!(parse("notice\t3\t标题"), None);
        assert_eq!(parse("open"), None);
        assert_eq!(parse("unpark"), Some(Command::Unpark));
        assert_eq!(parse("unpark\tbogus"), None);
    }
}
