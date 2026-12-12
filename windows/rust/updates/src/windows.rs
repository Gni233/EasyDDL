//! Native trust checks. The published build pins the leaf certificate's DER
//! SHA-256 at compile time. No certificates are downloaded, installed, or
//! accepted from the downloaded archive as a source of trust.
use crate::{
    files,
    install::{Artifact, Authenticator},
    release::{parse_version, Kind},
};
use sha2::{Digest, Sha256};
use std::{
    ffi::c_void,
    fs::File,
    io::{Read, Seek, SeekFrom},
    mem::size_of,
    os::windows::ffi::OsStrExt,
    path::Path,
    ptr::{null_mut, read_unaligned},
    slice,
};
use windows_sys::{
    core::w,
    Win32::{
        Foundation::{
            FreeLibrary, CERT_E_UNTRUSTEDROOT, ERROR_INSUFFICIENT_BUFFER, ERROR_SUCCESS, HANDLE,
            HWND,
        },
        Security::{
            Cryptography::{
                szOID_COMMON_NAME, CertGetNameStringW, CERT_NAME_ATTR_TYPE,
                CERT_TRUST_IS_UNTRUSTED_ROOT,
            },
            WinTrust::*,
        },
        Storage::{
            FileSystem::{
                GetFileVersionInfoExW, GetFileVersionInfoSizeExW, VerQueryValueW,
                FILE_VER_GET_NEUTRAL, VS_FFI_SIGNATURE, VS_FIXEDFILEINFO,
            },
            Packaging::Appx::GetCurrentPackageFullName,
        },
        System::Com::{
            CoInitializeEx, CoUninitialize, COINIT_APARTMENTTHREADED, COINIT_DISABLE_OLE1DDE,
        },
        System::LibraryLoader::{
            FindResourceW, LoadLibraryExW, LoadResource, LockResource, SizeofResource,
            LOAD_LIBRARY_AS_DATAFILE_EXCLUSIVE, LOAD_LIBRARY_AS_IMAGE_RESOURCE,
        },
        UI::{
            Shell::{ShellExecuteExW, SEE_MASK_FLAG_NO_UI, SEE_MASK_NOASYNC, SHELLEXECUTEINFOW},
            WindowsAndMessaging::SW_SHOWNORMAL,
        },
    },
};

const PIN: Option<&str> = option_env!("EASYDDL_UPDATE_SIGNER_SHA256");
const PUBLISHER: &str = "EasyDdl Development";
const BAD_SIGNATURE: &str = "无法确认安装包的发布者或数字签名，请从发布页重新下载。";
const BAD_VERSION: &str = "安装文件的版本或平台不匹配。";
const BAD_SCRIPTS: &str = "便携版脚本与签名程序不匹配。";

pub(crate) fn installation_kind(executable: Option<&Path>) -> Kind {
    let mut required = 0;
    // SAFETY: The documented size probe uses a null buffer and an initialized length.
    let packaged = unsafe { GetCurrentPackageFullName(&mut required, null_mut()) }
        == ERROR_INSUFFICIENT_BUFFER;
    if packaged
        || executable.is_some_and(|path| {
            path.components()
                .any(|part| part.as_os_str().eq_ignore_ascii_case("WindowsApps"))
        })
    {
        return Kind::Notifications;
    }
    if executable.is_some_and(|path| {
        is_launcher(path)
            && files::plain_file(&path.with_file_name("unins000.exe"))
            && files::plain_file(&path.with_file_name("unins000.dat"))
    }) {
        Kind::Setup
    } else {
        Kind::Portable
    }
}

pub(crate) fn is_launcher(path: &Path) -> bool {
    path.file_name()
        .is_some_and(|name| name.eq_ignore_ascii_case("EasyDDL.exe"))
}

fn running_notification_package() -> bool {
    let mut name = [0u16; 256];
    let mut len = name.len() as u32;
    // SAFETY: The buffer contains 'len' writable UTF-16 code units.
    let result = unsafe { GetCurrentPackageFullName(&mut len, name.as_mut_ptr()) };
    if result != ERROR_SUCCESS || len == 0 || len as usize > name.len() {
        return false;
    }
    let expected = format!("EasyDdl.Workbench_{}.0_x64__", crate::VERSION);
    String::from_utf16(&name[..len as usize - 1]).is_ok_and(|full| full.starts_with(&expected))
}

fn wide(path: &Path) -> Result<Vec<u16>, String> {
    let mut value: Vec<_> = path.as_os_str().encode_wide().collect();
    if !path.is_absolute() || value.contains(&0) {
        return Err("无法确认安装文件路径。".into());
    }
    value.push(0);
    Ok(value)
}

pub(crate) struct Authenticode;

impl Authenticator for Authenticode {
    fn verify(
        &self,
        path: &Path,
        file: &File,
        version: &str,
        artifact: Artifact<'_>,
    ) -> Result<(), String> {
        let wide_path = wide(path)?;
        // App Installer enforces MSIX deployment trust. A developer certificate
        // installed as a trusted peer need not be a system root. Only the
        // running EasyDDL package can use the matching leaf pin in that case.
        let allow_pinned_root =
            !matches!(artifact, Artifact::Msix) || running_notification_package();
        if !signed(&wide_path, PIN, allow_pinned_root) {
            return Err(BAD_SIGNATURE.into());
        }
        match artifact {
            Artifact::Setup => check_executable(&wide_path, file, version, None),
            Artifact::Payload(checksums) => {
                let name = path
                    .file_name()
                    .and_then(|s| s.to_str())
                    .ok_or(BAD_VERSION)?;
                check_executable(&wide_path, file, version, Some(name))?;
                if !script_hashes_match(&wide_path, checksums) {
                    return Err(BAD_SCRIPTS.into());
                }
                Ok(())
            }
            Artifact::Msix => Ok(()),
        }
    }
}

pub(super) fn verify_staged_signature(path: &Path) -> bool {
    let Some(pin) = PIN else { return false };
    pin.len() == 64
        && pin.bytes().all(|b| b.is_ascii_hexdigit())
        && wide(path).is_ok_and(|p| signed(&p, Some(pin), true))
}

fn signed(path: &[u16], pin: Option<&str>, allow_pinned_root: bool) -> bool {
    let mut info = WINTRUST_FILE_INFO {
        cbStruct: size_of::<WINTRUST_FILE_INFO>() as u32,
        pcwszFilePath: path.as_ptr(),
        ..Default::default()
    };
    let mut data = WINTRUST_DATA {
        cbStruct: size_of::<WINTRUST_DATA>() as u32,
        dwUIChoice: WTD_UI_NONE,
        dwUnionChoice: WTD_CHOICE_FILE,
        Anonymous: WINTRUST_DATA_0 { pFile: &mut info },
        dwStateAction: WTD_STATEACTION_VERIFY,
        dwProvFlags: WTD_CACHE_ONLY_URL_RETRIEVAL
            | WTD_DISABLE_MD2_MD4
            | WTD_REVOCATION_CHECK_CHAIN_EXCLUDE_ROOT,
        ..Default::default()
    };
    let mut action = WINTRUST_ACTION_GENERIC_VERIFY_V2;
    let no_ui = -1isize as HWND;
    // SAFETY: Both structures, the nul-terminated filename, and the action
    // GUID stay live for VERIFY and CLOSE; the provider owns the state between.
    unsafe {
        let status = WinVerifyTrust(no_ui, &mut action, (&mut data as *mut WINTRUST_DATA).cast());
        let pinned_root = status == CERT_E_UNTRUSTEDROOT && allow_pinned_root && pin.is_some();
        let valid =
            (status == 0 || pinned_root) && signer_matches(data.hWVTStateData, pin, pinned_root);
        data.dwStateAction = WTD_STATEACTION_CLOSE;
        WinVerifyTrust(no_ui, &mut action, (&mut data as *mut WINTRUST_DATA).cast());
        valid
    }
}

// SAFETY: The caller holds a live WinVerifyTrust state until this returns.
// All pointers below are supplied by the trust provider, and never escape it.
unsafe fn signer_matches(state: HANDLE, pin: Option<&str>, pinned_root: bool) -> bool {
    if state.is_null() {
        return false;
    }
    let provider = WTHelperProvDataFromStateData(state);
    let Some(data) = provider.as_ref() else {
        return false;
    };
    let signer = WTHelperGetProvSignerFromChain(provider, 0, 0, 0);
    let Some(signer_data) = signer.as_ref() else {
        return false;
    };
    let Some(leaf) = WTHelperGetProvCertFromChain(signer, 0).as_ref() else {
        return false;
    };
    let Some(cert) = leaf.pCert.as_ref() else {
        return false;
    };
    if cert.pbCertEncoded.is_null() || !(1..=1_048_576).contains(&cert.cbCertEncoded) {
        return false;
    }
    let mut common_name = [0u16; 128];
    let size = CertGetNameStringW(
        cert,
        CERT_NAME_ATTR_TYPE,
        0,
        szOID_COMMON_NAME.cast(),
        common_name.as_mut_ptr(),
        common_name.len() as u32,
    ) as usize;
    if size != PUBLISHER.len() + 1
        || !common_name[..size - 1]
            .iter()
            .copied()
            .eq(PUBLISHER.encode_utf16())
    {
        return false;
    }
    if let Some(expected) = pin {
        let der = slice::from_raw_parts(cert.pbCertEncoded, cert.cbCertEncoded as usize);
        if !format!("{:x}", Sha256::digest(der)).eq_ignore_ascii_case(expected) {
            return false;
        }
    }
    if pinned_root {
        // An exact application pin can authenticate a self-signed developer
        // certificate on a PC where it is not installed. Do not make any other
        // exception (expiry, revocation, invalid signature, hash or usage).
        let Some(chain) = signer_data.pChainContext.as_ref() else {
            return false;
        };
        if leaf.fSelfSigned == 0
            || signer_data.csCertChain != 1
            || chain.TrustStatus.dwErrorStatus != CERT_TRUST_IS_UNTRUSTED_ROOT
            || data.padwTrustStepErrors.is_null()
            || data.cdwTrustStepErrors < TRUSTERROR_MAX_STEPS
        {
            return false;
        }
        let errors = slice::from_raw_parts(data.padwTrustStepErrors, TRUSTERROR_MAX_STEPS as usize);
        if errors.iter().enumerate().any(|(step, &error)| {
            error != 0
                && !(error == CERT_E_UNTRUSTEDROOT as u32
                    && matches!(
                        step as u32,
                        TRUSTERROR_STEP_MSG_CERTCHAIN
                            | TRUSTERROR_STEP_FINAL_CERTPROV
                            | TRUSTERROR_STEP_FINAL_CERTCHKPROV
                            | TRUSTERROR_STEP_FINAL_POLICYPROV
                            | TRUSTERROR_STEP_FINAL_UIPROV
                    ))
        }) {
            return false;
        }
    }
    true
}

fn check_executable(
    path: &[u16],
    mut file: &File,
    version: &str,
    payload_name: Option<&str>,
) -> Result<(), String> {
    let mut dos = [0u8; 64];
    file.rewind().map_err(|_| BAD_VERSION)?;
    file.read_exact(&mut dos).map_err(|_| BAD_VERSION)?;
    if &dos[..2] != b"MZ" {
        return Err(BAD_VERSION.into());
    }
    let offset = u32::from_le_bytes([dos[60], dos[61], dos[62], dos[63]]);
    file.seek(SeekFrom::Start(offset as u64))
        .map_err(|_| BAD_VERSION)?;
    let mut pe = [0u8; 24];
    file.read_exact(&mut pe).map_err(|_| BAD_VERSION)?;
    let machine = u16::from_le_bytes([pe[4], pe[5]]);
    let flags = u16::from_le_bytes([pe[22], pe[23]]);
    // Inno's bootstrap may be x86 even for an x64-only installation.
    if &pe[..4] != b"PE\0\0"
        || flags & 0x2002 != 2
        || (machine != 0x8664 && (payload_name.is_some() || machine != 0x14c))
    {
        return Err(BAD_VERSION.into());
    }
    let [major, minor, patch] = parse_version(version).ok_or(BAD_VERSION)?;
    if [major, minor, patch].iter().any(|&n| n > u16::MAX as u32) {
        return Err(BAD_VERSION.into());
    }
    // Read the neutral resource in this exact signed PE, without a localized
    // sibling MUI file. Do not accept a signed bridge in place of a setup or
    // desktop executable, even when both have the same version.
    // SAFETY: The verified file is held open, the filename is nul-terminated,
    // and the output buffer is sized from the same version.dll query.
    let buffer = unsafe {
        let length = GetFileVersionInfoSizeExW(FILE_VER_GET_NEUTRAL, path.as_ptr(), null_mut());
        if !(1..=4_194_304).contains(&length) {
            return Err(BAD_VERSION.into());
        }
        let mut buffer = vec![0u32; length.div_ceil(4) as usize];
        if GetFileVersionInfoExW(
            FILE_VER_GET_NEUTRAL,
            path.as_ptr(),
            0,
            length,
            buffer.as_mut_ptr().cast(),
        ) == 0
        {
            return Err(BAD_VERSION.into());
        }
        buffer
    };
    let fixed = version_field(&buffer, "\\", false)
        .filter(|value| value.len() >= size_of::<VS_FIXEDFILEINFO>())
        .ok_or(BAD_VERSION)?;
    // SAFETY: The fixed resource was range-checked above and need not be aligned.
    let info = unsafe { read_unaligned(fixed.as_ptr().cast::<VS_FIXEDFILEINFO>()) };
    if info.dwSignature != VS_FFI_SIGNATURE as u32
        || info.dwFileVersionMS != (major << 16 | minor)
        || info.dwFileVersionLS != (patch << 16)
    {
        return Err(BAD_VERSION.into());
    }
    let language = version_field(&buffer, r"\VarFileInfo\Translation", false)
        .filter(|value| value.len() >= 4)
        .ok_or(BAD_VERSION)?;
    let lang = u16::from_le_bytes([language[0], language[1]]);
    let page = u16::from_le_bytes([language[2], language[3]]);
    let label = |name: &str| {
        let field = format!(r"\StringFileInfo\{lang:04X}{page:04X}\{name}");
        let bytes = version_field(&buffer, &field, true)?;
        let units: Vec<_> = bytes
            .as_chunks::<2>()
            .0
            .iter()
            .copied()
            .map(u16::from_le_bytes)
            .collect();
        Some(
            String::from_utf16(&units)
                .ok()?
                .trim_matches(|c: char| c == '\0' || c.is_whitespace())
                .to_owned(),
        )
    };
    let correct_role = match payload_name {
        Some(filename) => label("OriginalFilename").as_deref() == Some(filename),
        None => label("FileDescription").as_deref() == Some("EasyDDL Setup"),
    };
    if label("ProductName").as_deref() != Some("EasyDDL") || !correct_role {
        return Err(BAD_VERSION.into());
    }
    Ok(())
}

fn version_field<'a>(block: &'a [u32], field: &str, string: bool) -> Option<&'a [u8]> {
    let field: Vec<u16> = field.encode_utf16().chain([0]).collect();
    let mut value: *mut c_void = null_mut();
    let mut size = 0;
    // SAFETY: The version data stays alive for the returned view. Check the
    // pointer and byte range before borrowing even if the resource is malformed.
    unsafe {
        if VerQueryValueW(block.as_ptr().cast(), field.as_ptr(), &mut value, &mut size) == 0
            || value.is_null()
            || size == 0
        {
            return None;
        }
        let len = size as usize * if string { 2 } else { 1 };
        let offset = (value as usize).checked_sub(block.as_ptr() as usize)?;
        if offset.checked_add(len)? > std::mem::size_of_val(block) {
            return None;
        }
        Some(slice::from_raw_parts(value.cast(), len))
    }
}

fn script_hashes_match(path: &[u16], expected: &[u8]) -> bool {
    // SAFETY: Data-only mapping. No code is executed, and the resource bytes
    // are compared before unmapping. IDs are MAKEINTRESOURCE values.
    unsafe {
        let module = LoadLibraryExW(
            path.as_ptr(),
            null_mut(),
            LOAD_LIBRARY_AS_DATAFILE_EXCLUSIVE | LOAD_LIBRARY_AS_IMAGE_RESOURCE,
        );
        if module.is_null() {
            return false;
        }
        let resource = FindResourceW(module, 1421u16 as _, 10u16 as _);
        let matches =
            if resource.is_null() || SizeofResource(module, resource) as usize != expected.len() {
                false
            } else {
                let handle = LoadResource(module, resource);
                let start = if handle.is_null() {
                    null_mut()
                } else {
                    LockResource(handle)
                };
                !start.is_null()
                    && slice::from_raw_parts(start.cast::<u8>(), expected.len()) == expected
            };
        FreeLibrary(module);
        matches
    }
}

pub(crate) fn open_msix(path: &Path) -> Result<(), String> {
    let path = wide(path)?;
    // The UI's OLE apartment may already have been torn down during exit.
    // A short-lived STA also works if the caller happens to use an MTA.
    let opened = std::thread::Builder::new()
        .name("easyddl-msix".into())
        .spawn(move || launch_installer(&path))
        .is_ok_and(|thread| thread.join().unwrap_or(false));
    if !opened {
        return Err("暂时无法打开应用安装程序，请检查 Windows 应用安装程序后重试。".into());
    }
    Ok(())
}

fn launch_installer(path: &[u16]) -> bool {
    let mut info = SHELLEXECUTEINFOW {
        cbSize: size_of::<SHELLEXECUTEINFOW>() as u32,
        fMask: SEE_MASK_NOASYNC | SEE_MASK_FLAG_NO_UI,
        lpVerb: w!("open"),
        lpFile: path.as_ptr(),
        nShow: SW_SHOWNORMAL,
        ..Default::default()
    };
    // SAFETY: Only the exact authenticated .msix is passed to the registered
    // Windows handler, with no command parameters or shell command string.
    // The string is live through the synchronous handoff, and each successful
    // COM initialization is balanced on this same thread.
    unsafe {
        let flags = (COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE) as u32;
        if CoInitializeEx(std::ptr::null(), flags) < 0 {
            return false;
        }
        let opened = ShellExecuteExW(&mut info) != 0;
        CoUninitialize();
        opened
    }
}
