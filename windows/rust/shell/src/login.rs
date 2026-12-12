//! Explicit per-user Windows login launch. Keep paths and registry values in
//! UTF-16 end to end. No command interpreter or registry subprocess is involved.

use crate::wide;
use std::{
    ffi::{OsStr, OsString},
    path::{Path, PathBuf},
    ptr::{null, null_mut},
};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::*, Storage::Packaging::Appx::GetCurrentPackageFullName, System::Registry::*,
    },
};

const RUN: *const u16 = w!("Software\\Microsoft\\Windows\\CurrentVersion\\Run");
const NAME: *const u16 = w!("EasyDDL");

pub struct LoginLaunch {
    executable: Option<PathBuf>,
    packaged: bool,
}

impl LoginLaunch {
    /// Inert until the user opens settings or explicitly changes the toggle.
    pub fn current() -> Self {
        let executable = std::env::current_exe().ok();
        let mut size = 0;
        let result = unsafe { GetCurrentPackageFullName(&mut size, null_mut()) };
        let packaged = result != APPMODEL_ERROR_NO_PACKAGE
            || executable.as_deref().is_some_and(in_windows_apps);
        Self {
            executable,
            packaged,
        }
    }

    pub fn available(&self) -> bool {
        !self.packaged
            && self.executable.as_deref().is_some_and(|path| {
                path.is_absolute()
                    && path
                        .file_name()
                        .is_some_and(|name| name.eq_ignore_ascii_case(OsStr::new("EasyDDL.exe")))
                    && path.is_file()
            })
    }

    pub fn unavailable_reason(&self) -> &'static str {
        if self.packaged {
            "当前 MSIX 安装暂不支持登录 Windows 后自动运行。"
        } else {
            "只有便携版 EasyDDL.exe 支持登录 Windows 后自动运行。"
        }
    }

    pub fn is_enabled(&self) -> Result<bool, String> {
        self.enabled_in(&WindowsRun)
    }

    pub fn set_enabled(&self, enabled: bool) -> Result<(), String> {
        self.change_in(&WindowsRun, enabled)
    }

    fn enabled_in(&self, run: &impl RunValue) -> Result<bool, String> {
        if !self.available() {
            return Ok(false);
        }
        run.matches(&self.command()?)
    }

    fn change_in(&self, run: &impl RunValue, enabled: bool) -> Result<(), String> {
        if !self.available() {
            return Err(self.unavailable_reason().into());
        }
        if enabled {
            run.write(Some(&self.command()?))
        } else {
            run.write(None)
        }
    }

    fn command(&self) -> Result<Vec<u16>, String> {
        let path = self.executable.as_ref().ok_or("无法定位 EasyDDL.exe。")?;
        let mut command = OsString::from("\"");
        command.push(path);
        command.push("\" --background");
        Ok(wide(command))
    }
}

fn in_windows_apps(path: &Path) -> bool {
    path.components().any(|part| {
        part.as_os_str()
            .eq_ignore_ascii_case(OsStr::new("WindowsApps"))
    })
}

trait RunValue {
    fn matches(&self, expected: &[u16]) -> Result<bool, String>;
    fn write(&self, command: Option<&[u16]>) -> Result<(), String>;
}

struct WindowsRun;

struct Key(HKEY);

impl Drop for Key {
    fn drop(&mut self) {
        unsafe { RegCloseKey(self.0) };
    }
}

fn update_error(code: u32) -> String {
    format!("无法更新 Windows 登录启动设置。错误代码 {code}。")
}

impl RunValue for WindowsRun {
    fn matches(&self, expected: &[u16]) -> Result<bool, String> {
        // Read only the EasyDDL REG_SZ. A longer value or another registry
        // type cannot match this exact quoted portable command.
        let mut value = vec![0u16; expected.len()];
        let mut bytes = size_of_val(expected) as u32;
        let result = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                RUN,
                NAME,
                RRF_RT_REG_SZ | RRF_NOEXPAND,
                null_mut(),
                value.as_mut_ptr().cast(),
                &mut bytes,
            )
        };
        match result {
            ERROR_SUCCESS => Ok(bytes as usize == size_of_val(expected) && value == expected),
            ERROR_FILE_NOT_FOUND
            | ERROR_PATH_NOT_FOUND
            | ERROR_MORE_DATA
            | ERROR_UNSUPPORTED_TYPE => Ok(false),
            code => Err(format!("无法读取 Windows 登录启动设置。错误代码 {code}。")),
        }
    }

    fn write(&self, command: Option<&[u16]>) -> Result<(), String> {
        let mut handle = null_mut();
        let opened = unsafe {
            if command.is_some() {
                RegCreateKeyExW(
                    HKEY_CURRENT_USER,
                    RUN,
                    0,
                    null(),
                    REG_OPTION_NON_VOLATILE,
                    KEY_SET_VALUE,
                    null(),
                    &mut handle,
                    null_mut(),
                )
            } else {
                RegOpenKeyExW(HKEY_CURRENT_USER, RUN, 0, KEY_SET_VALUE, &mut handle)
            }
        };
        match opened {
            ERROR_SUCCESS => {}
            ERROR_FILE_NOT_FOUND | ERROR_PATH_NOT_FOUND if command.is_none() => return Ok(()),
            code => return Err(update_error(code)),
        }
        let key = Key(handle);
        let result = unsafe {
            match command {
                Some(data) => RegSetValueExW(
                    key.0,
                    NAME,
                    0,
                    REG_SZ,
                    data.as_ptr().cast(),
                    size_of_val(data) as u32,
                ),
                None => RegDeleteValueW(key.0, NAME),
            }
        };
        match result {
            ERROR_SUCCESS => Ok(()),
            ERROR_FILE_NOT_FOUND if command.is_none() => Ok(()),
            code => Err(update_error(code)),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fixture::Temp;
    use std::cell::{Cell, RefCell};

    #[derive(Default)]
    struct MemoryRun {
        value: RefCell<Option<Vec<u16>>>,
        calls: Cell<u32>,
        denied: Cell<bool>,
    }

    impl MemoryRun {
        fn access(&self) -> Result<(), String> {
            self.calls.set(self.calls.get() + 1);
            if self.denied.get() {
                Err(update_error(ERROR_ACCESS_DENIED))
            } else {
                Ok(())
            }
        }
    }

    impl RunValue for MemoryRun {
        fn matches(&self, expected: &[u16]) -> Result<bool, String> {
            self.access()?;
            Ok(self.value.borrow().as_deref() == Some(expected))
        }

        fn write(&self, command: Option<&[u16]>) -> Result<(), String> {
            self.access()?;
            self.value.replace(command.map(<[u16]>::to_vec));
            Ok(())
        }
    }

    #[test]
    fn opt_in_uses_exact_unicode_command_and_surfaces_failures() {
        let dir = Temp::new();
        let path = dir.0.join("EasyDdl.exe");
        std::fs::write(&path, [0]).unwrap();
        let run = MemoryRun::default();
        let launch = LoginLaunch {
            executable: Some(path.clone()),
            packaged: false,
        };
        assert!(launch.available());
        assert_eq!(run.calls.get(), 0);
        assert!(!launch.enabled_in(&run).unwrap());
        launch.change_in(&run, true).unwrap();
        let expected = format!("\"{}\" --background\0", path.display());
        assert_eq!(
            String::from_utf16(run.value.borrow().as_ref().unwrap()).unwrap(),
            expected
        );
        assert!(launch.enabled_in(&run).unwrap());
        run.value
            .replace(Some(wide("\"C:\\Old\\EasyDDL.exe\" --background")));
        assert!(!launch.enabled_in(&run).unwrap());
        launch.change_in(&run, false).unwrap();
        launch.change_in(&run, false).unwrap();
        assert!(run.value.borrow().is_none());
        run.denied.set(true);
        assert!(launch.enabled_in(&run).is_err());
        assert!(launch.change_in(&run, true).is_err());
        assert!(launch.change_in(&run, false).is_err());
    }

    #[test]
    fn packaged_and_development_launchers_never_touch_registry() {
        let dir = Temp::new();
        let path = dir.0.join("EasyDDL.exe");
        let dev = dir.0.join("shell-tests.exe");
        std::fs::write(&path, [0]).unwrap();
        std::fs::write(&dev, [0]).unwrap();
        let run = MemoryRun::default();
        assert!(in_windows_apps(Path::new(
            r"C:\Program Files\WindowsApps\EasyDDL_1\EasyDDL.exe"
        )));
        assert!(!in_windows_apps(&path));
        for launch in [
            LoginLaunch {
                executable: Some(path),
                packaged: true,
            },
            LoginLaunch {
                executable: Some(dev),
                packaged: false,
            },
            LoginLaunch {
                executable: None,
                packaged: false,
            },
        ] {
            assert!(!launch.available());
            assert!(!launch.enabled_in(&run).unwrap());
            assert!(launch.change_in(&run, true).is_err());
            assert!(launch.change_in(&run, false).is_err());
        }
        assert_eq!(run.calls.get(), 0);
    }
}
