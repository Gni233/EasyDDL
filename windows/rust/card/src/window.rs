use crate::{
    input::{window_proc, Input, MAINTENANCE, PAINT},
    placement::{Point, Scale},
    render::Frame,
    view::{Action, Hit, Layout, View, TITLE},
};
use std::{
    mem::size_of,
    ptr::{null, null_mut},
    rc::Rc,
};
use windows_sys::{
    core::{w, PCWSTR},
    Win32::{
        Foundation::*,
        System::LibraryLoader::GetModuleHandleW,
        UI::{
            Controls::{
                InitCommonControlsEx, ICC_BAR_CLASSES, INITCOMMONCONTROLSEX, TOOLTIPS_CLASSW,
                TTF_IDISHWND, TTF_SUBCLASS, TTM_ADDTOOLW, TTM_SETMAXTIPWIDTH, TTS_ALWAYSTIP,
                TTS_NOPREFIX, TTTOOLINFOW,
            },
            HiDpi::GetDpiForWindow,
            Input::KeyboardAndMouse::{GetCapture, GetFocus, ReleaseCapture},
            WindowsAndMessaging::*,
        },
    },
};

#[cfg(test)]
use crate::tests::desktop_owner;
#[cfg(not(test))]
use easyddl_osbridge::desktop_owner;

const CLASS: PCWSTR = w!("EasyDDL.DesktopDeadlineCard");

fn wide(text: &str) -> Vec<u16> {
    text.chars()
        .filter(|&c| c != '\0')
        .take(2048)
        .flat_map(|c| {
            let mut units = [0; 2];
            let n = c.encode_utf16(&mut units).len();
            units.into_iter().take(n)
        })
        .chain([0])
        .collect()
}

/// Keep native tooltip strings alive until the corresponding tools are gone.
struct Tips {
    hwnd: HWND,
    labels: Vec<Vec<u16>>,
}

impl Tips {
    fn new(parent: HWND, layout: Layout, view: &View) -> Option<Self> {
        let hwnd = unsafe {
            CreateWindowExW(
                WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW,
                TOOLTIPS_CLASSW,
                null(),
                WS_POPUP | TTS_ALWAYSTIP | TTS_NOPREFIX,
                0,
                0,
                0,
                0,
                parent,
                null_mut(),
                GetModuleHandleW(null()),
                null(),
            )
        };
        if hwnd.is_null() {
            return None;
        }
        let mut tips = Self {
            hwnd,
            labels: Vec::new(),
        };
        unsafe {
            SendMessageW(hwnd, TTM_SETMAXTIPWIDTH, 0, layout.scale.px(320) as isize);
        }
        for action in layout.buttons() {
            if let Some(text) = action.tooltip(&view.rows) {
                let mut label = wide(&text);
                let info = TTTOOLINFOW {
                    cbSize: size_of::<TTTOOLINFOW>() as u32,
                    uFlags: TTF_IDISHWND | TTF_SUBCLASS,
                    hwnd: parent,
                    uId: unsafe { GetDlgItem(parent, action.id()) } as usize,
                    lpszText: label.as_mut_ptr(),
                    ..Default::default()
                };
                unsafe {
                    SendMessageW(hwnd, TTM_ADDTOOLW, 0, std::ptr::from_ref(&info) as isize);
                }
                tips.labels.push(label);
            }
        }
        Some(tips)
    }
}

pub(crate) struct Window {
    pub input: Rc<Input>,
    tips: Option<Tips>,
    pin: bool,
}

impl Window {
    pub fn new(view: &View, layout: Layout, point: Point) -> Result<Self, String> {
        let instance = unsafe { GetModuleHandleW(null()) };
        let class = WNDCLASSW {
            lpfnWndProc: Some(window_proc),
            hInstance: instance,
            lpszClassName: CLASS,
            ..Default::default()
        };
        if unsafe { RegisterClassW(&class) } == 0
            && unsafe { GetLastError() } != ERROR_CLASS_ALREADY_EXISTS
        {
            return Err("无法注册桌面卡片窗口".into());
        }
        unsafe {
            InitCommonControlsEx(&INITCOMMONCONTROLSEX {
                dwSize: size_of::<INITCOMMONCONTROLSEX>() as u32,
                dwICC: ICC_BAR_CLASSES,
            });
        }
        let hwnd = unsafe {
            CreateWindowExW(
                WS_EX_LAYERED | WS_EX_TOOLWINDOW,
                CLASS,
                wide(TITLE).as_ptr(),
                WS_POPUP,
                point.x,
                point.y,
                layout.width(),
                layout.height(),
                null_mut(),
                null_mut(),
                instance,
                null(),
            )
        };
        if hwnd.is_null() {
            return Err("无法创建桌面卡片".into());
        }
        let input = Input::install(hwnd, layout).inspect_err(|_| unsafe {
            DestroyWindow(hwnd);
        })?;
        let mut window = Self {
            input,
            tips: None,
            pin: false,
        };
        // Actual child buttons supply focus, names, hit targets and accessibility
        // invocation. All visuals are composited into the same transparent DIB.
        for action in Action::ALL {
            let button = unsafe {
                CreateWindowExW(
                    0,
                    w!("BUTTON"),
                    null(),
                    WS_CHILD | WS_TABSTOP | BS_OWNERDRAW as u32,
                    0,
                    0,
                    0,
                    0,
                    hwnd,
                    action.id() as HMENU,
                    instance,
                    null(),
                )
            };
            if button.is_null() {
                return Err("无法创建桌面卡片按钮".into());
            }
            window.input.install_button(button)?;
        }
        window.configure(view, layout)?;
        window.paint(view, Some(point))?;
        if unsafe {
            SetWindowPos(
                hwnd,
                HWND_BOTTOM,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_SHOWWINDOW,
            )
        } == 0
        {
            return Err("无法显示桌面卡片窗口".into());
        }
        Ok(window)
    }

    pub fn hwnd(&self) -> HWND {
        self.input.hwnd.get()
    }

    fn remove_tips(&mut self) {
        if let Some(tips) = self.tips.take() {
            if !self.hwnd().is_null() && unsafe { GetWindow(tips.hwnd, GW_OWNER) } == self.hwnd() {
                unsafe {
                    DestroyWindow(tips.hwnd);
                }
            }
        }
    }

    pub fn configure(&mut self, view: &View, layout: Layout) -> Result<(), String> {
        let hwnd = self.hwnd();
        let previous = self.input.rows.borrow().clone();
        if self.input.presented.get() && self.input.layout.get() == layout && previous == view.rows
        {
            return Ok(());
        }
        self.input.presented.set(false);
        self.remove_tips();
        let focused = unsafe { GetFocus() };
        let focus = if !focused.is_null() && unsafe { GetParent(focused) } == hwnd {
            Action::from_id(unsafe { GetDlgCtrlID(focused) })
        } else {
            None
        };
        // Never turn a press on the old occupant into a release on its replacement.
        let capture = unsafe { GetCapture() };
        if !capture.is_null() && unsafe { GetParent(capture) } == hwnd {
            unsafe {
                SendMessageW(capture, WM_CANCELMODE, 0, 0);
            }
            if unsafe { GetCapture() } == capture {
                unsafe {
                    ReleaseCapture();
                }
            }
        }
        let mut state = self.input.state.get();
        let keyboard = state.focused.is_some();
        state.pressed = None;
        state.focused = None;
        if matches!(state.hover, Hit::Action(action) if !action.active(layout.count)) {
            state.hover = Hit::Surface;
        }
        self.input.state.set(state);
        self.input.layout.set(layout);
        self.input.rows.replace(view.rows.clone());
        for action in Action::ALL {
            let button = unsafe { GetDlgItem(hwnd, action.id()) };
            if !action.active(layout.count) {
                unsafe {
                    ShowWindow(button, SW_HIDE);
                    SetWindowTextW(button, w!(""));
                }
                continue;
            }
            let rect = layout.rect(action);
            let name = wide(&action.name(&view.rows));
            if unsafe { SetWindowTextW(button, name.as_ptr()) } == 0
                || unsafe {
                    SetWindowPos(
                        button,
                        null_mut(),
                        rect.x,
                        rect.y,
                        rect.w,
                        rect.h,
                        SWP_NOZORDER | SWP_NOACTIVATE | SWP_SHOWWINDOW,
                    )
                } == 0
            {
                return Err("无法更新桌面卡片按钮".into());
            }
        }
        self.tips = Tips::new(hwnd, layout, view);
        if let Some(action) = focus {
            if keyboard {
                self.input.focus(
                    action
                        .remap(&previous, &view.rows)
                        .unwrap_or_else(|| layout.first()),
                );
            }
        }
        Ok(())
    }

    pub fn paint(&self, view: &View, point: Option<Point>) -> Result<(), String> {
        self.input.pending.set(self.input.pending.get() & !PAINT);
        let layout = self.input.layout.get();
        let state = self.input.state.get();
        let contrast = easyddl_osbridge::high_contrast();
        // A dropped device can invalidate an individual render target. A fresh
        // canvas retries once without holding the previous target or DC.
        let frame = Frame::render(view, layout, state, contrast)
            .or_else(|_| Frame::render(view, layout, state, contrast))?;
        frame.present(self.hwnd(), point)?;
        self.input.presented.set(true);
        Ok(())
    }

    pub fn drag_placement(&self, count: usize) -> Option<(Layout, Point)> {
        if !self.input.dragging() {
            return None;
        }
        let scale = Scale::new(unsafe { GetDpiForWindow(self.hwnd()) });
        self.input
            .drag_origin(scale)
            .map(|p| (Layout::new(scale, count), p))
    }

    pub fn focus(&self) -> Result<(), String> {
        let hwnd = self.hwnd();
        if hwnd.is_null() {
            return Err("桌面卡片暂不可用".into());
        }
        unsafe {
            if IsIconic(hwnd) != 0 {
                ShowWindow(hwnd, SW_RESTORE);
            }
            SetForegroundWindow(hwnd);
        }
        if self.input.focus(self.input.layout.get().first()) {
            Ok(())
        } else {
            Err("暂时无法将焦点移到桌面卡片".into())
        }
    }

    pub fn watch_owner(&mut self, pin: bool) {
        let hwnd = self.hwnd();
        if hwnd.is_null() {
            return;
        }
        if self.pin != pin {
            self.pin = pin;
            unsafe {
                if pin {
                    SetTimer(hwnd, MAINTENANCE, 5_000, None);
                } else {
                    KillTimer(hwnd, MAINTENANCE);
                }
            }
        }
    }

    pub fn watching(&self) -> bool {
        self.pin
    }

    pub fn owner(&mut self, pin: bool) -> i32 {
        self.watch_owner(pin);
        if self.hwnd().is_null() {
            return 2;
        }
        desktop_owner(self.hwnd() as isize, pin, true)
    }
}

impl Drop for Window {
    fn drop(&mut self) {
        self.input.closing.set(true);
        self.remove_tips();
        let hwnd = self.hwnd();
        if hwnd.is_null() {
            return;
        }
        if self.pin {
            unsafe {
                KillTimer(hwnd, MAINTENANCE);
            }
            desktop_owner(hwnd as isize, false, false);
        }
        if !self.hwnd().is_null() {
            unsafe {
                DestroyWindow(hwnd);
            }
        }
    }
}
