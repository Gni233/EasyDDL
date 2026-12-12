//! Win32 shell, native toolbar and in-process portions of the embedding protocol.
use crate::{Browser, Button, Event, Options, View};
use std::{
    cell::{Cell, RefCell},
    mem::size_of,
    panic::{catch_unwind, AssertUnwindSafe},
    ptr::{null, null_mut},
    rc::{Rc, Weak},
    sync::OnceLock,
};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::{HWND, LPARAM, LRESULT, POINT, RECT, SIZE, WPARAM},
        Graphics::{Dwm::*, Gdi::*},
        System::LibraryLoader::GetModuleHandleW,
        UI::{
            Accessibility::{HCF_HIGHCONTRASTON, HIGHCONTRASTW},
            Controls::{
                SetWindowTheme, BST_CHECKED, DRAWITEMSTRUCT, ODS_DISABLED, ODS_FOCUS, ODS_SELECTED,
            },
            HiDpi::*,
            Input::KeyboardAndMouse::*,
            WindowsAndMessaging::*,
        },
    },
};

thread_local! {
    // One bridge loop per STA. A weak reference also covers window construction
    // and destruction, when messages can arrive without a live Browser.
    static OWNER: RefCell<Weak<View>> = const { RefCell::new(Weak::new()) };
}

pub(super) struct Binding;
pub(super) fn active() -> bool {
    OWNER.with_borrow(|owner| owner.strong_count() != 0)
}
pub(super) fn bind(view: &Browser) -> Binding {
    OWNER.set(Rc::downgrade(&view.0));
    Binding
}
impl Drop for Binding {
    fn drop(&mut self) {
        OWNER.set(Weak::new());
    }
}

pub fn valid_parent(hwnd: isize, owner: u32) -> bool {
    let mut actual = 0;
    hwnd != 0
        && owner != 0
        && unsafe { GetWindowThreadProcessId(hwnd as HWND, &mut actual) } != 0
        && actual == owner
}

pub(super) struct Dpi(DPI_AWARENESS_CONTEXT);
impl Dpi {
    pub fn enter(parent: Option<(isize, u32)>) -> Self {
        let desired = parent
            .map(|(hwnd, _)| unsafe { GetWindowDpiAwarenessContext(hwnd as HWND) })
            .filter(|ctx| !ctx.is_null())
            .unwrap_or(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        Self(unsafe { SetThreadDpiAwarenessContext(desired) })
    }
}
impl Drop for Dpi {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { SetThreadDpiAwarenessContext(self.0) };
        }
    }
}

fn wide(value: &str) -> Vec<u16> {
    value.encode_utf16().chain([0]).collect()
}

fn px(value: i32, dpi: u32) -> i32 {
    (value.saturating_mul(dpi as i32).saturating_add(48)) / 96
}

fn work_area() -> RECT {
    let mut monitor = MONITORINFO {
        cbSize: size_of::<MONITORINFO>() as u32,
        ..Default::default()
    };
    // Use the work area so the toolbar and status remain reachable when the
    // requested size is taller than a small laptop's screen.
    unsafe {
        let mut point = POINT::default();
        GetCursorPos(&mut point);
        let handle = MonitorFromPoint(point, MONITOR_DEFAULTTOPRIMARY);
        if GetMonitorInfoW(handle, &mut monitor) != 0 {
            return monitor.rcWork;
        }
        RECT {
            left: 0,
            top: 0,
            right: GetSystemMetrics(SM_CXSCREEN),
            bottom: GetSystemMetrics(SM_CYSCREEN),
        }
    }
}

struct Colors {
    dark: bool,
    high_contrast: bool,
    surface: u32,
    text: u32,
}

impl Colors {
    fn current() -> Self {
        let mut contrast = HIGHCONTRASTW {
            cbSize: size_of::<HIGHCONTRASTW>() as u32,
            ..Default::default()
        };
        unsafe {
            if SystemParametersInfoW(
                SPI_GETHIGHCONTRAST,
                contrast.cbSize,
                (&raw mut contrast).cast(),
                0,
            ) != 0
                && contrast.dwFlags & HCF_HIGHCONTRASTON != 0
            {
                return Self {
                    dark: false,
                    high_contrast: true,
                    surface: GetSysColor(COLOR_WINDOW),
                    text: GetSysColor(COLOR_WINDOWTEXT),
                };
            }
        }
        let dark = std::env::var("EASYDDL_APPEARANCE").is_ok_and(|s| s == "dark");
        Self {
            dark,
            high_contrast: false,
            surface: if dark { 0x1c1c1c } else { 0xffffff },
            text: if dark { 0xf2f2f2 } else { 0x181818 },
        }
    }

    fn caption(&self, hwnd: HWND) {
        if !self.dark {
            return;
        }
        // Older systems simply ignore unsupported caption attributes.
        for (attribute, value) in [
            (DWMWA_USE_IMMERSIVE_DARK_MODE, 1u32),
            (DWMWA_CAPTION_COLOR, self.surface),
            (DWMWA_TEXT_COLOR, self.text),
        ] {
            unsafe {
                DwmSetWindowAttribute(hwnd, attribute as u32, (&raw const value).cast(), 4);
            }
        }
    }
}

struct Control {
    id: u16,
    hwnd: HWND,
    label: Vec<u16>,
    check: bool,
    width: Cell<i32>,
}

pub(super) struct Window {
    pub hwnd: HWND,
    parent: Option<(isize, u32)>,
    controls: Vec<Control>,
    address: HWND,
    status: HWND,
    dpi: Cell<u32>,
    font: Cell<HFONT>,
    hover: Cell<HWND>,
    closing: Cell<bool>,
    destroyed: Cell<bool>,
    colors: Colors,
    brush: HBRUSH,
}

const CLASS: *const u16 = w!("EasyDDL.Rust.Browser");
fn register() -> bool {
    static REGISTERED: OnceLock<bool> = OnceLock::new();
    *REGISTERED.get_or_init(|| unsafe {
        let instance = GetModuleHandleW(null());
        let mut icon = LoadIconW(instance, std::ptr::without_provenance(1));
        if icon.is_null() {
            icon = LoadIconW(null_mut(), IDI_APPLICATION);
        }
        let class = WNDCLASSW {
            hInstance: instance,
            hIcon: icon,
            hCursor: LoadCursorW(null_mut(), IDC_ARROW),
            lpszClassName: CLASS,
            lpfnWndProc: Some(window_proc),
            ..Default::default()
        };
        RegisterClassW(&class) != 0
    })
}

impl Window {
    pub fn create(options: &Options) -> Result<Self, String> {
        if !register() {
            return Err("无法注册网页窗口。".into());
        }
        let colors = Colors::current();
        let bounds = work_area();
        let dpi = unsafe { GetDpiForSystem() }.max(96);
        let placement = |dpi| {
            let width = px(options.size.0.max(1), dpi).min(bounds.right - bounds.left);
            let height = px(options.size.1.max(1), dpi).min(bounds.bottom - bounds.top);
            (
                bounds.left + (bounds.right - bounds.left - width) / 2,
                bounds.top + (bounds.bottom - bounds.top - height) / 2,
                width,
                height,
            )
        };
        let (x, y, width, height) = placement(dpi);
        let hwnd = unsafe {
            CreateWindowExW(
                0,
                CLASS,
                wide(&options.title).as_ptr(),
                WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN,
                x,
                y,
                width,
                height,
                null_mut(),
                null_mut(),
                GetModuleHandleW(null()),
                null(),
            )
        };
        if hwnd.is_null() {
            return Err("无法创建网页窗口。".into());
        }
        colors.caption(hwnd);
        let actual_dpi = unsafe { GetDpiForWindow(hwnd) }.max(96);
        if actual_dpi != dpi {
            let (x, y, width, height) = placement(actual_dpi);
            unsafe {
                SetWindowPos(
                    hwnd,
                    null_mut(),
                    x,
                    y,
                    width,
                    height,
                    SWP_NOACTIVATE | SWP_NOZORDER,
                );
            }
        }
        let mut window = Self {
            hwnd,
            parent: options.parent,
            controls: Vec::new(),
            address: null_mut(),
            status: null_mut(),
            dpi: Cell::new(actual_dpi),
            font: Cell::new(null_mut()),
            hover: Cell::new(null_mut()),
            closing: Cell::new(false),
            destroyed: Cell::new(false),
            brush: unsafe { CreateSolidBrush(colors.surface) },
            colors,
        };
        if options.parent.is_none() {
            for button in &options.toolbar {
                window.button(button)?;
            }
            if options.address {
                window.address = window.control(
                    w!("EDIT"),
                    &[0],
                    WS_TABSTOP | (ES_READONLY | ES_AUTOHSCROLL) as u32,
                    0,
                )?;
            }
            if let Some(text) = &options.status {
                const STYLE: u32 = 0x0080 | 0x0200 | 0x4000; // no prefix, centered, end ellipsis
                window.status = window.control(w!("STATIC"), &wide(text), STYLE, 0)?;
            }
            window.set_font();
        }
        Ok(window)
    }

    pub fn surface(&self) -> u32 {
        self.colors.surface
    }

    pub fn controller_parent(&self) -> Option<HWND> {
        match self.parent {
            None => Some(self.hwnd),
            Some((hwnd, pid)) if valid_parent(hwnd, pid) => Some(hwnd as HWND),
            _ => None,
        }
    }

    fn control(
        &self,
        class: *const u16,
        text: &[u16],
        style: u32,
        id: u16,
    ) -> Result<HWND, String> {
        let hwnd = unsafe {
            CreateWindowExW(
                0,
                class,
                text.as_ptr(),
                style | WS_CHILD | WS_VISIBLE | WS_CLIPSIBLINGS,
                0,
                0,
                1,
                1,
                self.hwnd,
                id as usize as HMENU,
                GetModuleHandleW(null()),
                null(),
            )
        };
        if hwnd.is_null() {
            return Err("无法创建网页工具栏。".into());
        }
        if self.colors.dark {
            unsafe { SetWindowTheme(hwnd, w!(""), w!("")) };
        }
        Ok(hwnd)
    }

    fn button(&mut self, button: &Button) -> Result<(), String> {
        if self.controls.iter().any(|control| control.id == button.id) {
            return Err("网页工具栏按钮重复。".into());
        }
        let label = wide(&button.label);
        let style = if button.checked.is_some() {
            BS_AUTOCHECKBOX
        } else if self.colors.high_contrast {
            BS_PUSHBUTTON
        } else {
            BS_OWNERDRAW
        };
        let hwnd = self.control(w!("BUTTON"), &label, WS_TABSTOP | style as u32, button.id)?;
        unsafe {
            if let Some(value) = button.checked {
                SendMessageW(hwnd, BM_SETCHECK, usize::from(value), 0);
            }
            EnableWindow(hwnd, i32::from(button.enabled));
        }
        self.controls.push(Control {
            id: button.id,
            hwnd,
            label,
            check: button.checked.is_some(),
            width: Cell::new(0),
        });
        Ok(())
    }

    fn set_font(&self) {
        let dpi = self.dpi.get();
        unsafe {
            let font = CreateFontW(
                -px(13, dpi),
                0,
                0,
                0,
                400,
                0,
                0,
                0,
                1,
                0,
                0,
                5,
                0,
                w!("Microsoft YaHei UI"),
            );
            if font.is_null() {
                return;
            }
            let dc = GetDC(self.hwnd);
            let old = SelectObject(dc, font);
            for control in &self.controls {
                SendMessageW(control.hwnd, WM_SETFONT, font as usize, 1);
                let mut size = SIZE::default();
                GetTextExtentPoint32W(
                    dc,
                    control.label.as_ptr(),
                    (control.label.len() - 1) as i32,
                    &mut size,
                );
                control
                    .width
                    .set(size.cx + px(if control.check { 29 } else { 24 }, dpi));
            }
            SelectObject(dc, old);
            ReleaseDC(self.hwnd, dc);
            for hwnd in [self.status, self.address] {
                if !hwnd.is_null() {
                    SendMessageW(hwnd, WM_SETFONT, font as usize, 1);
                }
            }
            let old = self.font.replace(font);
            if !old.is_null() {
                DeleteObject(old);
            }
        }
    }

    fn layout(&self) -> Option<RECT> {
        let mut bounds = RECT::default();
        if unsafe { GetClientRect(self.controller_parent()?, &mut bounds) } == 0 {
            return None;
        }
        if self.parent.is_none() {
            let dpi = self.dpi.get();
            let inset = px(10, dpi);
            let gap = px(6, dpi);
            let row = px(33, dpi);
            let mut x = inset;
            let mut y = inset;
            let available = (bounds.right - 2 * inset).max(1);
            for control in &self.controls {
                let width = control.width.get().min(available);
                if x > inset && x + width > bounds.right - inset {
                    x = inset;
                    y += row + gap;
                }
                unsafe { MoveWindow(control.hwnd, x, y, width, row, 1) };
                x += width + gap;
            }
            if !self.controls.is_empty() {
                bounds.top = y + row + inset;
            }
            if !self.address.is_null() {
                let height = px(24, dpi);
                unsafe { MoveWindow(self.address, inset, bounds.top, available, height, 1) };
                bounds.top += height;
            }
            if !self.status.is_null() {
                let height = px(36, dpi);
                bounds.bottom -= height;
                unsafe { MoveWindow(self.status, inset, bounds.bottom, available, height, 1) };
            }
        }
        bounds.right = bounds.right.max(bounds.left + 1);
        bounds.bottom = bounds.bottom.max(bounds.top + 1);
        Some(bounds)
    }

    fn draw(&self, item: &DRAWITEMSTRUCT) -> bool {
        let Some(control) = self
            .controls
            .iter()
            .find(|c| c.hwnd == item.hwndItem && !c.check)
        else {
            return false;
        };
        let dark = self.colors.dark;
        let disabled = item.itemState & ODS_DISABLED != 0;
        let pressed = item.itemState & ODS_SELECTED != 0;
        let focused = item.itemState & ODS_FOCUS != 0;
        let hovered = self.hover.get() == control.hwnd;
        let fill = if disabled {
            self.colors.surface
        } else if pressed {
            if dark {
                0x333333
            } else {
                0xeaeaea
            }
        } else if hovered {
            if dark {
                0x2b2b2b
            } else {
                0xededed
            }
        } else if dark {
            0x242424
        } else {
            0xf7f7f7
        };
        let border = if focused {
            // COLORREF is encoded BGR.
            if dark {
                0xffc4aa
            } else {
                0xd34f1e
            }
        } else if dark {
            0x3d3d3d
        } else {
            0xdedede
        };
        let text = if disabled {
            if dark {
                0xb3b3b3
            } else {
                0x565656
            }
        } else {
            self.colors.text
        };
        let dc = item.hDC;
        let mut rect = item.rcItem;
        let radius = px(18, self.dpi.get());
        unsafe {
            let saved = SaveDC(dc);
            FillRect(dc, &rect, self.brush);
            SelectObject(dc, GetStockObject(DC_BRUSH));
            SelectObject(dc, GetStockObject(DC_PEN));
            SetDCBrushColor(dc, fill);
            SetDCPenColor(dc, border);
            RoundRect(
                dc,
                rect.left + 1,
                rect.top + 1,
                rect.right - 1,
                rect.bottom - 1,
                radius,
                radius,
            );
            SelectObject(dc, self.font.get());
            SetBkMode(dc, TRANSPARENT as i32);
            SetTextColor(dc, text);
            DrawTextW(
                dc,
                control.label.as_ptr(),
                -1,
                &mut rect,
                DT_CENTER | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX | DT_END_ELLIPSIS,
            );
            RestoreDC(dc, saved);
        }
        true
    }

    fn hover(&self, hwnd: HWND) {
        let old = self.hover.replace(hwnd);
        if old != hwnd {
            for item in [hwnd, old] {
                if !item.is_null() {
                    unsafe { InvalidateRect(item, null(), 0) };
                }
            }
        }
    }

    pub fn destroy(&self) {
        // The external parent belongs to the caller. Only destroy our shell.
        if !self.destroyed.replace(true) {
            unsafe {
                DestroyWindow(self.hwnd);
            }
        }
    }

    fn tab_stops(&self) -> Vec<HWND> {
        self.controls
            .iter()
            .map(|c| c.hwnd)
            .chain([self.address])
            .filter(|hwnd| !hwnd.is_null() && unsafe { IsWindowEnabled(*hwnd) } != 0)
            .collect()
    }

    pub fn leave_web(&self, previous: bool) -> bool {
        let stops = self.tab_stops();
        if let Some(hwnd) = if previous {
            stops.last()
        } else {
            stops.first()
        } {
            unsafe { SetFocus(*hwnd) };
            true
        } else {
            false
        }
    }
}

impl Drop for Window {
    fn drop(&mut self) {
        self.destroy();
        unsafe {
            if !self.font.get().is_null() {
                DeleteObject(self.font.get());
            }
            if !self.brush.is_null() {
                DeleteObject(self.brush);
            }
        }
    }
}

impl Browser {
    pub fn show(&self) {
        self.set_visible(true);
    }
    pub fn hide(&self) {
        self.set_visible(false);
    }
    pub fn visible(&self) -> bool {
        self.0.visible.get() && !self.closed()
    }

    fn set_visible(&self, visible: bool) {
        if self.closed() || self.0.secondary {
            return;
        }
        self.0.visible.set(visible);
        let window = &self.0.host.window;
        if visible {
            self.resize();
        }
        if let Ok(page) = self.page() {
            page.visible(visible);
        }
        if window.parent.is_none() {
            unsafe {
                ShowWindow(window.hwnd, if visible { SW_SHOW } else { SW_HIDE });
                if visible {
                    SetForegroundWindow(window.hwnd);
                }
            }
        }
    }

    pub(super) fn resize(&self) {
        if self.0.secondary || self.closed() {
            return;
        }
        if let Some(rect) = self.0.host.window.layout() {
            if let Ok(page) = self.page() {
                page.resize(rect);
            }
        }
    }

    pub(super) fn focus(&self, previous: bool) {
        if self.visible() {
            if let Ok(page) = self.page() {
                page.focus(previous);
            }
        }
    }

    pub(super) fn traverse(&self, msg: &MSG) -> bool {
        if msg.message != WM_KEYDOWN || !self.visible() {
            return false;
        }
        let key = msg.wParam as u16;
        let window = &self.0.host.window;
        if key == VK_RETURN && window.controls.iter().any(|button| button.hwnd == msg.hwnd) {
            unsafe { SendMessageW(msg.hwnd, BM_CLICK, 0, 0) };
            return true;
        }
        if key != VK_TAB || window.parent.is_some() {
            return false;
        }
        let stops = window.tab_stops();
        let Some(current) = stops.iter().position(|hwnd| *hwnd == msg.hwnd) else {
            return false;
        };
        let previous = unsafe { GetKeyState(i32::from(VK_SHIFT)) } < 0;
        let next = if previous {
            current.checked_sub(1)
        } else {
            Some(current + 1)
        };
        if let Some(hwnd) = next.and_then(|n| stops.get(n)) {
            unsafe { SetFocus(*hwnd) };
        } else if self.0.page.borrow().is_some() {
            self.focus(previous);
        } else {
            window.leave_web(previous);
        }
        true
    }

    pub fn status(&self, text: &str) {
        self.set_text(self.0.host.window.status, text);
    }
    pub fn address(&self, text: &str) {
        self.set_text(self.0.host.window.address, text);
    }
    fn set_text(&self, hwnd: HWND, text: &str) {
        if !hwnd.is_null() && !self.0.secondary && !self.closed() {
            unsafe { SetWindowTextW(hwnd, wide(text).as_ptr()) };
        }
    }

    pub fn enable(&self, id: u16, enabled: bool) {
        if !self.0.secondary && !self.closed() {
            if let Some(button) = self.0.host.window.controls.iter().find(|c| c.id == id) {
                unsafe { EnableWindow(button.hwnd, i32::from(enabled)) };
            }
        }
    }

    pub fn checked(&self, id: u16) -> bool {
        if self.closed() || self.0.secondary {
            return false;
        }
        self.0
            .host
            .window
            .controls
            .iter()
            .find(|c| c.id == id && c.check)
            .is_some_and(|c| unsafe {
                SendMessageW(c.hwnd, BM_GETCHECK, 0, 0) as u32 == BST_CHECKED
            })
    }

    pub fn confirm_yes_no(&self, title: &str, text: &str) -> bool {
        self.visible()
            && unsafe {
                MessageBoxW(
                    self.0.host.window.hwnd,
                    wide(text).as_ptr(),
                    wide(title).as_ptr(),
                    MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2,
                ) == IDYES
            }
    }
}

unsafe extern "system" fn window_proc(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    let Some(view) = OWNER
        .with_borrow(Weak::upgrade)
        .map(Browser)
        .filter(|view| view.0.host.window.hwnd == hwnd)
    else {
        return DefWindowProcW(hwnd, msg, w, l);
    };
    // Never unwind across the Win32 callback boundary.
    catch_unwind(AssertUnwindSafe(|| dispatch(&view, msg, w, l))).unwrap_or_else(|_| {
        view.0.host.fail("网页窗口处理已中断。".into());
        0
    })
}

unsafe fn dispatch(view: &Browser, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    let host = &view.0.host;
    let window = &host.window;
    let hwnd = window.hwnd;
    match msg {
        WM_CLOSE => {
            if !window.closing.replace(true) {
                if view.handler().is_some_and(|h| h.closing(view.clone())) {
                    view.close(0);
                }
                window.closing.set(false);
            }
            return 0;
        }
        WM_DESTROY => {
            window.destroyed.set(true);
            view.close(0);
            return 0;
        }
        WM_COMMAND if w >> 16 == BN_CLICKED as usize && l != 0 => {
            if window
                .controls
                .iter()
                .any(|c| c.id == w as u16 && c.hwnd == l as HWND && IsWindowEnabled(c.hwnd) != 0)
            {
                view.event(Event::Button(w as u16));
            }
            return 0;
        }
        WM_MOVE => {
            if window.parent.is_none() {
                if let Ok(page) = view.page() {
                    page.moved();
                }
            }
            return 0;
        }
        WM_SIZE => {
            if window.parent.is_none() && IsIconic(hwnd) == 0 {
                view.resize();
            }
            return 0;
        }
        WM_DPICHANGED if l != 0 => {
            let recommended = *(l as *const RECT);
            window.dpi.set((w as u32 & 0xffff).max(96));
            window.set_font();
            SetWindowPos(
                hwnd,
                null_mut(),
                recommended.left,
                recommended.top,
                recommended.right - recommended.left,
                recommended.bottom - recommended.top,
                SWP_NOZORDER | SWP_NOACTIVATE,
            );
            view.resize();
            return 0;
        }
        WM_GETMINMAXINFO if l != 0 => {
            let size = &mut *(l as *mut MINMAXINFO);
            size.ptMinTrackSize.x = px(host.options.min_size.0, window.dpi.get());
            size.ptMinTrackSize.y = px(host.options.min_size.1, window.dpi.get());
            return 0;
        }
        WM_SETFOCUS if window.parent.is_none() => {
            if !window.leave_web(false) {
                view.focus(false);
            }
            return 0;
        }
        WM_ERASEBKGND => {
            let mut rect = RECT::default();
            GetClientRect(hwnd, &mut rect);
            FillRect(w as HDC, &rect, window.brush);
            return 1;
        }
        WM_DRAWITEM if l != 0 => {
            if window.draw(&*(l as *const DRAWITEMSTRUCT)) {
                return 1;
            }
        }
        WM_CTLCOLORSTATIC | WM_CTLCOLOREDIT | WM_CTLCOLORBTN => {
            SetTextColor(w as HDC, window.colors.text);
            SetBkColor(w as HDC, window.colors.surface);
            return window.brush as LRESULT;
        }
        WM_SETCURSOR => {
            if window
                .controls
                .iter()
                .any(|button| button.hwnd == w as HWND)
            {
                window.hover(w as HWND);
                SetCursor(LoadCursorW(null_mut(), IDC_HAND));
                return 1;
            }
            window.hover(null_mut());
        }
        _ => {}
    }
    DefWindowProcW(hwnd, msg, w, l)
}
