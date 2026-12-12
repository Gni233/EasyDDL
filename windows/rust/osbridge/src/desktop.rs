//! Keep the desktop card behind applications. Only the card's own top-level
//! HWND is mutated. Explorer is discovered passively and is never reparented.

use std::ptr::{null, null_mut};
use windows_sys::{
    core::{w, PCWSTR},
    Win32::{
        Foundation::{
            CloseHandle, GetLastError, SetLastError, ERROR_SUCCESS, HWND, LPARAM, MAX_PATH,
        },
        Globalization::{CompareStringOrdinal, CSTR_EQUAL},
        System::{
            SystemInformation::GetWindowsDirectoryW,
            Threading::{
                GetCurrentProcessId, OpenProcess, QueryFullProcessImageNameW,
                PROCESS_QUERY_LIMITED_INFORMATION,
            },
        },
        UI::WindowsAndMessaging::{
            EnumWindows, FindWindowExW, GetAncestor, GetClassNameW, GetPropW, GetShellWindow,
            GetWindow, GetWindowThreadProcessId, IsWindow, IsWindowVisible, RemovePropW, SetPropW,
            SetWindowLongPtrW, SetWindowPos, GA_ROOT, GWLP_HWNDPARENT, GW_OWNER, HWND_BOTTOM,
            SWP_NOACTIVATE, SWP_NOMOVE, SWP_NOOWNERZORDER, SWP_NOSIZE, SWP_NOZORDER,
            SWP_SHOWWINDOW,
        },
    },
};

const OWNER_PROPERTY: PCWSTR = w!("EasyDDL.Card.OriginalOwner");
const NO_PREVIOUS_OWNER: HWND = -1isize as HWND;

fn window_process(window: HWND) -> u32 {
    let mut process = 0;
    unsafe { GetWindowThreadProcessId(window, &mut process) };
    process
}

pub(crate) fn own_root(hwnd: isize) -> Option<HWND> {
    let window = unsafe { GetAncestor(hwnd as HWND, GA_ROOT) };
    (!window.is_null() && window_process(window) == unsafe { GetCurrentProcessId() })
        .then_some(window)
}

fn class_is(window: HWND, expected: &str) -> bool {
    let mut name = [0u16; 64];
    let length = unsafe { GetClassNameW(window, name.as_mut_ptr(), name.len() as i32) };
    length > 0
        && name[..length as usize]
            .iter()
            .copied()
            .eq(expected.encode_utf16())
}

struct DesktopSearch {
    shell: HWND,
    process: u32,
    icons: HWND,
    on_current_desktop: bool,
}

unsafe extern "system" fn discover_desktop(top: HWND, data: LPARAM) -> i32 {
    // SAFETY: EnumWindows invokes this synchronously with a live DesktopSearch.
    let search = unsafe { &mut *(data as *mut DesktopSearch) };
    if top == search.shell {
        search.on_current_desktop = true;
    }
    if window_process(top) != search.process
        || unsafe { IsWindowVisible(top) } == 0
        || (top != search.shell && !class_is(top, "WorkerW"))
    {
        return 1;
    }
    let icons = unsafe { FindWindowExW(top, null_mut(), w!("SHELLDLL_DefView"), null()) };
    if !icons.is_null()
        && window_process(icons) == search.process
        && (search.icons.is_null() || top == search.shell)
    {
        search.icons = icons;
    }
    1
}

fn is_explorer(process: u32) -> bool {
    let handle = unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, process) };
    if handle.is_null() {
        return false;
    }
    let mut actual = [0u16; MAX_PATH as usize];
    let mut size = actual.len() as u32;
    let found = unsafe { QueryFullProcessImageNameW(handle, 0, actual.as_mut_ptr(), &mut size) };
    unsafe { CloseHandle(handle) };
    let mut directory = [0u16; MAX_PATH as usize];
    let length = unsafe { GetWindowsDirectoryW(directory.as_mut_ptr(), directory.len() as u32) };
    if found == 0 || length == 0 || length >= MAX_PATH {
        return false;
    }
    let mut expected = directory[..length as usize].to_vec();
    expected.extend(r"\explorer.exe".encode_utf16());
    unsafe {
        CompareStringOrdinal(
            actual.as_ptr(),
            size as i32,
            expected.as_ptr(),
            expected.len() as i32,
            1,
        ) == CSTR_EQUAL
    }
}

fn desktop_icons() -> HWND {
    let shell = unsafe { GetShellWindow() };
    if shell.is_null() || !class_is(shell, "Progman") {
        return null_mut();
    }
    let mut search = DesktopSearch {
        shell,
        process: window_process(shell),
        icons: null_mut(),
        on_current_desktop: false,
    };
    if search.process != 0
        && unsafe {
            EnumWindows(
                Some(discover_desktop),
                (&mut search as *mut DesktopSearch) as LPARAM,
            )
        } != 0
        && search.on_current_desktop
        && !search.icons.is_null()
        && is_explorer(search.process)
    {
        search.icons
    } else {
        null_mut()
    }
}

struct Card(HWND);

impl Card {
    fn change_owner(&self, owner: HWND) -> bool {
        unsafe {
            SetLastError(ERROR_SUCCESS);
            let previous = SetWindowLongPtrW(self.0, GWLP_HWNDPARENT, owner as isize);
            (previous != 0 || GetLastError() == ERROR_SUCCESS)
                && GetWindow(self.0, GW_OWNER) == owner
        }
    }
}

trait Ownership {
    fn target_visible(&self, target: HWND) -> bool;
    fn owner(&self) -> HWND;
    fn original(&self) -> HWND;
    fn remember(&self, previous: HWND) -> bool;
    fn restore(&self, previous: HWND, show: bool) -> bool;
    fn attach(&self, target: HWND) -> bool;
}

impl Ownership for Card {
    fn target_visible(&self, target: HWND) -> bool {
        unsafe { IsWindowVisible(target) != 0 }
    }

    fn owner(&self) -> HWND {
        unsafe { GetWindow(self.0, GW_OWNER) }
    }

    fn original(&self) -> HWND {
        unsafe { GetPropW(self.0, OWNER_PROPERTY) }
    }

    fn remember(&self, previous: HWND) -> bool {
        if !previous.is_null() && window_process(previous) != unsafe { GetCurrentProcessId() } {
            return false;
        }
        unsafe { SetPropW(self.0, OWNER_PROPERTY, saved_owner(previous)) != 0 }
    }

    fn restore(&self, previous: HWND, show: bool) -> bool {
        if previous.is_null() {
            return true;
        }
        let mut owner = previous;
        if owner == NO_PREVIOUS_OWNER {
            owner = null_mut();
        } else {
            let pid = window_process(owner);
            if pid != 0 && pid != unsafe { GetCurrentProcessId() } {
                return false;
            }
            if unsafe { IsWindow(owner) } == 0 {
                owner = null_mut();
            }
        }
        if !self.change_owner(owner) {
            return false;
        }
        unsafe {
            RemovePropW(self.0, OWNER_PROPERTY);
            !show
                || SetWindowPos(
                    self.0,
                    null_mut(),
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOZORDER | SWP_SHOWWINDOW,
                ) != 0
        }
    }

    fn attach(&self, target: HWND) -> bool {
        self.change_owner(target)
            && unsafe {
                SetWindowPos(
                    self.0,
                    HWND_BOTTOM,
                    0,
                    0,
                    0,
                    0,
                    SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_NOOWNERZORDER,
                ) != 0
                    && IsWindowVisible(self.0) != 0
            }
    }
}

fn saved_owner(window: HWND) -> HWND {
    if window.is_null() {
        NO_PREVIOUS_OWNER
    } else {
        window
    }
}

fn update_owner(card: &impl Ownership, target: HWND, show_when_detached: bool) -> i32 {
    let original = card.original();
    if !original.is_null() && !target.is_null() && card.owner() == target {
        return 1;
    }
    if !card.restore(original, show_when_detached) {
        return 2;
    }
    if target.is_null() || !card.target_visible(target) {
        return 0;
    }
    let owner = card.owner();
    if !card.remember(owner) {
        return 0;
    }
    if card.attach(target) {
        return 1;
    }
    if card.restore(saved_owner(owner), show_when_detached) {
        0
    } else {
        2
    }
}

/// Attach or restore a card owned by this process. Returns 0 if detached, 1
/// if attached and 2 for an invalid window or failed restoration.
pub fn desktop_owner(hwnd: isize, attach: bool, show_when_detached: bool) -> i32 {
    let Some(window) = own_root(hwnd) else {
        return 2;
    };
    let target = if attach { desktop_icons() } else { null_mut() };
    update_owner(&Card(window), target, show_when_detached)
}

#[cfg(test)]
mod tests;
