use crate::{
    menu,
    receiver::{Message, Receiver, CALLBACK, ICON},
    ui_window, Event, Instance,
};
use std::{
    path::PathBuf,
    ptr::{null, null_mut, without_provenance},
};
use windows_sys::Win32::{
    Foundation::{HWND, RECT},
    System::LibraryLoader::GetModuleHandleW,
    UI::{Shell::*, WindowsAndMessaging::*},
};

/// A compact snapshot of the visible card rows. Validation against the current
/// inbox remains the host's responsibility when a menu choice arrives.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TrayRow {
    pub id: i64,
    pub evidence_key: String,
    pub label: String,
}

// Windows counts UTF-16 units, including a final NUL. Preserve full surrogate
// pairs and reserve the ellipsis only when a string is actually truncated.
fn clean(text: &str, limit: usize) -> String {
    let mut value = String::new();
    let mut used = 0;
    if limit == 0 {
        return value;
    }
    for c in text
        .trim_matches(|c: char| c.is_whitespace() || c.is_control())
        .chars()
    {
        let c = if c.is_control() || matches!(c, '\u{2028}' | '\u{2029}') {
            ' '
        } else {
            c
        };
        if used + c.len_utf16() > limit {
            if used == limit {
                value.pop();
            }
            value.push('…');
            break;
        }
        used += c.len_utf16();
        value.push(c);
    }
    value
}

fn field(dst: &mut [u16], text: &str) {
    let mut offset = 0;
    for c in text.chars() {
        if c == '\0' || offset + c.len_utf16() >= dst.len() {
            break;
        }
        offset += c.encode_utf16(&mut dst[offset..]).len();
    }
    dst[offset] = 0;
}

/// Executable resource icons are shared between the frame and tray. The shared
/// system fallback returned by LoadIconW must never be destroyed.
struct Icons {
    large: HICON,
    small: HICON,
    shared: HICON,
}

impl Icons {
    fn load() -> Self {
        // resources.rs embeds the multi-size app icon as resource 1.
        // Load directly from this module, including for Unicode launch paths.
        let module = unsafe { GetModuleHandleW(null()) };
        let load = |x, y| unsafe {
            LoadImageW(
                module,
                without_provenance(1),
                IMAGE_ICON,
                GetSystemMetrics(x),
                GetSystemMetrics(y),
                LR_DEFAULTCOLOR,
            )
        };
        let large = load(SM_CXICON, SM_CYICON);
        let small = load(SM_CXSMICON, SM_CYSMICON);
        let shared = if large.is_null() && small.is_null() {
            unsafe { LoadIconW(null_mut(), IDI_APPLICATION) }
        } else {
            null_mut()
        };
        Self {
            large,
            small,
            shared,
        }
    }

    fn get(&self, size: u32) -> HICON {
        let (first, other) = if size == ICON_BIG {
            (self.large, self.small)
        } else {
            (self.small, self.large)
        };
        if !first.is_null() {
            first
        } else if !other.is_null() {
            other
        } else {
            self.shared
        }
    }
}

impl Drop for Icons {
    fn drop(&mut self) {
        unsafe {
            if !self.large.is_null() {
                DestroyIcon(self.large);
            }
            if !self.small.is_null() && self.small != self.large {
                DestroyIcon(self.small);
            }
        }
    }
}

trait Shell {
    fn send(&self, command: u32, data: &NOTIFYICONDATAW) -> bool;
    fn bounds(&self, hwnd: HWND) -> Option<RECT>;
}

struct Explorer;

impl Shell for Explorer {
    fn send(&self, command: u32, data: &NOTIFYICONDATAW) -> bool {
        unsafe { Shell_NotifyIconW(command, data) != 0 }
    }

    fn bounds(&self, hwnd: HWND) -> Option<RECT> {
        let icon = NOTIFYICONIDENTIFIER {
            cbSize: size_of::<NOTIFYICONIDENTIFIER>() as u32,
            hWnd: hwnd,
            uID: ICON,
            ..Default::default()
        };
        let mut rect = RECT::default();
        (unsafe { Shell_NotifyIconGetRect(&icon, &mut rect) } == 0
            && rect.right > rect.left
            && rect.bottom > rect.top)
            .then_some(rect)
    }
}

/// Main-thread tray, launch receiver and timers. This object is deliberately
/// thread-bound. Callers keep their existing top-level message pump.
pub struct Tray {
    receiver: Receiver,
    directory: PathBuf,
    shell: Option<Box<dyn Shell>>,
    icons: Icons,
    installed: bool,
    reported: bool,
    probe_retries: u8,
    rows: Vec<TrayRow>,
}

impl Tray {
    pub fn new(instance: &Instance) -> Result<Self, String> {
        Self::create(instance, Some(Box::new(Explorer)))
    }

    /// Offline fixtures can exercise the real message pump and activation
    /// protocol without creating a notification icon or sending any balloons.
    pub fn isolated(instance: &Instance) -> Result<Self, String> {
        Self::create(instance, None)
    }

    fn create(instance: &Instance, shell: Option<Box<dyn Shell>>) -> Result<Self, String> {
        let mut tray = Self {
            receiver: Receiver::new(instance)?,
            directory: instance.directory.clone(),
            shell,
            icons: Icons::load(),
            installed: false,
            reported: false,
            probe_retries: 0,
            rows: Vec::new(),
        };
        tray.install();
        tray.reported = tray.installed;
        Ok(tray)
    }

    pub fn installed(&self) -> bool {
        self.installed
    }

    /// Call once per new main frame. Keep the tray alive as long as the frame.
    pub fn set_window_icons(&self, handle: isize) {
        if let Some(hwnd) = ui_window(handle) {
            for size in [ICON_BIG, ICON_SMALL] {
                let icon = self.icons.get(size);
                if !icon.is_null() {
                    unsafe { SendMessageW(hwnd, WM_SETICON, size as usize, icon as isize) };
                }
            }
        }
    }

    fn data(&self) -> NOTIFYICONDATAW {
        NOTIFYICONDATAW {
            cbSize: size_of::<NOTIFYICONDATAW>() as u32,
            hWnd: self.receiver.hwnd,
            uID: ICON,
            ..Default::default()
        }
    }

    fn send(&self, command: u32, data: &NOTIFYICONDATAW) -> bool {
        self.shell
            .as_ref()
            .is_some_and(|shell| shell.send(command, data))
    }

    fn icon(&self, command: u32) -> bool {
        let mut data = self.data();
        data.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP | NIF_SHOWTIP;
        data.uCallbackMessage = CALLBACK;
        data.hIcon = self.icons.get(ICON_SMALL);
        let tip = match self.rows.first() {
            Some(row) => format!("EasyDDL\n最近截止 · {}", row.label),
            None => "EasyDDL".to_owned(),
        };
        field(&mut data.szTip, &tip);
        self.send(command, &data)
    }

    fn install(&mut self) {
        if self.shell.is_none() {
            return;
        }
        let installed = self.icon(NIM_ADD) || self.icon(NIM_MODIFY);
        if installed {
            // Version selection is per registration, including Explorer restarts.
            let mut data = self.data();
            data.Anonymous.uVersion = NOTIFYICON_VERSION_4;
            self.send(NIM_SETVERSION, &data);
        }
        self.receiver.retry_icon(!installed);
        if self.installed != installed {
            self.installed = installed;
            self.receiver.push(Message::Tick);
        }
    }

    pub fn publish(&mut self, rows: &[TrayRow]) {
        let snapshot: Vec<_> = rows
            .iter()
            .take(3)
            .map(|row| {
                let label = clean(&row.label, 55);
                TrayRow {
                    id: row.id,
                    evidence_key: row.evidence_key.clone(),
                    label: if label.is_empty() {
                        "查看事项".into()
                    } else {
                        label
                    },
                }
            })
            .collect();
        if self.rows == snapshot {
            return;
        }
        self.rows = snapshot;
        if !self.installed || !self.icon(NIM_MODIFY) {
            self.install();
        }
    }

    /// True means Windows accepted this specific offer. No delivery state is
    /// written here. Failed offers remain pending for the host to retry.
    pub fn notify(&mut self, title: &str, text: &str) -> bool {
        if !self.installed {
            return false;
        }
        let message = clean(text, 255);
        if message.is_empty() {
            return false; // an empty NIF_INFO would dismiss another balloon
        }
        let mut data = self.data();
        data.uFlags = NIF_INFO;
        data.dwInfoFlags = NIIF_INFO;
        field(&mut data.szInfoTitle, &clean(title, 63));
        field(&mut data.szInfo, &message);
        let accepted = self.send(NIM_MODIFY, &data);
        if !accepted {
            // A successful repair is not an acknowledgement of the failed offer.
            self.install();
        }
        accepted
    }

    /// Drain after DispatchMessageW, including when the main frame is hidden.
    /// All menu choices refer to the exact snapshot used to build that menu.
    pub fn poll_event(&mut self, instance: &mut Instance) -> Option<Event> {
        loop {
            if self.installed != self.reported {
                self.reported = self.installed;
                return Some(Event::TrayChanged(self.installed));
            }
            match self.receiver.next()? {
                Message::Activate => return Some(Event::Activate),
                Message::Tick => return Some(Event::Tick),
                Message::Display => return Some(Event::DisplayChanged),
                Message::Probe if instance.directory == self.directory => {
                    match instance.take_request() {
                        Ok(action) => {
                            self.probe_retries = 0;
                            if action.is_some() {
                                return action;
                            }
                        }
                        // A Java create notification may beat the writer's
                        // close. Retry briefly, then use the normal heartbeat.
                        Err(_) if self.probe_retries < 4 => {
                            self.probe_retries += 1;
                            self.receiver.retry_probe();
                        }
                        Err(_) => {}
                    }
                }
                Message::Restart => self.install(),
                Message::Recover if !self.installed => self.install(),
                Message::Menu(point) if self.installed => {
                    let action = self.receiver.with_menu(|hwnd| {
                        let icon = self.shell.as_ref().and_then(|shell| shell.bounds(hwnd));
                        menu::show(hwnd, &self.rows, point, icon)
                    });
                    // The modal menu may have swallowed a timer or launch wakeup.
                    self.receiver.push(Message::Probe);
                    self.receiver.push(Message::Tick);
                    if action.is_some() {
                        return action;
                    }
                    self.send(NIM_SETFOCUS, &self.data());
                }
                _ => {}
            }
        }
    }
}

impl Drop for Tray {
    fn drop(&mut self) {
        self.send(NIM_DELETE, &self.data());
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{fixture::*, minimize_window, restore_window, wide};
    use std::{
        cell::{Cell, RefCell},
        fs,
        ptr::null,
        rc::Rc,
        time::{Duration, Instant},
    };

    #[derive(Default)]
    struct Trace {
        online: Cell<bool>,
        accept: Cell<bool>,
        sent: RefCell<Vec<(u32, NOTIFYICONDATAW)>>,
    }

    impl Shell for Rc<Trace> {
        fn send(&self, command: u32, data: &NOTIFYICONDATAW) -> bool {
            self.sent.borrow_mut().push((command, *data));
            self.online.get() && (data.uFlags != NIF_INFO || self.accept.get())
        }
        fn bounds(&self, _: HWND) -> Option<RECT> {
            None
        }
    }

    fn text(source: &[u16]) -> String {
        let len = source.iter().position(|unit| *unit == 0).unwrap();
        String::from_utf16(&source[..len]).unwrap()
    }

    #[test]
    fn truncate_on_utf16_boundaries_and_sanitize_line_controls() {
        assert_eq!(clean("\t交作业\n\t明天\0", 12), "交作业  明天");
        assert_eq!(clean("交📚作业", 3), "交…");
        assert_eq!(clean("明天", 2), "明天");
        assert_eq!(clean("📚", 1), "…");
        assert_eq!(clean("📚", 0), "");
        let mut buffer = [0; 5];
        field(&mut buffer, "课表🙂新");
        assert_eq!(text(&buffer), "课表🙂");
        field(&mut buffer, "课表一🙂");
        assert_eq!(text(&buffer), "课表一");
    }

    #[test]
    fn mock_shell_repairs_icon_without_acknowledging_a_failed_balloon() {
        desktop(|| {
            let dir = Temp::new();
            let mut instance = Instance::acquire(&dir.0, &[]).unwrap().unwrap();
            instance.take_startup().unwrap();
            let shell = Rc::new(Trace::default());
            let mut tray = Tray::create(&instance, Some(Box::new(shell.clone()))).unwrap();
            assert!(!tray.installed());
            assert!(!tray.notify("未投递", "后台暂不可用"));
            shell.online.set(true);
            tray.receiver.push(Message::Recover);
            assert_eq!(
                tray.poll_event(&mut instance),
                Some(Event::TrayChanged(true))
            );
            assert!(tray.installed());
            assert_eq!(tray.poll_event(&mut instance), Some(Event::Tick));
            let rows: Vec<_> = (1..=4)
                .map(|id| TrayRow {
                    id,
                    evidence_key: "a".repeat(64),
                    label: format!("  明天   事项{id}📚\0"),
                })
                .collect();
            tray.publish(&rows);
            let count = shell.sent.borrow().len();
            tray.publish(&rows);
            assert_eq!(shell.sent.borrow().len(), count);
            assert_eq!(tray.rows.len(), 3);
            let (op, tip) = *shell.sent.borrow().last().unwrap();
            assert_eq!(op, NIM_MODIFY);
            assert_eq!(tip.uCallbackMessage, CALLBACK);
            assert_eq!(text(&tip.szTip), "EasyDDL\n最近截止 · 明天   事项1📚");
            assert!(!tip.hIcon.is_null());
            assert!(!tray.notify("EasyDDL", " \t\n\0"));
            assert_eq!(shell.sent.borrow().len(), count);
            assert!(!tray.notify("EasyDDL · 即将截止", "物理作业 · 明天"));
            assert!(tray.installed());
            shell.accept.set(true);
            assert!(tray.notify(&"📚".repeat(60), &"课表🙂".repeat(128)));
            let (op, data) = *shell.sent.borrow().last().unwrap();
            assert_eq!(
                (op, data.uFlags, data.dwInfoFlags),
                (NIM_MODIFY, NIF_INFO, NIIF_INFO)
            );
            assert!(text(&data.szInfoTitle).ends_with('…'));
            assert!(text(&data.szInfo).ends_with('…'));
            assert_eq!(
                shell
                    .sent
                    .borrow()
                    .iter()
                    .filter(|(_, data)| data.uFlags == NIF_INFO)
                    .count(),
                2
            );
            shell.online.set(false);
            let restart = unsafe { RegisterWindowMessageW(wide("TaskbarCreated").as_ptr()) };
            unsafe { SendMessageW(tray.receiver.hwnd, restart, 0, 0) };
            assert_eq!(
                tray.poll_event(&mut instance),
                Some(Event::TrayChanged(false))
            );
            assert_eq!(tray.poll_event(&mut instance), Some(Event::DisplayChanged));
            assert_eq!(tray.poll_event(&mut instance), Some(Event::Tick));
            shell.online.set(true);
            unsafe { SendMessageW(tray.receiver.hwnd, restart, 0, 0) };
            assert_eq!(
                tray.poll_event(&mut instance),
                Some(Event::TrayChanged(true))
            );
            let (op, version) = *shell.sent.borrow().last().unwrap();
            assert_eq!(op, NIM_SETVERSION);
            assert_eq!(unsafe { version.Anonymous.uVersion }, NOTIFYICON_VERSION_4);
            drop(tray);
            assert_eq!(shell.sent.borrow().last().unwrap().0, NIM_DELETE);
            assert_eq!(fs::read_dir(&dir.0).unwrap().count(), 1);
        });
    }

    fn next_event(tray: &mut Tray, instance: &mut Instance) -> Event {
        let started = Instant::now();
        let hwnd = tray.receiver.hwnd;
        let mut msg = MSG::default();
        const WATCHDOG: usize = 500;
        assert_ne!(unsafe { SetTimer(hwnd, WATCHDOG, 2500, None) }, 0);
        loop {
            if let Some(event) = tray.poll_event(instance) {
                unsafe { KillTimer(hwnd, WATCHDOG) };
                return event;
            }
            unsafe {
                assert!(GetMessageW(&mut msg, null_mut(), 0, 0) > 0);
                assert!(started.elapsed() < Duration::from_secs(3));
                assert!(
                    !(msg.message == WM_TIMER && msg.wParam == WATCHDOG),
                    "missed wake"
                );
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }
    }

    #[test]
    fn real_directory_watch_rearms_and_preserves_cold_start_clicks() {
        desktop(|| {
            let dir = Temp::new();
            let data = &dir.0;
            fs::write(data.join("standby.view"), marker()).unwrap();
            let mut instance = Instance::acquire(data, &["--background".into()])
                .unwrap()
                .unwrap();
            let signal = data.join("activate.request");
            fs::write(&signal, []).unwrap();
            let mut tray = Tray::isolated(&instance).unwrap();
            assert!(!tray.installed());
            assert!(!tray.notify("EasyDDL", "isolated"));
            instance.take_startup().unwrap();
            assert_eq!(tray.poll_event(&mut instance), Some(Event::Activate));
            for index in 0..5 {
                let temp = data.join("pending");
                fs::write(&temp, format!("--resident-answer {TOKEN} {}", index % 3)).unwrap();
                fs::rename(temp, &signal).unwrap();
                let (id, key) = [(15, "b"), (7, "a"), (9, "c")][index % 3];
                assert_eq!(
                    next_event(&mut tray, &mut instance),
                    Event::Answer {
                        id,
                        evidence_key: key.repeat(64)
                    }
                );
                assert!(!signal.exists());
            }
            assert!(Instance::acquire(data, &["--background".into()])
                .unwrap()
                .is_none());
            assert!(!signal.exists());
            assert!(Instance::acquire(data, &[]).unwrap().is_none());
            assert_eq!(next_event(&mut tray, &mut instance), Event::Activate);
            assert!(!signal.exists());
            unsafe {
                PostMessageW(
                    tray.receiver.hwnd,
                    CALLBACK,
                    0,
                    (ICON << 16 | WM_LBUTTONUP) as isize,
                );
                PostMessageW(
                    tray.receiver.hwnd,
                    CALLBACK,
                    0,
                    (ICON << 16 | NIN_SELECT) as isize,
                );
                PostMessageW(tray.receiver.hwnd, WM_TIMECHANGE, 0, 0);
            }
            assert_eq!(next_event(&mut tray, &mut instance), Event::Tick);
            assert_eq!(next_event(&mut tray, &mut instance), Event::Activate);
            unsafe {
                PostMessageW(tray.receiver.hwnd, WM_TIMECHANGE, 0, 0);
            }
            assert_eq!(next_event(&mut tray, &mut instance), Event::Tick);
            unsafe {
                PostMessageW(
                    tray.receiver.hwnd,
                    CALLBACK,
                    0,
                    (ICON << 16 | NIN_BALLOONUSERCLICK) as isize,
                )
            };
            assert_eq!(next_event(&mut tray, &mut instance), Event::Activate);
            assert_eq!(tray.poll_event(&mut instance), None);
        });
    }

    #[test]
    fn launch_while_writer_still_holds_signal_retries_without_losing_click() {
        use std::os::windows::fs::OpenOptionsExt;
        desktop(|| {
            let dir = Temp::new();
            let mut instance = Instance::acquire(&dir.0, &[]).unwrap().unwrap();
            instance.take_startup().unwrap();
            let path = dir.0.join("activate.request");
            let writer = fs::OpenOptions::new()
                .write(true)
                .create_new(true)
                .share_mode(0)
                .open(&path)
                .unwrap();
            let mut tray = Tray::isolated(&instance).unwrap();
            assert_eq!(tray.poll_event(&mut instance), None);
            assert_eq!(tray.probe_retries, 1);
            drop(writer);
            assert_eq!(next_event(&mut tray, &mut instance), Event::Activate);
            assert_eq!(tray.probe_retries, 0);
            assert!(!path.exists());
        });
    }

    #[test]
    fn private_frame_icons_minimize_restore_and_reopen_preserve_maximized_state() {
        use windows_sys::Win32::UI::Input::KeyboardAndMouse::EnableWindow;
        desktop(|| unsafe {
            let dir = Temp::new();
            let instance = Instance::acquire(&dir.0, &[]).unwrap().unwrap();
            let tray = Tray::isolated(&instance).unwrap();
            let module = GetModuleHandleW(null());
            let class = wide("EasyDDL.Shell.TestFrame");
            let wc = WNDCLASSW {
                hInstance: module,
                lpszClassName: class.as_ptr(),
                lpfnWndProc: Some(DefWindowProcW),
                ..Default::default()
            };
            assert_ne!(RegisterClassW(&wc), 0);
            let frame = CreateWindowExW(
                0,
                class.as_ptr(),
                class.as_ptr(),
                WS_OVERLAPPEDWINDOW,
                60,
                60,
                640,
                480,
                null_mut(),
                null_mut(),
                module,
                null(),
            );
            assert!(!frame.is_null());
            tray.set_window_icons(frame as isize);
            for size in [ICON_BIG, ICON_SMALL] {
                assert_ne!(SendMessageW(frame, WM_GETICON, size as usize, 0), 0);
            }
            ShowWindow(frame, SW_SHOWMAXIMIZED);
            assert_ne!(IsZoomed(frame), 0);
            minimize_window(frame as isize);
            assert_ne!(IsIconic(frame), 0);
            restore_window(frame as isize);
            assert_eq!(IsIconic(frame), 0);
            assert_ne!(IsZoomed(frame), 0);
            ShowWindow(frame, SW_HIDE);
            assert_eq!(IsWindowVisible(frame), 0);
            restore_window(frame as isize);
            assert_ne!(IsWindowVisible(frame), 0);
            assert_ne!(IsZoomed(frame), 0);
            let editor = CreateWindowExW(
                0,
                class.as_ptr(),
                class.as_ptr(),
                WS_POPUP | WS_CAPTION,
                90,
                100,
                300,
                180,
                frame,
                null_mut(),
                module,
                null(),
            );
            assert!(!editor.is_null());
            EnableWindow(frame, 0);
            ShowWindow(editor, SW_SHOW);
            ShowWindow(editor, SW_MINIMIZE);
            assert_ne!(IsIconic(editor), 0);
            restore_window(frame as isize);
            assert_eq!(IsIconic(editor), 0);
            assert_ne!(IsWindowVisible(editor), 0);
            EnableWindow(frame, 1);
            assert_ne!(DestroyWindow(editor), 0);
            assert_ne!(DestroyWindow(frame), 0);
            assert_ne!(UnregisterClassW(class.as_ptr(), module), 0);
        });
    }
}
