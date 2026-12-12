//! Keep every input and screen read inside the tracked, visible client window.
//! The active handle, owning PID, title, bounds and input guard are checked
//! again after each UIA/OCR wait, immediately before interacting.
use std::{cell::Cell, path::Path, thread, time::Duration};
use windows::{
    core::{BOOL, PWSTR},
    Win32::{
        Foundation::{CloseHandle, HWND, LPARAM, POINT, RECT},
        Graphics::Dwm::{DwmGetWindowAttribute, DWMWA_CLOAKED, DWMWA_EXTENDED_FRAME_BOUNDS},
        System::Threading::{
            OpenProcess, QueryFullProcessImageNameW, PROCESS_NAME_WIN32,
            PROCESS_QUERY_LIMITED_INFORMATION,
        },
        UI::{
            HiDpi::{
                SetThreadDpiAwarenessContext, DPI_AWARENESS_CONTEXT,
                DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2,
            },
            Input::KeyboardAndMouse::*,
            WindowsAndMessaging::{
                EnumWindows, GetAncestor, GetCursorPos, GetForegroundWindow, GetSystemMetrics,
                GetWindowRect, GetWindowTextW, GetWindowThreadProcessId, IsIconic, IsWindowVisible,
                SetForegroundWindow, ShowWindowAsync, WindowFromPoint, GA_ROOT, GA_ROOTOWNER,
                SM_CXVIRTUALSCREEN, SM_CYVIRTUALSCREEN, SM_XVIRTUALSCREEN, SM_YVIRTUALSCREEN,
                SW_RESTORE,
            },
        },
    },
};

use super::activity::{Activity, AUTOMATION_TAG};
use crate::{
    cancel::Cancellation,
    protocol::{Client, Mode, Scan, State},
    screen::{Desktop, Point, Rect, Window},
};

impl Window {
    pub(super) fn hwnd(self) -> HWND {
        HWND(self.id as _)
    }
}

impl From<RECT> for Rect {
    fn from(rect: RECT) -> Self {
        Self::new(rect.left, rect.top, rect.right, rect.bottom)
    }
}

impl From<Point> for POINT {
    fn from(point: Point) -> Self {
        Self {
            x: point.x,
            y: point.y,
        }
    }
}

pub(super) struct PhysicalPixels(DPI_AWARENESS_CONTEXT);

impl PhysicalPixels {
    pub fn enter() -> Self {
        // SAFETY: UIA bounding rectangles, OCR and input all use physical pixels.
        Self(unsafe { SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2) })
    }
}

impl Drop for PhysicalPixels {
    fn drop(&mut self) {
        if !self.0 .0.is_null() {
            // SAFETY: Restore only the prior context of this thread.
            unsafe {
                let _ = SetThreadDpiAwarenessContext(self.0);
            }
        }
    }
}

fn from_hwnd(hwnd: HWND) -> Option<Window> {
    if hwnd.0.is_null() {
        return None;
    }
    let mut pid = 0;
    // SAFETY: Invalid/stale HWNDs fail with zero PID.
    unsafe {
        GetWindowThreadProcessId(hwnd, Some(&mut pid));
    }
    (pid != 0).then_some(Window {
        id: hwnd.0 as isize,
        pid,
    })
}

pub(super) fn foreground() -> Option<Window> {
    // SAFETY: No ownership of the system HWND is taken.
    from_hwnd(unsafe { GetForegroundWindow() })
}

fn title_is(window: Window, title: &str) -> bool {
    let mut buffer = [0u16; 64];
    // SAFETY: Win32 writes at most the supplied UTF-16 capacity.
    let len = unsafe { GetWindowTextW(window.hwnd(), &mut buffer) }.max(0) as usize;
    buffer[..len].iter().copied().eq(title.encode_utf16())
}

fn belongs_to_client(window: Window, client: Client) -> bool {
    let mut path = vec![0u16; 32_768];
    let mut size = path.len() as u32;
    // SAFETY: Query-only process access, bounded output buffer, no process
    // memory read. The handle is closed before returning on either outcome.
    unsafe {
        let Ok(process) = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, window.pid) else {
            return false;
        };
        let query = QueryFullProcessImageNameW(
            process,
            PROCESS_NAME_WIN32,
            PWSTR(path.as_mut_ptr()),
            &mut size,
        );
        let _ = CloseHandle(process);
        if query.is_err() || size as usize > path.len() {
            return false;
        }
    }
    let path = String::from_utf16_lossy(&path[..size as usize]);
    Path::new(&path)
        .file_name()
        .and_then(|s| s.to_str())
        .is_some_and(|name| client.exe_matches(name))
}

fn visible(window: Window) -> bool {
    let mut cloaked = 0u32;
    // SAFETY: A cloaked window on another virtual desktop is not visible,
    // even when it retains the WS_VISIBLE style.
    unsafe {
        if !IsWindowVisible(window.hwnd()).as_bool() {
            return false;
        }
        let _ = DwmGetWindowAttribute(
            window.hwnd(),
            DWMWA_CLOAKED,
            (&mut cloaked as *mut u32).cast(),
            size_of::<u32>() as u32,
        );
    }
    cloaked == 0
}

struct Lookup {
    client: Client,
    title: &'static str,
    preferred_pid: Option<u32>,
    found: Option<Window>,
}

unsafe extern "system" fn find_candidate(hwnd: HWND, arg: LPARAM) -> BOOL {
    // SAFETY: EnumWindows is synchronous. The lookup outlives this callback.
    let lookup = unsafe { &mut *(arg.0 as *mut Lookup) };
    if !unsafe { IsWindowVisible(hwnd) }.as_bool() {
        return BOOL(1);
    }
    let Some(window) = from_hwnd(hwnd) else {
        return BOOL(1);
    };
    if title_is(window, lookup.title) && visible(window) && belongs_to_client(window, lookup.client)
    {
        if lookup.preferred_pid.is_none_or(|pid| pid == window.pid) {
            lookup.found = Some(window);
            return BOOL(0);
        }
        lookup.found.get_or_insert(window);
    }
    BOOL(1)
}

pub(super) fn find(
    client: Client,
    title: &'static str,
    preferred_pid: Option<u32>,
) -> Option<Window> {
    let mut lookup = Lookup {
        client,
        title,
        preferred_pid,
        found: None,
    };
    // SAFETY: The callback does not store the address of this stack object.
    unsafe {
        let _ = EnumWindows(
            Some(find_candidate),
            LPARAM((&mut lookup as *mut Lookup) as isize),
        );
    }
    lookup.found
}

pub(super) fn main_window(client: Client) -> Option<Window> {
    let preferred = foreground().filter(|&window| {
        title_is(window, client.main_title()) || title_is(window, client.search_title())
    });
    find(client, client.main_title(), preferred.map(|w| w.pid))
}

pub(super) fn search_window(client: Client, main: Option<Window>) -> Option<Window> {
    let candidate = find(client, client.search_title(), main.map(|w| w.pid))?;
    // A second logged-in instance can have the identical caption and image
    // name. Never pair its history window with the first instance's roster.
    if let Some(main) = main {
        if candidate.pid != main.pid {
            // SAFETY: A separately hosted popup must have an explicit
            // top-level ownership relationship with the selected client.
            let owner = unsafe { GetAncestor(candidate.hwnd(), GA_ROOTOWNER) };
            if owner != main.hwnd() {
                return None;
            }
        }
    }
    Some(candidate)
}

fn virtual_screen() -> Rect {
    // SAFETY: These identifiers query virtual-screen metrics on the calling thread.
    unsafe {
        let x = GetSystemMetrics(SM_XVIRTUALSCREEN);
        let y = GetSystemMetrics(SM_YVIRTUALSCREEN);
        Rect::new(
            x,
            y,
            x + GetSystemMetrics(SM_CXVIRTUALSCREEN),
            y + GetSystemMetrics(SM_CYVIRTUALSCREEN),
        )
    }
}

fn bounds(window: Window) -> Rect {
    let mut rect = RECT::default();
    // SAFETY: A RECT buffer is the documented size for the frame attribute.
    unsafe {
        if DwmGetWindowAttribute(
            window.hwnd(),
            DWMWA_EXTENDED_FRAME_BOUNDS,
            (&mut rect as *mut RECT).cast(),
            size_of::<RECT>() as u32,
        )
        .is_err()
            && GetWindowRect(window.hwnd(), &mut rect).is_err()
        {
            return Rect::default();
        }
    }
    Rect::from(rect).intersect(virtual_screen())
}

fn owned_popup(parent: Window, other: Window) -> bool {
    if parent.pid != other.pid {
        return false;
    }
    // SAFETY: A popup must belong to this exact client and root owner.
    unsafe {
        let root = GetAncestor(other.hwnd(), GA_ROOTOWNER);
        root == parent.hwnd()
            || !root.0.is_null() && root == GetAncestor(parent.hwnd(), GA_ROOTOWNER)
    }
}

fn hit(window: Window, point: Point, verified_menu: bool) -> bool {
    // SAFETY: Refuse to click a different app's overlay or a sibling window.
    // Some Qt versions host an already verified Copy menu in its own top-level
    // popup. For this one action the exact same process is also acceptable.
    unsafe {
        let under = WindowFromPoint(point.into());
        let Some(root) = from_hwnd(GetAncestor(under, GA_ROOT)) else {
            return false;
        };
        root == window || owned_popup(window, root) || verified_menu && root.pid == window.pid
    }
}

struct Occlusion {
    target: Window,
    region: Rect,
    clear: bool,
}

unsafe extern "system" fn check_overlay(hwnd: HWND, param: LPARAM) -> BOOL {
    // SAFETY: Stack-owned during synchronous EnumWindows, as for find_candidate.
    let view = unsafe { &mut *(param.0 as *mut Occlusion) };
    let Some(other) = from_hwnd(hwnd) else {
        return BOOL(1);
    };
    if other == view.target {
        view.clear = true;
        return BOOL(0);
    }
    // SAFETY: Window handles are validated by the OS on each query.
    if !visible(other) || unsafe { IsIconic(hwnd) }.as_bool() || owned_popup(view.target, other) {
        return BOOL(1);
    }
    BOOL::from(view.region.intersect(bounds(other)).empty())
}

fn unobscured(target: Window, region: Rect) -> bool {
    let mut view = Occlusion {
        target,
        region,
        clear: false,
    };
    // SAFETY: Walk the visible z-order only until we encounter the client.
    unsafe {
        let _ = EnumWindows(
            Some(check_overlay),
            LPARAM((&mut view as *mut Occlusion) as isize),
        );
    }
    view.clear
}

fn keyboard(vk: VIRTUAL_KEY, scan: u16, flags: KEYBD_EVENT_FLAGS) -> INPUT {
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: vk,
                wScan: scan,
                dwFlags: flags,
                dwExtraInfo: AUTOMATION_TAG,
                ..Default::default()
            },
        },
    }
}

fn mouse(flags: MOUSE_EVENT_FLAGS, data: u32, dx: i32, dy: i32) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx,
                dy,
                mouseData: data,
                dwFlags: flags,
                dwExtraInfo: AUTOMATION_TAG,
                ..Default::default()
            },
        },
    }
}

fn normalized_axis(point: i32, origin: i32, length: i32) -> i32 {
    (((i64::from(point) - i64::from(origin)) * 65_536 + i64::from(length) / 2)
        / i64::from(length.max(1)))
    .clamp(0, 65_535) as i32
}

fn movement(point: Point) -> INPUT {
    let desktop = virtual_screen();
    mouse(
        MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK,
        0,
        normalized_axis(point.x, desktop.left, desktop.width()),
        normalized_axis(point.y, desktop.top, desktop.height()),
    )
}

fn send(inputs: &[INPUT]) -> Scan {
    // SAFETY: Every tagged input has the correct active union arm, and each
    // click/shortcut sends its complete press-release sequence in one batch.
    if unsafe { SendInput(inputs, size_of::<INPUT>() as i32) } as usize == inputs.len() {
        Ok(())
    } else {
        Err(State::Interrupted)
    }
}

fn restore_window(window: Window) {
    // SAFETY: ShowWindowAsync avoids blocking on an unresponsive client thread.
    unsafe {
        if IsIconic(window.hwnd()).as_bool() {
            let _ = ShowWindowAsync(window.hwnd(), SW_RESTORE);
        }
        let _ = SetForegroundWindow(window.hwnd());
    }
}

pub(super) fn activate(window: Window) -> bool {
    if foreground() == Some(window) {
        return true;
    }
    if from_hwnd(window.hwnd()) != Some(window) || !visible(window) {
        return false;
    }
    restore_window(window);
    for _ in 0..12 {
        if foreground() == Some(window) {
            return true;
        }
        thread::sleep(Duration::from_millis(50));
    }
    false
}

pub(super) struct Guard {
    client: Client,
    mode: Mode,
    main: Option<Window>,
    search: Cell<Option<Window>>,
    observed_frame: Cell<Option<(Window, Rect)>>,
    previous: Option<Window>,
    pointer: Option<Point>,
    activity: Option<Activity>,
    started: Cell<bool>,
    cancel: Cancellation,
}

impl Guard {
    pub fn begin(
        client: Client,
        mode: Mode,
        main: Option<Window>,
        search: Option<Window>,
        cancel: Cancellation,
    ) -> Scan<Self> {
        let previous = foreground();
        if mode == Mode::Focused && (previous.is_none() || previous != main && previous != search) {
            return Err(State::Focus);
        }
        let mut position = POINT::default();
        // SAFETY: Pointer restoration is limited to automatic idle sessions.
        let pointer = (mode.automatic() && unsafe { GetCursorPos(&mut position) }.is_ok())
            .then_some(Point::new(position.x, position.y));
        let activity = if mode.automatic() {
            Some(Activity::start()?)
        } else {
            None
        };
        if mode == Mode::Focused && foreground() != previous {
            return Err(State::Focus);
        }
        cancel.check()?;
        Ok(Self {
            client,
            mode,
            main,
            search: Cell::new(search),
            observed_frame: Cell::new(None),
            previous,
            pointer,
            activity,
            started: Cell::new(false),
            cancel,
        })
    }

    pub fn user_active(&self) -> bool {
        self.activity.as_ref().is_some_and(Activity::user_active)
    }

    fn owns(&self, window: Window) -> bool {
        if from_hwnd(window.hwnd()) != Some(window) || !visible(window) {
            return false;
        }
        Some(window) == self.main && title_is(window, self.client.main_title())
            || Some(window) == self.search.get() && title_is(window, self.client.search_title())
    }

    fn proceed(&self) -> Scan {
        if self.user_active() {
            return Err(State::Interrupted);
        }
        self.cancel.check()
    }

    pub fn check_capture(&self, window: Window, area: Rect) -> Scan {
        self.check(window)?;
        if area.empty() || bounds(window).intersect(area) != area || !unobscured(window, area) {
            return Err(State::Interrupted);
        }
        self.check(window)
    }

    fn can_input(&self, window: Window) -> Scan {
        self.check(window)?;
        // A modifier already held down could turn a query into an unintended shortcut.
        if [VK_SHIFT, VK_CONTROL, VK_MENU, VK_LWIN, VK_RWIN]
            .iter()
            .any(|key| unsafe { GetAsyncKeyState(key.0.into()) } < 0)
        {
            return Err(State::Interrupted);
        }
        Ok(())
    }

    fn can_point(&self, window: Window, position: Point, verified_menu: bool) -> Scan {
        if !bounds(window).contains(position) || !hit(window, position, verified_menu) {
            return Err(State::Interrupted);
        }
        self.can_input(window)
    }

    fn click_button(&self, window: Window, point: Point, right: bool, verified_menu: bool) -> Scan {
        let (down, up) = if right {
            (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP)
        } else {
            (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP)
        };
        self.can_point(window, point, verified_menu)?;
        send(&[movement(point), mouse(down, 0, 0, 0), mouse(up, 0, 0, 0)])
    }

    pub fn right_click(&self, window: Window, point: Point) -> Scan {
        self.click_button(window, point, true, false)
    }
    pub fn copy_click(&self, window: Window, point: Point) -> Scan {
        self.click_button(window, point, false, true)
    }

    fn shortcut(&self, window: Window, key: VIRTUAL_KEY) -> Scan {
        self.can_input(window)?;
        send(&[
            keyboard(VK_CONTROL, 0, KEYBD_EVENT_FLAGS::default()),
            keyboard(key, 0, KEYBD_EVENT_FLAGS::default()),
            keyboard(key, 0, KEYEVENTF_KEYUP),
            keyboard(VK_CONTROL, 0, KEYEVENTF_KEYUP),
        ])
    }

    pub fn open_search(&self, window: Window) -> Scan {
        self.shortcut(window, VK_F)
    }

    pub fn enter_query(&self, window: Window, query: &str) -> Scan {
        let mut input = Vec::with_capacity(query.len() * 2);
        for unit in query.encode_utf16() {
            input.push(keyboard(VIRTUAL_KEY(0), unit, KEYEVENTF_UNICODE));
            input.push(keyboard(
                VIRTUAL_KEY(0),
                unit,
                KEYEVENTF_UNICODE | KEYEVENTF_KEYUP,
            ));
        }
        self.shortcut(window, VK_A)?;
        self.can_input(window)?;
        send(&input)
    }

    pub fn escape(&self, window: Window) -> Scan {
        self.can_input(window)?;
        send(&[
            keyboard(VK_ESCAPE, 0, KEYBD_EVENT_FLAGS::default()),
            keyboard(VK_ESCAPE, 0, KEYEVENTF_KEYUP),
        ])
    }
}

impl Desktop for Guard {
    fn bounds(&self, window: Window) -> Rect {
        let frame = bounds(window);
        if self.client == Client::Wechat {
            // A moved/resized OCR target invalidates every cached physical
            // point, even if the old point still falls inside its new bounds.
            self.observed_frame.set(Some((window, frame)));
        }
        frame
    }

    fn search_window(&self) -> Option<Window> {
        if let Some(window) = self.search.get() {
            if self.owns(window) {
                return Some(window);
            }
        }
        let window = search_window(self.client, self.main);
        self.search.set(window);
        window
    }

    fn check(&self, window: Window) -> Scan {
        self.proceed()?;
        if self
            .observed_frame
            .get()
            .is_some_and(|(observed, frame)| observed == window && bounds(window) != frame)
        {
            return Err(State::Interrupted);
        }
        // SAFETY: Always require an actual visible, unminimized foreground window.
        if foreground() == Some(window)
            && self.owns(window)
            && !unsafe { IsIconic(window.hwnd()) }.as_bool()
        {
            Ok(())
        } else {
            Err(State::Interrupted)
        }
    }

    fn focus(&self, window: Window) -> Scan {
        self.proceed()?;
        if !self.owns(window) {
            return Err(State::Focus);
        }
        let active = foreground();
        if (self.mode == Mode::Focused || self.started.get())
            && !active.is_some_and(|w| self.owns(w))
        {
            return Err(if self.started.get() {
                State::Interrupted
            } else {
                State::Focus
            });
        }
        if active != Some(window) {
            restore_window(window);
        }
        for _ in 0..12 {
            self.proceed()?;
            if foreground() == Some(window) && !unsafe { IsIconic(window.hwnd()) }.as_bool() {
                self.check(window)?;
                self.started.set(true);
                return Ok(());
            }
            self.delay(50)?;
        }
        Err(State::Focus)
    }

    fn delay(&self, millis: u64) -> Scan {
        let mut remaining = millis;
        while remaining > 0 {
            let step = remaining.min(50);
            self.cancel.wait(step as u32)?;
            if self.user_active() {
                return Err(State::Interrupted);
            }
            remaining -= step;
        }
        Ok(())
    }

    fn click(&self, window: Window, point: Point) -> Scan {
        self.click_button(window, point, false, false)
    }

    fn scroll(&self, window: Window, point: Point, delta: i32) -> Scan {
        self.can_point(window, point, false)?;
        send(&[
            movement(point),
            mouse(MOUSEEVENTF_WHEEL, delta as u32, 0, 0),
        ])
    }
}

impl Drop for Guard {
    fn drop(&mut self) {
        if !self.started.get() || self.user_active() {
            return;
        }
        let Some(active) = foreground().filter(|window| self.owns(*window)) else {
            return;
        };
        if let Some(point) = self.pointer {
            if virtual_screen().contains(point) {
                let _ = send(&[movement(point)]);
            }
        }
        if let Some(previous) = self.previous {
            if previous != active
                && from_hwnd(previous.hwnd()) == Some(previous)
                && foreground() == Some(active)
                && !self.user_active()
            {
                // SAFETY: Restore the exact pre-scan HWND and PID only while
                // still in our client. Never reclaim focus after user activity.
                unsafe {
                    let _ = SetForegroundWindow(previous.hwnd());
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalized_coordinates_work_across_virtual_monitors() {
        assert_eq!(normalized_axis(-1920, -1920, 3840), 0);
        assert_eq!(normalized_axis(0, -1920, 3840), 32768);
        assert!(normalized_axis(1919, -1920, 3840) < 65_536);
        assert_eq!(normalized_axis(5, 5, 0), 0);
    }

    #[test]
    fn synthetic_input_tags_are_consistent() {
        let key = keyboard(VK_F, 0, KEYBD_EVENT_FLAGS::default());
        let pointer = mouse(MOUSEEVENTF_WHEEL, (-360_i32) as u32, 0, 0);
        // These are local data structures. No events are sent.
        unsafe {
            assert_eq!(key.Anonymous.ki.dwExtraInfo, AUTOMATION_TAG);
            assert_eq!(pointer.Anonymous.mi.dwExtraInfo, AUTOMATION_TAG);
            assert_eq!(pointer.Anonymous.mi.mouseData as i32, -360);
        }
    }
}
