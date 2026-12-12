use super::{Actor, Assignment, Event};
use easyddl_assignments::Open;

impl Actor {
    pub(crate) fn select(&mut self, id: Option<i64>, now: i64) {
        let item = id.and_then(|id| self.book.value.item(id));
        self.selection = item.map(|i| i.id);
        self.work.follow(&mut self.sources.courses, item);
        self.update_work = true;
        let view = self.work.view();
        if view.needs_content && !self.config.offline && self.book.recovery.is_none() {
            // No renderer blocks on this request. Background synchronization
            // populates the same cache without a selection, when available.
            let _ = self
                .sources
                .courses
                .content(&self.book.value, view.id, false, now);
        }
    }

    pub(crate) fn answer(&mut self, id: i64, cmd: Assignment, now: i64) -> Result<(), String> {
        if self.selection != Some(id) || self.work.view().id != id {
            return Err("当前作业已切换，请重新选择。".into());
        }
        let inbox = &self.book.value;
        let courses = &mut self.sources.courses;
        let hwnd = self.config.child;
        self.update_work = true;
        match cmd {
            Assignment::Save => self.work.open(courses, inbox, hwnd, Open::Save)?,
            Assignment::SubmitRequested => {
                self.work.validate_send()?;
                let editor = self.work.view().editor.as_ref().ok_or("作业暂不可编辑。")?;
                // Describe exactly the revision being approved. Never show
                // absolute attachment paths in a confirmation or in logs.
                let mut preview = String::new();
                let text = editor.text.trim();
                if !text.is_empty() {
                    let mut chars = text.chars();
                    preview.extend(chars.by_ref().take(110));
                    if chars.next().is_some() {
                        preview.push('…');
                    }
                }
                if !editor.files.is_empty() {
                    if !preview.is_empty() {
                        preview.push_str("\n\n");
                    }
                    preview.push_str(&format!("附件 · {} 个", editor.files.len()));
                    for file in &editor.files {
                        preview.push('\n');
                        preview.push_str(&file.name);
                    }
                }
                self.out.send(Event::SubmitConfirm {
                    id,
                    revision: editor.revision,
                    preview,
                });
            }
            Assignment::SubmitConfirmed { revision } => {
                let ready = self
                    .work
                    .view()
                    .editor
                    .as_ref()
                    .is_some_and(|e| e.revision == revision && e.dirty && !e.loading);
                if !ready {
                    return Err("作答内容已更改，请重新确认提交。".into());
                }
                self.work
                    .open(courses, inbox, hwnd, Open::SubmitConfirmed)?;
            }
            Assignment::Platform => self.work.open(courses, inbox, 0, Open::Platform)?,
            Assignment::Inline => self.work.open(courses, inbox, hwnd, Open::Inline)?,
            Assignment::ShowArchive => self.work.toggle_archive()?,
            Assignment::SetText { sequence, text } => {
                if sequence > self.text_sequence {
                    self.text_sequence = sequence;
                    self.work.set_text(text)?;
                }
            }
            Assignment::Add(paths) => self.work.add_files(&paths)?,
            Assignment::Remove(index) => self.work.remove_file(index)?,
            Assignment::Review => {
                if self.config.offline {
                    return Err("离线时无法核对提交状态。".into());
                }
                courses.review(inbox, id, true, now)?;
                self.update_dashboard = true;
            }
            Assignment::Refresh => {
                if self.config.offline {
                    return Err("离线时无法查看课程平台。".into());
                }
                courses.content(inbox, id, true, now)?;
            }
            Assignment::RetryDraft => self.work.retry_read()?,
            Assignment::RetryImage(index) => self.work.retry_image(index)?,
            Assignment::PreviewFile(index) => self.work.preview_file(courses, index, hwnd)?,
            Assignment::PreviewImage(index) => self.work.preview_image(courses, index, hwnd)?,
            Assignment::Download(index, path) => self.work.download(index, &path)?,
            Assignment::Summary => self.work.summary(courses),
            Assignment::Show(visible) => self.work.showing(courses, visible),
            Assignment::Focus => self.work.focus(courses),
            Assignment::Resize => self.work.resize(courses),
        }
        Ok(())
    }
}
