//! Lifetime boundary for the native Windows client. The writer owns the
//! inbox. This thread owns windows, the last committed view and input only.
mod commands;
mod compose;
mod desktop;
mod edit;
mod events;
mod input;
mod motion;
mod render;
mod settings;
mod sheets;
#[cfg(all(test, not(feature = "isolated-qa")))]
mod walkthrough;

use crate::{
    agenda::Agenda,
    dialogs::{Dialog, Intent, Menu},
    dock::Dock,
    guide::Welcome,
    health::Sources,
    intake::Intake,
    preferences::Preferences,
    view::*,
};
use easyddl_access::Access;
use easyddl_appearance::Step;
use easyddl_card::DesktopCard;
use easyddl_conversation::Context;
use easyddl_edits::Edits;
use easyddl_engine::{
    self as engine, Assignment, Change, Chat, Command, Engine, Event, Leave, Pick, Sync,
};
use easyddl_frame::{self as frame, Window};
use easyddl_model::DesktopModel;
use easyddl_osbridge as os;
use easyddl_reminders::CardRow;
use easyddl_shell::{self as shell, Instance, Tray};
use easyddl_sources::Action as Source;
use easyddl_updates::{self as updates, InstallAction, UpdateSession};
use std::{cell::RefCell, collections::VecDeque, path::PathBuf, rc::Rc, sync::mpsc};

type Result<T = ()> = std::result::Result<T, String>;

pub(crate) fn run() -> Result {
    #[cfg(feature = "isolated-qa")]
    let qa = easyddl_residency::Session::require()?;
    #[cfg(feature = "isolated-qa")]
    let directory = qa.profile().to_owned();
    #[cfg(not(feature = "isolated-qa"))]
    let directory = easyddl_store::data_directory()?;
    let isolated = cfg!(feature = "isolated-qa");
    let args = std::env::args_os()
        .skip(1)
        .filter_map(|a| a.into_string().ok())
        .collect::<Vec<_>>();
    let background = shell::background_requested(&args);
    if !isolated
        && (args.is_empty() || args == ["--background"])
        && updates::forward(&directory, background)
    {
        return Ok(());
    }
    let _apartment = frame::Apartment::init()?;
    let Some(instance) = Instance::acquire(&directory, &args)? else {
        return Ok(());
    };
    let app = App::open(
        directory,
        instance,
        isolated,
        #[cfg(feature = "isolated-qa")]
        qa,
    )?;
    let show = shell::should_show_window(background, app.welcome.state.active(), app.can_hide());
    if show {
        app.window.show();
    }
    app.window.heartbeat(240);
    let host = Rc::new(RefCell::new(app));
    let callback = Rc::downgrade(&host);
    frame::live_resize(move || {
        if let Some(strong) = callback.upgrade() {
            if let Ok(mut app) = strong.try_borrow_mut() {
                app.dirty = true;
                app.paint();
            }
        }
    });
    while frame::dispatch() {
        let mut app = host.borrow_mut();
        if !app.process() {
            break;
        }
    }
    let (fatal, install) = {
        let mut app = host.borrow_mut();
        (app.fatal.take(), app.install.take())
    };
    drop(host);
    if let Some(message) = fatal {
        return Err(message);
    }
    if let Some(action) = install {
        if !isolated {
            action.open()?;
        }
    }
    Ok(())
}

#[derive(Clone, Copy)]
enum Next {
    Hide,
    Quit,
    Route(Page),
    Pick(Option<i64>, bool),
    List,
    Summary,
    Inbox(Act),
    Context(i64),
    Replay,
}
impl Next {
    fn reason(self) -> Leave {
        match self {
            Self::Hide => Leave::Window,
            Self::Quit => Leave::Quit,
            _ => Leave::Selection,
        }
    }
}
struct App {
    dir: PathBuf,
    offline: bool,
    clock: Time,
    dirty: bool,
    done: bool,
    closing: bool,
    fatal: Option<String>,
    next: Option<Next>,
    initial: Option<shell::Event>,
    startup_complete: bool,
    pending_answer: Option<i64>,
    last_minute: i64,
    trim_after: Option<i64>,
    engine: Engine,
    updates: UpdateSession,
    install: Option<InstallAction>,
    model: DesktopModel,
    testing: Option<(u32, mpsc::Receiver<Result>)>,
    welcome: Welcome,
    agenda: Agenda,
    intake: Intake,
    sources: Sources,
    settings: Preferences,
    nav: Navigate,
    dock: Dock,
    queue: VecDeque<Dialog>,
    dialog: Option<Dialog>,
    transaction: u32,
    menu: Option<Menu>,
    toast: Option<Toast>,
    input: Interaction,
    layout: Layout<Act>,
    focus_next: Option<(u32, bool)>,
    paste_selected: bool,
    embedded: Option<Rect>,
    focus_window: bool,
    theme: Theme,
    motion: bool,
    detail_arrival: motion::Arrival,
    card_rows: Vec<CardRow>,
    countdown: String,
    errors: u8,
    // Drop order matters. Revoke UIA and child hooks before destroying HWNDs.
    access: Access,
    edits: Edits,
    canvas: Option<Canvas>,
    card: DesktopCard,
    window: Window,
    tray: Tray,
    instance: Instance,
    #[cfg(feature = "isolated-qa")]
    qa: easyddl_residency::Session,
}

impl App {
    fn open(
        dir: PathBuf,
        mut instance: Instance,
        offline: bool,
        #[cfg(feature = "isolated-qa")] qa: easyddl_residency::Session,
    ) -> Result<Self> {
        let clock = Time::new();
        let existing = dir.join(easyddl_store::INBOX_FILE).is_file();
        let updates = UpdateSession::new(&dir);
        let welcome = Welcome::new(
            &dir,
            existing,
            updates.kind() == updates::Kind::Notifications,
        );
        let dark = !offline && os::system_uses_dark_apps();
        let theme = Theme::read(&dir, dark);
        let motion = offline || os::animations_enabled();
        let tray = if offline {
            Tray::isolated(&instance)?
        } else {
            Tray::new(&instance)?
        };
        let window = Window::new(1180, 740)?;
        let hwnd = window.hwnd();
        tray.set_window_icons(hwnd);
        os::style_caption(
            hwnd,
            theme.palette.dark(),
            theme.palette.paper,
            theme.palette.ink,
        );
        let card = DesktopCard::new(&dir, hwnd);
        if offline && card.pin() {
            return Err("离线测试配置不能附着到桌面。".into());
        }
        let access = Access::new(hwnd)?;
        let edits = Edits::new(hwnd);
        let bridge = std::env::current_exe()
            .map_err(|_| "无法确定安装目录。")?
            .with_file_name("EasyDDLBridge.exe");
        let initial = instance.take_startup()?;
        let engine = Engine::start(
            engine::Config {
                directory: dir.clone(),
                bridge,
                child: window.embedded(),
                offline,
                notification_edition: welcome.notification_edition,
                dark,
            },
            move || frame::wake(hwnd),
        )?;
        let model = DesktopModel::new(&dir);
        Ok(Self {
            dir,
            offline,
            clock,
            dirty: true,
            done: false,
            closing: false,
            fatal: None,
            next: None,
            initial,
            startup_complete: false,
            pending_answer: None,
            last_minute: wall().div_euclid(60000),
            trim_after: None,
            engine,
            updates,
            install: None,
            model,
            testing: None,
            welcome,
            agenda: Agenda::default(),
            intake: Intake::default(),
            sources: Sources::default(),
            settings: Preferences::default(),
            nav: Navigate::default(),
            dock: Dock::default(),
            queue: VecDeque::new(),
            dialog: None,
            transaction: 0,
            menu: None,
            toast: None,
            input: Interaction::default(),
            layout: Layout::default(),
            focus_next: None,
            paste_selected: false,
            embedded: None,
            focus_window: false,
            theme,
            motion,
            detail_arrival: motion::Arrival::default(),
            card_rows: vec![],
            countdown: String::new(),
            errors: 0,
            access,
            edits,
            canvas: None,
            card,
            window,
            tray,
            instance,
            #[cfg(feature = "isolated-qa")]
            qa,
        })
    }
    fn send(&mut self, cmd: Command) {
        if !self.engine.send(cmd) && !self.done {
            self.closing = true;
        }
    }
    fn chat(&mut self, cmd: Chat) {
        self.send(Command::Conversation(cmd));
    }
    fn source(&mut self, cmd: Source) {
        self.send(Command::Source(cmd, None));
    }
    fn work(&mut self, id: i64, cmd: Assignment) {
        self.send(Command::Assignment(id, cmd));
    }
    fn notify(&mut self, s: impl Into<String>) {
        let msg = s.into();
        if !msg.trim().is_empty() {
            self.toast = Some(Toast::new(msg, false, None, self.clock.now()));
            self.dirty = true;
        }
    }
    fn error(&mut self, s: impl Into<String>) {
        let msg = s.into();
        self.dirty = true;
        if msg.trim().is_empty() {
            return;
        }
        self.toast = Some(Toast::new(msg, true, None, self.clock.now()));
    }
    fn attempt(&mut self, f: impl FnOnce(&mut Self) -> Result) {
        if let Err(error) = f(self) {
            self.error(error);
        }
    }
    fn guarded(&self) -> bool {
        self.welcome.state.active() && self.nav.page == Page::Agenda && !self.agenda.read_only
    }
    fn modal(&self) -> bool {
        self.menu.is_some()
            || self.dialog.is_some()
            || self.guarded()
            || self.settings.section.is_some()
    }
    fn can_hide(&self) -> bool {
        self.offline || self.tray.installed()
    }
    fn process(&mut self) -> bool {
        // Native WM_COMMAND and IME commits belong to the old page even
        // when a click or a background update is in the same turn.
        while let Some(e) = self.edits.poll() {
            self.attempt(|a| a.edited(e));
        }
        while let Some(e) = self.access.poll() {
            self.attempt(|a| a.accessible(e));
        }
        while let Some(e) = frame::poll() {
            self.attempt(|a| a.input_event(e));
        }
        while let Some(e) = self.tray.poll_event(&mut self.instance) {
            self.attempt(|a| a.tray_event(e));
        }
        while let Some(e) = self.card.poll_event() {
            self.attempt(|a| a.card_event(e));
        }
        while let Some(e) = self.engine.poll() {
            self.attempt(|a| a.receive(e));
            if self.done {
                return false;
            }
        }
        self.paint();
        !self.done
    }
}
