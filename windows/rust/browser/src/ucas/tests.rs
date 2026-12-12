use super::*;

fn args(command: &str) -> Vec<String> {
    command
        .split_ascii_whitespace()
        .map(str::to_owned)
        .collect()
}

fn request() -> Request {
    Request {
        login: false,
        humanities: false,
        timetable: true,
    }
}

const TABLES: &str = r#"{"tables":"<table>讲座</table>","title":"课程","login":false}"#;
const LOGIN: &str = r#"{"tables":"","title":"登录","login":false}"#;
const EMPTY: &str = r#"{"tables":"","title":"首页","login":false}"#;

#[test]
fn dispatch_and_arguments_match_the_bridge() {
    assert_eq!(run(&[]), None);
    assert_eq!(run(&args("assignment profile id")), None);
    assert_eq!(run(&args("ucas-lectures")), Some(2));
    assert_eq!(run(&args("ucas-lectures p ask science")), Some(2));
    assert_eq!(run(&args("ucas-lectures p login music")), Some(2));
    assert_eq!(
        run(&args("ucas-lectures p background science both")),
        Some(2)
    );
    assert_eq!(
        run(&args("ucas-lectures p login science list extra")),
        Some(2)
    );
    assert_eq!(
        Request::parse(&args("ucas-lectures p background science")),
        Some(request())
    );
    assert_eq!(
        Request::parse(&args("ucas-lectures p background science schedule")),
        Some(request())
    );
    let interactive = Request::parse(&args("ucas-lectures p login humanities list")).unwrap();
    assert!(interactive.login && interactive.humanities && !interactive.timetable);
    assert_eq!(interactive.entry(), HUMANITIES);
}

#[test]
fn only_selected_school_https_origins_pass() {
    for host in [
        "jwxk.ucas.ac.cn",
        "xkcts.ucas.ac.cn",
        "xkgo.ucas.ac.cn",
        "sep.ucas.ac.cn",
        "sep.ucas.edu.cn",
        "passport.ucas.ac.cn",
        "pass.ucas.ac.cn",
        "passport.escience.cn",
    ] {
        assert!(trusted(&format!("https://{host}/landing")).is_some());
    }
    for bad in [
        "http://jwxk.ucas.ac.cn",
        "https://jwxk.ucas.ac.cn.example.org",
        "https://jwxk.ucas.ac.cn@outside.invalid",
        "https://user@sep.ucas.ac.cn",
        "https://@jwxk.ucas.ac.cn/",
        "https://%6awxk.ucas.ac.cn/",
        "https://ｊwxk.ucas.ac.cn/",
        "https:////jwxk.ucas.ac.cn/",
        " https://jwxk.ucas.ac.cn/",
        "https://xkgo.ucas.ac.cn:80@outside.invalid",
        "https://pass.ucas.ac.cn\\@attacker.invalid",
        "file:///etc/hosts",
        "javascript:alert(0)",
        "https://sep.ucas.ac.cn\n",
        "relative",
        "",
    ] {
        assert!(trusted(bad).is_none(), "{bad}");
    }
}

#[test]
fn retain_selected_host_and_port_drop_query_and_fragment() {
    let landing = trusted("https://xkcts.ucas.ac.cn:8443/main?key=unused#fragment").unwrap();
    let mut state = State::default();
    assert!(
        state.read(request(), &landing, EMPTY)
            == Action::Navigate("https://xkcts.ucas.ac.cn:8443/course/personSchedule".into())
    );
    let schedule = trusted("https://xkcts.ucas.ac.cn:8443/course/personSchedule?sem=1").unwrap();
    assert!(
        state.read(request(), &schedule, TABLES)
            == Action::HideAndNavigate("https://xkcts.ucas.ac.cn:8443/subject/lecture".into())
    );
    let lectures = trusted("https://xkcts.ucas.ac.cn:8443/subject/lecture").unwrap();
    let output = state.read(request(), &lectures, TABLES);
    assert!(
        output
            == Action::Finish(Output::Tables {
                schedule: "<table>讲座</table>".into(),
                lectures: "<table>讲座</table>".into(),
            })
    );
}

#[test]
fn list_only_has_a_blank_schedule_line_and_never_reads_it() {
    let req = Request {
        timetable: false,
        humanities: true,
        ..request()
    };
    let page = trusted("https://xkgo.ucas.ac.cn/subject/humanityLecture").unwrap();
    let mut state = State::default();
    let Action::Finish(output) = state.read(req, &page, TABLES) else {
        panic!()
    };
    let mut bytes = Vec::new();
    output.write(&mut bytes).unwrap();
    let text = String::from_utf8(bytes).unwrap();
    let lines = text.lines().collect::<Vec<_>>();
    assert_eq!(lines.len(), 3);
    assert_eq!(lines[0], "CAMPUS_OK");
    assert_eq!(lines[1], "");
    assert_eq!(
        STANDARD.decode(lines[2]).unwrap(),
        "<table>讲座</table>".as_bytes()
    );
}

#[test]
fn login_and_portal_retries_are_bounded() {
    let mut state = State::default();
    let site = trusted(PORTAL).unwrap();
    assert!(state.read(request(), &site, LOGIN) == Action::Finish(Output::Login));
    let login = Request {
        login: true,
        ..request()
    };
    assert!(state.read(login, &site, LOGIN) == Action::ShowLogin);
    let with_password = r#"{"tables":"<table/>","login":true,"title":""}"#;
    assert!(state.read(login, &site, with_password) == Action::ShowLogin);
    assert!(state.read(request(), &site, TABLES) == Action::Navigate(PORTAL.into()));
    assert!(state.read(request(), &site, TABLES) == Action::Wait);
    assert!(state.portal() == Action::Finish(Output::Unavailable));
    let mut partial = State {
        schedule: Some("<table/>".into()),
        ..State::default()
    };
    assert!(partial.portal() == Action::Finish(Output::Unavailable));
}

#[test]
fn wrong_pages_and_oversized_responses_cannot_publish_tables() {
    let address = trusted("https://jwxk.ucas.ac.cn/subject/lecture").unwrap();
    let mut state = State::default();
    assert!(
        state.read(request(), &address, TABLES) == Action::Navigate(format!("{ORIGIN}{SCHEDULE}"))
    );
    assert!(state.read(request(), &address, TABLES) == Action::Navigate(PORTAL.into()));
    assert!(state.read(request(), &address, TABLES) == Action::Finish(Output::Unavailable));
    let mut state = State::default();
    let req = Request {
        timetable: false,
        ..request()
    };
    assert!(state.read(req, &address, &"x".repeat(1_000_000)) == Action::Navigate(PORTAL.into()));
    assert!(state.read(req, &address, "null") == Action::Finish(Output::Unavailable));
}
