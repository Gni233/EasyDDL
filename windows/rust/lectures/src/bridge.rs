//! Bounded client for the bundled, on-demand UCAS WebView. No credentials,
//! page content, query terms or course names go on the command line.
use crate::{preview, Page, Preview, Request};
use base64::{engine::general_purpose::STANDARD, Engine};
use chrono::Utc;
use std::{
    io::Read,
    path::Path,
    process::{Child, Command, Stdio},
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

const BRIDGE: &str = "EasyDDLBridge.exe";
const MISSING: &str = "无法启动 EasyDDL Windows 接入组件，请检查安装是否完整。";
const UNAVAILABLE: &str = "暂时没能读到国科大选课系统的讲座页面。";
const TIMEOUT: &str = "国科大选课系统响应超时，请重试。";
const CANCELLED: &str = "已取消本次讲座查询。";
const MAX_RESPONSE: usize = 2_900_000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Outcome {
    LoginRequired,
    Preview(Preview),
}

/// Blocking lookup for a worker thread. First pass false. Only pass true
/// after the user explicitly chooses the school's in-app login action.
pub fn query(directory: &Path, request: &Request, interactive: bool) -> Result<Outcome, String> {
    query_while(directory, request, interactive, || true)
}

/// The conversation owns the lifetime of its child WebView. Returning false
/// stops only that request, including an outstanding interactive login.
pub fn query_while(
    directory: &Path,
    request: &Request,
    interactive: bool,
    active: impl Fn() -> bool,
) -> Result<Outcome, String> {
    let bridge = std::env::current_exe()
        .map_err(|_| MISSING)?
        .with_file_name(BRIDGE);
    run(&bridge, directory, request, interactive, &active)
}

pub fn query_with_bridge(
    bridge: &Path,
    directory: &Path,
    request: &Request,
    interactive: bool,
) -> Result<Outcome, String> {
    run(bridge, directory, request, interactive, &|| true)
}

fn run(
    bridge: &Path,
    directory: &Path,
    request: &Request,
    interactive: bool,
    active: &dyn Fn() -> bool,
) -> Result<Outcome, String> {
    if !active() {
        return Err(CANCELLED.into());
    }
    request.validate()?;
    if !bridge.is_absolute()
        || !bridge
            .file_name()
            .and_then(|name| name.to_str())
            .is_some_and(|name| name.eq_ignore_ascii_case(BRIDGE))
        || !bridge.is_file()
    {
        return Err(MISSING.into());
    }
    let mut command = bridge_command(bridge, directory, request, interactive);
    let timeout = Duration::from_secs(if interactive { 190 } else { 30 });
    let output = exchange(&mut command, timeout, active)?;
    let result = response(&output, request, Utc::now().timestamp_millis())?;
    if active() {
        Ok(result)
    } else {
        Err(CANCELLED.into())
    }
}

fn bridge_command(
    bridge: &Path,
    directory: &Path,
    request: &Request,
    interactive: bool,
) -> Command {
    let mut cmd = Command::new(bridge);
    cmd.arg("ucas-lectures")
        .arg(directory.join("chaoxing-webview"))
        .arg(if interactive { "login" } else { "background" })
        .arg(if request.humanities() {
            "humanities"
        } else {
            "science"
        })
        .arg(if request.check_schedule {
            "schedule"
        } else {
            "list"
        })
        .env("EASYDDL_PARENT_PID", std::process::id().to_string());
    cmd
}

struct Owner(Child);

impl Drop for Owner {
    fn drop(&mut self) {
        if self.0.try_wait().ok().flatten().is_none() {
            let _ = self.0.kill();
            let _ = self.0.wait();
        }
    }
}

fn bounded_read(output: impl Read) -> Result<String, String> {
    let mut bytes = Vec::new();
    output
        .take((MAX_RESPONSE + 1) as u64)
        .read_to_end(&mut bytes)
        .map_err(|_| UNAVAILABLE)?;
    if bytes.len() > MAX_RESPONSE || !bytes.is_ascii() {
        return Err(UNAVAILABLE.into());
    }
    String::from_utf8(bytes).map_err(|_| UNAVAILABLE.into())
}

fn exchange(
    command: &mut Command,
    timeout: Duration,
    active: &dyn Fn() -> bool,
) -> Result<String, String> {
    command
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    let mut child = Owner(command.spawn().map_err(|_| MISSING)?);
    let started = Instant::now();
    let pipe = child.0.stdout.take().ok_or(UNAVAILABLE)?;
    let (tx, rx) = mpsc::sync_channel(1);
    thread::Builder::new()
        .name("easyddl-lecture-read".into())
        .spawn(move || {
            let _ = tx.send(bounded_read(pipe));
        })
        .map_err(|_| UNAVAILABLE)?;
    let remaining = || {
        if !active() {
            return Err(CANCELLED);
        }
        timeout.checked_sub(started.elapsed()).ok_or(TIMEOUT)
    };
    let output = loop {
        match rx.recv_timeout(remaining()?.min(Duration::from_millis(100))) {
            Ok(response) => break response?,
            Err(mpsc::RecvTimeoutError::Disconnected) => return Err(UNAVAILABLE.into()),
            Err(mpsc::RecvTimeoutError::Timeout) => continue,
        }
    };
    // The process may close stdout before shutting down. It still has the
    // original deadline, and any nonzero exit invalidates the entire reply.
    loop {
        remaining()?;
        match child.0.try_wait().map_err(|_| UNAVAILABLE)? {
            Some(code) if code.success() => return Ok(output),
            Some(_) => return Err(UNAVAILABLE.into()),
            None => thread::sleep(Duration::from_millis(10)),
        }
    }
}

fn decode(line: &str) -> Result<String, String> {
    String::from_utf8(STANDARD.decode(line).map_err(|_| UNAVAILABLE)?)
        .map_err(|_| UNAVAILABLE.into())
}

fn response(output: &str, request: &Request, now: i64) -> Result<Outcome, String> {
    let mut lines = output.lines();
    match (lines.next(), lines.next(), lines.next(), lines.next()) {
        (Some("CAMPUS_LOGIN"), None, None, None) => Ok(Outcome::LoginRequired),
        (Some("CAMPUS_OK"), Some(schedule), Some(lectures), None)
            if (request.check_schedule || schedule.is_empty()) && !lectures.is_empty() =>
        {
            let page = Page {
                schedule: decode(schedule)?,
                lectures: decode(lectures)?,
            };
            preview(&page, request, now).map(Outcome::Preview)
        }
        _ => Err(UNAVAILABLE.into()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{local_at, LECTURE_EXAMPLE};

    const LISTING: &str = "<table><tr><th>讲座题目</th><th>时间</th></tr><tr><td>示例</td><td>2026-12-05 09:00–11:00</td></tr></table>";

    #[test]
    fn restricted_command_never_sends_query_terms() {
        let root = Path::new("fixture root");
        let list = local_at("查人文讲座《示例》", 0).unwrap();
        let check = local_at(LECTURE_EXAMPLE, 0).unwrap();
        for (query, interactive, mode, series, scope) in [
            (list, false, "background", "humanities", "list"),
            (check, true, "login", "science", "schedule"),
        ] {
            let command = bridge_command(Path::new(BRIDGE), root, &query, interactive);
            let args: Vec<_> = command.get_args().collect();
            assert_eq!(args.len(), 5);
            assert_eq!(args[0], "ucas-lectures");
            assert_eq!(args[1], root.join("chaoxing-webview"));
            assert_eq!(args[2], mode);
            assert_eq!(args[3], series);
            assert_eq!(args[4], scope);
            assert!(query_with_bridge(Path::new(BRIDGE), root, &query, interactive).is_err());
            assert!(query_with_bridge(
                &std::env::current_exe().unwrap(),
                root,
                &query,
                interactive
            )
            .is_err());
        }
    }

    #[test]
    fn cancelled_turn_never_starts_the_bridge() {
        let query = local_at(LECTURE_EXAMPLE, 0).unwrap();
        assert_eq!(
            query_while(Path::new("fixture"), &query, true, || false).unwrap_err(),
            CANCELLED
        );
    }

    #[test]
    fn exact_wire_format_including_the_blank_schedule_line() {
        let query = local_at("查人文讲座", 0).unwrap();
        let listing = STANDARD.encode(LISTING);
        let ok = format!("CAMPUS_OK\r\n\r\n{listing}\r\n");
        let Outcome::Preview(result) = response(&ok, &query, 0).unwrap() else {
            panic!("expected a completed listing")
        };
        assert!(!result.timetable_available);
        assert_eq!(result.rows[0].title, "示例");
        assert_eq!(
            response("CAMPUS_LOGIN\n", &query, 0).unwrap(),
            Outcome::LoginRequired
        );
        let check = local_at("汇入不撞课的人文讲座", 0).unwrap();
        let invalid_grid = STANDARD.encode("<table></table>");
        let paired = format!("CAMPUS_OK\n{invalid_grid}\n{listing}\n");
        let Outcome::Preview(result) = response(&paired, &check, 0).unwrap() else {
            panic!("expected a completed listing")
        };
        assert_eq!(result.unverified, 1);
        assert!(result.selectable_indices().is_empty());
        assert!(response(&paired, &query, 0).is_err());
    }

    #[test]
    fn malformed_or_large_output_never_reaches_a_preview() {
        let query = local_at("查询人文讲座", 0).unwrap();
        for message in [
            "",
            "CAMPUS_LOGIN\nextra",
            "CAMPUS_UNAVAILABLE\n",
            "CAMPUS_OK\nmissing",
            "CAMPUS_OK\n\nnot-base64",
            "CAMPUS_OK\n\n/w==",
            "CAMPUS_OK\n\nYQ==\nextra",
            "CAMPUS_OK\n\n\n",
        ] {
            assert_eq!(response(message, &query, 0).unwrap_err(), UNAVAILABLE);
        }
        let limit = vec![b'a'; MAX_RESPONSE + 1];
        assert!(bounded_read(&limit[..]).is_err());
        assert!(bounded_read(&limit[..MAX_RESPONSE]).is_ok());
        assert!(bounded_read(&[0xff][..]).is_err());
    }
}
