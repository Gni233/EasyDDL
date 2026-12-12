//! Keep the Windows editor drafts interoperable across desktop upgrades and
//! simultaneous windows. Only encrypted data is ever written to disk.
use std::{
    collections::{HashMap, HashSet},
    fs,
    path::{Path, PathBuf},
    ptr,
};

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use easyddl_osbridge::{read_protected_text, write_protected};
use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use windows_sys::{
    core::GUID,
    Win32::{
        Foundation::{CloseHandle, HANDLE, WAIT_ABANDONED, WAIT_OBJECT_0},
        System::{
            Com::CoCreateGuid,
            Threading::{CreateMutexW, ReleaseMutex, WaitForSingleObject},
        },
    },
};
use zeroize::Zeroizing;

const ENTROPY: &[u8] = b"EasyDDL.Windows.CourseEditor.v1";
const UNREADABLE: &str = "本机答题区草稿无法读取。";
const BUSY: &str = "另一个窗口正在使用这份草稿。";

pub(crate) fn token() -> Result<String, String> {
    let mut id = GUID::default();
    // SAFETY: a writable GUID is provided for the duration of the call.
    if unsafe { CoCreateGuid(&mut id) } < 0 {
        return Err("无法创建新的草稿标识。".into());
    }
    Ok(format!(
        "{:08x}{:04x}{:04x}{:016x}",
        id.data1,
        id.data2,
        id.data3,
        u64::from_be_bytes(id.data4)
    ))
}

fn digest(value: &str) -> String {
    URL_SAFE_NO_PAD.encode(Sha256::digest(value.as_bytes()))
}

/// The summary may have been staged in an earlier release. JavaScriptSerializer
/// escaped these characters even inside ordinary JSON string values.
pub(crate) fn summary_stamp(text: &str, files: &[String]) -> String {
    let encoded = Zeroizing::new(serde_json::json!({"text": text, "files": files}).to_string());
    let mut legacy = Zeroizing::new(String::with_capacity(encoded.len()));
    for ch in encoded.chars() {
        match ch {
            '&' => legacy.push_str("\\u0026"),
            '\'' => legacy.push_str("\\u0027"),
            '<' => legacy.push_str("\\u003c"),
            '>' => legacy.push_str("\\u003e"),
            '\u{85}' => legacy.push_str("\\u0085"),
            '\u{2028}' => legacy.push_str("\\u2028"),
            '\u{2029}' => legacy.push_str("\\u2029"),
            _ => legacy.push(ch),
        }
    }
    digest(&legacy)
}

/// Uses a different directory and a different DPAPI purpose than summary drafts.
pub fn editor_draft_path(directory: &Path, key: &str) -> PathBuf {
    directory
        .join("assignment-editor-drafts")
        .join(format!("{}.dpapi", digest(key)))
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct EditorDraft {
    pub text: String,
    pub files: Vec<String>,
}

/// Only the answer and selected files belong in the draft viewer.
pub fn read_editor_drafts(directory: &Path, key: &str) -> Result<Vec<EditorDraft>, String> {
    let edits = Store::new(directory, key).read()?;
    Ok(edits
        .into_values()
        .map(|edit| EditorDraft {
            text: edit.text,
            files: edit.files,
        })
        .collect())
}

pub(crate) fn attachment_path(path: &Path) -> bool {
    path.is_absolute()
        && path.file_name().is_some()
        && path.to_str().is_some_and(|p| !p.contains('\0'))
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize, Serialize)]
pub(crate) struct Edit {
    pub revision: String,
    pub baseline: String,
    pub text: String,
    pub files: Vec<String>,
    pub origin: Option<String>,
}

pub(crate) type Edits = IndexMap<String, Edit>;
pub(crate) type Revisions = HashMap<String, String>;

#[derive(Clone)]
pub(crate) struct Store {
    path: PathBuf,
}

impl Store {
    pub fn new(directory: &Path, key: &str) -> Self {
        Self {
            path: editor_draft_path(directory, key),
        }
    }

    fn lock(&self) -> Result<DraftLock, String> {
        let absolute = std::path::absolute(&self.path).map_err(|_| UNREADABLE)?;
        let name = digest(&absolute.to_string_lossy().to_uppercase());
        let name: Vec<_> = format!("Local\\EasyDDL-CourseEditor-{name}\0")
            .encode_utf16()
            .collect();
        // SAFETY: name is NUL terminated, and neither owner nor security
        // attributes are supplied. Every successful handle is closed below.
        let mutex = unsafe { CreateMutexW(ptr::null(), 0, name.as_ptr()) };
        if mutex.is_null() {
            return Err(BUSY.into());
        }
        // SAFETY: mutex is a valid handle returned by CreateMutexW. Ownership is
        // transferred to DraftLock only if this thread acquired the lock.
        unsafe {
            match WaitForSingleObject(mutex, 500) {
                WAIT_OBJECT_0 | WAIT_ABANDONED => Ok(DraftLock(mutex)),
                _ => {
                    CloseHandle(mutex);
                    Err(BUSY.into())
                }
            }
        }
    }

    pub fn read(&self) -> Result<Edits, String> {
        let _lock = self.lock()?;
        self.read_locked()
    }

    fn read_locked(&self) -> Result<Edits, String> {
        if !self.path.try_exists().map_err(|_| UNREADABLE)? {
            return Ok(Edits::new());
        }
        let raw = Zeroizing::new(read_protected_text(&self.path, ENTROPY).map_err(|_| UNREADABLE)?);
        let stored: Edits = serde_json::from_str(&raw).map_err(|_| UNREADABLE)?;
        if stored.values().any(|edit| {
            edit.revision.is_empty() || edit.files.iter().any(|p| !attachment_path(Path::new(p)))
        }) {
            return Err(UNREADABLE.into());
        }
        Ok(stored)
    }

    fn write_locked(&self, stored: &Edits) -> Result<(), String> {
        if stored.is_empty() {
            fs::remove_file(&self.path).map_err(|_| "无法清理已确认的本机草稿。".to_string())
        } else {
            let raw =
                Zeroizing::new(serde_json::to_string(stored).map_err(|_| "无法保存本机草稿。")?);
            write_protected(&self.path, ENTROPY, &raw)
        }
    }

    /// A single lock and encrypted write cover all non-conflicting changes in
    /// one checkpoint. A stale window may update an unrelated question only.
    pub fn replace(
        &self,
        saved: &Edits,
        pending: &IndexMap<String, Option<Edit>>,
    ) -> Result<HashSet<String>, String> {
        let _lock = self.lock()?;
        let mut stored = self.read_locked()?;
        let mut applied = HashSet::new();
        let mut changed = false;
        for (slot, edit) in pending {
            if stored.get(slot).map(|e| &e.revision) != saved.get(slot).map(|e| &e.revision) {
                continue;
            }
            if let Some(edit) = edit {
                stored.insert(slot.clone(), edit.clone());
                changed = true;
            } else {
                changed |= stored.shift_remove(slot).is_some();
            }
            applied.insert(slot.clone());
        }
        if changed {
            self.write_locked(&stored)?;
        }
        Ok(applied)
    }

    pub fn retire(&self, versions: &Revisions) -> Result<HashSet<String>, String> {
        let _lock = self.lock()?;
        let mut stored = self.read_locked()?;
        let mut retired = HashSet::new();
        for (slot, revision) in versions {
            if stored
                .get(slot)
                .is_some_and(|edit| edit.revision == *revision)
            {
                stored.shift_remove(slot);
                retired.insert(slot.clone());
            }
        }
        if !retired.is_empty() {
            self.write_locked(&stored)?;
        }
        Ok(retired)
    }
}

struct DraftLock(HANDLE);

impl Drop for DraftLock {
    fn drop(&mut self) {
        // SAFETY: DraftLock is never sent to another thread or held across
        // awaits, and only constructed on a successful wait.
        unsafe {
            ReleaseMutex(self.0);
            CloseHandle(self.0);
        }
    }
}
