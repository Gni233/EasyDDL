//! Optional support for the desktop's isolated-qa build only.
//!
//! The host must call Session::require before opening any store, refuse to run
//! on error and disable all external integrations in this build. The harness
//! supplies a fresh, offline test directory and a never-activated desktop.

use std::{
    cell::Cell,
    env, fs,
    io::Read,
    marker::PhantomData,
    os::windows::fs::{MetadataExt, OpenOptionsExt},
    path::{Component, Path, PathBuf, Prefix},
    ptr::null_mut,
    rc::Rc,
};
use windows_sys::{
    core::{w, PCWSTR},
    Win32::{
        Foundation::{HANDLE, HWND},
        Storage::FileSystem::{FILE_ATTRIBUTE_REPARSE_POINT, FILE_FLAG_OPEN_REPARSE_POINT},
        System::{StationsAndDesktops::*, Threading::*},
        UI::WindowsAndMessaging::*,
    },
};

const ITEMS: PCWSTR = w!("EasyDDL.QA.Items");
const PRESENT: PCWSTR = w!("EasyDDL.QA.Present");
const RAISE: PCWSTR = w!("EasyDDL.QA.Raise");
const BLUR: PCWSTR = w!("EasyDDL.QA.Blur");
const EXIT: PCWSTR = w!("EasyDDL.QA.Exit");
const MARKER: &str = ".easyddl-qa-v1";

fn valid_nonce(nonce: &str) -> bool {
    nonce.len() == 32
        && nonce
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

fn name(object: HANDLE) -> Option<String> {
    let mut text = [0u16; 128];
    let mut bytes = 0;
    if object.is_null()
        || unsafe {
            GetUserObjectInformationW(
                object,
                UOI_NAME,
                text.as_mut_ptr().cast(),
                size_of_val(&text) as u32,
                &mut bytes,
            )
        } == 0
    {
        return None;
    }
    let len = text.iter().position(|u| *u == 0)?;
    String::from_utf16(&text[..len]).ok()
}

fn isolated(nonce: &str) -> bool {
    let station = unsafe { GetProcessWindowStation() };
    let desktop = unsafe { GetThreadDesktop(GetCurrentThreadId()) };
    if !name(station).is_some_and(|s| s.eq_ignore_ascii_case("WinSta0"))
        || name(desktop) != Some(format!("EasyDDLQA{nonce}"))
    {
        return false;
    }
    let mut input: i32 = 1;
    unsafe {
        GetUserObjectInformationW(
            desktop,
            UOI_IO,
            (&mut input as *mut i32).cast(),
            size_of_val(&input) as u32,
            null_mut(),
        ) != 0
            && input == 0
    }
}

fn fixture_path(path: &Path) -> bool {
    // The runner lives under the local QA scratch directory. Reject paths to
    // shared volumes, alternate streams, parent escapes or the scratch root.
    path.is_absolute()
        && matches!(path.components().next(), Some(Component::Prefix(p)) if matches!(p.kind(), Prefix::Disk(_)))
        && path
            .parent()
            .is_some_and(|p| p.ancestors().any(|a| a.ends_with("tmp/easyddl-rust-060")))
        && path.components().all(|c| match c {
            Component::Normal(part) => part
                .to_str()
                .is_some_and(|s| !s.contains(':') && !s.ends_with([' ', '.'])),
            Component::ParentDir => false,
            _ => true,
        })
}

fn marker_matches(path: &Path, nonce: &str) -> bool {
    // Also used as the independent QA runner's pre-launch binary signature.
    let signature = std::hint::black_box("EASYDDL_ISOLATED_QA_V1");
    let expected = format!("{signature}\n{nonce}\n");
    let Ok(file) = fs::OpenOptions::new()
        .read(true)
        .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT)
        .open(path.join(MARKER))
    else {
        return false;
    };
    if !file
        .metadata()
        .is_ok_and(|m| m.is_file() && m.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT == 0)
    {
        return false;
    }
    let mut bytes = Vec::new();
    file.take(expected.len() as u64 + 1)
        .read_to_end(&mut bytes)
        .is_ok()
        && bytes == expected.as_bytes()
}

fn own_window(hwnd: HWND) -> bool {
    let mut pid = 0;
    let mut class = [0u16; 64];
    unsafe {
        if hwnd.is_null()
            || GetWindowThreadProcessId(hwnd, &mut pid) != GetCurrentThreadId()
            || pid != GetCurrentProcessId()
        {
            return false;
        }
        let len = GetClassNameW(hwnd, class.as_mut_ptr(), class.len() as i32);
        len > 0
            && class[..len as usize]
                .iter()
                .copied()
                .eq("EasyDDL.Window".encode_utf16())
    }
}

/// Thread-bound test session. This crate neither creates a window nor reads
/// inbox contents. Its small integer properties belong to the test frame.
pub struct Session {
    path: PathBuf,
    nonce: String,
    frame: Cell<HWND>,
    _ui: PhantomData<Rc<()>>,
}

impl Session {
    /// Validate the harness before the program attempts any fallback data path.
    pub fn require() -> Result<Self, String> {
        let nonce = env::var("EASYDDL_QA_NONCE").map_err(|_| "缺少隔离测试标识。")?;
        if !valid_nonce(&nonce) || !isolated(&nonce) {
            return Err("此测试版只能在指定的非交互桌面运行。".into());
        }
        let path = PathBuf::from(env::var_os("EASYDDL_QA_PROFILE").ok_or("缺少隔离测试目录。")?);
        if env::var_os("EASYDDL_DATA").as_deref() != Some(path.as_os_str())
            || !fixture_path(&path)
            || !path.ancestors().all(|p| {
                fs::symlink_metadata(p).is_ok_and(|m| {
                    m.is_dir() && m.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT == 0
                })
            })
            || !marker_matches(&path, &nonce)
        {
            return Err("隔离测试目录验证失败。".into());
        }
        Ok(Self {
            path,
            nonce,
            frame: Cell::new(null_mut()),
            _ui: PhantomData,
        })
    }

    pub fn profile(&self) -> &Path {
        &self.path
    }

    /// Attach once, before painting the first visible frame.
    pub fn attach(&self, hwnd: isize, items: usize) -> Result<(), String> {
        let hwnd = hwnd as HWND;
        if !self.frame.get().is_null()
            || !isolated(&self.nonce)
            || !own_window(hwnd)
            || unsafe { SetPropW(hwnd, ITEMS, items.saturating_add(1) as HANDLE) } == 0
        {
            return Err("无法在隔离桌面确认主窗口。".into());
        }
        self.frame.set(hwnd);
        Ok(())
    }

    fn increment(&self, property: PCWSTR) {
        let hwnd = self.frame.get();
        if !hwnd.is_null() {
            unsafe {
                let n = GetPropW(hwnd, property) as usize;
                SetPropW(hwnd, property, n.saturating_add(1) as HANDLE);
            }
        }
    }

    /// Call after successful drawing. Hidden or minimized renders never count.
    pub fn presented(&self) {
        let hwnd = self.frame.get();
        if !hwnd.is_null() && unsafe { IsWindowVisible(hwnd) != 0 && IsIconic(hwnd) == 0 } {
            self.increment(PRESENT);
        }
    }

    /// Call after handling a request to raise the existing window.
    pub fn raised(&self) {
        self.increment(RAISE);
    }

    /// Call on a focus-loss event, including one sent to the isolated frame.
    pub fn blurred(&self) {
        self.increment(BLUR);
    }

    pub fn items(&self, count: usize) {
        let hwnd = self.frame.get();
        if !hwnd.is_null() {
            unsafe { SetPropW(hwnd, ITEMS, count.saturating_add(1) as HANDLE) };
        }
    }

    /// On the normal close event, a harness request means clean exit.
    pub fn exit_requested(&self) -> bool {
        let hwnd = self.frame.get();
        own_window(hwnd) && unsafe { GetPropW(hwnd, EXIT) as usize == 1 }
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        let hwnd = self.frame.get();
        if own_window(hwnd) {
            for key in [PRESENT, RAISE, BLUR, ITEMS, EXIT] {
                unsafe { RemovePropW(hwnd, key) };
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_local_scratch_profiles() {
        assert!(fixture_path(Path::new(
            r"D:\tmp\easyddl-rust-060\team\residency\run\data"
        )));
        for invalid in [
            r"tmp\easyddl-rust-060\data",
            r"\\server\tmp\easyddl-rust-060\data",
            r"D:\tmp\easyddl-rust-060",
            r"D:\tmp\easyddl-rust-060\..\data",
            r"D:\tmp\easyddl-rust-060\data:other",
            r"D:\tmp\easyddl-rust-060\data.",
            r"D:\tmp\easyddl-rust-060x\data",
        ] {
            assert!(!fixture_path(Path::new(invalid)));
        }
    }

    #[test]
    fn marker_nonce_is_exact_and_bounded() {
        let nonce = "a123456789abcdef0123456789abcdef";
        assert!(valid_nonce(nonce));
        assert!(!valid_nonce(&nonce.to_uppercase()));
        assert!(!valid_nonce(&nonce[1..]));
        let folder = env::temp_dir().join(format!("easyddl-qa-guard-{}", std::process::id()));
        fs::create_dir(&folder).unwrap();
        let path = folder.join(MARKER);
        fs::write(&path, format!("EASYDDL_ISOLATED_QA_V1\n{nonce}\n")).unwrap();
        assert!(marker_matches(&folder, nonce));
        assert!(!marker_matches(&folder, &"f".repeat(32)));
        fs::write(&path, format!("EASYDDL_ISOLATED_QA_V1\n{nonce}\nextra")).unwrap();
        assert!(!marker_matches(&folder, nonce));
        fs::remove_file(path).unwrap();
        fs::remove_dir(folder).unwrap();
    }
}
