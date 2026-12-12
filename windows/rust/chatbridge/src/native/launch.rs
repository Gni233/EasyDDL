//! Explicit chat-open command. Reuse a visible client, or inspect known Start
//! menu shortcuts. Never execute a shortcut, shortcut arguments or a shell.
use std::{
    ffi::OsString,
    fs,
    os::windows::{ffi::OsStringExt, fs::MetadataExt},
    path::{Component, Path, PathBuf, Prefix},
    process::{Command, Stdio},
    time::{Duration, Instant},
};
use windows::{
    core::{Interface, GUID, HSTRING, PCWSTR},
    Win32::{
        Storage::FileSystem::{
            GetDriveTypeW, GetFileVersionInfoSizeW, GetFileVersionInfoW, VerQueryValueW,
            FILE_ATTRIBUTE_REPARSE_POINT,
        },
        System::{
            Com::{CoCreateInstance, CoTaskMemFree, IPersistFile, CLSCTX_INPROC_SERVER, STGM_READ},
            Environment::ExpandEnvironmentStringsW,
            WindowsProgramming::{DRIVE_FIXED, DRIVE_RAMDISK, DRIVE_REMOVABLE},
        },
        UI::Shell::{
            FOLDERID_CommonPrograms, FOLDERID_Programs, IShellLinkW, SHGetKnownFolderPath,
            ShellLink, KF_FLAG_DEFAULT, SLGP_RAWPATH,
        },
    },
};

use super::desktop;
use crate::protocol::Client;

fn shortcut_label(client: Client, path: &Path) -> bool {
    if !path
        .extension()
        .is_some_and(|ext| ext.eq_ignore_ascii_case("lnk"))
    {
        return false;
    }
    let Some(label) = path.file_stem().and_then(|stem| stem.to_str()) else {
        return false;
    };
    let labels = match client {
        Client::Qq => ["QQ", "腾讯QQ", "腾讯 QQ"],
        Client::Wechat => ["微信", "Weixin", "WeChat"],
    };
    labels
        .into_iter()
        .any(|allowed| label.eq_ignore_ascii_case(allowed))
}

fn known_folder(id: &GUID) -> Option<PathBuf> {
    // SAFETY: The successful known-folder API returns a CoTaskMem-allocated,
    // null-terminated path. Copy it before freeing exactly once.
    unsafe {
        let raw = SHGetKnownFolderPath(id, KF_FLAG_DEFAULT, None).ok()?;
        let path = PathBuf::from(OsString::from_wide(raw.as_wide()));
        CoTaskMemFree(Some(raw.0.cast()));
        Some(path)
    }
}

fn shortcut_target(path: &Path) -> Option<PathBuf> {
    // SAFETY: Read the .lnk as data, without resolving a network target or
    // invoking any UI. No argument, verb, icon or working directory is used.
    unsafe {
        let link: IShellLinkW = CoCreateInstance(&ShellLink, None, CLSCTX_INPROC_SERVER).ok()?;
        let file: IPersistFile = link.cast().ok()?;
        file.Load(&HSTRING::from(path.as_os_str()), STGM_READ)
            .ok()?;
        let mut raw = vec![0u16; 32_768];
        link.GetPath(&mut raw, std::ptr::null_mut(), SLGP_RAWPATH.0 as u32)
            .ok()?;
        if raw[0] == 0 || !raw.contains(&0) {
            return None;
        }
        let mut expanded = vec![0u16; 32_768];
        let length = ExpandEnvironmentStringsW(PCWSTR(raw.as_ptr()), Some(&mut expanded)) as usize;
        if !(2..=expanded.len()).contains(&length) {
            return None;
        }
        Some(PathBuf::from(OsString::from_wide(&expanded[..length - 1])))
    }
}

fn target_drive(client: Client, path: &Path) -> Option<u8> {
    if !path.is_absolute() || !client.exe_matches(path.file_name()?.to_str()?) {
        return None;
    }
    let Component::Prefix(prefix) = path.components().next()? else {
        return None;
    };
    let Prefix::Disk(letter) = prefix.kind() else {
        return None;
    };
    if path
        .components()
        .any(|component| matches!(component, Component::ParentDir))
    {
        return None;
    }
    Some(letter)
}

fn company_matches(company: &str) -> bool {
    company.to_ascii_lowercase().contains("tencent") || company.contains("腾讯")
}

fn version_section<'a>(block: &'a [u32], field: &str, unit_size: usize) -> Option<&'a [u8]> {
    let mut pointer = std::ptr::null_mut();
    let mut units = 0;
    // SAFETY: Feed VerQueryValueW only the full aligned buffer from
    // GetFileVersionInfoW. Validate its result lies inside that allocation.
    unsafe {
        if !VerQueryValueW(
            block.as_ptr().cast(),
            &HSTRING::from(field),
            &mut pointer,
            &mut units,
        )
        .as_bool()
            || pointer.is_null()
            || units == 0
        {
            return None;
        }
        let length = (units as usize).checked_mul(unit_size)?;
        let start = (pointer as usize).checked_sub(block.as_ptr() as usize)?;
        if start.checked_add(length)? > std::mem::size_of_val(block) {
            return None;
        }
        Some(std::slice::from_raw_parts(pointer.cast::<u8>(), length))
    }
}

fn tencent_version(path: &Path) -> bool {
    let path = HSTRING::from(path.as_os_str());
    // SAFETY: Windows reports the byte size. Allocate the full amount with
    // DWORD alignment and reject unreasonable resources before allocating.
    let block = unsafe {
        let bytes = GetFileVersionInfoSizeW(&path, None);
        if bytes == 0 || bytes > 16 * 1024 * 1024 {
            return false;
        }
        let mut words = vec![0u32; (bytes as usize).div_ceil(4)];
        if GetFileVersionInfoW(&path, None, bytes, words.as_mut_ptr().cast()).is_err() {
            return false;
        }
        words
    };
    let translations = version_section(&block, r"\VarFileInfo\Translation", 1).unwrap_or_default();
    let mut pages = translations
        .as_chunks::<4>()
        .0
        .iter()
        .map(|entry| {
            (
                u16::from_le_bytes([entry[0], entry[1]]),
                u16::from_le_bytes([entry[2], entry[3]]),
            )
        })
        .chain([
            (0x0409, 0x04b0),
            (0x0409, 0x04e4),
            (0x0804, 0x04b0),
            (0x0804, 0x03a8),
        ]);
    pages.any(|(language, codepage)| {
        let field = format!(r"\StringFileInfo\{language:04x}{codepage:04x}\CompanyName");
        let Some(data) = version_section(&block, &field, 2) else {
            return false;
        };
        let text: Vec<_> = data
            .as_chunks::<2>()
            .0
            .iter()
            .copied()
            .map(u16::from_le_bytes)
            .take_while(|&ch| ch != 0)
            .collect();
        company_matches(&String::from_utf16_lossy(&text))
    })
}

fn validated(client: Client, path: &Path) -> bool {
    let Some(letter) = target_drive(client, path) else {
        return false;
    };
    let root = HSTRING::from(format!("{}:\\", letter as char));
    // SAFETY: The drive root is built from an absolute local drive prefix.
    if !matches!(
        unsafe { GetDriveTypeW(&root) },
        DRIVE_FIXED | DRIVE_REMOVABLE | DRIVE_RAMDISK
    ) {
        return false;
    }
    if !fs::symlink_metadata(path).is_ok_and(|meta| {
        meta.is_file() && meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT.0 == 0
    }) {
        return false;
    }
    tencent_version(path)
}

pub(super) fn open(client: Client) -> i32 {
    if let Some(window) = desktop::main_window(client) {
        if desktop::activate(window) {
            return 0;
        }
    }
    let started = Instant::now();
    for id in [FOLDERID_Programs, FOLDERID_CommonPrograms] {
        let Some(root) = known_folder(&id) else {
            continue;
        };
        let mut folders = vec![root];
        while let Some(folder) = folders.pop() {
            if started.elapsed() >= Duration::from_secs(7) {
                return 1;
            }
            let Ok(entries) = fs::read_dir(folder) else {
                continue;
            };
            for entry in entries.flatten() {
                let Ok(metadata) = entry.metadata() else {
                    continue;
                };
                if metadata.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT.0 != 0 {
                    continue;
                }
                let path = entry.path();
                if metadata.is_dir() {
                    folders.push(path);
                    continue;
                }
                if !metadata.is_file() || !shortcut_label(client, &path) {
                    continue;
                }
                let Some(target) = shortcut_target(&path) else {
                    continue;
                };
                if !validated(client, &target) {
                    continue;
                }
                let Some(parent) = target.parent() else {
                    continue;
                };
                let started = Command::new(&target)
                    .current_dir(parent)
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .spawn();
                return if started.is_ok() { 0 } else { 1 };
            }
        }
    }
    3
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_known_shortcut_and_executable_names_pass() {
        assert!(shortcut_label(
            Client::Qq,
            Path::new(r"C:\Synthetic\腾讯 QQ.LNK")
        ));
        assert!(shortcut_label(
            Client::Wechat,
            Path::new(r"C:\Synthetic\微信.lnk")
        ));
        assert!(!shortcut_label(Client::Wechat, Path::new("WeChat.lnk.exe")));
        assert!(!shortcut_label(Client::Qq, Path::new("QQ音乐.lnk")));
        assert_eq!(
            target_drive(Client::Wechat, Path::new(r"D:\Apps\Weixin.exe")),
            Some(b'D')
        );
        assert_eq!(
            target_drive(Client::Qq, Path::new(r"C:\Apps\qq.EXE")),
            Some(b'C')
        );
        for bad in [
            r"\\remote\folder\QQ.exe",
            r"\\?\C:\Apps\QQ.exe",
            r"C:QQ.exe",
            r"C:\Apps\..\QQ.exe",
            r"C:\Apps\QQ.exe.cmd",
            r"C:\Apps\WeChat.exe",
            r"\QQ.exe",
            "QQ.exe",
            "qq://launch",
        ] {
            assert_eq!(target_drive(Client::Qq, Path::new(bad)), None, "{bad}");
        }
        assert!(company_matches("Tencent Technology"));
        assert!(company_matches("深圳市腾讯计算机系统有限公司"));
        assert!(!company_matches("Unknown"));
    }
}
