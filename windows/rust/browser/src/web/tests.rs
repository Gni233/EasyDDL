//! Real WebView2 regression fixtures. Run ignored tests explicitly with
//! EASYDDL_BROWSER_TEST_ROOT set to an isolated, writable scratch directory.
//! Responses are supplied from memory before the first navigation. No account,
//! HTTP server, real school, shared WebView profile or visible window is used.
use super::*;
use crate::{
    open, valid_parent, window, Button, Download, DownloadAction, Event, Navigation, Options,
};
use serde_json::{json, Value};
use std::{
    fs, process, thread,
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use webview2_com::WebResourceRequestedEventHandler;
use windows::{
    core::w,
    Win32::{
        Foundation::HGLOBAL,
        System::Com::{StructuredStorage::CreateStreamOnHGlobal, STREAM_SEEK_SET},
    },
};

const ORIGIN: &str = "https://browser-fixture.invalid/";
const CONTENT: &str = "fixture-only";

#[test]
fn url_guard_excludes_unscoped_cookies_or_file_access() {
    for input in [
        "",
        "/relative",
        "file:///D:/sample",
        "chrome://settings",
        "javascript:void(0)",
        "https://user:pass@example.invalid",
        "https://@example.invalid/",
        "https://%65xample.invalid/",
        "https:////example.invalid/",
        "https://example.invalid/\0x",
    ] {
        assert!(!web_url(input));
    }
    assert!(web_url("http://127.0.0.1:1331/path"));
    assert!(web_url(ORIGIN));
    assert!(!valid_parent(0, process::id()));
    assert!(!valid_parent(1, 0));
}

#[test]
fn invalid_parent_and_profile_fail_before_webview() {
    struct Empty;
    impl Handler for Empty {}
    assert!(open(Options::new(""), Empty).is_err());
    let mut options = Options::new("unused");
    options.parent = Some((0, process::id()));
    assert!(open(options, Empty).is_err());
}

struct Scratch {
    root: PathBuf,
    dir: PathBuf,
}
impl Scratch {
    fn create() -> Self {
        assert!(std::env::var_os("WEBVIEW2_USER_DATA_FOLDER").is_none());
        let root = PathBuf::from(
            std::env::var_os("EASYDDL_BROWSER_TEST_ROOT")
                .expect("set EASYDDL_BROWSER_TEST_ROOT to an empty scratch directory"),
        );
        assert!(root.is_absolute());
        fs::create_dir_all(&root).unwrap();
        let nonce = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = root.join(format!("browser-test-{}-{nonce}", process::id()));
        fs::create_dir(&dir).unwrap();
        Self { root, dir }
    }
}
impl Drop for Scratch {
    fn drop(&mut self) {
        // A WebView child process can briefly retain files after Close.
        if self.dir.parent() != Some(&self.root)
            || !self.dir.is_absolute()
            || !self
                .dir
                .file_name()
                .is_some_and(|s| s.to_string_lossy().starts_with("browser-test-"))
            || self.dir.is_symlink()
        {
            return;
        }
        for _ in 0..30 {
            if fs::remove_dir_all(&self.dir).is_ok() || !self.dir.exists() {
                break;
            }
            thread::sleep(Duration::from_millis(50));
        }
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Mode {
    Media,
    Editor,
    Embed,
}

#[derive(Default)]
struct Seen {
    completed: Cell<usize>,
    dom_id: Cell<Option<u64>>,
    completed_id: Cell<Option<u64>>,
    tick: Cell<usize>,
    frames: Cell<usize>,
    frame_starts: Cell<usize>,
    navigations: Cell<usize>,
    button: Cell<Option<u16>>,
    canceled: Cell<bool>,
    fresh: Cell<bool>,
    message: RefCell<Option<(String, String, Vec<PathBuf>)>>,
    transfer: Cell<Option<(bool, u64)>>,
    error: RefCell<Option<String>>,
}

#[derive(Clone)]
struct Fixture {
    path: PathBuf,
    mode: Mode,
    limit: u64,
    seen: Rc<Seen>,
}

impl Fixture {
    fn new(root: &Scratch, mode: Mode) -> Self {
        Self {
            path: root.dir.clone(),
            mode,
            limit: CONTENT.len() as u64,
            seen: Rc::new(Seen::default()),
        }
    }

    fn options(&self) -> Options {
        let mut options = Options::new(self.path.join("profile"));
        options.visible = false;
        options.dialogs = false;
        options.read_only = self.mode == Mode::Media;
        options.locked = self.mode == Mode::Media;
        options.messages = self.mode == Mode::Editor;
        options.frames = true;
        options.tick_ms = 10;
        options.timeout_ms = 20_000;
        options.parent_pid = Some(process::id());
        if self.mode == Mode::Editor {
            let mut check = Button::new(2, "记住登录");
            check.checked = Some(true);
            options.toolbar = vec![Button::new(1, "返回"), check];
            options.status = Some("正在打开…".into());
            options.address = true;
        }
        options
    }

    fn run(&self, options: Options) {
        let result = open(options, self.clone());
        assert_eq!(self.seen.error.borrow().as_deref(), None);
        assert_eq!(result, Ok(0));
    }

    fn serve(&self, view: &Browser) -> Result<(), String> {
        let page = view.page()?;
        let mut token = 0;
        let env = page.environment.clone();
        let seen = self.seen.clone();
        unsafe {
            page.web.add_WebResourceRequested(
                &WebResourceRequestedEventHandler::create(Box::new(move |_, args| {
                    let Some(args) = args else { return Ok(()); };
                    if args.Response().is_ok() { return Ok(()); }
                    let request = args.Request()?;
                    let url = string(|out| request.Uri(out))?;
                    let route = url.strip_prefix(ORIGIN).unwrap_or("unknown");
                    let headers = request.Headers()?;
                    if string(|out| headers.GetHeader(w!("Cache-Control"), out))
                        .is_ok_and(|value| value.contains("no-cache")) {
                        seen.fresh.set(true);
                    }
                    let (body, kind) = match route {
                        "" => (r#"<!doctype html><title>Root</title>
                            <input type=file><iframe src="/frame"></iframe>
                            <a id="download" href="/download" download="fixture.bin">save</a>"#, "text/html"),
                        "frame" => (r#"<!doctype html><title>Frame</title><iframe src="/leaf"></iframe>"#, "text/html"),
                        "leaf" => ("<!doctype html><title>Leaf</title>", "text/html"),
                        "download" => (CONTENT, "application/octet-stream"),
                        _ => ("fixture", "text/plain"),
                    };
                    let stream = CreateStreamOnHGlobal(HGLOBAL::default(), true)?;
                    stream.Write(body.as_ptr().cast(), body.len() as u32, None).ok()?;
                    stream.Seek(0, STREAM_SEEK_SET, None)?;
                    let disposition = if route == "download" {
                        "Content-Disposition: attachment; filename=fixture.bin\r\n"
                    } else { "" };
                    let headers = HSTRING::from(format!(
                        "Content-Type: {kind}\r\nContent-Length: {}\r\nCache-Control: no-store\r\n{disposition}", body.len()
                    ));
                    args.SetResponse(&env.CreateWebResourceResponse(&stream, 200, w!("OK"), &headers)?)
                })), &mut token,
            ).map_err(|_| "cannot install fixture")?;
            if self.mode != Mode::Media && !view.0.secondary {
                page.web
                    .AddWebResourceRequestedFilter(w!("*"), COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL)
                    .map_err(|_| "cannot filter fixture")?;
            }
        }
        Ok(())
    }

    async fn exercise(&self, view: &Browser) -> Result<(), String> {
        self.serve(view)?;
        if view.visible() {
            return Err("fixture shell unexpectedly visible".into());
        }
        view.navigate_fresh(ORIGIN)?;
        until(view, "navigation", || self.seen.completed.get() > 0).await?;
        if view.source() != ORIGIN || self.seen.navigations.get() == 0 {
            return Err("unexpected source".into());
        }
        if self.seen.dom_id.get().is_none()
            || self.seen.dom_id.get() != self.seen.completed_id.get()
        {
            return Err("top-level document ID mismatch".into());
        }
        if !self.seen.fresh.get() {
            return Err("missing no-cache".into());
        }
        view.delay(25).await;
        if self.seen.tick.get() == 0 {
            return Err("timer stalled".into());
        }
        if view.blocking(|| Ok(7)).await? != 7 {
            return Err("worker result".into());
        }
        if self.mode == Mode::Embed {
            view.show();
            if !view.visible() {
                return Err("parent show".into());
            }
            view.resize();
            view.hide();
            if view.visible() {
                return Err("parent hide".into());
            }
            return Ok(());
        }
        until(view, "nested frames", || {
            view.frame_count() == 2
                && self.seen.frames.get() >= 2
                && self.seen.frame_starts.get() > 0
        })
        .await?;
        if view.evaluate("document.title", false).await? != [r#""Root""#, r#""Frame""#, r#""Leaf""#]
        {
            return Err("frame order".into());
        }
        let cookie = "document.cookie='sample=value; Path=/; Secure; SameSite=Lax'";
        view.eval(cookie).await?;
        let cookies = view.cookies(ORIGIN).await?;
        let entry = cookies
            .iter()
            .find(|item| item.name == "sample")
            .ok_or("no cookie")?;
        if !entry.session || entry.value != "value" || entry.path != "/" {
            return Err("cookie properties".into());
        }
        let expiry = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_err(|_| "clock")?
            .as_secs_f64()
            + 3600.0;
        view.persist_cookie(entry, expiry)?;
        if !view
            .cookies(ORIGIN)
            .await?
            .iter()
            .any(|item| item.name == "sample" && !item.session)
        {
            return Err("cookie persistence".into());
        }
        if self.mode == Mode::Media {
            self.media(view).await?;
        } else {
            self.editor(view).await?;
        }
        view.clear_cookies().await?;
        if !view.cookies(ORIGIN).await?.is_empty() {
            return Err("unable to clear cookies".into());
        }
        view.eval("document.querySelector('iframe').remove()")
            .await?;
        until(view, "frame teardown", || view.frame_count() == 0).await?;
        Ok(())
    }

    async fn media(&self, view: &Browser) -> Result<(), String> {
        if view.devtools("Runtime.evaluate", "{}").await.is_ok() {
            return Err("media tooling exposed".into());
        }
        view.eval(r#"void Promise.all([fetch('/allowed'),fetch('/blocked'),fetch('/allowed',{method:'POST'})])
            .then(list=>document.title=list.map(r=>r.status).join(','))"#).await?;
        for _ in 0..100 {
            if view.eval("document.title").await? == r#""200,403,403""# {
                break;
            }
            view.delay(10).await;
        }
        if view.eval("document.title").await? != r#""200,403,403""# {
            return Err("resource guard".into());
        }
        view.eval("document.querySelector('#download').click()")
            .await?;
        until(view, "transfer", || self.seen.transfer.get().is_some()).await?;
        if self.limit < CONTENT.len() as u64 {
            return if matches!(self.seen.transfer.get(), Some((false, _)))
                && !self.path.join("attachment").exists()
            {
                Ok(())
            } else {
                Err("oversized download was accepted".into())
            };
        }
        if self.seen.transfer.get() != Some((true, CONTENT.len() as u64)) {
            return Err("transfer state".into());
        }
        // The parent stages the download under a name without an extension.
        let payload = fs::read(self.path.join("attachment")).map_err(|_| "missing output")?;
        if payload != CONTENT.as_bytes() {
            return Err("invalid transfer payload".into());
        }
        Ok(())
    }

    async fn editor(&self, view: &Browser) -> Result<(), String> {
        use windows_sys::Win32::UI::WindowsAndMessaging::{GetDlgItem, SendMessageW, BM_CLICK};
        if !view.checked(2) {
            return Err("checkbox state".into());
        }
        unsafe {
            let checkbox = GetDlgItem(view.0.host.window.hwnd, 2);
            SendMessageW(checkbox, BM_CLICK, 0, 0);
        }
        if view.checked(2) || self.seen.button.get() != Some(2) {
            return Err("checkbox command".into());
        }
        view.enable(1, false);
        view.status("就绪");
        view.address(ORIGIN);
        let file = self.path.join("测试.txt");
        fs::write(&file, "synthetic").map_err(|_| "file fixture")?;
        let params = json!({"expression":"document.querySelector('input')"});
        let result = view
            .devtools("Runtime.evaluate", &params.to_string())
            .await?;
        let value: Value = serde_json::from_str(&result).map_err(|_| "CDP response")?;
        let id = value["result"]["objectId"].as_str().ok_or("CDP object")?;
        let params = json!({"objectId":id,"files":[file]});
        view.devtools("DOM.setFileInputFiles", &params.to_string())
            .await?;
        view.devtools("Runtime.releaseObject", &json!({"objectId":id}).to_string())
            .await?;
        view.eval(
            r#"window.chrome.webview.postMessageWithAdditionalObjects('草稿',
            Array.from(document.querySelector('input').files))"#,
        )
        .await?;
        until(view, "message", || self.seen.message.borrow().is_some()).await?;
        let Some((source, text, files)) = self.seen.message.take() else {
            return Err("message lost".into());
        };
        if source != ORIGIN || text != "草稿" || files != [file] {
            return Err("attachment payload".into());
        }
        let child_fixture = Self {
            mode: Mode::Editor,
            path: self.path.clone(),
            limit: self.limit,
            seen: Rc::new(Seen::default()),
        };
        let child = view.hidden(child_fixture.clone()).await?;
        child_fixture.serve(&child)?;
        child.navigate_fresh(ORIGIN)?;
        until(view, "child navigation", || {
            child_fixture.seen.completed.get() > 0
        })
        .await?;
        if child.visible()
            || child.eval("document.title").await? != r#""Root""#
            || !child
                .cookies(ORIGIN)
                .await?
                .iter()
                .any(|item| item.name == "sample")
        {
            return Err("child isolation or profile".into());
        }
        child.close(0);
        view.delay(10).await;
        if !child.closed() || view.closed() {
            return Err("secondary close".into());
        }
        view.navigate(&format!("{ORIGIN}cancel"))?;
        until(view, "cancel navigation", || self.seen.canceled.get()).await?;
        Ok(())
    }
}

async fn until(view: &Browser, reason: &str, predicate: impl Fn() -> bool) -> Result<(), String> {
    for _ in 0..300 {
        if predicate() {
            return Ok(());
        }
        view.delay(10).await;
    }
    Err(format!("timeout waiting for {reason}"))
}

impl Handler for Fixture {
    fn event(&self, view: Browser, event: Event) {
        match event {
            Event::Ready => {
                let fixture = self.clone();
                view.clone().spawn(async move {
                    if let Err(error) = fixture.exercise(&view).await {
                        fixture.seen.error.replace(Some(error));
                    }
                    view.close(0);
                });
            }
            Event::Tick => self.seen.tick.set(self.seen.tick.get() + 1),
            Event::Button(id) => self.seen.button.set(Some(id)),
            Event::FrameLoaded => self.seen.frames.set(self.seen.frames.get() + 1),
            Event::DocumentLoaded(id) => self.seen.dom_id.set(Some(id)),
            Event::Completed(done) if done.success && done.status == 200 => {
                self.seen.completed_id.set(Some(done.id));
                self.seen.completed.set(self.seen.completed.get() + 1);
            }
            Event::Completed(done) if done.canceled => self.seen.canceled.set(true),
            Event::Message {
                source,
                text,
                files,
            } => {
                self.seen.message.replace(Some((source, text, files)));
            }
            Event::Downloaded { success, bytes } => self.seen.transfer.set(Some((success, bytes))),
            Event::Timeout | Event::ProcessFailed => view.close(1),
            _ => {}
        }
    }
    fn navigation(&self, _: Browser, n: Navigation) -> bool {
        self.seen.navigations.set(self.seen.navigations.get() + 1);
        n.url.starts_with(ORIGIN) && !n.url.ends_with("/cancel")
    }
    fn resource(&self, _: Browser, url: String, method: String) -> bool {
        url.starts_with(ORIGIN)
            && !url.ends_with("/blocked")
            && matches!(method.as_str(), "GET" | "HEAD")
    }
    fn frame_navigation(&self, _: Browser, n: Navigation) -> bool {
        self.seen.frame_starts.set(self.seen.frame_starts.get() + 1);
        n.url.starts_with(ORIGIN)
    }
    fn download(&self, _: Browser, d: Download) -> DownloadAction {
        if d.url == format!("{ORIGIN}download") && self.mode == Mode::Media {
            DownloadAction::Save {
                path: self.path.join("attachment"),
                limit: self.limit,
            }
        } else {
            DownloadAction::Cancel
        }
    }
}

#[test]
#[ignore = "requires WebView2 and a dedicated EASYDDL_BROWSER_TEST_ROOT"]
fn offline_media_download_and_read_only_policy() {
    let scratch = Scratch::create();
    let fixture = Fixture::new(&scratch, Mode::Media);
    fixture.run(fixture.options());
}

#[test]
#[ignore = "requires WebView2 and a dedicated EASYDDL_BROWSER_TEST_ROOT"]
fn offline_media_rejects_a_download_one_byte_over_limit() {
    let scratch = Scratch::create();
    let mut fixture = Fixture::new(&scratch, Mode::Media);
    fixture.limit -= 1;
    fixture.run(fixture.options());
}

#[test]
#[ignore = "requires WebView2 and a dedicated EASYDDL_BROWSER_TEST_ROOT"]
fn offline_remembered_session_survives_reopen_in_its_own_directory() {
    #[derive(Clone, Copy)]
    enum Phase {
        Remember,
        ReadAndClear,
        Empty,
    }
    struct CheckProfile(Fixture, Phase);
    impl Handler for CheckProfile {
        fn event(&self, view: Browser, event: Event) {
            if !matches!(event, Event::Ready) {
                self.0.event(view, event);
                return;
            }
            let fixture = self.0.clone();
            let phase = self.1;
            view.clone().spawn(async move {
                let result = async {
                    fixture.serve(&view)?;
                    let found = view
                        .cookies(ORIGIN)
                        .await?
                        .into_iter()
                        .any(|c| c.name == "remember" && c.value == "fixture" && !c.session);
                    if found != matches!(phase, Phase::ReadAndClear) {
                        return Err("unexpected profile contents".to_string());
                    }
                    match phase {
                        Phase::Remember => {
                            view.navigate(ORIGIN)?;
                            until(&view, "cookie page", || fixture.seen.completed.get() > 0)
                                .await?;
                            view.eval(
                                "document.cookie='remember=fixture; Path=/; Secure; SameSite=Lax'",
                            )
                            .await?;
                            let cookies = view.cookies(ORIGIN).await?;
                            let cookie = cookies
                                .iter()
                                .find(|cookie| cookie.name == "remember")
                                .ok_or("missing session cookie")?;
                            let expiry = SystemTime::now()
                                .duration_since(UNIX_EPOCH)
                                .map_err(|_| "clock")?
                                .as_secs_f64()
                                + 3600.0;
                            view.persist_cookie(cookie, expiry)?;
                        }
                        Phase::ReadAndClear => view.clear_cookies().await?,
                        Phase::Empty => {}
                    }
                    Ok(())
                }
                .await;
                if let Err(error) = result {
                    fixture.seen.error.replace(Some(error));
                }
                view.close(0);
            });
        }
        fn navigation(&self, view: Browser, event: Navigation) -> bool {
            self.0.navigation(view, event)
        }
    }
    let scratch = Scratch::create();
    for (directory, phase) in [
        ("数据 目录/chaoxing-webview", Phase::Remember),
        ("separate", Phase::Empty),
        ("数据 目录/chaoxing-webview", Phase::ReadAndClear),
        ("数据 目录/chaoxing-webview", Phase::Empty),
    ] {
        let fixture = Fixture::new(&scratch, Mode::Editor);
        let mut options = fixture.options();
        options.profile = scratch.dir.join(directory);
        let result = open(options, CheckProfile(fixture.clone(), phase));
        assert_eq!(fixture.seen.error.borrow().as_deref(), None, "{directory}");
        assert_eq!(result, Ok(0));
    }
}

#[test]
#[ignore = "requires WebView2 and a dedicated EASYDDL_BROWSER_TEST_ROOT"]
fn offline_editor_attachments_frames_and_child_controller() {
    let scratch = Scratch::create();
    let fixture = Fixture::new(&scratch, Mode::Editor);
    fixture.run(fixture.options());
}

#[test]
#[ignore = "requires WebView2 and a dedicated EASYDDL_BROWSER_TEST_ROOT"]
fn offline_embedded_controller_matches_its_owner() {
    let scratch = Scratch::create();
    let fixture = Fixture::new(&scratch, Mode::Embed);
    let mut options = fixture.options();
    let parent = window::Window::create(&options).unwrap();
    let hwnd = parent.hwnd as isize;
    assert!(valid_parent(hwnd, process::id()));
    assert!(!valid_parent(hwnd, process::id() + 1));
    options.parent = Some((hwnd, process::id()));
    fixture.run(options);
    drop(parent);
    assert!(!valid_parent(hwnd, process::id()));
}

#[test]
#[ignore = "requires WebView2 and a dedicated EASYDDL_BROWSER_TEST_ROOT"]
fn offline_ucas_script_extracts_tables_and_login_markers_only() {
    struct Reader(Rc<RefCell<Option<Browser>>>);
    impl Handler for Reader {
        fn event(&self, view: Browser, event: Event) {
            match event {
                Event::Ready => {
                    self.0.replace(Some(view.clone()));
                    view.clone().spawn(async move {
                        let result = check_lecture_script(&view).await;
                        view.close(if result.is_ok() { 7 } else { 1 });
                        view.close(2); // First close wins, even inside a task.
                    });
                }
                Event::Timeout | Event::ProcessFailed => view.close(3),
                _ => {}
            }
        }
    }
    let scratch = Scratch::create();
    let mut options = Options::new(scratch.dir.join("ucas-profile"));
    options.visible = false;
    options.dialogs = false;
    options.locked = true;
    options.timeout_ms = 15_000;
    let retained = Rc::new(RefCell::new(None));
    assert_eq!(open(options, Reader(retained.clone())), Ok(7));
    let view = retained.take().unwrap();
    assert!(view.closed() && view.0.page.borrow().is_none());
    assert!(!valid_parent(
        view.0.host.window.hwnd as isize,
        process::id()
    ));
}

async fn check_lecture_script(view: &Browser) -> Result<(), String> {
    view.eval(
        r#"document.title = '讲座';
        document.body.innerHTML = '<p>ignore-me</p><table><tr><td>甲</td></tr></table>'
            + '<div>unrelated</div><table><tr><td>乙</td></tr></table>'"#,
    )
    .await?;
    let raw = view.eval(crate::ucas::READ_TABLES).await?;
    if view.eval(crate::ucas::SIGNED_IN).await? != "true" {
        return Err("missing positive sign-in marker".into());
    }
    let page: Value = serde_json::from_str(&raw).map_err(|_| "invalid page")?;
    let tables = page["tables"].as_str().ok_or("missing tables")?;
    if page["title"] != "讲座"
        || page["login"] != false
        || tables.contains("ignore-me")
        || tables.contains("unrelated")
        || !tables.contains("甲")
        || !tables.contains("乙")
        || tables.matches("<table>").count() != 2
    {
        return Err("unexpected lecture extraction".into());
    }
    for input in ["<input type=password>", "<input name=captcha>"] {
        view.eval(&format!(
            "document.body.insertAdjacentHTML('beforeend','{input}')"
        ))
        .await?;
        if view.eval(crate::ucas::SIGNED_IN).await? != "false" {
            return Err("login form cannot count as signed in".into());
        }
        view.eval(&format!("document.body.innerHTML='{input}'"))
            .await?;
        let raw = view.eval(crate::ucas::READ_TABLES).await?;
        let page: Value = serde_json::from_str(&raw).map_err(|_| "invalid marker")?;
        if page["login"] != true || page["tables"] != "" {
            return Err("missing login marker".into());
        }
    }
    Ok(())
}

// The same test binary acts as the embedded bridge in a child process. Only
// our synthetic, never-shown parent is passed to the child. No real windows
// are enumerated or opened and no keyboard or mouse events are generated.
#[test]
#[ignore = "requires WebView2 and a dedicated EASYDDL_BROWSER_TEST_ROOT"]
fn offline_cross_process_embedding_and_command_pipe() {
    use std::{
        io::{BufRead, BufReader, Write},
        os::windows::{io::AsRawHandle, process::CommandExt},
        process::{Command, Stdio},
        sync::mpsc,
        time::Instant,
    };
    use windows_sys::Win32::{System::Threading::CREATE_NO_WINDOW, UI::WindowsAndMessaging::*};
    const CHILD: &str = "EASYDDL_BROWSER_PIPE_FIXTURE";
    if std::env::var_os(CHILD).is_some() {
        run_embedded_child();
        return;
    }
    let scratch = Scratch::create();
    let options = Options::new(scratch.dir.join("unused"));
    let parent = window::Window::create(&options).unwrap();
    let mut child = Command::new(std::env::current_exe().unwrap())
        .args([
            "--ignored",
            "--exact",
            "web::tests::offline_cross_process_embedding_and_command_pipe",
            "--test-threads=1",
            "--nocapture",
        ])
        .env(CHILD, "1")
        .env("EASYDDL_BROWSER_TEST_ROOT", &scratch.dir)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
        .unwrap();
    let mut pipe = child.stdin.take();
    writeln!(
        pipe.as_mut().unwrap(),
        "{} {}",
        parent.hwnd as isize,
        process::id()
    )
    .unwrap();
    let output = child.stdout.take().unwrap();
    let (signal, ready) = mpsc::channel();
    let reader = thread::spawn(move || {
        for line in BufReader::new(output).lines().map_while(Result::ok) {
            if line.ends_with("WEB_FIXTURE_READY") {
                let _ = signal.send(());
            }
        }
    });
    let started = Instant::now();
    let result = loop {
        if let Some(status) = child.try_wait().unwrap() {
            break status;
        }
        if ready.try_recv().is_ok() {
            // Exactly eight lines exercise the bounded pipe drain at EOF.
            let mut input = pipe.take().unwrap();
            writeln!(
                input,
                "show\nvisible\nresize\ndraft 示例\nhide\nhidden\nresize\nend"
            )
            .unwrap();
        }
        assert!(
            started.elapsed() < Duration::from_secs(30),
            "embedded fixture timed out"
        );
        unsafe {
            let mut msg = MSG::default();
            while PeekMessageW(&mut msg, std::ptr::null_mut(), 0, 0, PM_REMOVE) != 0 {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
            MsgWaitForMultipleObjectsEx(
                1,
                &child.as_raw_handle(),
                20,
                QS_ALLINPUT,
                MWMO_INPUTAVAILABLE,
            );
        }
    };
    reader.join().unwrap();
    assert!(pipe.is_none() && result.success());
}

fn run_embedded_child() {
    use std::io::Write;
    use windows_sys::Win32::UI::WindowsAndMessaging::GetClassNameW;
    struct Inline(Cell<u8>);
    impl Handler for Inline {
        fn event(&self, view: Browser, event: Event) {
            match event {
                Event::Ready => {
                    println!("WEB_FIXTURE_READY");
                    std::io::stdout().flush().unwrap();
                }
                Event::Input(line) => {
                    let mut visible = windows::core::BOOL::default();
                    unsafe {
                        view.page()
                            .unwrap()
                            .controller
                            .inner
                            .IsVisible(&mut visible)
                            .unwrap();
                    }
                    let correct = match (self.0.get(), line.as_str()) {
                        (0, "visible") => view.visible() && visible.as_bool(),
                        (1, "draft 示例") => view.visible(),
                        (2, "hidden") => !view.visible() && !visible.as_bool(),
                        (3, "end") => true,
                        _ => false,
                    };
                    if correct {
                        self.0.set(self.0.get() + 1);
                    } else {
                        view.close(1);
                    }
                }
                Event::Eof if self.0.get() == 4 => view.close(9),
                Event::Timeout | Event::ProcessFailed => view.close(2),
                _ => {}
            }
        }
    }
    let mut parent = String::new();
    std::io::stdin().read_line(&mut parent).unwrap();
    let (hwnd, pid) = parent.trim().split_once(' ').unwrap();
    let hwnd: isize = hwnd.parse().unwrap();
    let pid: u32 = pid.parse().unwrap();
    assert!(valid_parent(hwnd, pid));
    let mut name = [0u16; 128];
    let length = unsafe { GetClassNameW(hwnd as _, name.as_mut_ptr(), name.len() as i32) };
    assert_eq!(
        String::from_utf16_lossy(&name[..length as usize]),
        "EasyDDL.Rust.Browser"
    );
    let scratch = Scratch::create();
    let mut options = Options::new(scratch.dir.join("embedded"));
    options.visible = false;
    options.parent = Some((hwnd, pid));
    options.stdin = true;
    options.timeout_ms = 15_000;
    assert_eq!(open(options, Inline(Cell::new(0))), Ok(9));
}
