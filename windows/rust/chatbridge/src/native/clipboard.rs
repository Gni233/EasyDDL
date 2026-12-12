//! Temporary ownership of all supported clipboard formats. Only changes made
//! by the expected WeChat process following a verified Copy click are ours.
//! Never clear a clipboard whose sequence changed independently.
use std::{thread, time::Duration};

use windows::{
    core::w,
    Win32::{
        Foundation::{
            GetLastError, GlobalFree, SetLastError, ERROR_SUCCESS, HANDLE, HGLOBAL, HWND,
        },
        Graphics::Gdi::{DeleteObject, HGDIOBJ},
        System::{
            DataExchange::{
                CloseClipboard, EmptyClipboard, EnumClipboardFormats, GetClipboardData,
                GetClipboardOwner, GetClipboardSequenceNumber, OpenClipboard, SetClipboardData,
            },
            Memory::{GlobalLock, GlobalSize, GlobalUnlock, GLOBAL_ALLOC_FLAGS},
            Ole::{
                OleDuplicateData, CF_BITMAP, CF_ENHMETAFILE, CF_METAFILEPICT, CF_PALETTE,
                CF_UNICODETEXT, CLIPBOARD_FORMAT,
            },
        },
        UI::WindowsAndMessaging::{
            CreateWindowExW, DestroyWindow, GetWindowThreadProcessId, HWND_MESSAGE,
            WINDOW_EX_STYLE, WINDOW_STYLE,
        },
    },
};

use crate::protocol::{Scan, State};

struct Open;
impl Open {
    fn acquire(owner: Option<HWND>) -> Option<Self> {
        // SAFETY: An optional owner is our live message-only window.
        unsafe { OpenClipboard(owner).ok().map(|_| Self) }
    }
}

impl Drop for Open {
    fn drop(&mut self) {
        // SAFETY: A successful OpenClipboard is paired with exactly one close.
        unsafe {
            let _ = CloseClipboard();
        }
    }
}

struct Owner(HWND);
impl Owner {
    fn create() -> Option<Self> {
        // SAFETY: A message-only, never-displayed owner is needed because
        // EmptyClipboard opened with a null owner cannot receive SetClipboardData.
        unsafe {
            CreateWindowExW(
                WINDOW_EX_STYLE::default(),
                w!("STATIC"),
                w!(""),
                WINDOW_STYLE::default(),
                0,
                0,
                0,
                0,
                Some(HWND_MESSAGE),
                None,
                None,
                None,
            )
            .ok()
            .map(Self)
        }
    }
}

impl Drop for Owner {
    fn drop(&mut self) {
        // SAFETY: Owned on, and destroyed by, the bridge's calling thread.
        unsafe {
            let _ = DestroyWindow(self.0);
        }
    }
}

struct Format {
    kind: CLIPBOARD_FORMAT,
    handle: HANDLE,
}

fn gdi_format(kind: CLIPBOARD_FORMAT) -> bool {
    matches!(kind, CF_BITMAP | CF_PALETTE)
}

fn supported(kind: CLIPBOARD_FORMAT) -> bool {
    !matches!(kind, CF_METAFILEPICT | CF_ENHMETAFILE) && !(0x80..0xc000).contains(&kind.0)
}

impl Drop for Format {
    fn drop(&mut self) {
        if self.handle.is_invalid() {
            return;
        }
        // SAFETY: Only duplicate handles not transferred to SetClipboardData
        // remain here. Bitmap and palette use GDI ownership, the rest HGLOBAL.
        unsafe {
            if gdi_format(self.kind) {
                let _ = DeleteObject(HGDIOBJ(self.handle.0));
            } else {
                let _ = GlobalFree(Some(HGLOBAL(self.handle.0)));
            }
        }
    }
}

fn sequence() -> u32 {
    // SAFETY: Reads only the window station's clipboard sequence counter.
    unsafe { GetClipboardSequenceNumber() }
}

fn current_owner(_opened: &Open) -> Option<u32> {
    // SAFETY: The clipboard is held until both owner and PID have been checked.
    unsafe {
        let owner = GetClipboardOwner().ok()?;
        let mut pid = 0;
        GetWindowThreadProcessId(owner, Some(&mut pid));
        (pid != 0).then_some(pid)
    }
}

fn text_from_utf16(units: &[u16]) -> String {
    let end = units.iter().position(|&ch| ch == 0).unwrap_or(units.len());
    if end > 12_000 {
        return String::new();
    }
    String::from_utf16_lossy(&units[..end]).trim().to_owned()
}

fn read_unicode(_opened: &Open) -> String {
    // SAFETY: CF_UNICODETEXT is an HGLOBAL. Limit the slice by its byte size
    // and the wire limit, hold the lock until the text is owned.
    unsafe {
        let Ok(data) = GetClipboardData(CF_UNICODETEXT.0.into()) else {
            return String::new();
        };
        let memory = HGLOBAL(data.0);
        let len = (GlobalSize(memory) / 2).min(12_001);
        if len == 0 {
            return String::new();
        }
        let pointer = GlobalLock(memory).cast::<u16>();
        if pointer.is_null() {
            return String::new();
        }
        let text = text_from_utf16(std::slice::from_raw_parts(pointer, len));
        let _ = GlobalUnlock(memory);
        text
    }
}

#[derive(Debug)]
struct Sequence {
    expected: u32,
    pending_owner: Option<u32>,
    copied: bool,
}

impl Sequence {
    fn matches(&self, now: u32) -> bool {
        self.expected == now
    }
    fn arm(&mut self, now: u32, pid: u32) -> Scan {
        if !self.matches(now) || pid == 0 {
            return Err(State::Interrupted);
        }
        self.pending_owner = Some(pid);
        Ok(())
    }
    fn ours(&self, now: u32, owner: Option<u32>) -> bool {
        !self.matches(now) && self.pending_owner.is_some() && self.pending_owner == owner
    }
    fn accepted(&mut self, now: u32) {
        self.expected = now;
        self.pending_owner = None;
        self.copied = true;
    }
}

pub(super) struct Clipboard {
    owner: Owner,
    saved: Vec<Format>,
    state: Sequence,
    finished: bool,
}

impl Clipboard {
    pub fn capture() -> Option<Self> {
        let owner = Owner::create()?;
        let _open = Open::acquire(None)?;
        let mut saved = Vec::new();
        let mut previous = 0;
        let mut bytes: usize = 0;
        // SAFETY: Enumeration and duplication occur while the clipboard is
        // open. On any unsupported format or error, RAII releases the entire
        // partial snapshot before any interaction with the client.
        unsafe {
            loop {
                SetLastError(ERROR_SUCCESS);
                let next = EnumClipboardFormats(previous);
                if next == 0 {
                    if GetLastError() != ERROR_SUCCESS {
                        return None;
                    }
                    break;
                }
                previous = next;
                let kind = CLIPBOARD_FORMAT(u16::try_from(next).ok()?);
                if saved.len() >= 64 || !supported(kind) {
                    return None;
                }
                let data = GetClipboardData(next).ok()?;
                if !gdi_format(kind) {
                    let size = GlobalSize(HGLOBAL(data.0));
                    bytes = bytes.checked_add(size)?;
                    if size == 0 || bytes > 40_000_000 {
                        return None;
                    }
                }
                let handle = OleDuplicateData(data, kind, GLOBAL_ALLOC_FLAGS::default());
                if handle.is_invalid() {
                    return None;
                }
                saved.push(Format { kind, handle });
            }
        }
        let state = Sequence {
            expected: sequence(),
            pending_owner: None,
            copied: false,
        };
        Some(Self {
            owner,
            saved,
            state,
            finished: false,
        })
    }

    pub fn available(&self) -> bool {
        self.state.matches(sequence())
    }
    pub fn arm(&mut self, pid: u32) -> Scan {
        self.state.arm(sequence(), pid)
    }
    pub fn disarm(&mut self) {
        self.state.pending_owner = None;
    }

    pub fn read(&mut self) -> Scan<Option<String>> {
        if self.available() {
            return Ok(None);
        }
        let Some(opened) = Open::acquire(None) else {
            return Ok(None);
        };
        if !self.state.ours(sequence(), current_owner(&opened)) {
            self.state.pending_owner = None;
            return Err(State::Interrupted);
        }
        let body = read_unicode(&opened);
        // Delayed rendering can advance the sequence during GetClipboardData.
        self.state.accepted(sequence());
        Ok(Some(body))
    }

    fn finish_pending(&mut self) {
        if self.state.pending_owner.is_none() {
            return;
        }
        // A cancellation immediately following a click must still account for
        // a delayed copy. Do not read its contents while unwinding.
        for _ in 0..10 {
            if !self.available() {
                if let Some(opened) = Open::acquire(None) {
                    if self.state.ours(sequence(), current_owner(&opened)) {
                        self.state.accepted(sequence());
                    }
                    return;
                }
            }
            thread::sleep(Duration::from_millis(45));
        }
    }

    pub fn restore(&mut self, allow_pending: bool) -> Scan {
        if self.finished {
            return Ok(());
        }
        self.finished = true;
        if allow_pending {
            self.finish_pending();
        }
        if !self.state.copied {
            return Ok(());
        }
        for _ in 0..5 {
            if !self.available() {
                return Err(State::Interrupted);
            }
            if let Some(_opened) = Open::acquire(Some(self.owner.0)) {
                if !self.available() {
                    return Err(State::Interrupted);
                }
                // SAFETY: Recheck the sequence with exclusive access. After a
                // successful SetClipboardData Windows owns the corresponding
                // duplicate and it must never be freed by this process.
                unsafe {
                    EmptyClipboard().map_err(|_| State::ClipboardUnavailable)?;
                    let mut result = Ok(());
                    for format in &mut self.saved {
                        if SetClipboardData(format.kind.0.into(), Some(format.handle)).is_ok() {
                            format.handle = HANDLE::default();
                        } else {
                            result = Err(State::ClipboardUnavailable);
                        }
                    }
                    return result;
                }
            }
            thread::sleep(Duration::from_millis(25));
        }
        Err(State::ClipboardUnavailable)
    }
}

impl Drop for Clipboard {
    fn drop(&mut self) {
        let _ = self.restore(false);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn never_adopts_an_unarmed_foreign_or_unrelated_write() {
        let mut state = Sequence {
            expected: 100,
            copied: false,
            pending_owner: None,
        };
        assert!(!state.ours(101, Some(43)));
        assert_eq!(state.arm(101, 43), Err(State::Interrupted));
        state.arm(100, 43).unwrap();
        assert!(!state.ours(100, Some(43)));
        assert!(!state.ours(101, Some(99)));
        assert!(!state.ours(101, None));
        assert!(state.ours(101, Some(43)));
        state.accepted(102);
        assert!(state.matches(102));
        assert!(!state.ours(103, Some(43)));
        assert!(!state.matches(103));
        assert_eq!(state.arm(103, 43), Err(State::Interrupted));
    }

    #[test]
    fn bounded_unicode_and_nonduplicable_formats() {
        assert_eq!(
            text_from_utf16(&" 实验 \0垃圾".encode_utf16().collect::<Vec<_>>()),
            "实验"
        );
        assert!(text_from_utf16(&[65; 12_001]).is_empty());
        assert_eq!(text_from_utf16(&[65; 12_000]).len(), 12_000);
        for kind in [3, 14, 0x80, 0x200, 0xbfff] {
            assert!(!supported(CLIPBOARD_FORMAT(kind)));
        }
        for kind in [1, 2, 9, 13, 0xc000, 0xffff] {
            assert!(supported(CLIPBOARD_FORMAT(kind)));
        }
    }
}
