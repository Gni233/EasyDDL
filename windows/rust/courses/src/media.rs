//! Blocking course transfers. Call these on background threads. The browser
//! writes in its own temporary directory. Only a complete file moves into place.
use crate::wire::Bridge;
use std::io::Read;
use std::path::Path;
use std::time::Duration;
use tempfile::{Builder, TempPath};

const IMAGE_LIMIT: u64 = 12 * 1024 * 1024;
const DOWNLOAD_LIMIT: u64 = 512 * 1024 * 1024;
const EXISTS: &str = "已有同名文件，请选择其他文件名。";
const FAILED: &str = "附件下载失败，可以重试。";

pub(crate) fn address(value: &str) -> Result<String, String> {
    let safe = easyddl_work::media::address(value);
    if safe.is_empty() {
        Err("作业附件地址无法识别。".into())
    } else {
        Ok(safe)
    }
}

pub fn download(
    root: &Path,
    address: &str,
    via_preview: bool,
    destination: &Path,
) -> Result<(), String> {
    download_with(&Bridge::new(root), address, via_preview, destination)
}

pub(crate) fn download_with(
    bridge: &Bridge,
    source: &str,
    via_preview: bool,
    destination: &Path,
) -> Result<(), String> {
    let source = address(source)?;
    let Some(parent) = destination
        .parent()
        .filter(|dir| dir.is_absolute() && dir.is_dir())
    else {
        return Err("请选择有效的附件保存位置。".into());
    };
    if destination.file_name().is_none() || destination.try_exists().map_err(|_| FAILED)? {
        return Err(EXISTS.into());
    }
    let temp = Builder::new()
        .prefix(".easyddl-download-")
        .tempdir_in(parent)
        .map_err(|_| FAILED)?;
    let transfer = temp.path().join("attachment");
    let mode = if via_preview {
        "download-preview"
    } else {
        "download"
    };
    bridge.transfer(mode, &source, &transfer, Duration::from_secs(130))?;
    verify(&transfer, DOWNLOAD_LIMIT)?;
    // Target must remain absent even if another writer wins after the picker.
    TempPath::try_from_path(transfer)
        .map_err(|_| FAILED)?
        .persist_noclobber(destination)
        .map_err(|e| {
            if e.error.kind() == std::io::ErrorKind::AlreadyExists {
                EXISTS
            } else {
                FAILED
            }
            .to_string()
        })
}

pub fn image(root: &Path, address: &str) -> Result<Vec<u8>, String> {
    image_with(&Bridge::new(root), address)
}

pub(crate) fn image_with(bridge: &Bridge, source: &str) -> Result<Vec<u8>, String> {
    let source = address(source)?;
    let temp = Builder::new()
        .prefix("easyddl-course-image-")
        .tempdir()
        .map_err(|_| FAILED)?;
    let output = temp.path().join("image");
    bridge.transfer("image", &source, &output, Duration::from_secs(32))?;
    let size = verify(&output, IMAGE_LIMIT)?;
    let mut bytes = Vec::with_capacity(size as usize);
    std::fs::File::open(output)
        .and_then(|f| f.take(size + 1).read_to_end(&mut bytes))
        .map_err(|_| FAILED)?;
    if bytes.len() as u64 != size {
        return Err(FAILED.into());
    }
    Ok(bytes)
}

fn verify(path: &Path, limit: u64) -> Result<u64, String> {
    let meta = std::fs::symlink_metadata(path).map_err(|_| FAILED)?;
    if !meta.is_file() || meta.len() == 0 || meta.len() > limit {
        return Err("附件内容为空、过大或不完整，请重新下载。".into());
    }
    Ok(meta.len())
}
