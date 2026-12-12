//! Portable installations are immutable side-by-side copies. A download or a
//! completed extraction never redirects the user's existing launcher. Only a
//! newly started, authenticated build may commit its own activation pointer.
use crate::{
    check_running,
    files::{self, DISK_ERROR},
    release::{self, newer, valid_digest, Kind, Release},
    windows::{self, Authenticode},
    VERSION,
};
use sha2::{Digest, Sha256};
use std::{
    env,
    fs::{self, File},
    io::{BufReader, Read, Seek, SeekFrom, Write},
    path::{Path, PathBuf},
    process::Command,
    sync::atomic::AtomicBool,
};
use zip::ZipArchive;

#[cfg(test)]
mod tests;

const VERSIONS: &str = "portable-versions";
const POINTER: &str = "active-portable-version";
const MARKER: &str = "verified-sha256";
const APP: &str = "EasyDDL";
const EXE: &str = "EasyDDL.exe";
const BRIDGE: &str = "EasyDDLBridge.exe";
// This order is the order of the SHA256SUMS resource in both signed PEs.
const SCRIPTS: [&str; 5] = [
    "chaoxing-assignments.js",
    "chaoxing-courses.js",
    "chaoxing-local-draft.js",
    "chaoxing-work-detail.js",
    "chaoxing-work-previews.js",
];
const FILE_COUNT: usize = 2 + SCRIPTS.len();
const UNPACK_LIMIT: u64 = 300 * 1024 * 1024;
const BAD_LAYOUT: &str = "便携版安装包的文件或目录不匹配。";
const BAD_MSIX: &str = "应用安装包的标识或版本不匹配。";
const CONFLICT: &str = "此版本目录中已有其他文件，请使用发布页手动更新。";
const LAUNCH_ERROR: &str = "暂时无法启动安装。重新打开 EasyDDL 后可重试。";

pub(crate) enum Artifact<'a> {
    Payload(&'a [u8]),
    Setup,
    Msix,
}

pub(crate) trait Authenticator: Send + Sync {
    fn verify(
        &self,
        path: &Path,
        file: &File,
        version: &str,
        artifact: Artifact<'_>,
    ) -> Result<(), String>;
}

pub(crate) enum PrepareError {
    Expired,
    Failed(String),
}

impl From<String> for PrepareError {
    fn from(message: String) -> Self {
        Self::Failed(message)
    }
}

/// An already authenticated, locked target. There is no public constructor
/// accepting a file, program name, command line, or shell verb.
pub struct InstallAction {
    path: PathBuf,
    kind: Kind,
    _guards: Vec<File>,
}

impl InstallAction {
    /// Call once, after closing editors and releasing the single-instance lock.
    pub fn open(self) -> Result<(), String> {
        self.launch(false)
    }

    fn launch(self, background: bool) -> Result<(), String> {
        if self.kind == Kind::Notifications {
            return windows::open_msix(&self.path);
        }
        if !self.path.is_absolute() {
            return Err(LAUNCH_ERROR.into());
        }
        let root = self.path.parent().ok_or(LAUNCH_ERROR)?;
        if self.kind == Kind::Portable {
            // Files remain locked while the user finishes saving their work.
            // Refuse any newly added sibling (e.g. a DLL) at the last moment.
            check_layout(root)?;
        }
        let mut command = Command::new(&self.path);
        command.current_dir(root);
        if background && self.kind == Kind::Portable {
            command.arg("--background");
        }
        command.spawn().map_err(|_| LAUNCH_ERROR)?;
        Ok(())
    }
}

pub(crate) fn prepare(
    data: &Path,
    release: &Release,
    cancelled: &AtomicBool,
    auth: &dyn Authenticator,
) -> Result<InstallAction, PrepareError> {
    let root = files::directory(data).map_err(|_| PrepareError::Expired)?;
    let dir = data.join("updates");
    let updates = files::directory(&dir).map_err(|_| PrepareError::Expired)?;
    // Validate the bytes again at install time, including an existing cache hit.
    let file =
        release::verified_file(&dir, release, cancelled).map_err(|_| PrepareError::Expired)?;
    let path = dir.join(release.file_name());
    match release.kind {
        Kind::Portable => {
            prepare_portable(data, file, release, cancelled, auth).map_err(Into::into)
        }
        Kind::Setup | Kind::Notifications => {
            let artifact = if release.kind == Kind::Setup {
                Artifact::Setup
            } else {
                Artifact::Msix
            };
            auth.verify(&path, &file, &release.version, artifact)?;
            if release.kind == Kind::Notifications {
                check_msix(&file, &release.version)?;
            }
            check_running(cancelled)?;
            Ok(InstallAction {
                path,
                kind: release.kind,
                _guards: vec![root, updates, file],
            })
        }
    }
}

fn check_msix(mut file: &File, version: &str) -> Result<(), String> {
    file.rewind().map_err(|_| BAD_MSIX)?;
    let mut archive = ZipArchive::new(BufReader::new(file)).map_err(|_| BAD_MSIX)?;
    if archive.has_duplicate_names()
        || archive.len() > 6000
        || archive.has_overlapping_entries().map_err(|_| BAD_MSIX)?
    {
        return Err(BAD_MSIX.into());
    }
    for name in [EXE, BRIDGE, "AppxBlockMap.xml", "AppxSignature.p7x"]
        .into_iter()
        .chain(SCRIPTS)
    {
        if archive.index_for_name_raw(name.as_bytes()).is_none() {
            return Err(BAD_MSIX.into());
        }
    }
    let index = archive
        .index_for_name_raw(b"AppxManifest.xml")
        .ok_or(BAD_MSIX)?;
    let manifest = archive.by_index(index).map_err(|_| BAD_MSIX)?;
    let bytes = files::read_limited(manifest, 256 * 1024).map_err(|_| BAD_MSIX)?;
    let xml = std::str::from_utf8(&bytes).map_err(|_| BAD_MSIX)?;
    let document =
        roxmltree::Document::parse(xml.trim_start_matches('\u{feff}')).map_err(|_| BAD_MSIX)?;
    let root = document.root_element();
    let ns = "http://schemas.microsoft.com/appx/manifest/foundation/windows10";
    let mut identities = root.children().filter(|n| n.has_tag_name((ns, "Identity")));
    let identity = identities.next().ok_or(BAD_MSIX)?;
    let mut applications = root
        .children()
        .filter(|n| n.has_tag_name((ns, "Applications")))
        .flat_map(|n| n.children())
        .filter(|n| n.has_tag_name((ns, "Application")));
    let app = applications.next().ok_or(BAD_MSIX)?;
    if !root.has_tag_name((ns, "Package"))
        || identities.next().is_some()
        || applications.next().is_some()
        || identity.attribute("Name") != Some("EasyDdl.Workbench")
        || identity.attribute("Publisher") != Some("CN=EasyDdl Development")
        || identity.attribute("ProcessorArchitecture") != Some("x64")
        || identity.attribute("Version") != Some(format!("{version}.0").as_str())
        || app.attribute("Id") != Some("Workbench")
        || app.attribute("Executable") != Some(EXE)
        || app.attribute("EntryPoint") != Some("Windows.FullTrustApplication")
    {
        return Err(BAD_MSIX.into());
    }
    Ok(())
}

fn payload_names() -> impl Iterator<Item = &'static str> {
    [EXE, BRIDGE].into_iter().chain(SCRIPTS)
}

/// The SDK build emits seven files in a single-volume, comment-free ZIP32.
/// Bound the directory count *before* a ZIP reader sizes its metadata tables.
fn check_zip_directory(file: &mut File) -> Result<(), String> {
    let mut tail = [0u8; 42];
    let offset = file.seek(SeekFrom::End(-42)).map_err(|_| BAD_LAYOUT)?;
    file.read_exact(&mut tail).map_err(|_| BAD_LAYOUT)?;
    let end = &tail[20..];
    let count = (FILE_COUNT as u16).to_le_bytes();
    let size = u32::from_le_bytes([end[12], end[13], end[14], end[15]]);
    let start = u32::from_le_bytes([end[16], end[17], end[18], end[19]]);
    if tail.starts_with(b"PK\x06\x07")
        || !end.starts_with(b"PK\x05\x06\0\0\0\0")
        || end[8..10] != count
        || end[10..12] != count
        || end[20..] != [0, 0]
        || size > 64 * 1024
        || u64::from(start) + u64::from(size) != offset + 20
    {
        return Err(BAD_LAYOUT.into());
    }
    file.rewind().map_err(|_| BAD_LAYOUT.into())
}

fn unpack(mut file: File, staging: &Path, cancelled: &AtomicBool) -> Result<(), String> {
    check_zip_directory(&mut file)?;
    let mut archive = ZipArchive::new(BufReader::new(file)).map_err(|_| BAD_LAYOUT)?;
    if archive.len() != FILE_COUNT
        || archive.offset() != 0
        || archive.has_duplicate_names()
        || archive
            .decompressed_size()
            .is_some_and(|n| n > UNPACK_LIMIT as u128)
        || archive.has_overlapping_entries().map_err(|_| BAD_LAYOUT)?
    {
        return Err(BAD_LAYOUT.into());
    }
    let root = staging.join(APP);
    fs::create_dir(&root).map_err(|_| DISK_ERROR)?;
    let _root = files::directory(&root).map_err(|_| DISK_ERROR)?;
    let mut buffer = [0u8; 64 * 1024];
    let mut total = 0;
    // Resolve only the exact ASCII names in our package format. No path from
    // the ZIP, even a normalized path or a symlink target, reaches the disk.
    for name in payload_names() {
        check_running(cancelled)?;
        let expected = format!("{APP}/{name}");
        let index = archive
            .index_for_name_raw(expected.as_bytes())
            .ok_or(BAD_LAYOUT)?;
        let mut entry = archive.by_index(index).map_err(|_| BAD_LAYOUT)?;
        if !entry.is_file()
            || entry.encrypted()
            || entry.size() == 0
            || entry.size() > UNPACK_LIMIT - total
            || entry.name_raw() != expected.as_bytes()
            || entry.name().map_err(|_| BAD_LAYOUT)? != expected
        {
            return Err(BAD_LAYOUT.into());
        }
        let mut output = File::create_new(root.join(name)).map_err(|_| DISK_ERROR)?;
        let mut written = 0;
        loop {
            check_running(cancelled)?;
            let count = entry.read(&mut buffer).map_err(|_| BAD_LAYOUT)?;
            if count == 0 {
                break;
            }
            written += count as u64;
            total += count as u64;
            if total > UNPACK_LIMIT || written > entry.size() {
                return Err(BAD_LAYOUT.into());
            }
            output.write_all(&buffer[..count]).map_err(|_| DISK_ERROR)?;
        }
        if written != entry.size() {
            return Err(BAD_LAYOUT.into());
        }
        output.sync_all().map_err(|_| DISK_ERROR)?;
    }
    Ok(())
}

fn check_layout(root: &Path) -> Result<(), String> {
    let mut count = 0;
    for item in fs::read_dir(root).map_err(|_| BAD_LAYOUT)? {
        let name = item.map_err(|_| BAD_LAYOUT)?.file_name();
        if !payload_names().any(|expected| name == expected) {
            return Err(BAD_LAYOUT.into());
        }
        count += 1;
    }
    if count != FILE_COUNT {
        return Err(BAD_LAYOUT.into());
    }
    Ok(())
}

fn payload(
    parent: &Path,
    version: &str,
    auth: &dyn Authenticator,
    cancelled: &AtomicBool,
) -> Result<Vec<File>, String> {
    let root = parent.join(APP);
    let mut guards = vec![files::directory(&root).map_err(|_| BAD_LAYOUT)?];
    check_layout(&root)?;
    let mut sums = String::new();
    let mut total: u64 = 0;
    let mut buffer = [0u8; 64 * 1024];
    for name in SCRIPTS.into_iter().chain([EXE, BRIDGE]) {
        check_running(cancelled)?;
        let path = root.join(name);
        let mut file = files::open_file(&path).map_err(|_| BAD_LAYOUT)?;
        let length = file.metadata().map_err(|_| BAD_LAYOUT)?.len();
        if length == 0 || length > UNPACK_LIMIT - total {
            return Err(BAD_LAYOUT.into());
        }
        total += length;
        if name.ends_with(".js") {
            let mut hash = Sha256::new();
            loop {
                check_running(cancelled)?;
                let count = file.read(&mut buffer).map_err(|_| BAD_LAYOUT)?;
                if count == 0 {
                    break;
                }
                hash.update(&buffer[..count]);
            }
            sums.push_str(&format!("{:x}  {name}\n", hash.finalize()));
        } else {
            auth.verify(&path, &file, version, Artifact::Payload(sums.as_bytes()))?;
        }
        guards.push(file);
    }
    Ok(guards)
}

fn checked_target(
    data: &Path,
    version: &str,
    expected: Option<&str>,
    auth: &dyn Authenticator,
    cancelled: &AtomicBool,
) -> Result<InstallAction, String> {
    if !release::valid_version(version) {
        return Err(BAD_LAYOUT.into());
    }
    let versions = data.join(VERSIONS);
    let installed = versions.join(version);
    let mut guards = vec![
        files::directory(data).map_err(|_| BAD_LAYOUT)?,
        files::directory(&versions).map_err(|_| BAD_LAYOUT)?,
        files::directory(&installed).map_err(|_| BAD_LAYOUT)?,
    ];
    let marker = files::read_small(&installed.join(MARKER), 71).map_err(|_| CONFLICT)?;
    let digest = std::str::from_utf8(&marker).map_err(|_| CONFLICT)?;
    if !valid_digest(digest) || expected.is_some_and(|value| value != digest) {
        return Err(CONFLICT.into());
    }
    // A local marker alone never authorizes execution. Re-authenticate both
    // signed binaries and the script hashes even on a forwarded launch.
    guards.extend(payload(&installed, version, auth, cancelled)?);
    Ok(InstallAction {
        path: installed.join(APP).join(EXE),
        kind: Kind::Portable,
        _guards: guards,
    })
}

fn prepare_portable(
    data: &Path,
    file: File,
    release: &Release,
    cancelled: &AtomicBool,
    auth: &dyn Authenticator,
) -> Result<InstallAction, String> {
    let versions = data.join(VERSIONS);
    let _versions = files::ensure_directory(&versions).map_err(|_| DISK_ERROR)?;
    let installed = versions.join(&release.version);
    if let Err(error) = installed.symlink_metadata() {
        if error.kind() != std::io::ErrorKind::NotFound {
            return Err(DISK_ERROR.into());
        }
        let staging = tempfile::Builder::new()
            .prefix("unpack-")
            .tempdir_in(&versions)
            .map_err(|_| DISK_ERROR)?;
        {
            let _staging = files::directory(staging.path()).map_err(|_| DISK_ERROR)?;
            unpack(file, staging.path(), cancelled)?;
            let _verified = payload(staging.path(), &release.version, auth, cancelled)?;
            let mut marker =
                File::create_new(staging.path().join(MARKER)).map_err(|_| DISK_ERROR)?;
            marker
                .write_all(release.digest.as_bytes())
                .map_err(|_| DISK_ERROR)?;
            marker.sync_all().map_err(|_| DISK_ERROR)?;
        }
        check_running(cancelled)?;
        fs::rename(staging.path(), &installed).map_err(|_| CONFLICT)?;
        let _ = staging.keep();
    }
    checked_target(
        data,
        &release.version,
        Some(&release.digest),
        auth,
        cancelled,
    )
}

fn pointer(data: &Path) -> Option<String> {
    let _root = files::directory(data).ok()?;
    let value = files::read_small(&data.join(POINTER), 32).ok()?;
    let version = std::str::from_utf8(&value).ok()?.trim();
    release::valid_version(version).then(|| version.to_owned())
}

fn same_executable(a: &Path, b: &Path) -> bool {
    match (a.canonicalize(), b.canonicalize()) {
        (Ok(a), Ok(b)) => a.as_os_str().eq_ignore_ascii_case(b.as_os_str()),
        _ => false,
    }
}

fn forward_target(
    data: &Path,
    current: &Path,
    version: &str,
    auth: &dyn Authenticator,
) -> Option<InstallAction> {
    if !windows::is_launcher(current) || windows::installation_kind(Some(current)) != Kind::Portable
    {
        return None;
    }
    let active = pointer(data)?;
    if !newer(&active, version) {
        return None;
    }
    let target = checked_target(data, &active, None, auth, &AtomicBool::new(false)).ok()?;
    (!same_executable(current, &target.path)).then_some(target)
}

/// Before acquiring the instance lock, forward a normal or login launch to
/// a strictly newer portable installation. A failed handoff leaves this copy usable.
pub fn forward(data: impl AsRef<Path>, background: bool) -> bool {
    let Ok(current) = env::current_exe() else {
        return false;
    };
    let Ok(data) = std::path::absolute(data) else {
        return false;
    };
    forward_target(&data, &current, VERSION, &Authenticode)
        .is_some_and(|action| action.launch(background).is_ok())
}

fn activate(data: &Path, current: &Path, version: &str, auth: &dyn Authenticator) {
    if !release::valid_version(version)
        || !windows::is_launcher(current)
        || windows::installation_kind(Some(current)) != Kind::Portable
    {
        return;
    }
    let expected = data.join(VERSIONS).join(version).join(APP).join(EXE);
    if !same_executable(current, &expected)
        || pointer(data).is_some_and(|active| active == version || newer(&active, version))
    {
        return;
    }
    if let Ok(_checked) = checked_target(data, version, None, auth, &AtomicBool::new(false)) {
        let _ = files::atomic_write(&data.join(POINTER), version.as_bytes());
    }
}

/// Call after successful startup, never while staging or before loading the store.
pub fn record_started(data: impl AsRef<Path>) {
    if let (Ok(data), Ok(current)) = (std::path::absolute(data), env::current_exe()) {
        activate(&data, &current, VERSION, &Authenticode);
    }
}
