use super::*;
use std::{ffi::OsString, os::windows::ffi::OsStringExt, path::PathBuf};
use windows_sys::Win32::{
    System::{DataExchange::*, Memory::*},
    UI::{Controls::Dialogs::*, Shell::ShellExecuteW},
};

pub fn show_error(owner: isize, message: &str) {
    let message = wide(message.replace('\0', " "));
    unsafe {
        MessageBoxW(
            owner as HWND,
            message.as_ptr(),
            windows_sys::w!("EasyDDL"),
            MB_OK | MB_ICONERROR,
        );
    }
}

/// Only ordinary HTTPS links are ever opened outside EasyDDL. Work, media
/// and login requests have their own authenticated, allowlisted hosts.
pub fn open_https(owner: isize, address: &str) -> Result<(), String> {
    let url = url::Url::parse(address).map_err(|_| "链接无效。")?;
    if url.scheme() != "https"
        || url.host_str().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || address
            .chars()
            .any(|c| c.is_control() || matches!(c, '"' | '\\'))
    {
        return Err("仅支持打开有效的 HTTPS 链接。".into());
    }
    run(owner, url.as_str())
}
pub fn notification_settings(owner: isize) -> Result<(), String> {
    run(owner, "ms-settings:notifications")
}
fn run(owner: isize, address: &str) -> Result<(), String> {
    let target = wide(address);
    let result = unsafe {
        ShellExecuteW(
            owner as HWND,
            windows_sys::w!("open"),
            target.as_ptr(),
            null(),
            null(),
            SW_SHOWNORMAL,
        )
    };
    if result as usize > 32 {
        Ok(())
    } else {
        Err("Windows 未能打开链接。".into())
    }
}

/// Copy only after the user selects the copy action (never copy a sync key
/// because a screen opened or an internal operation completed).
pub fn copy(owner: isize, text: &str) -> Result<(), String> {
    if text.contains('\0') || text.is_empty() {
        return Err("没有可复制的内容。".into());
    }
    let input = wide(text);
    unsafe {
        let handle = GlobalAlloc(GMEM_MOVEABLE, input.len() * 2);
        if handle.is_null() {
            return Err("没有足够的内存复制内容。".into());
        }
        let dst = GlobalLock(handle);
        if dst.is_null() {
            GlobalFree(handle);
            return Err("暂时无法复制，请重试。".into());
        }
        std::ptr::copy_nonoverlapping(input.as_ptr(), dst as *mut u16, input.len());
        GlobalUnlock(handle);
        if OpenClipboard(owner as HWND) == 0 {
            GlobalFree(handle);
            return Err("剪贴板正被占用，请稍后重试。".into());
        }
        let ok = EmptyClipboard() != 0 && !SetClipboardData(13, handle).is_null();
        CloseClipboard();
        if !ok {
            GlobalFree(handle);
            return Err("无法写入剪贴板。".into());
        }
    }
    Ok(())
}

pub fn ask_files(owner: isize, images: bool) -> Result<Vec<PathBuf>, String> {
    let title = wide(if images {
        "添加反馈图片"
    } else {
        "添加作业附件"
    });
    let filter = wide(if images {
        "图片\0*.png;*.jpg;*.jpeg;*.webp;*.gif\0"
    } else {
        "所有文件\0*.*\0"
    });
    let mut names = vec![0u16; 64 * 1024];
    let mut dlg = OPENFILENAMEW {
        lStructSize: size_of::<OPENFILENAMEW>() as _,
        hwndOwner: owner as HWND,
        lpstrFile: names.as_mut_ptr(),
        nMaxFile: names.len() as u32,
        lpstrFilter: filter.as_ptr(),
        lpstrTitle: title.as_ptr(),
        Flags: OFN_EXPLORER
            | OFN_NOCHANGEDIR
            | OFN_ALLOWMULTISELECT
            | OFN_PATHMUSTEXIST
            | OFN_FILEMUSTEXIST
            | OFN_HIDEREADONLY
            | OFN_DONTADDTORECENT,
        ..Default::default()
    };
    if unsafe { GetOpenFileNameW(&mut dlg) } == 0 {
        return if unsafe { CommDlgExtendedError() } == 0 {
            Ok(vec![])
        } else {
            Err("无法读取所选文件，请减少文件数量再试。".into())
        };
    }
    Ok(paths(&names))
}
fn paths(selection: &[u16]) -> Vec<PathBuf> {
    let mut parts = selection
        .split(|ch| *ch == 0)
        .take_while(|s| !s.is_empty())
        .map(OsString::from_wide);
    let Some(first) = parts.next().map(PathBuf::from) else {
        return vec![];
    };
    let files: Vec<_> = parts.map(|p| first.join(p)).collect();
    if files.is_empty() {
        vec![first]
    } else {
        files
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn reads_single_and_multiple_paths_with_unicode() {
        assert_eq!(
            paths(&wide("D:\\课件\\第 1 章.pdf\0")),
            vec![PathBuf::from("D:\\课件\\第 1 章.pdf")]
        );
        assert_eq!(
            paths(&wide("D:\\课件\0甲.zip\0乙.pdf\0")),
            vec![
                PathBuf::from("D:\\课件\\甲.zip"),
                PathBuf::from("D:\\课件\\乙.pdf")
            ]
        );
        assert!(paths(&[]).is_empty());
    }
    #[test]
    fn rejects_dangerous_or_untrusted_user_links() {
        for invalid in [
            "",
            "file:///D:/files",
            "javascript:alert(0)",
            "https://t@host/",
            "https://example.org/a\u{0}b",
            "shell:AppsFolder",
            "http://host",
            "https://test/\"",
        ]
        .iter()
        {
            assert!(open_https(0, invalid).is_err());
        }
    }
}
