use std::fs::{self, File, OpenOptions};
use std::io::{self, ErrorKind, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

pub(crate) fn read_optional(path: &Path) -> Result<Option<Vec<u8>>, String> {
    match fs::symlink_metadata(path) {
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(format!("无法检查本机文件。{e}")),
        Ok(m) if !m.is_file() => return Err("本机数据路径不是普通文件。".into()),
        Ok(_) => {}
    }
    // If the file disappeared between the two calls, don't treat the race
    // as a first launch and overwrite a concurrently imported file.
    fs::read(path)
        .map(Some)
        .map_err(|e| format!("无法读取本机文件。{e}"))
}

/// Flush a new file and atomically publish it beside the old one. A full disk,
/// locked destination or interrupted write never leads to a truncate-in-place
/// or a delete-and-retry fallback.
pub fn atomic_write(path: &Path, data: &[u8]) -> Result<(), String> {
    write(path, data, true).map_err(|e| format!("无法保存到本机，原文件未替换。{e}"))
}

/// Backups must never replace an existing file, including during a race.
pub(crate) fn write_new(path: &Path, data: &[u8]) -> io::Result<()> {
    write(path, data, false)
}

fn write(path: &Path, data: &[u8], replace: bool) -> io::Result<()> {
    write_with(path, replace, |file| file.write_all(data))
}

fn write_with(
    path: &Path,
    replace: bool,
    stage: impl FnOnce(&mut File) -> io::Result<()>,
) -> io::Result<()> {
    let name = path
        .file_name()
        .ok_or_else(|| io::Error::new(ErrorKind::InvalidInput, "缺少文件名。"))?;
    let parent = path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(parent)?;
    // Windows canonicalizes the parent to a verbatim path, preserving long
    // Unicode filenames for MoveFileExW. The destination may not exist yet.
    let parent = fs::canonicalize(parent)?;
    let destination = parent.join(name);
    match fs::symlink_metadata(&destination) {
        Ok(_) if !replace => return Err(ErrorKind::AlreadyExists.into()),
        Ok(m) if !m.is_file() || m.permissions().readonly() => {
            return Err(io::Error::new(
                ErrorKind::PermissionDenied,
                "文件只读或路径无效。",
            ));
        }
        Err(e) if e.kind() != ErrorKind::NotFound => return Err(e),
        _ => {}
    }
    let (mut temp, mut file) = Temporary::create(&parent)?;
    stage(&mut file)?;
    file.sync_all()?;
    drop(file);
    install(&temp.0, &destination, replace)?;
    temp.0.clear();
    #[cfg(unix)]
    if let Ok(directory) = File::open(parent) {
        // The rename has already committed. Directory sync isn't supported
        // on every filesystem, so it cannot change a successful commit.
        let _ = directory.sync_all();
    }
    Ok(())
}

struct Temporary(PathBuf);

impl Temporary {
    fn create(parent: &Path) -> io::Result<(Self, File)> {
        static COUNTER: AtomicU64 = AtomicU64::new(0);
        let mut options = OpenOptions::new();
        options.write(true).create_new(true);
        #[cfg(windows)]
        {
            use std::os::windows::fs::OpenOptionsExt;
            options.share_mode(0);
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        for _ in 0..128 {
            let serial = COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = parent.join(format!(".easyddl-{}-{serial}.tmp", std::process::id()));
            match options.open(&path) {
                Ok(file) => return Ok((Self(path), file)),
                Err(e) if e.kind() == ErrorKind::AlreadyExists => continue,
                Err(e) => return Err(e),
            }
        }
        Err(io::Error::new(
            ErrorKind::AlreadyExists,
            "无法创建临时文件。",
        ))
    }
}

impl Drop for Temporary {
    fn drop(&mut self) {
        if !self.0.as_os_str().is_empty() {
            let _ = fs::remove_file(&self.0);
        }
    }
}

#[cfg(windows)]
fn install(source: &Path, dest: &Path, replace: bool) -> io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::{
        MoveFileExW, MOVEFILE_REPLACE_EXISTING, MOVEFILE_WRITE_THROUGH,
    };
    let wide = |p: &Path| p.as_os_str().encode_wide().chain([0]).collect::<Vec<u16>>();
    let (src, dst) = (wide(source), wide(dest));
    let flags = MOVEFILE_WRITE_THROUGH
        | if replace {
            MOVEFILE_REPLACE_EXISTING
        } else {
            0
        };
    // SAFETY: both paths are absolute, NUL-terminated UTF-16 buffers that
    // remain alive for the call. COPY_ALLOWED is deliberately not requested.
    if unsafe { MoveFileExW(src.as_ptr(), dst.as_ptr(), flags) } == 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

#[cfg(not(windows))]
fn install(source: &Path, dest: &Path, replace: bool) -> io::Result<()> {
    if replace {
        return fs::rename(source, dest);
    }
    fs::hard_link(source, dest)?;
    let _ = fs::remove_file(source);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn disk_full_after_a_partial_write_cleans_up_without_replacing() {
        let dir = std::env::temp_dir().join(format!("easyddl-failure-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        let target = dir.join("existing.properties");
        fs::write(&target, b"original").unwrap();
        let failure = write_with(&target, true, |file| {
            file.write_all(b"half written")?;
            Err(ErrorKind::StorageFull.into())
        });
        assert_eq!(failure.unwrap_err().kind(), ErrorKind::StorageFull);
        assert_eq!(fs::read(&target).unwrap(), b"original");
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);
        fs::remove_file(target).unwrap();
        fs::remove_dir(dir).unwrap();
    }
}
