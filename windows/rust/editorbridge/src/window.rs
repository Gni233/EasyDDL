use std::{
    borrow::Cow,
    cell::{OnceCell, RefCell},
    future::Future,
    path::{Path, PathBuf},
    rc::Rc,
    time::{Duration, Instant},
};

use easyddl_browser::{
    open, Browser, Button, Completed, Download, DownloadAction, Event, Handler, Navigation, Options,
};
use easyddl_course_links::authentication_page;
use easyddl_coursebridge::{
    is_provider, is_work_page, issued_answer_of, parse_receipt_page, same_work, secure_target,
    Target, WorkLinks,
};
use serde_json::{json, Value};
use url::Url;

use crate::{
    editor::{Action, Editor},
    protocol::{emit, send_status, NativeDraft, ACTION_UNAVAILABLE, SAVE_FAILED},
    receipts::{self, flag, Proof},
    scripts::{self, Document, DETAIL},
    session::Session,
    store::{token, Store},
};

const BACK: u16 = 101;

pub(crate) fn run(
    profile: &Path,
    reference: &str,
    key: &str,
    attachment: &str,
    parent: Option<(isize, u32)>,
) -> Result<i32, String> {
    let directory = profile.parent().ok_or("无法打开课程数据目录。")?;
    let inline = parent.is_some();
    let mut options = Options::new(profile);
    options.title = if attachment.is_empty() {
        "EasyDDL · 作业详情"
    } else {
        "EasyDDL · 作业附件"
    }
    .into();
    options.size = (1100, 790);
    options.min_size = (670, 480);
    options.parent = parent;
    options.stdin = true;
    options.visible = !inline;
    options.messages = inline;
    options.timeout_ms = 30_000;
    if inline {
        options.tick_ms = 2_000;
    } else {
        options.toolbar = vec![Button::new(BACK, "返回 EasyDDL")];
        options.status = Some("正在打开作业…".into());
    }
    let window = Window(Rc::new(Bridge {
        inline,
        reference: reference.into(),
        links: WorkLinks::new(directory),
        store: (!key.is_empty()).then(|| Store::new(directory, key)),
        target: OnceCell::new(),
        session: RefCell::new(Session::new(attachment.into())),
    }));
    open(options, window)
}

struct Bridge {
    inline: bool,
    reference: String,
    links: WorkLinks,
    store: Option<Store>,
    target: OnceCell<Target>,
    session: RefCell<Session>,
}

#[derive(Clone)]
struct Window(Rc<Bridge>);

fn login_page(address: &str) -> bool {
    authentication_page(address)
        || Url::parse(address).ok().is_some_and(|url| {
            url.host_str().is_some_and(|h| {
                h.starts_with("passport") || matches!(h, "sep.ucas.ac.cn" | "sep.ucas.edu.cn")
            })
        })
}

fn matches_work(reference: &str, page: &str) -> bool {
    same_work(reference, page, false) || issued_answer_of(reference, page)
}

fn destination(url: &str) -> Option<Cow<'_, str>> {
    // The generic HTTPS passport can still need a campus-specific handoff.
    let target = secure_target(url).map_or(Cow::Borrowed(url), Cow::Owned);
    is_provider(&target).then_some(target)
}

impl Window {
    fn later<F>(&self, view: &Browser, work: impl FnOnce(Self, Browser) -> F)
    where
        F: Future<Output = ()> + 'static,
    {
        view.spawn(work(self.clone(), view.clone()));
    }

    // Never hold a mutable session borrow over a browser call or an await.
    fn update<T>(&self, f: impl FnOnce(&mut Session) -> T) -> T {
        let mut session = self.0.session.borrow_mut();
        let result = f(&mut session);
        let reports = session.reports();
        drop(session);
        for report in reports {
            emit(report);
        }
        result
    }

    fn current(&self, view: &Browser, navigation: u64, address: &str) -> bool {
        !view.closed() && view.source() == address && self.0.session.borrow().current(navigation)
    }

    fn bound(&self, view: &Browser, document: &Document) -> bool {
        self.current(view, document.navigation, &document.address)
            && self.0.session.borrow().draft.as_ref() == Some(document)
    }

    fn fail(&self, view: &Browser) {
        self.update(|state| {
            state.flush();
            state.release();
            state.reject_pending();
        });
        emit("WORK_ERROR");
        if self.0.inline {
            view.close(1);
        } else {
            view.status("无法打开作答页，可以重新同步课程作业后重试。");
        }
    }

    async fn ready(self, view: Browser) {
        let target = self.0.links.resolve(&view, &self.0.reference).await;
        if view.closed() {
            return;
        }
        view.cancel_timeout();
        let Some(target) = target.filter(|t| {
            matches_work(&self.0.reference, &t.reference)
                && same_work(&t.reference, &t.address, true)
        }) else {
            view.status("作业入口需要刷新。返回 EasyDDL，打开课程平台同步一次。");
            emit("WORK_STALE");
            return;
        };
        let address = target.address.clone();
        if self.0.target.set(target).is_err() || view.navigate(&address).is_err() {
            self.fail(&view);
        } else {
            emit("WORK_READY");
        }
    }

    fn source_changed(&self, source: &str) {
        self.update(|state| {
            if state
                .returned
                .as_ref()
                .is_some_and(|s| !s.matching_landing(source))
            {
                state.release();
            }
        });
    }

    fn input(&self, view: &Browser, line: &str) {
        if let Some(payload) = line.strip_prefix("draft ") {
            if self.0.inline && !self.0.session.borrow().returning {
                if let Some(draft) = NativeDraft::decode(payload) {
                    self.update(|s| s.queue(draft));
                    self.flush_draft(view);
                }
            }
            return;
        }
        self.source_changed(&view.source());
        self.update(|state| state.submission_command(line, self.0.store.as_ref()));
    }

    fn flush_draft(&self, view: &Browser) {
        let Some(doc) = self.0.session.borrow().draft.clone() else {
            return;
        };
        if !self.bound(view, &doc) {
            return;
        }
        let Some(draft) = self.update(|state| state.take_pending(&doc)) else {
            return;
        };
        self.later(view, move |window, view| async move {
            let current =
                || window.bound(&view, &doc) && window.0.session.borrow().transferring(&draft.id);
            if !doc.transfer(&view, &draft, current).await {
                window.update(|state| state.rejected(&draft.id));
            } else if draft.requested_action().is_some()
                && current()
                && !doc.send_answer(&view, &draft).await
                && current()
            {
                emit(format!("{ACTION_UNAVAILABLE}\t{}", draft.id));
            }
        });
    }

    fn message(&self, view: &Browser, source: &str, text: &str, files: &[PathBuf]) {
        if source != view.source() {
            return;
        }
        let Some(doc) = self.0.session.borrow().draft.clone() else {
            return;
        };
        let Some(action) = self.update(|s| s.receive(source, text, files)) else {
            return;
        };
        self.later(view, move |window, view| async move {
            let current = || window.bound(&view, &doc);
            match action {
                // One timer per typing burst. The deadline moves on each edit,
                // without waking every idle or hidden WebView ten times a second.
                Action::ScheduleWrite => loop {
                    if !current() {
                        break;
                    }
                    let deadline = window
                        .0
                        .session
                        .borrow()
                        .editor
                        .as_ref()
                        .and_then(Editor::next_write);
                    let Some(deadline) = deadline else { break };
                    let remaining = deadline.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        window.update(Session::flush);
                        break;
                    }
                    view.delay(remaining.as_nanos().div_ceil(1_000_000) as u64)
                        .await;
                },
                Action::Restore(restore) => {
                    let accepted = doc.restore(&view, &restore, current).await;
                    if current() {
                        window.update(|s| {
                            if let Some(editor) = &mut s.editor {
                                editor.restored(&restore, accepted);
                            }
                        });
                    }
                }
                Action::Prepared { id, attempt } => {
                    let prepared = || {
                        attempt.as_ref().is_some_and(|attempt| {
                            window
                                .0
                                .session
                                .borrow()
                                .editor
                                .as_ref()
                                .is_some_and(|e| e.prepared(attempt))
                        })
                    };
                    // Leave ample time for the page's 450 ms checkpoint timer.
                    let started = Instant::now();
                    while started.elapsed() < Duration::from_millis(200)
                        && current()
                        && prepared()
                        && attempt.as_ref().is_some_and(|s| !s.recorded.get())
                    {
                        view.delay(10).await;
                    }
                    if current() {
                        let payload = json!({"id":id,"ready":prepared()});
                        doc.invoke(&view, "submitPrepared", &payload).await;
                    }
                }
            }
        });
    }

    fn tick(&self, view: &Browser) {
        self.update(Session::tick);
        if !view.visible() {
            return;
        }
        let (navigation, address) = {
            let mut state = self.0.session.borrow_mut();
            let Some(navigation) = state.navigation else {
                return;
            };
            if state.returning || state.reading || state.returned.is_some() {
                return;
            }
            let Some(address) = state.poll_page.clone() else {
                return;
            };
            state.reading = true;
            (navigation, address)
        };
        self.later(view, move |window, view| async move {
            if window.current(&view, navigation, &address) && view.visible() {
                if let Some(raw) = scripts::eval(&view, &address, DETAIL).await {
                    if window.current(&view, navigation, &address)
                        && parse_receipt_page(&raw).is_some()
                    {
                        window.update(|s| s.publish(raw));
                    }
                }
            }
            window.0.session.borrow_mut().reading = false;
        });
    }

    async fn receipt(
        &self,
        view: &Browser,
        navigation: u64,
        address: &str,
        kind: &str,
        proof: &Value,
    ) -> bool {
        let Some(attempt) = self.0.session.borrow().returned.clone() else {
            return false;
        };
        let reader = Proof {
            view,
            reference: &self.0.reference,
            address,
            navigation,
            attempt,
        };
        let confirmed = reader.offer(kind, proof).await;
        self.update(|state| {
            if state.current(navigation) {
                state.release();
            }
        });
        confirmed
    }

    async fn work_page(&self, view: &Browser, navigation: u64, address: &str) {
        let current = || self.current(view, navigation, address);
        if self.0.session.borrow().returned.is_some() {
            for _ in 0..5 {
                if !current() {
                    return;
                }
                let result = scripts::eval(view, address, DETAIL).await;
                if !current() {
                    return;
                }
                if let Some(detail) = result.as_deref().and_then(parse_receipt_page) {
                    if detail.get("receipt").is_some_and(Value::is_object) {
                        self.receipt(view, navigation, address, "detail", &detail)
                            .await;
                        break;
                    }
                }
                view.delay(350).await;
            }
            if !current() {
                return;
            }
            self.update(Session::release);
        }
        let attachment = self.0.session.borrow().attachment.clone();
        if !attachment.is_empty() {
            let expression = scripts::attachment_script(&attachment);
            for _ in 0..7 {
                if !current() {
                    return;
                }
                if scripts::eval(view, address, &expression).await.as_deref() == Some("true") {
                    if current() {
                        self.0.session.borrow_mut().attachment.clear();
                    }
                    break;
                }
                view.delay(350).await;
            }
        }
        // The stand-alone platform window uses the original official controls.
        if !self.0.inline || !current() {
            return;
        }
        let Ok(token) = token() else {
            emit(SAVE_FAILED);
            self.update(Session::reject_pending);
            return;
        };
        let doc = Document {
            navigation,
            address: address.into(),
            token,
        };
        if !doc.install(view).await {
            if current() {
                emit(SAVE_FAILED);
                self.update(Session::reject_pending);
            }
            return;
        }
        if !current() {
            return;
        }
        let editor = match self.0.store.clone().map(Editor::new).transpose() {
            Ok(editor) => editor,
            Err(_) => {
                emit(SAVE_FAILED);
                None
            }
        };
        let offer = editor.as_ref().map(Editor::offer);
        self.update(|s| {
            s.draft = Some(doc.clone());
            s.editor = editor;
        });
        if let Some(offer) = offer {
            if !doc.invoke(view, "offer", &offer).await && current() {
                emit(SAVE_FAILED);
            }
        }
        if current() {
            self.flush_draft(view);
        }
    }

    async fn completed(self, view: Browser, done: Completed) {
        let navigation = done.id;
        if !self.0.session.borrow().current(navigation) {
            return;
        }
        if !done.success {
            self.update(Session::release);
            if !done.canceled {
                self.fail(&view);
            }
            return;
        }
        self.0.session.borrow_mut().last_upgrade = None;
        let address = view.source();
        if !is_provider(&address) {
            self.update(Session::release);
            return;
        }
        let Some(target) = self.0.target.get() else {
            return;
        };
        if login_page(&address) {
            self.update(|s| {
                s.release();
                s.signed_in_again = true;
            });
            view.status("请在此窗口完成学校认证。");
            if self.0.inline {
                emit("WORK_LOGIN");
            }
            return;
        }
        let work_page = is_work_page(&address);
        let resume = self.update(|s| s.resume_after_login(work_page));
        if resume {
            if view.navigate(&target.address).is_err() {
                self.fail(&view);
            }
            return;
        }
        if work_page && !matches_work(&target.reference, &address) {
            // A provider redirect can land on a different student's answer or
            // assignment. Never expose this window's draft or claim a receipt.
            self.update(|s| {
                s.release();
                s.reject_pending();
            });
            return;
        }
        let left_work = self.update(|s| {
            let left = s.was_on_work && !work_page;
            s.was_on_work = work_page;
            s.opened |= work_page;
            left
        });
        let current = || self.current(&view, navigation, &address);
        let status;
        let expression = if work_page {
            self.work_page(&view, navigation, &address).await;
            if !current() {
                return;
            }
            // Avoid publishing an early detail event while the parent is
            // still comparing a return receipt to its pre-submit baseline.
            self.0.session.borrow_mut().poll_page = Some(address.clone());
            DETAIL
        } else {
            status = scripts::status_script();
            &status
        };
        for _ in 0..6 {
            if !current() {
                return;
            }
            let raw = scripts::eval(&view, &address, expression).await;
            if !current() {
                return;
            }
            if let Some(raw) = raw.filter(|raw| raw != "null") {
                if let Some(page) = parse_receipt_page(&raw) {
                    if work_page {
                        view.status("");
                        self.update(|s| s.publish(raw));
                    } else {
                        let confirmed = self
                            .receipt(&view, navigation, &address, "list", &page)
                            .await;
                        if !current() {
                            return;
                        }
                        if !flag(&page, "earlier") && !flag(&page, "more") {
                            send_status(&[page]);
                        } else if self.0.inline && left_work && !confirmed {
                            emit("WORK_RETURN");
                        }
                        self.update(Session::release);
                    }
                    return;
                }
            }
            view.delay(500).await;
        }
        if current() {
            if work_page && self.0.session.borrow().previous_detail.is_none() {
                view.status("请核对官方页面提示。入口失效时可返回 EasyDDL 重新同步。");
            }
            if self.0.inline && left_work {
                emit("WORK_RETURN");
            }
            self.update(Session::release);
        }
    }

    async fn check_return(self, view: Browser, deadline: Instant) {
        if let Some(target) = self.0.target.get() {
            if let Some(start) = self.0.links.receipt_list(&view, &target.reference).await {
                if let Some(pages) = receipts::on_return(&view, &start, deadline).await {
                    if !view.closed() && Instant::now() < deadline {
                        send_status(&pages);
                    }
                }
            }
        }
        view.close(0);
    }
}

impl Handler for Window {
    fn navigation(&self, view: Browser, nav: Navigation) -> bool {
        if self.0.session.borrow().returning || self.0.target.get().is_none() {
            return false;
        }
        let Some(target) = destination(&nav.url) else {
            return false;
        };
        let Cow::Owned(secure) = target else {
            self.update(|s| s.navigate(nav.id));
            return true;
        };
        let (previous, repeated) = self.update(|state| {
            let repeated = state.last_upgrade.replace(secure.clone()).as_ref() == Some(&secure);
            (state.navigation, repeated)
        });
        if repeated {
            self.fail(&view);
            return false;
        }
        self.later(&view, move |window, view| async move {
            let allowed = {
                let state = window.0.session.borrow();
                !state.returning
                    && state.navigation == previous
                    && state.last_upgrade.as_ref() == Some(&secure)
            };
            if allowed && view.navigate(&secure).is_err() {
                window.fail(&view);
            }
        });
        false
    }

    fn new_window(&self, view: Browser, url: String, user: bool) -> bool {
        user && view.visible() && !self.0.session.borrow().returning && is_provider(&url)
    }

    fn permission(&self, view: Browser) -> bool {
        // Keep the standard WebView2 permission prompt on the interactive page.
        view.visible() && is_provider(&view.source()) && !self.0.session.borrow().returning
    }

    fn download(&self, view: Browser, download: Download) -> DownloadAction {
        let address = download.url.strip_prefix("blob:").unwrap_or(&download.url);
        if view.visible() && !self.0.session.borrow().returning && is_provider(address) {
            DownloadAction::Default
        } else {
            DownloadAction::Cancel
        }
    }

    fn closing(&self, view: Browser) -> bool {
        if self.0.session.borrow().returning {
            return false;
        }
        self.update(Session::flush);
        if self.0.inline || !self.0.session.borrow().opened {
            return true;
        }
        let (dirty, backed_up) = {
            let state = self.0.session.borrow();
            (
                state.dirty,
                state.editor.as_ref().is_some_and(Editor::backed_up),
            )
        };
        let message = if backed_up {
            "已保存本机草稿，下次打开这项作业可以继续编辑。"
        } else {
            "关闭后，尚未保存在本机的编辑会丢失。确定关闭吗？"
        };
        if dirty && !view.confirm_yes_no("作答未保存", message) {
            return false;
        }
        self.update(|s| {
            s.returning = true;
            s.release();
        });
        emit("WORK_RETURN");
        view.hide();
        let deadline = Instant::now() + Duration::from_secs(20);
        // Guard the entire operation, including creating the hidden controller
        // and reading cookies, even if a WebView2 callback never arrives.
        self.later(&view, |_, view| async move {
            view.delay(20_000).await;
            view.close(0);
        });
        self.later(&view, move |window, view| {
            window.check_return(view, deadline)
        });
        false
    }

    fn event(&self, view: Browser, event: Event) {
        match event {
            Event::Ready => self.later(&view, Window::ready),
            Event::Completed(done) => {
                self.later(&view, move |window, view| window.completed(view, done))
            }
            Event::SourceChanged => self.source_changed(&view.source()),
            Event::Message {
                source,
                text,
                files,
            } => self.message(&view, &source, &text, &files),
            Event::Input(line) => self.input(&view, &line),
            Event::Eof => self.update(|s| {
                s.returning = true;
                s.flush();
                s.release();
            }),
            Event::Focus { previous } if self.0.inline && view.visible() => {
                emit(if previous {
                    "WORK_FOCUS_PREVIOUS"
                } else {
                    "WORK_FOCUS_NEXT"
                });
            }
            Event::Tick if self.0.inline => self.tick(&view),
            Event::ProcessFailed => self.fail(&view),
            Event::Timeout => {
                self.fail(&view);
                view.close(1);
            }
            Event::Button(BACK) if self.closing(view.clone()) => view.close(0),
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn campus_login_is_upgraded_before_the_provider_check() {
        let campus = "https://passport2.chaoxing.com/login?fid=35014&refer=https%3A%2F%2Fmooc.ucas.edu.cn%2Fwork%2Flist";
        let Some(Cow::Owned(secure)) = destination(campus) else {
            panic!()
        };
        assert!(secure.starts_with("https://passport.mooc.ucas.edu.cn/login?"));
        assert!(matches!(destination(&secure), Some(Cow::Borrowed(_))));
        assert!(login_page(&secure));
        assert!(login_page("https://sso.chaoxing.com/login"));
        assert!(!login_page("https://mooc.ucas.edu.cn/work/list"));
        assert!(destination("https://mooc.ucas.edu.cn.example.invalid/").is_none());
        assert!(destination("http://outside.invalid/").is_none());
        assert!(destination("file:///test").is_none());
    }

    #[test]
    fn issued_answers_require_a_stable_course_class_and_assignment() {
        let original =
            "https://mooc.ucas.edu.cn/work/task?courseId=3&classId=4&workId=5&answerId=0";
        let issued =
            "https://mooc.ucas.edu.cn/work/detail?courseId=3&classId=4&workId=5&answerId=22";
        assert!(matches_work(original, issued));
        for field in ["courseId=3", "classId=4", "workId=5"] {
            assert!(!matches_work(
                original,
                &issued.replace(field, &format!("{field}9"))
            ));
        }
        assert!(!matches_work(
            issued,
            &issued.replace("answerId=22", "answerId=23")
        ));
    }
}
