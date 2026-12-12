use std::{
    cell::Cell,
    io::{self, Write},
    path::{Path, PathBuf},
    rc::Rc,
    sync::{atomic::Ordering, Arc},
};

use easyddl_browser::{
    open, valid_parent, Browser, Download, DownloadAction, Event, Handler, Navigation, Options,
};
use url::Url;

use crate::{
    native::is_new_file,
    secure_media_url,
    transfer::{cookie_header, Transfer, MAX_REDIRECTS},
    DOWNLOAD_LIMIT, TRANSFER_TIMEOUT_MS,
};

const PREVIEW_TIMEOUT_MS: u32 = 18_000;
const PROBE_BUTTON: &str = "document.querySelector('a.btnDown[href]')?.href";
// The provider can insert the download control after navigation completes.
// Keep the preview free of a second download action even in that case.
const HIDE_BUTTON: &str = r#"(() => {
    document.querySelectorAll('a.btnDown').forEach(a => a.hidden = true);
    const rule = document.createElement('style');
    rule.textContent = 'a.btnDown { display: none !important; }';
    (document.head || document.documentElement).appendChild(rule);
})()"#;

/// Dispatch the Windows bridge protocol. args[0] is the bridge command.
/// 0 means success, 1 means a failed operation, and 2 means invalid arguments.
pub fn run(args: &[String]) -> Option<i32> {
    if args.first()?.as_str() != "course-media" {
        return None;
    }
    let owner = std::env::var("EASYDDL_MEDIA_PARENT_PID").ok();
    let Some((options, media)) = parse(&args[1..], owner.as_deref()) else {
        return Some(2);
    };
    if options
        .parent
        .is_some_and(|(hwnd, owner)| !valid_parent(hwnd, owner))
    {
        return Some(2);
    }
    let output = media.output().map(|(path, limit)| (path.to_owned(), limit));
    if output.as_ref().is_some_and(|(path, _)| !is_new_file(path))
        && !matches!(&media.mode, Mode::Copy(copy) if copy.image_placeholder())
    {
        return Some(1);
    }
    let code = open(options, media).unwrap_or(1);
    if code == 0
        && output.is_some_and(|(path, limit)| {
            !path
                .symlink_metadata()
                .is_ok_and(|meta| meta.is_file() && (1..=limit).contains(&meta.len()))
        })
    {
        return Some(1);
    }
    Some(code)
}

struct Media {
    target: Url,
    mode: Mode,
}

enum Mode {
    Copy(Arc<Transfer>),
    Preview {
        announced: Rc<Cell<bool>>,
    },
    DownloadPreview {
        output: PathBuf,
        probing: Cell<bool>,
        accepted: Rc<Cell<bool>>,
    },
}

fn parse(args: &[String], transfer_owner: Option<&str>) -> Option<(Options, Media)> {
    let [mode, profile, address, rest @ ..] = args else {
        return None;
    };
    let mut target = secure_media_url(address)?;
    if profile.is_empty() || args.iter().any(|part| part.contains('\0')) {
        return None;
    }
    let mut options = Options::new(profile);
    options.title = "作业附件".into();
    options.size = (900, 720);
    options.visible = false;
    options.messages = false;
    options.dialogs = false;
    options.locked = true;
    options.read_only = true;
    options.frames = true;
    options.timeout_ms = TRANSFER_TIMEOUT_MS;
    let mode = match (mode.as_str(), rest) {
        ("preview", [hwnd, owner]) => {
            let hwnd = hwnd.parse::<isize>().ok()?;
            let owner = owner.parse::<u32>().ok()?;
            if hwnd == 0 || owner == 0 {
                return None;
            }
            options.visible = true;
            options.parent = Some((hwnd, owner));
            options.stdin = true;
            options.timeout_ms = PREVIEW_TIMEOUT_MS;
            Mode::Preview {
                announced: Rc::default(),
            }
        }
        ("download-preview", [output]) if Path::new(output).is_absolute() => {
            Mode::DownloadPreview {
                output: output.into(),
                probing: Cell::new(false),
                accepted: Rc::default(),
            }
        }
        ("image" | "download", [output]) if Path::new(output).is_absolute() => {
            // URI fragments are local to a viewer, never part of an HTTP GET.
            target.set_fragment(None);
            Mode::Copy(Arc::new(Transfer {
                referer: target.clone(),
                output: output.into(),
                image: mode == "image",
                canceled: false.into(),
            }))
        }
        _ => return None,
    };
    // A hidden transfer has no command pipe or embedding window. The native
    // caller optionally supplies its PID so closing EasyDDL cancels the worker.
    if options.parent.is_none() {
        options.parent_pid = transfer_owner
            .and_then(|value| value.parse::<u32>().ok())
            .filter(|&pid| pid != 0);
    }
    Some((options, Media { target, mode }))
}

impl Media {
    fn output(&self) -> Option<(&Path, u64)> {
        match &self.mode {
            Mode::Copy(copy) => Some((&copy.output, copy.limit())),
            Mode::DownloadPreview { output, .. } => Some((output, DOWNLOAD_LIMIT)),
            Mode::Preview { .. } => None,
        }
    }

    fn begin(&self, view: Browser) {
        if let Mode::Copy(transfer) = &self.mode {
            let transfer = Arc::clone(transfer);
            let worker = view.clone();
            view.spawn(async move {
                let result = copy(&worker, transfer).await;
                worker.close(i32::from(result.is_err()));
            });
        } else if view.navigate(self.target.as_str()).is_err() {
            view.close(1);
        }
    }

    fn page_loaded(&self, view: Browser) {
        let Some(source) = secure_media_url(&view.source()) else {
            return;
        };
        match &self.mode {
            Mode::Preview { announced } => {
                let announced = Rc::clone(announced);
                let active = view.clone();
                view.spawn(async move {
                    if source.path().ends_with("/ueditorupload/read")
                        && active.eval(HIDE_BUTTON).await.is_err()
                    {
                        return;
                    }
                    if !active.closed() && !announced.replace(true) {
                        active.cancel_timeout();
                        if announce(&mut io::stdout().lock()).is_err() {
                            active.close(1);
                        }
                    }
                });
            }
            Mode::DownloadPreview {
                probing, accepted, ..
            } if source == self.target && !accepted.get() && !probing.replace(true) => {
                view.spawn(click_download(view.clone(), source, Rc::clone(accepted)));
            }
            _ => (),
        }
    }
}

impl Drop for Media {
    fn drop(&mut self) {
        if let Mode::Copy(copy) = &self.mode {
            copy.canceled.store(true, Ordering::Release);
        }
    }
}

impl Handler for Media {
    fn event(&self, view: Browser, event: Event) {
        match event {
            Event::Ready => self.begin(view),
            Event::Timeout | Event::ProcessFailed => view.close(1),
            Event::Completed(done) if done.success => self.page_loaded(view),
            Event::Downloaded { success, bytes } => {
                if let Mode::DownloadPreview { accepted, .. } = &self.mode {
                    let valid = accepted.get() && success && (1..=DOWNLOAD_LIMIT).contains(&bytes);
                    view.close(i32::from(!valid));
                }
            }
            // The browser host owns resize, hide, show, focus and EOF handling.
            _ => (),
        }
    }

    fn navigation(&self, view: Browser, navigation: Navigation) -> bool {
        let Some(target) = secure_media_url(&navigation.url) else {
            return false;
        };
        if is_https(&navigation.url) {
            return true;
        }
        // Cancel first. Navigation on the callback stack would be reentrant.
        let active = view.clone();
        view.spawn(async move {
            if active.navigate(target.as_str()).is_err() {
                active.close(1);
            }
        });
        false
    }

    fn frame_navigation(&self, _: Browser, navigation: Navigation) -> bool {
        embedded(&navigation.url)
    }

    fn resource(&self, _: Browser, url: String, method: String) -> bool {
        matches!(method.as_str(), "GET" | "HEAD") && (embedded(&url) || url.starts_with("data:"))
    }

    fn download(&self, view: Browser, item: Download) -> DownloadAction {
        let Mode::DownloadPreview {
            output, accepted, ..
        } = &self.mode
        else {
            return DownloadAction::Cancel;
        };
        if accepted.get() {
            return DownloadAction::Cancel;
        }
        if !allowed_download(&item) || !is_new_file(output) {
            view.close(1);
            return DownloadAction::Cancel;
        }
        accepted.set(true);
        DownloadAction::Save {
            path: output.clone(),
            limit: DOWNLOAD_LIMIT,
        }
    }

    fn closing(&self, view: Browser) -> bool {
        view.close(i32::from(!matches!(&self.mode, Mode::Preview { .. })));
        false
    }
}

fn announce(out: &mut impl Write) -> io::Result<()> {
    out.write_all(b"MEDIA_READY\r\n")?;
    out.flush()
}

fn is_https(url: &str) -> bool {
    url.get(..8)
        .is_some_and(|head| head.eq_ignore_ascii_case("https://"))
}

fn embedded(url: &str) -> bool {
    if url == "about:blank" {
        return true;
    }
    let source = url.strip_prefix("blob:").unwrap_or(url);
    is_https(source) && secure_media_url(source).is_some()
}

fn allowed_download(item: &Download) -> bool {
    (-1..=DOWNLOAD_LIMIT as i64).contains(&item.total)
        && is_https(&item.url)
        && secure_media_url(&item.url).is_some()
}

async fn copy(view: &Browser, transfer: Arc<Transfer>) -> Result<(), String> {
    let mut current = transfer.referer.clone();
    for _ in 0..=MAX_REDIRECTS {
        let header = {
            let cookies = view.cookies(current.as_str()).await?;
            cookie_header(cookies.iter().map(|c| (c.name.as_str(), c.value.as_str())))?
        };
        let task = Arc::clone(&transfer);
        let next = view.blocking(move || task.request(current, header)).await?;
        let Some(next) = next else {
            return Ok(());
        };
        current = next;
    }
    Err("附件跳转次数过多。".into())
}

// Bind the click to the exact link that Rust validated. The page may change
// its DOM between the two WebView2 callbacks. No script source comes from it.
fn click_script(href: &str) -> Option<String> {
    let secure = secure_media_url(href)?;
    let original = serde_json::to_string(href).ok()?;
    let target = serde_json::to_string(secure.as_str()).ok()?;
    Some(format!(
        r#"(() => {{
        const a = document.querySelector('a.btnDown[href]');
        if (!a || a.href !== {original}) return false;
        a.href = {target};
        a.removeAttribute('target');
        a.click();
        return true;
    }})()"#
    ))
}

async fn click_download(view: Browser, target: Url, accepted: Rc<Cell<bool>>) {
    for _ in 0..8 {
        if view.closed() || accepted.get() {
            return;
        }
        if secure_media_url(&view.source()).as_ref() != Some(&target) {
            break;
        }
        let Ok(raw) = view.eval(PROBE_BUTTON).await else {
            break;
        };
        if let Ok(href) = serde_json::from_str::<String>(&raw) {
            let Some(script) = click_script(&href) else {
                break;
            };
            if accepted.get() || view.closed() {
                return;
            }
            if secure_media_url(&view.source()).as_ref() != Some(&target) {
                break;
            }
            if view.eval(&script).await.as_deref() == Ok("true") {
                return;
            }
        }
        view.delay(350).await;
    }
    if !accepted.get() {
        view.close(1);
    }
}

#[cfg(test)]
mod tests;
