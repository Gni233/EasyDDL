//! DPAPI interoperability with the existing CurrentUser files. Never fall back
//! to plaintext when the file is inaccessible or a different account owns it.

use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::os::windows::ffi::OsStrExt;
use std::path::{Path, PathBuf};
use std::ptr::{null, null_mut};
use windows::core::GUID;
use windows_sys::Win32::{
    Foundation::LocalFree,
    Security::Cryptography::{
        CryptProtectData, CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    },
    Storage::FileSystem::{MoveFileW, ReplaceFileW},
};
use zeroize::{Zeroize, Zeroizing};

// The capitalization in these entropy strings is part of the format.
const KEY_ENTROPY: &[u8] = b"EasyDdl.Windows.Model.v1";
const DRAFT_ENTROPY: &[u8] = b"EasyDDL.Windows.AssignmentDraft.v1";
const KEY_LIMIT: u64 = 16_384;
const KEY_ERROR: &str = "Windows 无法读取或保护本机模型密钥。";
const DRAFT_ERROR: &str = "Windows 暂时无法访问本机作答草稿。";
const READ_ERROR: &str = "Windows 无法读取此账户的加密数据。";
const WRITE_ERROR: &str = "Windows 无法保护此账户的数据。";

fn blob(bytes: &[u8]) -> Result<CRYPT_INTEGER_BLOB, String> {
    Ok(CRYPT_INTEGER_BLOB {
        cbData: u32::try_from(bytes.len()).map_err(|_| "加密数据过长。")?,
        // Both DPAPI parameters are read-only even though DATA_BLOB uses BYTE *.
        pbData: if bytes.is_empty() { &[0u8] } else { bytes }
            .as_ptr()
            .cast_mut(),
    })
}

#[derive(Default)]
struct DpapiBuffer(CRYPT_INTEGER_BLOB);

impl DpapiBuffer {
    fn bytes(&mut self) -> &mut [u8] {
        if self.0.pbData.is_null() {
            return &mut [];
        }
        // SAFETY: DPAPI owns the allocation until LocalFree. This wrapper is
        // its only owner and borrows the bytes for at most its own lifetime.
        unsafe { std::slice::from_raw_parts_mut(self.0.pbData, self.0.cbData as usize) }
    }
}

impl Drop for DpapiBuffer {
    fn drop(&mut self) {
        if !self.0.pbData.is_null() {
            self.bytes().zeroize();
            unsafe { LocalFree(self.0.pbData.cast()) };
        }
    }
}

/// Protect bytes with the current Windows account. No interactive prompts.
pub fn protect(clear: &[u8], entropy: &[u8]) -> Result<Vec<u8>, String> {
    let mut out = DpapiBuffer::default();
    let input = blob(clear)?;
    let salt = blob(entropy)?;
    // SAFETY: input and salt borrow live slices, and DPAPI fills the new buffer.
    let ok = unsafe {
        CryptProtectData(
            &input,
            null(),
            &salt,
            null(),
            null(),
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut out.0,
        )
    };
    if ok == 0 || out.bytes().is_empty() {
        return Err(WRITE_ERROR.into());
    }
    Ok(out.bytes().to_vec())
}

/// Open a DPAPI blob. The caller owns the returned plaintext.
pub fn unprotect(encrypted: &[u8], entropy: &[u8]) -> Result<Vec<u8>, String> {
    let mut out = DpapiBuffer::default();
    let input = blob(encrypted)?;
    let salt = blob(entropy)?;
    let ok = unsafe {
        CryptUnprotectData(
            &input,
            null_mut(),
            &salt,
            null(),
            null(),
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut out.0,
        )
    };
    if ok == 0 || (out.0.cbData != 0 && out.0.pbData.is_null()) {
        return Err(READ_ERROR.into());
    }
    Ok(out.bytes().to_vec())
}

fn decode(bytes: &[u8], entropy: &[u8]) -> Result<String, String> {
    let clear = Zeroizing::new(unprotect(bytes, entropy)?);
    Ok(String::from_utf8_lossy(&clear).into_owned())
}

/// Read an existing DPAPI file with caller-provided entropy. Unlike read_key
/// and read_draft, this treats a missing file as an error.
pub fn read_protected_text(path: &Path, entropy: &[u8]) -> Result<String, String> {
    let encrypted = fs::read(path).map_err(|_| READ_ERROR)?;
    decode(&encrypted, entropy)
}

fn wide(path: &Path) -> Vec<u16> {
    path.as_os_str().encode_wide().chain([0]).collect()
}

fn persist(path: &Path, encrypted: &[u8]) -> io::Result<()> {
    let directory = path.parent().ok_or(io::ErrorKind::InvalidInput)?;
    if directory.as_os_str().is_empty() {
        return Err(io::ErrorKind::InvalidInput.into());
    }
    fs::create_dir_all(directory)?;
    // The raw Win32 move/replace calls below do not get std::fs's implicit
    // long-path conversion. Resolve the existing parent first to get an
    // absolute verbatim path (including UNC) for both same-directory names.
    let basename = path.file_name().ok_or(io::ErrorKind::InvalidInput)?;
    let path = directory.canonicalize()?.join(basename);
    let guid = GUID::new().map_err(io::Error::other)?;
    let mut filename = path.as_os_str().to_owned();
    filename.push(format!(".{:032x}", guid.to_u128()));
    let temporary = PathBuf::from(filename);
    let mut file = File::create_new(&temporary)?;
    let result = (|| {
        file.write_all(encrypted)?;
        file.sync_all()?;
        drop(file);
        let destination = wide(&path);
        let source = wide(&temporary);
        // ReplaceFile preserves the existing file's security descriptor.
        // MoveFile fails instead of clobbering a concurrent first writer.
        let ok = if path.try_exists()? {
            unsafe {
                ReplaceFileW(
                    destination.as_ptr(),
                    source.as_ptr(),
                    null(),
                    0,
                    null(),
                    null(),
                )
            }
        } else {
            unsafe { MoveFileW(source.as_ptr(), destination.as_ptr()) }
        };
        if ok == 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(())
    })();
    if result.is_err() {
        let _ = fs::remove_file(temporary);
    }
    result
}

/// Save UTF-8, encrypted before creating the temporary file. The replacement
/// and destination always reside in the same directory.
pub fn write_protected(path: &Path, entropy: &[u8], secret: &str) -> Result<(), String> {
    let encrypted = protect(secret.as_bytes(), entropy)?;
    persist(path, &encrypted).map_err(|_| WRITE_ERROR.into())
}

pub(crate) fn read_optional(path: &Path, key: bool) -> Result<String, i32> {
    match fs::metadata(path) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(String::new()),
        Err(_) => return Err(1),
        Ok(meta) if !meta.is_file() => return Ok(String::new()),
        Ok(meta) if key && meta.len() > KEY_LIMIT => return Err(2),
        Ok(_) => {}
    }
    if !key {
        return read_protected_text(path, DRAFT_ENTROPY).map_err(|_| 1);
    }
    let mut bytes = Vec::new();
    File::open(path)
        .and_then(|file| file.take(KEY_LIMIT + 1).read_to_end(&mut bytes))
        .map_err(|_| 1)?;
    if bytes.len() as u64 > KEY_LIMIT {
        return Err(2);
    }
    decode(&bytes, KEY_ENTROPY).map_err(|_| 1)
}

pub(crate) fn valid_key(secret: &str) -> bool {
    !secret.contains(['\r', '\n']) && secret.encode_utf16().take(2049).count() <= 2048
}

pub fn read_key(path: &Path) -> Result<String, String> {
    read_optional(path, true).map_err(|_| KEY_ERROR.into())
}

pub fn write_key(path: &Path, value: &str) -> Result<(), String> {
    if !valid_key(value) {
        return Err("密钥过长或包含换行符。".into());
    }
    write_protected(path, KEY_ENTROPY, value).map_err(|_| KEY_ERROR.into())
}

pub fn read_draft(path: &Path) -> Result<String, String> {
    read_optional(path, false).map_err(|_| DRAFT_ERROR.into())
}

pub fn write_draft(path: &Path, value: &str) -> Result<(), String> {
    write_protected(path, DRAFT_ENTROPY, value).map_err(|_| DRAFT_ERROR.into())
}
