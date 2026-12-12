use crate::{check, envelope, Inbox, SyncResult};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

const ATTEMPTS: usize = 4;
const CONFLICT: &str = "同步版本冲突，已有数据保留。";

pub(super) struct Head {
    pub revision: String,
    pub ciphertext: Vec<u8>,
}

pub(super) trait Repository {
    /// None is reserved for a verified repository whose root confirms absence.
    fn read(&mut self) -> SyncResult<Option<Head>>;

    /// None is create-only. False means a competing write changed the head.
    fn put(&mut self, revision: Option<&str>, ciphertext: &[u8]) -> SyncResult<bool>;
}

pub(super) fn exchange(
    workspace: &str,
    key: &str,
    mut combined: Value,
    repository: &mut impl Repository,
    cancelled: &AtomicBool,
    inbox: &mut impl Inbox,
) -> SyncResult<Value> {
    for _ in 0..ATTEMPTS {
        check(cancelled)?;
        let head = repository.read()?;
        check(cancelled)?;

        // Carry all edits seen on previous attempts forward, even when the next
        // competing writer did not yet observe them.
        let (revision, unchanged) = if let Some(head) = head {
            let remote = envelope::open(workspace, key, &head.ciphertext)?;
            drop(head.ciphertext);
            combined = easyddl_syncstate::merge(&combined, &remote).map_err(|_| CONFLICT)?;
            let same = combined == remote || easyddl_syncstate::same_revision(&combined, &remote)?;
            (Some(head.revision), same)
        } else {
            (None, false)
        };
        check(cancelled)?;
        inbox.verify(workspace, &combined)?;
        check(cancelled)?;
        if unchanged {
            return Ok(combined);
        }
        let ciphertext = envelope::seal(workspace, key, &combined)?;
        check(cancelled)?;
        if repository.put(revision.as_deref(), &ciphertext)? {
            return Ok(combined);
        }
    }
    Err("同步文件仍在其他设备更新，稍后重试。".into())
}
