//! Unicode child controls for the Windows workbench. All methods belong to the
//! parent window's UI thread. Poll after dispatch and feed committed text back
//! into the next frame. Text from multiline controls uses LF line endings.

use std::cell::{Cell, RefCell};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::path::PathBuf;
use std::ptr::{null, null_mut};
use std::rc::Rc;

use windows_sys::core::w;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::System::Threading::GetCurrentThreadId;
use windows_sys::Win32::UI::{
    Controls::*, Input::KeyboardAndMouse::*, Shell::*, WindowsAndMessaging::*,
};

mod cover;
pub use cover::FieldImage;
mod display;
mod input;
mod native;
mod services;
mod transfer;
use input::parent_proc;
use native::Control;
use services::Services;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Kind {
    #[default]
    Line,
    Password,
    Multi,
    Chat,
    Answer,
}

impl Kind {
    fn multiline(self) -> bool {
        matches!(self, Self::Multi | Self::Chat | Self::Answer)
    }
}

/// Parent client x, y, width, height, all in device-independent pixels.
pub type Bounds = (f32, f32, f32, f32);

/// The parent paints the outline and padding. Colors are opaque 0xRRGGBB.
/// Do not derive Debug here or on Event. Text can contain credentials.
#[derive(Clone, Default)]
pub struct Edit {
    pub id: u32,
    pub rect: Bounds,
    pub clip: Bounds,
    pub kind: Kind,
    pub text: String,
    pub hint: String,
    pub label: String,
    pub size: f32,
    pub weight: u16,
    pub color: u32,
    pub muted: u32,
    pub surface: u32,
    /// Limit for user input in UTF-16 units. Zero selects the default.
    pub limit: usize,
    pub disabled: bool,
    pub read_only: bool,
}

#[derive(PartialEq, Eq)]
pub enum Event {
    Changed(u32, String),
    Enter(u32),
    Escape(u32),
    /// True for Shift+Tab.
    Tab(u32, bool),
    Focus(u32),
    Blur(u32),
    /// Local paths for the answer draft. This never opens or uploads a file.
    Drop(u32, Vec<PathBuf>),
}

impl Event {
    fn field_id(&self) -> u32 {
        match self {
            Self::Changed(id, _)
            | Self::Tab(id, _)
            | Self::Drop(id, _)
            | Self::Enter(id)
            | Self::Escape(id)
            | Self::Focus(id)
            | Self::Blur(id) => *id,
        }
    }
}

#[derive(Default)]
struct Queue {
    events: RefCell<VecDeque<Event>>,
    problem: Cell<Option<&'static str>>,
}

struct Field {
    id: u32,
    hwnd: Cell<HWND>,
    kind: Kind,
    queue: Rc<Queue>,
    committed: RefCell<String>,
    composing: Cell<bool>,
    high_surrogate: Cell<Option<u16>>,
    setting: Cell<bool>,
    writable: Cell<bool>,
    palette: Cell<display::Palette>,
    reflow: Cell<bool>,
    services: Rc<Services>,
    hint: RefCell<Vec<u16>>,
    drops: transfer::Drops,
}

// Callbacks never borrow Edits. A cloned Rc protects the field across a
// synchronous SendMessage, including one that destroys the child.
thread_local! {
    static FIELDS: RefCell<BTreeMap<HWND, Rc<Field>>> = const { RefCell::new(BTreeMap::new()) };
    // Retire the token at WM_NCDESTROY. An HWND can later be recycled.
    static PARENTS: RefCell<BTreeSet<usize>> = const { RefCell::new(BTreeSet::new()) };
}

fn lookup(hwnd: HWND) -> Option<Rc<Field>> {
    FIELDS.with(|fields| fields.borrow().get(&hwnd).cloned())
}

pub struct Edits {
    parent: HWND,
    queue: Rc<Queue>,
    controls: BTreeMap<u32, Control>,
    services: Rc<Services>,
}

impl Edits {
    pub fn new(parent: isize) -> Self {
        let parent = parent as HWND;
        let queue = Rc::new(Queue::default());
        let token = Rc::as_ptr(&queue) as usize;
        let attached = unsafe {
            GetWindowThreadProcessId(parent, null_mut()) == GetCurrentThreadId()
                && SetWindowSubclass(parent, Some(parent_proc), token, 0) != 0
        };
        if attached {
            PARENTS.with(|set| set.borrow_mut().insert(token));
        }
        Self {
            parent: if attached { parent } else { null_mut() },
            queue,
            controls: BTreeMap::new(),
            services: Rc::new(Services::new(attached)),
        }
    }

    pub fn sync(&mut self, scale: f32, spec: &[Edit]) -> Result<(), String> {
        let token = Rc::as_ptr(&self.queue) as usize;
        if !PARENTS.with(|set| set.borrow().contains(&token)) {
            return Err("输入框所在窗口不可用。".into());
        }
        if !scale.is_finite() || scale <= 0.0 {
            return Err("输入框缩放比例无效。".into());
        }
        let requested = spec
            .iter()
            .map(|edit| (edit.id, edit.kind))
            .collect::<BTreeMap<_, _>>();
        if requested.len() != spec.len() {
            return Err("输入框编号重复。".into());
        }
        self.controls.retain(|id, control| {
            !control.field.hwnd.get().is_null() && requested.get(id) == Some(&control.field.kind)
        });
        for edit in spec {
            let control = match self.controls.entry(edit.id) {
                std::collections::btree_map::Entry::Occupied(slot) => slot.into_mut(),
                std::collections::btree_map::Entry::Vacant(slot) => slot.insert(Control::new(
                    self.parent,
                    edit,
                    self.queue.clone(),
                    self.services.clone(),
                )?),
            };
            control.update(scale, edit)?;
        }
        if let Some(problem) = self.queue.problem.take() {
            return Err(problem.into());
        }
        Ok(())
    }

    pub fn poll(&mut self) -> Option<Event> {
        for control in self.controls.values() {
            control.field.finish_read();
            control.reflow();
        }
        self.queue.events.borrow_mut().pop_front()
    }

    fn give_focus(&self, id: u32) -> Option<HWND> {
        let hwnd = self.hwnd(id) as HWND;
        unsafe {
            if hwnd.is_null() || IsWindowEnabled(hwnd) == 0 || IsWindowVisible(hwnd) == 0 {
                return None;
            }
            SetFocus(hwnd);
            (GetFocus() == hwnd).then_some(hwnd)
        }
    }

    /// Give the control focus and select the whole value or place the caret at the end.
    pub fn focus(&mut self, id: u32, all: bool) -> bool {
        let Some(hwnd) = self.give_focus(id) else {
            return false;
        };
        if !self.composing() {
            unsafe {
                let end = GetWindowTextLengthW(hwnd).max(0);
                SendMessageW(
                    hwnd,
                    EM_SETSEL,
                    if all { 0 } else { end as usize },
                    end as isize,
                );
                SendMessageW(hwnd, EM_SCROLLCARET, 0, 0);
            }
        }
        true
    }

    /// Focus and select only the leading placeholder of an example. Call after
    /// sync. A stale example or an active composition leaves the selection alone.
    pub fn select_prefix(&mut self, id: u32, prefix: &str) -> bool {
        let Some(control) = self.controls.get(&id) else {
            return false;
        };
        let field = &control.field;
        if prefix.is_empty() || self.composing() || !field.committed.borrow().starts_with(prefix) {
            return false;
        }
        let Some(hwnd) = self.give_focus(id) else {
            return false;
        };
        let units = native::native_text(prefix, field.kind.multiline()).len() - 1;
        unsafe {
            SendMessageW(hwnd, EM_SETSEL, 0, units as isize);
            SendMessageW(hwnd, EM_SCROLLCARET, 0, 0);
        }
        true
    }

    pub fn focused(&self) -> Option<u32> {
        let focus = unsafe { GetFocus() };
        self.controls.iter().find_map(|(id, control)| {
            (!focus.is_null() && control.field.hwnd.get() == focus).then_some(*id)
        })
    }

    /// Returns the native child HWND for accessibility or zero while absent.
    pub fn hwnd(&self, id: u32) -> isize {
        self.controls
            .get(&id)
            .map_or(0, |c| c.field.hwnd.get() as isize)
    }

    pub fn composing(&self) -> bool {
        self.controls.values().any(|c| c.field.composing.get())
    }
}

impl Drop for Edits {
    fn drop(&mut self) {
        self.controls.clear();
        let token = Rc::as_ptr(&self.queue) as usize;
        if PARENTS.with(|set| set.borrow_mut().remove(&token)) {
            unsafe {
                RemoveWindowSubclass(self.parent, Some(parent_proc), token);
            }
        }
    }
}
