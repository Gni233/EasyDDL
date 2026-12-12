//! Exercise real COM marshaling of HGLOBALs without using Explorer, the
//! system clipboard, mouse input, or a visible desktop.

use super::*;
use windows::Win32::{
    Foundation::HGLOBAL as Storage,
    System::{Com::STGMEDIUM_0, Ole::DROPEFFECT_MOVE},
};
use windows_core::Interface;
use windows_sys::Win32::System::{
    Memory::*, StationsAndDesktops::*, Threading::GetCurrentProcessId,
};

unsafe fn data(text: &str, files: bool) -> IDataObject {
    let mut data = null_mut();
    let iid = &IDataObject::IID as *const windows_core::GUID;
    let hr = SHCreateDataObject(null(), 0, null(), null_mut(), iid.cast(), &mut data);
    assert!(hr >= 0 && !data.is_null());
    let source = IDataObject::from_raw(data);
    let units: Vec<u16> = text.encode_utf16().chain([0, 0]).collect();
    let offset = if files {
        std::mem::size_of::<DROPFILES>()
    } else {
        0
    };
    let handle = GlobalAlloc(GMEM_MOVEABLE | GMEM_ZEROINIT, offset + units.len() * 2);
    assert!(!handle.is_null());
    let buf = GlobalLock(handle);
    assert!(!buf.is_null());
    if files {
        buf.cast::<DROPFILES>().write(DROPFILES {
            pFiles: offset as u32,
            fWide: 1,
            ..DROPFILES::default()
        });
    }
    std::ptr::copy_nonoverlapping(
        units.as_ptr(),
        buf.cast::<u8>().add(offset).cast(),
        units.len(),
    );
    GlobalUnlock(handle);
    let descriptor = FORMATETC {
        cfFormat: if files { CF_HDROP.0 } else { CF_UNICODETEXT.0 },
        dwAspect: DVASPECT_CONTENT.0,
        lindex: -1,
        tymed: TYMED_HGLOBAL.0 as u32,
        ..FORMATETC::default()
    };
    let storage = STGMEDIUM {
        tymed: TYMED_HGLOBAL.0 as u32,
        u: STGMEDIUM_0 {
            hGlobal: Storage(handle),
        },
        ..STGMEDIUM::default()
    };
    source.SetData(&descriptor, &storage, true).unwrap();
    source
}

#[test]
fn ole_drop_only_copies_supported_data() {
    unsafe {
        let name = native::native_text(&format!("EasyDDL-OLE-{}", GetCurrentProcessId()), false);
        let desktop = CreateDesktopW(name.as_ptr(), null(), null(), 0, GENERIC_ALL, null());
        assert!(!desktop.is_null());
        assert_ne!(SetThreadDesktop(desktop), 0);
        let hwnd = CreateWindowExW(
            0,
            w!("STATIC"),
            null(),
            WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN,
            0,
            0,
            600,
            400,
            null_mut(),
            null_mut(),
            null_mut(),
            null(),
        );
        assert!(!hwnd.is_null());
        let mut edits = Edits::new(hwnd as isize);
        let mut spec = [
            Edit {
                id: 1,
                kind: Kind::Chat,
                text: "甲乙".into(),
                rect: (0., 0., 320., 100.),
                clip: (0., 0., 500., 300.),
                ..Edit::default()
            },
            Edit {
                id: 2,
                kind: Kind::Answer,
                rect: (0., 120., 320., 100.),
                clip: (0., 0., 500., 300.),
                ..Edit::default()
            },
        ];
        edits.sync(1., &spec).unwrap();
        let chat: IDropTarget = Target {
            hwnd: edits.hwnd(1),
        }
        .into();
        let answer: IDropTarget = Target {
            hwnd: edits.hwnd(2),
        }
        .into();
        assert!(lookup(edits.hwnd(1) as HWND)
            .unwrap()
            .drops
            .registered
            .get());
        let text = data("一🌈\n二", false);
        let paths = data(r"C:\synthetic\测试.txt", true);
        let pt = POINTL::default();
        let keys = MODIFIERKEYS_FLAGS::default();
        let mut effect = DROPEFFECT_MOVE;
        chat.DragEnter(&text, keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_NONE);
        effect = DROPEFFECT_COPY;
        answer.DragEnter(&text, keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_NONE);
        effect = DROPEFFECT_COPY;
        answer.DragEnter(&paths, keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_COPY);
        answer.Drop(&paths, keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_COPY);
        assert!(
            edits.poll()
                == Some(Event::Drop(
                    2,
                    vec![PathBuf::from(r"C:\synthetic\测试.txt")]
                ))
        );
        assert!(edits.poll().is_none());
        SendMessageW(edits.hwnd(1) as HWND, EM_SETSEL, 1, 1);
        chat.DragEnter(&text, keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_COPY);
        chat.DragOver(keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_COPY);
        chat.Drop(&text, keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_COPY);
        spec[0].text = "甲一🌈\n二乙".into();
        let changed = match edits.poll() {
            Some(Event::Focus(1)) => edits.poll(),
            other => other,
        };
        assert!(changed == Some(Event::Changed(1, spec[0].text.clone())));
        assert!(edits.poll().is_none());
        spec[0].read_only = true;
        edits.sync(1., &spec).unwrap();
        chat.DragEnter(&text, keys, pt, &mut effect).unwrap();
        assert_eq!(effect, DROPEFFECT_NONE);
        drop((chat, answer, text, paths));
        drop(edits);
        DestroyWindow(hwnd);
    }
}
