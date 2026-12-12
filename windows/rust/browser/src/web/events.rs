use super::{guarded, path, string, web_url, Page};
use crate::{Browser, Completed, Event, Navigation, View};
use std::{
    path::PathBuf,
    rc::{Rc, Weak},
};
use webview2_com::{
    BasicAuthenticationRequestedEventHandler, ClientCertificateRequestedEventHandler,
    DOMContentLoadedEventHandler, FrameChildFrameCreatedEventHandler, FrameCreatedEventHandler,
    FrameDOMContentLoadedEventHandler, FrameDestroyedEventHandler,
    LaunchingExternalUriSchemeEventHandler, Microsoft::Web::WebView2::Win32::*,
    MoveFocusRequestedEventHandler, NavigationCompletedEventHandler,
    NavigationStartingEventHandler, NewWindowRequestedEventHandler,
    NotificationReceivedEventHandler, PermissionRequestedEventHandler, ProcessFailedEventHandler,
    SaveAsUIShowingEventHandler, ScreenCaptureStartingEventHandler, SourceChangedEventHandler,
    WebMessageReceivedEventHandler, WebResourceRequestedEventHandler,
};
use windows::core::{w, Interface, Result as ComResult, BOOL};

fn navigation(args: &ICoreWebView2NavigationStartingEventArgs) -> ComResult<Navigation> {
    let mut id = 0;
    let mut user = BOOL::default();
    let mut redirected = BOOL::default();
    unsafe {
        args.NavigationId(&mut id)?;
        args.IsRedirected(&mut redirected)?;
        args.IsUserInitiated(&mut user)?;
        Ok(Navigation {
            id,
            url: string(|out| args.Uri(out))?,
            redirected: redirected.as_bool(),
            user: user.as_bool(),
        })
    }
}

fn starting(view: &Browser, frame: bool) -> ICoreWebView2NavigationStartingEventHandler {
    let weak = Rc::downgrade(&view.0);
    NavigationStartingEventHandler::create(Box::new(move |_, args| {
        if let Some(args) = args {
            let allowed = guarded(&weak, |view| {
                let (Some(handler), Ok(n)) = (view.handler(), navigation(&args)) else {
                    return false;
                };
                if frame {
                    handler.frame_navigation(view, n)
                } else {
                    let supported = web_url(&n.url);
                    // Notify the adapter even when refusing a non-web scheme,
                    // so it can retire navigation IDs and report the failure.
                    handler.navigation(view.clone(), n) && supported && !view.closed()
                }
            });
            if !allowed {
                unsafe {
                    args.SetCancel(true)?;
                }
            }
        }
        Ok(())
    }))
}

fn completed(args: &ICoreWebView2NavigationCompletedEventArgs) -> ComResult<Completed> {
    let mut id = 0;
    let mut success = BOOL::default();
    let mut code = COREWEBVIEW2_WEB_ERROR_STATUS_UNKNOWN;
    let mut status = 0;
    unsafe {
        args.NavigationId(&mut id)?;
        args.IsSuccess(&mut success)?;
        args.WebErrorStatus(&mut code)?;
        if let Ok(extra) = args.cast::<ICoreWebView2NavigationCompletedEventArgs2>() {
            let _ = extra.HttpStatusCode(&mut status);
        }
    }
    Ok(Completed {
        id,
        success: success.as_bool(),
        canceled: !success.as_bool() && code == COREWEBVIEW2_WEB_ERROR_STATUS_OPERATION_CANCELED,
        status,
        error: code.0,
    })
}

pub(super) fn install(view: &Browser, page: &Page, locked: bool) -> ComResult<()> {
    let web = &page.web;
    let mut token = 0;
    let options = &view.0.host.options;
    let secondary = view.0.secondary;
    unsafe {
        web.add_NavigationStarting(&starting(view, false), &mut token)?;

        let weak = Rc::downgrade(&view.0);
        web.cast::<ICoreWebView2_2>()?.add_DOMContentLoaded(
            &DOMContentLoadedEventHandler::create(Box::new(move |_, args| {
                if let Some(args) = args {
                    let mut id = 0;
                    args.NavigationId(&mut id)?;
                    guarded(&weak, |view| view.event(Event::DocumentLoaded(id)));
                }
                Ok(())
            })),
            &mut token,
        )?;

        let weak = Rc::downgrade(&view.0);
        web.add_NavigationCompleted(
            &NavigationCompletedEventHandler::create(Box::new(move |_, args| {
                if let Some(args) = args {
                    let event = completed(&args)
                        .map(Event::Completed)
                        .unwrap_or(Event::ProcessFailed);
                    guarded(&weak, |view| view.event(event));
                }
                Ok(())
            })),
            &mut token,
        )?;

        let weak = Rc::downgrade(&view.0);
        web.add_SourceChanged(
            &SourceChangedEventHandler::create(Box::new(move |_, _| {
                guarded(&weak, |view| view.event(Event::SourceChanged));
                Ok(())
            })),
            &mut token,
        )?;

        let weak = Rc::downgrade(&view.0);
        web.add_NewWindowRequested(
            &NewWindowRequestedEventHandler::create(Box::new(move |_, args| {
                if let Some(args) = args {
                    let allowed = guarded(&weak, |view| {
                        let mut user = BOOL::default();
                        let Ok(url) = string(|out| args.Uri(out)) else {
                            return false;
                        };
                        if secondary || args.IsUserInitiated(&mut user).is_err() {
                            return false;
                        }
                        let valid = user.as_bool() && !locked && web_url(&url);
                        view.handler()
                            .is_some_and(|h| h.new_window(view.clone(), url, user.as_bool()))
                            && valid
                            && view.visible()
                    });
                    if !allowed {
                        args.SetHandled(true)?;
                    }
                }
                Ok(())
            })),
            &mut token,
        )?;

        web.cast::<ICoreWebView2_18>()?
            .add_LaunchingExternalUriScheme(
                &LaunchingExternalUriSchemeEventHandler::create(Box::new(|_, args| {
                    if let Some(args) = args {
                        args.SetCancel(true)?;
                    }
                    Ok(())
                })),
                &mut token,
            )?;

        let weak = Rc::downgrade(&view.0);
        web.add_PermissionRequested(
            &PermissionRequestedEventHandler::create(Box::new(move |_, args| {
                if let Some(args) = args {
                    let allowed = !secondary
                        && !locked
                        && guarded(&weak, |view| {
                            view.visible() && view.handler().is_some_and(|h| h.permission(view))
                        });
                    if !allowed {
                        if let Ok(extra) = args.cast::<ICoreWebView2PermissionRequestedEventArgs3>()
                        {
                            // Denying a hidden-window request must not silently
                            // change a user's saved interactive site permissions.
                            let _ = extra.SetSavesInProfile(false);
                        }
                        args.SetState(COREWEBVIEW2_PERMISSION_STATE_DENY)?;
                    }
                }
                Ok(())
            })),
            &mut token,
        )?;

        let weak = Rc::downgrade(&view.0);
        web.add_ProcessFailed(
            &ProcessFailedEventHandler::create(Box::new(move |_, args| {
                if let Some(args) = args {
                    let mut kind = COREWEBVIEW2_PROCESS_FAILED_KIND_UNKNOWN_PROCESS_EXITED;
                    args.ProcessFailedKind(&mut kind)?;
                    if matches!(
                        kind,
                        COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED
                            | COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED
                    ) {
                        guarded(&weak, |view| view.event(Event::ProcessFailed));
                    }
                }
                Ok(())
            })),
            &mut token,
        )?;

        if !secondary {
            let weak = Rc::downgrade(&view.0);
            page.controller.inner.add_MoveFocusRequested(
                &MoveFocusRequestedEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args {
                        let mut reason = COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC;
                        args.Reason(&mut reason)?;
                        let previous = reason == COREWEBVIEW2_MOVE_FOCUS_REASON_PREVIOUS;
                        let handled = guarded(&weak, |view| {
                            if !view.visible() {
                                return false;
                            }
                            let host = &view.0.host;
                            if host.options.parent.is_some() {
                                view.event(Event::Focus { previous });
                                true
                            } else {
                                host.window.leave_web(previous)
                            }
                        });
                        if handled {
                            args.SetHandled(true)?;
                        }
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        }
        if locked {
            if let Ok(web) = web.cast::<ICoreWebView2_25>() {
                web.add_SaveAsUIShowing(
                    &SaveAsUIShowingEventHandler::create(Box::new(|_, args| {
                        if let Some(args) = args {
                            args.SetCancel(true)?;
                        }
                        Ok(())
                    })),
                    &mut token,
                )?;
            }
        }
        if options.frames && !secondary {
            web.add_FrameNavigationStarting(&starting(view, true), &mut token)?;
            let weak = Rc::downgrade(&view.0);
            web.cast::<ICoreWebView2_4>()?.add_FrameCreated(
                &FrameCreatedEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args {
                        track(&weak, args.Frame()?)?;
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        }
        if options.messages && !secondary {
            let weak = Rc::downgrade(&view.0);
            web.add_WebMessageReceived(
                &WebMessageReceivedEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args {
                        guarded(&weak, |view| {
                            if let Ok(text) = string(|out| args.TryGetWebMessageAsString(out)) {
                                if let Ok(source) = string(|out| args.Source(out)) {
                                    let files = files(&args).unwrap_or_default();
                                    view.event(Event::Message {
                                        source,
                                        text,
                                        files,
                                    });
                                }
                            }
                        });
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        }
    }
    if secondary || options.read_only {
        restrict_resources(view, page)?;
    }
    restrict_prompts(view, page, locked)?;
    Ok(())
}

// HTTP auth, client certificate selection and capture have separate native
// dialogs outside the ordinary WebView permission callback. A hidden sync or
// secondary reader must never leave a system prompt behind.
fn restrict_prompts(view: &Browser, page: &Page, locked: bool) -> ComResult<()> {
    let mut token = 0;
    let web = &page.web;
    let weak = Rc::downgrade(&view.0);
    let interactive = move || !locked && guarded(&weak, |v| v.visible());
    unsafe {
        let allowed = interactive.clone();
        web.cast::<ICoreWebView2_10>()?
            .add_BasicAuthenticationRequested(
                &BasicAuthenticationRequestedEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args.filter(|_| !allowed()) {
                        args.SetCancel(true)?;
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        let allowed = interactive.clone();
        web.cast::<ICoreWebView2_5>()?
            .add_ClientCertificateRequested(
                &ClientCertificateRequestedEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args.filter(|_| !allowed()) {
                        args.SetCancel(true)?;
                        args.SetHandled(true)?;
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        if let Ok(current) = web.cast::<ICoreWebView2_24>() {
            let allowed = interactive.clone();
            current.add_NotificationReceived(
                &NotificationReceivedEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args.filter(|_| !allowed()) {
                        args.SetHandled(true)?;
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        }
        if let Ok(current) = web.cast::<ICoreWebView2_27>() {
            current.add_ScreenCaptureStarting(
                &ScreenCaptureStartingEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args.filter(|_| !interactive()) {
                        args.SetCancel(true)?;
                        args.SetHandled(true)?;
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        }
    }
    Ok(())
}

fn files(args: &ICoreWebView2WebMessageReceivedEventArgs) -> ComResult<Vec<PathBuf>> {
    let mut paths = Vec::new();
    unsafe {
        let objects = args
            .cast::<ICoreWebView2WebMessageReceivedEventArgs2>()?
            .AdditionalObjects()?;
        let mut count = 0;
        objects.Count(&mut count)?;
        if count > 4096 {
            return Ok(Vec::new());
        }
        for index in 0..count {
            let file = objects
                .GetValueAtIndex(index)?
                .cast::<ICoreWebView2File>()?;
            let file = path(|out| file.Path(out))?;
            // Never partially accept a selection. The editor checks its count
            // against the signed-in document's message before persisting it.
            if !file.is_absolute() {
                return Ok(Vec::new());
            }
            paths.push(file);
        }
    }
    Ok(paths)
}

fn track(weak: &Weak<View>, frame: ICoreWebView2Frame) -> ComResult<()> {
    let mut token = 0;
    unsafe {
        let owner = weak.clone();
        frame.add_Destroyed(
            &FrameDestroyedEventHandler::create(Box::new(move |sender, _| {
                if let Some(sender) = sender {
                    guarded(&owner, |view| {
                        if let Ok(page) = view.page() {
                            page.frames.borrow_mut().retain(|frame| frame != &sender);
                        }
                    });
                }
                Ok(())
            })),
            &mut token,
        )?;
        let owner = weak.clone();
        frame.cast::<ICoreWebView2Frame2>()?.add_DOMContentLoaded(
            &FrameDOMContentLoadedEventHandler::create(Box::new(move |_, _| {
                guarded(&owner, |view| view.event(Event::FrameLoaded));
                Ok(())
            })),
            &mut token,
        )?;
        if let Ok(parent) = frame.cast::<ICoreWebView2Frame7>() {
            let owner = weak.clone();
            parent.add_FrameCreated(
                &FrameChildFrameCreatedEventHandler::create(Box::new(move |_, args| {
                    if let Some(args) = args {
                        track(&owner, args.Frame()?)?;
                    }
                    Ok(())
                })),
                &mut token,
            )?;
        }
    }
    guarded(weak, |view| {
        if let Ok(page) = view.page() {
            page.frames.borrow_mut().push(frame);
        }
    });
    Ok(())
}

fn restrict_resources(view: &Browser, page: &Page) -> ComResult<()> {
    let mut token = 0;
    let weak = Rc::downgrade(&view.0);
    let web = &page.web;
    unsafe {
        let blocked = page.environment.CreateWebResourceResponse(
            None,
            403,
            w!("Blocked"),
            w!("Cache-Control: no-store\r\n"),
        )?;
        web.add_WebResourceRequested(
            &WebResourceRequestedEventHandler::create(Box::new(move |_, args| {
                if let Some(args) = args {
                    let allowed = guarded(&weak, |view| {
                        let Ok(request) = args.Request() else {
                            return false;
                        };
                        let Ok(method) = string(|out| request.Method(out)) else {
                            return false;
                        };
                        if !matches!(method.as_str(), "GET" | "HEAD") {
                            return false;
                        }
                        let Ok(url) = string(|out| request.Uri(out)) else {
                            return false;
                        };
                        view.handler()
                            .is_some_and(|h| h.resource(view, url, method))
                    });
                    if !allowed {
                        args.SetResponse(&blocked)?;
                    }
                }
                Ok(())
            })),
            &mut token,
        )?;
        if let Ok(current) = web.cast::<ICoreWebView2_22>() {
            current.AddWebResourceRequestedFilterWithRequestSourceKinds(
                w!("*"),
                COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL,
                COREWEBVIEW2_WEB_RESOURCE_REQUEST_SOURCE_KINDS_ALL,
            )?;
        } else {
            web.AddWebResourceRequestedFilter(w!("*"), COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL)?;
        }
    }
    Ok(())
}
