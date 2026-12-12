//! Automatic scans may only run while the desktop is idle. The observer
//! compares the input tag only. No keys, clicks, positions or text are kept,
//! and every event is passed through unchanged.
use std::{
    cell::OnceCell,
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc,
    },
    thread::{self, JoinHandle},
    time::Duration,
};

use windows::Win32::{
    Foundation::{HINSTANCE, LPARAM, LRESULT, WAIT_FAILED, WPARAM},
    System::{LibraryLoader::GetModuleHandleW, SystemInformation::GetTickCount},
    UI::{
        Input::KeyboardAndMouse::{GetLastInputInfo, LASTINPUTINFO},
        WindowsAndMessaging::{
            CallNextHookEx, MsgWaitForMultipleObjectsEx, PeekMessageW, SetWindowsHookExW,
            UnhookWindowsHookEx, HC_ACTION, HHOOK, KBDLLHOOKSTRUCT, MSG, MSLLHOOKSTRUCT,
            MWMO_INPUTAVAILABLE, PM_NOREMOVE, PM_REMOVE, QS_ALLINPUT, WH_KEYBOARD_LL, WH_MOUSE_LL,
            WM_QUIT,
        },
    },
};

use crate::protocol::{Scan, State};

pub(super) const AUTOMATION_TAG: usize = 0x4c75_6f48;

thread_local! {
    static USER_ACTIVE: OnceCell<Arc<AtomicBool>> = const { OnceCell::new() };
}

fn observe(extra: usize) {
    if extra != AUTOMATION_TAG {
        let _ = USER_ACTIVE.try_with(|slot| {
            if let Some(active) = slot.get() {
                active.store(true, Ordering::Release);
            }
        });
    }
}

unsafe extern "system" fn keyboard(code: i32, kind: WPARAM, data: LPARAM) -> LRESULT {
    // SAFETY: Only HC_ACTION provides a KBDLLHOOKSTRUCT for this callback.
    unsafe {
        if code == HC_ACTION as i32 && data.0 != 0 {
            observe((*(data.0 as *const KBDLLHOOKSTRUCT)).dwExtraInfo);
        }
        CallNextHookEx(None, code, kind, data)
    }
}

unsafe extern "system" fn mouse(code: i32, kind: WPARAM, data: LPARAM) -> LRESULT {
    // SAFETY: Only HC_ACTION provides an MSLLHOOKSTRUCT for this callback.
    unsafe {
        if code == HC_ACTION as i32 && data.0 != 0 {
            observe((*(data.0 as *const MSLLHOOKSTRUCT)).dwExtraInfo);
        }
        CallNextHookEx(None, code, kind, data)
    }
}

struct Hook(HHOOK);
impl Drop for Hook {
    fn drop(&mut self) {
        // SAFETY: Each successful hook installation has a single owner.
        unsafe {
            let _ = UnhookWindowsHookEx(self.0);
        }
    }
}

fn watch(
    ready: mpsc::Sender<()>,
    stop: Arc<AtomicBool>,
    active: Arc<AtomicBool>,
) -> windows::core::Result<()> {
    USER_ACTIVE.with(|slot| {
        let _ = slot.set(active);
    });
    // SAFETY: Hooks live on this dedicated message thread and are uninstalled
    // before it exits. Callbacks use only thread-local storage and the tag.
    unsafe {
        let mut message = MSG::default();
        let _ = PeekMessageW(&mut message, None, 0, 0, PM_NOREMOVE);
        let module = HINSTANCE(GetModuleHandleW(None)?.0);
        let _keys = Hook(SetWindowsHookExW(
            WH_KEYBOARD_LL,
            Some(keyboard),
            Some(module),
            0,
        )?);
        let _mouse = Hook(SetWindowsHookExW(
            WH_MOUSE_LL,
            Some(mouse),
            Some(module),
            0,
        )?);
        if ready.send(()).is_err() {
            return Ok(());
        }
        while !stop.load(Ordering::Acquire) {
            if MsgWaitForMultipleObjectsEx(None, 50, QS_ALLINPUT, MWMO_INPUTAVAILABLE)
                == WAIT_FAILED
            {
                break;
            }
            while PeekMessageW(&mut message, None, 0, 0, PM_REMOVE).as_bool() {
                if message.message == WM_QUIT {
                    return Ok(());
                }
            }
        }
    }
    Ok(())
}

fn last_input() -> Option<u32> {
    let mut info = LASTINPUTINFO {
        cbSize: size_of::<LASTINPUTINFO>() as u32,
        ..Default::default()
    };
    // SAFETY: The structure is initialized with the correct Win32 byte size.
    unsafe { GetLastInputInfo(&mut info).as_bool().then_some(info.dwTime) }
}

fn idle(now: u32, last: u32) -> bool {
    now.wrapping_sub(last) >= 60_000
}

pub(super) struct Activity {
    stop: Arc<AtomicBool>,
    active: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
}

impl Activity {
    pub fn start() -> Scan<Self> {
        let initial = last_input().ok_or(State::Busy)?;
        // SAFETY: Same wrapping tick source as LASTINPUTINFO::dwTime.
        if !idle(unsafe { GetTickCount() }, initial) {
            return Err(State::Busy);
        }
        let stop = Arc::new(AtomicBool::new(false));
        let active = Arc::new(AtomicBool::new(false));
        let (sender, receiver) = mpsc::channel();
        let worker = {
            let stop = stop.clone();
            let active = active.clone();
            thread::Builder::new()
                .name("EasyDDL idle guard".into())
                .spawn(move || {
                    let _ = watch(sender, stop, active.clone());
                    active.store(true, Ordering::Release);
                })
                .map_err(|_| State::Busy)?
        };
        let guard = Self {
            stop,
            active,
            worker: Some(worker),
        };
        if receiver.recv_timeout(Duration::from_secs(2)).is_err()
            || last_input() != Some(initial)
            || guard.user_active()
        {
            return Err(State::Busy);
        }
        Ok(guard)
    }

    pub fn user_active(&self) -> bool {
        self.active.load(Ordering::Acquire)
    }
}

impl Drop for Activity {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(thread) = self.worker.take() {
            let _ = thread.join();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn idle_guard_handles_timer_rollover_and_exact_threshold() {
        assert!(!idle(60_099, 100));
        assert!(idle(60_100, 100));
        assert!(!idle(123, u32::MAX - 100));
        assert!(idle(123, u32::MAX - 60_000));
    }

    #[test]
    fn only_our_own_tag_is_ignored() {
        std::thread::spawn(|| {
            let active = Arc::new(AtomicBool::new(false));
            USER_ACTIVE.with(|slot| {
                slot.set(active.clone()).unwrap();
            });
            observe(AUTOMATION_TAG);
            assert!(!active.load(Ordering::Acquire));
            observe(0);
            assert!(active.load(Ordering::Acquire));
        })
        .join()
        .unwrap();
    }
}
