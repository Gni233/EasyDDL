use super::*;
use crate::test_support::{record, release as asset, Offline};
use serde_json::json;
use std::{fs, io::Cursor, sync::atomic::Ordering, time::SystemTime};

#[test]
fn only_three_strict_numeric_parts() {
    for valid in ["0.0.0", "0.6.0", "12345.99999.10"] {
        assert!(valid_version(valid));
    }
    for invalid in [
        "",
        "1",
        "1.0",
        "1.2.3.4",
        "1.0.00",
        "0.01.0",
        "+0.6.1",
        "123456.0.0",
        "0.6.1-rc1",
        "0.6.1 ",
        "v0.6.0",
        "0.6.９",
        "../0.6.0",
    ] {
        assert!(!valid_version(invalid), "{invalid}");
        assert!(!newer("100.2.2", invalid));
        assert!(!newer(invalid, "0.0.0"));
    }
    assert!(newer("0.6.0", "0.5.173"));
    assert!(newer("0.6.100", "0.6.99"));
    assert!(!newer("0.6.0", "0.6.0"));
    assert!(!newer("0.5.999", "0.6.0"));
}

#[test]
fn selects_highest_formal_release_of_the_current_package_type() {
    let portable = asset(Kind::Portable, "0.6.12", b"zip");
    let setup = asset(Kind::Setup, "0.6.10", b"setup");
    let msix = asset(Kind::Notifications, "0.7.0", b"msix");
    let old = asset(Kind::Portable, "0.6.9", b"old");
    let mut preview = record(&asset(Kind::Portable, "0.8.0", b"preview"));
    preview["prerelease"] = true.into();
    let mut draft = record(&asset(Kind::Portable, "0.9.0", b"draft"));
    draft["draft"] = true.into();
    let catalog = json!([
        null,
        preview,
        record(&msix),
        record(&portable),
        record(&setup),
        record(&old),
        draft
    ])
    .to_string();
    for release in [portable, setup, msix] {
        let found = select(catalog.as_bytes(), release.kind, "0.6.0")
            .unwrap()
            .unwrap();
        assert_eq!(found, release);
        assert_eq!(
            found.page(),
            format!(
                "https://github.com/Gni233/EasyDDL/releases/tag/v{}",
                release.version
            )
        );
        assert!(select(catalog.as_bytes(), release.kind, &release.version)
            .unwrap()
            .is_none());
    }
}

#[test]
fn rejects_mismatched_unsigned_or_incomplete_assets() {
    let release = asset(Kind::Setup, "0.6.1", b"fixture");
    for (field, bad) in [
        ("state",json!("pending")), ("size",json!(0)), ("size",json!(-1)),
        ("size",json!(MAX_PACKAGE+1)), ("size",json!(3.5)), ("size",json!("7")),
        ("digest",Value::Null), ("digest",json!("sha256:123")),
        ("digest",json!(format!("sha256:{}","F".repeat(64)))),
        ("name",json!("easyddl-win-x64-0.6.1.zip")),
        ("browser_download_url",json!("https://github.com/Gni233/Other/releases/download/v0.6.1/easyddl-win-setup-x64-0.6.1.exe")),
        ("browser_download_url",json!("https://other.invalid/file")),
        ("browser_download_url",json!(format!("{}?extra",release.download_url()))),
    ] {
        let mut row = record(&release);
        row["assets"][0][field] = bad;
        assert!(select(json!([row]).to_string().as_bytes(),release.kind,"0.6.0").unwrap().is_none(), "{field}");
    }
    for invalid in ["", "{}", "[broken"] {
        assert!(select(invalid.as_bytes(), release.kind, "0.6.0").is_err());
    }
    assert!(select(b"[]", release.kind, "invalid").is_err());
    assert!(select(&vec![b' '; METADATA_LIMIT + 1], release.kind, "0.6.0").is_err());
}

#[test]
fn manual_check_bypasses_cache_and_automatic_check_refreshes_stale_or_bad_cache() {
    let home = tempfile::tempdir().unwrap();
    let client = Offline::default();
    let release = asset(Kind::Notifications, "0.6.1", b"fixture");
    let catalog = json!([record(&release)]).to_string();
    let cancelled = AtomicBool::new(false);
    let perform = |automatic| {
        check(
            &client,
            home.path(),
            release.kind,
            "0.6.0",
            automatic,
            &cancelled,
        )
        .unwrap()
    };
    client.respond(200, &catalog);
    assert_eq!(perform(true).as_ref(), Some(&release));
    assert_eq!(perform(true).as_ref(), Some(&release));
    assert_eq!(client.requests().len(), 1);
    client.respond(200, "[]");
    assert!(perform(false).is_none());
    assert!(perform(true).is_none());
    let cache = home.path().join("updates").join(CACHE);
    let file = File::options().write(true).open(&cache).unwrap();
    file.set_modified(SystemTime::now() - CHECK_INTERVAL)
        .unwrap();
    drop(file);
    client.respond(200, &catalog);
    assert_eq!(perform(true).as_ref(), Some(&release));
    fs::write(&cache, b"{").unwrap();
    client.respond(200, "[]");
    assert!(perform(true).is_none());
    assert_eq!(client.requests().len(), 4);
}

#[test]
fn invalid_online_metadata_never_replaces_a_working_cache() {
    let home = tempfile::tempdir().unwrap();
    let client = Offline::default();
    let cancelled = AtomicBool::new(false);
    client.respond(200, b"[]");
    client.respond(200, b"not json");
    client.respond(200, vec![b' '; METADATA_LIMIT + 1]);
    let perform = || {
        check(
            &client,
            home.path(),
            Kind::Portable,
            "0.6.0",
            false,
            &cancelled,
        )
    };
    assert!(perform().is_ok());
    assert!(perform().is_err());
    assert!(perform().is_err());
    assert_eq!(
        fs::read(home.path().join("updates").join(CACHE)).unwrap(),
        b"[]"
    );
}

#[test]
fn bounded_progress_hash_length_and_interruption() {
    let bytes = vec![0x45u8; 7_000_000];
    let release = asset(Kind::Portable, "0.6.1", &bytes);
    let cancelled = AtomicBool::new(false);
    let mut progress = Vec::new();
    transfer(
        Cursor::new(&bytes),
        std::io::sink(),
        &release,
        &cancelled,
        |n| progress.push(n),
    )
    .unwrap();
    assert_eq!(progress.last(), Some(&release.bytes));
    assert!(progress.len() <= 101 && progress.len() > 1);
    assert!(progress.windows(2).all(|pair| pair[0] < pair[1]));
    let small = asset(Kind::Portable, "0.6.1", b"correct");
    for wrong in [b"wrong!!".as_slice(), b"short", b"correct+", b""] {
        assert!(transfer(wrong, std::io::sink(), &small, &cancelled, |_| {}).is_err());
    }
    assert!(transfer(
        Cursor::new(&bytes),
        std::io::sink(),
        &release,
        &cancelled,
        |_| cancelled.store(true, Ordering::Release)
    )
    .is_err());
}

#[test]
fn atomic_download_reuse_and_unchanged_destination_on_failure() {
    let home = tempfile::tempdir().unwrap();
    let dir = home.path().join("updates");
    fs::create_dir(&dir).unwrap();
    let client = Offline::default();
    let release = asset(Kind::Setup, "0.6.1", b"checked");
    let file = dir.join(release.file_name());
    fs::write(&file, b"old copy").unwrap();
    let stop = AtomicBool::new(false);
    let run = || download(&client, home.path(), &release, &stop, |_| {});
    client.respond(200, b"corrupt");
    assert!(run().is_err());
    assert_eq!(fs::read(&file).unwrap(), b"old copy");
    assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
    client.respond(200, b"checked");
    run().unwrap();
    assert!(verified(home.path(), &release, &stop));
    run().unwrap();
    assert_eq!(client.requests().len(), 2);
    fs::write(&file, b"changed").unwrap();
    assert!(!verified(home.path(), &release, &stop));
    assert!(run().is_err());
    assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
}
