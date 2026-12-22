use crate::{wide, Event, TrayRow};
use std::ptr::null;
use windows_sys::Win32::{
    Foundation::{HWND, POINT, RECT},
    Graphics::Gdi::{GetMonitorInfoW, MonitorFromPoint, MONITORINFO, MONITOR_DEFAULTTONEAREST},
    UI::WindowsAndMessaging::*,
};

const OPEN: u32 = 1;
const EXIT: u32 = 2;
const CARD_SETTINGS: u32 = 3;
const EMPTY: u32 = 4;
const ROW: u32 = 10;

struct Popup(HMENU);

impl Drop for Popup {
    fn drop(&mut self) {
        unsafe { DestroyMenu(self.0) };
    }
}

impl Popup {
    fn new(rows: &[TrayRow]) -> Option<Self> {
        let menu = unsafe { CreatePopupMenu() };
        if menu.is_null() {
            return None;
        }
        let popup = Self(menu);
        popup.entry(OPEN, "打开 EasyDDL")?;
        unsafe { SetMenuDefaultItem(menu, OPEN, 0) };
        popup.separator()?;
        if rows.is_empty() {
            popup.entry_with_flags(EMPTY, "暂无可显示的近期事项", MF_GRAYED)?;
        } else {
            for (index, row) in rows.iter().enumerate() {
                popup.entry(ROW + index as u32, &row.label)?;
            }
        }
        popup.separator()?;
        popup.entry(CARD_SETTINGS, "桌面卡片设置…")?;
        popup.separator()?;
        popup.entry(EXIT, "退出 EasyDDL（停止卡片和提醒）")?;
        Some(popup)
    }

    fn entry(&self, id: u32, text: &str) -> Option<()> {
        self.entry_with_flags(id, text, MF_ENABLED)
    }

    fn entry_with_flags(&self, id: u32, text: &str, flags: MENU_ITEM_FLAGS) -> Option<()> {
        // Titles can contain literal ampersands, which Win32 treats as hotkeys.
        let label = wide(text.replace('&', "&&"));
        (unsafe { AppendMenuW(self.0, MF_STRING | flags, id as usize, label.as_ptr()) } != 0)
            .then_some(())
    }

    fn separator(&self) -> Option<()> {
        (unsafe { AppendMenuW(self.0, MF_SEPARATOR, 0, null()) } != 0).then_some(())
    }
}

fn select(rows: &[TrayRow], command: u32) -> Option<Event> {
    match command {
        OPEN => Some(Event::Activate),
        CARD_SETTINGS => Some(Event::CardSettings),
        EXIT => Some(Event::Exit),
        id if id >= ROW => rows.get((id - ROW) as usize).map(|row| Event::Open {
            id: row.id,
            evidence_key: row.evidence_key.clone(),
        }),
        _ => None,
    }
}

fn anchor(point: Option<(i32, i32)>, icon: Option<RECT>) -> Option<POINT> {
    if let Some((x, y)) = point.filter(|p| *p != (0, 0) && *p != (-1, -1)) {
        return Some(POINT { x, y });
    }
    if let Some(rect) = icon {
        return Some(POINT {
            x: rect.left.midpoint(rect.right),
            y: rect.top.midpoint(rect.bottom),
        });
    }
    let mut cursor = POINT::default();
    (unsafe { GetCursorPos(&mut cursor) } != 0).then_some(cursor)
}

/// Keep the popup on the clicked monitor. Coordinates are already physical
/// pixels for a PerMonitorV2 process and may be negative on secondary screens.
pub(crate) fn show(
    hwnd: HWND,
    rows: &[TrayRow],
    point: Option<(i32, i32)>,
    icon: Option<RECT>,
) -> Option<Event> {
    let (Some(popup), Some(p)) = (Popup::new(rows), anchor(point, icon)) else {
        return Some(Event::Activate);
    };
    let mut monitor = MONITORINFO {
        cbSize: size_of::<MONITORINFO>() as u32,
        ..Default::default()
    };
    let screen = unsafe { MonitorFromPoint(p, MONITOR_DEFAULTTONEAREST) };
    let top = unsafe { GetMonitorInfoW(screen, &mut monitor) } != 0
        && p.y < monitor.rcWork.top.midpoint(monitor.rcWork.bottom);
    let flags = TPM_RETURNCMD
        | TPM_NONOTIFY
        | TPM_RIGHTBUTTON
        | TPM_CENTERALIGN
        | TPM_WORKAREA
        | if top { TPM_TOPALIGN } else { TPM_BOTTOMALIGN };
    let exclusion = icon.map(|rect| TPMPARAMS {
        cbSize: size_of::<TPMPARAMS>() as u32,
        rcExclude: rect,
    });
    let command = unsafe {
        SetForegroundWindow(hwnd);
        let command = TrackPopupMenuEx(
            popup.0,
            flags,
            p.x,
            p.y,
            hwnd,
            exclusion.as_ref().map_or(null(), std::ptr::from_ref),
        );
        // Required for a tray menu to dismiss on an outside click, even on
        // consecutive invocations while the main frame is hidden.
        PostMessageW(hwnd, WM_NULL, 0, 0);
        command as u32
    };
    select(rows, command)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::fixture::desktop;

    #[test]
    fn unicode_menu_labels_and_exact_row_references() {
        desktop(|| {
            let rows = [
                TrayRow {
                    id: 19,
                    evidence_key: "a".repeat(64),
                    label: "明天   物理 & 数学📚".into(),
                },
                TrayRow {
                    id: 41,
                    evidence_key: "b".repeat(64),
                    label: "后天   阅读报告".into(),
                },
            ];
            let popup = Popup::new(&rows).unwrap();
            let text = |popup: &Popup, id| {
                let mut buffer = [0u16; 150];
                let count = unsafe {
                    GetMenuStringW(
                        popup.0,
                        id,
                        buffer.as_mut_ptr(),
                        buffer.len() as i32,
                        MF_BYCOMMAND,
                    )
                };
                String::from_utf16(&buffer[..count as usize]).unwrap()
            };
            assert_eq!(unsafe { GetMenuItemCount(popup.0) }, 8);
            assert_eq!(text(&popup, OPEN), "打开 EasyDDL");
            assert_eq!(text(&popup, ROW), "明天   物理 && 数学📚");
            assert_eq!(text(&popup, ROW + 1), "后天   阅读报告");
            assert_eq!(text(&popup, CARD_SETTINGS), "桌面卡片设置…");
            assert_eq!(text(&popup, EXIT), "退出 EasyDDL（停止卡片和提醒）");
            assert_eq!(
                select(&rows, ROW + 1),
                Some(Event::Open {
                    id: 41,
                    evidence_key: "b".repeat(64)
                })
            );
            assert_eq!(select(&rows, ROW + 2), None);
            assert_eq!(select(&rows, 0), None);
            assert_eq!(select(&rows, OPEN), Some(Event::Activate));
            assert_eq!(select(&rows, EXIT), Some(Event::Exit));
            let empty = Popup::new(&[]).unwrap();
            assert_eq!(unsafe { GetMenuItemCount(empty.0) }, 7);
            assert_eq!(text(&empty, EMPTY), "暂无可显示的近期事项");
            assert_ne!(unsafe { GetMenuState(empty.0, EMPTY, MF_BYCOMMAND) } & MF_GRAYED, 0);
            assert_eq!(select(&[], EMPTY), None);
            assert_eq!(select(&[], CARD_SETTINGS), Some(Event::CardSettings));
        });
    }

    #[test]
    fn anchor_prefers_signed_click_then_keyboard_icon_position() {
        let rect = RECT {
            left: -1800,
            top: 30,
            right: -1760,
            bottom: 70,
        };
        let mouse = anchor(Some((-1782, 61)), Some(rect)).unwrap();
        assert_eq!((mouse.x, mouse.y), (-1782, 61));
        for fallback in [None, Some((-1, -1)), Some((0, 0))] {
            let point = anchor(fallback, Some(rect)).unwrap();
            assert_eq!((point.x, point.y), (-1780, 50));
        }
    }
}
