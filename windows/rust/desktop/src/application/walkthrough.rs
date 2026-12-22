//! Exercise real HWNDs, D2D, edit controls and the writer on a throwaway
//! desktop. The harness never switches the user's desktop, sends global
//! input, or selects a user profile. No hooks are linked in a release.
use super::*;
use std::{
    cell::Cell,
    ffi::c_void,
    fs,
    path::Path,
    ptr::{null, null_mut},
    time::{Duration, Instant},
};
use windows_sys::Win32::{
    Foundation::{HWND, POINT, RECT},
    Graphics::Gdi::*,
    System::{StationsAndDesktops::*, Threading::GetCurrentThreadId},
    UI::{
        Input::Ime::{ImmDisableIME, ImmDisableTextFrameService},
        WindowsAndMessaging::*,
    },
};

thread_local! {
    static CAPTURE:Cell<Option<PathBuf>>=const {Cell::new(None)};
    static SCALE:Cell<Option<f32>>=const {Cell::new(None)};
    static PAINTS:Cell<usize>=const {Cell::new(0)};
}

pub(super) fn scale(frame: frame::Viewport) -> frame::Viewport {
    frame::Viewport {
        scale: SCALE.get().unwrap_or(frame.scale),
        ..frame
    }
}

pub(super) fn record(canvas: &Canvas, window: &Window, edits: &Edits, layout: &Layout<Act>) {
    PAINTS.set(PAINTS.get() + 1);
    let Some(target) = CAPTURE.take() else { return };
    let (width, height, mut raw) = canvas.snapshot().expect("Direct2D snapshot");
    // Snapshot is premultiplied BGRA from D2D, before EndDraw. Paint
    // clipped native children in the same order the window manager uses.
    unsafe {
        let info = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: width as i32,
                biHeight: -(height as i32),
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB,
                ..Default::default()
            },
            ..Default::default()
        };
        let dc = CreateCompatibleDC(null_mut());
        let mut bits: *mut c_void = null_mut();
        let bitmap = CreateDIBSection(dc, &info, DIB_RGB_COLORS, &mut bits, null_mut(), 0);
        assert!(!dc.is_null() && !bitmap.is_null() && !bits.is_null());
        let old = SelectObject(dc, bitmap);
        std::ptr::copy_nonoverlapping(raw.as_ptr(), bits.cast(), raw.len());
        for spec in &layout.edits {
            let h = edits.hwnd(spec.id) as HWND;
            if h.is_null() || IsWindowVisible(h) == 0 {
                continue;
            }
            let mut pos = POINT::default();
            MapWindowPoints(h, window.hwnd() as HWND, &mut pos, 1);
            let saved = SaveDC(dc);
            let (x, y, w, hgt) = spec.clip;
            let pixel = |v: f32| (v * window.frame().scale).round() as i32;
            IntersectClipRect(dc, pixel(x), pixel(y), pixel(x + w), pixel(y + hgt));
            SetViewportOrgEx(dc, pos.x, pos.y, null_mut());
            SendMessageW(
                h,
                WM_PRINTCLIENT,
                dc as usize,
                (PRF_CLIENT | PRF_ERASEBKGND) as isize,
            );
            RestoreDC(dc, saved);
        }
        GdiFlush();
        std::ptr::copy_nonoverlapping(bits.cast(), raw.as_mut_ptr(), raw.len());
        SelectObject(dc, old);
        DeleteObject(bitmap);
        DeleteDC(dc);
    }
    for px in raw.as_chunks_mut::<4>().0 {
        px.swap(0, 2);
        px[3] = 255;
    }
    let mut enc = png::Encoder::new(fs::File::create(target).unwrap(), width, height);
    enc.set_color(png::ColorType::Rgba);
    enc.set_depth(png::BitDepth::Eight);
    enc.write_header().unwrap().write_image_data(&raw).unwrap();
}

fn gui(test: impl FnOnce() + Send + 'static) {
    static SERIAL: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _lock = SERIAL.lock().unwrap_or_else(|e| e.into_inner());
    let name = frame::wide(format!(
        "EasyDDL-test-window-{}-{}",
        std::process::id(),
        wall()
    ));
    let desktop = unsafe {
        CreateDesktopW(
            name.as_ptr(),
            null(),
            null(),
            0,
            DESKTOP_CREATEWINDOW
                | DESKTOP_CREATEMENU
                | DESKTOP_READOBJECTS
                | DESKTOP_WRITEOBJECTS
                | DESKTOP_ENUMERATE,
            null(),
        )
    };
    assert!(!desktop.is_null(), "cannot create private desktop");
    let raw = desktop as usize;
    let run = std::thread::spawn(move || {
        let d = raw as HDESK;
        unsafe {
            assert_ne!(SetThreadDesktop(d), 0);
            assert_eq!(GetThreadDesktop(GetCurrentThreadId()), d);
            let mut interactive = 1i32;
            assert_ne!(
                GetUserObjectInformationW(
                    d,
                    UOI_IO,
                    (&mut interactive as *mut i32).cast(),
                    4,
                    null_mut()
                ),
                0
            );
            assert_eq!(interactive, 0);
            ImmDisableIME(GetCurrentThreadId());
            ImmDisableTextFrameService(GetCurrentThreadId());
        }
        let _apt = frame::Apartment::init().unwrap();
        test();
    })
    .join();
    unsafe {
        CloseDesktop(desktop);
    }
    if let Err(e) = run {
        std::panic::resume_unwind(e);
    }
}

fn fixture(root: &Path) -> App {
    let instance = Instance::acquire(root, &[]).unwrap().expect("new fixture");
    let mut app = App::open(root.to_owned(), instance, true).unwrap();
    app.motion = false;
    app.window.show();
    // A service launcher can override the first ShowWindow call with SW_HIDE.
    if !app.window.visible() {
        app.window.show();
    }
    assert!(app.window.visible());
    app.until("startup", |a| {
        a.startup_complete && a.intake.thread.is_some() && a.sources.view.is_some()
    });
    app
}

impl App {
    fn pump(&mut self) {
        unsafe {
            for _ in 0..48 {
                let mut m = MSG::default();
                if PeekMessageW(&mut m, null_mut(), 0, 0, PM_REMOVE) == 0 {
                    break;
                }
                TranslateMessage(&m);
                DispatchMessageW(&m);
            }
        }
        self.process();
        assert!(self.fatal.is_none(), "{:?}", self.fatal);
        assert_eq!(self.errors, 0, "render errors");
    }
    fn until(&mut self, name: &str, cond: impl Fn(&App) -> bool) {
        let limit = Instant::now() + Duration::from_secs(8);
        loop {
            self.pump();
            if cond(self) {
                return;
            }
            assert!(
                Instant::now() < limit,
                "timeout {name}: {:?} {:?}, {:?}, selection {:?}, {} targets",
                self.dialog.as_ref().map(|d| &d.title),
                self.toast.as_ref().map(|t| &t.text),
                scale(self.window.frame()),
                self.agenda.selected,
                self.layout.targets.len()
            );
            std::thread::sleep(Duration::from_millis(4));
        }
    }
    fn target(&self, action: Act) -> Option<&Target<Act>> {
        self.layout
            .targets
            .iter()
            .rev()
            .find(|t| t.action == action && t.enabled && t.rect.h >= 5. && t.rect.w >= 5.)
    }
    fn click_point(&self, action: Act) -> Option<isize> {
        let t = self.target(action)?;
        let b = t.rect;
        let scale = self.window.frame().scale;
        let pixel = |v: f32| (v * scale).round() as isize;
        // The floating dock can overlap the middle of the full-width evidence row.
        // Pick a visible part of the same control, using the real hit-test order.
        [0.5, 0.15, 0.85].into_iter().find_map(|fraction| {
            let x = pixel(b.x + b.w * fraction);
            let y = pixel(b.cy());
            let hit = self.layout.at(frame::Point {
                x: x as f32 / scale,
                y: y as f32 / scale,
            })?;
            (hit.id == t.id).then_some(x | (y << 16))
        })
    }
    fn click(&mut self, action: Act) {
        self.until(&format!("click {action:?}"), |a| {
            a.click_point(action).is_some()
        });
        let hwnd = self.window.hwnd() as HWND;
        let mut l = self.click_point(action).unwrap();
        for msg in [WM_MOUSEMOVE, WM_LBUTTONDOWN, WM_LBUTTONUP] {
            if msg == WM_LBUTTONDOWN {
                // A queued layout refresh may have moved the target after hover.
                l = self
                    .click_point(action)
                    .unwrap_or_else(|| panic!("lost target {action:?}"));
            }
            unsafe {
                SendMessageW(hwnd, msg, usize::from(msg == WM_LBUTTONDOWN), l);
            }
            self.pump();
        }
    }
    fn type_in(&mut self, id: u32, value: &str) {
        let hwnd = self.edits.hwnd(id) as HWND;
        assert!(!hwnd.is_null(), "field {id} not present");
        unsafe {
            assert_ne!(
                SendMessageW(hwnd, WM_SETTEXT, 0, frame::wide(value).as_ptr() as isize),
                0
            );
        }
        self.pump();
    }
    fn capture(&mut self, name: &str) {
        self.pump();
        let Some(folder) = std::env::var_os("EASYDDL_TEST_SCREENSHOTS") else {
            return;
        };
        let path = PathBuf::from(folder);
        fs::create_dir_all(&path).unwrap();
        CAPTURE.set(Some(path.join(format!("{name}.png"))));
        self.dirty = true;
        self.paint();
        assert!(CAPTURE.take().is_none());
    }
    fn size(&mut self, w: f32, h: f32) {
        let frame = self.window.frame();
        let hwnd = self.window.hwnd() as HWND;
        unsafe {
            let mut outer = RECT::default();
            GetWindowRect(hwnd, &mut outer);
            SetWindowPos(
                hwnd,
                null_mut(),
                0,
                0,
                outer.right - outer.left - frame.width as i32 + (w * frame.scale).round() as i32,
                outer.bottom - outer.top - frame.height as i32 + (h * frame.scale).round() as i32,
                // Exercise the requested client size even on a 1024x768 service desktop.
                SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOSENDCHANGING,
            );
        }
        let actual = self.window.frame();
        assert_eq!(
            (actual.width, actual.height),
            (
                (w * frame.scale).round() as u32,
                (h * frame.scale).round() as u32
            ),
            "test viewport clamped: {actual:?}"
        );
        self.dirty = true;
        self.pump();
    }
    fn quiet(&mut self) {
        self.input.leave();
        self.toast = None;
        self.motion = false;
        self.dirty = true;
        self.pump();
    }
    fn shutdown(&mut self) {
        self.request(Next::Quit).unwrap();
        self.until("quit", |a| a.done);
    }
}

#[test]
fn onboarding_examples_search_conversation_sources_and_settings() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        let mut a = fixture(dir.path());
        a.size(1180., 740.);
        assert!(a.guarded());
        a.capture("01-first");
        a.click(Act::Guide(Guide::TryDemo));
        a.until("examples", |a| {
            a.agenda.selected.is_some() && a.agenda.work.is_some()
        });
        assert!(a.settings.samples);
        a.quiet();
        a.capture("02-agenda");
        a.click(Act::Search);
        a.type_in(SEARCH, "完全不匹配的字符@@@");
        assert!(a.agenda.ids.is_empty());
        a.capture("03-search");
        a.click(Act::ClearSearch);
        assert!(!a.agenda.ids.is_empty());
        let selected = a.agenda.ids[0];
        a.click(Act::Pick(selected));
        assert_eq!(a.agenda.selected, Some(selected));
        a.click(Act::Page(Page::Intake));
        a.until("intake", |a| a.nav.page == Page::Intake);
        a.quiet();
        a.capture("04-intake");
        let composer = a.edits.hwnd(COMPOSER) as HWND;
        assert!(!composer.is_null());
        a.click(Act::Compose(Compose::More));
        a.capture("04-menu");
        assert_eq!(a.edits.hwnd(COMPOSER) as HWND, composer);
        assert_eq!(unsafe { IsWindowVisible(composer) }, 0);
        assert!(!a.layout.tab.contains(&Focus::Field(COMPOSER)));
        a.click(Act::Compose(Compose::Fill));
        assert_eq!(a.edits.hwnd(COMPOSER) as HWND, composer);
        assert_ne!(unsafe { IsWindowVisible(composer) }, 0);
        assert_eq!(a.intake.text, easyddl_conversation::INTAKE_EXAMPLE);
        a.type_in(COMPOSER, "这周还有哪些作业？");
        assert_eq!(a.intake.text, "这周还有哪些作业？");
        a.click(Act::Compose(Compose::Send));
        a.until("local answer", |a| {
            a.intake
                .thread
                .as_ref()
                .is_some_and(|t| t.messages.len() >= 2)
        });
        a.quiet();
        a.capture("05-chat");
        a.click(Act::Compose(Compose::Reset));
        a.until("reset", |a| {
            a.intake
                .thread
                .as_ref()
                .is_some_and(|t| t.messages.is_empty())
        });
        a.click(Act::Page(Page::Health));
        a.quiet();
        a.capture("06-sources");
        a.click(Act::Manage);
        a.capture("06-manage");
        assert!(a
            .sources
            .view
            .as_ref()
            .unwrap()
            .controls
            .iter()
            .all(|b| { !matches!(b.action, Source::EnableNotifications) }));
        a.click(Act::Page(Page::Agenda));
        a.click(Act::Settings(Section::General));
        a.quiet();
        a.capture("07-settings");
        a.click(Act::Pref(Pref::ReadingOptions));
        assert!(a.settings.reading_options);
        a.click(Act::Pref(Pref::TextScale(120)));
        assert_eq!(a.theme.style.text, 120);
        a.click(Act::Pref(Pref::InterfaceMotion));
        assert!(!a.theme.style.motion);
        a.click(Act::Pref(Pref::InterfaceMotion));
        assert!(a.theme.style.motion);
        a.click(Act::Pref(Pref::TextScale(100)));
        a.click(Act::Pref(Pref::ReadingOptions));
        assert!(!a.settings.reading_options);
        for (n, sec) in [
            (8, Section::Assistant),
            (9, Section::Sync),
            (10, Section::About),
        ] {
            a.click(Act::Settings(sec));
            assert_eq!(a.settings.section, Some(sec));
            a.quiet();
            a.capture(&format!("{n:02}-settings"));
        }
        a.click(Act::Pref(Pref::Feedback));
        a.type_in(FEEDBACK, "测试内容只在本机输入，不发送。");
        a.capture("10-feedback");
        a.click(Act::Dismiss);
        a.click(Act::Settings(Section::Assistant));
        a.click(Act::Pref(Pref::Prompt));
        a.capture("11-prompt");
        a.click(Act::Dismiss);
        a.click(Act::Pref(Pref::Model));
        a.capture("12-model");
        a.click(Act::Dismiss);
        a.click(Act::Settings(Section::General));
        a.click(Act::Pref(Pref::Theme(2)));
        a.quiet();
        assert!(a.theme.palette.dark());
        a.capture("13-dark-settings");
        a.click(Act::Dismiss);
        a.quiet();
        a.capture("14-dark");
        a.size(564., 664.);
        a.quiet();
        a.capture("15-narrow");
        a.click(Act::Page(Page::Intake));
        a.until("narrow", |a| a.nav.page == Page::Intake);
        a.quiet();
        a.capture("16-narrow-chat");
        a.click(Act::Page(Page::Health));
        a.quiet();
        a.capture("17-narrow-sources");
        a.click(Act::Page(Page::Agenda));
        a.size(1180., 740.);
        a.click(Act::Settings(Section::General));
        a.click(Act::Pref(Pref::Replay));
        a.until("replay", App::guarded);
        a.quiet();
        a.capture("18-first-dark");
        a.click(Act::Guide(Guide::Next));
        assert_eq!(a.welcome.state.step(), Step::DesktopCard);
        a.click(Act::Guide(Guide::Next));
        assert_eq!(a.welcome.state.step(), Step::Done);
        a.click(Act::Guide(Guide::Previous));
        assert_eq!(a.welcome.state.step(), Step::DesktopCard);
        a.welcome.notification_edition = true;
        a.click(Act::Guide(Guide::Next));
        assert_eq!(a.welcome.state.step(), Step::Reminder);
        a.click(Act::Guide(Guide::Next));
        assert_eq!(a.welcome.state.step(), Step::Done);
        a.click(Act::Guide(Guide::Next));
        assert!(!a.guarded());
        a.shutdown();
    })
}

#[test]
fn first_local_intake_preserves_the_instruction_and_only_offers_usable_connections() {
    fn reply(app: &App, label: &str) -> Option<Act> {
        app.intake
            .thread
            .as_ref()?
            .messages
            .last()?
            .buttons
            .iter()
            .find(|button| button.label.starts_with(label))
            .map(|button| Act::Compose(Compose::Reply(button.id)))
    }
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        let mut a = fixture(dir.path());
        a.size(820., 710.);
        a.click(Act::Guide(Guide::Skip));
        a.click(Act::Page(Page::Intake));
        a.until("first example", |a| {
            a.intake.text == easyddl_conversation::INTAKE_EXAMPLE
        });
        assert!(!a.intake.agent());
        a.click(Act::Compose(Compose::Send));
        a.until("rule preview", |a| reply(a, "修改要求").is_some());
        a.quiet();
        let preview = &a
            .intake
            .thread
            .as_ref()
            .unwrap()
            .messages
            .last()
            .unwrap()
            .text;
        assert!(
            preview.contains("24") && preview.contains("2 小时"),
            "{preview}"
        );
        a.capture("27-first-preview");
        a.click(reply(&a, "修改要求").unwrap());
        a.until("editable example", |a| {
            a.intake.text == easyddl_conversation::INTAKE_EXAMPLE
        });
        a.click(Act::Page(Page::Health));
        a.until("sources page", |a| a.nav.page == Page::Health);
        a.click(Act::Page(Page::Intake));
        a.until("example preserved", |a| {
            a.intake.text == easyddl_conversation::INTAKE_EXAMPLE
        });
        a.click(Act::Compose(Compose::Send));
        a.until("new preview", |a| reply(a, "确认应用").is_some());
        a.click(reply(&a, "确认应用").unwrap());
        a.until("onboarding actions", |a| {
            reply(a, "登录国科大在线").is_some()
        });
        a.quiet();
        a.capture("28-connect");
        assert!(reply(&a, "授权通知").is_none());
        for name in ["登录国科大在线", "完整补查微信", "完整补查QQ"] {
            let action = reply(&a, name).expect("source action");
            assert!(a.target(action).is_some(), "{name} should be reachable");
        }
        a.click(Act::Compose(Compose::Reset));
        a.until("new conversation", |a| {
            a.intake
                .thread
                .as_ref()
                .is_some_and(|t| t.messages.is_empty())
        });
        a.shutdown();
    });
}

fn school(dir: &Path) {
    use easyddl_domain::{Evidence, Inbox, Item, Work};
    let now = wall();
    let items = [
        ("计算机组成原理","实验 4 · 单周期 CPU 的设计与实现","在上次实验的基础上，完成单周期处理器的数据通路设计。\n\n1. 绘制数据通路，标注主要控制信号。\n2. 选取三条指令解释执行过程，并附上仿真波形。\n\n请将实验报告和源文件打包提交。",7),
        ("大学英语 IV","Methods and Results","Complete the methods and results sections of your paper.",9),
        ("离散数学","第 8 章 · 图与树","完成教材第 9.1 节的第 10、36、48 题。",21),
        ("基础物理实验","驻波实验报告","使用最小二乘法进行数据拟合。",48),
        ("程序设计基础","第 4 次作业 · 指针与数组","排序，查找和数据合并。",49),
        ("线性代数","习题 6 · 正交变换","举例说明正交变换的几何意义。",92),
        ("大学物理","薄膜干涉与衍射","完成第 4 章习题。",139),
        ("高等数学","多元函数微分法","请完成习题 5.2 的第 1、3、9 题。",840),
    ].into_iter().enumerate().map(|(i,(subject,title,body,h))|{
        let id=(i+1) as i64;
        let link=format!("https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId={}",id+7);
        let due=Some((now/3_600_000+h)*3_600_000);
        Item {
            id, kind:"HOMEWORK".into(), title:title.into(), identity:format!("class-{id}"),
            updated:now, link:link.clone(),due,
            work:Some(Work {prompts:body.into(),deadline:due,..Default::default()}),
            evidence:vec![Evidence{origin:subject.into(),channel:"CHAOXING".into(),link,body:format!("{title}\n{body}"),time:now,key:format!("{id:064x}"),..Default::default()}],
            ..Default::default()
        }
    }).collect();
    easyddl_store::save(
        dir,
        &Inbox {
            items,
            next_id: 9,
            ..Default::default()
        },
    )
    .unwrap();
}
impl App {
    fn editor_ready(&mut self, id: i64) {
        self.until("editor", |a| {
            a.agenda.selected == Some(id)
                && a.agenda
                    .work
                    .as_ref()
                    .and_then(|w| w.view.editor.as_ref())
                    .is_some_and(|e| !e.loading)
                && a.edits.hwnd(answer_field(id)) != 0
        });
    }
}

#[test]
fn submission_confirmation_back_navigation_and_local_recovery() {
    const TEXT: &str = "附上本次作业的解答。";
    let dir = tempfile::tempdir().unwrap();
    school(dir.path());
    let path = dir.path().to_owned();
    gui(move || {
        let mut a = fixture(&path);
        a.size(1280., 830.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);
        a.quiet();
        a.capture("19-assignment");
        a.click(Act::More(1));
        a.capture("20-options");
        a.click(Act::Item(1, EditKind::Remind));
        a.capture("21-remind");
        a.click(Act::Dismiss);
        a.click(Act::Item(1, EditKind::Done(true)));
        a.until("marked", |a| a.agenda.book.item(1).unwrap().done);
        a.click(Act::Undo);
        a.until("restored", |a| !a.agenda.book.item(1).unwrap().done);
        a.click(Act::Pick(1));
        a.editor_ready(1);
        a.quiet();
        a.type_in(answer_field(1), TEXT);
        a.until("dirty answer", |a| {
            a.agenda.work.as_ref().is_some_and(|w| w.dirty)
        });
        a.capture("22-answer");
        let answer = a.edits.hwnd(answer_field(1)) as HWND;
        assert!(!answer.is_null());
        a.click(Act::Work(1, WorkAct::Submit));
        a.until("submission review", |a| {
            a.dialog
                .as_ref()
                .is_some_and(|d| matches!(d.intent, Intent::Submit(1, _)))
        });
        a.capture("23-submit-review");
        assert_eq!(a.edits.hwnd(answer_field(1)) as HWND, answer);
        assert_eq!(unsafe { IsWindowVisible(answer) }, 0);
        a.click(Act::Dismiss);
        assert_eq!(a.edits.hwnd(answer_field(1)) as HWND, answer);
        assert_ne!(unsafe { IsWindowVisible(answer) }, 0);
        a.click(Act::Pick(2));
        a.until("confirm leave", |a| a.dialog.is_some());
        a.capture("24-leave");
        a.click(Act::Dismiss);
        assert_eq!(a.agenda.selected, Some(1));
        a.click(Act::Pick(2));
        a.click(Act::SubmitDialog);
        a.editor_ready(2);
        assert!(a
            .agenda
            .work
            .as_ref()
            .unwrap()
            .view
            .editor
            .as_ref()
            .unwrap()
            .text
            .is_empty());
        a.request(Next::Quit).unwrap();
        a.click(Act::SubmitDialog);
        a.until("quit", |a| a.done);
    });
    let path = dir.path().to_owned();
    gui(move || {
        let mut a = fixture(&path);
        a.size(1280., 830.);
        assert!(!a.agenda.book.item(1).unwrap().submitted);
        a.click(Act::Pick(1));
        a.editor_ready(1);
        assert_eq!(
            a.agenda
                .work
                .as_ref()
                .unwrap()
                .view
                .editor
                .as_ref()
                .unwrap()
                .text,
            TEXT
        );
        a.request(Next::Quit).unwrap();
        a.until("check restored", |a| a.done || a.dialog.is_some());
        if !a.done {
            a.click(Act::SubmitDialog);
        }
        a.until("quit", |a| a.done);
    });
}

#[test]
fn late_task_detail_preserves_modal_input_focus() {
    let dir = tempfile::tempdir().unwrap();
    school(dir.path());
    let path = dir.path().to_owned();
    gui(move || {
        let mut a = fixture(&path);
        a.size(1280., 830.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);
        a.quiet();
        // Replay the real Detail event after opening the dialog but before
        // painting, independent of how fast the writer responds on this host.
        let work = a.agenda.work.take().unwrap();
        a.pending_answer = Some(1);
        a.show(
            Dialog::new("添加事项", "", Intent::Manual, "确定")
                .edit(VALUE, Kind::Line, "内容", "", ""),
        );
        a.receive(Event::Detail(Box::new(work))).unwrap();
        assert_eq!(a.pending_answer, None);
        assert_eq!(a.focus_next, Some((VALUE, false)));
        a.paint();
        assert_eq!(a.edits.focused(), Some(VALUE));

        // With no modal, the ordinary delayed answer still requests focus.
        a.dismiss().unwrap();
        let work = a.agenda.work.take().unwrap();
        a.pending_answer = Some(1);
        a.receive(Event::Detail(Box::new(work))).unwrap();
        assert_eq!(a.focus_next, Some((answer_field(1), false)));
    });
}

#[test]
fn dashboard_event_preserves_header_check_capability_without_duplicate_action() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        let mut a = fixture(dir.path());
        a.size(1100., 760.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.click(Act::Page(Page::Health));
        a.until("sources overview", |app| app.nav.page == Page::Health);
        a.act(Act::Manage).unwrap();

        for (enabled, checking, expected) in
            [(true, false, true), (false, false, false), (true, true, false)]
        {
            let mut d = a.sources.view.as_ref().unwrap().clone();
            d.checking = checking;
            d.rows.clear();
            d.statistics = None;
            d.controls = vec![
                easyddl_sources::Control {
                    label: "检查全部".into(),
                    enabled,
                    action: Source::CheckAll,
                },
                easyddl_sources::Control {
                    label: "登录国科大在线".into(),
                    enabled: true,
                    action: Source::LoginUcas,
                },
            ];
            // Keep the real event and layout order, without sending an actual
            // source command or opening a sign-in session.
            a.receive(Event::Dashboard(d)).unwrap();
            a.paint();
            let head = a.layout.targets.iter().find(|t| t.action == Act::CheckAll).unwrap();
            assert_eq!(head.enabled, expected);
            assert!(!a.layout.targets.iter().any(|t| matches!(t.action, Act::SourceAction(0, 0, _))));
            let login = a.layout.targets.iter().find_map(|t| match t.action {
                Act::SourceAction(0, 1, tag) if t.enabled => Some(tag),
                _ => None,
            }).expect("following setup action keeps its index");
            assert_eq!(a.sources.control(0, 1, login), Some(Source::LoginUcas));
        }
        a.shutdown();
    });
}

#[test]
fn submit_consequence_remains_above_buttons_while_preview_scrolls() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        a.size(1000., 760.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);
        SCALE.set(Some(1.50));
        let ratio = 1.50 / a.window.frame().scale;
        a.size(560. * ratio, 475. * ratio);
        a.receive(Event::SubmitConfirm {
            id: 1,
            revision: 1,
            preview: "作答和附件预览。\n".repeat(90),
        })
        .unwrap();
        a.paint();
        let note = |app: &App| {
            app.layout.elements.iter().find(|e| {
                e.name.contains("确认后发送到课程平台")
            }).expect("visible submission consequence").rect
        };
        let first = note(&a);
        let preview = a.layout.area(POPUP).unwrap();
        assert!(preview.max() > 0.);
        assert!(preview.rect.bottom() <= first.1 + 0.5);
        assert!(first.1 + first.3 < a.target(Act::SubmitDialog).unwrap().rect.y);
        assert!(a.target(Act::Dismiss).is_some());

        a.input.scroll(POPUP).bottom();
        a.dirty = true;
        a.paint();
        assert_eq!(note(&a), first);
        // Exercise cancellation without sending a real assignment.
        a.dismiss().unwrap();
        assert!(a.dialog.is_none());
        SCALE.set(None);
        a.shutdown();
    });
}

#[test]
fn settings_sources_and_submit_expose_distinct_keyboard_actions() {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{VK_ESCAPE, VK_TAB};

    let key = |app: &mut App, key| {
        app.input_event(frame::Event::Key {
            key,
            ctrl: false,
            shift: false,
            repeat: false,
        })
        .unwrap();
        app.paint();
    };
    let name = |app: &App, action| {
        let id = app.target(action).expect("available visible action").id;
        app.layout.elements.iter().find(|element| element.id == id)
            .expect("accessible action node").name.clone()
    };
    gui(move || {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        a.size(1100., 760.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);

        a.act(Act::Settings(Section::General)).unwrap();
        a.paint();
        assert_eq!(name(&a, Act::Dismiss), "关闭设置");
        key(&mut a, VK_TAB);
        assert_eq!(a.input.focus_id(), Some(a.target(Act::Dismiss).unwrap().id));
        key(&mut a, VK_ESCAPE);
        assert!(a.settings.section.is_none());

        a.receive(Event::SubmitConfirm {
            id: 1,
            revision: 1,
            preview: "预览，不发出。".into(),
        })
        .unwrap();
        a.paint();
        assert_eq!(name(&a, Act::SubmitDialog), "确认提交");
        assert!(a.layout.elements.iter().any(|e| e.name == "取消"));
        let confirm = a.target(Act::SubmitDialog).unwrap().id;
        assert!(a.layout.tab.contains(&Focus::Control(confirm)));
        assert!(a.target(Act::Work(1, WorkAct::Submit)).is_none());
        key(&mut a, VK_TAB);
        assert_ne!(a.input.focus_id(), Some(confirm));
        key(&mut a, VK_ESCAPE);
        assert!(a.dialog.is_none());

        a.click(Act::Page(Page::Health));
        a.until("source page", |app| app.nav.page == Page::Health);
        a.size(570., 630.);
        let mut d = a.sources.view.as_ref().unwrap().clone();
        d.statistics = None;
        d.rows = vec![easyddl_sources::Row {
            connection: easyddl_actions::Connection {
                key: "course:UCAS".into(),
                label: "国科大在线".into(),
                configured: true,
                recent_health: easyddl_actions::Health::Attention,
                ..Default::default()
            },
            category: "课程平台".into(),
            detail: String::new(),
            next_check: 0,
            controls: vec![easyddl_sources::Control {
                label: "登录国科大在线".into(),
                enabled: true,
                action: Source::LoginUcas,
            }],
        }];
        a.receive(Event::Dashboard(d)).unwrap();
        a.paint();
        let source = a.layout.targets.iter()
            .find_map(|t| matches!(t.action, Act::Source(_)).then_some(t.action))
            .expect("source item in list");
        a.act(source).unwrap();
        a.paint();
        assert_eq!(name(&a, Act::Sources), "返回来源");
        assert!(a.layout.elements.iter().any(|e| e.name == "登录国科大在线"));
        assert_eq!(
            a.layout.elements.iter().filter(|e| e.name == "需要登录，尚无成功记录").count(),
            1,
        );
        assert!(!a.layout.elements.iter().any(|e| {
            matches!(e.name.as_str(), "需要登录" | "尚无成功记录")
        }));
        key(&mut a, VK_ESCAPE);
        assert!(!a.sources.detail_open);
        a.shutdown();
    });
}

#[test]
fn source_page_scroll_keys_follow_narrow_detail_and_setup() {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{VK_HOME, VK_NEXT};

    let key = |app: &mut App, key| {
        app.input_event(frame::Event::Key {
            key,
            ctrl: false,
            shift: false,
            repeat: false,
        })
        .unwrap();
        app.paint();
    };
    gui(move || {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.click(Act::Page(Page::Health));
        a.until("sources page", |app| app.nav.page == Page::Health);
        a.size(568., 630.);
        let mut d = a.sources.view.as_ref().unwrap().clone();
        d.statistics = None;
        d.notification_ready = true;
        d.notifications = "仅用于离线测试的来源接入说明。\n".repeat(65);
        d.rows = vec![easyddl_sources::Row {
            connection: easyddl_actions::Connection {
                key: "test:keyboard".into(),
                label: "测试来源".into(),
                ..Default::default()
            },
            category: "测试".into(),
            detail: "仅用于离线测试的来源检查详情。\n".repeat(65),
            next_check: 0,
            controls: vec![],
        }];
        a.receive(Event::Dashboard(d)).unwrap();
        a.paint();
        let source = a.layout.targets.iter()
            .find_map(|t| matches!(t.action, Act::Source(_)).then_some(t.action))
            .expect("source row");
        a.act(source).unwrap();
        a.paint();
        assert!(a.sources.narrow && a.sources.detail_open);
        assert!(a.layout.area(SOURCES).is_none());

        for manage in [false, true] {
            if manage {
                a.act(Act::Manage).unwrap();
                a.paint();
            }
            assert!(a.layout.area(CONNECTION).unwrap().max() > 0.);
            assert!(a.input.offset(CONNECTION).abs() < 0.01);
            key(&mut a, VK_NEXT);
            assert!(a.input.offset(CONNECTION) > 0.);
            key(&mut a, VK_HOME);
            assert!(a.input.offset(CONNECTION).abs() < 0.01);
        }
        a.shutdown();
    });
}

#[test]
fn rapid_assignment_picks_share_one_unsaved_gate_and_keep_the_latest_destination() {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::VK_ESCAPE;

    gui(|| {
        const DRAFT: &str = "作答草稿，尚未暂存。";
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        a.size(1100., 760.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);
        a.type_in(answer_field(1), DRAFT);
        a.until("unsaved answer", |app| {
            app.agenda.work.as_ref().is_some_and(|work| work.dirty)
        });

        for cancel in [true, false] {
            // Don't pump the writer between clicks; all three share one gate.
            for id in [2, 3, 4] {
                a.act(Act::Pick(id)).unwrap();
            }
            assert_eq!(a.agenda.selected, Some(1));
            assert_eq!(a.next.and_then(Next::picked_item), Some(4));
            a.until("single unsaved navigation dialog", |app| {
                app.dialog.as_ref().is_some_and(|d| matches!(d.intent, Intent::Leave(_)))
            });
            assert!(a.queue.is_empty());
            let tx = a.dialog.as_ref().unwrap().tx;
            a.act(Act::Pick(5)).unwrap();
            assert_eq!(a.next.and_then(Next::picked_item), Some(4));
            assert_eq!(a.dialog.as_ref().unwrap().tx, tx);

            if cancel {
                a.input_event(frame::Event::Key {
                    key: VK_ESCAPE,
                    ctrl: false,
                    shift: false,
                    repeat: false,
                })
                .unwrap();
                a.paint();
                assert!(a.next.is_none() && a.dialog.is_none());
                assert_eq!(a.agenda.selected, Some(1));
                assert_eq!(a.agenda.answer, DRAFT);
                assert!(a.agenda.work.as_ref().is_some_and(|work| work.dirty));
            } else {
                a.act(Act::SubmitDialog).unwrap(); // confirms leaving, not course submission
                a.editor_ready(4);
                assert!(a.next.is_none() && a.dialog.is_none());
                assert_eq!(a.agenda.selected, Some(4));
            }
        }
        // Leaving item 1 saved its recoverable draft, not an explicit
        // "暂存". The app-wide quit confirmation must still protect it.
        a.request(Next::Quit).unwrap();
        a.until("unsaved draft still requests explicit quit confirmation", |app| {
            app.done
                || app.dialog.as_ref().is_some_and(|d| {
                    matches!(d.intent, Intent::Leave(Leave::Quit))
                })
        });
        assert!(!a.done && !a.closing, "quit must wait for consent");
        let confirm_id = a.target(Act::SubmitDialog).unwrap().id;
        assert!(a.layout.elements.iter().any(|e| e.id == confirm_id && e.name == "退出"));
        a.click(Act::SubmitDialog);
        a.until("quit after synthetic consent", |app| app.done);
    });
}

#[test]
fn repeated_read_source_switch_hide_and_resume() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        a.size(1280., 850.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);
        if a.target(Act::HideCard).is_some() {
            a.click(Act::HideCard);
        }
        for n in 0..20 {
            let id = if n % 2 == 0 { 2 } else { 1 };
            a.click(Act::Pick(id));
            a.editor_ready(id);
            assert!(!a.agenda.work.as_ref().unwrap().view.prompts.is_empty());
            a.click(Act::ToggleEvidence(id));
            assert!(a.agenda.original);
            if n == 0 {
                a.capture("25-evidence");
            }
            a.click(Act::ToggleEvidence(id));
            assert!(!a.agenda.original);
            a.click(Act::Page(Page::Intake));
            a.until("intake", |a| a.nav.page == Page::Intake);
            a.click(Act::Page(Page::Health));
            a.until("sources", |a| a.nav.page == Page::Health);
            a.click(Act::Page(Page::Agenda));
            a.until("agenda", |a| a.nav.page == Page::Agenda);
            a.request(Next::Hide).unwrap();
            a.until("hide", |a| !a.window.visible());
            assert!(!a.done);
            a.restore();
            a.until("visible", |a| a.window.visible());
            a.editor_ready(id);
        }
        a.shutdown();
    });
}

#[test]
fn agenda_search_defers_ime_filter_while_resizing_to_high_dpi_narrow_view() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        SCALE.set(Some(1.25));
        let ratio = 1.25 / a.window.frame().scale;
        a.size(1000. * ratio, 760. * ratio);
        a.click(Act::Search);
        let hwnd = a.edits.hwnd(SEARCH) as HWND;
        assert!(!hwnd.is_null());
        assert_eq!(a.edits.focused(), Some(SEARCH));
        assert_eq!(a.agenda.search.as_deref(), Some(""));
        let initial_ids = a.agenda.ids.clone();
        assert!(!initial_ids.is_empty());

        // Drive the real EDIT subclass without depending on an installed IME
        // or simulating the external candidate window.
        const QUERY: &str = "绝不会匹配的测试词🌊";
        unsafe {
            SendMessageW(hwnd, WM_IME_STARTCOMPOSITION, 0, 0);
        }
        a.type_in(SEARCH, QUERY);
        assert!(a.edits.composing());
        assert_eq!(a.agenda.ids, initial_ids);

        SCALE.set(Some(1.50));
        let ratio = 1.50 / a.window.frame().scale;
        a.size(610. * ratio, 630. * ratio);
        assert!(a.agenda.narrow);
        assert_eq!(a.edits.hwnd(SEARCH) as HWND, hwnd);
        assert_ne!(unsafe { IsWindowVisible(hwnd) }, 0);
        assert_eq!(a.edits.focused(), Some(SEARCH));
        assert!(a.edits.composing());
        assert_eq!(a.agenda.search.as_deref(), Some(""));
        assert_eq!(a.agenda.ids, initial_ids);

        unsafe {
            SendMessageW(hwnd, WM_IME_ENDCOMPOSITION, 0, 0);
        }
        a.until("committed search filters at 150 percent", |app| {
            app.agenda.search.as_deref() == Some(QUERY) && app.agenda.ids.is_empty()
        });
        assert!(!a.edits.composing());
        a.click(Act::ClearSearch);
        assert_eq!(a.agenda.ids, initial_ids);
        SCALE.set(None);
        a.shutdown();
    });
}

#[test]
fn deadline_editor_keeps_draft_and_keyboard_controls_across_dpi_reflow() {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{VK_ESCAPE, VK_TAB};

    gui(|| {
        const DRAFT: &str = "明晚十点";
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);
        let original_deadline = a.agenda.book.item(1).unwrap().local_deadline.clone();

        SCALE.set(Some(1.25));
        let ratio = 1.25 / a.window.frame().scale;
        a.size(980. * ratio, 730. * ratio);
        a.act(Act::Item(1, EditKind::Correct)).unwrap();
        a.paint();
        a.type_in(VALUE, DRAFT);
        let field = a.edits.hwnd(VALUE) as HWND;
        assert!(!field.is_null());
        assert_eq!(a.edits.focused(), Some(VALUE));

        SCALE.set(Some(1.50));
        let ratio = 1.50 / a.window.frame().scale;
        a.size(565. * ratio, 490. * ratio);
        assert_eq!(a.edits.hwnd(VALUE) as HWND, field);
        assert_ne!(unsafe { IsWindowVisible(field) }, 0);
        assert_eq!(a.edits.focused(), Some(VALUE));
        assert_eq!(a.dialog.as_ref().unwrap().value(VALUE), DRAFT);
        let spec = a.layout.edits.iter().find(|edit| edit.id == VALUE).unwrap();
        assert_eq!(spec.label, "新的截止时间");
        assert!(spec.clip.2 >= 140. && spec.clip.3 >= 20.);
        let save = a.target(Act::SubmitDialog).unwrap();
        assert!(spec.clip.1 + spec.clip.3 <= save.rect.y);
        assert!(a.layout.elements.iter().any(|e| e.id == save.id && e.name == "保存"));

        unsafe {
            SendMessageW(field, WM_KEYDOWN, VK_TAB as usize, 1);
        }
        a.pump();
        let cancel = a.input.focus_id().expect("Tab moved to a modal control");
        assert!(a.layout.elements.iter().any(|e| e.id == cancel && e.name == "取消"));
        assert!(a.edits.focus(VALUE, false));
        a.pump();
        unsafe {
            SendMessageW(field, WM_KEYDOWN, VK_ESCAPE as usize, 1);
        }
        a.until("date editor dismissed without saving", |app| app.dialog.is_none());
        assert_eq!(a.agenda.book.item(1).unwrap().local_deadline, original_deadline);
        SCALE.set(None);
        a.shutdown();
    });
}

#[test]
fn fractional_scale_native_edit_and_navigation_do_not_overlap() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        if a.target(Act::HideCard).is_some() {
            a.click(Act::HideCard);
        }
        for (w, h, percent) in [(1280., 820., 100), (1180., 740., 125), (1110., 795., 150)] {
            let factor = percent as f32 / 100.;
            SCALE.set(Some(factor));
            let ratio = factor / a.window.frame().scale;
            a.size(w * ratio, h * ratio);
            a.editor_ready(1);
            a.quiet();
            let attach = a.target(Act::Work(1, WorkAct::Attach)).unwrap().rect;
            let dock = a.target(Act::Page(Page::Health)).unwrap().rect;
            assert!(attach.x > dock.right() || attach.bottom() < dock.y);
            a.input.scroll(READER).bottom();
            a.dirty = true;
            a.until("source link at the end of the reading pane", |a| {
                a.target(Act::ToggleEvidence(1))
                    .is_some_and(|t| t.rect.h >= 30.)
            });
            let first = a.target(Act::Page(Page::Agenda)).unwrap().rect;
            let link = a.target(Act::ToggleEvidence(1)).unwrap().rect;
            // Both ends of the dock expand beyond the outermost icon hit rects.
            assert!(
                link.w >= 56. && link.h >= 20.,
                "unreadable source link at {percent}%: {link:?}"
            );
            assert!(
                link.bottom() < dock.y
                    || link.x >= dock.right() + 20.
                    || link.right() <= first.x - 20.,
                "source link under the dock at {percent}%: {link:?}"
            );
            a.capture(&format!("26-scale-{percent}"));
        }
        SCALE.set(None);
        a.shutdown();
    });
}

#[test]
#[ignore = "30 second interactive frame pacing check on an idle Windows test host"]
fn scroll_frame_times() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        a.size(1180., 740.);
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.editor_ready(1);
        if a.target(Act::HideCard).is_some() {
            a.click(Act::HideCard);
        }
        a.motion = true;
        a.dirty = true;
        a.pump();
        let rect = a.layout.area(AXIS).unwrap().rect;
        let at = frame::Point {
            x: rect.cx(),
            y: rect.bottom() - 12.,
        };
        let mut samples = Vec::new();
        let mut draws = Vec::new();
        let start = Instant::now();
        let mut last = start;
        let mut next = start;
        let mut n = 0;
        let mut previous = PAINTS.get();
        let mut tracked = false;
        let mut before;
        let mut changed_zone = false;
        while start.elapsed().as_secs() < 30 {
            if Instant::now() >= next {
                let ticks = if (n / 8) % 2 == 0 { 1. } else { -1. };
                a.input_event(frame::Event::Wheel {
                    at,
                    ticks,
                    horizontal: false,
                })
                .unwrap();
                changed_zone |= a.layout.zone(at) != Some(AXIS);
                assert_eq!(a.input.wheel_zone(&a.layout, at), Some(AXIS));
                next = Instant::now() + Duration::from_millis(75);
                n += 1;
                before = Instant::now();
                a.pump();
            } else {
                assert!(frame::dispatch());
                before = Instant::now();
                a.process();
            }
            if PAINTS.get() != previous {
                previous = PAINTS.get();
                let now = Instant::now();
                if tracked {
                    samples.push(now.duration_since(last).as_secs_f64() * 1000.);
                    draws.push(now.duration_since(before).as_secs_f64() * 1000.);
                }
                tracked = start.elapsed().as_millis() > 500 && a.layout.animate;
                last = now;
            }
        }
        assert!(
            samples.len() > 100,
            "{} paints for {n} steps",
            samples.len()
        );
        for (label, v) in [("frame", &mut samples), ("render", &mut draws)] {
            v.sort_by(f64::total_cmp);
            let pct = |p: usize| v[(v.len() * p).div_ceil(100) - 1];
            println!(
                "{label} n={} p50={:.2} p95={:.2} p99={:.2} max={:.2} over50={}",
                v.len(),
                pct(50),
                pct(95),
                pct(99),
                pct(100),
                v.iter().filter(|&&x| x > 50.).count()
            );
        }
        if !changed_zone {
            // Let a dense stack settle out of view after scrolling pauses.
            a.input_event(frame::Event::Wheel {
                at,
                ticks: 12.,
                horizontal: false,
            })
            .unwrap();
            a.until("axis leaves pointer", |app| {
                app.layout.zone(at) != Some(AXIS)
            });
            assert_eq!(a.input.wheel_zone(&a.layout, at), Some(AXIS));
        }
        a.shutdown();
    });
}

#[test]
fn reading_options_remain_reachable_and_preserve_palette_at_wide_and_narrow_dpi() {
    use easyddl_appearance::{CustomAppearance, DesktopAppearance, InterfaceStyle, Theme};

    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        DesktopAppearance::Dark.save(dir.path()).unwrap();
        let colors = CustomAppearance::from(easyddl_appearance::DARK);
        let initial = InterfaceStyle {
            colors: Some(colors),
            text: 107,
            spacing: 112,
            width: 660,
            ..InterfaceStyle::default()
        };
        initial.save(dir.path()).unwrap();
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }

        for (w, h, factor, text) in [(980., 760., 1.25, 110), (599., 654., 1.5, 120)] {
            SCALE.set(Some(factor));
            let ratio = factor / a.window.frame().scale;
            a.size(w * ratio, h * ratio);
            a.click(Act::Settings(Section::General));
            assert!(!a.settings.reading_options);
            a.click(Act::Pref(Pref::ReadingOptions));
            assert!(a.settings.reading_options);
            let pick = a.target(Act::Pref(Pref::TextScale(text))).unwrap();
            assert!(pick.rect.w >= 36. && pick.rect.h >= 28., "text preset at {factor}: {:?}", pick.rect);
            assert!(a.layout.tab.contains(&Focus::Control(pick.id)));
            a.click(Act::Pref(Pref::TextScale(text)));
            a.click(Act::Pref(Pref::InterfaceMotion));
            // A write to the selected field must retain the current palette
            // and everything that wasn't touched in this test.
            let changed = Theme::try_read(dir.path(), false).unwrap();
            assert_eq!(changed.mode, DesktopAppearance::Dark);
            assert_eq!(changed.style.colors, Some(colors));
            assert_eq!(changed.style.width, initial.width);
            assert_eq!(changed.style.spacing, initial.spacing);
            assert_eq!(changed.style.text, text);
            assert_ne!(changed.style.motion, factor == 1.25);
            a.capture(&format!("reading-options-scale-{factor}"));
            a.click(Act::Dismiss);
        }
        SCALE.set(None);
        a.shutdown();
    });
}

#[test]
fn shortest_settings_client_keeps_motion_switch_keyboard_reachable() {
    use easyddl_appearance::InterfaceStyle;
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::VK_TAB;

    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        InterfaceStyle { text: 120, ..InterfaceStyle::default() }
            .save(dir.path())
            .unwrap();
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }

        // WM_GETMINMAXINFO uses outer physical dimensions. Subtract the
        // actual HWND nonclient area before converting to logical client size.
        let hwnd = a.window.hwnd() as HWND;
        let mut minimum = MINMAXINFO::default();
        let mut outer = RECT::default();
        let mut client = RECT::default();
        unsafe {
            SendMessageW(hwnd, WM_GETMINMAXINFO, 0, (&mut minimum as *mut MINMAXINFO) as isize);
            assert_ne!(GetWindowRect(hwnd, &mut outer), 0);
            assert_ne!(GetClientRect(hwnd, &mut client), 0);
        }
        let w = minimum.ptMinTrackSize.x - (outer.right - outer.left - client.right);
        let h = minimum.ptMinTrackSize.y - (outer.bottom - outer.top - client.bottom);
        assert!(w > 0 && h > 0);
        let native = a.window.frame().scale;
        SCALE.set(Some(1.50));
        let factor = 1.50 / (native * native);
        a.size(w as f32 * factor, h as f32 * factor);

        a.act(Act::Settings(Section::General)).unwrap();
        a.paint();
        assert!(a.target(Act::Pref(Pref::ReadingOptions)).is_some());
        a.act(Act::Pref(Pref::ReadingOptions)).unwrap();
        a.paint();
        let preset = a.target(Act::Pref(Pref::TextScale(120))).unwrap().id;
        let switch = a.target(Act::Pref(Pref::InterfaceMotion)).unwrap();
        let switch_id = switch.id;
        let pane = a.layout.area(PREFERENCES).unwrap().rect;
        assert!(switch.rect.h >= 36. - 0.01);
        assert!(switch.rect.y >= pane.y && switch.rect.bottom() <= pane.bottom());
        assert!(a.layout.elements.iter().any(|e| {
            e.id == switch_id
                && e.name == "使用界面动画"
                && e.role == Role::Switch(a.theme.style.motion)
        }));

        a.accessible(easyddl_access::Event::Focus(preset)).unwrap();
        a.input_event(frame::Event::Key {
            key: VK_TAB,
            ctrl: false,
            shift: false,
            repeat: false,
        })
        .unwrap();
        a.paint();
        assert_eq!(a.input.focus_id(), Some(switch_id));
        a.dismiss().unwrap();
        SCALE.set(None);
        a.shutdown();
    });
}

#[test]
fn changing_text_size_does_not_hide_the_selected_system_color_mode() {
    use easyddl_appearance::{DesktopAppearance, InterfaceStyle, Theme, DARK, LIGHT};
    use crate::preferences::theme_choice_selected;

    let dir = tempfile::tempdir().unwrap();
    DesktopAppearance::System.save(dir.path()).unwrap();
    InterfaceStyle { text: 120, motion: false, ..InterfaceStyle::default() }
        .save(dir.path())
        .unwrap();
    for (system_dark, palette) in [(false, LIGHT), (true, DARK)] {
        let theme = Theme::try_read(dir.path(), system_dark).unwrap();
        assert_eq!(theme.palette, palette);
        assert!(theme_choice_selected(&theme, DesktopAppearance::System));
        assert!(!theme_choice_selected(&theme, DesktopAppearance::Dark));
    }
}

#[test]
fn tray_card_settings_reopen_without_enabling_card_or_replacing_a_dialog() {
    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        assert!(!a.card.enabled());
        a.window.hide();
        a.tray_event(shell::Event::CardSettings).unwrap();
        a.until("card settings from hidden frame", |a| {
            a.window.visible()
                && a.settings.section == Some(Section::General)
                && a.target(Act::Pref(Pref::Card)).is_some()
        });
        assert!(!a.card.enabled(), "the shortcut must not turn on the card");
        a.show(Dialog::info("测试：保留原弹窗", "不关闭已有弹窗"));
        let tx = a.dialog.as_ref().unwrap().tx;
        a.tray_event(shell::Event::CardSettings).unwrap();
        assert_eq!(a.dialog.as_ref().map(|d| d.tx), Some(tx));
        a.click(Act::Dismiss);
        a.click(Act::Dismiss);
        a.shutdown();
    });
}

#[test]
fn card_close_from_native_window_and_reopen_from_tray_agree_after_theme_refresh() {
    use easyddl_appearance::{CustomAppearance, DesktopAppearance, InterfaceStyle};
    use easyddl_card::DesktopCard;

    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        let native_state = || DesktopCard::new(dir.path(), 0).enabled();
        assert!(!native_state());
        for (w, h, dpi) in [(960., 720., 1.25), (595., 654., 1.5)] {
            SCALE.set(Some(dpi));
            let ratio = dpi / a.window.frame().scale;
            a.size(w * ratio, h * ratio);
            a.tray_event(shell::Event::CardSettings).unwrap();
            a.click(Act::Pref(Pref::Card));
            assert!(a.settings.card && native_state());
            let card = a.card.hwnd() as HWND;
            assert!(!card.is_null());
            assert_ne!(unsafe { IsWindowVisible(card) }, 0);

            // Switch the fixture's saved appearance and deliver the same
            // window messages used by Windows. No global OS settings change.
            DesktopAppearance::System.save(dir.path()).unwrap();
            let palette = CustomAppearance::from(easyddl_appearance::DARK);
            let draft = InterfaceStyle {
                colors: Some(palette),
                text: 113,
                ..InterfaceStyle::default()
            };
            draft.save(dir.path()).unwrap();
            unsafe {
                SendMessageW(a.window.hwnd() as HWND, WM_THEMECHANGED, 0, 0);
                SendMessageW(card, WM_THEMECHANGED, 0, 0);
                SendMessageW(card, WM_DISPLAYCHANGE, 0, 0);
            }
            a.until("custom palette refreshed with card still open", |a| {
                a.theme.style == draft && a.settings.card
            });
            assert_eq!(a.card.hwnd() as HWND, card);
            assert!(native_state());
            assert_eq!(InterfaceStyle::try_read(dir.path()).unwrap(), draft);

            // Exercise the actual card HWND close path, not the app toggle a
            // second time. Its Changed event must update the already-open panel.
            unsafe { SendMessageW(card, WM_CLOSE, 0, 0); }
            a.until("card close reflected in settings and saved flags", |a| {
                !a.settings.card && !a.card.enabled() && a.card.hwnd() == 0
            });
            assert!(!native_state());
            assert_eq!(a.settings.section, Some(Section::General));
            assert!(a.target(Act::Pref(Pref::FindCard)).is_none());

            a.click(Act::Dismiss);
            a.window.hide();
            a.tray_event(shell::Event::CardSettings).unwrap();
            a.until("tray reopens the panel without re-enabling the card", |a| {
                a.window.visible()
                    && a.settings.section == Some(Section::General)
                    && !a.settings.card
            });
            assert_eq!(a.card.hwnd(), 0);
            assert_eq!(InterfaceStyle::try_read(dir.path()).unwrap(), draft);
            a.click(Act::Dismiss);
        }
        SCALE.set(None);
        a.shutdown();
    });
}

#[test]
fn failed_card_close_save_remains_visible_from_tray_after_window_closes() {
    use std::os::windows::fs::OpenOptionsExt;

    gui(|| {
        let dir = tempfile::tempdir().unwrap();
        school(dir.path());
        let mut a = fixture(dir.path());
        if a.guarded() {
            a.click(Act::Guide(Guide::Skip));
        }
        a.tray_event(shell::Event::CardSettings).unwrap();
        a.click(Act::Pref(Pref::Card));
        assert!(a.settings.card);
        a.click(Act::Dismiss);

        // Deny delete sharing without changing permissions or the bytes. The
        // state writer must not bypass this lock with a truncate fallback.
        let path = dir.path().join("desktop-deadlines.properties");
        let before = fs::read(&path).unwrap();
        let lock = fs::OpenOptions::new()
            .read(true)
            .share_mode(1) // FILE_SHARE_READ only
            .open(&path)
            .unwrap();
        unsafe { SendMessageW(a.card.hwnd() as HWND, WM_CLOSE, 0, 0); }
        a.until("failed save still closes the card for this session", |a| {
            !a.card.enabled() && !a.settings.card && a.card.hwnd() == 0
        });
        assert_eq!(fs::read(&path).unwrap(), before);
        drop(lock);
        a.tray_event(shell::Event::CardSettings).unwrap();
        a.until("readable failed-save status remains after native close", |a| {
            a.layout.elements.iter().any(|text| {
                text.name.contains("下次启动时可能再次显示")
                    && text.role == Role::Text
            })
        });
        assert!(a.target(Act::Pref(Pref::FindCard)).is_none());
        assert!(easyddl_card::DesktopCard::new(dir.path(), 0).enabled());

        // Reopen and close after the synthetic lock is gone; the old warning
        // must not survive a successful save or imply the card is still on.
        a.click(Act::Pref(Pref::Card));
        a.click(Act::Pref(Pref::Card));
        assert!(!a.settings.card && a.settings.card_message.is_empty());
        assert!(!easyddl_card::DesktopCard::new(dir.path(), 0).enabled());
        a.click(Act::Dismiss);
        a.shutdown();
    });
}
