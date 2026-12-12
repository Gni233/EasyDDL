use crate::files::{atomic_write, read_optional, write_new};
use crate::legacy::{apply_defaults, digest};
use crate::properties;
use crate::records::{self, Decoded};
use easyddl_domain::Inbox;
use std::io::ErrorKind;
use std::path::{Path, PathBuf};

pub const INBOX_FILE: &str = "inbox.properties";
const HEADER: &[u8] = b"#EasyDdl inbox\n#EasyDDL SHA-256 ";
const DAMAGED: &str = "本机事项文件不完整或格式不兼容，已保留原件。";

#[derive(Debug, Clone)]
pub struct Loaded {
    pub inbox: Inbox,
    pub recovery: Option<Recovery>,
}

#[derive(Debug, Clone)]
pub struct Recovery {
    pub backup: PathBuf,
    pub skipped: usize,
    pub settings_reset: bool,
    pub unreadable: bool,
    original_hash: String,
    newer_format: bool,
}

impl Recovery {
    /// An incompatible schema can be inspected and backed up but cannot be
    /// replaced through the repair path, even after explicit acceptance.
    pub fn unsupported_format(&self) -> bool {
        self.newer_format
    }
}

// A Java-compatible comment detects truncation even if the damaged file still
// happens to be syntactically valid Properties. A Java writer naturally drops
// the comment when it takes ownership of the file again.
fn checksum_failed(bytes: &[u8]) -> bool {
    let Some(rest) = bytes.strip_prefix(HEADER) else {
        return false;
    };
    rest.get(64) != Some(&b'\n') || rest[..64] != *digest(&rest[65..]).as_bytes()
}

fn decode(bytes: &[u8]) -> Decoded {
    let Ok((fields, duplicate)) = properties::parse(bytes) else {
        return Decoded {
            unreadable: true,
            settings_reset: true,
            ..Decoded::default()
        };
    };
    let mut state = records::decode(fields);
    state.settings_reset |= duplicate || checksum_failed(bytes);
    state
}

fn encode(dir: &Path, inbox: &Inbox) -> Result<Vec<u8>, String> {
    let mut fields = inbox.fields.clone();
    apply_defaults(dir, &mut fields);
    let fields = records::encode(inbox, fields)?;
    let data = properties::encode(&fields, false);
    let mut bytes = Vec::with_capacity(HEADER.len() + 65 + data.len());
    bytes.extend_from_slice(HEADER);
    bytes.extend_from_slice(digest(&data).as_bytes());
    bytes.push(b'\n');
    bytes.extend_from_slice(&data);
    Ok(bytes)
}

/// Strict read with no disk changes. A missing file is an empty agenda. A
/// damaged or unsupported existing file is never mistaken for a new install.
pub fn load(dir: &Path) -> Result<Inbox, String> {
    let mut inbox = if let Some(bytes) = read_optional(&dir.join(INBOX_FILE))? {
        let state = decode(&bytes);
        if state.damaged() {
            return Err(DAMAGED.into());
        }
        state.inbox
    } else {
        Inbox::default()
    };
    apply_defaults(dir, &mut inbox.fields);
    Ok(inbox)
}

/// Recover usable records for display. Copy the exact damaged bytes to a
/// separate, non-overwriting file before reporting any partial result. Until
/// explicitly accepted, a recovery cannot be committed by ordinary save().
pub fn load_with_recovery(dir: &Path) -> Result<Loaded, String> {
    let mut loaded = Loaded {
        inbox: Inbox::default(),
        recovery: None,
    };
    if let Some(bytes) = read_optional(&dir.join(INBOX_FILE))? {
        let state = decode(&bytes);
        if state.damaged() {
            let original_hash = digest(&bytes);
            let backup = backup(dir, &format!("corrupt-{}", &original_hash[..16]), &bytes)?;
            let newer_format = state.unreadable
                && properties::parse(&bytes).is_ok_and(|(fields, _)| {
                    fields
                        .get("format")
                        .is_some_and(|s| !s.is_empty() && s != "1")
                });
            loaded.recovery = Some(Recovery {
                backup,
                skipped: state.skipped,
                settings_reset: state.settings_reset,
                unreadable: state.unreadable,
                original_hash,
                newer_format,
            });
        }
        loaded.inbox = state.inbox;
    }
    apply_defaults(dir, &mut loaded.inbox.fields);
    Ok(loaded)
}

/// The first Rust commit over a Java file preserves the complete original.
/// The backup is strictly limited to inbox.properties. In particular it never
/// enumerates the directory or copies settings, protected keys or sessions.
pub fn save(dir: &Path, inbox: &Inbox) -> Result<(), String> {
    let path = dir.join(INBOX_FILE);
    let encoded = encode(dir, inbox)?;
    let Some(bytes) = read_optional(&path)? else {
        // A file created during the first write also deserves protection.
        return write_new(&path, &encoded).map_err(|e| format!("无法创建本机事项文件。{e}"));
    };
    if bytes == encoded {
        return Ok(());
    }
    // Even a correctly checksummed file may use a future schema or contain
    // invalid records. Never let a fallback snapshot overwrite such a file.
    if decode(&bytes).damaged() {
        return Err(DAMAGED.into());
    }
    if !bytes.starts_with(HEADER) {
        backup(dir, "pre-0.6.0", &bytes)?;
        if read_optional(&path)?.as_deref() != Some(&bytes) {
            return Err("备份期间事项文件发生了变化，请重新打开。".into());
        }
    }
    atomic_write(&path, &encoded)
}

/// Commit an explicitly accepted recovery, never a future schema. Both the
/// primary file and its independent copy must still match the original bytes.
/// Subsequent commits use save() normally.
pub fn save_recovered(dir: &Path, inbox: &Inbox, recovery: &Recovery) -> Result<(), String> {
    if recovery.newer_format {
        return Err("此版本无法写入其他格式的事项文件。".into());
    }
    let path = dir.join(INBOX_FILE);
    let encoded = encode(dir, inbox)?;
    let expected = format!("{INBOX_FILE}.corrupt-{}", &recovery.original_hash[..16]);
    if !recovery.backup.starts_with(dir)
        || recovery.backup.parent() != Some(dir)
        || !recovery
            .backup
            .file_name()
            .and_then(|s| s.to_str())
            .is_some_and(|s| s.starts_with(&expected))
        || !read_optional(&recovery.backup)?.is_some_and(|b| digest(&b) == recovery.original_hash)
        || !read_optional(&path)?.is_some_and(|b| digest(&b) == recovery.original_hash)
    {
        return Err("原文件或备份已发生变化，请重新打开后再恢复。".into());
    }
    atomic_write(&path, &encoded)
}

fn backup(dir: &Path, tag: &str, data: &[u8]) -> Result<PathBuf, String> {
    let base = format!("{INBOX_FILE}.{tag}");
    for i in 1..=128 {
        let path = if i == 1 {
            dir.join(&base)
        } else {
            dir.join(format!("{base}-{i}"))
        };
        match write_new(&path, data) {
            Ok(()) => {
                if read_optional(&path)?.as_deref() != Some(data) {
                    return Err("无法核实事项备份，已保留原件。".into());
                }
                return Ok(path);
            }
            Err(e) if e.kind() == ErrorKind::AlreadyExists => {
                if read_optional(&path)?.as_deref() == Some(data) {
                    return Ok(path);
                }
            }
            Err(e) => return Err(format!("无法备份本机事项，已保留原件。{e}")),
        }
    }
    Err("无法为事项备份创建独立文件，已保留原件。".into())
}
