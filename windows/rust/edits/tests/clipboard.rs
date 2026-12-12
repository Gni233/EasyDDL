//! A window station owns a clipboard. Never read from or write to the login
//! session's clipboard, even if the host cannot allocate a separate station.

use easyddl_edits::{Edit, Edits, Event, Kind};
use std::ptr::{null, null_mut};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::{GENERIC_ALL, HWND},
        System::{StationsAndDesktops::*, Threading::*},
        UI::{Controls::EM_SETSEL, WindowsAndMessaging::*},
    },
};

#[test]
fn private_copy_password_and_paste() {
    unsafe {
        let name: Vec<u16> = format!("EasyDDL-Clipboard-{}\0", GetCurrentProcessId())
            .encode_utf16()
            .collect();
        let original = GetProcessWindowStation();
        let rights = WINSTA_ACCESSCLIPBOARD
            | WINSTA_ACCESSGLOBALATOMS
            | WINSTA_CREATEDESKTOP
            | WINSTA_ENUMDESKTOPS
            | WINSTA_READATTRIBUTES
            | WINSTA_WRITEATTRIBUTES;
        let station = CreateWindowStationW(name.as_ptr(), 0, rights as u32, null());
        if original.is_null()
            || station.is_null()
            || station == original
            || SetProcessWindowStation(station) == 0
        {
            eprintln!("A private window station was unavailable; no clipboard accessed");
            return;
        }
        assert_eq!(GetProcessWindowStation(), station);
        let desktop = CreateDesktopW(name.as_ptr(), null(), null(), 0, GENERIC_ALL, null());
        assert!(!desktop.is_null());
        assert_ne!(SetThreadDesktop(desktop), 0);
        assert_eq!(GetThreadDesktop(GetCurrentThreadId()), desktop);
        // This window can remain hidden. WM_COPY and WM_PASTE act on the
        // explicit selection, independent of keyboard focus.
        let parent = CreateWindowExW(
            0,
            w!("STATIC"),
            null(),
            WS_POPUP,
            0,
            0,
            640,
            480,
            null_mut(),
            null_mut(),
            null_mut(),
            null(),
        );
        assert!(!parent.is_null());
        let mut edits = Edits::new(parent as isize);
        let field = |id, kind, text: &str| Edit {
            id,
            kind,
            text: text.into(),
            rect: (10., 60. * id as f32, 240., 48.),
            clip: (0., 0., 640., 480.),
            size: 15.,
            weight: 500,
            ..Edit::default()
        };
        let text = "中文🌊";
        let fields = [
            field(1, Kind::Line, text),
            field(2, Kind::Password, "fake"),
            field(3, Kind::Chat, ""),
        ];
        edits.sync(1., &fields).unwrap();
        assert_eq!(GetProcessWindowStation(), station);
        for id in [1, 2] {
            let handle = edits.hwnd(id) as HWND;
            assert!(!handle.is_null());
            SendMessageW(handle, EM_SETSEL, 0, -1);
            SendMessageW(handle, WM_COPY, 0, 0);
        }
        let chat = edits.hwnd(3) as HWND;
        SendMessageW(chat, WM_PASTE, 0, 0);
        assert!(edits.poll() == Some(Event::Changed(3, text.into())));
        SendMessageW(chat, WM_UNDO, 0, 0);
        assert_eq!(GetWindowTextLengthW(chat), 0);
        assert!(edits.poll() == Some(Event::Changed(3, String::new())));
        drop(edits);
        assert_ne!(DestroyWindow(parent), 0);
    }
}
