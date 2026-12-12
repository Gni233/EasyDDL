//! Course session ownership, child-window controls and draft handoff receipts.

use crate::{store::Draft, view::key_for, Assignments, Notice};
use base64::{engine::general_purpose::STANDARD, Engine};
use easyddl_courses::{Courses, Event, COMMAND_RETRY, MAX_DRAFT_JSON};
use easyddl_domain::Inbox;
use serde::Serialize;
use windows_core::GUID;

const MAX_SESSIONS: usize = 8;
const STALE: &str = "作业入口已变更，请重新打开这项作业。";
const NO_INLINE: &str = "内嵌作答暂不可用，草稿仍在事项摘要。可以重新打开作答区。";
const NO_PREVIEW: &str = "暂时无法预览附件。";
const PENDING: &str = "请在平台作答区确认所选操作，草稿仍保留。";

/// The real implementation is Courses. Tests can inspect the complete session
/// protocol without opening a platform window or accessing any account.
pub trait CourseHost {
    /// Only a local fixture which cannot reach the network should opt in.
    fn synthetic(&self) -> bool {
        false
    }

    fn assignment(
        &mut self,
        inbox: &Inbox,
        id: i64,
        hwnd: isize,
        attachment: &str,
    ) -> Result<u64, String>;
    fn preview(&mut self, address: &str, hwnd: isize) -> Result<u64, String>;
    fn command(&self, token: u64, command: &str) -> Result<(), String>;
    fn close(&mut self, token: u64);
}

impl CourseHost for Courses {
    fn assignment(
        &mut self,
        inbox: &Inbox,
        id: i64,
        hwnd: isize,
        attachment: &str,
    ) -> Result<u64, String> {
        Courses::assignment(self, inbox, id, hwnd, attachment)
    }
    fn preview(&mut self, address: &str, hwnd: isize) -> Result<u64, String> {
        Courses::preview(self, address, hwnd)
    }
    fn command(&self, token: u64, command: &str) -> Result<(), String> {
        Courses::command(self, token, command)
    }
    fn close(&mut self, token: u64) {
        Courses::close(self, token)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Open {
    /// View the official page. Never pass a local answer or attachment here.
    Inline,
    /// Explicitly request a platform draft save.
    Save,
    /// Only after an affirmative response to SUBMIT_PROMPT.
    SubmitConfirmed,
    /// Open a separate window without transferring a local answer.
    Platform,
}

impl Open {
    fn action(self) -> Option<&'static str> {
        match self {
            Self::Save => Some("save"),
            Self::SubmitConfirmed => Some("submit"),
            _ => None,
        }
    }
}

struct Transfer {
    id: String,
    revision: u64,
    draft: Draft,
}

impl Transfer {
    fn prepare(editor: &crate::Editor, action: &'static str) -> Result<(Self, String), String> {
        #[derive(Serialize)]
        struct Payload<'a> {
            id: &'a str,
            #[serde(flatten)]
            draft: &'a Draft,
            action: &'static str,
        }
        let guid = GUID::new().map_err(|_| "无法创建新的草稿标识。")?;
        let id = format!("{guid:?}").to_ascii_lowercase();
        let draft = Draft::from(editor);
        let payload = Payload {
            id: &id,
            draft: &draft,
            action,
        };
        let raw = serde_json::to_vec(&payload).map_err(|_| NO_INLINE)?;
        // Larger answers still belong in the local DPAPI store. Never
        // truncate the user's text or omit a file to fit a protocol line.
        if raw.len() > MAX_DRAFT_JSON {
            return Err(
                "作答内容超出内嵌传输限制，本机草稿仍保留。请在平台页面中继续作答。".into(),
            );
        }
        let command = format!("draft {}", STANDARD.encode(raw));
        Ok((
            Self {
                id,
                revision: editor.revision,
                draft,
            },
            command,
        ))
    }
}

pub(super) struct Session {
    pub key: String,
    pub dirty: bool,
    hwnd: isize,
    backed_up: bool,
    transfer: Option<Transfer>,
}

impl Session {
    fn matches(&self, id: &str) -> bool {
        self.transfer
            .as_ref()
            .is_some_and(|transfer| transfer.id == id)
    }
}

impl Assignments {
    /// Check the answer before displaying a submit confirmation dialog. Open
    /// checks again to catch files deleted while the dialog was displayed.
    pub fn validate_send(&mut self) -> Result<(), String> {
        self.drafts.refresh_files();
        self.sync_view();
        let editor = self.view.editor.as_ref().ok_or(STALE)?;
        if editor.loading {
            return Err(if editor.error.is_empty() {
                "正在读取本机草稿…".into()
            } else {
                editor.error.clone()
            });
        }
        if !editor.dirty || (editor.files.is_empty() && editor.text.trim().is_empty()) {
            return Err("请先输入答案或添加附件。".into());
        }
        if editor.files.iter().any(|f| !f.available) {
            return Err("有附件的原文件不可用，请重新添加或移除后再试。".into());
        }
        Ok(())
    }

    pub fn open(
        &mut self,
        courses: &mut impl CourseHost,
        inbox: &Inbox,
        hwnd: isize,
        open: Open,
    ) -> Result<(), String> {
        if self.offline != courses.synthetic() {
            return Err("离线时无法打开课程平台。".into());
        }
        let key = self.drafts.key().ok_or(STALE)?.to_owned();
        let item = inbox
            .item(self.view.id)
            .filter(|item| {
                key_for(item).as_deref() == Some(&key)
                    && item.closed() == self.view.editor.is_none()
            })
            .ok_or(STALE)?;
        if self.closed || !self.view.embedded {
            return Err(STALE.into());
        }
        if open == Open::Platform {
            return self.platform(courses, inbox);
        }
        if !self.visible {
            return Err("请先返回作业详情。".into());
        }
        if open.action().is_some() && item.closed() {
            return Err("这项作业已处理，请先查看平台记录。".into());
        }
        if open.action().is_some() {
            self.validate_send()?;
        }
        if self.view.is_preview {
            self.summary(courses);
        }
        self.hide_previous(courses)?;
        let existing = self.sessions.iter().find(|(_, session)| session.key == key);
        if existing.is_some_and(|(id, session)| self.active == Some(*id) && session.hwnd == hwnd) {
            return if open.action().is_some() {
                Err(PENDING.into())
            } else {
                Ok(())
            };
        }
        let pending = existing.is_some_and(|(_, session)| session.transfer.is_some());
        let transfer = match (&self.view.editor, open.action()) {
            (Some(editor), Some(action)) if editor.dirty && !pending => {
                self.drafts.dispatch(&key)?;
                Some(Transfer::prepare(editor, action)?)
            }
            _ => None,
        };
        let token = match self.session(courses, inbox, &key, hwnd) {
            Ok(token) => token,
            Err(error) => {
                // No automatic fallback may silently leave a staged draft behind.
                if open == Open::Inline && !self.drafts.has_draft(&key) {
                    return self.platform(courses, inbox);
                }
                return Err(error);
            }
        };
        self.active = Some(token);
        self.view.inline_title = Some(self.view.title.clone());
        self.view.is_preview = false;
        self.notices.push(Notice::Changed);
        if let Err(error) = self.send(courses, token, "show") {
            if self.active == Some(token) {
                self.clear_inline();
            }
            return Err(error);
        }
        if let Some((transfer, command)) = transfer {
            if let Err(error) = self.send(courses, token, &command) {
                self.summary(courses);
                return Err(error);
            }
            if let Some(session) = self.sessions.get_mut(&token) {
                session.transfer = Some(transfer);
            }
        } else if pending && open.action().is_some() {
            self.notices.push(Notice::Status(PENDING.into()));
        }
        self.send(courses, token, "resize")
    }

    fn platform(&mut self, courses: &mut impl CourseHost, inbox: &Inbox) -> Result<(), String> {
        courses.assignment(inbox, self.view.id, 0, "")?;
        self.notices
            .push(Notice::Status("正在打开作业详情…".into()));
        Ok(())
    }

    fn session(
        &mut self,
        courses: &mut impl CourseHost,
        inbox: &Inbox,
        key: &str,
        hwnd: isize,
    ) -> Result<u64, String> {
        if hwnd == 0 {
            return Err(NO_INLINE.into());
        }
        if let Some((&token, session)) =
            self.sessions.iter().find(|(_, session)| session.key == key)
        {
            if session.hwnd == hwnd {
                return Ok(token);
            }
            // A replacement HWND must never orphan an unconfirmed editor.
            if session.dirty || session.transfer.is_some() {
                return Err("原作答窗口仍有未确认的内容，请先返回该窗口。".into());
            }
            self.sessions.remove(&token);
            courses.close(token);
            if self.active == Some(token) {
                self.clear_inline();
            }
        }
        if self.sessions.len() >= MAX_SESSIONS {
            return Err("已打开多个作答页，草稿仍在事项摘要。".into());
        }
        let token = courses.assignment(inbox, self.view.id, hwnd, "")?;
        self.sessions.insert(
            token,
            Session {
                key: key.into(),
                hwnd,
                dirty: false,
                backed_up: false,
                transfer: None,
            },
        );
        Ok(token)
    }

    pub fn preview_file(
        &mut self,
        courses: &mut impl CourseHost,
        index: usize,
        hwnd: isize,
    ) -> Result<(), String> {
        let file = self
            .view
            .files
            .get(index)
            .filter(|f| f.previewable)
            .ok_or(NO_PREVIEW)?;
        self.preview(courses, file.name.clone(), file.preview_url.clone(), hwnd)
    }

    pub fn preview_image(
        &mut self,
        courses: &mut impl CourseHost,
        index: usize,
        hwnd: isize,
    ) -> Result<(), String> {
        let image = self.view.images.get(index).ok_or(NO_PREVIEW)?;
        self.preview(courses, "作业图片".into(), image.href.clone(), hwnd)
    }

    fn preview(
        &mut self,
        courses: &mut impl CourseHost,
        title: String,
        address: String,
        hwnd: isize,
    ) -> Result<(), String> {
        if self.offline != courses.synthetic() {
            return Err("离线时无法预览作业附件。".into());
        }
        if address.is_empty() || hwnd == 0 || self.closed || !self.visible {
            return Err(NO_PREVIEW.into());
        }
        self.summary(courses);
        self.hide_previous(courses)?;
        let token = courses.preview(&address, hwnd)?;
        self.active = Some(token);
        self.view.inline_title = Some(title);
        self.view.is_preview = true;
        self.notices.push(Notice::Changed);
        self.send(courses, token, "resize")
    }

    pub fn showing(&mut self, courses: &mut impl CourseHost, visible: bool) {
        self.visible = visible;
        if let Some(token) = self.active {
            let _ = self.send(courses, token, if visible { "show" } else { "hide" });
            if visible {
                self.resize(courses);
            }
        }
    }

    pub fn resize(&mut self, courses: &mut impl CourseHost) {
        if let Some(token) = self.active.filter(|_| self.visible) {
            let _ = self.send(courses, token, "resize");
        }
    }

    pub fn focus(&mut self, courses: &mut impl CourseHost) {
        if let Some(token) = self.active.filter(|_| self.visible) {
            let _ = self.send(courses, token, "focus");
        }
    }

    pub fn summary(&mut self, courses: &mut impl CourseHost) {
        let Some(token) = self.active else { return };
        if self.view.is_preview {
            courses.close(token);
        } else if self
            .send(courses, token, "hide")
            .is_err_and(|error| error == COMMAND_RETRY)
        {
            self.deferred_hide = Some(token);
        }
        if self.active == Some(token) {
            self.clear_inline();
        }
    }

    // A full command queue is transient. Do not destroy an unsaved WebView
    // to hide it. Finish hiding the previous child before sharing its HWND.
    fn hide_previous(&mut self, courses: &mut impl CourseHost) -> Result<(), String> {
        if let Some(token) = self
            .deferred_hide
            .take()
            .filter(|id| self.sessions.contains_key(id))
        {
            if let Err(error) = self.send(courses, token, "hide") {
                if error == COMMAND_RETRY {
                    self.deferred_hide = Some(token);
                    return Err(error);
                }
            }
        }
        Ok(())
    }

    fn clear_inline(&mut self) {
        self.active = None;
        self.view.inline_title = None;
        self.view.is_preview = false;
        self.notices.push(Notice::Changed);
    }

    fn send(
        &mut self,
        courses: &mut impl CourseHost,
        token: u64,
        command: &str,
    ) -> Result<(), String> {
        if self.offline == courses.synthetic() {
            match courses.command(token, command) {
                Ok(()) => return Ok(()),
                Err(error) if error == COMMAND_RETRY => {
                    return if matches!(command, "focus" | "resize") {
                        Ok(())
                    } else {
                        Err(error)
                    };
                }
                Err(_) => {}
            }
        }
        let preview = self.view.is_preview;
        courses.close(token);
        self.ended(token, false);
        Err(if preview { NO_PREVIEW } else { NO_INLINE }.into())
    }

    fn ended(&mut self, token: u64, stale: bool) {
        let session = self.sessions.remove(&token);
        if self.active != Some(token) {
            return;
        }
        let text = if stale {
            "作业入口需要更新，可以同步课程后重试。"
        } else if self.view.is_preview {
            NO_PREVIEW
        } else if session.as_ref().is_some_and(|s| s.backed_up) {
            "内嵌作答已中断，重新打开可恢复本机草稿。"
        } else if self.drafts.selected_dirty() {
            "内嵌作答已中断。事项摘要保留了本机草稿。"
        } else {
            "内嵌作答已中断，可以重新打开。"
        };
        self.notices.push(Notice::Status(text.into()));
        self.clear_inline();
    }

    /// The course service owns receipt checks. Only a matching typed handoff
    /// confirmation is allowed to retire a local answer. A generic clean event,
    /// a submission attempt or the end of a process is insufficient.
    pub fn on_course(&mut self, event: &Event) {
        match event {
            Event::Closed(token) => self.ended(*token, false),
            Event::Work(token, line) => self.on_work(*token, line),
            _ => {}
        }
    }

    fn on_work(&mut self, token: u64, line: &str) {
        let Some(session) = self.sessions.get_mut(&token) else {
            return;
        };
        let active = self.active == Some(token);
        let (kind, id) = line.split_once('\t').unwrap_or((line, ""));
        let text = match kind {
            "WORK_DRAFT_DIRTY" => {
                session.dirty = true;
                self.notices.push(Notice::Changed);
                return;
            }
            "WORK_DRAFT_CLEAN" => {
                session.dirty = false;
                self.notices.push(Notice::Changed);
                return;
            }
            "WORK_EDITOR_BACKED_UP" => {
                session.backed_up = true;
                return;
            }
            "WORK_EDITOR_UNSAVED" => {
                session.backed_up = false;
                return;
            }
            "WORK_NATIVE_DRAFT_CONFIRMED" if session.matches(id) => {
                if let Some(transfer) = session.transfer.take() {
                    if let Err(error) =
                        self.drafts
                            .confirm(&session.key, transfer.revision, transfer.draft)
                    {
                        self.notices.push(Notice::Status(error));
                    }
                }
                return;
            }
            "WORK_NATIVE_DRAFT_UNAVAILABLE" if session.matches(id) => {
                session.transfer = None;
                "当前作答页需要先核对题目或已有答案。事项摘要里的草稿已保留。"
            }
            "WORK_NATIVE_DRAFT_ACTION_UNAVAILABLE" if session.matches(id) => PENDING,
            "WORK_READY" => "",
            "WORK_LOGIN" => "请在作答区内完成课程平台登录。",
            "WORK_EDITOR_SAVE_FAILED" => "本机作答草稿暂时无法保存。",
            "WORK_EDITOR_UNMATCHED" => "本机草稿仍保留，当前课程页面暂时无法对应答题区。",
            "WORK_EDITOR_ATTACHMENT_UNAVAILABLE" => "这个附件暂时无法保留到下次打开。",
            "WORK_STALE" | "WORK_ERROR" | "WORK_INTERRUPTED" => {
                self.ended(token, kind == "WORK_STALE");
                return;
            }
            "WORK_FOCUS_NEXT" | "WORK_FOCUS_PREVIOUS" if active && self.visible => {
                self.notices.push(if kind == "WORK_FOCUS_NEXT" {
                    Notice::FocusNext
                } else {
                    Notice::FocusPrevious
                });
                return;
            }
            _ => return,
        };
        if active {
            self.notices.push(Notice::Status(text.into()));
        }
    }
}
