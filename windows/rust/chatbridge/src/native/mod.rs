mod activity;
mod automation;
mod clipboard;
mod desktop;
mod launch;
mod ocr;

use std::cell::RefCell;
use windows::Win32::System::WinRT::{
    RoInitialize, RoUninitialize, RO_INIT_MULTITHREADED, RO_INIT_SINGLETHREADED,
};

use crate::{
    cancel::{Cancellation, Exclusive},
    protocol::{Client, History, Mode, Scan, State, Summary, Wire},
    qq,
    screen::{Desktop, Point, Rect, Window},
    wechat::{self, Line, WechatUi},
};
use automation::Automation;
use clipboard::Clipboard;
use desktop::{Guard, PhysicalPixels};
use ocr::Engine;

struct Runtime;
impl Runtime {
    fn enter(single: bool) -> Scan<Self> {
        // SAFETY: The bridge owns this fresh worker thread and all of its COM
        // resources are released before Runtime leaves scope.
        unsafe {
            RoInitialize(if single {
                RO_INIT_SINGLETHREADED
            } else {
                RO_INIT_MULTITHREADED
            })
            .map_err(|_| State::Error)?;
        }
        Ok(Self)
    }
}
impl Drop for Runtime {
    fn drop(&mut self) {
        // SAFETY: Balances exactly one successful RoInitialize on this thread.
        unsafe {
            RoUninitialize();
        }
    }
}

struct Session {
    clipboard: Option<RefCell<Clipboard>>,
    engine: Option<Engine>,
    ui: Automation,
    guard: Guard,
}

impl Desktop for Session {
    fn bounds(&self, window: Window) -> Rect {
        self.guard.bounds(window)
    }
    fn search_window(&self) -> Option<Window> {
        self.guard.search_window()
    }
    fn check(&self, window: Window) -> Scan {
        self.guard.check(window)
    }
    fn focus(&self, window: Window) -> Scan {
        self.guard.focus(window)
    }
    fn delay(&self, millis: u64) -> Scan {
        self.guard.delay(millis)
    }
    fn click(&self, window: Window, point: Point) -> Scan {
        self.guard.click(window, point)
    }
    fn scroll(&self, window: Window, point: Point, delta: i32) -> Scan {
        self.guard.scroll(window, point, delta)
    }
}

impl WechatUi for Session {
    fn open_search(&self, window: Window) -> Scan {
        self.guard.open_search(window)
    }
    fn enter_query(&self, window: Window, term: &str) -> Scan {
        self.check(window)?;
        if !self.ui.search_focus_safe(window, self.bounds(window)) {
            return Err(State::Interrupted);
        }
        self.guard.enter_query(window, term)
    }

    fn ocr(&self, window: Window, area: Rect) -> Scan<Vec<Line>> {
        self.engine
            .as_ref()
            .ok_or(State::OcrUnavailable)?
            .read(&self.guard, window, area)
    }

    fn group_header(&self, window: Window, heading: Rect, title: &str) -> bool {
        self.check(window).is_ok() && self.ui.group_header(window, heading, title)
    }

    fn text_at(&self, window: Window, point: Point, panel: Rect) -> Option<String> {
        self.check(window).ok()?;
        self.ui.text_at(window, point, panel)
    }

    fn right_click(&self, window: Window, point: Point) -> Scan {
        self.guard.right_click(window, point)
    }

    fn copy_menu(&self, window: Window, area: Rect) -> Option<Point> {
        self.check(window).ok()?;
        self.ui.copy_menu(window, area)
    }

    fn copy_click(&self, window: Window, target: Point) -> Scan {
        self.check(window)?;
        let mut clip = self
            .clipboard
            .as_ref()
            .ok_or(State::ClipboardUnavailable)?
            .borrow_mut();
        clip.arm(window.pid)?;
        let result = self.guard.copy_click(window, target);
        if result.is_err() {
            clip.disarm();
        }
        result
    }

    fn escape(&self, window: Window) -> Scan {
        self.guard.escape(window)
    }

    fn clipboard_available(&self) -> bool {
        self.clipboard
            .as_ref()
            .is_some_and(|clip| clip.borrow().available())
    }

    fn copied_text(&self, window: Window) -> Scan<Option<String>> {
        self.check(window)?;
        self.clipboard
            .as_ref()
            .ok_or(State::ClipboardUnavailable)?
            .borrow_mut()
            .read()
    }
}

pub(crate) fn open(client: Client) -> i32 {
    let Ok(_runtime) = Runtime::enter(true) else {
        return 1;
    };
    let Ok(_exclusive) = Exclusive::acquire() else {
        return 1;
    };
    launch::open(client)
}

pub(crate) fn history(job: &History, wire: &mut Wire<'_>) -> Scan<Summary> {
    let cancel = Cancellation::new(job.mode)?;
    let _exclusive = Exclusive::acquire()?;
    let _runtime = Runtime::enter(false)?;
    let _physical = PhysicalPixels::enter();
    let main = desktop::main_window(job.client);
    if main.is_none() && job.client == Client::Qq {
        return Err(State::NotOpen);
    }
    let search = desktop::search_window(job.client, main);
    if main.is_none() && search.is_none() {
        return Err(State::NotOpen);
    }
    if job.mode == Mode::Focused {
        let active = desktop::foreground();
        if active.is_none() || active != main && active != search {
            return Err(State::Focus);
        }
    }
    cancel.check()?;
    let ui = Automation::new()?;
    if main.is_some_and(|window| ui.sign_in(window, job.client)) {
        return Err(State::LoginRequired);
    }
    cancel.check()?;
    let engine = if job.client == Client::Wechat {
        Some(Engine::new()?)
    } else {
        None
    };
    let guard = Guard::begin(job.client, job.mode, main, search, cancel)?;
    let clipboard = if job.client == Client::Wechat {
        Some(RefCell::new(
            Clipboard::capture().ok_or(State::ClipboardUnavailable)?,
        ))
    } else {
        None
    };
    let session = Session {
        clipboard,
        engine,
        ui,
        guard,
    };
    let result = match job.client {
        Client::Qq => qq::scan(&session, job, main.ok_or(State::NotOpen)?, wire),
        Client::Wechat => wechat::scan(&session, job, main, search, wire),
    };
    if let Some(clip) = &session.clipboard {
        clip.borrow_mut().restore(!session.guard.user_active())?;
    }
    if session.guard.user_active() {
        return Err(State::Interrupted);
    }
    result
}
