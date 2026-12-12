//! Synthetic test directories and a disposable, never switched-to desktop.

use crate::wide;
use std::{
    fs,
    path::PathBuf,
    ptr::{null, null_mut},
    sync::atomic::{AtomicU64, Ordering},
};
use windows_sys::Win32::System::{StationsAndDesktops::*, Threading::GetCurrentThreadId};

fn name() -> String {
    static NEXT: AtomicU64 = AtomicU64::new(0);
    format!(
        "EasyDDL-shell-test-{}-{}",
        std::process::id(),
        NEXT.fetch_add(1, Ordering::Relaxed)
    )
}

pub(crate) struct Temp(pub(crate) PathBuf);

impl Temp {
    pub(crate) fn new() -> Self {
        let path = std::env::temp_dir().join(format!("{} & 100% [测试 🧪]", name()));
        fs::create_dir(&path).unwrap();
        Self(path)
    }
}

impl Drop for Temp {
    fn drop(&mut self) {
        // Only files created directly in this fixture. Never recurse or
        // delete an existing directory inherited from the environment.
        if let Ok(entries) = fs::read_dir(&self.0) {
            for file in entries.flatten() {
                let _ = fs::remove_file(file.path());
            }
        }
        let _ = fs::remove_dir(&self.0);
    }
}

struct Desktop(HDESK, HDESK);

impl Drop for Desktop {
    fn drop(&mut self) {
        unsafe {
            SetThreadDesktop(self.0);
            CloseDesktop(self.1);
        }
    }
}

pub(crate) fn desktop(test: impl FnOnce() + Send + 'static) {
    std::thread::spawn(move || {
        let _desktop = unsafe {
            let original = GetThreadDesktop(GetCurrentThreadId());
            let access = DESKTOP_READOBJECTS
                | DESKTOP_WRITEOBJECTS
                | DESKTOP_CREATEMENU
                | DESKTOP_CREATEWINDOW
                | DESKTOP_ENUMERATE;
            let private =
                CreateDesktopW(wide(name()).as_ptr(), null(), null_mut(), 0, access, null());
            assert!(!private.is_null(), "{}", std::io::Error::last_os_error());
            let desktop = Desktop(original, private);
            assert_ne!(
                SetThreadDesktop(private),
                0,
                "{}",
                std::io::Error::last_os_error()
            );
            assert_eq!(GetThreadDesktop(GetCurrentThreadId()), private);
            desktop
        };
        test();
    })
    .join()
    .unwrap();
}

pub(crate) const TOKEN: &str = "0123456789abcdef0123456789abcdef";

pub(crate) fn marker() -> String {
    format!(
        "{TOKEN}\n2024-02-29\n-1250 80 1040 750 6\n2024-03-01\n7 {}\n1 1\n12 4\n-1 16\n4 12\n15 {}\n7 {}\n9 {}\n",
        "a".repeat(64), "b".repeat(64), "a".repeat(64), "c".repeat(64)
    )
}
