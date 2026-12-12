//! Simulate owner transitions. No user windows or shell functions are called.

use super::*;
use std::cell::Cell;

#[derive(Default)]
struct Fake {
    current: Cell<HWND>,
    saved: Cell<HWND>,
    shown: Cell<bool>,
    hidden_target: bool,
    foreign: bool,
    attach_failed: bool,
    restore_failed: bool,
}

impl Ownership for Fake {
    fn owner(&self) -> HWND {
        self.current.get()
    }
    fn original(&self) -> HWND {
        self.saved.get()
    }
    fn target_visible(&self, _: HWND) -> bool {
        !self.hidden_target
    }

    fn remember(&self, previous: HWND) -> bool {
        if self.foreign {
            return false;
        }
        self.saved.set(saved_owner(previous));
        true
    }

    fn restore(&self, previous: HWND, show: bool) -> bool {
        if previous.is_null() {
            return true;
        }
        if self.restore_failed {
            return false;
        }
        self.current.set(if previous == NO_PREVIOUS_OWNER {
            null_mut()
        } else {
            previous
        });
        self.saved.set(null_mut());
        self.shown.set(show);
        true
    }

    fn attach(&self, target: HWND) -> bool {
        self.current.set(target);
        !self.attach_failed
    }
}

fn fake_handle(value: usize) -> HWND {
    std::ptr::without_provenance_mut(value)
}

#[test]
fn attachment_is_idempotent_and_restores_even_an_absent_owner() {
    for original in [null_mut(), fake_handle(3)] {
        let card = Fake::default();
        card.current.set(original);
        assert_eq!(update_owner(&card, fake_handle(4), false), 1);
        assert_eq!(card.original(), saved_owner(original));
        assert_eq!(update_owner(&card, fake_handle(4), true), 1);
        assert!(!card.shown.get());
        assert_eq!(update_owner(&card, fake_handle(5), false), 1);
        assert_eq!(card.original(), saved_owner(original));
        assert_eq!(card.owner(), fake_handle(5));
        assert_eq!(update_owner(&card, null_mut(), true), 0);
        assert!(card.shown.get());
        assert_eq!(card.owner(), original);
        assert!(card.original().is_null());
    }
}

#[test]
fn missing_desktop_or_foreign_owner_is_nonfatal_and_never_changes_ownership() {
    for card in [
        Fake {
            hidden_target: true,
            ..Fake::default()
        },
        Fake {
            foreign: true,
            ..Fake::default()
        },
    ] {
        card.current.set(fake_handle(3));
        assert_eq!(update_owner(&card, fake_handle(4), false), 0);
        assert_eq!(card.owner(), fake_handle(3));
        assert!(card.original().is_null());
    }
}

#[test]
fn failed_attachment_rolls_back_or_reports_restore_failure() {
    let mut card = Fake {
        attach_failed: true,
        ..Fake::default()
    };
    assert_eq!(update_owner(&card, fake_handle(4), true), 0);
    assert!(card.shown.get());
    assert!(card.owner().is_null());
    card.restore_failed = true;
    assert_eq!(update_owner(&card, fake_handle(4), false), 2);
    assert_eq!(update_owner(&card, null_mut(), true), 2);
    assert_eq!(card.original(), NO_PREVIOUS_OWNER);
}
