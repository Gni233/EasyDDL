use futures_channel::oneshot;
use std::future::{poll_fn, Future};
use std::pin::pin;
use std::task::Poll;
use url::Url;

/// Race an operation with a GUI timer without blocking the STA message pump.
pub(crate) async fn timed<T>(
    operation: impl Future<Output = T>,
    deadline: impl Future<Output = ()>,
) -> Option<T> {
    let mut operation = pin!(operation);
    let mut deadline = pin!(deadline);
    poll_fn(|cx| {
        if let Poll::Ready(value) = operation.as_mut().poll(cx) {
            Poll::Ready(Some(value))
        } else {
            deadline.as_mut().poll(cx).map(|()| None)
        }
    })
    .await
}

fn same_address(a: &str, b: &str) -> bool {
    Url::parse(a)
        .ok()
        .zip(Url::parse(b).ok())
        .is_some_and(|(a, b)| a == b)
}

struct Pending {
    serial: u64,
    id: Option<u64>,
    expected: Option<String>,
    completion: Option<oneshot::Sender<bool>>,
}

impl Pending {
    fn finish(&mut self, success: bool) {
        if let Some(tx) = self.completion.take() {
            let _ = tx.send(success);
        }
    }
}

/// A completion belongs only to the navigation that started for the plan.
/// Late events for a canceled HTTP route cannot release its HTTPS replacement.
#[derive(Default)]
pub(crate) struct NavigationState {
    current: Option<u64>,
    ready: bool,
    abandoned: bool,
    replacement: Option<String>,
    pending: Option<Pending>,
    serial: u64,
}

impl NavigationState {
    pub(crate) fn document(&self) -> Option<u64> {
        self.current.filter(|_| self.ready)
    }

    pub(crate) fn current(&self) -> Option<u64> {
        self.current
    }

    /// A sign-in probe may run at DOMContentLoaded, before all page resources
    /// have completed. Rejected, superseded and timed-out loads stay excluded.
    pub(crate) fn active(&self, id: u64) -> bool {
        self.current == Some(id)
            && !self.abandoned
            && self.replacement.is_none()
            && !self.awaiting_start()
    }

    pub(crate) fn can_reuse(&self, source: &str, destination: &str) -> bool {
        self.ready && same_address(source, destination)
    }

    fn awaiting_start(&self) -> bool {
        self.pending
            .as_ref()
            .is_some_and(|p| p.id.is_none() && p.completion.is_some())
    }

    pub(crate) fn plan(&mut self, destination: &str) -> (u64, oneshot::Receiver<bool>) {
        if let Some(previous) = self.pending.as_mut() {
            previous.finish(false);
        }
        self.ready = false;
        self.replacement = None;
        self.serial = self.serial.wrapping_add(1);
        let (tx, rx) = oneshot::channel();
        self.pending = Some(Pending {
            serial: self.serial,
            id: None,
            expected: Some(destination.to_owned()),
            completion: Some(tx),
        });
        (self.serial, rx)
    }

    pub(crate) fn starting(&mut self, id: u64, address: &str, redirected: bool) -> bool {
        if redirected {
            return self.active(id);
        }
        self.current = Some(id);
        self.ready = false;
        self.abandoned = false;
        self.replacement = None;
        if let Some(p) = self.pending.as_mut().filter(|p| p.completion.is_some()) {
            if p.expected
                .as_deref()
                .is_some_and(|expected| same_address(address, expected))
            {
                p.id = Some(id);
                p.expected = None;
            } else {
                p.finish(false);
            }
        }
        true
    }

    pub(crate) fn replace(&mut self, id: u64, address: &str) {
        if self.current != Some(id) || self.abandoned {
            return;
        }
        self.replacement = Some(address.to_owned());
        if let Some(p) = self
            .pending
            .as_mut()
            .filter(|p| p.id == Some(id) && p.completion.is_some())
        {
            p.expected = Some(address.to_owned());
        }
    }

    pub(crate) fn can_replace(&self, id: u64, address: &str) -> bool {
        self.current == Some(id) && !self.abandoned && self.replacement.as_deref() == Some(address)
    }

    pub(crate) fn reject(&mut self, id: u64) {
        if self.current != Some(id) {
            return;
        }
        self.abandoned = true;
        self.ready = false;
        self.replacement = None;
        if let Some(p) = self.pending.as_mut().filter(|p| p.id == Some(id)) {
            p.finish(false);
        }
    }

    pub(crate) fn completed(&mut self, id: u64, success: bool, canceled: bool) -> bool {
        if !self.active(id) {
            return false;
        }
        self.ready = success && !canceled;
        self.abandoned = !self.ready;
        if let Some(p) = self.pending.as_mut().filter(|p| p.id == Some(id)) {
            p.finish(self.ready);
        }
        !canceled
    }

    pub(crate) fn ready_for(&self, serial: u64) -> bool {
        self.pending.as_ref().is_some_and(|p| {
            p.serial == serial && p.id.is_some() && p.id == self.current && self.ready
        })
    }

    pub(crate) fn release(&mut self, serial: u64, timed_out: bool) {
        let Some(p) = self.pending.as_mut().filter(|p| p.serial == serial) else {
            return;
        };
        if (timed_out || p.completion.is_some()) && (p.id.is_none() || p.id == self.current) {
            self.abandoned = true;
            self.ready = false;
            self.replacement = None;
            p.finish(false);
        }
        self.pending = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOME: &str = "https://i.chaoxing.com/";
    const COURSE: &str = "https://mooc.ucas.edu.cn/courselist/mycourse";

    #[test]
    fn login_probe_accepts_only_the_active_loading_or_ready_document() {
        let mut state = NavigationState::default();
        state.starting(1, HOME, false);
        assert!(state.active(1));
        assert!(state.document().is_none());
        state.replace(1, COURSE);
        assert!(!state.active(1));
        state.starting(2, COURSE, false);
        assert!(!state.active(1));
        assert!(state.active(2));
        state.completed(2, true, false);
        assert!(state.active(2));
        let (plan, _rx) = state.plan(HOME);
        assert!(!state.active(2));
        state.starting(3, HOME, false);
        state.release(plan, true);
        assert!(!state.active(3));
        state.starting(4, HOME, false);
        state.completed(4, false, false);
        assert!(!state.active(4));
    }

    #[test]
    fn upgrade_does_not_resolve_the_plan_until_replacement_completes() {
        let mut state = NavigationState::default();
        let (serial, mut result) = state.plan(HOME);
        assert!(state.starting(10, "https://i.chaoxing.com", false));
        assert!(state.starting(10, "http://ecourse.ucas.ac.cn/", true));
        state.replace(10, COURSE);
        assert!(state.can_replace(10, COURSE));
        assert!(!state.completed(10, false, true));
        assert!(!state.starting(10, HOME, true));
        assert_eq!(result.try_recv(), Ok(None));
        assert!(state.starting(11, COURSE, false));
        assert!(!state.completed(10, true, false));
        assert!(state.completed(11, true, false));
        assert_eq!(result.try_recv(), Ok(Some(true)));
        assert!(state.ready_for(serial));
        state.release(serial, false);
        assert!(state.can_reuse(COURSE, COURSE));
        assert!(!state.can_reuse(COURSE, HOME));
    }

    #[test]
    fn stale_or_unplanned_events_do_not_confirm_a_requested_document() {
        let mut state = NavigationState::default();
        state.starting(1, HOME, false);
        let (serial, mut rx) = state.plan(COURSE);
        assert!(!state.completed(1, true, false));
        assert!(!state.starting(1, COURSE, true));
        state.starting(2, HOME, false);
        assert_eq!(rx.try_recv(), Ok(Some(false)));
        state.completed(2, true, false);
        assert!(!state.ready_for(serial));
        state.release(serial, false);
        assert_eq!(state.document(), Some(2));
    }

    #[test]
    fn timeout_and_rejection_discard_late_results() {
        let mut state = NavigationState::default();
        let (serial, mut rx) = state.plan(HOME);
        state.starting(1, HOME, false);
        state.release(serial, true);
        assert_eq!(rx.try_recv(), Ok(Some(false)));
        assert!(!state.completed(1, true, false));
        assert!(state.document().is_none());
        let (old, mut first) = state.plan(HOME);
        let (new, mut second) = state.plan(COURSE);
        state.release(old, true);
        assert_eq!(first.try_recv(), Ok(Some(false)));
        state.starting(2, COURSE, false);
        state.reject(2);
        assert_eq!(second.try_recv(), Ok(Some(false)));
        assert!(!state.completed(2, true, false));
        assert!(!state.ready_for(new));
        state.release(new, false);
    }
}
