//! Assignment detail and answering flows for the native desktop UI.
//!
//! The owner controls selection, confirmation dialogs, and the child HWND.
//! Forward course events to [Assignments::on_course] and call
//! [Assignments::poll] regularly, including while the detail pane is hidden.
//! DPAPI backups alone never count as course receipts.

#![forbid(unsafe_code)]

mod drafts;
mod media;
mod sessions;
mod store;
mod view;

pub use easyddl_mediabridge::Thumbnail;
pub use easyddl_work::{attachments, Section, WorkBrief};
pub use sessions::{CourseHost, Open};
pub use view::*;

use drafts::Drafts;
use easyddl_course_links::assignment_key;
use easyddl_domain::Item;
use media::Media;
use sessions::Session;
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    time::Instant,
};

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Notice {
    Changed,
    Status(String),
    FocusNext,
    FocusPrevious,
}

pub struct Assignments {
    view: View,
    drafts: Drafts,
    media: Media,
    sessions: HashMap<u64, Session>,
    active: Option<u64>,
    deferred_hide: Option<u64>,
    visible: bool,
    offline: bool,
    needs_content_online: bool,
    closed: bool,
    notices: Vec<Notice>,
}

impl Assignments {
    pub fn new(root: &Path) -> Self {
        Self {
            view: View::default(),
            drafts: Drafts::new(root),
            media: Media::new(root),
            sessions: HashMap::new(),
            active: None,
            deferred_hide: None,
            visible: true,
            offline: false,
            needs_content_online: false,
            closed: false,
            notices: Vec::new(),
        }
    }

    pub fn view(&self) -> &View {
        &self.view
    }

    /// Set this before selecting an item for an isolated local session. No new
    /// transfer, platform launch or content request will be started. Only a
    /// CourseHost explicitly marked synthetic can accept offline UI actions.
    pub fn set_offline(&mut self, offline: bool) {
        if self.offline == offline {
            return;
        }
        self.offline = offline;
        self.apply_network_mode();
        self.notices.push(Notice::Changed);
    }

    fn apply_network_mode(&mut self) {
        self.view.needs_content = self.needs_content_online && !self.offline;
        for row in &mut self.view.images {
            if self.offline && matches!(row.state, ImageState::Loading) {
                row.state = ImageState::Unavailable;
            } else if !self.offline
                && !row.href.is_empty()
                && matches!(row.state, ImageState::Unavailable)
            {
                row.state = ImageState::Loading;
            }
        }
    }

    /// Select an item or refresh it after a course read. Check
    /// needs_leave_confirmation before changing the selection.
    pub fn follow(&mut self, courses: &mut impl CourseHost, item: Option<&Item>) {
        if self.closed {
            return;
        }
        let key = item.and_then(key_for);
        let same =
            key.as_deref() == self.drafts.key() && item.is_some_and(|i| i.id == self.view.id);
        if !same {
            self.summary(courses);
        }
        let mut view = item
            .map(|i| View::for_item(i, key.is_some()))
            .unwrap_or_default();
        if same {
            view.inline_title = if self.view.inline_title.is_some() && !self.view.is_preview {
                Some(view.title.clone())
            } else {
                self.view.inline_title.clone()
            };
            view.is_preview = self.view.is_preview;
        }
        let editing = key.is_some() && item.is_some_and(|item| !item.closed());
        self.drafts.follow(key.as_deref(), editing);
        self.media.bind(&mut view, &self.view);
        self.needs_content_online = view.needs_content;
        self.view = view;
        if self.offline {
            self.apply_network_mode();
        }
        self.sync_view();
    }

    fn sync_view(&mut self) {
        self.drafts.update_view(&mut self.view, &mut self.notices);
    }

    fn edit(
        &mut self,
        change: impl FnOnce(&mut Drafts) -> Result<(), String>,
    ) -> Result<(), String> {
        if self.closed || self.active.is_some() {
            return Err("请先返回事项摘要。".into());
        }
        let result = change(&mut self.drafts);
        self.sync_view();
        result
    }

    pub fn set_text(&mut self, text: String) -> Result<(), String> {
        self.edit(|drafts| drafts.set_text(text))
    }

    pub fn add_files(&mut self, paths: &[PathBuf]) -> Result<(), String> {
        self.edit(|drafts| drafts.add_files(paths))
    }

    pub fn remove_file(&mut self, index: usize) -> Result<(), String> {
        self.edit(|drafts| drafts.remove_file(index))
    }

    pub fn retry_read(&mut self) -> Result<(), String> {
        self.edit(Drafts::retry_read)
    }

    pub fn toggle_archive(&mut self) -> Result<(), String> {
        self.edit(Drafts::toggle_archive)
    }

    pub fn retry_image(&mut self, index: usize) -> Result<(), String> {
        if self.offline {
            return Err("离线时无法加载作业图片。".into());
        }
        let image = self
            .view
            .images
            .get_mut(index)
            .filter(|row| !row.href.is_empty() && matches!(row.state, ImageState::Unavailable))
            .ok_or("图片暂时无法重新加载。")?;
        image.state = ImageState::Loading;
        self.notices.push(Notice::Changed);
        Ok(())
    }

    /// The UI must first obtain a destination through the Save As dialog.
    pub fn download(&mut self, index: usize, destination: &Path) -> Result<(), String> {
        if self.offline {
            return Err("离线时无法下载作业附件。".into());
        }
        let status = self.media.download(&mut self.view, index, destination)?;
        self.notices.push(Notice::Status(status));
        self.notices.push(Notice::Changed);
        Ok(())
    }

    pub fn downloading(&self) -> bool {
        self.media.downloading()
    }

    pub fn poll(&mut self) -> Vec<Notice> {
        if !self.closed {
            self.drafts.poll(Instant::now());
            self.sync_view();
            self.media.poll(
                &mut self.view,
                self.visible && !self.offline,
                &mut self.notices,
            );
        }
        let mut changed = false;
        let mut results = std::mem::take(&mut self.notices);
        results.retain(|event| *event != Notice::Changed || !std::mem::replace(&mut changed, true));
        results
    }

    pub fn needs_leave_confirmation(&self) -> bool {
        self.drafts.selected_dirty()
            || self
                .active
                .and_then(|id| self.sessions.get(&id))
                .is_some_and(|session| session.dirty)
    }

    /// Combine with Courses::unsaved() for separate official windows.
    pub fn needs_exit_confirmation(&self) -> bool {
        self.drafts.unconfirmed() || self.sessions.values().any(|session| session.dirty)
    }

    pub fn can_standby(&self) -> bool {
        !self.closed
            && self.active.is_none()
            && self.sessions.is_empty()
            && !self.media.downloading()
            && self.drafts.can_standby()
    }

    /// Called after deletion of a homework item. Never removes the official
    /// editor's independent per-question backups or any original attachments.
    pub fn discard(&mut self, courses: &mut impl CourseHost, link: &str) -> Result<(), String> {
        let Some(key) = assignment_key(link) else {
            return Ok(());
        };
        if self.drafts.key() == Some(&key) {
            self.summary(courses);
            self.view = View::default();
            self.needs_content_online = false;
        }
        self.sessions.retain(|id, session| {
            if session.key == key {
                courses.close(*id);
                false
            } else {
                true
            }
        });
        let result = self.drafts.discard(&key);
        self.sync_view();
        result
    }

    /// Wait for the ordered draft queue. Retain the current form if this
    /// returns an error and let the user retry before the app exits.
    pub fn flush(&mut self) -> Result<(), String> {
        let result = self.drafts.flush();
        self.sync_view();
        result
    }

    /// Call after handling the unsaved-work prompt, before shutting down Courses.
    pub fn close(&mut self, courses: &mut impl CourseHost) -> Result<(), String> {
        if self.closed {
            return Ok(());
        }
        self.flush()?;
        self.summary(courses);
        for (id, _) in self.sessions.drain() {
            courses.close(id);
        }
        self.drafts.clear();
        self.deferred_hide = None;
        self.view = View::default();
        self.needs_content_online = false;
        self.closed = true;
        Ok(())
    }
}
