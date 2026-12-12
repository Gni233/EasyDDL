//! Submission evidence is advisory. The parent owns receipt validation.
//! No slot is retired without an explicit approval for this exact attempt.
use std::{
    cell::{Cell, OnceCell},
    rc::Rc,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use serde_json::{json, Value};

use crate::{
    protocol::{evidence, CLEAN, CONFIRMED, UNAVAILABLE},
    store::{Revisions, Store},
};

const DEPARTURE: Duration = Duration::from_secs(7);
const VALIDITY: Duration = Duration::from_secs(20);

#[derive(Debug)]
pub(crate) struct Attempt {
    pub id: String,
    pub versions: Revisions,
    pub summary: Option<(String, String)>, // editor slot and desktop transfer ID
    pub document: String,
    pub before: Option<Value>,
    pub sent_at: i64,
    started: Instant,
    pub recorded: Cell<bool>,
}

impl Attempt {
    pub fn new(
        id: String,
        versions: Revisions,
        summary: Option<(String, String)>,
        document: String,
        before: Option<Value>,
    ) -> Self {
        let sent_at = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_millis() as i64;
        Self {
            id,
            versions,
            summary,
            document,
            before,
            sent_at,
            started: Instant::now(),
            recorded: Cell::new(false),
        }
    }

    pub fn departing(&self) -> bool {
        self.started.elapsed() < DEPARTURE
    }

    pub fn started_event(&self) -> String {
        format!("WORK_SUBMIT_STARTED\t{}\t{}", self.id, self.sent_at)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Phase {
    AwaitingEvidence,
    AwaitingReply,
    Continue,
    Confirmed,
    Released,
}

/// Retained by the asynchronous reader and by the active window. All access
/// is serialized on the WebView STA. A new navigation invalidates both views.
pub(crate) struct Returned {
    attempt: Rc<Attempt>,
    navigation: u64,
    phase: Cell<Phase>,
    landing: OnceCell<String>,
}

impl Returned {
    pub fn new(attempt: Rc<Attempt>, navigation: u64) -> Self {
        Self {
            attempt,
            navigation,
            phase: Cell::new(Phase::AwaitingEvidence),
            landing: OnceCell::new(),
        }
    }

    pub fn summary_id(&self) -> Option<&str> {
        self.attempt.summary.as_ref().map(|(_, id)| id.as_str())
    }

    pub fn current(&self, navigation: u64) -> bool {
        self.navigation == navigation
            && self.attempt.started.elapsed() < VALIDITY
            && !matches!(self.phase.get(), Phase::Confirmed | Phase::Released)
    }

    pub fn matching_landing(&self, address: &str) -> bool {
        self.landing.get().is_none_or(|page| page == address)
    }

    fn accepts_reply(&self, id: &str, navigation: u64) -> bool {
        self.attempt.id == id
            && self.current(navigation)
            && self.phase.get() == Phase::AwaitingReply
    }

    pub fn offer(
        &self,
        navigation: u64,
        address: &str,
        kind: &str,
        proof: &Value,
    ) -> Option<String> {
        if !self.current(navigation)
            || !self.matching_landing(address)
            || !matches!(self.phase.get(), Phase::AwaitingEvidence | Phase::Continue)
        {
            return None;
        }
        let attempt = &self.attempt;
        let event = evidence(
            "WORK_SUBMISSION_EVIDENCE",
            &json!({
                "id": attempt.id,
                "sentAt": attempt.sent_at,
                "document": attempt.document,
                "before": attempt.before,
                "kind": kind,
                "proof": proof,
            }),
        )?;
        self.landing.get_or_init(|| address.to_string());
        self.phase.set(Phase::AwaitingReply);
        Some(event)
    }

    pub fn ask_more(&self, id: &str, navigation: u64) {
        if self.accepts_reply(id, navigation) {
            self.phase.set(Phase::Continue);
        }
    }

    pub fn wants_more(&self) -> bool {
        self.phase.get() == Phase::Continue
    }

    pub fn confirmed(&self) -> bool {
        self.phase.get() == Phase::Confirmed
    }

    pub fn confirm(&self, id: &str, navigation: u64, store: &Store) -> Result<Vec<String>, String> {
        if !self.accepts_reply(id, navigation) {
            return Ok(vec![]);
        }
        let retired = store.retire(&self.attempt.versions)?;
        let mut events = Vec::new();
        if let Some((slot, id)) = &self.attempt.summary {
            let kind = if retired.contains(slot) {
                CONFIRMED
            } else {
                UNAVAILABLE
            };
            events.push(format!("{kind}\t{id}"));
        }
        if retired.len() == self.attempt.versions.len() {
            events.push(CLEAN.to_string());
        }
        self.phase.set(Phase::Confirmed);
        Ok(events)
    }

    pub fn release(&self) -> Option<String> {
        if matches!(self.phase.get(), Phase::Confirmed | Phase::Released) {
            return None;
        }
        self.phase.set(Phase::Released);
        self.summary_id().map(|id| format!("{UNAVAILABLE}\t{id}"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn aged(seconds: u64) -> Attempt {
        let mut value = Attempt::new(
            "11111111aaaa4444bbbb111111111111".into(),
            Revisions::from([("single".into(), "version".into())]),
            Some(("single".into(), "summary".into())),
            "synthetic".into(),
            None,
        );
        value.started -= Duration::from_secs(seconds);
        value
    }

    #[test]
    fn departure_and_confirmation_have_independent_monotonic_deadlines() {
        assert!(aged(0).departing());
        assert!(!aged(7).departing());
        assert!(Returned::new(Rc::new(aged(8)), 1).current(1));
        let expired = Returned::new(Rc::new(aged(20)), 1);
        assert!(!expired.current(1));
        assert!(expired.offer(1, "source", "list", &json!({})).is_none());
        assert_eq!(
            expired.release().as_deref(),
            Some("WORK_NATIVE_DRAFT_UNAVAILABLE\tsummary")
        );
        assert!(expired.release().is_none());
    }

    #[test]
    fn unsent_evidence_cannot_unlock_or_extend_an_attempt() {
        let attempt = Rc::new(aged(0));
        let returned = Returned::new(attempt.clone(), 3);
        assert!(returned
            .offer(3, "source", "detail", &json!("x".repeat(370_000)))
            .is_none());
        returned.ask_more(&attempt.id, 3);
        assert!(!returned.wants_more());
        assert!(!returned.accepts_reply(&attempt.id, 3));
        returned
            .offer(3, "source", "detail", &json!({"receipt":{}}))
            .unwrap();
        assert!(returned.accepts_reply(&attempt.id, 3));
        assert!(!returned.accepts_reply(&attempt.id, 2));
        assert!(!returned.matching_landing("different"));
        returned.release();
        assert!(!returned.accepts_reply(&attempt.id, 3));
    }
}
