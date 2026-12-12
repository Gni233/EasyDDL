use super::*;

/// If the installed helper was removed mid-upgrade, do not convert the
/// inability to check into "no courses" or a successful scan.
#[test]
fn missing_helper_never_advances_coverage_or_edits_the_inbox() {
    let root = scratch();
    let profile: PathBuf = root.path().join("offline");
    fs::create_dir(&profile).unwrap();
    let mut client = Courses::with_bridge(Bridge::fixture(&profile, &profile.join("missing.exe")));
    let mut db = inbox();
    let before = db.clone();
    if client.open(&db, UCAS, false, NOW).is_ok() {
        let events = run_to_end(&mut client, &mut db, NOW);
        assert!(!events.contains(&Event::Changed));
        assert_ne!(client.outcome(UCAS), Some(RunOutcome::Complete));
    }
    assert!(!coverage(&profile, &db, UCAS, NOW).recently_complete);
    assert_eq!(db, before);
    client.stop();
}
