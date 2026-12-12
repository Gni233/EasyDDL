//! Local summary drafts. The filename, account-bound DPAPI purpose, JSON
//! shape, and cross-process lock are shared with previous Windows releases.

use crate::view::{Archive, ArchivedAnswer, Editor, LocalFile};
use easyddl_course_links::hash;
use easyddl_editorbridge::{editor_draft_path, read_editor_drafts};
use easyddl_osbridge::{read_draft, write_draft};
use serde::{Deserialize, Serialize};
use std::{
    fs::{self, File, OpenOptions, TryLockError},
    io::ErrorKind,
    path::{Path, PathBuf},
    thread,
    time::{Duration, Instant},
};

const READ_ERROR: &str = "本机作答草稿无法读取。";
const WRITE_ERROR: &str = "本机作答草稿暂时无法保存。";
const LOCK_ERROR: &str = "另一个窗口正在使用本机作答草稿，请稍后重试。";

#[derive(Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub(super) struct Draft {
    pub text: String,
    pub files: Vec<String>,
}

impl From<&Editor> for Draft {
    fn from(editor: &Editor) -> Self {
        Self {
            text: editor.text.clone(),
            files: editor.files.iter().map(|f| f.path.clone()).collect(),
        }
    }
}

impl Draft {
    fn empty(&self) -> bool {
        self.text.is_empty() && self.files.is_empty()
    }

    fn validate(&self) -> Result<(), String> {
        for path in &self.files {
            let file = Path::new(path);
            if !file.is_absolute() || file.file_name().is_none() || path.contains('\0') {
                return Err("草稿附件引用无效。".into());
            }
        }
        Ok(())
    }

    fn local_files(self) -> Result<Vec<LocalFile>, String> {
        self.files.into_iter().map(LocalFile::from_path).collect()
    }

    pub fn editor(mut self, revision: u64) -> Result<Editor, String> {
        let dirty = !self.empty();
        let text = std::mem::take(&mut self.text);
        Ok(Editor {
            dirty,
            text,
            files: self.local_files()?,
            revision,
            ..Default::default()
        })
    }

    fn archived(mut self, heading: String) -> Result<ArchivedAnswer, String> {
        Ok(ArchivedAnswer {
            heading,
            text: std::mem::take(&mut self.text),
            files: self.local_files()?,
        })
    }
}

#[derive(Deserialize)]
struct Record {
    work: String,
    #[serde(flatten)]
    answer: Draft,
}

#[derive(Clone)]
pub(super) struct Store {
    directory: PathBuf,
    folder: PathBuf,
}

impl Store {
    pub fn new(directory: &Path) -> Self {
        Self {
            directory: directory.into(),
            folder: directory.join("assignment-drafts"),
        }
    }

    pub fn path(&self, key: &str) -> PathBuf {
        self.folder.join(format!("{}.dpapi", hash(key)))
    }

    pub fn exists(&self, key: &str) -> bool {
        // Treat inaccessible drafts as present. Editing a fresh, empty form
        // could otherwise overwrite a draft that just failed to load.
        self.path(key).try_exists().unwrap_or(true)
    }

    pub fn archive_exists(&self, key: &str) -> bool {
        self.exists(key)
            || editor_draft_path(&self.directory, key)
                .try_exists()
                .unwrap_or(true)
    }

    fn lock(&self) -> Result<File, String> {
        fs::create_dir_all(&self.folder).map_err(|_| LOCK_ERROR)?;
        let lock = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .open(self.folder.join("drafts.lock"))
            .map_err(|_| LOCK_ERROR)?;
        let start = Instant::now();
        loop {
            match lock.try_lock() {
                Ok(()) => return Ok(lock),
                Err(TryLockError::WouldBlock) if start.elapsed() < Duration::from_millis(750) => {
                    thread::sleep(Duration::from_millis(10));
                }
                Err(_) => return Err(LOCK_ERROR.into()),
            }
        }
    }

    fn read_locked(&self, key: &str) -> Result<Draft, String> {
        let path = self.path(key);
        if !path.try_exists().map_err(|_| READ_ERROR)? {
            return Ok(Draft::default());
        }
        let raw = read_draft(&path).map_err(|_| READ_ERROR)?;
        let record: Record = serde_json::from_str(&raw).map_err(|_| READ_ERROR)?;
        if record.work != key {
            return Err("草稿与当前作业不匹配。".into());
        }
        record.answer.validate()?;
        Ok(record.answer)
    }

    pub fn read(&self, key: &str) -> Result<Draft, String> {
        let _lock = self.lock()?;
        self.read_locked(key)
    }

    pub fn save(&self, key: &str, draft: &Draft) -> Result<(), String> {
        draft.validate()?;
        let _lock = self.lock()?;
        let path = self.path(key);
        if draft.empty() {
            return match fs::remove_file(path) {
                Ok(()) => Ok(()),
                Err(e) if e.kind() == ErrorKind::NotFound => Ok(()),
                Err(_) => Err(WRITE_ERROR.into()),
            };
        }
        let raw =
            serde_json::json!({"work": key, "text": draft.text, "files": draft.files}).to_string();
        write_draft(&path, &raw).map_err(|_| WRITE_ERROR.into())
    }

    /// Confirmation of one revision cannot remove a later edit from another
    /// window. Reading, comparing and retiring all take place under one lock.
    pub fn retire(&self, key: &str, expected: &Draft) -> Result<bool, String> {
        let _lock = self.lock()?;
        if expected.empty() || self.read_locked(key)? != *expected {
            return Ok(false);
        }
        match fs::remove_file(self.path(key)) {
            Ok(()) => Ok(true),
            Err(e) if e.kind() == ErrorKind::NotFound => Ok(false),
            Err(_) => Err("已确认的本机草稿暂时无法清理。".into()),
        }
    }

    pub fn archive(&self, key: &str, current: Option<Draft>) -> Archive {
        let mut archive = Archive {
            expanded: true,
            ..Default::default()
        };
        let mut incomplete = false;
        let editors = match read_editor_drafts(&self.directory, key) {
            Ok(values) => values
                .into_iter()
                .map(|entry| Draft {
                    text: entry.text,
                    files: entry.files,
                })
                .filter(|draft| !draft.empty())
                .collect::<Vec<_>>(),
            Err(_) => {
                incomplete = true;
                Vec::new()
            }
        };
        let summary = match current {
            Some(value) => Some(value),
            None if !self.exists(key) => None,
            None => match self.read(key) {
                Ok(value) => Some(value),
                Err(_) => {
                    incomplete = true;
                    None
                }
            },
        };
        let mut add = |draft: Draft, heading: String| match draft.archived(heading) {
            Ok(answer) => archive.answers.push(answer),
            Err(_) => incomplete = true,
        };
        if let Some(value) = summary.filter(|v| !v.empty() && !editors.contains(v)) {
            add(value, "事项摘要草稿".into());
        }
        for (index, editor) in editors.into_iter().enumerate() {
            add(editor, format!("答题区草稿 {}", index + 1));
        }
        if incomplete {
            archive.message = "有本机草稿暂时无法读取，收起后可重试。".into();
        } else if archive.answers.is_empty() {
            archive.message = "没有保留的本机草稿。".into();
        }
        archive
    }
}
