//! Windows release discovery, verified installation handoff, and user-initiated feedback.
//!
//! Creating a session does not make a request. Call [UpdateSession::start] once for
//! automatic checks, and poll its screen on the UI thread. Only the caller may
//! open an [InstallAction], after the normal unsaved-work and shutdown sequence.

mod feedback;
mod files;
mod install;
mod net;
mod release;
mod session;
#[cfg(test)]
mod test_support;
mod windows;

pub use feedback::{
    FeedbackScreen, FeedbackSession, IMAGE_LIMIT, INVITATION, MAX_IMAGES, MAX_IMAGE_BYTES, MAX_TEXT,
};
pub use install::{forward, record_started, InstallAction};
pub use release::{newer, valid_version, Kind, Release};
pub use session::{Phase, Screen, UpdateSession, NOTICE_MILLIS};

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Used by the build-only verifier. This never changes the user's trust
/// store or authorizes a package installation.
#[doc(hidden)]
pub fn verify_staged_signature(path: &std::path::Path) -> bool {
    windows::verify_staged_signature(path)
}

use std::sync::{
    atomic::{AtomicBool, Ordering},
    Mutex, MutexGuard,
};

fn check_running(cancelled: &AtomicBool) -> Result<(), String> {
    if cancelled.load(Ordering::Acquire) {
        return Err("操作已取消。".into());
    }
    Ok(())
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}
