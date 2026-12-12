//! A visible, DPI-scaled permission explanation, only for explicit requests.

use super::Result;
use std::ptr::{null, null_mut};
use windows::core::Error;
use windows_sys::{
    core::{w, PCWSTR},
    Win32::{
        Foundation::{HINSTANCE, HWND, LPARAM, LRESULT, RECT, WPARAM},
        Graphics::Gdi::{
            CreateFontW, DeleteObject, GetStockObject, GetSysColorBrush, SetBkColor,
            SetDCBrushColor, SetTextColor, UpdateWindow, CLEARTYPE_QUALITY, CLIP_DEFAULT_PRECIS,
            COLOR_WINDOW, DC_BRUSH, DEFAULT_CHARSET, DEFAULT_GUI_FONT, DEFAULT_PITCH, FW_NORMAL,
            HDC, HFONT, OUT_DEFAULT_PRECIS,
        },
        System::{
            LibraryLoader::GetModuleHandleW,
            SystemServices::{SS_CENTER, SS_CENTERIMAGE},
        },
        UI::{
            HiDpi::GetDpiForSystem,
            WindowsAndMessaging::{
                CreateWindowExW, DefWindowProcW, DestroyWindow, GetClientRect, GetSystemMetrics,
                GetWindowLongPtrW, IsWindow, LoadCursorW, RegisterClassW, SendMessageW,
                SetWindowLongPtrW, ShowWindow, UnregisterClassW, GWLP_USERDATA, IDC_ARROW,
                SM_CXSCREEN, SM_CYSCREEN, SW_SHOW, WM_CTLCOLORSTATIC, WM_SETFONT, WNDCLASSW,
                WS_CAPTION, WS_CHILD, WS_EX_DLGMODALFRAME, WS_EX_TOOLWINDOW, WS_POPUP, WS_SYSMENU,
                WS_VISIBLE,
            },
        },
    },
};

const CLASS: PCWSTR = w!("EasyDDL.NotificationConsent");
const SURFACE: u32 = 0x1c1c1c;
const INK: u32 = 0xf2f2f2;

unsafe extern "system" fn window_proc(
    window: HWND,
    message: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    if message == WM_CTLCOLORSTATIC && unsafe { GetWindowLongPtrW(window, GWLP_USERDATA) } == 1 {
        let dc = wparam as HDC;
        unsafe {
            SetTextColor(dc, INK);
            SetBkColor(dc, SURFACE);
            SetDCBrushColor(dc, SURFACE);
            return GetStockObject(DC_BRUSH) as LRESULT;
        }
    }
    unsafe { DefWindowProcW(window, message, wparam, lparam) }
}

pub(super) struct Consent {
    instance: HINSTANCE,
    window: HWND,
    font: HFONT,
}

impl Consent {
    pub(super) fn show() -> Result<Self> {
        let instance = unsafe { GetModuleHandleW(null()) };
        let class = WNDCLASSW {
            lpfnWndProc: Some(window_proc),
            hInstance: instance,
            lpszClassName: CLASS,
            hCursor: unsafe { LoadCursorW(null_mut(), IDC_ARROW) },
            hbrBackground: unsafe { GetSysColorBrush(COLOR_WINDOW) },
            ..Default::default()
        };
        if unsafe { RegisterClassW(&class) } == 0 {
            return Err(Error::from_thread().into());
        }
        let mut dialog = Self {
            instance,
            window: null_mut(),
            font: null_mut(),
        };
        let dpi = unsafe { GetDpiForSystem() }.max(96) as i32;
        let scale = |units| (units * dpi + 48) / 96;
        let width = scale(385);
        let height = scale(122);
        let dark = std::env::var_os("EASYDDL_APPEARANCE").is_some_and(|value| value == "dark")
            && !crate::high_contrast();
        dialog.window = unsafe {
            CreateWindowExW(
                WS_EX_TOOLWINDOW | WS_EX_DLGMODALFRAME,
                CLASS,
                w!("EasyDDL · 系统通知权限"),
                WS_POPUP | WS_CAPTION | WS_SYSMENU,
                (GetSystemMetrics(SM_CXSCREEN) - width) / 2,
                (GetSystemMetrics(SM_CYSCREEN) - height) / 2,
                width,
                height,
                null_mut(),
                null_mut(),
                instance,
                null(),
            )
        };
        if dialog.window.is_null() {
            return Err(Error::from_thread().into());
        }
        if dark {
            unsafe { SetWindowLongPtrW(dialog.window, GWLP_USERDATA, 1) };
            crate::style_caption(dialog.window as isize, true, SURFACE, INK);
        }
        let mut area = RECT::default();
        if unsafe { GetClientRect(dialog.window, &mut area) } == 0 {
            return Err(Error::from_thread().into());
        }
        let label = unsafe {
            CreateWindowExW(
                0,
                w!("STATIC"),
                w!("请在 Windows 提示中选择是否允许 EasyDDL 监听通知。"),
                WS_CHILD | WS_VISIBLE | SS_CENTER | SS_CENTERIMAGE,
                0,
                0,
                area.right,
                area.bottom,
                dialog.window,
                null_mut(),
                instance,
                null(),
            )
        };
        if label.is_null() {
            return Err(Error::from_thread().into());
        }
        dialog.font = unsafe {
            CreateFontW(
                -scale(13),
                0,
                0,
                0,
                FW_NORMAL as i32,
                0,
                0,
                0,
                DEFAULT_CHARSET.into(),
                OUT_DEFAULT_PRECIS.into(),
                CLIP_DEFAULT_PRECIS.into(),
                CLEARTYPE_QUALITY.into(),
                DEFAULT_PITCH.into(),
                w!("Microsoft YaHei UI"),
            )
        };
        let font = if dialog.font.is_null() {
            unsafe { GetStockObject(DEFAULT_GUI_FONT) }
        } else {
            dialog.font
        };
        unsafe {
            SendMessageW(label, WM_SETFONT, font as WPARAM, 1);
            ShowWindow(dialog.window, SW_SHOW);
            UpdateWindow(dialog.window);
        }
        Ok(dialog)
    }

    pub(super) fn open(&self) -> bool {
        !self.window.is_null() && unsafe { IsWindow(self.window) != 0 }
    }
}

impl Drop for Consent {
    fn drop(&mut self) {
        if self.open() {
            unsafe { DestroyWindow(self.window) };
        }
        if !self.font.is_null() {
            unsafe { DeleteObject(self.font) };
        }
        unsafe { UnregisterClassW(CLASS, self.instance) };
    }
}
