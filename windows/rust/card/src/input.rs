//! Native callbacks only touch this small UI-thread mailbox. Opening an item,
//! writing settings or changing Explorer ownership happens after dispatch.
//! Never hold a mutable borrow across a Win32 call that can re-enter a handler.
use crate::{
    placement::{Bounds, Point, Scale},
    view::{Action, Hit, Interaction, Layout},
    CardEvent,
};
use easyddl_reminders::CardRow;
use std::{
    cell::{Cell, RefCell},
    collections::VecDeque,
    mem::size_of,
    ptr::{null, null_mut},
    rc::Rc,
};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::*,
        Graphics::Gdi::{MapWindowPoints, ScreenToClient, ValidateRect},
        UI::{
            Controls::WM_MOUSELEAVE,
            Input::KeyboardAndMouse::*,
            Shell::{DefSubclassProc, RemoveWindowSubclass, SetWindowSubclass},
            WindowsAndMessaging::*,
        },
    },
};

pub(crate) const PAINT: u8 = 1;
pub(crate) const PLACE: u8 = 2;
pub(crate) const SAVE: u8 = 4;
pub(crate) const OWNER: u8 = 8;
pub(crate) const CLOSE: u8 = 16;
pub(crate) const MAINTENANCE: usize = 1;

#[derive(Clone, Copy)]
struct Drag {
    origin: Point,
    offset: Point,
    moved: bool,
}

pub(crate) struct Input {
    pub hwnd: Cell<HWND>,
    pub layout: Cell<Layout>,
    pub rows: RefCell<Rc<[CardRow]>>,
    pub presented: Cell<bool>,
    pub pending: Cell<u8>,
    pub state: Cell<Interaction>,
    pub closing: Cell<bool>,
    events: Cell<VecDeque<CardEvent>>,
    drag: Cell<Option<Drag>>,
    tracking: Cell<HWND>,
    taskbar: u32,
}

impl Input {
    pub fn install(hwnd: HWND, layout: Layout) -> Result<Rc<Self>, String> {
        let input = Rc::new(Self {
            hwnd: Cell::new(hwnd),
            layout: Cell::new(layout),
            rows: RefCell::default(),
            presented: Cell::new(false),
            pending: Cell::new(0),
            state: Cell::default(),
            events: Cell::default(),
            drag: Cell::default(),
            tracking: Cell::new(null_mut()),
            closing: Cell::new(false),
            taskbar: unsafe { RegisterWindowMessageW(w!("TaskbarCreated")) },
        });
        // Each window owns a strong reference until WM_NCDESTROY. Callbacks clone
        // it on entry so nested destruction cannot invalidate their state.
        let raw = Rc::into_raw(input.clone());
        unsafe {
            SetLastError(ERROR_SUCCESS);
            if SetWindowLongPtrW(hwnd, GWLP_USERDATA, raw as isize) == 0
                && GetLastError() != ERROR_SUCCESS
            {
                drop(Rc::from_raw(raw));
                return Err("无法连接桌面卡片窗口".into());
            }
        }
        Ok(input)
    }

    pub fn install_button(self: &Rc<Self>, hwnd: HWND) -> Result<(), String> {
        let raw = Rc::into_raw(self.clone());
        if unsafe { SetWindowSubclass(hwnd, Some(button_proc), 1, raw as usize) } == 0 {
            unsafe {
                drop(Rc::from_raw(raw));
            }
            return Err("无法连接桌面卡片操作按钮".into());
        }
        Ok(())
    }

    fn request(&self, flags: u8) {
        let previous = self.pending.get();
        self.pending.set(previous | flags);
        if (previous == 0 || self.hwnd.get().is_null()) && !self.closing.get() {
            // Sent messages may be delivered while GetMessageW is blocked.
            // A null HWND wakes this thread even if the peer just disappeared.
            unsafe {
                PostMessageW(self.hwnd.get(), WM_NULL, 0, 0);
            }
        }
    }

    pub fn pop(&self) -> Option<CardEvent> {
        let mut events = self.events.take();
        let event = events.pop_front();
        self.events.set(events);
        event
    }

    fn invoke(&self, action: Action) {
        if !action.active(self.layout.get().count) || self.closing.get() {
            return;
        }
        if action == Action::Close {
            self.request(CLOSE);
            return;
        }
        // The previous bitmap can remain on screen after the display device
        // is lost. Do not route it to newly configured but unpainted controls.
        if !self.presented.get() {
            return;
        }
        // Copy the row at invocation time. The host may refresh its projection
        // before polling, changing which item occupies this ordinal.
        let event = {
            let rows = self.rows.borrow();
            match action {
                Action::Summary(i) => rows.get(i).cloned().map(CardEvent::Summary),
                Action::Submission(i) => rows.get(i).cloned().map(CardEvent::Submission),
                Action::Open => Some(CardEvent::OpenAgenda),
                Action::Close => None,
            }
        };
        if let Some(event) = event {
            let mut events = self.events.take();
            let wake = events.is_empty();
            if events.len() < 32 {
                events.push_back(event);
            }
            self.events.set(events);
            if wake {
                unsafe {
                    PostMessageW(self.hwnd.get(), WM_NULL, 0, 0);
                }
            }
        }
    }

    fn interaction(&self, f: impl FnOnce(&mut Interaction)) {
        let mut next = self.state.get();
        f(&mut next);
        if self.state.replace(next) != next {
            self.request(PAINT)
        }
    }

    pub fn focus(&self, action: Action) -> bool {
        let button = unsafe { GetDlgItem(self.hwnd.get(), action.id()) };
        if button.is_null() {
            return false;
        }
        unsafe {
            SetFocus(button);
        }
        if unsafe { GetFocus() } != button {
            return false;
        }
        self.interaction(|s| s.focused = Some(action));
        true
    }

    fn key(&self, current: Option<Action>, w: WPARAM, l: LPARAM) -> bool {
        let key = w as u16;
        if key == VK_ESCAPE {
            self.cancel_drag();
            self.interaction(|s| s.focused = None);
            unsafe {
                SetFocus(self.hwnd.get());
            }
            return true;
        }
        if let Some(next) =
            self.layout
                .get()
                .navigate(current, key, unsafe { GetKeyState(VK_SHIFT as i32) } < 0)
        {
            self.focus(next);
            return true;
        }
        if matches!(key, VK_RETURN | VK_SPACE) {
            if l & (1 << 30) == 0 {
                let action = current.unwrap_or_else(|| self.layout.get().first());
                self.focus(action);
                self.invoke(action);
            }
            return true;
        }
        false
    }

    fn hover(&self, source: HWND, hit: Hit) {
        if self.tracking.get() != source {
            let mut track = TRACKMOUSEEVENT {
                cbSize: size_of::<TRACKMOUSEEVENT>() as u32,
                dwFlags: TME_LEAVE,
                hwndTrack: source,
                dwHoverTime: 0,
            };
            if unsafe { TrackMouseEvent(&mut track) } != 0 {
                self.tracking.set(source);
            }
        }
        self.interaction(|s| s.hover = hit);
    }

    fn leave(&self, hwnd: HWND) {
        if self.tracking.get() == hwnd {
            self.tracking.set(null_mut());
            // A move from the header into a child, or between two children,
            // also posts WM_MOUSELEAVE. Avoid blinking the close icon there.
            let hit = self.cursor_hit();
            self.interaction(|s| s.hover = hit);
        }
    }

    fn cursor_hit(&self) -> Hit {
        let hwnd = self.hwnd.get();
        let mut screen = POINT::default();
        if unsafe { GetCursorPos(&mut screen) } == 0 {
            return Hit::Outside;
        }
        let mut client = screen;
        if unsafe { ScreenToClient(hwnd, &mut client) } == 0 {
            return Hit::Outside;
        }
        let hit = self.layout.get().hit(Point {
            x: client.x,
            y: client.y,
        });
        if hit != Hit::Outside {
            let at = unsafe { WindowFromPoint(screen) };
            if at == hwnd || unsafe { IsChild(hwnd, at) } != 0 {
                return hit;
            }
        }
        Hit::Outside
    }

    fn down(&self, source: HWND, hit: Hit) {
        self.hover(source, hit);
        self.interaction(|s| {
            s.focused = None;
            s.pressed = if let Hit::Action(action) = hit {
                Some(action)
            } else {
                None
            };
        });
    }

    pub fn bounds(&self) -> Option<Bounds> {
        let mut rect = RECT::default();
        (unsafe { GetWindowRect(self.hwnd.get(), &mut rect) } != 0).then(|| rect.into())
    }

    fn press(&self, point: Point) {
        let hwnd = self.hwnd.get();
        let hit = self.layout.get().hit(point);
        self.down(hwnd, hit);
        unsafe {
            SetFocus(hwnd);
        }
        if hit == Hit::Header {
            if let Some(bounds) = self.bounds() {
                self.drag.set(Some(Drag {
                    origin: bounds.origin(),
                    offset: point,
                    moved: false,
                }));
            }
        }
        if matches!(hit, Hit::Header | Hit::Action(_)) {
            unsafe {
                SetCapture(hwnd);
            }
        }
    }

    pub fn dragging(&self) -> bool {
        self.drag.get().is_some()
    }

    /// Keep the same point under the pointer when crossing a DPI boundary.
    pub fn drag_origin(&self, scale: Scale) -> Option<Point> {
        let mut drag = self.drag.get()?;
        let b = self.bounds()?;
        let ratio = scale.factor() / self.layout.get().scale.factor();
        let offset = Point {
            x: (drag.offset.x as f32 * ratio).round() as i32,
            y: (drag.offset.y as f32 * ratio).round() as i32,
        };
        let point = Point {
            x: b.x + drag.offset.x - offset.x,
            y: b.y + drag.offset.y - offset.y,
        };
        drag.offset = offset;
        self.drag.set(Some(drag));
        Some(point)
    }

    fn motion(&self, point: Point) {
        let hwnd = self.hwnd.get();
        if let Some(mut drag) = self.drag.get() {
            cursor(Hit::Header);
            let Some(b) = self.bounds() else { return };
            let next = Point {
                x: b.x + point.x - drag.offset.x,
                y: b.y + point.y - drag.offset.y,
            };
            let threshold = self.layout.get().scale.px(2) as u32;
            if !drag.moved
                && next.x.abs_diff(drag.origin.x) < threshold
                && next.y.abs_diff(drag.origin.y) < threshold
            {
                return;
            }
            drag.moved = true;
            self.drag.set(Some(drag));
            unsafe {
                SetWindowPos(
                    hwnd,
                    null_mut(),
                    next.x,
                    next.y,
                    0,
                    0,
                    SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOOWNERZORDER,
                );
            }
        } else {
            let hit = self.layout.get().hit(point);
            cursor(hit);
            self.hover(hwnd, hit);
        }
    }

    fn release(&self, point: Point) {
        let hwnd = self.hwnd.get();
        let drag = self.drag.take();
        let pressed = self.state.get().pressed;
        let hit = self.layout.get().hit(point);
        self.interaction(|s| {
            s.pressed = None;
            s.hover = hit;
        });
        if unsafe { GetCapture() } == hwnd {
            unsafe {
                ReleaseCapture();
            }
        }
        if let Some(drag) = drag {
            self.request(OWNER);
            if drag.moved && self.bounds().is_some_and(|b| b.origin() != drag.origin) {
                self.request(SAVE | PLACE)
            }
        } else if let Hit::Action(action) = hit {
            if pressed == Some(action) {
                self.invoke(action)
            }
        }
    }

    fn cancel_drag(&self) {
        if self.drag.take().is_some() {
            self.request(PLACE | OWNER)
        }
        self.interaction(|s| s.pressed = None);
        if unsafe { GetCapture() } == self.hwnd.get() {
            unsafe {
                ReleaseCapture();
            }
        }
    }
}

fn position(l: LPARAM) -> Point {
    Point {
        x: l as i16 as i32,
        y: (l >> 16) as i16 as i32,
    }
}

fn cursor(hit: Hit) {
    let id = match hit {
        Hit::Header => IDC_SIZEALL,
        Hit::Action(_) => IDC_HAND,
        _ => IDC_ARROW,
    };
    unsafe {
        SetCursor(LoadCursorW(null_mut(), id));
    }
}

unsafe fn retain(raw: *const Input) -> Rc<Input> {
    // GWLP_USERDATA and subclass data both own one reference installed above.
    unsafe {
        Rc::increment_strong_count(raw);
        Rc::from_raw(raw)
    }
}

pub(crate) unsafe extern "system" fn window_proc(
    hwnd: HWND,
    msg: u32,
    w: WPARAM,
    l: LPARAM,
) -> LRESULT {
    let raw = unsafe { GetWindowLongPtrW(hwnd, GWLP_USERDATA) } as *const Input;
    if raw.is_null() {
        return unsafe { DefWindowProcW(hwnd, msg, w, l) };
    }
    let input = unsafe { retain(raw) };
    match msg {
        WM_NCDESTROY => {
            unsafe {
                SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                drop(Rc::from_raw(raw));
            }
            input.hwnd.set(null_mut());
            input.request(OWNER);
            return unsafe { DefWindowProcW(hwnd, msg, w, l) };
        }
        WM_CLOSE => input.request(CLOSE),
        WM_ERASEBKGND | WM_DRAWITEM => return 1,
        WM_PAINT => unsafe {
            ValidateRect(hwnd, null());
        },
        WM_COMMAND if w >> 16 == BN_CLICKED as usize && l != 0 => {
            if let Some(action) = Action::from_id(w as u16 as i32) {
                if unsafe { GetDlgItem(hwnd, action.id()) } == l as HWND {
                    input.invoke(action);
                }
            }
        }
        WM_TIMER if w == MAINTENANCE => input.request(OWNER),
        _ if input.taskbar != 0 && msg == input.taskbar => input.request(OWNER | PLACE),
        WM_DPICHANGED | WM_DISPLAYCHANGE | WM_SETTINGCHANGE => input.request(PLACE),
        WM_THEMECHANGED | WM_SYSCOLORCHANGE => input.request(PAINT),
        WM_SETCURSOR => {
            cursor(if input.dragging() {
                Hit::Header
            } else {
                input.cursor_hit()
            });
            return 1;
        }
        WM_MOUSEMOVE => input.motion(position(l)),
        WM_MOUSELEAVE => input.leave(hwnd),
        WM_LBUTTONDOWN => input.press(position(l)),
        WM_LBUTTONUP => input.release(position(l)),
        WM_CAPTURECHANGED | WM_CANCELMODE => input.cancel_drag(),
        WM_KEYDOWN if input.key(None, w, l) => (),
        WM_CHAR if matches!(w as u16, VK_TAB | VK_RETURN | VK_SPACE | VK_ESCAPE) => (),
        _ => return unsafe { DefWindowProcW(hwnd, msg, w, l) },
    }
    0
}

unsafe extern "system" fn button_proc(
    hwnd: HWND,
    msg: u32,
    w: WPARAM,
    l: LPARAM,
    id: usize,
    data: usize,
) -> LRESULT {
    let raw = data as *const Input;
    let input = unsafe { retain(raw) };
    if msg == WM_NCDESTROY {
        unsafe {
            RemoveWindowSubclass(hwnd, Some(button_proc), id);
            drop(Rc::from_raw(raw));
            return DefSubclassProc(hwnd, msg, w, l);
        }
    }
    let Some(action) = Action::from_id(unsafe { GetDlgCtrlID(hwnd) }) else {
        return unsafe { DefSubclassProc(hwnd, msg, w, l) };
    };
    match msg {
        WM_GETDLGCODE => {
            return (DLGC_BUTTON | DLGC_WANTALLKEYS | DLGC_WANTTAB | DLGC_WANTARROWS) as _
        }
        WM_KEYDOWN if input.key(Some(action), w, l) => return 0,
        WM_KEYUP | WM_CHAR if matches!(w as u16, VK_TAB | VK_RETURN | VK_SPACE | VK_ESCAPE) => {
            return 0
        }
        WM_SETCURSOR => {
            cursor(Hit::Action(action));
            return 1;
        }
        WM_MOUSEMOVE => {
            let p = position(l);
            let mut point = POINT { x: p.x, y: p.y };
            unsafe {
                MapWindowPoints(hwnd, input.hwnd.get(), &mut point, 1);
            }
            let hit = input.layout.get().hit(Point {
                x: point.x,
                y: point.y,
            });
            input.hover(hwnd, hit);
            cursor(hit);
        }
        WM_MOUSELEAVE => input.leave(hwnd),
        WM_LBUTTONDOWN | WM_LBUTTONDBLCLK => input.down(hwnd, Hit::Action(action)),
        WM_LBUTTONUP | WM_CAPTURECHANGED | WM_CANCELMODE => input.interaction(|s| s.pressed = None),
        // Keyboard or accessibility focus has no preceding mouse press.
        WM_SETFOCUS if input.state.get().pressed.is_none() => {
            input.interaction(|s| s.focused = Some(action))
        }
        WM_KILLFOCUS => input.interaction(|s| s.focused = None),
        WM_ERASEBKGND => return 1,
        _ => (),
    }
    unsafe { DefSubclassProc(hwnd, msg, w, l) }
}
