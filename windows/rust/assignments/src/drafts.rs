//! Debounced summary edits and a single ordered DPAPI I/O queue.
//!
//! Revisions are unique across all forms in this service, including forms
//! discarded and reopened while an old operation is still running.

use crate::{
    store::{Draft, Store},
    view::{Archive, Editor, LocalFile, View},
    Notice,
};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    sync::mpsc::{self, Receiver, Sender},
    thread,
    time::{Duration, Instant},
};

#[cfg(test)]
mod tests;

const AUTOSAVE: Duration = Duration::from_millis(350);
const UNAVAILABLE: &str = "本机作答草稿暂时无法保存。";
const RECOVER: &str = "暂时无法读取本机草稿，可以重新打开这项作业。";
const BLOCKED: &str = "当前作业暂时无法编辑。";

enum Job {
    Read,
    Save(Draft),
    Retire(Draft),
    Archive(Option<Draft>),
}

enum Outcome {
    Loaded(Result<Editor, String>),
    Saved(Result<(), String>),
    Retired(Result<bool, String>),
    Archived(Archive),
}

struct Request<T> {
    key: String,
    revision: u64,
    task: T,
}

struct Worker {
    tx: Sender<Request<Job>>,
    rx: Receiver<Request<Outcome>>,
    outstanding: usize,
}

impl Worker {
    fn new(store: Store) -> Result<Self, String> {
        let (tx, input) = mpsc::channel::<Request<Job>>();
        let (output, rx) = mpsc::channel();
        thread::Builder::new()
            .name("easyddl-assignment-drafts".into())
            .spawn(move || {
                for Request {
                    key,
                    revision,
                    task,
                } in input
                {
                    let task = match task {
                        Job::Read => {
                            Outcome::Loaded(store.read(&key).and_then(|v| v.editor(revision)))
                        }
                        Job::Save(value) => Outcome::Saved(store.save(&key, &value)),
                        Job::Retire(expected) => Outcome::Retired(store.retire(&key, &expected)),
                        Job::Archive(current) => Outcome::Archived(store.archive(&key, current)),
                    };
                    if output
                        .send(Request {
                            key,
                            revision,
                            task,
                        })
                        .is_err()
                    {
                        break;
                    }
                }
            })
            .map_err(|_| UNAVAILABLE)?;
        Ok(Self {
            tx,
            rx,
            outstanding: 0,
        })
    }

    fn receive(&mut self, wait: bool) -> Result<Option<Request<Outcome>>, String> {
        if self.outstanding == 0 {
            return Ok(None);
        }
        let result = if wait {
            self.rx.recv().map_err(|_| UNAVAILABLE)?
        } else {
            match self.rx.try_recv() {
                Ok(v) => v,
                Err(mpsc::TryRecvError::Empty) => return Ok(None),
                Err(mpsc::TryRecvError::Disconnected) => return Err(UNAVAILABLE.into()),
            }
        };
        self.outstanding -= 1;
        Ok(Some(result))
    }
}

#[derive(Clone, Copy, Default, PartialEq, Eq)]
enum Progress {
    #[default]
    Idle,
    Loading,
    Unreadable,
    Pending,
    Writing,
    Failed,
}

impl Progress {
    fn unsaved(self) -> bool {
        matches!(self, Self::Pending | Self::Writing | Self::Failed)
    }
}

#[derive(Default)]
struct Form {
    editor: Editor,
    progress: Progress,
}

impl Form {
    fn unreadable(&mut self) {
        self.progress = Progress::Unreadable;
        self.editor.loading = true;
        self.editor.error = RECOVER.into();
    }

    fn editing(&self) -> bool {
        self.editor.dirty || self.progress == Progress::Loading || self.progress.unsaved()
    }
}

pub(super) struct Drafts {
    store: Store,
    forms: HashMap<String, Form>,
    worker: Option<Worker>,
    selected: Option<String>,
    editing: bool,
    archive: Option<(u64, Archive)>,
    serial: u64,
    autosave: Option<Instant>,
    changed: bool,
    feedback: Vec<Notice>,
}

impl Drafts {
    pub fn new(root: &Path) -> Self {
        Self {
            store: Store::new(root),
            forms: HashMap::new(),
            worker: None,
            selected: None,
            editing: false,
            archive: None,
            serial: 0,
            autosave: None,
            changed: false,
            feedback: Vec::new(),
        }
    }

    fn revision(&mut self) -> u64 {
        self.serial = self.serial.wrapping_add(1);
        self.serial
    }

    fn post(&mut self, key: &str, revision: u64, task: Job) -> Result<(), String> {
        if self.worker.is_none() {
            self.worker = Some(Worker::new(self.store.clone())?);
        }
        let worker = self.worker.as_mut().ok_or(UNAVAILABLE)?;
        worker
            .tx
            .send(Request {
                key: key.into(),
                revision,
                task,
            })
            .map_err(|_| UNAVAILABLE)?;
        worker.outstanding += 1;
        Ok(())
    }

    pub fn key(&self) -> Option<&str> {
        self.selected.as_deref()
    }

    /// Release decrypted answers and the worker after a successful exit flush.
    pub fn clear(&mut self) {
        self.selected = None;
        self.archive = None;
        self.forms.clear();
        self.worker = None;
        self.editing = false;
        self.autosave = None;
    }

    pub fn follow(&mut self, key: Option<&str>, editing: bool) {
        let same = self.key() == key;
        if !same || editing {
            self.archive = None;
        }
        self.selected = key.map(str::to_owned);
        self.editing = editing;
        self.changed = true;
        self.forms
            .retain(|k, form| Some(k.as_str()) == key || form.editing());
        let Some(key) = key else { return };
        if editing {
            if !self.forms.contains_key(key) {
                self.restore(key);
            }
        } else if self.archive.is_none() && self.has_archive(key) {
            self.archive = Some((self.revision(), Archive::default()));
        }
    }

    fn restore(&mut self, key: &str) {
        let mut form = Form::default();
        let revision = self.revision();
        form.editor.revision = revision;
        if self.store.exists(key) {
            form.editor.loading = true;
            form.progress = Progress::Loading;
            if self.post(key, revision, Job::Read).is_err() {
                form.unreadable();
                self.feedback.push(Notice::Status(RECOVER.into()));
            }
        }
        self.forms.insert(key.into(), form);
    }

    pub fn retry_read(&mut self) -> Result<(), String> {
        let key = self.key().ok_or(BLOCKED)?.to_owned();
        if !self.editing
            || !self
                .forms
                .get(&key)
                .is_some_and(|form| form.progress == Progress::Unreadable)
        {
            return Err(BLOCKED.into());
        }
        self.restore(&key);
        self.changed = true;
        Ok(())
    }

    fn has_archive(&self, key: &str) -> bool {
        self.forms
            .get(key)
            .is_some_and(|form| form.progress.unsaved())
            || self.store.archive_exists(key)
    }

    pub fn has_draft(&self, key: &str) -> bool {
        match self.forms.get(key) {
            Some(form) => form.editor.dirty || form.editor.loading,
            None => self.store.exists(key),
        }
    }

    pub fn selected_dirty(&self) -> bool {
        self.key()
            .and_then(|k| self.forms.get(k))
            .is_some_and(|form| form.editor.dirty)
    }

    pub fn refresh_files(&mut self) {
        if let Some(form) = self
            .selected
            .as_ref()
            .and_then(|key| self.forms.get_mut(key))
        {
            for file in &mut form.editor.files {
                let available = Path::new(&file.path).is_file();
                self.changed |= file.available != available;
                file.available = available;
            }
        }
    }

    pub fn unconfirmed(&self) -> bool {
        self.forms.values().any(|form| form.editor.dirty)
    }

    pub fn can_standby(&self) -> bool {
        self.worker
            .as_ref()
            .is_none_or(|worker| worker.outstanding == 0)
            && !self.forms.values().any(Form::editing)
    }

    fn edit(
        &mut self,
        apply: impl FnOnce(&mut Editor) -> Result<bool, String>,
    ) -> Result<(), String> {
        let revision = self.revision();
        let form = self
            .selected
            .as_ref()
            .and_then(|key| self.forms.get_mut(key))
            .filter(|form| self.editing && !form.editor.loading)
            .ok_or(BLOCKED)?;
        if !apply(&mut form.editor)? {
            return Ok(());
        }
        form.editor.dirty = !form.editor.text.is_empty() || !form.editor.files.is_empty();
        form.editor.revision = revision;
        form.progress = Progress::Pending;
        self.autosave = Some(Instant::now() + AUTOSAVE);
        self.changed = true;
        Ok(())
    }

    pub fn set_text(&mut self, text: String) -> Result<(), String> {
        self.edit(|editor| {
            if editor.text == text {
                return Ok(false);
            }
            editor.text = text;
            Ok(true)
        })
    }

    /// File-picker and WM_DROPFILES paths follow identical rules. A multi-drop
    /// updates the revision once, preserving the order of first appearance.
    pub fn add_files(&mut self, paths: &[PathBuf]) -> Result<(), String> {
        self.edit(|editor| {
            let before = editor.files.len();
            let mut candidates = Vec::new();
            for path in paths {
                if !path.is_file() {
                    continue;
                }
                let absolute = std::path::absolute(path).map_err(|_| "无法读取所选附件。")?;
                let path = absolute
                    .into_os_string()
                    .into_string()
                    .map_err(|_| "附件路径无效。")?;
                let file = LocalFile::from_path(path)?;
                if file.available {
                    candidates.push(file);
                }
            }
            for file in candidates {
                if !editor
                    .files
                    .iter()
                    .any(|current| same_file(&current.path, &file.path))
                {
                    editor.files.push(file);
                }
            }
            Ok(editor.files.len() != before)
        })
    }

    pub fn remove_file(&mut self, index: usize) -> Result<(), String> {
        self.edit(|editor| {
            if index >= editor.files.len() {
                return Err("附件已变更，请重新选择。".into());
            }
            editor.files.remove(index);
            Ok(true)
        })
    }

    pub fn toggle_archive(&mut self) -> Result<(), String> {
        let key = self.key().ok_or(BLOCKED)?.to_owned();
        let expanded = self
            .archive
            .as_ref()
            .ok_or("没有保留的本机草稿。")?
            .1
            .expanded;
        let revision = self.revision();
        let archive = if expanded {
            Archive::default()
        } else {
            let current = self
                .forms
                .get(&key)
                .filter(|form| form.progress.unsaved())
                .map(|form| Draft::from(&form.editor));
            self.post(&key, revision, Job::Archive(current))?;
            Archive {
                expanded: true,
                loading: true,
                message: "正在读取本机草稿…".into(),
                ..Default::default()
            }
        };
        self.archive = Some((revision, archive));
        self.changed = true;
        Ok(())
    }

    pub fn discard(&mut self, key: &str) -> Result<(), String> {
        if self.key() == Some(key) {
            self.selected = None;
            self.archive = None;
            self.editing = false;
            self.changed = true;
        }
        if self.forms.remove(key).is_none() && !self.store.exists(key) {
            return Ok(());
        }
        let editor = Editor {
            revision: self.revision(),
            ..Default::default()
        };
        self.forms.insert(
            key.into(),
            Form {
                editor,
                progress: Progress::Pending,
            },
        );
        self.dispatch(key)
    }

    /// Submit only the currently staged version. Any queued write for that
    /// version runs before the matching confirmation can retire it.
    pub fn confirm(&mut self, key: &str, revision: u64, draft: Draft) -> Result<(), String> {
        if self
            .forms
            .get(key)
            .is_none_or(|form| form.editor.revision != revision)
        {
            return Ok(());
        }
        self.dispatch(key)?;
        self.post(key, revision, Job::Retire(draft))
    }

    pub fn dispatch(&mut self, key: &str) -> Result<(), String> {
        let Some(form) = self.forms.get(key) else {
            return Ok(());
        };
        if !matches!(form.progress, Progress::Pending | Progress::Failed) {
            return Ok(());
        }
        let revision = form.editor.revision;
        let job = Job::Save(Draft::from(&form.editor));
        let posted = self.post(key, revision, job);
        if let Some(form) = self.forms.get_mut(key) {
            form.progress = if posted.is_ok() {
                Progress::Writing
            } else {
                Progress::Failed
            };
        }
        posted
    }

    fn dispatch_all(&mut self) -> Result<(), String> {
        self.autosave = None;
        let pending: Vec<_> = self
            .forms
            .iter()
            .filter(|(_, form)| matches!(form.progress, Progress::Pending | Progress::Failed))
            .map(|(key, _)| key.clone())
            .collect();
        let mut result = Ok(());
        for key in pending {
            if let Err(error) = self.dispatch(&key) {
                result = Err(error);
            }
        }
        result
    }

    fn complete(
        &mut self,
        Request {
            key,
            revision,
            task,
        }: Request<Outcome>,
    ) {
        let selected = self.key() == Some(&key);
        if let Outcome::Archived(archive) = task {
            if selected && self.archive.as_ref().is_some_and(|(id, _)| *id == revision) {
                self.archive = Some((revision, archive));
                self.changed = true;
            }
            return;
        }
        let Some(form) = self
            .forms
            .get_mut(&key)
            .filter(|form| form.editor.revision == revision)
        else {
            return;
        };
        match task {
            Outcome::Loaded(result) => {
                match result {
                    Ok(editor) => {
                        form.editor = editor;
                        form.progress = Progress::Idle;
                    }
                    Err(_) => {
                        form.unreadable();
                        if selected {
                            self.feedback.push(Notice::Status(RECOVER.into()));
                        }
                    }
                }
                self.changed |= selected;
            }
            Outcome::Saved(Ok(())) => form.progress = Progress::Idle,
            Outcome::Saved(Err(_)) => {
                form.progress = Progress::Failed;
                self.feedback.push(Notice::Status(UNAVAILABLE.into()));
            }
            Outcome::Retired(Ok(true)) => {
                let revision = self.revision();
                self.forms.insert(
                    key.clone(),
                    Form {
                        editor: Editor {
                            revision,
                            ..Default::default()
                        },
                        ..Default::default()
                    },
                );
                if selected && !self.editing {
                    let was_open = self.archive.as_ref().is_some_and(|(_, a)| a.expanded);
                    self.archive = self
                        .has_archive(&key)
                        .then(|| (revision, Archive::default()));
                    if was_open && self.archive.is_some() {
                        if let Err(error) = self.toggle_archive() {
                            self.feedback.push(Notice::Status(error));
                        }
                    }
                }
                self.changed |= selected;
            }
            Outcome::Retired(Ok(false)) | Outcome::Retired(Err(_)) => {
                self.feedback
                    .push(Notice::Status("已确认的本机草稿暂时无法清理。".into()));
            }
            Outcome::Archived(_) => {}
        }
        if !selected && self.forms.get(&key).is_some_and(|form| !form.editing()) {
            self.forms.remove(&key);
        }
    }

    fn drain(&mut self, wait: bool) -> Result<(), String> {
        while let Some(worker) = self.worker.as_mut() {
            match worker.receive(wait) {
                Ok(Some(request)) => self.complete(request),
                Ok(None) => return Ok(()),
                Err(error) => {
                    self.worker = None;
                    for form in self.forms.values_mut() {
                        match form.progress {
                            Progress::Loading => form.unreadable(),
                            Progress::Writing => form.progress = Progress::Failed,
                            _ => {}
                        }
                    }
                    if let Some((_, archive)) = &mut self.archive {
                        if archive.loading {
                            archive.loading = false;
                            archive.message = "有本机草稿暂时无法读取，收起后可重试。".into();
                        }
                    }
                    self.changed = true;
                    return Err(error);
                }
            }
        }
        Ok(())
    }

    pub fn poll(&mut self, now: Instant) {
        if let Err(error) = self.drain(false) {
            self.feedback.push(Notice::Status(error));
        }
        if self.autosave.is_some_and(|due| due <= now) {
            if let Err(error) = self.dispatch_all() {
                self.feedback.push(Notice::Status(error));
            }
        }
    }

    pub fn flush(&mut self) -> Result<(), String> {
        self.drain(false)?;
        let dispatch = self.dispatch_all();
        self.drain(true)?;
        dispatch?;
        if self.forms.values().any(|form| form.progress.unsaved()) {
            return Err(UNAVAILABLE.into());
        }
        Ok(())
    }

    pub fn update_view(&mut self, view: &mut View, notices: &mut Vec<Notice>) {
        notices.append(&mut self.feedback);
        if self.changed {
            view.editor = self
                .key()
                .and_then(|key| self.forms.get(key))
                .filter(|_| self.editing)
                .map(|form| form.editor.clone());
            view.archive = self.archive.as_ref().map(|(_, archive)| archive.clone());
            notices.push(Notice::Changed);
            self.changed = false;
        }
    }
}

impl Drop for Drafts {
    fn drop(&mut self) {
        // Normal close checks flush() and remains open if it fails. This also
        // protects against losing a pending debounce when a view is torn down.
        let _ = self.flush();
    }
}

fn same_file(left: &str, right: &str) -> bool {
    left.eq_ignore_ascii_case(right) || left.to_lowercase() == right.to_lowercase()
}
