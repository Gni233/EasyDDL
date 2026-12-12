//! Hidden WebView2 regression test for the exact bundled JavaScript. The
//! document never leaves about:blank. Synthetic location values are lexical
//! variables, not navigations. All network resources are denied by the host.
use super::{
    reading::{ASSIGNMENTS, PREVIEW_SCRIPT},
    session::PORTAL_SCRIPT,
    COURSE_SCRIPT,
};
use crate::{
    assignments::AssignmentRead,
    catalog::{Catalog, CourseView},
    links::{Routes, WorkLinks},
    now_ms,
    urls::{campus_handoff, UCAS_COURSES, UCAS_LOGIN},
    DETAIL_SCRIPT,
};
use easyddl_browser::{Browser, Event, Handler, Options};
use serde_json::{json, Value};
use std::{cell::RefCell, fs, path::PathBuf, rc::Rc, time::Duration};

const COURSE: &str = "https://mooc.mooc.ucas.edu.cn/mycourse/stu?courseId=C&classId=A";
const LIST: &str = "https://mooc.ucas.edu.cn/work/list?courseId=C&classId=A";
const TASK: &str = "https://mooc.ucas.edu.cn/work/task?courseId=C&classId=A&workId=W";
const DETAIL: &str = "https://mooc.ucas.edu.cn/work/detail?courseId=C&classId=A&workId=W";
const QUESTIONS: &str = r#"<div class="work-detail">
  <div class="infoHead"><p>截止时间：2027-01-15 21:00</p></div>
  <div class="question-stem">请计算一加一。</div>
  <a download="练习.pdf" href="/files/practice.pdf">练习.pdf</a>
</div>"#;

#[derive(Clone)]
struct Fixture {
    directory: PathBuf,
    outcome: Rc<RefCell<Option<Result<(), String>>>>,
}

impl Handler for Fixture {
    fn event(&self, v: Browser, event: Event) {
        match event {
            Event::Ready => {
                let this = self.clone();
                let view = v.clone();
                v.spawn(async move {
                    this.outcome.replace(Some(this.exercise(&view).await));
                    view.close(0);
                });
            }
            Event::Timeout | Event::ProcessFailed => v.close(1),
            _ => {}
        }
    }
}

fn check(condition: bool, message: &str) -> Result<(), String> {
    if condition {
        Ok(())
    } else {
        Err(message.to_owned())
    }
}

async fn dom(v: &Browser, html: &str) -> Result<(), String> {
    let script = format!(
        r#"(() => {{
        document.head.innerHTML = '<meta http-equiv="x-dns-prefetch-control" content="off">';
        document.body.innerHTML = {};
        return true;
    }})()"#,
        json!(html)
    );
    check(
        v.eval(&script).await? == "true",
        "blank fixture DOM unavailable",
    )
}

async fn read(v: &Browser, source: &str, script: &str) -> Result<Value, String> {
    let wrapped = format!(
        "((location) => {{ return ({script}); }})(new URL({}))",
        json!(source)
    );
    let raw = v.eval(&wrapped).await?;
    serde_json::from_str(&raw).map_err(|_| "invalid JavaScript payload".into())
}

impl Fixture {
    async fn exercise(&self, v: &Browser) -> Result<(), String> {
        check(!v.visible(), "fixture must stay hidden")?;
        let source = v.source();
        check(
            source.is_empty() || source == "about:blank",
            "unexpected browser origin",
        )?;
        dom(
            v,
            r#"<div>正在跳转至业务系统</div>
            <a href="http://ecourse.ucas.ac.cn/portal">这里</a>"#,
        )
        .await?;
        let portal = read(v, UCAS_LOGIN, PORTAL_SCRIPT).await?;
        let redirect = portal["address"]
            .as_str()
            .and_then(|address| campus_handoff(UCAS_LOGIN, address));
        check(
            redirect.as_deref() == Some("https://mooc.ucas.edu.cn/portal"),
            "SEP handoff",
        )?;

        let session = COURSE_SCRIPT.replace("__EASYDDL_ACTION__", "session");
        let course_list = COURSE_SCRIPT.replace("__EASYDDL_ACTION__", "list");
        let portal = "https://mooc.ucas.edu.cn/portal";
        dom(v, r#"<a href="/space">个人空间</a><input type="password">"#).await?;
        check(
            read(v, portal, &session).await?.is_null(),
            "login form is not authenticated",
        )?;
        dom(
            v,
            r#"<a href="/space">个人空间</a><a href="/leave">退出登录</a>"#,
        )
        .await?;
        check(
            read(v, portal, &session).await?["state"] == "authenticated",
            "portal sign-in",
        )?;

        dom(
            v,
            &format!(
                r#"
            <p>当前展示的是 2026-2027 秋季学期 的课程</p>
            <select><option>2026-2027 秋季学期</option></select>
            <ul id="courselist"><li><dt>模拟课程</dt><a href="{COURSE}">进入课堂</a></li></ul>
        "#
            ),
        )
        .await?;
        check(
            read(v, UCAS_COURSES, &session).await?["state"] == "authenticated",
            "catalog sign-in",
        )?;
        let list = read(v, UCAS_COURSES, &course_list).await?;
        let first = CourseView::decode(&list.to_string(), "list").ok_or("course list missing")?;
        let mut catalog = Catalog::new(&first);
        catalog.absorb(first, None);
        check(
            catalog.verified()
                && catalog.courses.len() == 1
                && catalog.courses[0].scope.as_deref() == Some("C/A"),
            "current-term class verification",
        )?;

        dom(v, &format!(r#"<nav><a href="{LIST}">作业</a></nav>"#)).await?;
        let work = COURSE_SCRIPT.replace("__EASYDDL_ACTION__", "work");
        check(read(v, COURSE, &work).await?["next"] == LIST, "work tab")?;
        dom(
            v,
            &format!(
                r#"
            <ul><li data="{TASK}&sig=fixture-only" onclick="goTask(this)">
              <div>模拟作业</div><div>未提交</div><div>截止时间：2027-01-15 21:00</div>
              <a href="{DETAIL}">查看</a>
            </li></ul>
            <a href="/work/list?courseId=C&amp;classId=A&amp;page=2">下一页</a>
        "#
            ),
        )
        .await?;
        let page = read(v, LIST, ASSIGNMENTS).await?;
        let flow = AssignmentRead::parse(vec![page.to_string()], "模拟课程", true, false)?
            .ok_or("assignment missing")?;
        check(
            flow.batch.pages.len() == 1
                && flow.batch.pages[0]["rows"][0]["title"] == "模拟作业"
                && !flow.batch.pages[0].to_string().contains("fixture-only")
                && flow.batch.next.as_deref() == Some(&format!("{LIST}&page=2")),
            "assignment read and sanitization",
        )?;
        let links = WorkLinks::new(&self.directory);
        links.save(flow.targets, Routes::new())?;
        let resolved = links.resolve(v, TASK).await.ok_or("signed route missing")?;
        check(
            resolved.address == format!("{TASK}&sig=fixture-only"),
            "signed task resolution",
        )?;

        let approved = flow.batch.approved(&[TASK.to_owned()], 1);
        check(
            approved.len() == 1 && approved[0].url == DETAIL,
            "preview approval",
        )?;
        let fake_fetch = format!(
            r#"(() => {{
            window.fetch = async (url, options) => {{
                if (url !== {} || options.method !== 'GET' || options.redirect !== 'error')
                    throw new Error('unexpected preview request');
                return {{ok:true, url, headers:new Headers({{'Content-Type':'text/html'}}),
                    body:new Blob([{}]).stream()}};
            }};
            return true;
        }})()"#,
            json!(DETAIL),
            json!(QUESTIONS)
        );
        check(
            v.eval(&fake_fetch).await? == "true",
            "preview fixture unavailable",
        )?;
        let preview =
            PREVIEW_SCRIPT.replace("__EASYDDL_PREVIEW_REQUESTS__", &json!(approved).to_string());
        let mut answer = read(v, LIST, &preview).await?;
        for _ in 0..16 {
            if answer.get("results").is_some() {
                break;
            }
            v.delay(100).await;
            answer = read(v, LIST, &preview).await?;
        }
        check(
            answer["results"][0]["work"]["prompts"] == "请计算一加一。",
            "preview extraction",
        )?;

        dom(v, QUESTIONS).await?;
        let summary = read(v, DETAIL, DETAIL_SCRIPT).await?;
        check(
            summary["prompts"] == "请计算一加一。"
                && summary["attachmentsScanned"] == true
                && summary["files"][0]["name"] == "练习.pdf"
                && summary["deadline"] == "2027-01-15 21:00",
            "detail and attachment scan",
        )?;
        check(
            v.source() == source && !v.visible(),
            "offline fixture changed origin",
        )
    }
}

#[test]
#[ignore = "requires WebView2 and an isolated EASYDDL_COURSEBRIDGE_TEST_ROOT"]
fn bundled_scripts_in_hidden_webview() {
    assert!(std::env::var_os("WEBVIEW2_USER_DATA_FOLDER").is_none());
    let root = PathBuf::from(std::env::var_os("EASYDDL_COURSEBRIDGE_TEST_ROOT").unwrap());
    assert!(root.is_absolute());
    fs::create_dir_all(&root).unwrap();
    let root = root.canonicalize().unwrap();
    let directory = root.join(format!(
        "course-script-fixture-{}-{}",
        std::process::id(),
        now_ms()
    ));
    fs::create_dir(&directory).unwrap();
    let fixture = Fixture {
        directory: directory.clone(),
        outcome: Rc::new(RefCell::new(None)),
    };
    let mut options = Options::new(directory.join("profile"));
    options.visible = false;
    options.read_only = true;
    options.locked = true;
    options.dialogs = false;
    options.timeout_ms = 20_000;
    let result = easyddl_browser::open(options, fixture.clone());

    let resolved = directory.canonicalize().unwrap();
    if resolved.parent() == Some(root.as_path()) && resolved == directory && !directory.is_symlink()
    {
        for _ in 0..30 {
            if fs::remove_dir_all(&directory).is_ok() || !directory.exists() {
                break;
            }
            std::thread::sleep(Duration::from_millis(50));
        }
    }
    assert_eq!(result, Ok(0));
    assert_eq!(fixture.outcome.take(), Some(Ok(())));
}
