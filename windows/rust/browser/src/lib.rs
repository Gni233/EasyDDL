//! Shared single-threaded WebView2 host for the Windows bridge commands.
//!
//! A bridge owns its STA, window and message loop. COM objects never leave that
//! thread. Callbacks can start a local future with [Browser::spawn] without a
//! nested message pump, including during navigation and download decisions.

mod runtime;
mod ucas;
mod web;
mod window;

use std::{
    cell::{Cell, RefCell},
    path::PathBuf,
    rc::Rc,
};

pub use runtime::open;
pub use ucas::run;
pub use web::Cookie;
pub use window::valid_parent;

/// Window and profile settings. Sizes are in logical pixels at 96 DPI.
#[derive(Clone)]
pub struct Options {
    pub profile: PathBuf,
    pub title: String,
    pub size: (i32, i32),
    pub min_size: (i32, i32),
    pub visible: bool,
    /// Native parent HWND and its process ID, for embedding.
    pub parent: Option<(isize, u32)>,
    /// Stop the bridge when this process exits, even without an HWND.
    pub parent_pid: Option<u32>,
    /// Read newline-delimited UTF-8 commands. EOF closes the bridge.
    pub stdin: bool,
    /// Zero disables the corresponding timer.
    pub tick_ms: u32,
    pub timeout_ms: u32,
    pub messages: bool,
    pub dialogs: bool,
    pub frames: bool,
    /// Block requests except GET/HEAD to endpoints allowed by [Handler::resource].
    pub read_only: bool,
    /// Disable context menus, save shortcuts, external drops and file selection.
    pub locked: bool,
    pub toolbar: Vec<Button>,
    pub address: bool,
    pub status: Option<String>,
}

impl Options {
    pub fn new(profile: impl Into<PathBuf>) -> Self {
        Self {
            profile: profile.into(),
            title: "EasyDDL".into(),
            size: (960, 720),
            min_size: (480, 320),
            visible: true,
            parent: None,
            parent_pid: None,
            stdin: false,
            tick_ms: 0,
            timeout_ms: 0,
            messages: false,
            dialogs: true,
            frames: false,
            read_only: false,
            locked: false,
            toolbar: Vec::new(),
            address: false,
            status: None,
        }
    }
}

#[derive(Clone, Debug)]
pub struct Button {
    pub id: u16,
    pub label: String,
    pub enabled: bool,
    /// A value of Some makes the button a two-state check box.
    pub checked: Option<bool>,
}

impl Button {
    pub fn new(id: u16, label: impl Into<String>) -> Self {
        Self {
            id,
            label: label.into(),
            enabled: true,
            checked: None,
        }
    }
}

#[derive(Clone, Debug)]
pub struct Navigation {
    pub id: u64,
    pub url: String,
    pub redirected: bool,
    pub user: bool,
}

#[derive(Clone, Copy, Debug)]
pub struct Completed {
    pub id: u64,
    pub success: bool,
    pub canceled: bool,
    pub status: i32,
    pub error: i32,
}

pub struct Download {
    pub url: String,
    /// -1 when the server did not specify a length.
    pub total: i64,
}

pub enum DownloadAction {
    Cancel,
    Default,
    Save { path: PathBuf, limit: u64 },
}

#[non_exhaustive]
pub enum Event {
    Ready,
    /// Top-level DOMContentLoaded, with the corresponding navigation ID.
    /// A page can still be loading images and other subresources here.
    DocumentLoaded(u64),
    Completed(Completed),
    SourceChanged,
    FrameLoaded,
    Tick,
    Timeout,
    ProcessFailed,
    Button(u16),
    Input(String),
    Eof,
    Focus {
        previous: bool,
    },
    Message {
        source: String,
        text: String,
        files: Vec<PathBuf>,
    },
    Downloaded {
        success: bool,
        bytes: u64,
    },
}

/// All methods run synchronously on the GUI thread. Navigation, popups, page
/// permissions and downloads are denied until the bridge explicitly opts in.
#[allow(unused_variables)]
pub trait Handler {
    fn event(&self, v: Browser, event: Event) {}
    fn navigation(&self, v: Browser, n: Navigation) -> bool {
        false
    }
    fn frame_navigation(&self, v: Browser, n: Navigation) -> bool {
        true
    }
    fn resource(&self, v: Browser, url: String, method: String) -> bool {
        false
    }
    /// True permits a default WebView2 popup for a user-initiated web link.
    fn new_window(&self, v: Browser, url: String, user: bool) -> bool {
        false
    }
    /// True leaves the decision to the WebView2 permission prompt.
    fn permission(&self, v: Browser) -> bool {
        false
    }
    fn download(&self, v: Browser, d: Download) -> DownloadAction {
        DownloadAction::Cancel
    }
    /// Applies to user-initiated closes. Explicit [Browser::close] bypasses this.
    fn closing(&self, v: Browser) -> bool {
        true
    }
}

/// Cheap, thread-affine reference to a window or a secondary controller.
#[derive(Clone)]
pub struct Browser(Rc<View>);

struct View {
    host: Rc<runtime::Host>,
    secondary: bool,
    handler: RefCell<Option<Rc<dyn Handler>>>,
    page: RefCell<Option<Rc<web::Page>>>,
    result: Cell<Option<i32>>,
    visible: Cell<bool>,
}

impl Browser {
    fn new(host: Rc<runtime::Host>, handler: impl Handler + 'static, secondary: bool) -> Self {
        Self(Rc::new(View {
            visible: Cell::new(!secondary && host.options.visible),
            host,
            secondary,
            handler: RefCell::new(Some(Rc::new(handler))),
            page: RefCell::new(None),
            result: Cell::new(None),
        }))
    }

    fn handler(&self) -> Option<Rc<dyn Handler>> {
        if self.closed() {
            None
        } else {
            self.0.handler.borrow().clone()
        }
    }

    fn event(&self, event: Event) {
        if let Some(handler) = self.handler() {
            handler.event(self.clone(), event);
        }
    }

    fn shutdown(&self) {
        if self.0.result.get().is_none() {
            self.0.result.set(Some(0));
        }
        self.0.handler.take();
        if let Some(page) = self.0.page.take() {
            page.shutdown();
        }
    }

    pub fn closed(&self) -> bool {
        self.0.result.get().is_some() || self.0.host.exiting.get()
    }

    /// First close wins. Controller cleanup runs after the callback returns.
    pub fn close(&self, result: i32) {
        if !self.closed() {
            self.0.result.set(Some(result));
            if !self.0.secondary {
                self.0.host.exiting.set(true);
            }
            self.0.host.wake();
        }
    }
}
