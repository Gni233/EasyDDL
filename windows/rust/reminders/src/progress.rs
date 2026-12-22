use std::collections::BTreeMap;
use std::fmt::Write;

/// A local delivery journal, separate from the synchronized inbox.
pub const PROGRESS_FILE: &str = "reminder-progress.tsv";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Delivery {
    deadline: i64,
    at: i64,
}

/// High-water marks for multi-stage reminders. The key on disk is the inbox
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
            if fields.next().is_none() && id > 0 && deadline > now && at > 0 && at < deadline {
                // Same-deadline rows can appear out of order after recovery.
                // An older stage must not make a delivered reminder due again.
                progress.record(id, deadline, at);
            }
        }
        progress
    }

    /// Deterministic Windows text (UTF-8 without BOM) for atomic replacement.
    /// Only opaque ids and timestamps are written, never titles or originals.
    pub fn encode(&self, now: i64) -> String {
        let mut text = String::new();
        for (&id, &Delivery { deadline, at }) in &self.sent {
            if deadline > now {
                let _ = write!(text, "{id}\t{deadline}\t{at}\r\n");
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

    /// Record the scheduled instant (not the later time of a catch-up send).
    pub fn record(&mut self, id: i64, deadline: i64, at: i64) -> bool {
        if id <= 0 || at >= deadline || at <= self.through(id, deadline) {
            return false;
        }
        self.sent.insert(id, Delivery { deadline, at });
        true
    }

    pub fn prune(&mut self, now: i64) {
        self.sent.retain(|_, receipt| receipt.deadline > now);
    }
}
