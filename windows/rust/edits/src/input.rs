//! Notifications are converted to owned events. No callback needs access
//! to the application, the scene, or a mutable reference to Edits.

use super::native::{native_text, units};
use super::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::UI::Input::Ime::{
    ImmGetContext, ImmNotifyIME, ImmReleaseContext, CPS_CANCEL, NI_COMPOSITIONSTR,
};

impl Field {
    pub(super) fn emit(&self, event: Event) {
        self.queue.events.borrow_mut().push_back(event);
    }

    pub(super) fn selection(&self) -> (u32, u32) {
        let (mut start, mut end) = (0u32, 0u32);
        unsafe {
            SendMessageW(
                self.hwnd.get(),
                EM_GETSEL,
                (&mut start as *mut u32) as usize,
                (&mut end as *mut u32) as isize,
            );
        }
        (start, end)
    }

    pub(super) fn remaining(&self, selected: u32) -> usize {
        let hwnd = self.hwnd.get();
        unsafe {
            let kept = (GetWindowTextLengthW(hwnd) as u32).saturating_sub(selected);
            (SendMessageW(hwnd, EM_GETLIMITTEXT, 0, 0) as usize).saturating_sub(kept as usize)
        }
    }

    fn same_text(&self, value: &str) -> bool {
        let previous = self.committed.borrow();
        let multi = self.kind.multiline();
        let special =
            |s: &str| s.contains('\r') || s.contains('\0') || (!multi && s.contains('\n'));
        *previous == value
            || ((special(&previous) || special(value))
                && units(&previous, multi).eq(units(value, multi)))
    }

    pub(super) fn set_text(&self, value: &str) -> Result<(), String> {
        if self.same_text(value) {
            return Ok(());
        }
        // A nested paint can arrive between EN_CHANGE and the owner's poll.
        // Such a frame still describes the previous committed document.
        if self
            .queue
            .events
            .borrow()
            .iter()
            .any(|e| matches!(e, Event::Changed(id, _) if *id == self.id))
        {
            return Ok(());
        }
        let hwnd = self.hwnd.get();
        let native = native_text(value, self.kind.multiline());
        self.drops.cancel_read();
        self.high_surrogate.set(None);
        self.setting.set(true);
        let ok = unsafe {
            if self.composing.replace(false) {
                let context = ImmGetContext(hwnd);
                if !context.is_null() {
                    ImmNotifyIME(context, NI_COMPOSITIONSTR, CPS_CANCEL, 0);
                    ImmReleaseContext(hwnd, context);
                }
            }
            let (start, end) = self.selection();
            let ok = SetWindowTextW(hwnd, native.as_ptr()) != 0;
            if ok {
                let adjust = |index: u32| {
                    let i = (index as usize).min(native.len() - 1);
                    if matches!(native[i], 0xdc00..=0xdfff | 10) {
                        i + 1
                    } else {
                        i
                    }
                };
                SendMessageW(hwnd, EM_SETSEL, adjust(start), adjust(end) as isize);
            }
            ok
        };
        self.setting.set(false);
        if !ok {
            return Err("无法更新输入框内容。".into());
        }
        self.reflow.set(true);
        let was_empty = self.committed.replace(value.to_owned()).is_empty();
        if was_empty != value.is_empty() {
            unsafe {
                InvalidateRect(hwnd, null(), 1);
            }
        }
        Ok(())
    }

    fn changed(&self) {
        if self.composing.get() || self.setting.get() || self.hwnd.get().is_null() {
            return;
        }
        let hwnd = self.hwnd.get();
        let text = unsafe {
            let count = GetWindowTextLengthW(hwnd);
            let mut buf = vec![0u16; count.saturating_add(1) as usize];
            let len = GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32);
            let value = String::from_utf16_lossy(&buf[..len as usize]);
            if value.contains('\r') {
                value.replace("\r\n", "\n")
            } else {
                value
            }
        };
        if !self.same_text(&text) {
            self.reflow.set(true);
            let was_empty = self.committed.replace(text.clone()).is_empty();
            if was_empty != text.is_empty() {
                unsafe {
                    InvalidateRect(hwnd, null(), 1);
                }
            }
            self.emit(Event::Changed(self.id, text));
        }
    }

    fn handles_wheel(&self, w: WPARAM) -> bool {
        let hwnd = self.hwnd.get();
        if !self.kind.multiline()
            || unsafe { GetFocus() } != hwnd
            || unsafe { GetWindowLongW(hwnd, GWL_STYLE) as u32 } & WS_VSCROLL == 0
        {
            return false;
        }
        let mut info = SCROLLINFO {
            cbSize: std::mem::size_of::<SCROLLINFO>() as u32,
            fMask: SIF_PAGE | SIF_RANGE | SIF_POS,
            ..SCROLLINFO::default()
        };
        if unsafe { GetScrollInfo(hwnd, SB_VERT, &mut info) } == 0 {
            return false;
        }
        let delta = (w >> 16) as i16;
        let last = info
            .nMax
            .saturating_sub(info.nPage.saturating_sub(1) as i32);
        (delta > 0 && info.nPos > info.nMin) || (delta < 0 && info.nPos < last)
    }

    fn erase_word(&self) {
        if !self.writable.get() {
            return;
        }
        let hwnd = self.hwnd.get();
        let (start, end) = self.selection();
        unsafe {
            if start == end {
                // Let the native Ctrl+Left implementation find the boundary
                // for the active language. A single WM_CLEAR stays undoable.
                SendMessageW(hwnd, WM_KEYDOWN, VK_LEFT as usize, 1);
                let (left, _) = self.selection();
                if left >= end {
                    return;
                }
                SendMessageW(hwnd, EM_SETSEL, left as usize, end as isize);
            }
            SendMessageW(hwnd, WM_CLEAR, 0, 0);
        }
    }

    fn handle_character(&self, ch: u16) -> bool {
        // Windows dispatches supplementary characters as two WM_CHARs.
        // Insert them atomically so neither a live search nor a length limit
        // can split an emoji or a supplementary ideograph.
        let high = self.high_surrogate.take();
        match ch {
            0xd800..=0xdbff => {
                if self.writable.get() {
                    self.high_surrogate.set(Some(ch));
                }
                true
            }
            0xdc00..=0xdfff => {
                if let Some(high) = high.filter(|_| self.writable.get()) {
                    let hwnd = self.hwnd.get();
                    let (start, end) = self.selection();
                    unsafe {
                        if self.remaining(end.abs_diff(start)) >= 2 {
                            let pair = [high, ch, 0];
                            SendMessageW(hwnd, EM_REPLACESEL, 1, pair.as_ptr() as isize);
                            SendMessageW(hwnd, EM_SCROLLCARET, 0, 0);
                        }
                    }
                }
                true
            }
            1 | 6 | 9 | 27 => true,
            8 | 127 if unsafe { GetKeyState(VK_CONTROL.into()) } < 0 => true,
            10 | 13 => {
                !self.kind.multiline()
                    || (self.kind == Kind::Chat && unsafe { GetKeyState(VK_SHIFT.into()) } >= 0)
            }
            _ => false,
        }
    }
}

pub(super) unsafe extern "system" fn parent_proc(
    hwnd: HWND,
    msg: u32,
    w: WPARAM,
    l: LPARAM,
    token: usize,
    _: usize,
) -> LRESULT {
    match msg {
        WM_NCDESTROY => {
            PARENTS.with(|set| set.borrow_mut().remove(&token));
            RemoveWindowSubclass(hwnd, Some(parent_proc), token);
        }
        WM_COMMAND | WM_CTLCOLOREDIT | WM_CTLCOLORSTATIC => {
            if let Some(field) = lookup(l as HWND) {
                if Rc::as_ptr(&field.queue) as usize == token {
                    if msg == WM_COMMAND {
                        if w >> 16 == EN_CHANGE as usize {
                            field.changed();
                        }
                        return 0;
                    }
                    let palette = field.palette.get();
                    SetTextColor(w as HDC, palette.color);
                    SetBkColor(w as HDC, palette.surface);
                    SetDCBrushColor(w as HDC, palette.surface);
                    return GetStockObject(DC_BRUSH) as isize;
                }
            }
        }
        _ => {}
    }
    DefSubclassProc(hwnd, msg, w, l)
}

pub(super) unsafe extern "system" fn edit_proc(
    hwnd: HWND,
    msg: u32,
    w: WPARAM,
    l: LPARAM,
    token: usize,
    _: usize,
) -> LRESULT {
    let Some(field) = lookup(hwnd) else {
        return DefSubclassProc(hwnd, msg, w, l);
    };
    match msg {
        WM_DESTROY => {
            field.unregister_drop();
            field.services.annotate(hwnd, "", "");
        }
        WM_DROPFILES => {
            field.shell_drop(w as HDROP);
            return 0;
        }
        // A multiline EDIT does not notify EN_CHANGE for WM_SETTEXT, which
        // accessibility clients can use to replace its value.
        WM_SETTEXT if field.kind.multiline() && !field.setting.get() => {
            let result = DefSubclassProc(hwnd, msg, w, l);
            if result != 0 {
                field.changed();
            }
            return result;
        }
        WM_NCDESTROY => {
            RemoveWindowSubclass(hwnd, Some(edit_proc), token);
            field.composing.set(false);
            field.hwnd.set(null_mut());
            FIELDS.with(|fields| fields.borrow_mut().remove(&hwnd));
        }
        WM_PAINT | WM_PRINTCLIENT => {
            let result = DefSubclassProc(hwnd, msg, w, l);
            field.draw_hint(w as HDC);
            return result;
        }
        WM_IME_STARTCOMPOSITION => {
            field.composing.set(true);
            field.high_surrogate.set(None);
            InvalidateRect(hwnd, null(), 1);
        }
        WM_IME_ENDCOMPOSITION | WM_KILLFOCUS => {
            let result = DefSubclassProc(hwnd, msg, w, l);
            if field.composing.replace(false) {
                field.changed();
                InvalidateRect(hwnd, null(), 1);
            }
            if msg == WM_KILLFOCUS {
                field.high_surrogate.set(None);
                field.emit(Event::Blur(field.id));
            }
            return result;
        }
        WM_SETFOCUS => {
            field.emit(Event::Focus(field.id));
        }
        WM_MOUSEWHEEL | WM_MOUSEHWHEEL => {
            if msg == WM_MOUSEHWHEEL || !field.handles_wheel(w) {
                PostMessageW(GetParent(hwnd), msg, w, l);
                return 0;
            }
        }
        WM_KEYDOWN if !field.composing.get() => {
            let shift = GetKeyState(VK_SHIFT.into()) < 0;
            let ctrl = GetKeyState(VK_CONTROL.into()) < 0 && GetKeyState(VK_MENU.into()) >= 0;
            match w as u16 {
                VK_ESCAPE => field.emit(Event::Escape(field.id)),
                VK_TAB => field.emit(Event::Tab(field.id, shift)),
                VK_RETURN if !field.kind.multiline() || field.kind == Kind::Chat && !shift => {
                    if l & (1 << 30) == 0 && (field.kind != Kind::Chat || field.writable.get()) {
                        field.emit(Event::Enter(field.id));
                    }
                }
                VK_A if ctrl => {
                    SendMessageW(hwnd, EM_SETSEL, 0, -1);
                }
                VK_BACK if ctrl => field.erase_word(),
                VK_F if ctrl => {
                    PostMessageW(GetParent(hwnd), WM_KEYDOWN, w, l);
                }
                _ => return DefSubclassProc(hwnd, msg, w, l),
            }
            return 0;
        }
        WM_CHAR if !field.composing.get() && field.handle_character(w as u16) => return 0,
        WM_COPY | WM_CUT if field.kind == Kind::Password => return 0,
        _ => {}
    }
    DefSubclassProc(hwnd, msg, w, l)
}
