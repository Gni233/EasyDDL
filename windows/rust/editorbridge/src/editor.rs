//! Per-document local editor. The page sends slot names and opaque references,
//! never filesystem paths. Only WebView2 file objects or previous local edits
//! can introduce a path into a saved draft.
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    rc::Rc,
    time::{Duration, Instant},
};

use easyddl_coursebridge::receipt_document;
use indexmap::IndexMap;
use serde::Deserialize;
use serde_json::{json, Value};

use crate::{
    protocol::{
        valid_attempt, NativeDraft, ATTACHMENT_UNAVAILABLE, CONFIRMED, SAVE_FAILED, UNMATCHED,
    },
    store::{attachment_path, summary_stamp, token, Edit, Edits, Revisions, Store},
    submission::Attempt,
};

#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Signal {
    restore: Option<String>,
    prepare_submit: Option<String>,
    cancel_submit: Option<String>,
    checkpoint: Option<String>,
    before: Option<Value>,
    slots: Option<Vec<String>>,
    unavailable: Option<String>,
    edit: Option<String>,
    baseline: Option<String>,
    text: Option<String>,
    refs: Option<Vec<String>>,
    count: usize,
    summary: Option<String>,
    acknowledged: bool,
    unmatched: bool,
}

pub(crate) enum Action {
    ScheduleWrite,
    Restore(Restore),
    Prepared {
        id: String,
        attempt: Option<Rc<Attempt>>,
    },
}

pub(crate) struct Restore {
    pub slot: String,
    pub id: String,
    pub files: Vec<String>,
    pub payload: Value,
}

struct Summary {
    id: String,
    stamp: String,
}

pub(crate) struct Editor {
    store: Store,
    saved: Edits,
    pending: IndexMap<String, Option<Edit>>,
    offers: HashMap<String, String>,
    missing_files: HashMap<String, (String, String)>,
    incomplete: HashSet<String>,
    checkpointed: HashMap<String, String>,
    summary: Option<Summary>,
    submission: Option<Rc<Attempt>>,
    write_after: Option<Instant>,
    reported_backup: bool,
    reports: Vec<String>,
}

fn valid_slot(slot: &str) -> bool {
    slot.encode_utf16().count() <= 512
        && (slot == "single" || slot.starts_with("field:") || slot.starts_with("question:"))
}

impl Editor {
    pub fn new(store: Store) -> Result<Self, String> {
        let saved = store.read()?;
        let mut offers = HashMap::new();
        for slot in saved.keys() {
            if !valid_slot(slot) {
                return Err("本机草稿包含无法识别的答题区。".into());
            }
            offers.insert(slot.clone(), token()?);
        }
        Ok(Self {
            store,
            saved,
            offers,
            pending: IndexMap::new(),
            missing_files: HashMap::new(),
            incomplete: HashSet::new(),
            checkpointed: HashMap::new(),
            summary: None,
            submission: None,
            write_after: None,
            reported_backup: false,
            reports: Vec::new(),
        })
    }

    pub fn offer(&self) -> Value {
        Value::Array(self.saved.iter().filter_map(|(slot, edit)| {
            let id = self.offers.get(slot)?;
            Some(json!({"slot": slot, "id": id, "baseline": edit.baseline, "text": edit.text}))
        }).collect())
    }

    pub fn bind_summary(&mut self, draft: &NativeDraft) {
        self.summary = Some(Summary {
            id: draft.id.clone(),
            stamp: summary_stamp(&draft.text, &draft.files),
        });
    }

    pub fn clear_summary(&mut self, id: &str) {
        if self.summary.as_ref().is_some_and(|s| s.id == id) {
            self.summary = None;
        }
    }

    pub fn has_edits(&self) -> bool {
        !self.saved.is_empty() || !self.pending.is_empty() || !self.incomplete.is_empty()
    }

    pub fn backed_up(&self) -> bool {
        !self.saved.is_empty() && self.pending.is_empty() && self.incomplete.is_empty()
    }

    fn report_backup(&mut self) {
        let status = self.backed_up();
        if status != self.reported_backup {
            self.reported_backup = status;
            self.reports.push(
                if status {
                    "WORK_EDITOR_BACKED_UP"
                } else {
                    "WORK_EDITOR_UNSAVED"
                }
                .into(),
            );
        }
    }

    pub fn reports(&mut self) -> Vec<String> {
        std::mem::take(&mut self.reports)
    }

    pub fn receive(&mut self, value: &str, selected: &[PathBuf], source: &str) -> Option<Action> {
        let signal: Signal = serde_json::from_str(value).ok()?;
        if let Some(id) = signal.cancel_submit {
            if self.submission.as_ref().is_some_and(|s| s.id == id) {
                self.submission = None;
            }
        } else if let Some(id) = signal.prepare_submit {
            self.submission = None;
            if valid_attempt(&id) {
                self.submission = self
                    .prepare(&id, signal.slots.unwrap_or_default(), signal.before, source)
                    .map(Rc::new);
                if let Some(attempt) = &self.submission {
                    self.reports.push(attempt.started_event());
                }
                return Some(Action::Prepared {
                    id,
                    attempt: self.submission.clone(),
                });
            }
        } else if let Some(id) = signal.restore {
            return self.restore(id).map(Action::Restore);
        } else if signal.unmatched {
            self.reports.push(UNMATCHED.into());
        } else if let Some(slot) = signal.unavailable.as_deref().filter(|s| valid_slot(s)) {
            self.unavailable(slot);
        } else {
            let armed = self.write_after.is_some();
            self.edit(signal, selected);
            if !armed && self.write_after.is_some() {
                return Some(Action::ScheduleWrite);
            }
        }
        None
    }

    fn invalidate(&mut self, slot: &str) {
        self.checkpointed.remove(slot);
        if self
            .submission
            .as_ref()
            .is_some_and(|s| s.versions.contains_key(slot))
        {
            self.submission = None;
        }
    }

    fn unavailable(&mut self, slot: &str) {
        self.invalidate(slot);
        self.incomplete.insert(slot.to_string());
        self.report_backup();
        self.reports.push(ATTACHMENT_UNAVAILABLE.into());
    }

    fn collect_files(
        &self,
        slot: &str,
        selected: &[PathBuf],
        refs: &[String],
    ) -> Option<Vec<String>> {
        let mut files = Vec::new();
        let mut seen = HashSet::new();
        for path in selected {
            if !attachment_path(path) {
                return None;
            }
            let path = path.to_str()?;
            if seen.insert(path.to_uppercase()) {
                files.push(path.to_owned());
            }
        }
        for reference in refs {
            let (previous_slot, path) = self.missing_files.get(reference)?;
            if previous_slot != slot {
                return None;
            }
            if seen.insert(path.to_uppercase()) {
                files.push(path.clone());
            }
        }
        Some(files)
    }

    fn edit(&mut self, signal: Signal, selected: &[PathBuf]) {
        let (Some(slot), Some(baseline), Some(text), Some(refs)) =
            (signal.edit, signal.baseline, signal.text, signal.refs)
        else {
            return;
        };
        if !valid_slot(&slot) {
            return;
        }
        self.invalidate(&slot);
        if self.offers.contains_key(&slot) {
            // A user can still explicitly restore the previous local answer.
            self.incomplete.insert(slot);
            self.report_backup();
            return;
        }
        if selected.len() != signal.count {
            self.unavailable(&slot);
            return;
        }
        let Some(files) = self.collect_files(&slot, selected, &refs) else {
            self.unavailable(&slot);
            return;
        };
        self.incomplete.remove(&slot);
        let previous = self
            .pending
            .get(&slot)
            .map(Option::as_ref)
            .unwrap_or_else(|| self.saved.get(&slot));
        let mut origin = previous.and_then(|edit| edit.origin.clone());
        if let Some(summary) = &self.summary {
            if signal.summary.as_ref() == Some(&summary.id) {
                origin = Some(summary.stamp.clone());
            }
        }
        let edit = if baseline == text && files.is_empty() {
            None
        } else {
            let Ok(revision) = token() else {
                self.incomplete.insert(slot);
                self.report_backup();
                self.reports.push(SAVE_FAILED.into());
                return;
            };
            if let Some(checkpoint) = signal.checkpoint.filter(|s| valid_attempt(s)) {
                self.checkpointed.insert(slot.clone(), checkpoint);
            }
            Some(Edit {
                revision,
                baseline,
                text,
                files,
                origin: if signal.acknowledged {
                    None
                } else {
                    origin.clone()
                },
            })
        };
        self.pending.insert(slot.clone(), edit);
        if signal.acknowledged {
            self.flush();
            if !self.pending.contains_key(&slot) {
                if let Some(summary) = &self.summary {
                    if origin.as_ref() == Some(&summary.stamp) {
                        self.reports.push(format!("{CONFIRMED}\t{}", summary.id));
                        self.summary = None;
                    }
                }
            }
        } else {
            self.report_backup();
            self.write_after = Some(Instant::now() + Duration::from_millis(250));
        }
    }

    fn prepare(
        &mut self,
        id: &str,
        slots: Vec<String>,
        before: Option<Value>,
        source: &str,
    ) -> Option<Attempt> {
        if slots.is_empty() || before.as_ref().is_some_and(|value| !value.is_object()) {
            return None;
        }
        self.flush();
        let document = receipt_document(source)?;
        let mut revisions = Revisions::new();
        let mut summary = None;
        for slot in slots {
            if !valid_slot(&slot)
                || revisions.contains_key(&slot)
                || self.incomplete.contains(&slot)
                || self.pending.contains_key(&slot)
                || self.checkpointed.get(&slot)?.as_str() != id
            {
                return None;
            }
            let edit = self.saved.get(&slot)?;
            if let Some(current) = &self.summary {
                if edit.origin.as_ref() == Some(&current.stamp) {
                    summary = Some((slot.clone(), current.id.clone()));
                }
            }
            revisions.insert(slot, edit.revision.clone());
        }
        self.checkpointed.clear();
        Some(Attempt::new(
            id.to_owned(),
            revisions,
            summary,
            document,
            before,
        ))
    }

    pub fn recorded(&self, id: &str) {
        if let Some(attempt) = &self.submission {
            if id == attempt.id {
                attempt.recorded.set(true);
            }
        }
    }

    pub fn prepared(&self, attempt: &Rc<Attempt>) -> bool {
        self.submission
            .as_ref()
            .is_some_and(|s| Rc::ptr_eq(attempt, s))
    }

    pub fn take_submission(&mut self) -> Option<Rc<Attempt>> {
        self.submission.take().filter(|s| s.departing())
    }

    fn restore(&mut self, id: String) -> Option<Restore> {
        let slot = self
            .offers
            .iter()
            .find_map(|(slot, offer)| (offer == &id).then(|| slot.clone()))?;
        let edit = self.saved.get(&slot)?;
        let mut available = Vec::new();
        let mut missing = Vec::new();
        self.missing_files.retain(|_, (owner, _)| *owner != slot);
        for path in &edit.files {
            let file = Path::new(path);
            if file.is_file() {
                available.push(path.clone());
            } else {
                let reference = token().ok()?;
                self.missing_files
                    .insert(reference.clone(), (slot.clone(), path.clone()));
                missing.push([reference, file.file_name()?.to_string_lossy().into_owned()]);
            }
        }
        let payload = json!({"slot": slot, "id": id, "text": edit.text, "count": available.len(), "missing": missing});
        Some(Restore {
            slot,
            id,
            files: available,
            payload,
        })
    }

    pub fn restored(&mut self, restore: &Restore, accepted: bool) {
        if self.offers.get(&restore.slot) != Some(&restore.id) {
            return;
        }
        if accepted {
            self.offers.remove(&restore.slot);
            self.incomplete.remove(&restore.slot);
        } else {
            self.reports.push(UNMATCHED.into());
        }
        self.report_backup();
    }

    pub fn tick(&mut self, now: Instant) {
        if self.write_after.is_some_and(|deadline| now >= deadline) {
            self.flush();
        }
    }

    pub fn next_write(&self) -> Option<Instant> {
        self.write_after
    }

    pub fn flush(&mut self) {
        self.write_after = None;
        if !self.pending.is_empty() {
            if let Ok(applied) = self.store.replace(&self.saved, &self.pending) {
                self.pending.retain(|slot, edit| {
                    if !applied.contains(slot) {
                        return true;
                    }
                    if let Some(edit) = edit.take() {
                        self.saved.insert(slot.clone(), edit);
                    } else {
                        self.saved.shift_remove(slot);
                    }
                    false
                });
            }
            if !self.pending.is_empty() {
                self.reports.push(SAVE_FAILED.into());
            }
        }
        self.report_backup();
    }
}

impl Drop for Editor {
    fn drop(&mut self) {
        if self.write_after.is_some() {
            self.flush();
        }
    }
}
