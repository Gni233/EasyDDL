//! No calls to UserNotificationListener. These fixtures exercise the exact
//! bridge protocol with an injected, finite sequence of synthetic deliveries.

use super::*;
use std::collections::VecDeque;
use Access::{Allowed, Denied, Unspecified};
use Source::{App, Chaoxing, Qq, Wechat};

#[derive(Default)]
struct Fake {
    access: VecDeque<Access>,
    answer: Option<Access>,
    batches: VecDeque<Result<Vec<Toast>>>,
}

impl Fake {
    fn permitted(batches: Vec<Vec<Toast>>) -> Self {
        Self {
            access: vec![Allowed; batches.len() + 1].into(),
            batches: batches.into_iter().map(Ok).collect(),
            answer: None,
        }
    }
}

impl Listener for Fake {
    fn access(&mut self) -> Result<Access> {
        Ok(self
            .access
            .pop_front()
            .expect("unexpected permission check"))
    }

    fn request_access(&mut self) -> Result<Access> {
        Ok(self.answer.take().expect("unexpected permission prompt"))
    }

    fn now_millis(&self) -> i64 {
        100
    }

    fn read(&mut self, scope: &Scope) -> Result<Vec<Toast>> {
        let mut rows = self.batches.pop_front().expect("unexpected read")?;
        rows.retain(|row| {
            scope.accepts_id(&row.app_id)
                && scope.source(&row.app_id, "Fixture") == Some(row.source)
        });
        Ok(rows)
    }

    fn parent_exited(&mut self, delay: u32) -> Result<bool> {
        assert!(matches!(delay, 0 | 5500));
        Ok(self.batches.is_empty())
    }
}

fn args(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| value.to_string()).collect()
}

fn execute(args_in: &[&str], input: &str, fake: Option<Fake>) -> (i32, String) {
    let mut buffer = Vec::new();
    let code = serve(
        &args(args_in),
        &mut input.as_bytes(),
        &mut buffer,
        |parent| {
            assert_eq!(parent, (args_in[0] == "watch").then_some(42));
            Ok(fake)
        },
    );
    (code, String::from_utf8(buffer).unwrap())
}

fn ticks(time: i64) -> i64 {
    (WINDOWS_EPOCH_MILLIS + time) * 10_000
}

fn row(source: Source, time: i64, title: &str) -> Toast {
    let id = match source {
        Qq => "QQ.exe",
        Wechat => "Weixin.exe",
        Chaoxing => "chaoxing",
        App => "Example.App",
    };
    Toast::new(
        source,
        id.into(),
        "Fixture".into(),
        8,
        ticks(time),
        vec![title.into(), "body".into()],
    )
    .unwrap()
}

#[test]
fn malformed_commands_exit_before_any_connection() {
    for (fields, input) in [
        (&["watch", "42", "yes"][..], ""),
        (&["watch", "42", "ask", "extra"], ""),
        (&["watch", "42", "ask", "apps", "other"], ""),
        (&["notification-snapshot", ""], ""),
        (&["notification-snapshot", "QQ,"], ""),
        (&["notification-snapshot", "APP"], ""),
        (&["notification-snapshot", "QQ,wechat"], ""),
        (&["notification-app-snapshot"], ""),
        (&["notification-app-snapshot"], "QQ==\nQg==\n"),
        (&["notification-app-snapshot", "QQ"], ""),
    ] {
        let mut output = Vec::new();
        let code = serve::<Fake>(&args(fields), &mut input.as_bytes(), &mut output, |_| {
            panic!("invalid command attempted to connect")
        });
        assert_eq!(code, 2);
        assert!(output.is_empty());
    }
}

#[test]
fn invalid_identity_or_pid_reports_legacy_error_without_echoing_input() {
    for input in [
        "not-base64".to_string(),
        "\n".into(),
        STANDARD.encode(" \t"),
        STANDARD.encode("example\napp"),
        STANDARD.encode("x".repeat(513)),
        STANDARD.encode("🌱".repeat(257)),
        "A".repeat(4097),
    ] {
        assert_eq!(
            execute(&["notification-app-snapshot"], &input, None),
            (1, "STATE\tERROR\tFormatException 0x80131537\r\n".into()),
        );
    }
    assert_eq!(
        execute(&["watch", "x", "ask"], "", None),
        (1, "STATE\tERROR\tFormatException 0x80131537\r\n".into()),
    );
    assert_eq!(
        execute(&["watch", "2147483648", "quiet"], "", None),
        (1, "STATE\tERROR\tOverflowException 0x80131516\r\n".into()),
    );
}

#[test]
fn package_gate_runs_before_listener_or_prompt() {
    for command in [
        &["watch", " +42 ", "ask"][..],
        &["watch", "42", "quiet-live", "apps"],
        &["notification-snapshot", "QQ,QQ,CHAOXING"],
        &["notification-app-snapshot"],
    ] {
        assert_eq!(
            execute(command, "QQ==\r\nYQ==\r\n", None),
            (0, "STATE\tNEEDS_PACKAGE\t\r\n".into())
        );
    }
}

#[test]
fn access_is_never_requested_by_snapshot_or_quiet_mode_or_after_denial() {
    for (args, current, answer, expected) in [
        (
            &["notification-snapshot", "QQ"][..],
            Unspecified,
            None,
            "NEEDS_PERMISSION",
        ),
        (&["notification-app-snapshot"], Denied, None, "DENIED"),
        (
            &["watch", "42", "quiet"],
            Unspecified,
            None,
            "NEEDS_PERMISSION",
        ),
        (&["watch", "42", "quiet-live"], Denied, None, "DENIED"),
        (&["watch", "42", "ask"], Denied, None, "DENIED"),
        (
            &["watch", "42", "ask-live"],
            Unspecified,
            Some(Denied),
            "DENIED",
        ),
        (
            &["watch", "42", "ask"],
            Unspecified,
            Some(Allowed),
            "ALLOWED",
        ),
        (&["watch", "42", "ask"], Allowed, None, "ALLOWED"),
    ] {
        let fake = Fake {
            access: [current].into(),
            answer,
            ..Fake::default()
        };
        assert_eq!(
            execute(args, "QQ==", Some(fake)),
            (0, format!("STATE\t{expected}\t\r\n"))
        );
    }
}

#[test]
fn application_matching_deduplicates_ordinal_ignore_case_and_preserves_builtin_priority() {
    let encoded = format!(
        "{}\r{}\r\n{}\n",
        STANDARD.encode("Example.App"),
        STANDARD.encode("EXAMPLE.app"),
        STANDARD.encode("软件")
    );
    let apps = Applications::read(&mut encoded.as_bytes()).unwrap();
    assert_eq!(apps.0.len(), 2);
    assert!(apps.contains("软件"));
    assert!(apps.contains("exAmple.App"));
    let scope = Scope::App(apps);
    assert!(scope.accepts_id("软件"));
    assert!(!scope.accepts_id("other"));
    assert_eq!(scope.source("example.app", "QQ"), None);
    assert_eq!(scope.source("example.app", "课程"), Some(App));
    assert_eq!(scope.source("other", "课程"), None);
    let watch = Scope::Watch(Applications::read(&mut encoded.as_bytes()).unwrap());
    assert_eq!(watch.source("other", "微信"), Some(Wechat));
    assert_eq!(watch.source("example.app", "学习通"), Some(Chaoxing));
    assert_eq!(watch.source("example.app", "日历"), Some(App));
    assert_eq!(watch.source("other", "日历"), None);

    for (identity, name, source) in [
        ("Tencent.WeChat_test", "", Wechat),
        ("vendor.tencent.weixin!App", "", Wechat),
        ("SomePath\\WECHAT.EXE", "", Wechat),
        ("other", " weixin ", Wechat),
        ("other", " WeChat ", Wechat),
        ("Tencent.mobileqq", "", Qq),
        ("SomePath\\TIM.exe", "", Qq),
        ("other", "tim", Qq),
        ("other", "超星课程平台", Chaoxing),
        ("Vendor.ChaoXing", "", Chaoxing),
    ] {
        assert_eq!(Source::identify(identity, name), Some(source));
    }
}

#[test]
fn toast_text_extraction_and_encoding_match_utf16_windows_protocol() {
    let make = |text: &[&str]| {
        Toast::new(
            Qq,
            "test".into(),
            "Display".into(),
            12,
            ticks(123),
            args(text),
        )
    };
    assert!(make(&["", " \t", "\u{3000}"]).is_none());
    let single = make(&[" ", "body"]).unwrap();
    assert_eq!(single.title, "Display");
    assert_eq!(single.body, "body");
    let multiple = make(&["标题", "  line  ", "", "第二行"]).unwrap();
    assert_eq!(multiple.title, "标题");
    assert_eq!(multiple.body, "  line  \n第二行");
    assert_eq!(multiple.key, "test:12:123:  line  \n第二行");
    let mut bytes = Vec::new();
    single.write(&mut bytes).unwrap();
    assert_eq!(
        bytes,
        b"TOAST\tQQ\t123\tRGlzcGxheQ==\tYm9keQ==\tdGVzdDoxMjoxMjM6Ym9keQ==\r\n"
    );
    assert_eq!(encode("a🌱b", 2), STANDARD.encode("a\u{fffd}"));
    assert_eq!(encode("a🌱b", 3), STANDARD.encode("a🌱"));
    assert_eq!(millis(ticks(0) - 1), -1);
    assert_eq!(millis(ticks(42) + 9999), 42);
}

#[test]
fn snapshot_descends_to_submillisecond_resolution_and_deduplicates_key_plus_title() {
    let mut latest = row(Qq, 10, "title B");
    latest.ticks += 1;
    let fake = Fake::permitted(vec![vec![
        row(Qq, 10, "title A"),
        row(Qq, 9, "older"),
        latest,
        row(Qq, 10, "title B"),
        row(Wechat, 11, "other source"),
    ]]);
    let (code, output) = execute(&["notification-snapshot", "QQ"], "", Some(fake));
    assert_eq!(code, 0);
    let lines: Vec<_> = output.lines().collect();
    assert_eq!(lines.len(), 5);
    assert_eq!(lines[0], "STATE\tALLOWED\t");
    for (line, expected) in lines[1..4].iter().zip(["title B", "title A", "older"]) {
        assert_eq!(line.split('\t').nth(3).unwrap(), STANDARD.encode(expected));
    }
    assert_eq!(lines[4], "STATE\tDONE\t");
}

#[test]
fn snapshot_caps_each_source_independently_and_marks_only_overflow() {
    let mut rows = Vec::new();
    for moment in 1..=101 {
        rows.push(row(Wechat, moment, "w"));
        rows.push(row(Chaoxing, moment, "c"));
        if moment <= 100 {
            rows.push(row(Qq, moment, "q"));
            rows.push(row(Qq, moment, "q"));
        }
    }
    let (code, output) = execute(
        &["notification-snapshot", "QQ,WECHAT,CHAOXING"],
        "",
        Some(Fake::permitted(vec![rows])),
    );
    assert_eq!(code, 0);
    for source in ["WECHAT", "QQ", "CHAOXING"] {
        assert_eq!(output.matches(&format!("TOAST\t{source}\t")).count(), 100);
    }
    assert!(output.ends_with("STATE\tDONE\tCHAOXING,WECHAT\r\n"));
}

#[test]
fn app_snapshot_only_delivers_requested_non_builtin_app_and_signals_partial() {
    let mut rows: Vec<_> = (1..=101).map(|time| row(App, time, "title")).collect();
    rows.push(row(Wechat, 110, "ignored"));
    let request = format!("{}\r\n", STANDARD.encode("example.app"));
    let (code, output) = execute(
        &["notification-app-snapshot"],
        &request,
        Some(Fake::permitted(vec![rows])),
    );
    assert_eq!(code, 0);
    assert_eq!(output.matches("APPTOAST\t").count(), 100);
    assert_eq!(
        output.lines().nth(1).unwrap(),
        "APPTOAST\t101\tRXhhbXBsZS5BcHA=\tdGl0bGU=\tYm9keQ=="
    );
    assert!(output.ends_with("STATE\tDONE\tAPP\r\n"));
}

#[test]
fn live_watch_suppresses_retained_only_on_first_poll_and_deduplicates_by_key() {
    let fake = Fake::permitted(vec![
        vec![
            row(Qq, 102, "new"),
            row(Qq, 99, "old"),
            row(Qq, 100, "at connection"),
        ],
        vec![
            row(Qq, 99, "changed title"),
            row(Qq, 102, "new"),
            row(Qq, 98, "late"),
        ],
        vec![],
        vec![row(Qq, 99, "returns"), row(Qq, 99, "duplicate")],
    ]);
    let (code, output) = execute(&["watch", "42", "quiet-live"], "", Some(fake));
    assert_eq!(code, 0);
    assert_eq!(output.lines().next(), Some("STATE\tALLOWED\t"));
    let times: Vec<_> = output
        .lines()
        .skip(1)
        .map(|line| line.split('\t').nth(2).unwrap())
        .collect();
    assert_eq!(times, ["100", "102", "98", "99"]);
}

#[test]
fn retained_watch_includes_older_builtins_and_only_requested_app() {
    let fake = Fake::permitted(vec![vec![
        row(App, 3, "app"),
        row(Wechat, 2, "wechat"),
        row(Chaoxing, 1, "course"),
    ]]);
    let (code, output) = execute(
        &["watch", "42", "ask", "apps"],
        &STANDARD.encode("example.app"),
        Some(fake),
    );
    assert_eq!(code, 0);
    let lines: Vec<_> = output.lines().collect();
    assert_eq!(lines.len(), 4);
    assert!(lines[1].starts_with("TOAST\tCHAOXING\t1\t"));
    assert!(lines[2].starts_with("TOAST\tWECHAT\t2\t"));
    assert!(lines[3].starts_with("APPTOAST\t3\t"));
}

#[test]
fn revocation_cancels_snapshot_completion_and_watch_before_reading() {
    let mut fake = Fake::permitted(vec![vec![]]);
    fake.access = [Allowed, Denied].into();
    assert_eq!(
        execute(&["notification-snapshot", "QQ"], "", Some(fake)),
        (0, "STATE\tALLOWED\t\r\nSTATE\tDENIED\t\r\n".into())
    );
    let mut fake = Fake::permitted(vec![vec![row(Qq, 101, "not delivered")]]);
    fake.access = [Allowed, Unspecified].into();
    assert_eq!(
        execute(&["watch", "42", "quiet"], "", Some(fake)),
        (0, "STATE\tALLOWED\t\r\nSTATE\tDENIED\t\r\n".into())
    );
}

#[test]
fn watch_reports_errors_with_distinct_interactive_exit_status() {
    for (mode, code) in [("ask", 0), ("quiet", 1)] {
        let fake = Fake {
            access: [Allowed, Allowed].into(),
            answer: None,
            batches: [Err(Failure::System("COMException", 0x80004005))].into(),
        };
        assert_eq!(
            execute(&["watch", "42", mode], "", Some(fake)),
            (
                code,
                "STATE\tALLOWED\t\r\nSTATE\tERROR\tCOMException 0x80004005\r\n".into()
            )
        );
    }
}
