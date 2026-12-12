//! Only synthetic rows. A worker thread creates every HWND and memory DC on a
//! non-interactive desktop. No input injection, desktop switch or Explorer owner.
use super::*;
use crate::{
    placement::Scale,
    render::Frame,
    view::{Action, Hit, Interaction},
};
use std::{
    cell::Cell,
    fs,
    ptr::{null, null_mut},
    rc::Rc,
    sync::{
        atomic::{AtomicU32, Ordering},
        Mutex,
    },
};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::*,
        System::{StationsAndDesktops::*, Threading::*},
        UI::{Controls::WM_MOUSELEAVE, Input::KeyboardAndMouse::*, WindowsAndMessaging::*},
    },
};

fn name() -> String {
    static SEQUENCE: AtomicU32 = AtomicU32::new(0);
    format!(
        "EasyDDL-Card-{}-{}",
        std::process::id(),
        SEQUENCE.fetch_add(1, Ordering::Relaxed)
    )
}

struct Temp(PathBuf);

impl Temp {
    fn new() -> Self {
        let dir = std::env::var_os("EASYDDL_CARD_TEST_ROOT")
            .map_or_else(std::env::temp_dir, PathBuf::from);
        let path = dir.join(format!("{} 桌面卡片", name()));
        fs::create_dir(&path).unwrap();
        Self(path)
    }
}

impl Drop for Temp {
    fn drop(&mut self) {
        let _ = fs::remove_file(self.0.join(settings::FILE));
        let _ = fs::remove_file(self.0.join("blocked"));
        let _ = fs::remove_dir(&self.0);
    }
}

fn rows() -> Vec<CardRow> {
    [
        ("关系与等价类练习", "今天 20:00"),
        ("阅读练习 Unit 5", "今天 21:30"),
        ("链表编程练习", "今天 23:59"),
    ]
    .into_iter()
    .enumerate()
    .map(|(index, (title, date))| CardRow {
        id: (index + 1) as i64,
        evidence_key: format!("synthetic-{index}"),
        title: title.into(),
        kind: "HOMEWORK".into(),
        deadline: easyddl_dates::Date::date_only("2026-12-12".parse().unwrap()),
        deadline_label: date.into(),
        urgent: true,
        can_submit: index != 1,
    })
    .collect()
}

#[test]
fn java_preferences_and_one_time_offer() {
    let dir = Temp::new();
    let path = dir.0.join(settings::FILE);
    fs::write(&path,b"enabled=false\r\npin=TRUE\r\nscreen=\\\\Display0\r\nx=0.12\r\ny=0.30\r\nextra=\\u6D4B\\u8BD5\r\n").unwrap();
    let mut card = DesktopCard::new(&dir.0, 0);
    assert!(!card.enabled() && card.pin() && card.recommendation_due());
    let anchor = card.settings.anchor.clone().unwrap();
    assert_eq!(anchor.screen, r"\Display0");
    assert_eq!((anchor.x, anchor.y), (0.12, 0.30));
    assert!(!card.claim_recommendation(false, true).unwrap());
    card.update(&rows(), "1小时", Theme::LIGHT).unwrap();
    assert!(!card.claim_recommendation(true, true).unwrap());
    assert!(!card.claim_recommendation(false, false).unwrap());
    assert!(card.claim_recommendation(false, true).unwrap());
    assert!(!card.claim_recommendation(false, true).unwrap());
    assert_eq!(card.hwnd(), 0);
    let mut again = DesktopCard::new(&dir.0, 0);
    assert!(again.settings.recommended && !again.settings.dismissed);
    assert_eq!(again.settings.anchor, Some(anchor));
    again.decline_recommendation().unwrap();
    assert!(Settings::read(&path).unwrap().dismissed);
    assert_eq!(
        easyddl_store::read_properties(&path).unwrap()["extra"],
        "测试"
    );
    for ratio in ["NaN", "-1", "1.2", "inf", ""] {
        fs::write(
            &path,
            format!("enabled=true\npin=true\nscreen=primary\nx={ratio}\ny=0.5\n"),
        )
        .unwrap();
        let bad = Settings::read(&path).unwrap();
        assert!(bad.enabled && bad.pin && bad.anchor.is_none());
    }
}

#[test]
fn preference_failure_does_not_consume_the_offer() {
    let dir = Temp::new();
    let blocked = dir.0.join("blocked");
    fs::write(&blocked, b"preserve").unwrap();
    let mut card = DesktopCard::new(&blocked, 0);
    card.update(&rows(), "1小时", Theme::DARK).unwrap();
    assert!(card.claim_recommendation(false, true).is_err());
    assert!(card.recommendation_due());
    assert!(!card.message().is_empty());
    assert_eq!(fs::read(blocked).unwrap(), b"preserve");
}

thread_local! {
    static OWNER_STATUS:Cell<i32> = const {Cell::new(0)};
    static PRIVATE:Cell<HDESK> = const {Cell::new(null_mut())};
}

pub(super) fn desktop_owner(hwnd: isize, attach: bool, _show: bool) -> i32 {
    assert!(!PRIVATE.get().is_null());
    assert_eq!(
        unsafe { GetThreadDesktop(GetCurrentThreadId()) },
        PRIVATE.get()
    );
    assert_ne!(unsafe { IsWindow(hwnd as HWND) }, 0);
    if attach {
        OWNER_STATUS.get()
    } else {
        0
    }
}

fn isolated(test: impl FnOnce() + Send + 'static) {
    // GUI resource accounting is per process. Serialize the GUI fixtures.
    static LOCK: Mutex<()> = Mutex::new(());
    let _guard = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let wide: Vec<u16> = name().encode_utf16().chain([0]).collect();
    let flags = DESKTOP_CREATEWINDOW
        | DESKTOP_CREATEMENU
        | DESKTOP_READOBJECTS
        | DESKTOP_WRITEOBJECTS
        | DESKTOP_ENUMERATE;
    let original = unsafe { GetThreadDesktop(GetCurrentThreadId()) };
    let desktop = unsafe { CreateDesktopW(wide.as_ptr(), null(), null(), 0, flags, null()) };
    assert_ne!(desktop, original);
    assert_eq!(unsafe { GetThreadDesktop(GetCurrentThreadId()) }, original);
    assert!(!desktop.is_null(), "{}", std::io::Error::last_os_error());
    let handle = desktop as usize;
    let result = std::thread::spawn(move || {
        let private = handle as HDESK;
        let start = unsafe { GetThreadDesktop(GetCurrentThreadId()) };
        assert_ne!(unsafe { SetThreadDesktop(private) }, 0);
        assert_eq!(unsafe { GetThreadDesktop(GetCurrentThreadId()) }, private);
        let mut interactive = 1i32;
        assert_ne!(
            unsafe {
                GetUserObjectInformationW(
                    private,
                    UOI_IO,
                    std::ptr::from_mut(&mut interactive).cast(),
                    4,
                    null_mut(),
                )
            },
            0
        );
        assert_eq!(interactive, 0);
        PRIVATE.set(private);
        // Prevent Windows text-input helper threads from retaining the throwaway
        // desktop after a focus test. These calls affect only this test thread.
        unsafe {
            windows_sys::Win32::UI::Input::Ime::ImmDisableIME(GetCurrentThreadId());
            windows_sys::Win32::UI::Input::Ime::ImmDisableTextFrameService(GetCurrentThreadId());
        }
        let _dpi = PerMonitor::enter();
        test();
        assert_ne!(unsafe { SetThreadDesktop(start) }, 0);
    })
    .join();
    assert_ne!(
        unsafe { CloseDesktop(desktop) },
        0,
        "{}",
        std::io::Error::last_os_error()
    );
    if let Err(error) = result {
        std::panic::resume_unwind(error)
    }
}

fn drain(card: &mut DesktopCard) -> Vec<CardEvent> {
    let mut result = vec![];
    for _ in 0..512 {
        if let Some(event) = card.poll_event() {
            result.push(event);
            continue;
        }
        let mut msg = MSG::default();
        if unsafe { PeekMessageW(&mut msg, null_mut(), 0, 0, PM_REMOVE) } == 0 {
            return result;
        }
        assert_ne!(msg.message, WM_QUIT, "card must never exit the app");
        unsafe {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    panic!("card did not return to idle");
}

fn send(hwnd: HWND, msg: u32, w: usize, l: isize) {
    assert!(!PRIVATE.get().is_null());
    assert_eq!(
        unsafe { GetWindowThreadProcessId(hwnd, null_mut()) },
        unsafe { GetCurrentThreadId() }
    );
    unsafe {
        SendMessageW(hwnd, msg, w, l);
    }
}

fn position(x: i32, y: i32) -> isize {
    (x as u16 as isize) | ((y as u16 as isize) << 16)
}

fn label(hwnd: HWND) -> String {
    let mut buf = [0u16; 256];
    let count = unsafe { GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32) };
    String::from_utf16_lossy(&buf[..count as usize])
}

fn button(hwnd: HWND, action: Action) -> HWND {
    let result = unsafe { GetDlgItem(hwnd, action.id()) };
    assert_ne!(unsafe { IsWindowVisible(result) }, 0);
    result
}

fn resources() -> (u32, u32) {
    unsafe {
        (
            GetGuiResources(GetCurrentProcess(), GR_GDIOBJECTS),
            GetGuiResources(GetCurrentProcess(), GR_USEROBJECTS),
        )
    }
}

#[test]
fn native_keyboard_pointer_and_label_routing() {
    isolated(|| {
        let dir = Temp::new();
        let rows = rows();
        let mut card = DesktopCard::new(&dir.0, 0);
        card.update(&rows, "1小时", Theme::LIGHT).unwrap();
        card.set_enabled(true).unwrap();
        assert_eq!(drain(&mut card), [CardEvent::Changed]);
        let hwnd = card.hwnd() as HWND;
        assert_eq!(label(hwnd), TITLE);
        assert_ne!(unsafe { IsWindowVisible(hwnd) }, 0);
        let ex = unsafe { GetWindowLongPtrW(hwnd, GWL_EXSTYLE) } as u32;
        assert_eq!(
            ex & (WS_EX_LAYERED | WS_EX_TOOLWINDOW),
            WS_EX_LAYERED | WS_EX_TOOLWINDOW
        );
        assert_eq!(ex & WS_EX_TOPMOST, 0);
        let layout = card.window.as_ref().unwrap().input.layout.get();
        let printed = Frame::print_fixture(hwnd, layout);
        let expected = Frame::render(
            &card.view,
            layout,
            Interaction::default(),
            easyddl_osbridge::high_contrast(),
        )
        .unwrap();
        let data = printed.pixels();
        let reference = expected.pixels();
        for y in layout.scale.px(16)..layout.height() - layout.scale.px(16) {
            let offset = (layout.width() * y) as usize;
            let range = offset..offset + layout.width() as usize;
            assert!(data[range.clone()]
                .iter()
                .zip(&reference[range])
                .all(|(a, b)| a & 0xffffff == b & 0xffffff));
        }
        let bounds = card.window.as_ref().unwrap().input.bounds().unwrap();
        let hit = |x, y| unsafe {
            WindowFromPoint(POINT {
                x: bounds.x + x,
                y: bounds.y + y,
            })
        };
        assert_ne!(hit(0, 0), hwnd);
        assert_eq!(hit(layout.scale.px(20), layout.scale.px(20)), hwnd);
        for action in layout.buttons() {
            let b = layout.rect(action);
            assert_eq!(hit(b.x + b.w / 2, b.y + b.h / 2), button(hwnd, action));
        }
        let idle = render::RENDERS.get();
        for _ in 0..100 {
            card.update(&rows, "1小时", Theme::LIGHT).unwrap();
            assert_eq!(card.poll_event(), None);
        }
        assert_eq!(
            render::RENDERS.get(),
            idle,
            "unchanged data must not allocate a new canvas"
        );
        card.update(&rows, "不到1小时", Theme::LIGHT).unwrap();
        assert_eq!(render::RENDERS.get(), idle + 1);
        let first = button(hwnd, Action::Summary(0));
        let arrow = button(hwnd, Action::Submission(0));
        assert!(label(first).contains("关系与等价类练习，今天 20:00，打开事项摘要"));
        assert!(label(arrow).starts_with("打开提交页"));
        let close = button(hwnd, Action::Close);
        assert_eq!(label(close), "关闭最近DDL");
        card.focus().unwrap();
        assert_eq!(unsafe { GetFocus() }, first);
        send(first, WM_KEYDOWN, VK_TAB as usize, 1);
        assert_eq!(unsafe { GetFocus() }, arrow);
        send(arrow, WM_KEYDOWN, VK_RETURN as usize, 1);
        send(arrow, WM_KEYDOWN, VK_RETURN as usize, 1 << 30);
        assert_eq!(drain(&mut card), [CardEvent::Submission(rows[0].clone())]);
        let swapped = vec![rows[1].clone(), rows[0].clone(), rows[2].clone()];
        card.update(&swapped, "不到1小时", Theme::DARK).unwrap();
        let moved = button(hwnd, Action::Submission(1));
        assert_eq!(unsafe { GetFocus() }, moved);
        send(moved, WM_KEYDOWN, VK_LEFT as usize, 1);
        let title = button(hwnd, Action::Summary(1));
        assert_eq!(unsafe { GetFocus() }, title);
        send(title, WM_KEYDOWN, VK_SPACE as usize, 1);
        card.update(&rows, "1小时", Theme::LIGHT).unwrap();
        assert_eq!(drain(&mut card), [CardEvent::Summary(rows[0].clone())]);
        let second = button(hwnd, Action::Submission(1));
        assert!(label(second).starts_with("打开事项详情"));
        send(second, BM_CLICK, 0, 0);
        assert_eq!(drain(&mut card), [CardEvent::Submission(rows[1].clone())]);
        send(first, WM_LBUTTONDOWN, 1, position(4, 4));
        send(first, WM_LBUTTONUP, 0, position(4, 4));
        assert_eq!(drain(&mut card), [CardEvent::Summary(rows[0].clone())]);
        send(first, WM_LBUTTONDOWN, 1, position(4, 4));
        card.update(&swapped, "不到1小时", Theme::LIGHT).unwrap();
        send(first, WM_LBUTTONUP, 0, position(4, 4));
        assert!(
            drain(&mut card).is_empty(),
            "a changed target cancels the old press"
        );
        send(close, WM_MOUSEMOVE, 0, position(4, 4));
        send(close, WM_SETCURSOR, close as usize, HTCLIENT as isize);
        assert_eq!(unsafe { GetCursor() }, unsafe {
            LoadCursorW(null_mut(), IDC_HAND)
        });
        assert_eq!(
            card.window.as_ref().unwrap().input.state.get().hover,
            Hit::Action(Action::Close)
        );
        send(close, WM_MOUSELEAVE, 0, 0);
        let before = resources();
        assert_eq!(
            card.window.as_ref().unwrap().input.state.get().hover,
            Hit::Outside
        );
        for i in 0..24 {
            card.update(&rows[..i % 4], "2小时", Theme::DARK).unwrap();
            drain(&mut card);
        }
        let after = resources();
        assert!(
            after.0 <= before.0 + 4 && after.1 <= before.1 + 4,
            "handle growth {before:?} to {after:?}"
        );
        card.update(&[], "ignored", Theme::LIGHT).unwrap();
        let open = button(hwnd, Action::Open);
        assert!(label(open).contains("暂无即将截止的事项"));
        send(open, BM_CLICK, 0, 0);
        assert_eq!(drain(&mut card), [CardEvent::OpenAgenda]);
        send(close, BM_CLICK, 0, 0);
        assert_eq!(drain(&mut card), [CardEvent::Changed]);
        assert_eq!(card.hwnd(), 0);
        assert_eq!(unsafe { IsWindow(hwnd) }, 0);
        let again = DesktopCard::new(&dir.0, 0);
        assert!(!again.enabled() && !again.recommendation_due());
    });
}

#[test]
fn native_drag_reload_and_owner_recovery() {
    isolated(|| {
        let dir = Temp::new();
        let rows = rows();
        let mut card = DesktopCard::new(&dir.0, 0);
        card.update(&rows, "1小时", Theme::LIGHT).unwrap();
        card.set_enabled(true).unwrap();
        drain(&mut card);
        let hwnd = card.hwnd() as HWND;
        let rect = |card: &DesktopCard| card.window.as_ref().unwrap().input.bounds().unwrap();
        let before = rect(&card);
        send(hwnd, WM_LBUTTONDOWN, 1, position(72, 12));
        send(hwnd, WM_MOUSEMOVE, 1, position(36, 56));
        send(hwnd, WM_LBUTTONUP, 0, position(72, 12));
        assert_eq!(drain(&mut card), [CardEvent::Changed]);
        let after = rect(&card);
        assert_eq!(after.x, before.x - 36);
        assert_eq!(after.y, before.y + 44);
        assert!(card.settings.anchor.is_some());
        drop(card);
        let mut card = DesktopCard::new(&dir.0, 0);
        assert!(card.enabled());
        card.update(&rows, "2天4小时", Theme::DARK).unwrap();
        assert_eq!(rect(&card), after);
        card.resume_position(before.x, before.y).unwrap();
        assert_eq!(rect(&card), before);
        card.set_pin(true).unwrap();
        assert!(card.message().contains("无法固定"));
        card.resume_position(after.x, after.y).unwrap();
        assert_eq!(rect(&card), before);
        OWNER_STATUS.set(1);
        let hwnd = card.hwnd() as HWND;
        send(
            hwnd,
            unsafe { RegisterWindowMessageW(w!("TaskbarCreated")) },
            0,
            0,
        );
        drain(&mut card);
        assert_eq!(card.message(), "已关联 Windows 桌面");
        let weak = Rc::downgrade(&card.window.as_ref().unwrap().input);
        OWNER_STATUS.set(2);
        send(hwnd, WM_TIMER, input::MAINTENANCE, 0);
        drain(&mut card);
        assert!(weak.upgrade().is_none());
        assert!(card.message().contains("无法固定"));
        assert!(card.enabled() && card.pin() && card.hwnd() != 0);
        OWNER_STATUS.set(1);
        let hwnd = card.hwnd() as HWND;
        assert_ne!(unsafe { DestroyWindow(hwnd) }, 0);
        drain(&mut card);
        assert_ne!(card.hwnd(), 0);
        assert_eq!(card.message(), "已关联 Windows 桌面");
        card.set_pin(false).unwrap();
        assert!(card.message().is_empty());
        let hwnd = card.hwnd() as HWND;
        send(hwnd, WM_DISPLAYCHANGE, 0, 0);
        send(hwnd, WM_SETTINGCHANGE, 0, 0);
        drain(&mut card);
        assert_eq!(rect(&card), before);
        send(hwnd, WM_CLOSE, 0, 0);
        drain(&mut card);
        assert!(!card.enabled());
        assert!(!DesktopCard::new(&dir.0, 0).enabled());
    });
}

#[test]
fn card_projection_refills_and_pending_clicks_keep_the_original_evidence() {
    use easyddl_domain::{Evidence, Inbox, Item};
    use easyddl_reminders::{can_submit, card_rows, countdown, resolve_row, upcoming};
    isolated(|| {
        let dir = Temp::new();
        let now = 1_800_000_000_000;
        let mut book = Inbox::default();
        for i in 1..=4 {
            book.insert(Item {
                kind: "HOMEWORK".into(),
                title: format!("合成练习 {i}"),
                identity: format!("live:import:{i}"),
                updated: now,
                due: Some(now + i * 3_600_000),
                link: format!("https://example.test/work/{i}"),
                evidence: vec![Evidence {
                    channel: "IMPORT".into(),
                    key: format!("{i:064x}"),
                    time: now,
                    body: format!("离线合成原文 {i}"),
                    ..Default::default()
                }],
                ..Default::default()
            });
        }
        let mut card = DesktopCard::new(&dir.0, 0);
        let all = upcoming(&book, now);
        assert_eq!(all.len(), 4);
        card.update(&all, &countdown(&all, now), Theme::LIGHT)
            .unwrap();
        assert_eq!(card.view.rows.as_ref(), card_rows(&book, now));
        assert_eq!(card.view.countdown, "1小时");
        card.set_enabled(true).unwrap();
        drain(&mut card);
        let hwnd = card.hwnd() as HWND;
        let arrow = button(hwnd, Action::Submission(0));
        let mut message = MSG::default();
        unsafe {
            assert_ne!(PostMessageW(arrow, BM_CLICK, 0, 0), 0);
            assert!(GetMessageW(&mut message, arrow, BM_CLICK, BM_CLICK) > 0);
            TranslateMessage(&message);
            DispatchMessageW(&message);
        }
        book.item_mut(1).unwrap().submitted = true;
        let remaining = card_rows(&book, now);
        card.update(&remaining, &countdown(&remaining, now), Theme::LIGHT)
            .unwrap();
        assert_eq!(card.hwnd(), hwnd as isize);
        assert_eq!(
            card.view.rows.iter().map(|row| row.id).collect::<Vec<_>>(),
            [2, 3, 4]
        );
        assert!(label(button(hwnd, Action::Summary(2))).contains("合成练习 4"));
        let Some(CardEvent::Submission(clicked)) = card.poll_event() else {
            panic!("missing arrow action")
        };
        assert_eq!(clicked.id, 1);
        assert!(!can_submit(resolve_row(&book, &clicked).unwrap()));

        send(button(hwnd, Action::Summary(0)), BM_CLICK, 0, 0);
        let Some(CardEvent::Summary(summary)) = card.poll_event() else {
            panic!("missing summary")
        };
        assert_eq!(summary.id, 2);
        book.item_mut(2).unwrap().evidence[0].key = "b".repeat(64);
        assert!(resolve_row(&book, &summary).is_none());
        book.item_mut(4).unwrap().evidence[0]
            .key
            .clone_from(&summary.evidence_key);
        book.set("merged.2", 4);
        assert_eq!(resolve_row(&book, &summary).unwrap().id, 4);
        card.focus().unwrap();
        send(
            button(hwnd, Action::Summary(0)),
            WM_KEYDOWN,
            VK_END as usize,
            1,
        );
        assert_eq!(unsafe { GetFocus() }, button(hwnd, Action::Close));
        send(
            button(hwnd, Action::Close),
            WM_KEYDOWN,
            VK_RETURN as usize,
            1,
        );
        assert_eq!(drain(&mut card), [CardEvent::Changed]);
        assert_eq!(card.hwnd(), 0);
    });
}

#[test]
fn a_failed_write_still_allows_a_temporary_card_to_close() {
    isolated(|| {
        let dir = Temp::new();
        let blocked = dir.0.join("blocked");
        fs::write(&blocked, b"preserve").unwrap();
        let mut card = DesktopCard::new(&blocked, 0);
        card.update(&rows(), "1小时", Theme::LIGHT).unwrap();
        assert!(card.set_enabled(true).is_err());
        assert!(card.enabled() && card.hwnd() != 0 && card.message().contains("仅本次显示"));
        assert!(card.set_pin(true).is_err() && !card.pin());
        send(card.hwnd() as HWND, WM_CLOSE, 0, 0);
        assert_eq!(drain(&mut card), [CardEvent::Changed]);
        assert!(!card.enabled() && card.hwnd() == 0 && card.message().contains("已关闭"));
        assert_eq!(fs::read(blocked).unwrap(), b"preserve");
    });
}

/// Optional reference images use the card's own premultiplied pixels, without
/// reading the screen or requiring any desktop to be made visible.
fn preview(label: &str, layout: Layout, dark: bool, pixels: &[u32]) {
    let Some(directory) = std::env::var_os("EASYDDL_CARD_RENDER_DIR") else {
        return;
    };
    let pad = layout.scale.px(16);
    let (width, height) = (layout.width() + 2 * pad, layout.height() + 2 * pad);
    let size = width * height * 4;
    let mut bmp = Vec::with_capacity(54 + size as usize);
    bmp.extend_from_slice(b"BM");
    for field in [
        54 + size,
        0,
        54,
        40,
        width,
        -height,
        32 << 16 | 1,
        0,
        size,
        0,
        0,
        0,
        0,
    ] {
        bmp.extend_from_slice(&field.to_le_bytes());
    }
    let bg = if dark { 17 } else { 247 };
    for y in 0..height {
        for x in 0..width {
            let pixel = if (pad..width - pad).contains(&x) && (pad..height - pad).contains(&y) {
                pixels[((y - pad) * layout.width() + x - pad) as usize]
            } else {
                0
            };
            let behind = (bg * (255 - (pixel >> 24)) + 127) / 255;
            let rgb = (pixel & 0xffffff) + behind * 0x010101;
            bmp.extend_from_slice(&(0xff000000 | rgb).to_le_bytes());
        }
    }
    fs::write(PathBuf::from(directory).join(format!("{label}.bmp")), bmp).unwrap();
}

#[test]
fn render_live_text_smooth_edges_and_inset_dividers() {
    isolated(|| {
        let mut view = View {
            rows: rows().into(),
            countdown: "1小时".into(),
            theme: Theme::LIGHT,
        };
        for dpi in [96, 120, 144, 168, 192, 288] {
            let layout = Layout::new(Scale::new(dpi), 3);
            let px = |n| layout.scale.px(n) as usize;
            let width = layout.width() as usize;
            for (name, theme) in [("light", Theme::LIGHT), ("dark", Theme::DARK)] {
                view.theme = theme;
                let frame = Frame::render(&view, layout, Interaction::default(), false).unwrap();
                let pixels = frame.pixels();
                let color = |x, y| pixels[px(y) * width + px(x)] & 0xffffff;
                assert_eq!(pixels[0], 0);
                assert_eq!(pixels[width - 1], 0);
                assert_eq!(*pixels.last().unwrap(), 0);
                assert!(pixels.iter().any(|p| (1..255).contains(&(p >> 24))));
                assert!(pixels.iter().all(|p| p.to_le_bytes()[..3]
                    .iter()
                    .all(|&c| u32::from(c) <= p >> 24)));
                assert_eq!(color(155, 0), theme.edge);
                assert_eq!(color(155, 4), theme.surface);
                let height = layout.height() as usize;
                for i in 0..px(3) {
                    assert_eq!(
                        pixels[width * px(17) + i],
                        pixels[width * px(17) + width - 1 - i]
                    );
                    assert_eq!(
                        pixels[width * i + px(150)],
                        pixels[width * (height - 1 - i) + px(150)]
                    );
                }
                for y in [79, 119] {
                    let line = (px(y - 1)..=px(y + 1))
                        .find(|&row| pixels[row * width + px(100)] & 0xffffff != theme.surface)
                        .expect("visible separator");
                    assert_eq!(pixels[line * width + px(10)] & 0xffffff, theme.surface);
                    assert_eq!(pixels[line * width + px(302)] & 0xffffff, theme.surface);
                }
                for y in [58, 98, 138] {
                    let band = (px(y - 9)..px(y + 10))
                        .map(|line| &pixels[line * width..(line + 1) * width]);
                    assert!(band.clone().any(|line| line[px(19)..px(198)]
                        .iter()
                        .any(|p| p & 0xffffff != theme.surface)));
                    assert!(band
                        .clone()
                        .any(|line| line[px(201)..px(268)].iter().any(|p| {
                            let [b, _, r, _] = p.to_le_bytes();
                            r > b.saturating_add(20)
                        })));
                    assert!(band.clone().any(|line| line[px(285)..px(296)]
                        .iter()
                        .any(|p| p & 0xffffff != theme.surface)));
                }
                preview(
                    &format!("card-{name}-{dpi}"),
                    layout,
                    name == "dark",
                    pixels,
                );
            }
        }
        let layout = Layout::new(Scale::new(192), 3);
        let mut varied = rows();
        varied[0].title = "英文论文阅读与写作训练 · Unit 5 课堂讨论记录 📚".into();
        varied[1].title = "2026_Winter_Term_Research_and_Final_Presentation".into();
        varied[1].deadline_label = "12月26日 14:30".into();
        varied[1].urgent = false;
        varied[2].title = "项目进展汇报 👩‍💻".into();
        varied[2].deadline_label = "1月15日".into();
        varied[2].urgent = false;
        view.rows = varied.into();
        view.theme = Theme {
            text: 120,
            corners: 140,
            ..Theme::DARK
        };
        let first = Frame::render(&view, layout, Interaction::default(), false).unwrap();
        view.countdown = "1天23小时".into();
        let changed = Frame::render(&view, layout, Interaction::default(), false).unwrap();
        let header = (layout.width() * layout.scale.px(40)) as usize;
        assert_ne!(first.pixels()[..header], changed.pixels()[..header]);
        assert_eq!(first.pixels()[header..], changed.pixels()[header..]);
        let focus = Interaction {
            hover: Hit::Action(Action::Close),
            focused: Some(Action::Submission(1)),
            pressed: None,
        };
        let frame = Frame::render(&view, layout, focus, false).unwrap();
        preview("card-dark-focus", layout, true, frame.pixels());
        let close = layout.rect(Action::Close);
        let contains_x = |frame: &Frame| {
            let pixels = frame.pixels();
            (close.y..close.y + close.h).any(|y| {
                (close.x..close.x + close.w).any(|x| {
                    pixels[(y * layout.width() + x) as usize] & 0xffffff != view.theme.surface
                })
            })
        };
        assert!(!contains_x(&changed));
        assert!(contains_x(&frame));
        view.theme = Theme {
            corners: 0,
            ..Theme::LIGHT
        };
        let square = Frame::render(&view, layout, Interaction::default(), false).unwrap();
        assert_eq!(square.pixels()[0], 0xff000000 | Theme::LIGHT.edge);
        let contrast = Frame::render(&view, layout, Interaction::default(), true).unwrap();
        assert_ne!(
            contrast.pixels()[0],
            contrast.pixels()[layout.width() as usize * 16 + 120]
        );
        let empty = Layout::new(layout.scale, 0);
        let frame = Frame::render(&View::default(), empty, Interaction::default(), false).unwrap();
        preview("card-light-empty", empty, false, frame.pixels());
    });
}
