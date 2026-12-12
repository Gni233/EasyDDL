//! State transitions shared by the browser callbacks and pipe commands.
use std::{path::PathBuf, rc::Rc, time::Instant};

use crate::{
    editor::{Action, Editor},
    protocol::{
        detail_event, NativeDraft, ACTION_UNAVAILABLE, CLEAN, CONFIRMED, SAVE_FAILED, UNAVAILABLE,
    },
    scripts::Document,
    store::Store,
    submission::Returned,
};

pub(crate) struct Session {
    pub navigation: Option<u64>,
    pub last_upgrade: Option<String>,
    pub returning: bool,
    pub signed_in_again: bool,
    continued: bool,
    pub opened: bool,
    pub was_on_work: bool,
    pub attachment: String,
    pub dirty: bool,
    pub draft: Option<Document>,
    pub editor: Option<Editor>,
    pub returned: Option<Rc<Returned>>,
    pub poll_page: Option<String>,
    pub reading: bool,
    pub previous_detail: Option<String>,
    pending: Option<NativeDraft>,
    transferred: Option<String>,
    reports: Vec<String>,
}

impl Session {
    pub fn new(attachment: String) -> Self {
        Self {
            navigation: None,
            last_upgrade: None,
            returning: false,
            signed_in_again: false,
            continued: false,
            opened: false,
            was_on_work: false,
            attachment,
            dirty: false,
            draft: None,
            editor: None,
            returned: None,
            poll_page: None,
            reading: false,
            previous_detail: None,
            pending: None,
            transferred: None,
            reports: vec![],
        }
    }

    pub fn reports(&mut self) -> Vec<String> {
        if let Some(editor) = &mut self.editor {
            self.reports.extend(editor.reports());
        }
        std::mem::take(&mut self.reports)
    }

    pub fn current(&self, navigation: u64) -> bool {
        !self.returning && self.navigation == Some(navigation)
    }

    pub fn resume_after_login(&mut self, work_page: bool) -> bool {
        // A direct return to the work page is already a successful handoff.
        // A later redirect to the list may be the student's submission receipt.
        let handoff = self.signed_in_again && !self.continued;
        self.continued |= handoff;
        handoff && !work_page
    }

    pub fn publish(&mut self, detail: String) {
        if self.previous_detail.as_ref() != Some(&detail) {
            self.reports.push(detail_event(&detail));
            self.previous_detail = Some(detail);
        }
    }

    pub fn release(&mut self) {
        if let Some(event) = self.returned.take().and_then(|s| s.release()) {
            self.reports.push(event);
        }
    }

    pub fn navigate(&mut self, navigation: u64) {
        if self.navigation == Some(navigation) {
            // Redirects of the same navigation retain the original checkpoint.
            return;
        }
        self.release();
        if let Some(mut editor) = self.editor.take() {
            self.returned = editor
                .take_submission()
                .map(|s| Rc::new(Returned::new(s, navigation)));
            editor.flush();
            self.reports.extend(editor.reports());
        }
        if let Some(id) = self.transferred.take() {
            if self.returned.as_ref().and_then(|s| s.summary_id()) != Some(&id) {
                self.reports.push(format!("{UNAVAILABLE}\t{id}"));
            }
        }
        self.draft = None;
        self.poll_page = None;
        self.navigation = Some(navigation);
    }

    pub fn flush(&mut self) {
        if let Some(editor) = &mut self.editor {
            editor.flush();
        }
    }

    pub fn tick(&mut self) {
        if let Some(editor) = &mut self.editor {
            editor.tick(Instant::now());
        }
        if let (Some(returned), Some(navigation)) = (&self.returned, self.navigation) {
            if !returned.current(navigation) {
                self.release();
            }
        }
    }

    pub fn receive(&mut self, source: &str, text: &str, files: &[PathBuf]) -> Option<Action> {
        let doc = self.draft.as_ref()?;
        if doc.address != source || !self.current(doc.navigation) {
            return None;
        }
        let message = text.strip_prefix(&doc.token)?.strip_prefix(':')?;
        if let Some(payload) = message.strip_prefix("editor:") {
            return self.editor.as_mut()?.receive(payload, files, source);
        }
        if let Some(id) = message.strip_prefix("confirmed:") {
            if self.transferred.as_deref() == Some(id) {
                self.transferred = None;
                if let Some(editor) = &mut self.editor {
                    editor.clear_summary(id);
                }
                self.reports.push(format!("{CONFIRMED}\t{id}"));
            }
        } else if matches!(message, "dirty" | "clean") {
            self.dirty = message == "dirty";
            self.reports.push(
                if self.dirty {
                    "WORK_DRAFT_DIRTY"
                } else {
                    CLEAN
                }
                .into(),
            );
        }
        None
    }

    pub fn queue(&mut self, draft: NativeDraft) {
        if let Some(active) = self
            .transferred
            .as_ref()
            .or_else(|| self.pending.as_ref().map(|d| &d.id))
        {
            if *active != draft.id {
                self.reports.push(format!("{UNAVAILABLE}\t{}", draft.id));
            }
        } else {
            self.pending = Some(draft);
        }
    }

    pub fn reject_pending(&mut self) {
        if let Some(draft) = self.pending.take() {
            self.reports.push(format!("{UNAVAILABLE}\t{}", draft.id));
        }
    }

    pub fn take_pending(&mut self, document: &Document) -> Option<NativeDraft> {
        if !self.current(document.navigation) || self.draft.as_ref() != Some(document) {
            return None;
        }
        let draft = self.pending.take()?;
        if let Some(editor) = &mut self.editor {
            editor.bind_summary(&draft);
            if editor.has_edits() {
                // Restoring a local answer takes precedence. Matching origins
                // can still retire the summary after an explicit confirmation.
                if draft.requested_action().is_some() {
                    self.reports
                        .push(format!("{ACTION_UNAVAILABLE}\t{}", draft.id));
                }
                return None;
            }
        }
        self.transferred = Some(draft.id.clone());
        Some(draft)
    }

    pub fn transferring(&self, id: &str) -> bool {
        self.transferred.as_deref() == Some(id)
    }

    pub fn rejected(&mut self, id: &str) {
        if self.transferring(id) {
            self.transferred = None;
            if let Some(editor) = &mut self.editor {
                editor.clear_summary(id);
            }
            self.reports.push(format!("{UNAVAILABLE}\t{id}"));
        }
    }

    pub fn submission_command(&mut self, line: &str, store: Option<&Store>) {
        if self.returning {
            return;
        }
        if let Some(id) = line.strip_prefix("recorded-submission ") {
            if let Some(editor) = &self.editor {
                editor.recorded(id);
            }
            return;
        }
        let (Some(submitted), Some(navigation), Some(store)) =
            (&self.returned, self.navigation, store)
        else {
            return;
        };
        if let Some(id) = line.strip_prefix("continue-submission ") {
            submitted.ask_more(id, navigation);
        } else if let Some(id) = line.strip_prefix("confirm-submission ") {
            match submitted.confirm(id, navigation, store) {
                Ok(events) => {
                    if events.iter().any(|event| event == CLEAN) {
                        self.dirty = false;
                    }
                    self.reports.extend(events);
                    if submitted.confirmed() {
                        self.returned = None;
                    }
                }
                Err(_) => {
                    self.reports.push(SAVE_FAILED.into());
                    self.release();
                }
            }
        }
    }
}
