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
