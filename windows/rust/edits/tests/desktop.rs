//! Synthetic messages on a private, noninteractive desktop. Clipboard testing
//! is only possible with a separate window station, unavailable on some hosts.

use easyddl_edits::{Edit, Edits, Event, Kind};
use std::os::windows::ffi::OsStrExt;
use std::path::PathBuf;
use std::ptr::{null, null_mut};
use std::time::{Duration, Instant};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::*,
        Graphics::Gdi::*,
        System::{
            LibraryLoader::GetModuleHandleW, Memory::*, StationsAndDesktops::*, Threading::*,
        },
        UI::{
            Controls::*, HiDpi::*, Input::KeyboardAndMouse::*, Shell::DROPFILES,
            WindowsAndMessaging::*,
        },
    },
};

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain([0]).collect()
}

unsafe fn create_private_parent() -> (HWND, bool) {
    let name = wide(&format!(
        "EasyDDL-Edit-{}-{}",
        GetCurrentProcessId(),
        GetCurrentThreadId()
    ));
    let original = GetProcessWindowStation();
    let rights = WINSTA_ACCESSCLIPBOARD
        | WINSTA_ACCESSGLOBALATOMS
        | WINSTA_CREATEDESKTOP
        | WINSTA_ENUMDESKTOPS
        | WINSTA_READATTRIBUTES
        | WINSTA_WRITEATTRIBUTES;
    let station = CreateWindowStationW(name.as_ptr(), 0, rights as u32, null());
    let isolated_clipboard = !station.is_null()
        && station != original
        && SetProcessWindowStation(station) != 0
        && GetProcessWindowStation() == station;
    let desktop = CreateDesktopW(name.as_ptr(), null(), null(), 0, GENERIC_ALL, null());
    assert!(!desktop.is_null());
    assert_ne!(SetThreadDesktop(desktop), 0);
    assert_eq!(GetThreadDesktop(GetCurrentThreadId()), desktop);
    SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    let instance = GetModuleHandleW(null());
    let class = WNDCLASSW {
        lpfnWndProc: Some(DefWindowProcW),
        hInstance: instance,
        lpszClassName: w!("EasyDDL_Edit_Parent"),
        ..WNDCLASSW::default()
    };
    assert_ne!(RegisterClassW(&class), 0);
    let parent = CreateWindowExW(
        0,
        class.lpszClassName,
        null(),
        WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN,
        0,
        0,
        900,
        700,
        null_mut(),
        null_mut(),
        instance,
        null(),
    );
    assert!(!parent.is_null());
    // CI may supply STARTF_USESHOWWINDOW with SW_HIDE for the process's first show.
    ShowWindow(parent, SW_SHOW);
    if IsWindowVisible(parent) == 0 {
        ShowWindow(parent, SW_SHOW);
    }
    assert_ne!(IsWindowVisible(parent), 0);
    SetActiveWindow(parent);
    assert_eq!(GetActiveWindow(), parent);
    (parent, isolated_clipboard)
}

fn field(id: u32, kind: Kind) -> Edit {
    Edit {
        id,
        kind,
        rect: (10., 10. + 70. * id as f32, 220., 54.),
        clip: (0., 0., 800., 600.),
        size: 15.,
        weight: 600,
        color: 0xf7f8f9,
        surface: 0x202329,
        muted: 0x99bbaa,
        label: "合成输入标签".into(),
        hint: "中文提示 ☀".into(),
        ..Edit::default()
    }
}

unsafe fn content(hwnd: HWND) -> String {
    let mut buf = vec![0u16; GetWindowTextLengthW(hwnd) as usize + 1];
    let len = GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32) as usize;
    String::from_utf16_lossy(&buf[..len])
}

unsafe fn selection(hwnd: HWND) -> (u32, u32) {
    let (mut start, mut end) = (0u32, 0u32);
    SendMessageW(
        hwnd,
        EM_GETSEL,
        (&mut start as *mut u32) as usize,
        (&mut end as *mut u32) as isize,
    );
    (start, end)
}

unsafe fn insert(hwnd: HWND, value: &str) {
    SendMessageW(hwnd, EM_REPLACESEL, 1, wide(value).as_ptr() as isize);
}

unsafe fn key(hwnd: HWND, vk: u16, shift: bool, ctrl: bool, ch: usize) {
    let mut state = [0u8; 256];
    state[VK_SHIFT as usize] = if shift { 0x80 } else { 0 };
    state[VK_CONTROL as usize] = if ctrl { 0x80 } else { 0 };
    assert_ne!(SetKeyboardState(state.as_ptr()), 0);
    SendMessageW(hwnd, WM_KEYDOWN, vk as usize, 1);
    if ch != 0 {
        SendMessageW(hwnd, WM_CHAR, ch, 1);
    }
    SendMessageW(hwnd, WM_KEYUP, vk as usize, 0xc000_0001);
    assert_ne!(SetKeyboardState([0u8; 256].as_ptr()), 0);
}

unsafe fn printed_colors(hwnd: HWND) -> Vec<u32> {
    let mut r = RECT::default();
    assert_ne!(GetClientRect(hwnd, &mut r), 0);
    let dc = CreateCompatibleDC(null_mut());
    let bmp = CreateBitmap(r.right, r.bottom, 1, 32, null());
    assert!(!dc.is_null() && !bmp.is_null());
    let old = SelectObject(dc, bmp);
    SendMessageW(
        hwnd,
        WM_PRINTCLIENT,
        dc as usize,
        (PRF_CLIENT | PRF_ERASEBKGND) as isize,
    );
    let mut pixels = Vec::new();
    for y in 0..r.bottom {
        for x in 0..r.right {
            pixels.push(GetPixel(dc, x, y));
        }
    }
    SelectObject(dc, old);
    DeleteObject(bmp);
    DeleteDC(dc);
    pixels
}

unsafe fn initial_layout(parent: HWND, edits: &mut Edits, spec: &mut [Edit]) {
    edits.sync(1., spec).unwrap();
    assert!(edits.poll().is_none());
    let hwnd = edits.hwnd(1) as HWND;
    assert_eq!(GetParent(hwnd), parent);
    assert_ne!(IsWindowUnicode(hwnd), 0);
    assert_eq!(GetWindowLongW(hwnd, GWL_STYLE) as u32 & WS_BORDER, 0);
    assert_eq!(
        GetWindowLongW(hwnd, GWL_EXSTYLE) as u32 & WS_EX_CLIENTEDGE,
        0
    );
    assert_eq!(SendMessageW(hwnd, EM_GETMARGINS, 0, 0), 0);
    let font = SendMessageW(hwnd, WM_GETFONT, 0, 0) as HFONT;
    let mut logfont = LOGFONTW::default();
    assert_ne!(
        GetObjectW(
            font,
            std::mem::size_of::<LOGFONTW>() as i32,
            (&mut logfont as *mut LOGFONTW).cast()
        ),
        0
    );
    assert_eq!((logfont.lfHeight, logfont.lfWeight), (-15, 600));
    let mut rect = RECT::default();
    GetWindowRect(hwnd, &mut rect);
    let mut origin = POINT::default();
    ClientToScreen(parent, &mut origin);
    assert_eq!(rect.left - origin.x, 10);
    assert_eq!(rect.right - rect.left, 220);
    assert!((rect.top + rect.bottom - 2 * origin.y - 214).abs() <= 1);
    let colors = printed_colors(hwnd);
    assert!(colors.iter().filter(|v| **v == 0x292320).count() > colors.len() / 2);
    assert!(colors.iter().any(|v| *v != 0x292320));
    assert_eq!(content(hwnd), "");
    spec[0].clip = (30., 0., 115., 600.);
    edits.sync(1.5, spec).unwrap();
    assert_eq!(edits.hwnd(1) as HWND, hwnd);
    assert_ne!(GetWindowRgnBox(hwnd, &mut rect), ERROR);
    assert_eq!((rect.left, rect.right), (30, 203));
    spec[0].clip = (0., 0., 800., 600.);
    edits.sync(1., spec).unwrap();
    assert_ne!(GetWindowRgnBox(hwnd, &mut rect), ERROR);
    assert_eq!((rect.left, rect.right), (0, 220));
    assert!(edits.focus(1, false));
    assert_eq!(edits.focused(), Some(1));
    assert!(edits.poll() == Some(Event::Focus(1)));
    assert!(edits.poll().is_none());
}

unsafe fn composing_and_editing(edits: &mut Edits, spec: &mut [Edit]) {
    let hwnd = edits.hwnd(1) as HWND;
    SendMessageW(hwnd, WM_IME_STARTCOMPOSITION, 0, 0);
    insert(hwnd, "pin");
    assert!(edits.composing());
    assert!(!edits.select_prefix(1, "pin"));
    assert!(edits.poll().is_none());
    edits.sync(1., spec).unwrap();
    assert_eq!(content(hwnd), "pin");
    SendMessageW(hwnd, EM_SETSEL, 0, -1);
    insert(hwnd, "拼音🌊");
    SendMessageW(hwnd, WM_IME_ENDCOMPOSITION, 0, 0);
    assert!(!edits.composing());
    spec[0].text = "拼音🌊".into();
    assert!(edits.poll() == Some(Event::Changed(1, spec[0].text.clone())));
    assert!(edits.poll().is_none());
    SendMessageW(hwnd, EM_SETSEL, 1, 2);
    edits.sync(1.25, spec).unwrap();
    assert_eq!(selection(hwnd), (1, 2));
    spec[0].text = "中文🌊".into();
    edits.sync(1., spec).unwrap();
    assert_eq!(selection(hwnd), (1, 2));
    assert!(edits.poll().is_none());
    key(hwnd, VK_A, false, true, 1);
    assert_eq!(selection(hwnd), (0, 4));
    for (vk, shift, ch, event) in [
        (VK_RETURN, false, 13, Event::Enter(1)),
        (VK_TAB, true, 9, Event::Tab(1, true)),
        (VK_TAB, false, 9, Event::Tab(1, false)),
        (VK_ESCAPE, false, 27, Event::Escape(1)),
    ] {
        key(hwnd, vk, shift, false, ch);
        assert!(edits.poll() == Some(event));
        assert!(edits.poll().is_none());
        assert_eq!(content(hwnd), spec[0].text);
    }
}

unsafe fn clipboard_and_chat(edits: &mut Edits, spec: &mut [Edit], isolated_clipboard: bool) {
    let source = edits.hwnd(1) as HWND;
    let secret = edits.hwnd(2) as HWND;
    let chat = edits.hwnd(3) as HWND;
    assert_eq!(SendMessageW(secret, EM_GETPASSWORDCHAR, 0, 0), '●' as isize);
    if isolated_clipboard {
        SendMessageW(source, WM_COPY, 0, 0);
        SendMessageW(secret, EM_SETSEL, 0, -1);
        SendMessageW(secret, WM_COPY, 0, 0);
    }
    assert!(edits.focus(3, false));
    assert!(edits.poll() == Some(Event::Blur(1)));
    assert!(edits.poll() == Some(Event::Focus(3)));
    if isolated_clipboard {
        SendMessageW(chat, WM_PASTE, 0, 0);
    } else {
        eprintln!("No private clipboard, exercising native insertion and undo only");
        insert(chat, &spec[0].text);
    }
    assert_eq!(content(chat), spec[0].text);
    assert!(edits.poll() == Some(Event::Changed(3, spec[0].text.clone())));
    SendMessageW(chat, WM_UNDO, 0, 0);
    assert_eq!(content(chat), "");
    assert!(edits.poll() == Some(Event::Changed(3, String::new())));
    key(chat, VK_RETURN, false, false, 13);
    key(chat, VK_RETURN, false, true, 10);
    assert!(edits.poll() == Some(Event::Enter(3)));
    assert!(edits.poll() == Some(Event::Enter(3)));
    assert!(edits.poll().is_none());
    assert_eq!(content(chat), "");
    key(chat, VK_RETURN, true, false, 13);
    assert_eq!(content(chat), "\r\n");
    assert!(edits.poll() == Some(Event::Changed(3, "\n".into())));
}

unsafe fn submit_drop(hwnd: HWND, files: &[PathBuf]) {
    let mut paths = Vec::new();
    for path in files {
        paths.extend(path.as_os_str().encode_wide());
        paths.push(0);
    }
    paths.push(0);
    let header = std::mem::size_of::<DROPFILES>();
    let handle = GlobalAlloc(GMEM_MOVEABLE | GMEM_ZEROINIT, header + paths.len() * 2);
    assert!(!handle.is_null());
    let data = GlobalLock(handle);
    assert!(!data.is_null());
    data.cast::<DROPFILES>().write(DROPFILES {
        pFiles: header as u32,
        fWide: 1,
        ..DROPFILES::default()
    });
    std::ptr::copy_nonoverlapping(
        paths.as_ptr(),
        data.cast::<u8>().add(header).cast::<u16>(),
        paths.len(),
    );
    GlobalUnlock(handle);
    SendMessageW(hwnd, WM_DROPFILES, handle as usize, 0);
}

unsafe fn drops(edits: &mut Edits, spec: &mut [Edit]) {
    let chat = edits.hwnd(3) as HWND;
    let answer = edits.hwnd(4) as HWND;
    spec[2].text = "上文下文".into();
    edits.sync(1., spec).unwrap();
    assert!(edits.select_prefix(3, "上文"));
    assert!(!edits.select_prefix(3, "其他"));
    assert_eq!(selection(chat), (0, 2));
    let root = std::env::temp_dir().join(format!("EasyDDL-Edits-{}", GetCurrentProcessId()));
    std::fs::create_dir(&root).unwrap();
    let files = [
        root.join("课表🥕.txt"),
        root.join("无效.txt"),
        root.join("过大.txt"),
        root.join("第二周.txt"),
    ];
    std::fs::write(&files[0], "周一\n日程").unwrap();
    std::fs::write(&files[1], [0xff, 0xfe, 0x10]).unwrap();
    std::fs::File::create(&files[2])
        .unwrap()
        .set_len(2_000_001)
        .unwrap();
    std::fs::write(&files[3], "周二").unwrap();
    submit_drop(answer, &files);
    assert!(edits.poll() == Some(Event::Drop(4, files.to_vec())));
    assert!(edits.poll().is_none());
    assert_eq!(content(answer), "");
    spec[3].read_only = true;
    edits.sync(1., spec).unwrap();
    submit_drop(answer, &files);
    assert!(edits.poll().is_none());
    spec[3].read_only = false;
    submit_drop(chat, &files);
    let started = Instant::now();
    loop {
        if let Some(event) = edits.poll() {
            assert!(event == Event::Changed(3, "上文周一\n日程\n\n周二下文".into()));
            break;
        }
        assert!(started.elapsed() < Duration::from_secs(3));
        MsgWaitForMultipleObjectsEx(0, null(), 30, QS_POSTMESSAGE, 0);
    }
    assert_eq!(content(chat), "上文周一\r\n日程\r\n\r\n周二下文");
    assert!(edits.poll().is_none());
    SendMessageW(chat, WM_UNDO, 0, 0);
    assert_eq!(content(chat), "上文下文");
    assert!(edits.poll() == Some(Event::Changed(3, "上文下文".into())));
    submit_drop(chat, &files[1..3]);
    let started = Instant::now();
    loop {
        assert!(edits.poll().is_none());
        if let Err(problem) = edits.sync(1., spec) {
            assert!(problem.contains("没有可读取的文本"));
            break;
        }
        assert!(started.elapsed() < Duration::from_secs(3));
        MsgWaitForMultipleObjectsEx(0, null(), 30, QS_POSTMESSAGE, 0);
    }
    assert_eq!(content(chat), spec[2].text);
    SendMessageW(chat, EM_SETSEL, 0, 0);
    submit_drop(chat, &files[..1]);
    assert!(edits.focus(4, false));
    let started = Instant::now();
    loop {
        if let Some(Event::Changed(3, value)) = edits.poll() {
            assert_eq!(value, "周一\n日程上文下文");
            spec[2].text = value;
            break;
        }
        assert!(started.elapsed() < Duration::from_secs(3));
        MsgWaitForMultipleObjectsEx(0, null(), 30, QS_POSTMESSAGE, 0);
    }
    assert_eq!(edits.focused(), Some(4));
    assert!(edits.focus(3, false));
    while edits.poll().is_some() {}
    for path in files {
        std::fs::remove_file(path).unwrap();
    }
    std::fs::remove_dir(root).unwrap();
}

unsafe fn scrolling(parent: HWND, edits: &mut Edits, spec: &mut [Edit]) {
    let multi = edits.hwnd(5) as HWND;
    spec[4].text = "第一行\n第二行\n第三行\n".repeat(100);
    edits.sync(1., spec).unwrap();
    let down = (-120i16 as u16 as usize) << 16;
    let up = 120usize << 16;
    let mut message = MSG::default();
    let forwarded = |message: &mut MSG| {
        PeekMessageW(message, parent, WM_MOUSEWHEEL, WM_MOUSEWHEEL, PM_REMOVE) != 0
    };
    SendMessageW(multi, WM_MOUSEWHEEL, down, 0);
    assert!(forwarded(&mut message));
    assert_eq!(message.hwnd, parent);
    assert_eq!(message.wParam, down);
    assert!(edits.focus(5, false));
    assert!(edits.poll() == Some(Event::Blur(3)));
    assert!(edits.poll() == Some(Event::Focus(5)));
    SendMessageW(multi, WM_VSCROLL, SB_TOP as usize, 0);
    assert_eq!(SendMessageW(multi, EM_GETFIRSTVISIBLELINE, 0, 0), 0);
    SendMessageW(multi, WM_MOUSEWHEEL, up, 0);
    assert!(forwarded(&mut message));
    SendMessageW(multi, WM_MOUSEWHEEL, down, 0);
    assert!(!forwarded(&mut message));
    let line = SendMessageW(multi, EM_GETFIRSTVISIBLELINE, 0, 0);
    assert!(line > 0);
    edits.sync(1., spec).unwrap();
    assert_eq!(SendMessageW(multi, EM_GETFIRSTVISIBLELINE, 0, 0), line);
    SendMessageW(multi, WM_VSCROLL, SB_BOTTOM as usize, 0);
    SendMessageW(multi, WM_MOUSEWHEEL, down, 0);
    assert!(forwarded(&mut message));
    assert!(edits.poll().is_none());
}

unsafe fn native_resources(edits: &mut Edits, spec: &mut [Edit]) {
    let gdi_objects = || GetGuiResources(GetCurrentProcess(), GR_GDIOBJECTS);
    let warm = gdi_objects();
    let mut sample = vec![warm];
    for step in 0..50 {
        spec[0].weight = if step % 2 == 0 { 400 } else { 700 };
        spec[0].surface = if step % 2 == 0 { 0xffffff } else { 0x112233 };
        spec[4].clip.0 = step as f32;
        edits
            .sync(if step % 2 == 0 { 1.25 } else { 1. }, spec)
            .unwrap();
        if step % 5 == 4 {
            sample.push(gdi_objects());
        }
    }
    eprintln!("GDI samples {sample:?}");
    assert!(gdi_objects() <= warm + 10, "{sample:?}");
}

unsafe fn input_limits_and_unicode(parent: HWND, edits: &mut Edits, spec: &mut [Edit]) {
    let line = edits.hwnd(1) as HWND;
    spec[0].text.clear();
    spec[0].limit = 4;
    edits.sync(1., spec).unwrap();
    assert!(edits.focus(1, true));
    while edits.poll().is_some() {}
    assert_eq!(SendMessageW(line, EM_GETLIMITTEXT, 0, 0), 4);
    let codes = "🥕".encode_utf16().collect::<Vec<_>>();
    SendMessageW(line, WM_CHAR, codes[0] as usize, 1);
    assert!(
        edits.poll().is_none(),
        "A high surrogate was exposed as text"
    );
    edits.sync(1., spec).unwrap();
    SendMessageW(line, WM_CHAR, codes[1] as usize, 1);
    assert_eq!(content(line), "🥕");
    assert!(edits.poll() == Some(Event::Changed(1, "🥕".into())));
    spec[0].text = "🥕".into();
    edits.sync(1., spec).unwrap();
    key(line, VK_BACK, false, false, 8);
    assert_eq!(content(line), "");
    assert!(edits.poll() == Some(Event::Changed(1, String::new())));
    spec[0].text = "A BC".into();
    edits.sync(1., spec).unwrap();
    assert!(edits.focus(1, false));
    key(line, VK_BACK, false, true, 127);
    assert_eq!(content(line), "A ");
    assert!(edits.poll() == Some(Event::Changed(1, "A ".into())));
    spec[0].text = "🥕".into();
    edits.sync(1., spec).unwrap();
    key(line, VK_F, false, true, 6);
    let mut message = MSG::default();
    assert_ne!(
        PeekMessageW(&mut message, parent, WM_KEYDOWN, WM_KEYDOWN, PM_REMOVE),
        0
    );
    assert_eq!(message.wParam, VK_F as usize);
    assert!(edits.poll().is_none());
    spec[0].read_only = true;
    edits.sync(1., spec).unwrap();
    assert!(edits.focus(1, true));
    SendMessageW(line, WM_CHAR, 'X' as usize, 1);
    assert_eq!(content(line), spec[0].text);
    assert!(edits.poll().is_none());
    spec[0].disabled = true;
    edits.sync(1., spec).unwrap();
    assert!(!edits.focus(1, true));
    assert_ne!(edits.focused(), Some(1));
    spec[0].disabled = false;
    spec[0].read_only = false;
    edits.sync(1., spec).unwrap();
    assert!(edits.focus(1, true));
    while edits.poll().is_some() {}
    SendMessageW(line, WM_IME_STARTCOMPOSITION, 0, 0);
    insert(line, "pin");
    spec[0].text.clear();
    edits.sync(1., spec).unwrap();
    SendMessageW(line, WM_IME_ENDCOMPOSITION, 0, 0);
    assert!(!edits.composing());
    assert_eq!(content(line), "");
    assert!(edits.poll().is_none());
}

unsafe fn lifecycle(edits: &mut Edits, spec: &mut [Edit]) {
    let line = edits.hwnd(1) as HWND;
    assert!(edits.sync(0., spec).is_err());
    assert!(edits.sync(1., &[spec[0].clone(), spec[0].clone()]).is_err());
    assert_eq!(edits.hwnd(1) as HWND, line);
    let clip = spec[0].clip;
    spec[0].clip = (0., 0., 0., 0.);
    edits.sync(1., spec).unwrap();
    assert_eq!(IsWindowVisible(line), 0);
    assert_ne!(edits.focused(), Some(1));
    assert!(!edits.focus(1, false));
    spec[0].clip = clip;
    edits.sync(1., spec).unwrap();
    assert_ne!(IsWindowVisible(line), 0);
    while edits.poll().is_some() {}
    let answer = edits.hwnd(4) as HWND;
    assert_eq!(GetWindowLongW(answer, GWL_STYLE) as u32 & WS_VSCROLL, 0);
    let text = "作答🌈\n正文";
    assert_ne!(SetWindowTextW(answer, wide("作答🌈\r\n正文").as_ptr()), 0);
    edits.sync(1., spec).unwrap();
    assert_eq!(content(answer), "作答🌈\r\n正文");
    assert!(edits.poll() == Some(Event::Changed(4, text.into())));
    spec[3].text = text.into();
    edits.sync(1., spec).unwrap();
    assert!(edits.select_prefix(4, "作答🌈\n"));
    assert_eq!(selection(answer), (0, 6));
    while edits.poll().is_some() {}
    let mut extra = field(6, Kind::Multi);
    extra.clip = (0., 0., 0., 0.);
    extra.text = "多行\n".repeat(20);
    let mut all = spec.to_vec();
    all.push(extra);
    edits.sync(1., &all).unwrap();
    let multi = edits.hwnd(6) as HWND;
    assert_eq!(IsWindowVisible(multi), 0);
    all[5].clip = clip;
    edits.sync(1., &all).unwrap();
    assert_ne!(GetWindowLongW(multi, GWL_STYLE) as u32 & WS_VSCROLL, 0);
    assert_ne!(IsWindowVisible(multi), 0);
    edits.sync(1., spec).unwrap();
    assert_eq!(IsWindow(multi), 0);
    let old = edits.hwnd(2) as HWND;
    SendMessageW(old, EM_SETSEL, 0, -1);
    insert(old, "fake replacement");
    spec[1].kind = Kind::Line;
    spec[1].text = "新值".into();
    edits.sync(1., spec).unwrap();
    assert_eq!(IsWindow(old), 0);
    assert_eq!(content(edits.hwnd(2) as HWND), "新值");
    assert!(edits.poll().is_none());
}

unsafe fn restored_transcript(edits: &mut Edits, spec: &mut [Edit]) {
    let multi = edits.hwnd(5) as HWND;
    let line = "第 1 节  中文与补充字符 🌈  0123456789\r\n";
    spec[4].text = line.repeat(2500);
    let end = spec[4].text.encode_utf16().count() as u32;
    assert!(end > u16::MAX as u32);
    edits.sync(1., spec).unwrap();
    assert!(edits.focus(5, false));
    assert_eq!(selection(multi), (end, end));
    while edits.poll().is_some() {}
    SendMessageW(multi, WM_IME_STARTCOMPOSITION, 0, 0);
    SendMessageW(multi, WM_IME_ENDCOMPOSITION, 0, 0);
    assert!(edits.poll().is_none());
    let canonical = spec[4].text.replace("\r\n", "\n");
    insert(multi, "终");
    assert!(edits.poll() == Some(Event::Changed(5, format!("{canonical}终"))));
    spec[4].text.push('终');
    edits.sync(1., spec).unwrap();
    assert_eq!(selection(multi), (end + 1, end + 1));
    SendMessageW(multi, WM_UNDO, 0, 0);
    assert!(edits.poll() == Some(Event::Changed(5, canonical)));
    spec[4].text.pop();
}

#[test]
fn synthetic_desktop() {
    unsafe {
        let (parent, isolated_clipboard) = create_private_parent();
        let mut edits = Edits::new(parent as isize);
        let mut spec = [
            field(1, Kind::Line),
            field(2, Kind::Password),
            field(3, Kind::Chat),
            field(4, Kind::Answer),
            field(5, Kind::Multi),
        ];
        spec[1].text = "fake".into();
        initial_layout(parent, &mut edits, &mut spec);
        composing_and_editing(&mut edits, &mut spec);
        clipboard_and_chat(&mut edits, &mut spec, isolated_clipboard);
        drops(&mut edits, &mut spec);
        scrolling(parent, &mut edits, &mut spec);
        native_resources(&mut edits, &mut spec);
        input_limits_and_unicode(parent, &mut edits, &mut spec);
        lifecycle(&mut edits, &mut spec);
        restored_transcript(&mut edits, &mut spec);
        let line = edits.hwnd(1) as HWND;
        edits.sync(1., &spec[1..]).unwrap();
        assert_eq!(IsWindow(line), 0);
        assert_eq!(edits.hwnd(1), 0);
        DestroyWindow(parent);
        assert_eq!(edits.hwnd(2), 0);
        assert!(edits.sync(1., &spec).is_err());
    }
}
