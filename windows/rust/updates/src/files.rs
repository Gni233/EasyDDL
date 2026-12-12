//! Small state files are replaced atomically. A verified payload (and its
//! update directories) stays open without delete sharing through handoff.
use std::{
    fs::{self, File, Metadata, OpenOptions},
    io::{self, Read, Write},
    os::windows::fs::{MetadataExt, OpenOptionsExt},
    path::Path,
};
use tempfile::NamedTempFile;
use windows_sys::Win32::Storage::FileSystem::{
    FILE_ATTRIBUTE_REPARSE_POINT, FILE_FLAG_BACKUP_SEMANTICS, FILE_FLAG_OPEN_REPARSE_POINT,
    FILE_READ_ATTRIBUTES, FILE_SHARE_READ, FILE_SHARE_WRITE,
};

pub(crate) const DISK_ERROR: &str = "无法访问更新文件，请检查目录和可用空间。";

fn regular(metadata: &Metadata, directory: bool) -> bool {
    metadata.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT == 0
        && if directory {
            metadata.is_dir()
        } else {
            metadata.is_file()
        }
}

fn unsafe_path() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidInput, "更新文件路径异常。")
}

pub(crate) fn plain_file(path: &Path) -> bool {
    path.symlink_metadata().is_ok_and(|m| regular(&m, false))
}

pub(crate) fn open_file(path: &Path) -> io::Result<File> {
    let file = OpenOptions::new()
        .read(true)
        .share_mode(FILE_SHARE_READ)
        .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT)
        .open(path)?;
    if !regular(&file.metadata()?, false) {
        return Err(unsafe_path());
    }
    Ok(file)
}

pub(crate) fn directory(path: &Path) -> io::Result<File> {
    let handle = OpenOptions::new()
        .access_mode(FILE_READ_ATTRIBUTES)
        .share_mode(FILE_SHARE_READ | FILE_SHARE_WRITE)
        .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_BACKUP_SEMANTICS)
        .open(path)?;
    if !regular(&handle.metadata()?, true) {
        return Err(unsafe_path());
    }
    Ok(handle)
}

/// Call this for one child at a time, under an already checked directory.
pub(crate) fn ensure_directory(path: &Path) -> io::Result<File> {
    match fs::create_dir(path) {
        Ok(()) => (),
        Err(e) if e.kind() == io::ErrorKind::AlreadyExists => (),
        Err(e) => return Err(e),
    }
    directory(path)
}

pub(crate) fn read_small(path: &Path, limit: usize) -> io::Result<Vec<u8>> {
    let file = open_file(path)?;
    read_limited(file, limit)
}

pub(crate) fn read_limited(reader: impl Read, limit: usize) -> io::Result<Vec<u8>> {
    let mut bytes = Vec::new();
    reader.take(limit as u64 + 1).read_to_end(&mut bytes)?;
    if bytes.len() > limit {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "文件过大。"));
    }
    Ok(bytes)
}

pub(crate) fn replace(pending: NamedTempFile, path: &Path) -> io::Result<()> {
    match path.symlink_metadata() {
        Ok(m) if regular(&m, false) => (),
        Err(e) if e.kind() == io::ErrorKind::NotFound => (),
        _ => return Err(unsafe_path()),
    }
    pending.as_file().sync_all()?;
    pending.persist(path).map_err(|e| e.error)?;
    Ok(())
}

pub(crate) fn atomic_write(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let parent = path.parent().ok_or_else(unsafe_path)?;
    let _guard = directory(parent)?;
    let mut pending = NamedTempFile::new_in(parent)?;
    pending.write_all(bytes)?;
    replace(pending, path)
}
