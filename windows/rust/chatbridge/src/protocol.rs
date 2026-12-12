use base64::{engine::general_purpose::STANDARD, Engine};
use chrono::{NaiveDate, NaiveDateTime};
use std::io::Write;

use crate::{
    dates,
    scope::{Request, Scope},
};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Client {
    Qq,
    Wechat,
}

impl Client {
    pub fn protocol(self) -> &'static str {
        match self {
            Self::Qq => "QQ",
            Self::Wechat => "WECHAT",
        }
    }
    pub fn main_title(self) -> &'static str {
        match self {
            Self::Qq => "QQ",
            Self::Wechat => "微信",
        }
    }
    pub fn search_title(self) -> &'static str {
        match self {
            Self::Qq => "本地搜索",
            Self::Wechat => "搜索聊天记录",
        }
    }
    pub fn exe_matches(self, name: &str) -> bool {
        match self {
            Self::Qq => name.eq_ignore_ascii_case("QQ.exe"),
            Self::Wechat => {
                name.eq_ignore_ascii_case("Weixin.exe") || name.eq_ignore_ascii_case("WeChat.exe")
            }
        }
    }
    pub fn login_labels(self) -> &'static [&'static str] {
        match self {
            Self::Qq => &["自动登录", "扫码登录", "一键登录", "使用密码登录"],
            Self::Wechat => &["进入微信", "切换账号", "扫码登录", "请在手机上确认"],
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Mode {
    Auto,
    Manual,
    Focused,
}

impl Mode {
    pub fn automatic(self) -> bool {
        self != Self::Manual
    }
}

#[derive(Debug)]
pub(crate) struct Term {
    pub text: String,
    pub since: Option<NaiveDate>,
}

#[derive(Debug)]
pub(crate) struct History {
    pub client: Client,
    pub mode: Mode,
    pub today: NaiveDate,
    pub course: String,
    pub scope: Scope,
    pub depth: usize,
    pub terms: Vec<Term>,
}

#[derive(Debug)]
pub(crate) enum Command {
    Open(Client),
    History(History),
    Invalid,
    Malformed(Client),
}

pub(crate) fn utf16_len(text: &str) -> usize {
    text.encode_utf16().count()
}

impl Command {
    /// Both pre-depth and progressive-depth CLI forms remain accepted. Invalid
    /// argument shapes return exit code 2. Malformed dates/scope use *_STATE ERROR.
    pub fn parse(args: &[String]) -> Option<Self> {
        let client = match args.first()?.as_str() {
            "chat-open" => {
                return Some(match args.get(1).map(String::as_str) {
                    Some("QQ") if args.len() == 2 => Self::Open(Client::Qq),
                    Some("WECHAT") if args.len() == 2 => Self::Open(Client::Wechat),
                    _ => Self::Invalid,
                })
            }
            "qq-history" => Client::Qq,
            "wechat-history" => Client::Wechat,
            _ => return None,
        };
        if !(7..=25).contains(&args.len()) {
            return Some(Self::Invalid);
        }
        let mode = match args[1].as_str() {
            "auto" => Mode::Auto,
            "manual" => Mode::Manual,
            "focused" => Mode::Focused,
            _ => return Some(Self::Invalid),
        };
        let extended = if args.len() > 7 && args[6].bytes().all(|b| b.is_ascii_digit()) {
            args[6].parse::<i32>().ok()
        } else {
            None
        };
        let depth = extended.unwrap_or(3);
        let terms = &args[if extended.is_some() { 7 } else { 6 }..];
        if !(3..=12).contains(&depth)
            || !(1..=18).contains(&terms.len())
            || terms.iter().any(|term| {
                !(1..=40).contains(&utf16_len(term)) || term.chars().any(char::is_control)
            })
        {
            return Some(Self::Invalid);
        }
        let Some(today) = dates::iso(&args[2]) else {
            return Some(Self::Malformed(client));
        };
        let Ok(scope) = Scope::parse(&args[5]) else {
            return Some(Self::Malformed(client));
        };
        let starts: Vec<_> = args[3].split(',').collect();
        if starts.len() != 1 && starts.len() != terms.len() {
            return Some(Self::Malformed(client));
        }
        let mut jobs = Vec::with_capacity(terms.len());
        for (i, term) in terms.iter().enumerate() {
            let since = match starts[if starts.len() == 1 { 0 } else { i }] {
                "all" => None,
                text => match dates::iso(text) {
                    Some(day) => Some(day),
                    None => return Some(Self::Malformed(client)),
                },
            };
            jobs.push(Term {
                text: term.to_owned(),
                since,
            });
        }
        Some(Self::History(History {
            client,
            mode,
            today,
            course: args[4].clone(),
            scope,
            depth: depth as usize,
            terms: jobs,
        }))
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum State {
    Busy,
    Focus,
    NotOpen,
    LoginRequired,
    Interrupted,
    OcrUnavailable,
    ClipboardUnavailable,
    GroupScopePending,
    GroupsUnavailable,
    CourseNotFound,
    SearchUnavailable,
    Error,
}

impl State {
    fn code(self) -> &'static str {
        match self {
            Self::Busy => "BUSY",
            Self::Focus => "FOCUS",
            Self::NotOpen => "NOT_OPEN",
            Self::LoginRequired => "LOGIN_REQUIRED",
            Self::Interrupted => "INTERRUPTED",
            Self::OcrUnavailable => "OCR_UNAVAILABLE",
            Self::ClipboardUnavailable => "CLIPBOARD_UNAVAILABLE",
            Self::GroupScopePending => "GROUP_SCOPE_PENDING",
            Self::GroupsUnavailable => "GROUPS_UNAVAILABLE",
            Self::CourseNotFound => "COURSE_NOT_FOUND",
            Self::SearchUnavailable => "SEARCH_UNAVAILABLE",
            Self::Error => "ERROR",
        }
    }
}

pub(crate) type Scan<T = ()> = Result<T, State>;

#[derive(Debug, Default)]
pub(crate) struct Summary {
    pub groups: usize,
    pub candidates: usize,
    pub partial: bool,
    pub wechat_unread_and_unclear: Option<(usize, usize)>,
}

fn encode(text: &str) -> String {
    // The old bridge caps UTF-16 units, not bytes. A split surrogate becomes
    // the same replacement character used by .NET's UTF-8 encoder.
    if text.len() <= 12_000 || utf16_len(text) <= 12_000 {
        STANDARD.encode(text)
    } else {
        STANDARD.encode(String::from_utf16_lossy(
            &text.encode_utf16().take(12_000).collect::<Vec<_>>(),
        ))
    }
}

pub(crate) struct Wire<'a> {
    protocol: &'static str,
    out: &'a mut dyn Write,
}

impl<'a> Wire<'a> {
    pub fn new(client: Client, out: &'a mut dyn Write) -> Self {
        Self {
            protocol: client.protocol(),
            out,
        }
    }

    fn emit(&mut self, record: std::fmt::Arguments<'_>) -> Scan {
        write!(self.out, "{}_{record}\r\n", self.protocol)
            .and_then(|_| self.out.flush())
            .map_err(|_| State::Interrupted)
    }

    pub fn state(&mut self, state: State) -> Scan {
        self.emit(format_args!("STATE\t{}", state.code()))
    }

    pub fn bind(&mut self, request: &Request, title: &str) -> Scan {
        self.emit(format_args!(
            "GROUP\t{}\t{}",
            encode(&request.name),
            encode(title)
        ))
    }

    pub fn ambiguous(&mut self, request: &Request) -> Scan {
        self.emit(format_args!("AMBIGUOUS\t{}", encode(&request.name)))
    }

    pub fn unclear(&mut self, name: &str) -> Scan {
        self.emit(format_args!("ROOM_UNCLEAR\t{}", encode(name)))
    }

    pub fn message(&mut self, title: &str, when: NaiveDateTime, body: &str) -> Scan {
        self.emit(format_args!(
            "MSG\t{}\t{}\t{}",
            encode(title),
            encode(&dates::wire_time(when)),
            encode(body)
        ))
    }

    pub fn coverage(&mut self, originals: usize, unread: usize, unclear: usize) -> Scan {
        self.emit(format_args!("COVERAGE\t{originals}\t{unread}\t{unclear}"))
    }

    pub fn done(&mut self, groups: usize, candidates: usize, partial: bool) -> Scan {
        self.emit(format_args!(
            "DONE\t{groups}\t{candidates}\t{}",
            u8::from(partial)
        ))
    }

    pub fn finish(&mut self, summary: Summary) -> Scan {
        if let Some((unread, unclear)) = summary.wechat_unread_and_unclear {
            self.coverage(summary.candidates, unread, unclear)?;
        }
        self.done(summary.groups, summary.candidates, summary.partial)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(args: &[&str]) -> Option<Command> {
        Command::parse(&args.iter().map(|s| s.to_string()).collect::<Vec<_>>())
    }

    #[test]
    fn protocol_allows_both_plan_versions() {
        assert!(parse(&["other-bridge"]).is_none());
        assert!(matches!(
            parse(&["chat-open", "QQ"]),
            Some(Command::Open(Client::Qq))
        ));
        assert!(matches!(
            parse(&["chat-open", "WECHAT"]),
            Some(Command::Open(Client::Wechat))
        ));
        assert!(matches!(
            parse(&["chat-open", "qq"]),
            Some(Command::Invalid)
        ));
        let Some(Command::History(job)) = parse(&[
            "qq-history",
            "manual",
            "2026-12-12",
            "all",
            "C语言",
            "",
            "作业",
            "实验",
        ]) else {
            panic!()
        };
        assert_eq!(job.depth, 3);
        assert_eq!(job.terms.len(), 2);
        let Some(Command::History(job)) = parse(&[
            "wechat-history",
            "focused",
            "2026-12-12",
            "all,2026-08-12",
            "",
            "",
            "12",
            "资料",
            "作业",
        ]) else {
            panic!()
        };
        assert_eq!(job.mode, Mode::Focused);
        assert_eq!(job.depth, 12);
        assert_eq!(job.terms[0].since, None);
        assert_eq!(job.terms[1].since, dates::iso("2026-08-12"));
        let mut args = vec!["qq-history", "auto", "2026-12-12", "all", "", "", "3"];
        args.extend(["论文"; 18]);
        assert!(matches!(parse(&args), Some(Command::History(_))));
        args.push("too many");
        assert!(matches!(parse(&args), Some(Command::Invalid)));
    }

    #[test]
    fn protocol_rejects_bad_limits_and_distinguishes_input_errors() {
        let mut args = [
            "qq-history",
            "manual",
            "2026-12-12",
            "all",
            "",
            "",
            "3",
            "作业",
        ];
        let too_long = "🎓".repeat(21);
        for (i, value) in [
            (1, "invalid"),
            (6, "2"),
            (6, "13"),
            (7, ""),
            (7, "a\tb"),
            (7, &too_long),
        ] {
            let old = std::mem::replace(&mut args[i], value);
            assert!(matches!(parse(&args), Some(Command::Invalid)));
            args[i] = old;
        }
        for (i, value) in [(2, "2026-02-29"), (3, "all,all"), (3, "all-"), (5, "bad")] {
            let old = std::mem::replace(&mut args[i], value);
            assert!(matches!(parse(&args), Some(Command::Malformed(Client::Qq))));
            args[i] = old;
        }
    }

    #[test]
    fn framed_records_are_utf8_base64_and_flush_errors_cancel() {
        let mut out = Vec::new();
        let mut wire = Wire::new(Client::Wechat, &mut out);
        let day = dates::iso("2026-12-12").unwrap();
        wire.message("测试", day.and_hms_opt(8, 5, 0).unwrap(), "第一行\n第二行")
            .unwrap();
        wire.coverage(1, 2, 3).unwrap();
        wire.done(1, 1, true).unwrap();
        assert_eq!(
            String::from_utf8(out).unwrap(),
            format!(
                "WECHAT_MSG\t{}\t{}\t{}\r\nWECHAT_COVERAGE\t1\t2\t3\r\nWECHAT_DONE\t1\t1\t1\r\n",
                STANDARD.encode("测试"),
                STANDARD.encode("2026-12-12T08:05"),
                STANDARD.encode("第一行\n第二行")
            )
        );
        let text = format!("{}🎓", "安".repeat(11_999));
        let truncated = String::from_utf8(STANDARD.decode(encode(&text)).unwrap()).unwrap();
        assert!(truncated.ends_with('�'));
        assert_eq!(utf16_len(&truncated), 12_000);
        let mut closed: &mut [u8] = &mut [];
        assert_eq!(
            Wire::new(Client::Qq, &mut closed).state(State::Busy),
            Err(State::Interrupted)
        );
    }
}
