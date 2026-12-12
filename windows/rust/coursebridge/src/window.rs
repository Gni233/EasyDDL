mod discovery;
#[cfg(test)]
mod fixtures;
mod reading;
mod session;

use crate::{
    links::WorkLinks,
    navigation::{timed, NavigationState},
    urls::{
        display_address, host, is_campus, is_catalog, is_official, is_sep, is_web_page,
        secure_target, session_page, HOME, UCAS_COURSES, UCAS_LOGIN,
    },
    wire::{self, Goal, Request},
};
use easyddl_browser::{
    Browser, Button, Completed, Download, DownloadAction, Event, Handler, Navigation, Options,
};
use futures_channel::oneshot;
use std::{
    cell::{Cell, RefCell},
    future::Future,
    ops::Deref,
    path::PathBuf,
    rc::Rc,
};

const BACK: u16 = 101;
const COURSE_HOME: u16 = 102;
const LOGIN: u16 = 103;
const RELOAD: u16 = 104;
const CURRENT: u16 = 105;
const SYNC: u16 = 106;
const REMEMBER: u16 = 107;
const BACKGROUND_MS: u32 = 180_000;
const NAVIGATION_MS: u64 = 12_500;

const COURSE_SCRIPT: &str = include_str!("../../../../core/src/main/assets/chaoxing-courses.js");

struct WindowState {
    request: Request,
    links: WorkLinks,
    preference: PathBuf,
    remember: Cell<bool>,
    preference_revision: Cell<u64>,
    authenticated: Cell<bool>,
    waiting_for_login: Cell<bool>,
    background: Cell<bool>,
    navigation: RefCell<NavigationState>,
    last_upgrade: RefCell<Option<String>>,
    session_probe: Cell<Option<u64>>,
    campus_queued: Cell<Option<u64>>,
    catalog_fallback: Cell<bool>,
    study_ready: Cell<bool>,
    syncing: Cell<bool>,
    after_login: Cell<bool>,
    attempts: Cell<u8>,
    pending: Cell<u8>,
    preview_budget: Cell<usize>,
    preview_serial: Cell<u32>,
    preview_reply: RefCell<Option<oneshot::Sender<Vec<String>>>>,
}

/// Each asynchronous continuation runs on the WebView2 STA. Never borrow the
/// navigation state or a reply sender across a WebView call or an await.
#[derive(Clone)]
struct Window(Rc<WindowState>);

impl Deref for Window {
    type Target = WindowState;
    fn deref(&self) -> &Self::Target {
        &self.0
    }
}

pub(super) fn open(request: Request) -> Result<i32, String> {
    let window = Window::new(request);
    easyddl_browser::open(window.options(), window)
}

impl Window {
    fn new(request: Request) -> Self {
        let preference = session::preference_path(&request.profile);
        Self(Rc::new(WindowState {
            remember: Cell::new(session::read_preference(&preference)),
            links: WorkLinks::for_profile(&request.profile),
            preference,
            background: Cell::new(request.background),
            request,
            preference_revision: Cell::new(0),
            authenticated: Cell::new(false),
            waiting_for_login: Cell::new(false),
            navigation: RefCell::new(NavigationState::default()),
            last_upgrade: RefCell::new(None),
            session_probe: Cell::new(None),
            campus_queued: Cell::new(None),
            catalog_fallback: Cell::new(false),
            study_ready: Cell::new(false),
            syncing: Cell::new(false),
            after_login: Cell::new(true),
            attempts: Cell::new(0),
            pending: Cell::new(0),
            preview_budget: Cell::new(wire::PREVIEW_LIMIT),
            preview_serial: Cell::new(0),
            preview_reply: RefCell::new(None),
        }))
    }

    fn options(&self) -> Options {
        let request = &self.request;
        let mut options = Options::new(&request.profile);
        let platform = if request.campus {
            "国科大在线"
        } else {
            "学习通"
        };
        options.title = format!("EasyDDL · {platform}");
        options.size = (1050, 750);
        options.min_size = (640, 440);
        options.visible = !request.background;
        options.parent_pid = Some(request.parent);
        options.stdin = true;
        options.tick_ms = 800;
        options.frames = true;
        options.dialogs = !request.background;
        if request.background {
            options.timeout_ms = BACKGROUND_MS;
            options.locked = true;
            return options;
        }
        options.address = true;
        options.status = Some("正在打开课程平台…".to_owned());
        let mut toolbar = vec![
            Button::new(BACK, "返回"),
            Button::new(COURSE_HOME, platform),
        ];
        if request.campus {
            toolbar.push(Button::new(LOGIN, "SEP 登录"));
        }
        toolbar.push(Button::new(RELOAD, "刷新"));
        if request.goal == Goal::Homework {
            toolbar.push(Button::new(CURRENT, "同步当前作业页"));
        }
        toolbar.push(Button::new(
            SYNC,
            match request.goal {
                Goal::Homework => "同步课程作业",
                Goal::Catalog => "检查课程目录",
                Goal::Review => "核对提交状态",
            },
        ));
        let mut remember = Button::new(REMEMBER, "在此电脑记住登录");
        remember.checked = Some(self.remember.get());
        toolbar.push(remember);
        for button in &mut toolbar {
            button.enabled = false;
        }
        options.toolbar = toolbar;
        options
    }

    fn spawn<F, Fut>(&self, v: &Browser, operation: F)
    where
        F: FnOnce(Self, Browser) -> Fut,
        Fut: Future<Output = ()> + 'static,
    {
        v.spawn(operation(self.clone(), v.clone()));
    }

    fn send(&self, v: &Browser, line: &str) {
        if !v.closed() && !wire::send(line) {
            v.close(0);
        }
    }

    fn finish(&self, v: &Browser, line: &str) {
        self.send(v, line);
        if self.background.get() {
            v.close(0);
        }
    }

    fn study_page(&self, v: &Browser) -> bool {
        let ready = self.navigation.borrow().document().is_some();
        !v.closed() && self.study_ready.get() && ready && is_official(&v.source(), false)
    }

    fn current(&self, v: &Browser, id: u64, source: &str) -> bool {
        let document = self.navigation.borrow().document();
        !v.closed() && document == Some(id) && v.source() == source
    }

    fn starting(&self, v: &Browser, event: &Navigation) -> bool {
        let id = event.id;
        if !self
            .navigation
            .borrow_mut()
            .starting(id, &event.url, event.redirected)
        {
            return false;
        }
        self.study_ready.set(false);
        self.waiting_for_login.set(false);
        self.pending.set(0);
        self.session_probe.set(None);
        self.campus_queued.set(None);
        v.enable(CURRENT, false);
        let secure = secure_target(&event.url);
        let target = secure.as_deref().unwrap_or(&event.url);
        if self.background.get() && !is_official(target, false) {
            self.navigation.borrow_mut().reject(id);
            self.finish(
                v,
                if is_official(target, true) {
                    wire::LOGIN
                } else {
                    wire::NAVIGATION_ERROR
                },
            );
            return false;
        }
        if let Some(destination) = secure {
            if self.last_upgrade.borrow().as_deref() == Some(&destination) {
                self.navigation.borrow_mut().reject(id);
                let name = host(&destination).unwrap_or_default();
                v.status(&format!("无法打开这个网页地址 · {name}（反复返回旧地址）"));
                if self.background.get() {
                    self.finish(v, wire::NAVIGATION_ERROR);
                }
                return false;
            }
            self.last_upgrade.replace(Some(destination.clone()));
            self.navigation.borrow_mut().replace(id, &destination);
            self.spawn(v, move |this, v| async move {
                let current = this.navigation.borrow().can_replace(id, &destination);
                if current && v.navigate(&destination).is_err() {
                    this.navigation.borrow_mut().reject(id);
                    this.finish(&v, wire::NAVIGATION_ERROR);
                }
            });
            return false;
        }
        if !is_web_page(&event.url) {
            self.navigation.borrow_mut().reject(id);
            let name = host(&event.url).unwrap_or_else(|| "未知地址".to_owned());
            v.status(&format!("无法打开这个网页地址 · {name}"));
            return false;
        }
        true
    }

    fn completed(&self, v: &Browser, done: Completed) {
        if !self
            .navigation
            .borrow_mut()
            .completed(done.id, done.success, done.canceled)
        {
            return;
        }
        if done.success {
            self.last_upgrade.take();
        }
        let source = v.source();
        let official = is_official(&source, true);
        let study_address = is_official(&source, false);
        let needs_login = official && (!study_address || done.status == 401);
        let study = done.success && study_address && !needs_login;
        self.study_ready.set(study);
        if !study {
            self.session_probe.set(None);
        }
        v.enable(CURRENT, study && !self.syncing.get());
        if study {
            self.check_session(v, done.id, source);
            if self.syncing.get() {
                return;
            }
            v.status(if self.after_login.get() {
                "正在查找你的课程…"
            } else {
                "课程网页已打开。"
            });
            self.pending.set(2);
        } else if needs_login {
            self.authenticated.set(false);
            self.after_login.set(true);
            self.attempts.set(0);
            v.status("请在当前官方页面登录。");
            self.finish(v, wire::LOGIN);
            if done.success && self.request.campus && !v.closed() && is_sep(&source) {
                self.spawn(v, move |this, v| async move {
                    this.probe_portal(&v, done.id, &source).await;
                });
            }
        } else if !done.success {
            v.status(&format!("网页加载失败 · {}。可刷新重试。", done.error));
            if !self.syncing.get() {
                self.finish(v, wire::NAVIGATION_ERROR);
            }
        } else {
            v.status("网页已打开。");
        }
    }

    fn check_session(&self, v: &Browser, id: u64, source: String) {
        if !self.request.campus
            || self.background.get()
            || !self.after_login.get()
            || self.session_probe.get() == Some(id)
            || !self.navigation.borrow().active(id)
            || !session_page(&source)
        {
            return;
        }
        self.session_probe.set(Some(id));
        self.spawn(v, move |this, v| async move {
            this.probe_session(&v, id, &source).await;
            if this.session_probe.get() == Some(id) {
                this.session_probe.set(None);
            }
        });
    }

    fn entry(&self, v: &Browser, address: &str) {
        if self.syncing.get() {
            return;
        }
        self.after_login.set(true);
        self.attempts.set(0);
        self.last_upgrade.take();
        self.catalog_fallback.set(false);
        if v.navigate(address).is_err() {
            v.status("网页加载失败，可刷新重试。");
            self.finish(v, wire::NAVIGATION_ERROR);
        }
    }

    fn button(&self, v: &Browser, id: u16) {
        match id {
            BACK => {
                let _ = v.back();
            }
            RELOAD => {
                self.last_upgrade.take();
                let _ = v.reload();
            }
            COURSE_HOME => self.entry(
                v,
                if self.request.campus {
                    UCAS_COURSES
                } else {
                    HOME
                },
            ),
            LOGIN if self.request.campus => self.entry(v, UCAS_LOGIN),
            REMEMBER => self.change_preference(v),
            CURRENT if self.request.goal == Goal::Homework && self.study_page(v) => {
                self.start_scan(v, true);
            }
            SYNC if !self.syncing.get() => {
                self.after_login.set(true);
                self.attempts.set(0);
                self.pending.set(1);
                let address = v.source();
                if is_official(&address, false) && !is_catalog(&address) {
                    self.entry(
                        v,
                        if is_campus(&address) {
                            UCAS_COURSES
                        } else {
                            HOME
                        },
                    );
                }
            }
            _ => {}
        }
    }

    fn start_scan(&self, v: &Browser, manual: bool) {
        if self.syncing.replace(true) {
            return;
        }
        v.enable(SYNC, false);
        v.enable(CURRENT, false);
        self.spawn(v, move |this, v| async move {
            if manual {
                if this.manual_scan(&v).await.is_err() && !v.closed() {
                    v.status("扫描中断，等作业页加载后可重试。");
                }
            } else if this.discover(&v).await.is_err() && !v.closed() {
                this.after_login.set(false);
                v.status("课程同步中断，可以重新同步。");
                this.finish(&v, wire::ERROR);
            }
            this.syncing.set(false);
            if !v.closed() {
                v.enable(SYNC, true);
                v.enable(CURRENT, this.study_ready.get());
            }
        });
    }

    fn tick(&self, v: &Browser) {
        let pending = self.pending.get();
        if pending == 0 || self.syncing.get() || !self.after_login.get() || !self.study_ready.get()
        {
            return;
        }
        self.pending.set(pending - 1);
        if pending == 1 {
            self.start_scan(v, false);
        }
    }

    async fn navigate(&self, v: &Browser, destination: &str) -> bool {
        if v.closed() || !is_official(destination, false) {
            return false;
        }
        let source = v.source();
        if self.study_ready.get() && self.navigation.borrow().can_reuse(&source, destination) {
            return true;
        }
        self.last_upgrade.take();
        let (plan, completion) = self.navigation.borrow_mut().plan(destination);
        if v.navigate(destination).is_err() {
            self.navigation.borrow_mut().release(plan, true);
            return false;
        }
        let result = timed(completion, v.delay(NAVIGATION_MS)).await;
        let ready = matches!(result, Some(Ok(true))) && self.navigation.borrow().ready_for(plan);
        self.navigation.borrow_mut().release(plan, result.is_none());
        ready && self.study_page(v)
    }
}

impl Handler for Window {
    fn event(&self, v: Browser, event: Event) {
        match event {
            Event::Ready => {
                for id in [BACK, COURSE_HOME, LOGIN, RELOAD, SYNC, REMEMBER] {
                    v.enable(id, true);
                }
                if v.navigate(&self.request.initial).is_ok() {
                    self.send(&v, wire::READY);
                } else {
                    v.status("无法初始化课程网页，请关闭后重试。");
                    self.finish(&v, wire::ERROR);
                }
            }
            Event::SourceChanged => v.address(&display_address(&v.source())),
            Event::DocumentLoaded(id) => self.check_session(&v, id, v.source()),
            Event::Completed(done) => self.completed(&v, done),
            Event::FrameLoaded
                if self.after_login.get() && !self.syncing.get() && self.pending.get() == 0 =>
            {
                self.pending.set(2)
            }
            Event::Button(id) => self.button(&v, id),
            Event::Tick => self.tick(&v),
            Event::Timeout => self.finish(&v, wire::TIMEOUT),
            Event::ProcessFailed => {
                self.finish(&v, wire::ERROR);
                v.close(0);
            }
            Event::Input(line) => {
                if let Some(reply) = wire::preview_reply(self.preview_serial.get(), &line) {
                    if let Some(sender) = self.preview_reply.take() {
                        let _ = sender.send(reply);
                    }
                }
            }
            _ => {}
        }
    }

    fn navigation(&self, v: Browser, n: Navigation) -> bool {
        self.starting(&v, &n)
    }

    fn frame_navigation(&self, v: Browser, n: Navigation) -> bool {
        !self.follow_portal(&v, &n.url)
    }

    fn new_window(&self, v: Browser, url: String, user: bool) -> bool {
        if self.follow_portal(&v, &url) {
            return false;
        }
        let destination = secure_target(&url).unwrap_or(url);
        if (!self.background.get() || is_official(&destination, true))
            && (user || is_official(&v.source(), true))
            && is_web_page(&destination)
        {
            self.spawn(&v, move |_, v| async move {
                let _ = v.navigate(&destination);
            });
        }
        false
    }

    fn permission(&self, _: Browser) -> bool {
        !self.background.get()
    }

    fn download(&self, _: Browser, _: Download) -> DownloadAction {
        if self.background.get() {
            DownloadAction::Cancel
        } else {
            DownloadAction::Default
        }
    }
}
