//! Synthetic, offline equivalents of GitHubSyncCases and DesktopStandbyCases.
//! No test uses an actual network connection or live credential vault.

mod envelope;
mod flow;
mod repository;
mod service;
mod writer;

use super::{first_delay, standby_check, Phase, Status};

#[test]
fn resume_keeps_the_original_sync_interval() {
    let now = 12_000_000;
    let linked = Status {
        phase: Phase::Connected,
        last_success: now,
        has_recovery_key: true,
        repository_access_required: false,
        repository_check_pending: false,
    };
    assert_eq!(first_delay(linked, now + 120_000, true), 180_000);
    assert_eq!(first_delay(linked, now + 299_500, true), 5_000);
    assert_eq!(first_delay(linked, now - 60_000, true), 5_000);
    assert_eq!(first_delay(linked, now, false), 5_000);
    assert_eq!(standby_check(Some(linked), now + 300_000), now + 300_000);
    assert_eq!(standby_check(Some(linked), 0), -1);
    assert_eq!(standby_check(None, now), -1);
    assert_eq!(
        standby_check(
            Some(Status {
                repository_access_required: true,
                ..linked
            }),
            now
        ),
        -1
    );
    assert_eq!(
        standby_check(
            Some(Status {
                repository_check_pending: true,
                ..linked
            }),
            now
        ),
        -1
    );
    for phase in [
        Phase::SignIn,
        Phase::InstallApp,
        Phase::FinishSetup,
        Phase::RecoveryKey,
        Phase::Connected,
    ] {
        let pending = Status {
            phase,
            last_success: 0,
            has_recovery_key: false,
            ..linked
        };
        assert_eq!(
            standby_check(Some(pending), now),
            if phase == Phase::SignIn { i64::MAX } else { -1 }
        );
        assert!(!pending.label().is_empty());
    }
    assert!(linked.label().starts_with("上次同步"));
}
