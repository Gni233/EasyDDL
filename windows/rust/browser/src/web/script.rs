use super::{string, web_url, Page, CLOSED, WEB_ERROR};
use crate::{runtime::Host, Browser};
use futures_channel::oneshot;
use std::rc::{Rc, Weak};
use webview2_com::{
    CallDevToolsProtocolMethodCompletedHandler, ClearBrowsingDataCompletedHandler,
    ExecuteScriptCompletedHandler, GetCookiesCompletedHandler, Microsoft::Web::WebView2::Win32::*,
};
use windows::core::{w, Interface, Result as ComResult, BOOL, HSTRING};

/// Cookies remain tied to the originating profile and STA. Avoid deriving
/// Debug or Serialize for this type, as their contents are authentication data.
#[derive(Clone)]
pub struct Cookie {
    pub name: String,
    pub value: String,
    pub domain: String,
    pub path: String,
    pub session: bool,
    original: ICoreWebView2Cookie,
    owner: Weak<Host>,
}

impl Cookie {
    fn read(original: ICoreWebView2Cookie, owner: &Rc<Host>) -> ComResult<Self> {
        unsafe {
            let mut session = BOOL::default();
            original.IsSession(&mut session)?;
            Ok(Self {
                name: string(|out| original.Name(out))?,
                value: string(|out| original.Value(out))?,
                domain: string(|out| original.Domain(out))?,
                path: string(|out| original.Path(out))?,
                session: session.as_bool(),
                original,
                owner: Rc::downgrade(owner),
            })
        }
    }
}

impl Page {
    pub(super) async fn protocol(&self, method: &str, params: &str) -> Result<String, String> {
        let (send, receive) = oneshot::channel();
        let handler =
            CallDevToolsProtocolMethodCompletedHandler::create(Box::new(move |ok, json| {
                let _ = send.send(ok.map(|_| json));
                Ok(())
            }));
        unsafe {
            self.web.CallDevToolsProtocolMethod(
                &HSTRING::from(method),
                &HSTRING::from(params),
                &handler,
            )
        }
        .map_err(|_| WEB_ERROR)?;
        drop(handler);
        receive
            .await
            .map_err(|_| CLOSED)?
            .map_err(|_| WEB_ERROR.into())
    }

    async fn execute(
        &self,
        script: &str,
        frame: Option<ICoreWebView2Frame>,
    ) -> Result<String, String> {
        if script.contains('\0') {
            return Err("网页脚本无效。".into());
        }
        let (send, receive) = oneshot::channel();
        let handler = ExecuteScriptCompletedHandler::create(Box::new(move |ok, result| {
            let _ = send.send(ok.map(|_| result));
            Ok(())
        }));
        let script = HSTRING::from(script);
        unsafe {
            if let Some(frame) = frame {
                let mut destroyed = BOOL::default();
                frame.IsDestroyed(&mut destroyed).map_err(|_| CLOSED)?;
                if destroyed.as_bool() {
                    return Err(CLOSED.into());
                }
                frame
                    .cast::<ICoreWebView2Frame2>()
                    .map_err(|_| WEB_ERROR)?
                    .ExecuteScript(&script, &handler)
            } else {
                self.web.ExecuteScript(&script, &handler)
            }
        }
        .map_err(|_| WEB_ERROR)?;
        drop(handler);
        receive
            .await
            .map_err(|_| CLOSED)?
            .map_err(|_| WEB_ERROR.into())
    }

    fn cookie_manager(&self) -> Result<ICoreWebView2CookieManager, String> {
        unsafe {
            self.web
                .cast::<ICoreWebView2_2>()
                .and_then(|web| web.CookieManager())
        }
        .map_err(|_| WEB_ERROR.into())
    }
}

impl Browser {
    pub fn source(&self) -> String {
        self.page()
            .ok()
            .and_then(|page| unsafe { string(|out| page.web.Source(out)).ok() })
            .unwrap_or_default()
    }

    pub fn navigate(&self, url: &str) -> Result<(), String> {
        if !web_url(url) {
            return Err("网页地址无效。".into());
        }
        unsafe { self.page()?.web.Navigate(&HSTRING::from(url)) }.map_err(|_| WEB_ERROR.into())
    }

    /// A fresh GET is required when re-reading the provider's submission list.
    pub fn navigate_fresh(&self, url: &str) -> Result<(), String> {
        if !web_url(url) {
            return Err("网页地址无效。".into());
        }
        let page = self.page()?;
        unsafe {
            let environment = page
                .environment
                .cast::<ICoreWebView2Environment2>()
                .map_err(|_| WEB_ERROR)?;
            let request = environment
                .CreateWebResourceRequest(
                    &HSTRING::from(url),
                    w!("GET"),
                    None,
                    w!("Cache-Control: no-cache\r\nPragma: no-cache\r\n"),
                )
                .map_err(|_| WEB_ERROR)?;
            page.web
                .cast::<ICoreWebView2_2>()
                .map_err(|_| WEB_ERROR)?
                .NavigateWithWebResourceRequest(&request)
                .map_err(|_| WEB_ERROR.into())
        }
    }

    pub fn back(&self) -> Result<(), String> {
        let web = &self.page()?.web;
        let mut can = BOOL::default();
        unsafe {
            web.CanGoBack(&mut can).map_err(|_| WEB_ERROR)?;
            if can.as_bool() {
                web.GoBack().map_err(|_| WEB_ERROR)?;
            }
        }
        Ok(())
    }

    pub fn reload(&self) -> Result<(), String> {
        unsafe { self.page()?.web.Reload() }.map_err(|_| WEB_ERROR.into())
    }

    pub fn dialogs(&self, enabled: bool) {
        if let Ok(page) = self.page() {
            unsafe {
                if let Ok(settings) = page.web.Settings() {
                    let _ =
                        settings.SetAreDefaultScriptDialogsEnabled(enabled && !self.0.secondary);
                }
            }
        }
    }

    /// Execute in the current top-level document. WebView2 returns raw JSON.
    pub async fn eval(&self, script: &str) -> Result<String, String> {
        self.page()?.execute(script, None).await
    }

    pub fn frame_count(&self) -> usize {
        self.page().map_or(0, |page| page.frames.borrow().len())
    }

    pub async fn eval_frame(&self, index: usize, script: &str) -> Result<String, String> {
        let page = self.page()?;
        let frame = page.frames.borrow().get(index).cloned().ok_or(CLOSED)?;
        page.execute(script, Some(frame)).await
    }

    /// Match the Windows course reader's order. Freeze the frame list before
    /// awaiting script execution because the document can remove frames.
    pub async fn evaluate(&self, script: &str, first_result: bool) -> Result<Vec<String>, String> {
        let page = self.page()?;
        let source = self.source();
        let mut results = Vec::new();
        let primary = self.eval(script).await?;
        if primary != "null" {
            results.push(primary);
            if first_result {
                return Ok(results);
            }
        }
        let frames: Vec<_> = page.frames.borrow().iter().take(24).cloned().collect();
        for frame in frames {
            if self.closed() || self.source() != source {
                break;
            }
            if let Ok(value) = page.execute(script, Some(frame)).await {
                if value != "null" {
                    results.push(value);
                    if first_result {
                        break;
                    }
                }
            }
        }
        Ok(results)
    }

    /// Small attachment-restoration surface. The editor supplies the current
    /// document checks and constructs the parameters from its own local draft.
    pub async fn devtools(&self, method: &str, params: &str) -> Result<String, String> {
        let options = &self.0.host.options;
        if self.0.secondary
            || !options.messages
            || options.locked
            || options.read_only
            || !matches!(
                method,
                "Runtime.evaluate" | "DOM.setFileInputFiles" | "Runtime.releaseObject"
            )
            || !serde_json::from_str::<serde_json::Value>(params).is_ok_and(|v| v.is_object())
        {
            return Err("网页附件操作无效。".into());
        }
        self.page()?.protocol(method, params).await
    }

    pub async fn cookies(&self, url: &str) -> Result<Vec<Cookie>, String> {
        // A null/empty WebView2 URI would enumerate cookies for all origins.
        if !web_url(url) {
            return Err("登录地址无效。".into());
        }
        let manager = self.page()?.cookie_manager()?;
        let (send, receive) = oneshot::channel();
        let handler = GetCookiesCompletedHandler::create(Box::new(move |ok, entries| {
            let _ = send.send(ok.map(|_| entries));
            Ok(())
        }));
        unsafe { manager.GetCookies(&HSTRING::from(url), &handler) }.map_err(|_| WEB_ERROR)?;
        drop(handler);
        let entries = receive
            .await
            .map_err(|_| CLOSED)?
            .map_err(|_| WEB_ERROR)?
            .ok_or(WEB_ERROR)?;
        if self.closed() {
            return Err(CLOSED.into());
        }
        let mut count = 0;
        unsafe { entries.Count(&mut count) }.map_err(|_| WEB_ERROR)?;
        (0..count)
            .map(|index| {
                unsafe { entries.GetValueAtIndex(index) }
                    .and_then(|entry| Cookie::read(entry, &self.0.host))
                    .map_err(|_| WEB_ERROR.into())
            })
            .collect()
    }

    /// Preserve Secure, HttpOnly, SameSite, path and domain exactly. Only the
    /// copy's expiration changes. Never transfer cookies between profiles.
    pub fn persist_cookie(
        &self,
        cookie: &Cookie,
        expires_epoch_seconds: f64,
    ) -> Result<(), String> {
        if !cookie.owner.ptr_eq(&Rc::downgrade(&self.0.host))
            || !expires_epoch_seconds.is_finite()
            || expires_epoch_seconds <= 0.0
        {
            return Err("本机登录设置无效。".into());
        }
        let manager = self.page()?.cookie_manager()?;
        unsafe {
            let copy = manager
                .CopyCookie(&cookie.original)
                .map_err(|_| WEB_ERROR)?;
            copy.SetExpires(expires_epoch_seconds)
                .map_err(|_| WEB_ERROR)?;
            manager
                .AddOrUpdateCookie(&copy)
                .map_err(|_| WEB_ERROR.into())
        }
    }

    pub async fn clear_cookies(&self) -> Result<(), String> {
        let (send, receive) = oneshot::channel();
        let handler = ClearBrowsingDataCompletedHandler::create(Box::new(move |ok| {
            let _ = send.send(ok);
            Ok(())
        }));
        unsafe {
            self.page()?
                .web
                .cast::<ICoreWebView2_13>()
                .and_then(|web| web.Profile())
                .and_then(|profile| profile.cast::<ICoreWebView2Profile2>())
                .and_then(|profile| {
                    profile.ClearBrowsingData(COREWEBVIEW2_BROWSING_DATA_KINDS_COOKIES, &handler)
                })
                .map_err(|_| WEB_ERROR)?;
        }
        drop(handler);
        receive
            .await
            .map_err(|_| CLOSED)?
            .map_err(|_| WEB_ERROR.into())
    }
}
