//! WebView2 lifecycle. Event delegates only capture weak view references, and
//! execution resumes on the STA through the host's queue after a COM callback.
mod downloads;
mod events;
mod script;
#[cfg(test)]
mod tests;

pub use script::Cookie;

use crate::{Browser, Handler, View};
use futures_channel::oneshot;
use std::{
    cell::{Cell, RefCell},
    ffi::OsString,
    os::windows::ffi::OsStringExt,
    panic::{catch_unwind, AssertUnwindSafe},
    path::{Path, PathBuf},
    rc::{Rc, Weak},
};
use url::Url;
use webview2_com::{
    take_pwstr, CoTaskMemPWSTR, CreateCoreWebView2ControllerCompletedHandler,
    CreateCoreWebView2EnvironmentCompletedHandler, Microsoft::Web::WebView2::Win32::*,
};
use windows::{
    core::{Interface, Result as ComResult, HSTRING, PCWSTR, PWSTR},
    Win32::Foundation::{HWND, RECT},
};

const INIT_ERROR: &str = "无法初始化网页，请关闭后重试。";
const CLOSED: &str = "网页已关闭。";
const WEB_ERROR: &str = "网页操作未完成。";

struct Controller {
    inner: ICoreWebView2Controller,
    closed: Cell<bool>,
}
impl Controller {
    fn new(inner: ICoreWebView2Controller) -> Self {
        Self {
            inner,
            closed: Cell::new(false),
        }
    }
    fn close(&self) {
        if !self.closed.replace(true) {
            unsafe {
                let _ = self.inner.Close();
            }
        }
    }
}
impl Drop for Controller {
    fn drop(&mut self) {
        self.close();
    }
}

pub(super) struct Page {
    environment: ICoreWebView2Environment,
    controller: Controller,
    web: ICoreWebView2,
    frames: RefCell<Vec<ICoreWebView2Frame>>,
    transfer: RefCell<Option<ICoreWebView2DownloadOperation>>,
}

impl Page {
    pub fn shutdown(&self) {
        if let Some(transfer) = self.transfer.take() {
            unsafe {
                let _ = transfer.Cancel();
            }
        }
        self.frames.take();
        self.controller.close();
    }

    pub fn resize(&self, bounds: windows_sys::Win32::Foundation::RECT) {
        unsafe {
            let _ = self.controller.inner.SetBounds(RECT {
                left: bounds.left,
                top: bounds.top,
                right: bounds.right,
                bottom: bounds.bottom,
            });
            let _ = self.controller.inner.NotifyParentWindowPositionChanged();
        }
    }

    pub fn moved(&self) {
        unsafe {
            let _ = self.controller.inner.NotifyParentWindowPositionChanged();
        }
    }

    pub fn visible(&self, visible: bool) {
        unsafe {
            let _ = self.controller.inner.SetIsVisible(visible);
        }
    }

    pub fn focus(&self, previous: bool) {
        let reason = if previous {
            COREWEBVIEW2_MOVE_FOCUS_REASON_PREVIOUS
        } else {
            COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC
        };
        unsafe {
            let _ = self.controller.inner.MoveFocus(reason);
        }
    }
}

impl Browser {
    pub(super) fn page(&self) -> Result<Rc<Page>, String> {
        if self.closed() {
            return Err(CLOSED.into());
        }
        self.0
            .page
            .borrow()
            .clone()
            .ok_or_else(|| "网页尚未就绪。".into())
    }

    /// A second, invisible controller under the bridge's own shell. It shares
    /// the profile of the main controller and has no permission or file UI.
    /// Only [Handler::resource]-approved GET/HEAD requests are permitted.
    pub async fn hidden(&self, handler: impl Handler + 'static) -> Result<Browser, String> {
        let environment = self.page()?.environment.clone();
        let child = Browser::new(Rc::clone(&self.0.host), handler, true);
        initialize_page(&child, environment).await?;
        if self.closed() {
            child.shutdown();
            return Err(CLOSED.into());
        }
        self.0.host.children.borrow_mut().push(child.clone());
        Ok(child)
    }
}

fn guarded<T: Default>(weak: &Weak<View>, f: impl FnOnce(Browser) -> T) -> T {
    let Some(view) = weak.upgrade().map(Browser).filter(|v| !v.closed()) else {
        return T::default();
    };
    // A panic must not cross a COM ABI boundary. Default is also the secure
    // value for navigation, permission, file and resource decision callbacks.
    catch_unwind(AssertUnwindSafe(|| f(view.clone()))).unwrap_or_else(|_| {
        view.0.host.fail("网页回调已中断。".into());
        T::default()
    })
}

fn string(read: impl FnOnce(*mut PWSTR) -> ComResult<()>) -> ComResult<String> {
    let mut value = PWSTR::null();
    let result = read(&mut value);
    let value = take_pwstr(value);
    result.map(|_| value)
}

fn path(read: impl FnOnce(*mut PWSTR) -> ComResult<()>) -> ComResult<PathBuf> {
    let mut value = PWSTR::null();
    let result = read(&mut value);
    let _owner = CoTaskMemPWSTR::from(value);
    result?;
    if value.is_null() {
        return Ok(PathBuf::new());
    }
    // Copy exact UTF-16, including any unpaired surrogates in an NTFS name.
    Ok(OsString::from_wide(unsafe { value.as_wide() }).into())
}

fn web_url(input: &str) -> bool {
    let Some((_, rest)) = input.split_once("://") else {
        return false;
    };
    let authority = rest.split(['/', '?', '#']).next().unwrap_or_default();
    !authority.is_empty()
        && !authority.contains(['@', '%'])
        && !input.contains('\\')
        && !input.chars().any(char::is_control)
        && Url::parse(input).is_ok_and(|url| {
            matches!(url.scheme(), "http" | "https")
                && url.host().is_some()
                && url.username().is_empty()
                && url.password().is_none()
        })
}

fn environment_error(error: windows::core::Error) -> String {
    if error.code().0 as u32 == 0x80070002 {
        "请安装 Microsoft Edge WebView2 运行时。".into()
    } else {
        INIT_ERROR.into()
    }
}

fn check_profile(actual: &Path, requested: &Path) -> Result<(), String> {
    if actual == requested
        || matches!((actual.canonicalize(), requested.canonicalize()),
            (Ok(left), Ok(right)) if left == right)
    {
        Ok(())
    } else {
        Err("网页数据目录与指定位置不符。".into())
    }
}

async fn environment(profile: &Path) -> Result<ICoreWebView2Environment, String> {
    let profile = std::path::absolute(profile).map_err(|_| "网页数据目录无效。")?;
    if let Some(override_path) =
        std::env::var_os("WEBVIEW2_USER_DATA_FOLDER").filter(|p| !p.is_empty())
    {
        check_profile(Path::new(&override_path), &profile)?;
    }
    let (send, receive) = oneshot::channel();
    let handler =
        CreateCoreWebView2EnvironmentCompletedHandler::create(Box::new(move |ok, env| {
            let _ = send.send(ok.map(|_| env));
            Ok(())
        }));
    unsafe {
        CreateCoreWebView2EnvironmentWithOptions(
            PCWSTR::null(),
            &HSTRING::from(profile.as_os_str()),
            None,
            &handler,
        )
    }
    .map_err(environment_error)?;
    drop(handler);
    let environment = receive
        .await
        .map_err(|_| INIT_ERROR)?
        .map_err(environment_error)?
        .ok_or(INIT_ERROR)?;
    // The profile path is shared with the previous Windows bridge. Check for
    // an environment/policy override before creating a controller or reading
    // any cookies. Equivalent canonical paths are accepted.
    let actual = unsafe {
        environment
            .cast::<ICoreWebView2Environment7>()
            .and_then(|env| path(|value| env.UserDataFolder(value)))
    }
    .map_err(|_| INIT_ERROR)?;
    check_profile(&actual, &profile)?;
    Ok(environment)
}

pub(super) async fn initialize(view: &Browser) -> Result<(), String> {
    let environment = environment(&view.0.host.options.profile).await?;
    initialize_page(view, environment).await
}

async fn initialize_page(
    view: &Browser,
    environment: ICoreWebView2Environment,
) -> Result<(), String> {
    let window = &view.0.host.window;
    let parent = if view.0.secondary {
        window.hwnd
    } else {
        window.controller_parent().ok_or(CLOSED)?
    };
    if view.closed() {
        return Err(CLOSED.into());
    }
    let (send, receive) = oneshot::channel();
    let handler =
        CreateCoreWebView2ControllerCompletedHandler::create(Box::new(move |ok, value| {
            let _ = send.send(ok.map(|_| value.map(Controller::new)));
            Ok(())
        }));
    unsafe { environment.CreateCoreWebView2Controller(HWND(parent), &handler) }
        .map_err(|_| INIT_ERROR)?;
    drop(handler);
    let controller = receive
        .await
        .map_err(|_| INIT_ERROR)?
        .map_err(|_| INIT_ERROR)?
        .ok_or(INIT_ERROR)?;
    if view.closed() || (!view.0.secondary && window.controller_parent() != Some(parent)) {
        return Err(CLOSED.into());
    }
    let web = unsafe { controller.inner.CoreWebView2() }.map_err(|_| INIT_ERROR)?;
    let page = Page {
        environment,
        controller,
        web,
        frames: RefCell::new(Vec::new()),
        transfer: RefCell::new(None),
    };
    let locked = view.0.secondary || view.0.host.options.locked || view.0.host.options.read_only;
    configure(view, &page, locked).map_err(|_| INIT_ERROR)?;
    if locked {
        // Intercept browser-provided file pickers before navigation. This does
        // not depend on a page cooperating with injected DOM event handlers.
        page.protocol(
            "Page.setInterceptFileChooserDialog",
            r#"{"enabled":true,"cancel":true}"#,
        )
        .await?;
    }
    if view.closed() {
        return Err(CLOSED.into());
    }
    view.0.page.replace(Some(Rc::new(page)));
    if !view.0.secondary {
        view.resize();
        view.page()?.visible(view.visible());
    }
    Ok(())
}

fn configure(view: &Browser, page: &Page, locked: bool) -> ComResult<()> {
    let options = &view.0.host.options;
    let secondary = view.0.secondary;
    let control = &page.controller.inner;
    let color = view.0.host.window.surface();
    unsafe {
        control.SetIsVisible(false)?;
        if secondary {
            control.SetBounds(RECT {
                left: 0,
                top: 0,
                right: 960,
                bottom: 720,
            })?;
        }
        control
            .cast::<ICoreWebView2Controller2>()?
            .SetDefaultBackgroundColor(COREWEBVIEW2_COLOR {
                A: 255,
                R: color as u8,
                G: (color >> 8) as u8,
                B: (color >> 16) as u8,
            })?;
        let settings = page.web.Settings()?;
        settings.SetAreDevToolsEnabled(false)?;
        settings.SetAreHostObjectsAllowed(false)?;
        settings.SetIsWebMessageEnabled(!secondary && options.messages)?;
        settings.SetAreDefaultScriptDialogsEnabled(!secondary && options.dialogs)?;
        if locked {
            settings.SetAreDefaultContextMenusEnabled(false)?;
            settings
                .cast::<ICoreWebView2Settings3>()?
                .SetAreBrowserAcceleratorKeysEnabled(false)?;
            control
                .cast::<ICoreWebView2Controller4>()?
                .SetAllowExternalDrop(false)?;
            let hidden_items = COREWEBVIEW2_PDF_TOOLBAR_ITEMS_SAVE.0
                | COREWEBVIEW2_PDF_TOOLBAR_ITEMS_SAVE_AS.0
                | COREWEBVIEW2_PDF_TOOLBAR_ITEMS_PRINT.0;
            settings
                .cast::<ICoreWebView2Settings7>()?
                .SetHiddenPdfToolbarItems(COREWEBVIEW2_PDF_TOOLBAR_ITEMS(hidden_items))?;
        }
    }
    events::install(view, page, locked)?;
    downloads::install(view, page)?;
    Ok(())
}
