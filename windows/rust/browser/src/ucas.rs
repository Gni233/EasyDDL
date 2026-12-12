//! UCAS personal timetable and lecture list. The browser extracts only table
//! markup. HTML parsing and the decision to import belong to the parent app.
use crate::{open, Browser, Event, Handler, Navigation, Options};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde::Deserialize;
use std::{
    cell::{Cell, RefCell},
    io::{self, Write},
    rc::Rc,
};
use url::Url;

const ORIGIN: &str = "https://jwxk.ucas.ac.cn";
const SCHEDULE: &str = "/course/personSchedule";
const HUMANITIES: &str = "/subject/humanityLecture";
const SCIENCE: &str = "/subject/lecture";
const PORTAL: &str = "https://sep.ucas.ac.cn/portal/site/226/821";
pub(super) const READ_TABLES: &str = r#"({
    tables: Array.from(document.querySelectorAll('table'), e => e.outerHTML).join(''),
    login: !!document.querySelector('input[type=password],input[name=captcha]'),
    title: document.title
})"#;
pub(super) const SIGNED_IN: &str = r#"!!document.querySelector('table tr td')
    && !document.title.includes('登录')
    && !document.querySelector('input[type=password],input[name=captcha]')"#;

fn selection(site: &Url) -> bool {
    matches!(
        site.host_str(),
        Some("jwxk.ucas.ac.cn" | "xkcts.ucas.ac.cn" | "xkgo.ucas.ac.cn")
    )
}

fn trusted(address: &str) -> Option<Url> {
    // Inspect raw authority as well as the parsed host. Browser URL parsing
    // normalizes encoded names, repeated separators and empty userinfo.
    let (scheme, rest) = address.split_once("://")?;
    let authority = rest.split(['/', '?', '#']).next()?;
    if !scheme.eq_ignore_ascii_case("https")
        || authority.is_empty()
        || !authority.is_ascii()
        || authority.contains(['@', '%'])
        || address
            .chars()
            .any(|ch| ch.is_control() || ch.is_whitespace())
        || address.contains('\\')
    {
        return None;
    }
    let site = Url::parse(address).ok()?;
    if site.scheme() != "https" || !site.username().is_empty() || site.password().is_some() {
        return None;
    }
    (selection(&site)
        || matches!(
            site.host_str(),
            Some(
                "sep.ucas.ac.cn"
                    | "sep.ucas.edu.cn"
                    | "passport.ucas.ac.cn"
                    | "pass.ucas.ac.cn"
                    | "passport.escience.cn"
            )
        ))
    .then_some(site)
}

fn on_site(site: &Url, path: &str) -> String {
    let mut target = site.clone();
    target.set_path(path);
    target.set_query(None);
    target.set_fragment(None);
    target.into()
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Request {
    login: bool,
    humanities: bool,
    timetable: bool,
}

impl Request {
    fn parse(args: &[String]) -> Option<Self> {
        if !(4..=5).contains(&args.len()) || args[1].is_empty() {
            return None;
        }
        Some(Self {
            login: match args[2].as_str() {
                "login" => true,
                "background" => false,
                _ => return None,
            },
            humanities: match args[3].as_str() {
                "humanities" => true,
                "science" => false,
                _ => return None,
            },
            timetable: match args.get(4).map(String::as_str) {
                None | Some("schedule") => true,
                Some("list") => false,
                _ => return None,
            },
        })
    }

    fn path(self) -> &'static str {
        if self.humanities {
            HUMANITIES
        } else {
            SCIENCE
        }
    }
    fn entry(self) -> &'static str {
        if self.timetable {
            SCHEDULE
        } else {
            self.path()
        }
    }
}

#[derive(Deserialize)]
struct Page {
    tables: String,
    login: bool,
    title: String,
}

#[derive(PartialEq, Eq)]
enum Output {
    Login,
    Unavailable,
    Tables { schedule: String, lectures: String },
}
impl Output {
    fn write(&self, output: &mut impl Write) -> io::Result<()> {
        match self {
            Self::Login => writeln!(output, "CAMPUS_LOGIN"),
            Self::Unavailable => writeln!(output, "CAMPUS_UNAVAILABLE"),
            Self::Tables { schedule, lectures } => writeln!(
                output,
                "CAMPUS_OK\n{}\n{}",
                STANDARD.encode(schedule),
                STANDARD.encode(lectures)
            ),
        }?;
        output.flush()
    }
}

#[derive(PartialEq, Eq)]
enum Action {
    Wait,
    ShowLogin,
    Navigate(String),
    HideAndNavigate(String),
    Finish(Output),
}

#[derive(Default)]
struct State {
    tried_portal: bool,
    followed_landing: bool,
    schedule: Option<String>,
}

impl State {
    fn portal(&mut self) -> Action {
        if self.tried_portal || self.schedule.is_some() {
            return Action::Finish(Output::Unavailable);
        }
        self.tried_portal = true;
        Action::Navigate(PORTAL.into())
    }

    fn read(&mut self, request: Request, address: &Url, raw: &str) -> Action {
        // C# measured the JSON limit in UTF-16 code units. Count the same way
        // so Chinese text does not get a smaller budget after migration.
        if raw.encode_utf16().take(1_000_000).count() >= 1_000_000 {
            return self.portal();
        }
        let Ok(page) = serde_json::from_str::<Page>(raw) else {
            return self.portal();
        };
        let empty = page.tables.trim().is_empty();
        if page.login || empty && page.title.contains("登录") {
            return if request.login {
                Action::ShowLogin
            } else {
                Action::Finish(Output::Login)
            };
        }
        if selection(address) {
            if request.timetable && address.path() == SCHEDULE && !empty {
                self.schedule = Some(page.tables);
                return Action::HideAndNavigate(on_site(address, request.path()));
            }
            if address.path() == request.path()
                && (!request.timetable || self.schedule.is_some())
                && !empty
            {
                return Action::Finish(Output::Tables {
                    schedule: self.schedule.take().unwrap_or_default(),
                    lectures: page.tables,
                });
            }
            if address.path() != request.entry()
                && self.schedule.is_none()
                && !self.followed_landing
            {
                self.followed_landing = true;
                return Action::Navigate(on_site(address, request.entry()));
            }
        }
        if self.tried_portal
            && matches!(
                address.host_str(),
                Some("sep.ucas.ac.cn" | "sep.ucas.edu.cn")
            )
        {
            // The portal redirects asynchronously after successful auth.
            return Action::Wait;
        }
        self.portal()
    }
}

#[derive(Clone)]
struct Reader {
    request: Request,
    navigation: Rc<Cell<Option<u64>>>,
    state: Rc<RefCell<State>>,
    outcome: Rc<RefCell<Option<Output>>>,
}

impl Reader {
    fn hide_verified_login(&self, view: Browser, id: u64) {
        if !self.request.login || !view.visible() || self.navigation.get() != Some(id) {
            return;
        }
        let address = view.source();
        let Some(site) = trusted(&address).filter(selection) else {
            return;
        };
        if site.path() != self.request.entry() && site.path() != self.request.path() {
            return;
        }
        // Hide once the signed-in selection document is recognizable. Slow
        // images need not keep login onscreen. Extract the complete tables at
        // NavigationCompleted, preserving the previous bridge's timing.
        let navigation = self.navigation.clone();
        view.clone().spawn(async move {
            let current =
                || view.visible() && navigation.get() == Some(id) && view.source() == address;
            if current() && view.eval(SIGNED_IN).await.as_deref() == Ok("true") && current() {
                view.hide();
                view.dialogs(false);
            }
        });
    }

    fn finish(&self, view: &Browser, outcome: Output) {
        if !view.closed() {
            self.outcome.replace(Some(outcome));
            view.close(0);
        }
    }

    fn apply(&self, view: &Browser, action: Action) {
        if view.closed() {
            return;
        }
        let hide = matches!(action, Action::HideAndNavigate(_));
        match action {
            Action::Wait => {}
            Action::ShowLogin => {
                view.dialogs(true);
                if !view.visible() {
                    view.show();
                }
            }
            Action::Finish(outcome) => self.finish(view, outcome),
            Action::Navigate(address) | Action::HideAndNavigate(address) => {
                if hide {
                    view.hide();
                    view.dialogs(false);
                }
                if trusted(&address).is_none() || view.navigate(&address).is_err() {
                    self.finish(view, Output::Unavailable);
                }
            }
        }
    }

    fn read_page(&self, view: Browser, id: u64) {
        let address = view.source();
        let Some(site) = trusted(&address) else {
            return;
        };
        let reader = self.clone();
        view.clone().spawn(async move {
            if reader.navigation.get() != Some(id) || view.source() != address {
                return;
            }
            let result = view.eval(READ_TABLES).await;
            if view.closed() || reader.navigation.get() != Some(id) || view.source() != address {
                return;
            }
            let action = match result {
                Ok(raw) => reader.state.borrow_mut().read(reader.request, &site, &raw),
                Err(_) => Action::Finish(Output::Unavailable),
            };
            reader.apply(&view, action);
        });
    }
}

impl Handler for Reader {
    fn navigation(&self, _: Browser, navigation: Navigation) -> bool {
        if trusted(&navigation.url).is_none() {
            return false;
        }
        self.navigation.set(Some(navigation.id));
        true
    }

    fn new_window(&self, view: Browser, url: String, _: bool) -> bool {
        if trusted(&url).is_some() {
            let reader = self.clone();
            view.clone().spawn(async move {
                reader.apply(&view, Action::Navigate(url));
            });
        }
        false
    }

    fn event(&self, view: Browser, event: Event) {
        match event {
            Event::Ready => self.apply(
                &view,
                Action::Navigate(format!("{ORIGIN}{}", self.request.entry())),
            ),
            Event::DocumentLoaded(id) => self.hide_verified_login(view, id),
            Event::Completed(done) if self.navigation.get() == Some(done.id) => {
                if done.success {
                    self.read_page(view, done.id);
                } else {
                    let action = self.state.borrow_mut().portal();
                    self.apply(&view, action);
                }
            }
            Event::Timeout | Event::ProcessFailed => self.finish(&view, Output::Unavailable),
            _ => {}
        }
    }
}

/// Dispatch "ucas-lectures profile login|background science|humanities [schedule|list]".
/// None leaves unrelated commands for the other native adapters.
pub fn run(args: &[String]) -> Option<i32> {
    if args.first().map(String::as_str) != Some("ucas-lectures") {
        return None;
    }
    let Some(request) = Request::parse(args) else {
        return Some(2);
    };
    let mut options = Options::new(&args[1]);
    options.title = "EasyDDL · 登录国科大选课系统".into();
    options.size = (920, 670);
    options.visible = false;
    options.dialogs = false;
    options.locked = true;
    options.parent_pid = std::env::var("EASYDDL_PARENT_PID")
        .ok()
        .and_then(|pid| pid.parse().ok())
        .filter(|pid| *pid != 0);
    options.timeout_ms = if request.login { 180_000 } else { 25_000 };
    let reader = Reader {
        request,
        state: Rc::new(RefCell::new(State::default())),
        navigation: Rc::new(Cell::new(None)),
        outcome: Rc::new(RefCell::new(None)),
    };
    let result = open(options, reader.clone());
    let output = reader.outcome.take().unwrap_or(if result.is_err() {
        Output::Unavailable
    } else {
        Output::Login
    });
    let _ = output.write(&mut io::stdout().lock());
    Some(0)
}

#[cfg(test)]
mod tests;
