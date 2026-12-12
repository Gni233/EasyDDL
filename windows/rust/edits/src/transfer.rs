//! Drop targets accept copies only. An answer queues paths for the draft. A
//! chat editor inserts Unicode text at the caret, never runs a send command.

use super::*;
use std::ffi::OsString;
use std::fs::File;
use std::io::Read;
use std::os::windows::ffi::OsStringExt;
use std::sync::mpsc::{self, Receiver, TryRecvError};

use windows::Win32::{
    Foundation::{HWND as Window, POINTL, S_OK},
    System::{
        Com::{IDataObject, DVASPECT_CONTENT, FORMATETC, STGMEDIUM, TYMED_HGLOBAL},
        Ole::{
            IDropTarget, IDropTarget_Impl, RegisterDragDrop, ReleaseStgMedium, RevokeDragDrop,
            CF_HDROP, CF_UNICODETEXT, DROPEFFECT, DROPEFFECT_COPY, DROPEFFECT_NONE,
        },
        SystemServices::MODIFIERKEYS_FLAGS,
    },
};
use windows_core::{implement, Ref, Result as ComResult};
use windows_sys::Win32::{
    Graphics::Gdi::InvalidateRect,
    System::Memory::{GlobalLock, GlobalSize, GlobalUnlock},
};

#[cfg(test)]
mod ole_tests;

const FILE_BYTES: u64 = 2_000_000;
const EMPTY: &str = "拖入的文件没有可读取的文本。";
const TOO_LONG: &str = "拖入的文本太长，请分段粘贴。";
const UNREADABLE: &str = "无法读取拖入的内容，可以直接粘贴文本。";

#[derive(Default)]
pub(super) struct Drops {
    registered: Cell<bool>,
    accepted: Cell<bool>,
    reading: RefCell<Option<Receiver<Result<String, &'static str>>>>,
}

impl Drops {
    pub(super) fn cancel_read(&self) {
        self.reading.borrow_mut().take();
    }
}

impl Field {
    pub(super) fn register_drop(&self) {
        if !matches!(self.kind, Kind::Chat | Kind::Answer) {
            return;
        }
        let hwnd = self.hwnd.get();
        if self.services.initialized {
            let target: IDropTarget = Target {
                hwnd: hwnd as isize,
            }
            .into();
            if unsafe { RegisterDragDrop(Window(hwnd), &target) }.is_ok() {
                self.drops.registered.set(true);
                return;
            }
        }
        // The shell can still transfer file paths without a COM drop target.
        unsafe {
            DragAcceptFiles(hwnd, 1);
        }
    }

    pub(super) fn unregister_drop(&self) {
        self.drops.cancel_read();
        if self.drops.registered.replace(false) {
            unsafe {
                let _ = RevokeDragDrop(Window(self.hwnd.get()));
            }
        }
    }

    fn accepts_drop(&self) -> bool {
        matches!(self.kind, Kind::Chat | Kind::Answer)
            && self.writable.get()
            && !self.composing.get()
            && self.drops.reading.borrow().is_none()
            && !self.hwnd.get().is_null()
    }

    fn problem(&self, message: &'static str) {
        self.queue.problem.set(Some(message));
        unsafe {
            let parent = GetParent(self.hwnd.get());
            if !parent.is_null() {
                InvalidateRect(parent, null(), 0);
            }
        }
    }

    pub(super) unsafe fn shell_drop(&self, hdrop: HDROP) {
        if hdrop.is_null() {
            return;
        }
        if self.accepts_drop() {
            self.files(paths(hdrop));
        }
        DragFinish(hdrop);
    }

    fn files(&self, paths: Vec<PathBuf>) -> bool {
        if paths.is_empty() || !self.accepts_drop() {
            return false;
        }
        if self.kind == Kind::Answer {
            self.emit(Event::Drop(self.id, paths));
            return true;
        }
        self.focus_drop();
        // Reading a cloud or network file can block. Only the UI thread
        // touches the control. A model replacement cancels the old receiver.
        let remaining = self.remaining(0);
        let (sender, receiver) = mpsc::channel();
        let ui = unsafe { GetCurrentThreadId() };
        let worker = std::thread::Builder::new()
            .name("easyddl-text-drop".into())
            .spawn(move || {
                if sender.send(transcript(paths, remaining)).is_ok() {
                    unsafe {
                        PostThreadMessageW(ui, WM_NULL, 0, 0);
                    }
                }
            });
        if worker.is_err() {
            self.problem(UNREADABLE);
            return false;
        }
        self.drops.reading.replace(Some(receiver));
        true
    }

    // Focus on the drop itself. A background file reader must not pull focus
    // back from another control or app once the user has moved on.
    fn focus_drop(&self) {
        let hwnd = self.hwnd.get();
        unsafe {
            if !hwnd.is_null() && IsWindowVisible(hwnd) != 0 && IsWindowEnabled(hwnd) != 0 {
                SetFocus(hwnd);
            }
        }
    }

    pub(super) fn finish_read(&self) {
        if self.composing.get() {
            return;
        }
        let result = {
            let reading = self.drops.reading.borrow();
            let Some(receiver) = reading.as_ref() else {
                return;
            };
            match receiver.try_recv() {
                Err(TryRecvError::Empty) => return,
                Err(TryRecvError::Disconnected) => Err(UNREADABLE),
                Ok(result) => result,
            }
        };
        self.drops.cancel_read();
        if !self.accepts_drop() {
            return;
        }
        match result {
            Ok(text) => {
                self.insert(&text);
            }
            Err(message) => self.problem(message),
        }
    }

    fn insert(&self, text: &str) -> bool {
        if !self.accepts_drop() || self.kind != Kind::Chat || text.trim().is_empty() {
            return false;
        }
        let native = native::native_text(text, true);
        if native.len() - 1 > self.remaining(0) {
            self.problem(TOO_LONG);
            return false;
        }
        let hwnd = self.hwnd.get();
        unsafe {
            let (_, caret) = self.selection();
            SendMessageW(hwnd, EM_SETSEL, caret as usize, caret as isize);
            SendMessageW(hwnd, EM_REPLACESEL, 1, native.as_ptr() as isize);
            SendMessageW(hwnd, EM_SCROLLCARET, 0, 0);
        }
        true
    }
}

fn transcript(paths: Vec<PathBuf>, remaining: usize) -> Result<String, &'static str> {
    let mut output = String::new();
    let mut units = 0usize;
    for path in paths {
        let Ok(file) = File::open(path) else {
            continue;
        };
        let Ok(metadata) = file.metadata() else {
            continue;
        };
        if !metadata.is_file() || metadata.len() > FILE_BYTES {
            continue;
        }
        let mut text = String::new();
        if file.take(FILE_BYTES + 1).read_to_string(&mut text).is_err()
            || text.len() as u64 > FILE_BYTES
            || text.contains('\0')
            || text.trim().is_empty()
        {
            continue;
        }
        if !output.is_empty() {
            output.push_str("\n\n");
            units += 2;
        }
        units += text.encode_utf16().count();
        if units > remaining {
            return Err(TOO_LONG);
        }
        output.push_str(&text);
    }
    if output.is_empty() {
        Err(EMPTY)
    } else {
        Ok(output)
    }
}

unsafe fn paths(hdrop: HDROP) -> Vec<PathBuf> {
    let mut paths = Vec::new();
    for index in 0..DragQueryFileW(hdrop, u32::MAX, null_mut(), 0) {
        let len = DragQueryFileW(hdrop, index, null_mut(), 0);
        if !(1..=32_767).contains(&len) {
            continue;
        }
        let mut buf = vec![0u16; len as usize + 1];
        if DragQueryFileW(hdrop, index, buf.as_mut_ptr(), len + 1) == len {
            paths.push(OsString::from_wide(&buf[..len as usize]).into());
        }
    }
    paths
}

struct Medium(STGMEDIUM);

impl Drop for Medium {
    fn drop(&mut self) {
        unsafe {
            ReleaseStgMedium(&mut self.0);
        }
    }
}

fn format_for(kind: Kind, source: &IDataObject) -> Option<FORMATETC> {
    for format in [CF_HDROP, CF_UNICODETEXT] {
        if format == CF_UNICODETEXT && kind != Kind::Chat {
            continue;
        }
        let descriptor = FORMATETC {
            cfFormat: format.0,
            dwAspect: DVASPECT_CONTENT.0,
            lindex: -1,
            tymed: TYMED_HGLOBAL.0 as u32,
            ..FORMATETC::default()
        };
        // The shell returns S_FALSE (also a successful HRESULT) for a
        // missing format. Only S_OK means the data is actually available.
        if unsafe { source.QueryGetData(&descriptor) } == S_OK {
            return Some(descriptor);
        }
    }
    None
}

fn transfer(field: &Field, source: &IDataObject) -> bool {
    let Some(format) = format_for(field.kind, source) else {
        return false;
    };
    let Ok(storage) = (unsafe { source.GetData(&format) }) else {
        return false;
    };
    let medium = Medium(storage);
    if medium.0.tymed != TYMED_HGLOBAL.0 as u32 {
        return false;
    }
    unsafe {
        let h = medium.0.u.hGlobal.0;
        if h.is_null() {
            return false;
        }
        if format.cfFormat == CF_HDROP.0 {
            return field.files(paths(h));
        }
        let units = GlobalSize(h) / 2;
        let ptr = GlobalLock(h) as *const u16;
        if ptr.is_null() {
            return false;
        }
        let buf = std::slice::from_raw_parts(ptr, units.min(field.remaining(0).saturating_add(1)));
        let count = buf.iter().position(|c| *c == 0).unwrap_or(buf.len());
        let text = String::from_utf16_lossy(&buf[..count]);
        GlobalUnlock(h);
        field.focus_drop();
        field.insert(&text)
    }
}

// Only the creator thread can resolve a target to its current Rust field.
// No references into the manager are passed through COM.
#[implement(IDropTarget)]
struct Target {
    hwnd: isize,
}

impl Target_Impl {
    fn effect(&self, effect: *mut DROPEFFECT, action: impl FnOnce(&Field) -> bool) {
        let Some(effect) = (unsafe { effect.as_mut() }) else {
            return;
        };
        let copy = effect.0 & DROPEFFECT_COPY.0 != 0;
        *effect = DROPEFFECT_NONE;
        if let Some(field) = lookup(self.hwnd as HWND) {
            if copy && field.accepts_drop() && action(&field) {
                *effect = DROPEFFECT_COPY;
            }
        }
    }
}

impl IDropTarget_Impl for Target_Impl {
    fn DragEnter(
        &self,
        data: Ref<IDataObject>,
        _: MODIFIERKEYS_FLAGS,
        _: &POINTL,
        effect: *mut DROPEFFECT,
    ) -> ComResult<()> {
        self.effect(effect, |field| {
            let accepted = data
                .as_ref()
                .and_then(|source| format_for(field.kind, source))
                .is_some();
            field.drops.accepted.set(accepted);
            accepted
        });
        Ok(())
    }

    fn DragOver(
        &self,
        _: MODIFIERKEYS_FLAGS,
        _: &POINTL,
        effect: *mut DROPEFFECT,
    ) -> ComResult<()> {
        self.effect(effect, |field| field.drops.accepted.get());
        Ok(())
    }

    fn DragLeave(&self) -> ComResult<()> {
        if let Some(field) = lookup(self.hwnd as HWND) {
            field.drops.accepted.set(false);
        }
        Ok(())
    }

    fn Drop(
        &self,
        data: Ref<IDataObject>,
        _: MODIFIERKEYS_FLAGS,
        _: &POINTL,
        effect: *mut DROPEFFECT,
    ) -> ComResult<()> {
        self.effect(effect, |field| {
            field.drops.accepted.set(false);
            let accepted = data.as_ref().is_some_and(|source| transfer(field, source));
            if accepted && !field.hwnd.get().is_null() {
                // A COM invocation can run inside GetMessage without returning
                // a queued message to the app. Wake its event drain.
                unsafe {
                    PostMessageW(field.hwnd.get(), WM_NULL, 0, 0);
                }
            }
            accepted
        });
        Ok(())
    }
}
