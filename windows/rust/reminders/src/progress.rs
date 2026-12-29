use std::collections::BTreeMap;
use std::fmt::Write;

/// A local delivery journal, separate from the synchronized inbox.
pub const PROGRESS_FILE: &str = "reminder-progress.tsv";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Delivery {
    deadline: i64,
    at: i64,
    overrides_legacy: bool,
}

/// High-water marks for every delivered reminder. The key on disk is the inbox
/// item id. A mark applies only to the deadline that was actually announced.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Progress {
    sent: BTreeMap<i64, Delivery>,
}

impl Progress {
    /// Decode the Java journal. Broken and expired rows do not invalidate good
    /// rows for other items. A clock rollback must not invalidate a prior send.
    pub fn parse(tsv: &str, now: i64) -> Self {
        let mut progress = Self::default();
        for line in tsv.split(['\n', '\r']) {
            let mut fields = line.trim_end_matches('\t').split('\t');
            let mut number = || fields.next()?.parse::<i64>().ok();
            let (Some(id), Some(deadline), Some(at)) = (number(), number(), number()) else {
                continue;
            };
            let overrides_legacy = match fields.next() {
                None => false,
                Some("v2") if fields.next().is_none() => true,
                _ => continue,
            };
            if id > 0 && deadline > now && at > 0 && at < deadline {
                // Same-deadline rows can appear out of order after recovery.
                // Preserve both the high-water mark and the new receipt's provenance.
                progress.record_with_legacy(id, deadline, at, overrides_legacy);
            }
        }
        progress
    }

    /// Deterministic Windows text (UTF-8 without BOM) for atomic replacement.
    /// Only opaque ids and timestamps are written, never titles or originals.
    pub fn encode(&self, now: i64) -> String {
        let mut text = String::new();
        for (&id, receipt) in &self.sent {
            if receipt.deadline > now {
                let flag = if receipt.overrides_legacy { "\tv2" } else { "" };
                let _ = write!(text, "{id}\t{}\t{}{flag}\r\n", receipt.deadline, receipt.at);
            }
        }
        text
    }

    pub fn is_empty(&self) -> bool {
        self.sent.is_empty()
    }

    pub fn through(&self, id: i64, deadline: i64) -> i64 {
        self.sent
            .get(&id)
            .filter(|receipt| receipt.deadline == deadline)
            .map_or(0, |receipt| receipt.at)
    }

    /// An old per-deadline receipt has no threshold information. Preserve its
    /// suppression until an actual plan change supplies a conservative seed.
    pub fn through_with_legacy(&self, id: i64, deadline: i64, legacy: Option<i64>) -> i64 {
        if legacy == Some(deadline) && !self.overrides_legacy(id, deadline) {
            // In older releases a repeated-stage journal could coexist with a
            // later single-send marker. The earlier journal is not the last send.
            deadline
        } else {
            self.through(id, deadline)
        }
    }

    pub(crate) fn overrides_legacy(&self, id: i64, deadline: i64) -> bool {
        self.sent
            .get(&id)
            .is_some_and(|receipt| receipt.deadline == deadline && receipt.overrides_legacy)
    }

    /// Record the scheduled instant (not the later time of a catch-up send).
    pub fn record(&mut self, id: i64, deadline: i64, at: i64) -> bool {
        self.record_with_legacy(id, deadline, at, false)
    }

    /// A precise new single delivery or conservative plan migration certifies
    /// that any matching legacy marker no longer masks additional thresholds.
    pub(crate) fn record_with_legacy(
        &mut self,
        id: i64,
        deadline: i64,
        at: i64,
        overrides_legacy: bool,
    ) -> bool {
        if id <= 0 || at <= 0 || at >= deadline {
            return false;
        }
        let next = Delivery {
            deadline,
            at: at.max(self.through(id, deadline)),
            overrides_legacy: overrides_legacy || self.overrides_legacy(id, deadline),
        };
        if self.sent.get(&id) == Some(&next) {
            return false;
        }
        self.sent.insert(id, next);
        true
    }

    pub(crate) fn forget(&mut self, id: i64) {
        self.sent.remove(&id);
    }

    pub fn prune(&mut self, now: i64) {
        self.sent.retain(|_, receipt| receipt.deadline > now);
    }
}
