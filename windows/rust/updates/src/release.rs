use crate::{
    check_running,
    files::{self, DISK_ERROR},
    net::{self, Transport, CATALOG},
};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{
    fs::File,
    io::{Read, Seek, Write},
    path::Path,
    sync::atomic::AtomicBool,
    time::Duration,
};
use tempfile::Builder;

#[cfg(test)]
mod tests;

const RELEASES: &str = "https://github.com/Gni233/EasyDDL/releases";
const MAX_PACKAGE: u64 = 150 * 1024 * 1024;
const METADATA_LIMIT: usize = 1_000_000;
const CHECK_INTERVAL: Duration = Duration::from_secs(5 * 60);
const CACHE: &str = "release-list.json";
const CHECK_ERROR: &str = "无法读取发布列表，请稍后重试。";
const INVALID_PACKAGE: &str = "安装包校验失败，请重新下载。";

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Kind {
    Portable,
    Setup,
    Notifications,
}

impl Kind {
    pub fn file_name(self, version: &str) -> String {
        match self {
            Self::Portable => format!("easyddl-win-x64-{version}.zip"),
            Self::Setup => format!("easyddl-win-setup-x64-{version}.exe"),
            Self::Notifications => format!("easyddl-win-notifications-x64-{version}.msix"),
        }
    }

    pub(crate) fn muted_file(self) -> &'static str {
        match self {
            Self::Portable => "update-muted-windows_portable.txt",
            Self::Setup => "update-muted-windows_setup.txt",
            Self::Notifications => "update-muted-windows_notifications.txt",
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Release {
    pub version: String,
    pub kind: Kind,
    pub bytes: u64,
    pub(crate) digest: String,
}

impl Release {
    pub fn file_name(&self) -> String {
        self.kind.file_name(&self.version)
    }

    pub fn page(&self) -> String {
        format!("{RELEASES}/tag/v{}", self.version)
    }

    fn download_url(&self) -> String {
        format!("{RELEASES}/download/v{}/{}", self.version, self.file_name())
    }
}

pub(crate) fn parse_version(version: &str) -> Option<[u32; 3]> {
    let mut parts = version.split('.');
    let mut parsed = [0u32; 3];
    for value in &mut parsed {
        let part = parts.next()?;
        if !(1..=5).contains(&part.len())
            || (part.len() > 1 && part.starts_with('0'))
            || !part.bytes().all(|byte| byte.is_ascii_digit())
        {
            return None;
        }
        *value = part.parse().ok()?;
    }
    parts.next().is_none().then_some(parsed)
}

pub fn valid_version(version: &str) -> bool {
    parse_version(version).is_some()
}

pub fn newer(candidate: &str, current: &str) -> bool {
    matches!((parse_version(candidate), parse_version(current)), (Some(a), Some(b)) if a > b)
}

pub(crate) fn valid_digest(digest: &str) -> bool {
    digest.strip_prefix("sha256:").is_some_and(|hex| {
        hex.len() == 64
            && hex
                .bytes()
                .all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
    })
}

fn select(bytes: &[u8], kind: Kind, current: &str) -> Result<Option<Release>, String> {
    if !valid_version(current) {
        return Err("当前应用版本无法检查更新。".into());
    }
    if bytes.len() > METADATA_LIMIT {
        return Err(CHECK_ERROR.into());
    }
    let catalog: Vec<Value> = serde_json::from_slice(bytes).map_err(|_| CHECK_ERROR)?;
    let mut selected: Option<Release> = None;
    for record in catalog {
        if record["draft"] != false || record["prerelease"] != false {
            continue;
        }
        let Some(version) = record["tag_name"]
            .as_str()
            .and_then(|v| v.strip_prefix('v'))
        else {
            continue;
        };
        if !newer(version, current)
            || selected
                .as_ref()
                .is_some_and(|release| !newer(version, &release.version))
        {
            continue;
        }
        let Some(assets) = record["assets"].as_array() else {
            continue;
        };
        let name = kind.file_name(version);
        for asset in assets {
            if asset["name"] != name || asset["state"] != "uploaded" {
                continue;
            }
            let Some(size) = asset["size"]
                .as_u64()
                .filter(|v| (1..=MAX_PACKAGE).contains(v))
            else {
                continue;
            };
            let Some(digest) = asset["digest"].as_str().filter(|s| valid_digest(s)) else {
                continue;
            };
            let release = Release {
                version: version.to_owned(),
                kind,
                bytes: size,
                digest: digest.to_owned(),
            };
            if asset["browser_download_url"] == release.download_url() {
                selected = Some(release);
                break;
            }
        }
    }
    Ok(selected)
}

fn cached(root: &Path, kind: Kind, version: &str) -> Option<Option<Release>> {
    let _root = files::directory(root).ok()?;
    let _updates = files::directory(&root.join("updates")).ok()?;
    let cache = files::open_file(&root.join("updates").join(CACHE)).ok()?;
    let metadata = cache.metadata().ok()?;
    if metadata.modified().ok()?.elapsed().ok()? >= CHECK_INTERVAL
        || metadata.len() > METADATA_LIMIT as u64
    {
        return None;
    }
    let bytes = files::read_limited(cache, METADATA_LIMIT).ok()?;
    select(&bytes, kind, version).ok()
}

pub(crate) fn check(
    client: &dyn Transport,
    root: &Path,
    kind: Kind,
    version: &str,
    automatic: bool,
    cancelled: &AtomicBool,
) -> Result<Option<Release>, String> {
    check_running(cancelled)?;
    if automatic {
        if let Some(selection) = cached(root, kind, version) {
            return Ok(selection);
        }
    }
    let reader = net::get(client, CATALOG, cancelled)?;
    let bytes = files::read_limited(reader, METADATA_LIMIT).map_err(|_| CHECK_ERROR)?;
    check_running(cancelled)?;
    let release = select(&bytes, kind, version)?;
    // A read-only cache may not prevent an online version check.
    let dir = root.join("updates");
    if let Ok(_root) = files::ensure_directory(root) {
        if let Ok(_updates) = files::ensure_directory(&dir) {
            let _ = files::atomic_write(&dir.join(CACHE), &bytes);
        }
    }
    Ok(release)
}

/// Read exactly the advertised bytes, then check for an overlong response.
/// Only emit a progress change on a new integer percentage.
fn transfer(
    mut input: impl Read,
    mut output: impl Write,
    release: &Release,
    cancelled: &AtomicBool,
    mut progress: impl FnMut(u64),
) -> Result<(), String> {
    let mut hash = Sha256::new();
    let mut received = 0;
    let mut last = None;
    let mut buffer = [0u8; 64 * 1024];
    loop {
        check_running(cancelled)?;
        let count = input.read(&mut buffer).map_err(|_| INVALID_PACKAGE)?;
        if count == 0 {
            break;
        }
        received += count as u64;
        if received > release.bytes {
            return Err(INVALID_PACKAGE.into());
        }
        let chunk = &buffer[..count];
        hash.update(chunk);
        output.write_all(chunk).map_err(|_| DISK_ERROR)?;
        let percent = received * 100 / release.bytes;
        if last != Some(percent) {
            progress(received);
            last = Some(percent);
        }
    }
    if received != release.bytes || format!("sha256:{:x}", hash.finalize()) != release.digest {
        return Err(INVALID_PACKAGE.into());
    }
    check_running(cancelled)
}

pub(crate) fn verified_file(
    dir: &Path,
    release: &Release,
    cancelled: &AtomicBool,
) -> Result<File, String> {
    let mut file = files::open_file(&dir.join(release.file_name())).map_err(|_| INVALID_PACKAGE)?;
    if file.metadata().map_err(|_| DISK_ERROR)?.len() != release.bytes {
        return Err(INVALID_PACKAGE.into());
    }
    transfer(&mut file, std::io::sink(), release, cancelled, |_| {})?;
    file.rewind().map_err(|_| DISK_ERROR)?;
    Ok(file)
}

pub(crate) fn verified(root: &Path, release: &Release, cancelled: &AtomicBool) -> bool {
    let Ok(_root) = files::directory(root) else {
        return false;
    };
    let dir = root.join("updates");
    let Ok(_updates) = files::directory(&dir) else {
        return false;
    };
    verified_file(&dir, release, cancelled).is_ok()
}

pub(crate) fn download(
    client: &dyn Transport,
    root: &Path,
    release: &Release,
    cancelled: &AtomicBool,
    mut progress: impl FnMut(u64),
) -> Result<(), String> {
    check_running(cancelled)?;
    let dir = root.join("updates");
    let _root = files::ensure_directory(root).map_err(|_| DISK_ERROR)?;
    let _updates = files::ensure_directory(&dir).map_err(|_| DISK_ERROR)?;
    if verified_file(&dir, release, cancelled).is_ok() {
        progress(release.bytes);
        return Ok(());
    }
    let mut pending = Builder::new()
        .prefix("download-")
        .suffix(".part")
        .tempfile_in(&dir)
        .map_err(|_| DISK_ERROR)?;
    let stream = net::get(client, &release.download_url(), cancelled)?;
    transfer(stream, &mut pending, release, cancelled, progress)?;
    files::replace(pending, &dir.join(release.file_name())).map_err(|_| DISK_ERROR.into())
}
