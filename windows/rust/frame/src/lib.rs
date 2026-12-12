//! The window procedure is deliberately small. It records input in client
//! DIPs, then the owning loop drains it after DispatchMessage. Neither COM
//! callbacks nor nested native dialogs can alias the application state.
mod dialogs;
pub use dialogs::{ask_files, copy, notification_settings, open_https, show_error};
use std::{
    cell::{Cell, RefCell},
    collections::VecDeque,
    ffi::OsStr,
    marker::PhantomData,
    mem::size_of,
    os::windows::ffi::OsStrExt,
    ptr::{null, null_mut},
    rc::Rc,
};
use windows_sys::Win32::UI::Controls::WM_MOUSELEAVE;
use windows_sys::Win32::{
    Foundation::*,
    Graphics::Gdi::*,
    System::{
        LibraryLoader::GetModuleHandleW,
        Ole::{OleInitialize, OleUninitialize},
    },
    UI::{HiDpi::*, Input::KeyboardAndMouse::*, WindowsAndMessaging::*},
};

pub const WAKE: u32 = WM_APP + 0x41;
const FRAME_TIMER: usize = 161;
const HEARTBEAT: usize = 162;
const WINDOW_CLASS: *const u16 = windows_sys::w!("EasyDDL.Window");
const CHILD_CLASS: *const u16 = windows_sys::w!("EasyDDL.Embedded");
const STYLE: u32 = WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN;

pub fn wide(text: impl AsRef<OsStr>) -> Vec<u16> {
    text.as_ref().encode_wide().chain(Some(0)).collect()
}
#[derive(Clone, Copy, Default, Debug, PartialEq)]
pub struct Point {
    pub x: f32,
    pub y: f32,
}
impl Point {
    pub fn distance(self, other: Self) -> f32 {
        (self.x - other.x).hypot(self.y - other.y)
    }
}
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Event {
    Redraw,
    Resize,
    Move(Point),
    Leave,
    Down(Point),
    Up(Point),
    CaptureLost,
    Right(Point),
    Wheel {
        at: Point,
        ticks: f32,
        horizontal: bool,
    },
    Key {
        key: u16,
        ctrl: bool,
        shift: bool,
        repeat: bool,
    },
    Focus(bool),
    Theme,
    Close,
    Quit,
    Minimized,
    Tick,
    Frame,
    Wake,
}

thread_local! {
    static INPUT: RefCell<VecDeque<Event>> = const {RefCell::new(VecDeque::new())};
    static TRACKING: Cell<bool> = const {Cell::new(false)};
    static CURSOR: Cell<Cursor> = const {Cell::new(Cursor::Arrow)};
    static MINIMUM: Cell<(i32,i32)> = const {Cell::new((540,460))};
    static INTERACTIVE: Cell<bool> = const {Cell::new(false)};
    static ON_RESIZE: RefCell<Option<Box<dyn FnMut()>>> = const {RefCell::new(None)};
}
fn enqueue(v: Event) {
    INPUT.with_borrow_mut(|q| {
        if matches!(
            v,
            Event::Redraw | Event::Frame | Event::Wake | Event::Resize
        ) && q.contains(&v)
        {
            return;
        }
        if matches!(v, Event::Move(_)) && matches!(q.back(), Some(Event::Move(_))) {
            q.pop_back();
        }
        q.push_back(v);
    });
}
pub fn poll() -> Option<Event> {
    INPUT.with_borrow_mut(VecDeque::pop_front)
}
pub fn live_resize(callback: impl FnMut() + 'static) {
    ON_RESIZE.with_borrow_mut(|h| *h = Some(Box::new(callback)))
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Cursor {
    #[default]
    Arrow,
    Hand,
    Resize,
    Drag,
}
impl Cursor {
    pub fn set(self) {
        if CURSOR.replace(self) != self {
            unsafe { self.apply() };
        }
    }
    unsafe fn apply(self) {
        SetCursor(LoadCursorW(
            null_mut(),
            match self {
                Cursor::Arrow => IDC_ARROW,
                Cursor::Hand => IDC_HAND,
                Cursor::Resize => IDC_SIZEWE,
                Cursor::Drag => IDC_SIZEALL,
            },
        ));
    }
}

fn signed_low(v: isize) -> i32 {
    v as i16 as i32
}
fn signed_high(v: isize) -> i32 {
    (v >> 16) as i16 as i32
}
unsafe fn window_scale(hwnd: HWND) -> f32 {
    let dpi = GetDpiForWindow(hwnd);
    if dpi == 0 {
        1.0
    } else {
        dpi as f32 / 96.0
    }
}
unsafe fn point(hwnd: HWND, l: LPARAM, screen: bool) -> Point {
    let mut p = POINT {
        x: signed_low(l),
        y: signed_high(l),
    };
    if screen {
        ScreenToClient(hwnd, &mut p);
    }
    let scale = window_scale(hwnd);
    Point {
        x: p.x as f32 / scale,
        y: p.y as f32 / scale,
    }
}
unsafe fn pressed(key: u16) -> bool {
    GetKeyState(key as i32) < 0
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    match msg {
        WM_ERASEBKGND => return 1,
        WM_GETMINMAXINFO if l != 0 => {
            let info = &mut *(l as *mut MINMAXINFO);
            let (width, height) = MINIMUM.get();
            let scale = window_scale(hwnd);
            info.ptMinTrackSize = POINT {
                x: (width as f32 * scale).round() as i32,
                y: (height as f32 * scale).round() as i32,
            };
            return 0;
        }
        WM_PAINT => {
            let mut ps = PAINTSTRUCT::default();
            BeginPaint(hwnd, &mut ps);
            EndPaint(hwnd, &ps);
            enqueue(Event::Redraw);
            return 0;
        }
        WM_DPICHANGED if l != 0 => {
            let next = *(l as *const RECT);
            SetWindowPos(
                hwnd,
                null_mut(),
                next.left,
                next.top,
                next.right - next.left,
                next.bottom - next.top,
                SWP_NOZORDER | SWP_NOACTIVATE,
            );
            enqueue(Event::Resize);
            return 0;
        }
        WM_SIZE => {
            if w == SIZE_MINIMIZED as usize {
                enqueue(Event::Minimized)
            } else {
                enqueue(Event::Resize);
                if INTERACTIVE.get() {
                    ON_RESIZE.with(|cb| {
                        if let Ok(mut slot) = cb.try_borrow_mut() {
                            if let Some(f) = slot.as_mut() {
                                f();
                            }
                        }
                    });
                }
            }
            return 0;
        }
        WM_ENTERSIZEMOVE => INTERACTIVE.set(true),
        WM_EXITSIZEMOVE => {
            INTERACTIVE.set(false);
            enqueue(Event::Resize);
        }
        WM_CLOSE => {
            enqueue(Event::Close);
            return 0;
        }
        WM_ENDSESSION if w != 0 => {
            enqueue(Event::Quit);
            return 0;
        }
        WM_SETCURSOR if l as u16 == HTCLIENT as u16 && w == hwnd as usize => {
            CURSOR.get().apply();
            return 1;
        }
        WM_MOUSEMOVE => {
            if !TRACKING.replace(true) {
                let mut req = TRACKMOUSEEVENT {
                    cbSize: size_of::<TRACKMOUSEEVENT>() as u32,
                    dwFlags: TME_LEAVE,
                    hwndTrack: hwnd,
                    dwHoverTime: 0,
                };
                TrackMouseEvent(&mut req);
            }
            enqueue(Event::Move(point(hwnd, l, false)));
            return 0;
        }
        WM_MOUSELEAVE => {
            TRACKING.set(false);
            enqueue(Event::Leave);
            return 0;
        }
        WM_LBUTTONDOWN | WM_LBUTTONDBLCLK => {
            SetFocus(hwnd);
            SetCapture(hwnd);
            enqueue(Event::Down(point(hwnd, l, false)));
            return 0;
        }
        WM_LBUTTONUP => {
            enqueue(Event::Up(point(hwnd, l, false)));
            if GetCapture() == hwnd {
                ReleaseCapture();
            }
            return 0;
        }
        WM_CAPTURECHANGED => {
            enqueue(Event::CaptureLost);
            return 0;
        }
        WM_RBUTTONUP => {
            enqueue(Event::Right(point(hwnd, l, false)));
            return 0;
        }
        WM_MOUSEWHEEL | WM_MOUSEHWHEEL => {
            let horizontal = msg == WM_MOUSEHWHEEL;
            let d = signed_high(w as isize) as f32 / 120.0;
            enqueue(Event::Wheel {
                at: point(hwnd, l, true),
                ticks: if horizontal { d } else { -d },
                horizontal,
            });
            return 0;
        }
        WM_KEYDOWN => {
            enqueue(Event::Key {
                key: w as u16,
                ctrl: pressed(VK_CONTROL),
                shift: pressed(VK_SHIFT),
                repeat: l & (1 << 30) != 0,
            });
            return 0;
        }
        WM_ACTIVATE => enqueue(Event::Focus(w as u16 != WA_INACTIVE as u16)),
        WM_THEMECHANGED | WM_SETTINGCHANGE | WM_SYSCOLORCHANGE => enqueue(Event::Theme),
        WM_TIMER if w == HEARTBEAT => {
            enqueue(Event::Tick);
            return 0;
        }
        WM_TIMER if w == FRAME_TIMER => {
            enqueue(Event::Frame);
            return 0;
        }
        WAKE => {
            enqueue(Event::Wake);
            return 0;
        }
        _ => {}
    }
    DefWindowProcW(hwnd, msg, w, l)
}

/// Wake the UI without blocking the writer on painting or window destruction.
pub fn wake(hwnd: isize) {
    unsafe {
        PostMessageW(hwnd as HWND, WAKE, 0, 0);
    }
}
pub struct Apartment(PhantomData<Rc<()>>);
impl Apartment {
    pub fn init() -> Result<Self, String> {
        unsafe {
            SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
            if OleInitialize(null()) < 0 {
                return Err("无法初始化 Windows 桌面组件。".into());
            }
            let instance = GetModuleHandleW(null());
            for (name, main) in [(WINDOW_CLASS, true), (CHILD_CLASS, false)] {
                let cls = WNDCLASSW {
                    hInstance: instance,
                    lpfnWndProc: if main {
                        Some(wndproc)
                    } else {
                        Some(DefWindowProcW)
                    },
                    lpszClassName: name,
                    hCursor: LoadCursorW(null_mut(), IDC_ARROW),
                    hIcon: LoadIconW(instance, 1usize as _),
                    ..Default::default()
                };
                if RegisterClassW(&cls) == 0 && GetLastError() != ERROR_CLASS_ALREADY_EXISTS {
                    OleUninitialize();
                    return Err("无法注册 EasyDDL 窗口。".into());
                }
            }
            Ok(Self(PhantomData))
        }
    }
}
impl Drop for Apartment {
    fn drop(&mut self) {
        unsafe {
            OleUninitialize();
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Viewport {
    pub width: u32,
    pub height: u32,
    pub scale: f32,
}
impl Viewport {
    pub fn logical(self) -> (f32, f32) {
        (
            self.width as f32 / self.scale,
            self.height as f32 / self.scale,
        )
    }
}

pub struct Window {
    hwnd: HWND,
    embedded: HWND,
    pulse: Cell<u32>,
    animation: Cell<bool>,
    _thread: PhantomData<Rc<()>>,
}

impl Window {
    pub fn new(width: i32, height: i32) -> Result<Self, String> {
        unsafe {
            let mut pointer = POINT::default();
            GetCursorPos(&mut pointer);
            let monitor = MonitorFromPoint(pointer, MONITOR_DEFAULTTOPRIMARY);
            let mut info = MONITORINFO {
                cbSize: size_of::<MONITORINFO>() as _,
                ..Default::default()
            };
            if GetMonitorInfoW(monitor, &mut info) == 0 {
                return Err("无法获取显示器信息。".into());
            }
            let mut dpi = 96u32;
            let mut y = 96u32;
            GetDpiForMonitor(monitor, MDT_EFFECTIVE_DPI, &mut dpi, &mut y);
            let scale = dpi.max(96) as f32 / 96.0;
            let rc = info.rcWork;
            let (sw, sh) = (rc.right - rc.left, rc.bottom - rc.top);
            let mut desired = RECT {
                left: 0,
                top: 0,
                right: (width as f32 * scale).round() as _,
                bottom: (height as f32 * scale).round() as _,
            };
            AdjustWindowRectExForDpi(&mut desired, STYLE, 0, 0, dpi);
            let (cw, ch) = (desired.right - desired.left, desired.bottom - desired.top);
            let (cw, ch) = (
                cw.min((sw - 42).max(sw * 9 / 10)),
                ch.min((sh - 38).max(sh * 9 / 10)),
            );
            MINIMUM.set((
                540.min((sw as f32 / scale) as i32),
                460.min((sh as f32 / scale) as i32),
            ));
            let instance = GetModuleHandleW(null());
            let hwnd = CreateWindowExW(
                0,
                WINDOW_CLASS,
                windows_sys::w!("EasyDDL"),
                STYLE,
                rc.left + (sw - cw) / 2,
                rc.top + (sh - ch) / 2,
                cw,
                ch,
                null_mut(),
                null_mut(),
                instance,
                null(),
            );
            if hwnd.is_null() {
                return Err("无法打开 EasyDDL 窗口。".into());
            }
            let embedded = CreateWindowExW(
                0,
                CHILD_CLASS,
                windows_sys::w!("课程平台"),
                WS_CHILD | WS_CLIPCHILDREN | WS_CLIPSIBLINGS,
                0,
                0,
                1,
                1,
                hwnd,
                null_mut(),
                instance,
                null(),
            );
            if embedded.is_null() {
                DestroyWindow(hwnd);
                return Err("无法创建课程显示区域。".into());
            }
            Ok(Self {
                hwnd,
                embedded,
                pulse: Cell::new(0),
                animation: Cell::new(false),
                _thread: PhantomData,
            })
        }
    }
    pub fn hwnd(&self) -> isize {
        self.hwnd as isize
    }
    pub fn embedded(&self) -> isize {
        self.embedded as isize
    }
    pub fn frame(&self) -> Viewport {
        unsafe {
            let mut rc = RECT::default();
            GetClientRect(self.hwnd, &mut rc);
            Viewport {
                width: rc.right.max(1) as _,
                height: rc.bottom.max(1) as _,
                scale: window_scale(self.hwnd),
            }
        }
    }
    pub fn focused(&self) -> bool {
        unsafe { GetForegroundWindow() == self.hwnd }
    }
    pub fn focus(&self) {
        unsafe {
            SetFocus(self.hwnd);
        }
    }
    pub fn visible(&self) -> bool {
        unsafe { IsWindowVisible(self.hwnd) != 0 && IsIconic(self.hwnd) == 0 }
    }
    pub fn show(&self) {
        unsafe {
            ShowWindow(
                self.hwnd,
                if IsIconic(self.hwnd) != 0 {
                    SW_RESTORE
                } else {
                    SW_SHOW
                },
            );
        }
    }
    pub fn hide(&self) {
        unsafe {
            ShowWindow(self.hwnd, SW_HIDE);
        }
    }
    pub fn invalidate(&self) {
        unsafe {
            InvalidateRect(self.hwnd, null(), 0);
        }
    }
    pub fn position_child(&self, bounds: Option<(f32, f32, f32, f32)>, scale: f32) {
        unsafe {
            if let Some((x, y, w, h)) = bounds {
                let px = |n: f32| (n * scale).round() as i32;
                let mut old = RECT::default();
                GetWindowRect(self.embedded, &mut old);
                let mut rel = POINT {
                    x: old.left,
                    y: old.top,
                };
                ScreenToClient(self.hwnd, &mut rel);
                if rel.x != px(x)
                    || rel.y != px(y)
                    || old.right - old.left != px(w)
                    || old.bottom - old.top != px(h)
                    || IsWindowVisible(self.embedded) == 0
                {
                    SetWindowPos(
                        self.embedded,
                        HWND_TOP,
                        px(x),
                        px(y),
                        px(w).max(1),
                        px(h).max(1),
                        SWP_NOACTIVATE | SWP_SHOWWINDOW,
                    );
                }
            } else if IsWindowVisible(self.embedded) != 0 {
                ShowWindow(self.embedded, SW_HIDE);
            }
        }
    }
    pub fn animate(&self, run: bool) {
        if self.animation.replace(run) == run {
            return;
        }
        unsafe {
            if run {
                SetTimer(self.hwnd, FRAME_TIMER, 10, None);
            } else {
                KillTimer(self.hwnd, FRAME_TIMER);
            }
        }
    }
    pub fn heartbeat(&self, ms: u32) {
        if self.pulse.replace(ms) == ms {
            return;
        }
        unsafe {
            if ms == 0 {
                KillTimer(self.hwnd, HEARTBEAT);
            } else {
                SetTimer(self.hwnd, HEARTBEAT, ms, None);
            }
        }
    }
}
impl Drop for Window {
    fn drop(&mut self) {
        ON_RESIZE.with_borrow_mut(|h| *h = None);
        unsafe {
            DestroyWindow(self.hwnd);
        }
    }
}

pub fn dispatch() -> bool {
    unsafe {
        let mut m = MSG::default();
        if GetMessageW(&mut m, null_mut(), 0, 0) <= 0 {
            return false;
        }
        TranslateMessage(&m);
        DispatchMessageW(&m);
        true
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn pointer_coordinates_preserve_negative_monitor_origins() {
        let xy = 0xffe3_ff81u32 as isize;
        assert_eq!(signed_low(xy), -127);
        assert_eq!(signed_high(xy), -29);
    }
    #[test]
    fn event_queue_coalesces_only_contiguous_moves() {
        let a = Point { x: 3.0, y: 5.0 };
        let b = Point { x: 7.0, y: 9.0 };
        for v in [
            Event::Move(a),
            Event::Move(b),
            Event::Down(b),
            Event::Move(a),
            Event::Frame,
            Event::Frame,
        ] {
            enqueue(v);
        }
        assert_eq!(poll(), Some(Event::Move(b)));
        assert_eq!(poll(), Some(Event::Down(b)));
        assert_eq!(poll(), Some(Event::Move(a)));
        assert_eq!(poll(), Some(Event::Frame));
        assert_eq!(poll(), None);
    }
}
