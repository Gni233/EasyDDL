use super::*;
use crate::test_support::release as asset;
use std::io::Cursor;
use zip::{write::SimpleFileOptions, CompressionMethod, ZipWriter};

const VERSION_NEXT: &str = "0.6.1";
const SCRIPT: &[u8] = b"// fixture";

struct Synthetic;
impl Authenticator for Synthetic {
    fn verify(
        &self,
        path: &Path,
        _: &File,
        version: &str,
        artifact: Artifact<'_>,
    ) -> Result<(), String> {
        if let Artifact::Payload(sums) = artifact {
            let expected = SCRIPTS
                .iter()
                .map(|name| format!("{:x}  {name}\n", Sha256::digest(SCRIPT)))
                .collect::<String>();
            if sums == expected.as_bytes() && fs::read(path).unwrap() == version.as_bytes() {
                return Ok(());
            }
        }
        Err("signature mismatch".into())
    }
}

fn options() -> SimpleFileOptions {
    SimpleFileOptions::default().compression_method(CompressionMethod::Deflated)
}

fn archive(entries: &[(String, Vec<u8>)], symlink: Option<&str>) -> Vec<u8> {
    let mut zip = ZipWriter::new(Cursor::new(Vec::new()));
    for (name, bytes) in entries {
        if symlink == Some(name.as_str()) {
            zip.add_symlink(name, "../../outside", options()).unwrap();
        } else {
            zip.start_file(name, options()).unwrap();
            zip.write_all(bytes).unwrap();
        }
    }
    zip.finish().unwrap().into_inner()
}

fn entries() -> Vec<(String, Vec<u8>)> {
    payload_names()
        .map(|name| {
            let bytes = if name.ends_with(".js") {
                SCRIPT
            } else {
                VERSION_NEXT.as_bytes()
            };
            (format!("EasyDDL/{name}"), bytes.to_vec())
        })
        .collect()
}

fn cache(data: &Path, bytes: &[u8]) -> Release {
    let release = asset(Kind::Portable, VERSION_NEXT, bytes);
    let dir = data.join("updates");
    fs::create_dir_all(&dir).unwrap();
    fs::write(dir.join(release.file_name()), bytes).unwrap();
    release
}

fn ready(data: &Path, release: &Release) -> InstallAction {
    prepare(data, release, &AtomicBool::new(false), &Synthetic)
        .map_err(|error| match error {
            PrepareError::Expired => "expired".into(),
            PrepareError::Failed(reason) => reason,
        })
        .unwrap()
}

#[test]
fn portable_is_staged_beside_original_and_activated_only_after_launch() {
    let home = tempfile::tempdir().unwrap();
    let data = home.path();
    let original = data.join(EXE);
    fs::write(&original, "original launcher").unwrap();
    fs::write(data.join("inbox.properties"), "original data").unwrap();
    fs::write(data.join(POINTER), "0.5.172").unwrap();
    let release = cache(data, &archive(&entries(), None));
    let action = ready(data, &release);
    let exe = action.path.clone();
    assert!(exe.starts_with(data.join(VERSIONS).join(VERSION_NEXT)));
    assert_eq!(pointer(data).unwrap(), "0.5.172");
    assert!(forward_target(data, &original, "0.6.0", &Synthetic).is_none());
    assert!(fs::write(&exe, b"cannot edit held launcher").is_err());
    assert!(fs::write(exe.with_file_name(SCRIPTS[0]), b"cannot edit held JS").is_err());
    drop(action);
    assert_eq!(ready(data, &release).path, exe);
    activate(data, &original, VERSION_NEXT, &Synthetic);
    assert_eq!(pointer(data).unwrap(), "0.5.172");
    activate(data, &exe, VERSION_NEXT, &Synthetic);
    assert_eq!(pointer(data).unwrap(), VERSION_NEXT);
    assert_eq!(
        forward_target(data, &original, "0.6.0", &Synthetic)
            .unwrap()
            .path,
        exe
    );
    assert!(forward_target(data, &exe, "0.6.0", &Synthetic).is_none());
    assert!(forward_target(data, &original, "0.6.1", &Synthetic).is_none());
    assert!(forward_target(data, &original, "0.6.2", &Synthetic).is_none());
    assert_eq!(
        fs::read_to_string(data.join("inbox.properties")).unwrap(),
        "original data"
    );
    assert_eq!(fs::read_to_string(original).unwrap(), "original launcher");
    fs::write(data.join(POINTER), "0.7.0").unwrap();
    activate(data, &exe, VERSION_NEXT, &Synthetic);
    assert_eq!(pointer(data).unwrap(), "0.7.0");
}

#[test]
fn forwarding_rechecks_scripts_executables_and_unknown_siblings() {
    let home = tempfile::tempdir().unwrap();
    let data = home.path();
    let original = data.join(EXE);
    fs::write(&original, "original").unwrap();
    let release = cache(data, &archive(&entries(), None));
    let exe = ready(data, &release).path.clone();
    activate(data, &exe, VERSION_NEXT, &Synthetic);
    let forwards = || forward_target(data, &original, "0.6.0", &Synthetic).is_some();
    assert!(forwards());
    for name in payload_names() {
        let target = exe.with_file_name(name);
        let original = fs::read(&target).unwrap();
        fs::write(&target, "changed").unwrap();
        assert!(!forwards(), "{name}");
        assert!(prepare(data, &release, &AtomicBool::new(false), &Synthetic).is_err());
        fs::write(&target, original).unwrap();
    }
    assert!(forwards());
    fs::write(exe.with_file_name("extra.dll"), "unexpected").unwrap();
    assert!(!forwards());
    fs::write(data.join(POINTER), "../0.6.1").unwrap();
    assert!(pointer(data).is_none());
}

#[test]
fn rejects_traversal_aliases_extra_files_legacy_layout_and_symlinks() {
    for invalid in [
        "EasyDDL/../../outside",
        "EasyDDL/../outside",
        "EasyDDL\\EasyDDL.exe",
        "EasyDDL/EasyDDL.exe:alternate",
        "EasyDDL/EasyDDL.exe.",
        "EasyDDL/./EasyDDL.exe",
        "EasyDdl/EasyDDL.exe",
        "EasyDDL/CON",
        "/EasyDDL/EasyDDL.exe",
        "C:/outside",
        "EasyDDL/runtime/bin/server/jvm.dll",
        "EasyDDL/EasyDDLResident.exe",
    ] {
        let mut entries = entries();
        entries[0].0 = invalid.into();
        assert_refused(&archive(&entries, None));
    }
    let mut extra = entries();
    extra.push(("EasyDDL/extra.dll".into(), vec![1]));
    assert_refused(&archive(&extra, None));
    assert_refused(&archive(&entries(), Some("EasyDDL/EasyDDLBridge.exe")));
    assert_refused(b"not a ZIP");
}

fn assert_refused(bytes: &[u8]) {
    let home = tempfile::tempdir().unwrap();
    let data = home.path();
    let release = cache(data, bytes);
    assert!(prepare(data, &release, &AtomicBool::new(false), &Synthetic).is_err());
    assert!(!data.join("outside").exists());
    assert!(!data.join(POINTER).exists());
    assert_eq!(fs::read_dir(data.join(VERSIONS)).unwrap().count(), 0);
}

#[test]
fn rejects_forged_zip_counts_sizes_crc_and_trailing_data() {
    let original = archive(&entries(), None);
    let end = original.len() - 22;
    let central = u32::from_le_bytes(original[end + 16..end + 20].try_into().unwrap()) as usize;
    for index in [
        end + 4,
        end + 8,
        end + 10,
        end + 12,
        end + 16,
        end + 20,
        central + 16,
    ] {
        let mut bad = original.clone();
        bad[index] ^= 1;
        assert_refused(&bad);
    }
    let mut oversized = original.clone();
    oversized[central + 24..central + 28].copy_from_slice(&u32::MAX.to_le_bytes());
    assert_refused(&oversized);
    let mut extra = original;
    extra.push(0);
    assert_refused(&extra);
}

#[test]
fn existing_setup_and_packaged_launchers_ignore_portable_pointer() {
    let home = tempfile::tempdir().unwrap();
    let data = home.path();
    let release = cache(data, &archive(&entries(), None));
    let exe = ready(data, &release).path.clone();
    activate(data, &exe, VERSION_NEXT, &Synthetic);
    let original = data.join(EXE);
    fs::write(&original, "setup").unwrap();
    fs::write(data.join("unins000.exe"), "marker").unwrap();
    fs::write(data.join("unins000.dat"), "marker").unwrap();
    assert!(forward_target(data, &original, "0.6.0", &Synthetic).is_none());
    let packaged = data.join("WindowsApps").join(EXE);
    assert!(forward_target(data, &packaged, "0.6.0", &Synthetic).is_none());
    assert!(forward_target(
        data,
        &original.with_file_name("unknown.exe"),
        "0.6.0",
        &Synthetic
    )
    .is_none());
}

#[test]
fn wrong_version_empty_or_modified_files_never_become_active() {
    for bytes in [Vec::new(), b"0.7.0".to_vec()] {
        let mut wrong = entries();
        wrong[0].1 = bytes;
        assert_refused(&archive(&wrong, None));
    }
    let mut scripts = entries();
    scripts[2].1 = b"modified".to_vec();
    assert_refused(&archive(&scripts, None));
}

#[test]
fn never_overwrites_an_unrecognized_installation() {
    let home = tempfile::tempdir().unwrap();
    let data = home.path();
    let existing = data.join(VERSIONS).join(VERSION_NEXT);
    fs::create_dir_all(&existing).unwrap();
    fs::write(existing.join(MARKER), format!("sha256:{}", "a".repeat(64))).unwrap();
    fs::write(existing.join("keep"), "user file").unwrap();
    let release = cache(data, &archive(&entries(), None));
    assert!(prepare(data, &release, &AtomicBool::new(false), &Synthetic).is_err());
    assert_eq!(
        fs::read_to_string(existing.join("keep")).unwrap(),
        "user file"
    );
    assert_eq!(fs::read_dir(existing).unwrap().count(), 2);
}

#[test]
fn app_identity_and_installer_markers_are_separate() {
    let home = tempfile::tempdir().unwrap();
    let exe = home.path().join("EasyDdl.exe");
    assert_eq!(windows::installation_kind(Some(&exe)), Kind::Portable);
    fs::write(exe.with_file_name("unins000.exe"), "synthetic").unwrap();
    assert_eq!(windows::installation_kind(Some(&exe)), Kind::Portable);
    fs::write(exe.with_file_name("unins000.dat"), "synthetic").unwrap();
    assert_eq!(windows::installation_kind(Some(&exe)), Kind::Setup);
    assert_eq!(
        windows::installation_kind(Some(&exe.with_file_name("other.exe"))),
        Kind::Portable
    );
    assert_eq!(
        windows::installation_kind(Some(&home.path().join("WindowsApps/pkg/EasyDDL.exe"))),
        Kind::Notifications
    );
}

const MANIFEST: &str = r#"<Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10">
<Identity Name="EasyDdl.Workbench" Publisher="CN=EasyDdl Development" Version="0.6.1.0" ProcessorArchitecture="x64"/>
<Applications><Application Id="Workbench" Executable="EasyDDL.exe" EntryPoint="Windows.FullTrustApplication"/></Applications>
</Package>"#;

#[test]
fn msix_requires_exact_package_architecture_version_publisher_and_launch_target() {
    let home = tempfile::tempdir().unwrap();
    let path = home.path().join("fixture.msix");
    let valid = |manifest: &str| {
        let mut entries = payload_names()
            .chain(["AppxBlockMap.xml", "AppxSignature.p7x"])
            .map(|name| (name.to_owned(), vec![1]))
            .collect::<Vec<_>>();
        entries.push(("AppxManifest.xml".into(), manifest.as_bytes().to_vec()));
        fs::write(&path, archive(&entries, None)).unwrap();
        check_msix(&File::open(&path).unwrap(), VERSION_NEXT).is_ok()
    };
    assert!(valid(MANIFEST));
    assert!(valid(&format!("\u{feff}{MANIFEST}")));
    for (from, to) in [
        ("EasyDdl.Workbench", "Another.Id"),
        ("EasyDdl Development", "Other Publisher"),
        ("0.6.1.0", "0.6.2.0"),
        ("x64", "x86"),
        ("EasyDDL.exe", "other.exe"),
        ("Windows.FullTrustApplication", "other"),
        ("Id=\"Workbench\"", "Id=\"Other\""),
    ] {
        assert!(!valid(&MANIFEST.replace(from, to)), "{from}");
    }
    assert!(!valid("<invalid"));
}

#[test]
fn actual_native_trust_rejects_unsigned_targets_offline() {
    let home = tempfile::tempdir().unwrap();
    for kind in [Kind::Setup, Kind::Notifications, Kind::Portable] {
        let bytes = if kind == Kind::Portable {
            archive(&entries(), None)
        } else {
            b"not signed".to_vec()
        };
        let release = asset(kind, VERSION_NEXT, &bytes);
        let dir = home.path().join("updates");
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join(release.file_name()), bytes).unwrap();
        assert!(matches!(
            prepare(
                home.path(),
                &release,
                &AtomicBool::new(false),
                &Authenticode
            ),
            Err(PrepareError::Failed(_))
        ));
    }
}

#[test]
#[ignore = "requires the signed Windows build directory and its pinned development certificate"]
fn signed_distribution_prepares_without_launching_or_installing() {
    // Exercise the same file checks as the actual updater. An unpacked test
    // process is not the MSIX host, so check its pinned signature offline.
    struct Distribution;
    impl Authenticator for Distribution {
        fn verify(
            &self,
            path: &Path,
            file: &File,
            version: &str,
            artifact: Artifact<'_>,
        ) -> Result<(), String> {
            if matches!(artifact, Artifact::Msix) {
                return crate::verify_staged_signature(path)
                    .then_some(())
                    .ok_or_else(|| "MSIX signature".into());
            }
            crate::windows::Authenticode.verify(path, file, version, artifact)
        }
    }
    let folder =
        PathBuf::from(std::env::var_os("EASYDDL_TEST_RELEASE").expect("signed output directory"));
    let temp = tempfile::tempdir().unwrap();
    let updates = temp.path().join("updates");
    std::fs::create_dir(&updates).unwrap();
    let cancelled = AtomicBool::new(false);
    for kind in [Kind::Setup, Kind::Notifications, Kind::Portable] {
        let name = kind.file_name(crate::VERSION);
        let path = updates.join(&name);
        let data = std::fs::read(folder.join(&name)).unwrap();
        let release = Release {
            version: crate::VERSION.into(),
            kind,
            bytes: data.len() as u64,
            digest: format!("sha256:{:x}", Sha256::digest(&data)),
        };
        std::fs::write(&path, data).unwrap();
        for _ in 0..2 {
            match prepare(temp.path(), &release, &cancelled, &Distribution) {
                Ok(action) => {
                    assert!(action.path.starts_with(temp.path()));
                    assert_eq!(action.kind, kind);
                }
                Err(PrepareError::Expired) => panic!("cache rejected {name}"),
                Err(PrepareError::Failed(reason)) => panic!("rejected {name}: {reason}"),
            }
        }
        std::fs::write(&path, b"damaged download").unwrap();
        assert!(matches!(
            prepare(temp.path(), &release, &cancelled, &Distribution),
            Err(PrepareError::Expired)
        ));
        println!("verified {name} and rejected altered download");
    }
}
