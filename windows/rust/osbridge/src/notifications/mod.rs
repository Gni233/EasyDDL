//! The bridge protocol is deliberately independent of WinRT. Permission
//! changes, replay, ordering, and deduplication can all use synthetic inputs.

mod consent;
mod native;

use base64::{
    alphabet,
    engine::{general_purpose::STANDARD, GeneralPurpose, GeneralPurposeConfig},
    Engine,
};
use std::{
    cmp::{Ordering, Reverse},
    collections::{BTreeSet, HashMap, HashSet},
    io::{self, Read, Write},
    num::IntErrorKind,
};
use windows_sys::Win32::Globalization::{
    CompareStringOrdinal, CSTR_EQUAL, CSTR_GREATER_THAN, CSTR_LESS_THAN,
};

const MAX_PER_SOURCE: usize = 100;
const POLL_MILLIS: u32 = 5500;
const WINDOWS_EPOCH_MILLIS: i64 = 11_644_473_600_000;

type Result<T> = std::result::Result<T, Failure>;

#[derive(Debug)]
enum Failure {
    Usage,
    Cancelled,
    System(&'static str, u32),
}

const FORMAT: Failure = Failure::System("FormatException", 0x80131537);

impl From<io::Error> for Failure {
    fn from(_: io::Error) -> Self {
        Self::System("IOException", 0x80131620)
    }
}

#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
enum Source {
    App,
    Chaoxing,
    Qq,
    Wechat,
}

impl Source {
    fn name(self) -> &'static str {
        match self {
            Self::App => "APP",
            Self::Chaoxing => "CHAOXING",
            Self::Qq => "QQ",
            Self::Wechat => "WECHAT",
        }
    }

    fn identify(app_id: &str, display: &str) -> Option<Self> {
        let application = app_id.to_ascii_lowercase();
        let name = display.trim();
        if name == "微信"
            || name.eq_ignore_ascii_case("Weixin")
            || name.eq_ignore_ascii_case("WeChat")
            || application.contains("tencent.wechat")
            || application.contains("tencent.weixin")
            || application.ends_with("weixin.exe")
            || application.ends_with("wechat.exe")
        {
            Some(Self::Wechat)
        } else if name.eq_ignore_ascii_case("QQ")
            || name.eq_ignore_ascii_case("TIM")
            || application.contains("tencent.mobileqq")
            || application.ends_with("qq.exe")
            || application.ends_with("tim.exe")
        {
            Some(Self::Qq)
        } else if name.contains("学习通")
            || name.contains("超星")
            || application.contains("chaoxing")
        {
            Some(Self::Chaoxing)
        } else {
            None
        }
    }
}

#[derive(Default)]
struct Applications(Vec<Vec<u16>>);

impl Applications {
    fn compare(first: &[u16], second: &[u16]) -> Ordering {
        let order = unsafe {
            CompareStringOrdinal(
                first.as_ptr(),
                first.len() as i32,
                second.as_ptr(),
                second.len() as i32,
                1,
            )
        };
        match order {
            CSTR_EQUAL => Ordering::Equal,
            CSTR_LESS_THAN => Ordering::Less,
            CSTR_GREATER_THAN => Ordering::Greater,
            _ => first.cmp(second),
        }
    }

    fn read(input: &mut impl Read) -> Result<Self> {
        const DECODER: GeneralPurpose = GeneralPurpose::new(
            &alphabet::STANDARD,
            GeneralPurposeConfig::new().with_decode_allow_trailing_bits(true),
        );
        let text = crate::cli::read_text(input)?;
        let mut apps = Self::default();
        for line in text.replace("\r\n", "\n").split_terminator(['\r', '\n']) {
            if line.encode_utf16().count() > 4096 {
                return Err(FORMAT);
            }
            let bytes = DECODER
                .decode(line.replace([' ', '\t'], ""))
                .map_err(|_| FORMAT)?;
            let identity = String::from_utf8_lossy(&bytes);
            if identity.trim().is_empty()
                || identity.encode_utf16().count() > 512
                || identity.chars().any(char::is_control)
            {
                return Err(FORMAT);
            }
            apps.0.push(identity.encode_utf16().collect());
        }
        apps.0
            .sort_unstable_by(|left, right| Self::compare(left, right));
        apps.0
            .dedup_by(|left, right| Self::compare(left, right).is_eq());
        Ok(apps)
    }

    fn contains(&self, identity: &str) -> bool {
        if self.0.is_empty() || identity.is_empty() || identity.encode_utf16().count() > 512 {
            return false;
        }
        let value: Vec<_> = identity.encode_utf16().collect();
        self.0
            .binary_search_by(|app| Self::compare(app, &value))
            .is_ok()
    }
}

enum Scope {
    Watch(Applications),
    Sources(BTreeSet<Source>),
    App(Applications),
}

impl Scope {
    fn accepts_id(&self, id: &str) -> bool {
        !matches!(self, Self::App(apps) if !apps.contains(id))
    }

    fn source(&self, app_id: &str, display: &str) -> Option<Source> {
        let known = Source::identify(app_id, display);
        match self {
            Self::Sources(allowed) => known.filter(|name| allowed.contains(name)),
            Self::App(apps) => (known.is_none() && apps.contains(app_id)).then_some(Source::App),
            Self::Watch(apps) => known.or_else(|| apps.contains(app_id).then_some(Source::App)),
        }
    }
}

struct Request {
    parent: Option<i32>,
    ask: bool,
    retained: bool,
    scope: Scope,
}

impl Request {
    fn parse(args: &[String], input: &mut impl Read) -> Result<Self> {
        let Some((command, fields)) = args.split_first() else {
            return Err(Failure::Usage);
        };
        let scope = match (command.as_str(), fields) {
            ("watch", [pid, mode, extra @ ..])
                if (extra.is_empty() || (extra.len() == 1 && extra[0] == "apps"))
                    && matches!(mode.as_str(), "ask" | "quiet" | "ask-live" | "quiet-live") =>
            {
                let parent = pid
                    .trim()
                    .parse::<i32>()
                    .map_err(|error| match error.kind() {
                        IntErrorKind::PosOverflow | IntErrorKind::NegOverflow => {
                            Failure::System("OverflowException", 0x80131516)
                        }
                        _ => FORMAT,
                    })?;
                let apps = if extra.is_empty() {
                    Applications::default()
                } else {
                    Applications::read(input)?
                };
                return Ok(Self {
                    parent: Some(parent),
                    ask: mode.starts_with("ask"),
                    retained: !mode.ends_with("-live"),
                    scope: Scope::Watch(apps),
                });
            }
            ("notification-snapshot", [sources]) => {
                let mut allowed = BTreeSet::new();
                for name in sources.split(',') {
                    allowed.insert(match name {
                        "QQ" => Source::Qq,
                        "WECHAT" => Source::Wechat,
                        "CHAOXING" => Source::Chaoxing,
                        _ => return Err(Failure::Usage),
                    });
                }
                Scope::Sources(allowed)
            }
            ("notification-app-snapshot", []) => {
                let apps = Applications::read(input)?;
                if apps.0.len() != 1 {
                    return Err(Failure::Usage);
                }
                Scope::App(apps)
            }
            _ => return Err(Failure::Usage),
        };
        Ok(Self {
            parent: None,
            ask: false,
            retained: true,
            scope,
        })
    }
}

struct Toast {
    source: Source,
    ticks: i64,
    app_id: String,
    title: String,
    body: String,
    key: String,
}

fn millis(ticks: i64) -> i64 {
    ticks.div_euclid(10_000) - WINDOWS_EPOCH_MILLIS
}

fn encode(text: &str, length: usize) -> String {
    if text.len() <= length {
        return STANDARD.encode(text);
    }
    // The old protocol bounds a .NET string in UTF-16 code units, which
    // can leave a trailing high surrogate. UTF-8 encoding then emits U+FFFD.
    let units: Vec<_> = text.encode_utf16().take(length).collect();
    STANDARD.encode(String::from_utf16_lossy(&units))
}

impl Toast {
    fn new(
        source: Source,
        app_id: String,
        display: String,
        id: u32,
        ticks: i64,
        texts: Vec<String>,
    ) -> Option<Self> {
        let mut texts = texts.into_iter().filter(|value| !value.trim().is_empty());
        let first = texts.next()?;
        let (title, body) = if let Some(mut body) = texts.next() {
            for text in texts {
                body.push('\n');
                body.push_str(&text);
            }
            (first, body)
        } else {
            (display, first)
        };
        let key = format!("{app_id}:{id}:{}:{body}", millis(ticks));
        Some(Self {
            source,
            ticks,
            app_id,
            title,
            body,
            key,
        })
    }

    fn write(&self, out: &mut impl Write) -> Result<()> {
        let stamp = millis(self.ticks);
        let title = encode(&self.title, 240);
        let body = encode(&self.body, 12_000);
        if self.source == Source::App {
            write!(
                out,
                "APPTOAST\t{stamp}\t{}\t{title}\t{body}\r\n",
                encode(&self.app_id, 512)
            )?;
        } else {
            write!(
                out,
                "TOAST\t{}\t{stamp}\t{title}\t{body}\t{}\r\n",
                self.source.name(),
                encode(&self.key, 12_500)
            )?;
        }
        out.flush()?;
        Ok(())
    }
}

fn status(out: &mut impl Write, code: &str, detail: &str) -> Result<()> {
    write!(out, "STATE\t{code}\t{detail}\r\n")?;
    out.flush()?;
    Ok(())
}

#[derive(Clone, Copy, Eq, PartialEq)]
enum Access {
    Unspecified,
    Denied,
    Allowed,
}

trait Listener {
    fn access(&mut self) -> Result<Access>;
    fn request_access(&mut self) -> Result<Access>;
    fn now_millis(&self) -> i64;
    fn read(&mut self, scope: &Scope) -> Result<Vec<Toast>>;
    fn parent_exited(&mut self, wait_ms: u32) -> Result<bool>;
}

fn snapshot(listener: &mut impl Listener, scope: &Scope, out: &mut impl Write) -> Result<()> {
    let mut rows = listener.read(scope)?;
    rows.sort_by_key(|toast| Reverse(toast.ticks));
    let mut emitted: HashMap<Source, HashSet<(&str, &str)>> = HashMap::new();
    let mut partial = BTreeSet::new();
    for row in &rows {
        if partial.contains(&row.source) {
            continue;
        }
        let sent = emitted.entry(row.source).or_default();
        if !sent.insert((&row.key, &row.title)) {
            continue;
        }
        if sent.len() > MAX_PER_SOURCE {
            partial.insert(row.source);
        } else {
            row.write(out)?;
        }
    }
    if listener.access()? != Access::Allowed {
        return status(out, "DENIED", "");
    }
    let detail = partial
        .into_iter()
        .map(Source::name)
        .collect::<Vec<_>>()
        .join(",");
    status(out, "DONE", &detail)
}

fn watch(
    listener: &mut impl Listener,
    request: &Request,
    connected: i64,
    out: &mut impl Write,
) -> Result<()> {
    let mut current = HashSet::new();
    let mut include_all = request.retained;
    while !listener.parent_exited(0)? {
        if listener.access()? != Access::Allowed {
            return status(out, "DENIED", "");
        }
        let mut rows = listener.read(&request.scope)?;
        rows.sort_by_key(|toast| toast.ticks);
        let mut upcoming = HashSet::new();
        for row in rows {
            if upcoming.insert(row.key.clone())
                && !current.contains(&row.key)
                && (include_all || millis(row.ticks) >= connected)
            {
                row.write(out)?;
            }
        }
        current = upcoming;
        include_all = true;
        if listener.parent_exited(POLL_MILLIS)? {
            break;
        }
    }
    Ok(())
}

fn receive(listener: &mut impl Listener, request: &Request, out: &mut impl Write) -> Result<()> {
    let mut permission = listener.access()?;
    if request.ask && permission == Access::Unspecified {
        permission = listener.request_access()?;
    }
    match permission {
        Access::Denied => return status(out, "DENIED", ""),
        Access::Unspecified => return status(out, "NEEDS_PERMISSION", ""),
        Access::Allowed => {}
    }
    let connected = listener.now_millis();
    status(out, "ALLOWED", "")?;
    if request.parent.is_some() {
        watch(listener, request, connected, out)
    } else {
        snapshot(listener, &request.scope, out)
    }
}

fn serve<L: Listener>(
    args: &[String],
    input: &mut impl Read,
    out: &mut impl Write,
    connect: impl FnOnce(Option<i32>) -> Result<Option<L>>,
) -> i32 {
    let mut interactive = false;
    let result = (|| {
        let request = Request::parse(args, input)?;
        let Some(mut listener) = connect(request.parent)? else {
            return status(out, "NEEDS_PACKAGE", "");
        };
        interactive = request.ask;
        receive(&mut listener, &request, out)
    })();
    match result {
        Ok(()) | Err(Failure::Cancelled) => 0,
        Err(Failure::Usage) => 2,
        Err(Failure::System(kind, code)) => {
            let _ = status(out, "ERROR", &format!("{kind} 0x{code:08X}"));
            // The interactive form reports asynchronous errors via STATE.
            i32::from(!interactive)
        }
    }
}

pub(crate) fn run(args: &[String], input: &mut impl Read, out: &mut impl Write) -> i32 {
    serve(args, input, out, native::Native::connect)
}

#[cfg(test)]
mod tests;
