use crate::{
    events::Events,
    tree::{Tree, Window},
    Element, Event, Role,
};
use std::{
    cell::RefCell,
    collections::BTreeMap,
    marker::PhantomData,
    rc::Rc,
    sync::{Arc, Weak},
};
use windows::Win32::{
    Foundation::{HWND as ComHwnd, LPARAM as ComLparam, WPARAM as ComWparam},
    UI::Accessibility::{
        IRawElementProviderSimple, UiaRect, UiaReturnRawElementProvider, UiaRootObjectId,
    },
};
use windows_sys::Win32::{
    Foundation::*,
    Graphics::Gdi::ClientToScreen,
    System::Threading::GetCurrentThreadId,
    UI::{
        Input::KeyboardAndMouse::{GetFocus, IsWindowEnabled},
        Shell::{DefSubclassProc, RemoveWindowSubclass, SetWindowSubclass},
        WindowsAndMessaging::*,
    },
};

impl Window {
    /// Read only the HWND attached to this instance. PMv2 client coordinates
    /// and the translated origin are already physical pixels.
    fn read(hwnd: HWND) -> Self {
        unsafe {
            let mut client = RECT::default();
            let mut origin = POINT::default();
            if GetClientRect(hwnd, &mut client) == 0 || ClientToScreen(hwnd, &mut origin) == 0 {
                return Self::default();
            }
            Self {
                bounds: UiaRect {
                    left: origin.x.into(),
                    top: origin.y.into(),
                    width: client.right.max(0).into(),
                    height: client.bottom.max(0).into(),
                },
                enabled: IsWindowEnabled(hwnd) != 0,
                focused: GetFocus() == hwnd,
                visible: IsWindowVisible(hwnd) != 0 && IsIconic(hwnd) == 0,
            }
        }
    }
}

// SetWindowSubclass callbacks run only on the owning UI thread. A weak lookup
// avoids handing a borrowed Access (or a raw app pointer) to a window procedure.
thread_local! {
    static WINDOWS: RefCell<BTreeMap<isize, Weak<Tree>>> = const { RefCell::new(BTreeMap::new()) };
}

const SUBCLASS_ID: usize = 0x45445541;

struct Field {
    before: usize,
    hwnd: isize,
    spec: Element,
}

impl Field {
    fn read(parent: isize, id: u32, handle: isize, origin: UiaRect, scale: f32) -> Option<Self> {
        let hwnd = handle as HWND;
        let mut rect = RECT::default();
        unsafe {
            if hwnd.is_null()
                || GetWindowThreadProcessId(hwnd, std::ptr::null_mut()) != GetCurrentThreadId()
                || GetParent(hwnd) != parent as HWND
                || GetWindowLongW(hwnd, GWL_STYLE) as u32 & WS_CHILD == 0
                || GetDlgCtrlID(hwnd) as u32 != id
                || GetWindowRect(hwnd, &mut rect) == 0
            {
                return None;
            }
        }
        let scale = if scale.is_finite() && scale > 0. {
            scale
        } else {
            1.
        };
        Some(Self {
            before: usize::MAX,
            hwnd: handle,
            // Geometry allows hit testing. Never copy text or labels from the HWND.
            spec: Element {
                id,
                rect: (
                    (rect.left as f32 - origin.left as f32) / scale,
                    (rect.top as f32 - origin.top as f32) / scale,
                    rect.right.saturating_sub(rect.left) as f32 / scale,
                    rect.bottom.saturating_sub(rect.top) as f32 / scale,
                ),
                role: Role::Text,
                ..Element::default()
            },
        })
    }
}

fn lookup(hwnd: HWND) -> Option<Arc<Tree>> {
    WINDOWS
        .try_with(|m| m.borrow().get(&(hwnd as isize))?.upgrade())
        .ok()
        .flatten()
}

pub(crate) fn wake(hwnd: isize) -> bool {
    hwnd != 0 && unsafe { PostMessageW(hwnd as HWND, WM_NULL, 0, 0) != 0 }
}

fn detach(tree: &Tree) {
    let hwnd = tree.hwnd as HWND;
    {
        let mut state = tree.state();
        if !state.active {
            return;
        }
        state.close();
    }
    let _ = WINDOWS.try_with(|m| m.borrow_mut().remove(&tree.hwnd));
    unsafe {
        RemoveWindowSubclass(hwnd, Some(subclass), SUBCLASS_ID);
        // Release the HWND mapping before Windows can recycle the handle.
        // Actual COM disconnection runs after the message has returned.
        UiaReturnRawElementProvider(ComHwnd(hwnd), ComWparam(0), ComLparam(0), None);
    }
}

unsafe extern "system" fn subclass(
    hwnd: HWND,
    msg: u32,
    w: WPARAM,
    l: LPARAM,
    _: usize,
    _: usize,
) -> LRESULT {
    match msg {
        // Compare low 32 bits, accepting both zero- and sign-extended object IDs.
        WM_GETOBJECT if l as i32 == UiaRootObjectId => {
            if let Some(tree) = lookup(hwnd) {
                let window = Window::read(hwnd);
                {
                    let mut state = tree.state();
                    state.set_window(window);
                    // Establish a baseline before the first client subscribes,
                    // even if layout has not changed since the previous frame.
                    if !state.exposed {
                        state.exposed = true;
                        state.dirty = true;
                        wake(tree.hwnd);
                    }
                }
                if let Ok(root) = tree.root.cast::<IRawElementProviderSimple>() {
                    return UiaReturnRawElementProvider(
                        ComHwnd(hwnd),
                        ComWparam(w),
                        ComLparam(l),
                        &root,
                    )
                    .0;
                }
            }
        }
        WM_NCDESTROY => {
            if let Some(tree) = lookup(hwnd) {
                detach(&tree);
            }
        }
        WM_PARENTNOTIFY if u32::from(w as u16) == WM_DESTROY => {
            if let Some(tree) = lookup(hwnd) {
                tree.state().remove_field(l);
            }
        }
        WM_WINDOWPOSCHANGED | WM_SIZE | WM_MOVE | WM_SHOWWINDOW | WM_ENABLE | WM_SETFOCUS
        | WM_KILLFOCUS | WM_DPICHANGED => {
            let result = DefSubclassProc(hwnd, msg, w, l);
            if let Some(tree) = lookup(hwnd) {
                let window = Window::read(hwnd);
                tree.state().set_window(window);
            }
            return result;
        }
        _ => {}
    }
    DefSubclassProc(hwnd, msg, w, l)
}

/// One provider per top-level workbench HWND. Keep it on the owning thread
/// and drop it before uninitializing COM. Destroying the HWND first is safe.
pub struct Access {
    pub(crate) tree: Arc<Tree>,
    events: Events,
    fields: Vec<Field>,
    _ui_thread: PhantomData<Rc<()>>,
}

impl Access {
    /// Attach to an existing window on this thread. No changes to the main
    /// window procedure, native controls, or global accessibility settings.
    pub fn new(parent: isize) -> Result<Self, String> {
        let hwnd = parent as HWND;
        if hwnd.is_null()
            || unsafe {
                GetWindowThreadProcessId(hwnd, std::ptr::null_mut()) != GetCurrentThreadId()
            }
        {
            return Err("请在窗口所属线程初始化无障碍支持".into());
        }
        if lookup(hwnd).is_some() {
            return Err("窗口已启用无障碍支持".into());
        }
        let tree = Tree::new(parent, Window::read(hwnd));
        if unsafe { SetWindowSubclass(hwnd, Some(subclass), SUBCLASS_ID, 0) } == 0 {
            return Err("未能为窗口启用无障碍支持".into());
        }
        WINDOWS.with(|m| m.borrow_mut().insert(parent, Arc::downgrade(&tree)));
        Ok(Self {
            tree,
            events: Events::default(),
            fields: Vec::new(),
            _ui_thread: PhantomData,
        })
    }

    /// Publish the current layout and painted focus after a frame. Pass
    /// DPI / 96 and omit controls occluded by a modal. Invalid rectangles,
    /// blank labels and subsequent occurrences of a duplicate ID are ignored.
    pub fn sync(&mut self, scale: f32, items: &[Element], focused: Option<u32>) {
        self.tree.state().sync(scale, items, focused);
    }

    /// Like `sync`, with native EDIT HWNDs positioned among the painted controls.
    /// Call after the native controls are synchronized. Supply enabled tab stops
    /// in keyboard order as (control ID, 0) or (field ID, child HWND).
    pub fn sync_with_fields(
        &mut self,
        scale: f32,
        items: &[Element],
        focused: Option<u32>,
        tab: impl IntoIterator<Item = (u32, isize)>,
    ) {
        self.fields.clear();
        let origin = {
            let state = self.tree.state();
            if !state.active {
                return;
            }
            state.window.bounds
        };
        let mut pending = 0;
        let mut start = 0;
        // Place each run of fields just before the following tab stop,
        // preserving static labels and disabled painted controls.
        for (id, hwnd) in tab {
            if hwnd != 0 {
                if let Some(field) = Field::read(self.tree.hwnd, id, hwnd, origin, scale) {
                    self.fields.push(field);
                }
            } else if pending < self.fields.len() {
                if let Some(offset) = items[start..].iter().position(|item| item.id == id) {
                    let before = start + offset;
                    for field in &mut self.fields[pending..] {
                        field.before = before;
                    }
                    pending = self.fields.len();
                    start = before + 1;
                }
            }
        }
        if self.fields.is_empty() {
            self.sync(scale, items, focused);
            return;
        }
        let mut controls = items.iter().enumerate().peekable();
        let mut fields = self.fields.iter().peekable();
        let order = std::iter::from_fn(move || match (controls.peek(), fields.peek()) {
            (Some((i, _)), Some(field)) if *i < field.before => {
                controls.next().map(|(_, e)| (e, 0))
            }
            (_, Some(_)) => fields.next().map(|field| (&field.spec, field.hwnd)),
            _ => controls.next().map(|(_, e)| (e, 0)),
        });
        self.tree
            .state()
            .sync_ordered(scale, order, items.len() + self.fields.len(), focused);
    }

    /// Drain after DispatchMessage. Stale requests for removed or disabled
    /// controls are discarded before they can reach the app's action handler.
    pub fn poll(&mut self) -> Option<Event> {
        self.events.flush(&self.tree);
        let event = self.tree.state().poll();
        if let Some(Event::Invoke(id)) = event {
            self.invoked(id);
        }
        event
    }

    /// Notify a listening screen reader about a mouse or keyboard invocation.
    /// UIA requests returned by `poll` already receive this notification.
    pub fn invoked(&self, id: u32) {
        self.events.invoked(&self.tree, id);
    }
}

impl Drop for Access {
    fn drop(&mut self) {
        detach(&self.tree);
        self.events.flush(&self.tree);
    }
}
