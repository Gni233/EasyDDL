//! The receiver is a hidden top-level window so it receives system broadcasts.
//! WndProc only queues small values. Explorer and the menu can run nested
//! message loops, so no user callback or mutable Tray ever enters WndProc.

use crate::{wide, Instance};
use std::{
    cell::{Cell, RefCell},
    collections::VecDeque,
    ffi::c_void,
    path::Path,
    ptr::{null, null_mut},
    rc::Rc,
};
use windows_sys::Win32::{
    Foundation::*,
    Storage::FileSystem::*,
    System::{LibraryLoader::GetModuleHandleW, Threading::*},
    UI::{
        Shell::{NIN_BALLOONUSERCLICK, NIN_SELECT},
        WindowsAndMessaging::*,
    },
};

const CLASS: &str = "EasyDDL.Rust.Receiver";
pub(crate) const ICON: u32 = 1;
pub(crate) const CALLBACK: u32 = WM_APP + 1;
const ACTIVATION: u32 = WM_APP + 2;
const CHANGED: u32 = WM_APP + 3;
const FOCUS: u32 = WM_APP + 4;
const HEARTBEAT: usize = 1;
const RETRY: usize = 2;
const FALLBACK: usize = 3;
const PROBE_AGAIN: usize = 4;
const NIN_KEYSELECT: u32 = NIN_SELECT | 1;

/// Grant only the receiver for this lock file permission to come forward. The
/// file signal also works before a window exists and with the .173 Java owner.
pub(crate) fn existing(identity: &str, foreground: bool) -> HWND {
    if identity.is_empty() {
        return null_mut();
    }
    unsafe {
        let hwnd = FindWindowW(wide(CLASS).as_ptr(), wide(identity).as_ptr());
        if foreground && !hwnd.is_null() {
            let mut pid = 0;
            if GetWindowThreadProcessId(hwnd, &mut pid) != 0 && pid != 0 {
                AllowSetForegroundWindow(pid);
            }
        }
        hwnd
    }
}

pub(crate) fn wake(hwnd: HWND, queued: bool, foreground: bool) {
    if !hwnd.is_null() && (queued || foreground) {
        unsafe { PostMessageW(hwnd, if queued { ACTIVATION } else { FOCUS }, 0, 0) };
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Message {
    Probe,
    Changed,
    Tick,
    Display,
    Restart,
    Recover,
    Activate,
    Menu(Option<(i32, i32)>),
}

/// Version 4 mouse callbacks carry signed physical coordinates. wParam is
/// undefined for WM_CONTEXTMENU, so anchor that path to the icon rectangle.
fn click(w: WPARAM, l: LPARAM) -> Option<Message> {
    let encoded = l as u32;
    let modern = encoded >> 16 == ICON;
    if !modern && (encoded >> 16 != 0 || w != ICON as usize) {
        return None;
    }
    match encoded & 0xffff {
        WM_LBUTTONUP | NIN_SELECT | NIN_KEYSELECT | NIN_BALLOONUSERCLICK => Some(Message::Activate),
        WM_RBUTTONUP if modern => {
            let point = (w as i16 as i32, (w >> 16) as i16 as i32);
            Some(Message::Menu((point != (-1, -1)).then_some(point)))
        }
        WM_CONTEXTMENU if modern => Some(Message::Menu(None)),
        WM_RBUTTONUP if !modern => {
            let mut p = POINT::default();
            let ok = unsafe { GetCursorPos(&mut p) } != 0;
            Some(Message::Menu(ok.then_some((p.x, p.y))))
        }
        _ => None,
    }
}

struct Mailbox {
    taskbar: u32,
    menu_open: Cell<bool>,
    focus_posted: Cell<bool>,
    queue: RefCell<VecDeque<Message>>,
}

impl Mailbox {
    fn post_focus(&self, hwnd: HWND) {
        // Mouse-up and select can describe one click. Post behind the
        // remaining shell callbacks so the frame is raised only once.
        if self.focus_posted.get() {
            return;
        }
        if unsafe { PostMessageW(hwnd, FOCUS, 0, 0) } != 0 {
            self.focus_posted.set(true);
        } else {
            self.push(hwnd, Message::Activate);
        }
    }

    fn push(&self, hwnd: HWND, event: Message) {
        // Explorer may send WM_RBUTTONUP followed by WM_CONTEXTMENU for a
        // single gesture, even while the popup's nested pump is running.
        if matches!(event, Message::Menu(_)) && self.menu_open.get() {
            return;
        }
        let Ok(mut queue) = self.queue.try_borrow_mut() else {
            return;
        };
        // System broadcasts may arrive in bursts. At most one event of each
        // type is outstanding, including right clicks at different positions.
        if queue
            .iter()
            .any(|e| std::mem::discriminant(e) == std::mem::discriminant(&event))
        {
            return;
        }
        let first = queue.is_empty();
        queue.push_back(event);
        drop(queue);
        if first {
            // A SendMessage broadcast can be dispatched *inside* GetMessage.
            // A posted wake-up also gets us back out of that wait.
            unsafe { PostMessageW(hwnd, WM_NULL, 0, 0) };
        }
    }
}

unsafe extern "system" fn window(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    if msg == WM_NCCREATE {
        let ptr = (*(l as *const CREATESTRUCTW)).lpCreateParams;
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, ptr as isize);
        if ptr.is_null() || GetWindowLongPtrW(hwnd, GWLP_USERDATA) != ptr as isize {
            return 0;
        }
        // DefWindowProc initializes the title used by a later FindWindowW.
        return DefWindowProcW(hwnd, msg, w, l);
    }
    if msg == WM_NCDESTROY {
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
    }
    // The Receiver's Rc stays live until DestroyWindow returns, and all
    // access to this allocation is on the creating thread.
    let ptr = GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *const Mailbox;
    let Some(mailbox) = ptr.as_ref() else {
        return DefWindowProcW(hwnd, msg, w, l);
    };
    match msg {
        CALLBACK => match click(w, l) {
            Some(Message::Activate) => mailbox.post_focus(hwnd),
            Some(event) => mailbox.push(hwnd, event),
            None => {}
        },
        ACTIVATION => mailbox.push(hwnd, Message::Probe),
        FOCUS => {
            mailbox.focus_posted.set(false);
            mailbox.push(hwnd, Message::Activate);
        }
        CHANGED => mailbox.push(hwnd, Message::Changed),
        WM_TIMER if w == RETRY => mailbox.push(hwnd, Message::Recover),
        WM_TIMER if w == FALLBACK => mailbox.push(hwnd, Message::Probe),
        WM_TIMER if w == PROBE_AGAIN => {
            KillTimer(hwnd, PROBE_AGAIN);
            mailbox.push(hwnd, Message::Probe);
        }
        WM_TIMER if w == HEARTBEAT => {
            mailbox.push(hwnd, Message::Probe);
            mailbox.push(hwnd, Message::Recover);
            mailbox.push(hwnd, Message::Tick);
        }
        WM_DISPLAYCHANGE | WM_DPICHANGED | WM_SETTINGCHANGE => {
            mailbox.push(hwnd, Message::Display);
            mailbox.push(hwnd, Message::Tick);
        }
        WM_TIMECHANGE => mailbox.push(hwnd, Message::Tick),
        WM_POWERBROADCAST => {
            mailbox.push(hwnd, Message::Tick);
            return 1;
        }
        WM_CLOSE => {} // The main frame owns shutdown and unsaved-work checks.
        id if id != 0 && id == mailbox.taskbar => {
            mailbox.push(hwnd, Message::Restart);
            mailbox.push(hwnd, Message::Display);
            mailbox.push(hwnd, Message::Tick);
        }
        _ => return DefWindowProcW(hwnd, msg, w, l),
    }
    0
}

/// A one-shot threadpool wait consumes no dedicated thread while idle.
/// Its callback only posts to this receiver. Disarm and drain before destroying
/// the HWND. The UI thread re-arms before reading to avoid a lost activation.
struct Watch {
    change: HANDLE,
    wait: PTP_WAIT,
}

unsafe extern "system" fn changed(
    _: PTP_CALLBACK_INSTANCE,
    hwnd: *mut c_void,
    _: PTP_WAIT,
    _: u32,
) {
    PostMessageW(hwnd, CHANGED, 0, 0);
}

impl Watch {
    fn start(hwnd: HWND, directory: &Path) -> Option<Self> {
        unsafe {
            let change = FindFirstChangeNotificationW(
                wide(directory).as_ptr(),
                0,
                FILE_NOTIFY_CHANGE_FILE_NAME,
            );
            if change.is_null() || change == INVALID_HANDLE_VALUE {
                return None;
            }
            let wait = CreateThreadpoolWait(Some(changed), hwnd, null());
            if wait == 0 {
                FindCloseChangeNotification(change);
                return None;
            }
            SetThreadpoolWait(wait, change, null());
            Some(Self { change, wait })
        }
    }

    fn rearm(&self) -> bool {
        unsafe {
            if FindNextChangeNotification(self.change) == 0 {
                return false;
            }
            SetThreadpoolWait(self.wait, self.change, null());
        }
        true
    }
}

impl Drop for Watch {
    fn drop(&mut self) {
        unsafe {
            SetThreadpoolWait(self.wait, null_mut(), null());
            WaitForThreadpoolWaitCallbacks(self.wait, 1);
            CloseThreadpoolWait(self.wait);
            FindCloseChangeNotification(self.change);
        }
    }
}

pub(crate) struct Receiver {
    pub(crate) hwnd: HWND,
    mailbox: Rc<Mailbox>,
    watch: Option<Watch>,
}

impl Receiver {
    pub(crate) fn new(instance: &Instance) -> Result<Self, String> {
        let class = wide(CLASS);
        unsafe {
            let module = GetModuleHandleW(null());
            let wc = WNDCLASSW {
                lpfnWndProc: Some(window),
                hInstance: module,
                lpszClassName: class.as_ptr(),
                ..Default::default()
            };
            if RegisterClassW(&wc) == 0 && GetLastError() != ERROR_CLASS_ALREADY_EXISTS {
                return Err("无法注册 EasyDDL 后台窗口。".into());
            }
            let mailbox = Rc::new(Mailbox {
                taskbar: RegisterWindowMessageW(wide("TaskbarCreated").as_ptr()),
                menu_open: Cell::default(),
                focus_posted: Cell::default(),
                queue: RefCell::default(),
            });
            let hwnd = CreateWindowExW(
                WS_EX_TOOLWINDOW,
                class.as_ptr(),
                wide(&instance.identity).as_ptr(),
                WS_POPUP,
                0,
                0,
                0,
                0,
                null_mut(),
                null_mut(),
                module,
                Rc::as_ptr(&mailbox).cast(),
            );
            if hwnd.is_null() {
                return Err("无法创建 EasyDDL 后台窗口。".into());
            }
            let receiver = Self {
                hwnd,
                mailbox,
                watch: Watch::start(hwnd, &instance.directory),
            };
            if SetTimer(hwnd, HEARTBEAT, 30_000, None) == 0 {
                return Err("无法启动 EasyDDL 后台检查。".into());
            }
            if receiver.watch.is_none() {
                SetTimer(hwnd, FALLBACK, 1_000, None);
            }
            // A launch could have arrived before window or watch creation.
            receiver.push(Message::Probe);
            Ok(receiver)
        }
    }

    pub(crate) fn push(&self, message: Message) {
        self.mailbox.push(self.hwnd, message);
    }

    pub(crate) fn next(&mut self) -> Option<Message> {
        let msg = self.mailbox.queue.borrow_mut().pop_front()?;
        if msg == Message::Changed {
            if self.watch.as_ref().is_some_and(|watch| !watch.rearm()) {
                self.watch = None;
                unsafe { SetTimer(self.hwnd, FALLBACK, 1_000, None) };
            }
            return Some(Message::Probe);
        }
        Some(msg)
    }

    pub(crate) fn retry_icon(&self, retry: bool) {
        unsafe {
            if retry {
                SetTimer(self.hwnd, RETRY, 3_000, None);
            } else {
                KillTimer(self.hwnd, RETRY);
            }
        }
    }

    pub(crate) fn retry_probe(&self) {
        unsafe { SetTimer(self.hwnd, PROBE_AGAIN, 150, None) };
    }

    pub(crate) fn with_menu<R>(&self, show: impl FnOnce(HWND) -> R) -> R {
        self.mailbox.menu_open.set(true);
        let result = show(self.hwnd);
        self.mailbox.menu_open.set(false);
        result
    }
}

impl Drop for Receiver {
    fn drop(&mut self) {
        self.watch = None;
        unsafe {
            for timer in [HEARTBEAT, RETRY, FALLBACK, PROBE_AGAIN] {
                KillTimer(self.hwnd, timer);
            }
            DestroyWindow(self.hwnd);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fixture::{desktop, Temp};

    #[test]
    fn version_four_callbacks_use_signed_coordinates_and_one_click_path() {
        let v4 = |message: u32| (message | ICON << 16) as LPARAM;
        let coords = (-1880i16 as u16 as usize) | ((-32i16 as u16 as usize) << 16);
        assert_eq!(
            click(coords, v4(WM_RBUTTONUP)),
            Some(Message::Menu(Some((-1880, -32))))
        );
        assert_eq!(
            click(usize::MAX, v4(WM_CONTEXTMENU)),
            Some(Message::Menu(None))
        );
        assert_eq!(click(coords, v4(WM_CONTEXTMENU)), Some(Message::Menu(None)));
        assert_eq!(click(coords, v4(WM_LBUTTONUP)), Some(Message::Activate));
        for message in [NIN_SELECT, NIN_KEYSELECT, NIN_BALLOONUSERCLICK] {
            assert_eq!(click(coords, v4(message)), Some(Message::Activate));
        }
        assert_eq!(
            click(ICON as usize, WM_LBUTTONUP as isize),
            Some(Message::Activate)
        );
        assert_eq!(click(2, WM_LBUTTONUP as isize), None);
        assert_eq!(click(coords, (NIN_SELECT | 2 << 16) as isize), None);
    }

    #[test]
    fn receiver_is_hidden_discoverable_and_coalesces_broadcasts() {
        desktop(|| {
            let dir = Temp::new();
            let instance = Instance::acquire(&dir.0, &[]).unwrap().unwrap();
            let mut receiver = Receiver::new(&instance).unwrap();
            assert!(receiver.watch.is_some());
            assert_eq!(receiver.next(), Some(Message::Probe));
            assert_eq!(receiver.next(), None);
            let hwnd = receiver.hwnd;
            assert_eq!(unsafe { IsWindowVisible(hwnd) }, 0);
            assert_eq!(existing(&instance.identity, false), hwnd);
            unsafe {
                assert_eq!(
                    SendMessageW(hwnd, WM_POWERBROADCAST, PBT_APMRESUMEAUTOMATIC as usize, 0),
                    1
                );
                SendMessageW(hwnd, WM_TIMECHANGE, 0, 0);
                SendMessageW(hwnd, WM_SETTINGCHANGE, 0, 0);
                SendMessageW(hwnd, WM_DISPLAYCHANGE, 0, 0);
            }
            assert_eq!(receiver.next(), Some(Message::Tick));
            assert_eq!(receiver.next(), Some(Message::Display));
            assert_eq!(receiver.next(), None);
            assert_ne!(receiver.mailbox.taskbar, 0);
            unsafe {
                SendMessageW(hwnd, receiver.mailbox.taskbar, 0, 0);
                SendMessageW(hwnd, WM_TIMER, HEARTBEAT, 0);
                SendMessageW(hwnd, WM_CLOSE, 0, 0);
            }
            assert_eq!(receiver.next(), Some(Message::Restart));
            assert_eq!(receiver.next(), Some(Message::Display));
            assert_eq!(receiver.next(), Some(Message::Tick));
            assert_eq!(receiver.next(), Some(Message::Probe));
            assert_eq!(receiver.next(), Some(Message::Recover));
            assert_eq!(receiver.next(), None);
            assert_ne!(unsafe { IsWindow(hwnd) }, 0);
            receiver.with_menu(|hwnd| unsafe {
                SendMessageW(hwnd, CALLBACK, 0, (ICON << 16 | WM_CONTEXTMENU) as isize);
            });
            assert_eq!(receiver.next(), None);
            drop(receiver);
            assert_eq!(unsafe { IsWindow(hwnd) }, 0);
            assert!(existing(&instance.identity, false).is_null());
        });
    }
}
