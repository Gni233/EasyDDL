//! Applications visible in the Start menu, using the shell's AppsFolder.
//! Return original strings so the intake layer owns filtering and matching.

use std::{
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};
use windows::{
    core::{Interface, PWSTR},
    Win32::{
        Storage::EnhancedStorage::PKEY_AppUserModel_ID,
        System::Com::CoTaskMemFree,
        UI::Shell::{
            BHID_EnumItems, FOLDERID_AppsFolder, IEnumShellItems, IShellItem, IShellItem2,
            SHGetKnownFolderItem, KF_FLAG_DEFAULT, SIGDN_NORMALDISPLAY,
            SIGDN_PARENTRELATIVEPARSING,
        },
    },
};

const FAILURE: &str = "无法读取开始菜单的应用。";
const TIMEOUT: Duration = Duration::from_secs(8);
const CATALOG_LIMIT: usize = 512 * 1024;

// Preserve the old compact JSON size budget without materializing a second
// copy of the catalog. Count escaped backslashes, quotes and control codes.
fn field_size(text: &str) -> usize {
    text.chars()
        .map(|ch| match ch {
            '\\' | '"' | '\x08' | '\x0c' | '\n' | '\r' | '\t' => 2,
            '\0'..='\x1f' | '\u{85}' | '\u{2028}' | '\u{2029}' => 6,
            _ => ch.len_utf8(),
        })
        .sum()
}

fn push_entry(
    apps: &mut Vec<(String, String)>,
    bytes: &mut usize,
    id: String,
    name: String,
) -> Result<(), String> {
    *bytes += field_size(&id)
        + field_size(&name)
        + r#"{"Name":"","AppID":""}"#.len()
        + usize::from(!apps.is_empty());
    if *bytes > CATALOG_LIMIT {
        return Err(FAILURE.into());
    }
    apps.push((id, name));
    Ok(())
}

fn shell_text(value: windows::core::Result<PWSTR>) -> Option<String> {
    let pointer = value.ok()?;
    if pointer.is_null() {
        return None;
    }
    // SAFETY: GetDisplayName and GetString transfer a task-allocated,
    // null-terminated string on success.
    let text = unsafe { pointer.to_string() };
    unsafe { CoTaskMemFree(Some(pointer.as_ptr().cast())) };
    text.ok().filter(|text| !text.is_empty())
}

fn entry(item: &IShellItem) -> Option<(String, String)> {
    let id = item
        .cast::<IShellItem2>()
        .ok()
        .and_then(|item| shell_text(unsafe { item.GetString(&PKEY_AppUserModel_ID) }))
        .or_else(|| shell_text(unsafe { item.GetDisplayName(SIGDN_PARENTRELATIVEPARSING) }))?;
    let name = shell_text(unsafe { item.GetDisplayName(SIGDN_NORMALDISPLAY) })?;
    Some((id, name))
}

fn catalog(start: Instant) -> Result<Vec<(String, String)>, String> {
    let _apartment = crate::Apartment::start().map_err(|_| FAILURE)?;
    let folder: IShellItem =
        unsafe { SHGetKnownFolderItem(&FOLDERID_AppsFolder, KF_FLAG_DEFAULT, None) }
            .map_err(|_| FAILURE)?;
    let enumerator: IEnumShellItems =
        unsafe { folder.BindToHandler(None, &BHID_EnumItems) }.map_err(|_| FAILURE)?;
    let mut apps = Vec::new();
    let mut bytes = 2;
    loop {
        if start.elapsed() >= TIMEOUT {
            return Err(FAILURE.into());
        }
        let mut next = [None];
        let mut count = 0;
        unsafe { enumerator.Next(&mut next, Some(&mut count)) }.map_err(|_| FAILURE)?;
        if count == 0 {
            return Ok(apps);
        }
        let [Some(item)] = next else {
            return Err(FAILURE.into());
        };
        if let Some((id, name)) = entry(&item) {
            push_entry(&mut apps, &mut bytes, id, name)?;
        }
    }
}

/// Return (AppID, display name) pairs. Use a separate STA so this works even
/// when a caller uses a multithreaded apartment. The caller waits up to 8 s.
pub fn installed_apps() -> Result<Vec<(String, String)>, String> {
    let (sender, receiver) = mpsc::sync_channel(1);
    let start = Instant::now();
    thread::Builder::new()
        .name("easyddl-app-catalog".into())
        .spawn(move || {
            let _ = sender.send(catalog(start));
        })
        .map_err(|_| FAILURE)?;
    receiver
        .recv_timeout(TIMEOUT.saturating_sub(start.elapsed()))
        .map_err(|_| FAILURE)?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn synthetic_catalog_keeps_shell_order_and_enforces_the_escaped_utf8_budget() {
        let mut apps = Vec::new();
        let mut bytes = 2;
        push_entry(&mut apps, &mut bytes, "Example.App".into(), "软件".into()).unwrap();
        push_entry(
            &mut apps,
            &mut bytes,
            r"Example\Two".into(),
            "\"A\"\tB".into(),
        )
        .unwrap();
        let expected =
            r#"[{"Name":"软件","AppID":"Example.App"},{"Name":"\"A\"\tB","AppID":"Example\\Two"}]"#;
        assert_eq!(bytes, expected.len());
        assert_eq!(apps[0].0, "Example.App");
        assert_eq!(apps[1].0, r"Example\Two");
        let size = CATALOG_LIMIT - bytes - r#",{"Name":"","AppID":"id"}"#.len();
        push_entry(&mut apps, &mut bytes, "id".into(), "a".repeat(size)).unwrap();
        assert_eq!(bytes, CATALOG_LIMIT);
        assert!(push_entry(&mut apps, &mut bytes, "next".into(), "N".into()).is_err());
        assert_eq!(apps.len(), 3);
    }
}
