//! Isolated synthetic inputs. All test I/O uses a fresh, private directory.
use easyddl_domain::Inbox;
use easyddl_rules::{Rule, Scope};
use std::{
    fs,
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
};

static COUNTER: AtomicU64 = AtomicU64::new(0);

pub(crate) struct Temp(PathBuf);

impl Temp {
    pub(crate) fn new() -> Self {
        loop {
            let count = COUNTER.fetch_add(1, Ordering::Relaxed);
            let dir = std::env::temp_dir().join(format!(
                "easyddl-channels-fixture-{}-{count}",
                std::process::id()
            ));
            match fs::create_dir(&dir) {
                Ok(()) => return Self(dir),
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(e) => panic!("cannot create synthetic directory: {e}"),
            }
        }
    }
    pub(crate) fn path(&self) -> &Path {
        &self.0
    }
}
impl Drop for Temp {
    fn drop(&mut self) {
        if let Ok(entries) = fs::read_dir(&self.0) {
            for entry in entries.flatten() {
                if entry.file_type().is_ok_and(|t| t.is_file()) {
                    let _ = fs::remove_file(entry.path());
                }
            }
        }
        let _ = fs::remove_dir(&self.0);
    }
}

pub(crate) fn chat_inbox(source: &str, kinds: &[&str], groups: &[&str]) -> Inbox {
    let mut inbox = Inbox::default();
    let mut rule = Rule::from_scope(source, Scope::new(kinds), vec![]);
    if !groups.is_empty() {
        rule.chat_groups.insert(
            source.to_owned(),
            groups.iter().map(|s| s.to_string()).collect(),
        );
    }
    rule.write(&mut inbox).unwrap();
    inbox
}
