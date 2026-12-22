//! Windows desktop shell for the EasyDDL UI thread.
//!
//! Acquire [Instance] before opening the store. Keep the guard through the last
//! write. After successful loading call [Instance::take_startup], then drain
//! [Tray::poll_event] after dispatch in the application's GetMessageW loop.
//! The shell never reads the inbox or changes a reminder or card preference.

#[cfg(test)]
mod fixture;
mod instance;
mod login;
mod menu;
mod receiver;
mod standby;
mod tray;

pub use instance::Instance;
pub use login::LoginLaunch;
pub use standby::SavedView;
pub use tray::{Tray, TrayRow};

use std::{ffi::OsStr, os::windows::ffi::OsStrExt};
use windows_sys::Win32::{
    Foundation::HWND,
    System::Threading::GetCurrentThreadId,
    UI::{Input::KeyboardAndMouse::IsWindowEnabled, WindowsAndMessaging::*},
};

/// The host revalidates an item's ID and evidence key together before opening it.
/// Answer requests open the editor and never submit anything.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Event {
    Activate,
    CardSettings,
    Exit,
    Tick,
    DisplayChanged,
    TrayChanged(bool),
    Open { id: i64, evidence_key: String },
    Answer { id: i64, evidence_key: String },
    CloseCard,
    MoveCard { x: i32, y: i32 },
}

/// Launch arguments exclude argv[0]. Unknown flags never opt into silent login.
pub fn background_requested(args: &[String]) -> bool {
    matches!(args, [flag] if flag == "--background")
        || standby::Request::from_args(args).is_some_and(|request| request.background())
}

pub fn should_show_window(background: bool, first_run: bool, tray_installed: bool) -> bool {
    !background || first_run || !tray_installed
}

fn wide(text: impl AsRef<OsStr>) -> Vec<u16> {
    text.as_ref().encode_wide().chain([0]).collect()
}

fn ui_window(handle: isize) -> Option<HWND> {
    let hwnd = handle as HWND;
    (!hwnd.is_null()
        && unsafe { GetWindowThreadProcessId(hwnd, std::ptr::null_mut()) == GetCurrentThreadId() })
    .then_some(hwnd)
}

/// Bring a hidden or minimized frame back, respecting an open modal editor.
/// SW_SHOW preserves maximization. SW_RESTORE is only needed for an iconic frame.
pub fn restore_window(handle: isize) {
    let Some(hwnd) = ui_window(handle) else {
        return;
    };
    unsafe {
        if IsIconic(hwnd) != 0 {
            ShowWindow(hwnd, SW_RESTORE);
        } else if IsWindowVisible(hwnd) == 0 {
            ShowWindow(hwnd, SW_SHOW);
        }
        let popup = GetLastActivePopup(hwnd);
        let target =
            if !popup.is_null() && IsWindowVisible(popup) != 0 && IsWindowEnabled(popup) != 0 {
                popup
            } else {
                let enabled = GetWindow(hwnd, GW_ENABLEDPOPUP);
                if !enabled.is_null() && IsWindowVisible(enabled) != 0 {
                    enabled
                } else {
                    hwnd
                }
            };
        if target != hwnd && IsIconic(target) != 0 {
            ShowWindow(target, SW_RESTORE);
        }
        BringWindowToTop(target);
        SetForegroundWindow(target);
    }
}

/// Keep the normal taskbar button when the user explicitly minimizes.
pub fn minimize_window(handle: isize) {
    if let Some(hwnd) = ui_window(handle) {
        unsafe { ShowWindow(hwnd, SW_MINIMIZE) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_intentional_background_launch_may_hide() {
        assert!(background_requested(&["--background".into()]));
        assert!(!background_requested(&[
            "--background".into(),
            "extra".into()
        ]));
        assert!(!background_requested(&[
            "--write-icon".into(),
            "icon.ico".into()
        ]));
        assert!(!background_requested(&[]));
        assert!(should_show_window(false, false, true));
        assert!(should_show_window(true, true, true));
        assert!(should_show_window(true, false, false));
        assert!(!should_show_window(true, false, true));
    }
}
