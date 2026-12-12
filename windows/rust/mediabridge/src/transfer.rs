//! Authenticated GETs performed off the WebView2 STA. A worker handles exactly
//! one hop. The STA must fetch a new, URL-scoped cookie set for each redirect.

use std::{
    fs::{File, OpenOptions},
    io::{Read, Write},
    os::windows::{fs::OpenOptionsExt, io::AsRawHandle},
    path::PathBuf,
    sync::atomic::{AtomicBool, Ordering},
    time::Duration,
};
use ureq::{
    config::ConfigBuilder,
    http::{header, HeaderMap, HeaderValue, Response},
    tls::{RootCerts, TlsConfig, TlsProvider},
    typestate::AgentScope,
    Agent, Body,
};
use url::Url;
use windows::Win32::{
    Foundation::{GENERIC_WRITE, HANDLE},
    Storage::FileSystem::{
        FileDispositionInfo, GetFileInformationByHandle, SetFileInformationByHandle,
        BY_HANDLE_FILE_INFORMATION, DELETE, FILE_ATTRIBUTE_DIRECTORY, FILE_ATTRIBUTE_REPARSE_POINT,
        FILE_DISPOSITION_INFO, FILE_FLAG_OPEN_REPARSE_POINT, FILE_READ_ATTRIBUTES,
    },
};
use zeroize::Zeroizing;

use crate::{secure_media_url, DOWNLOAD_LIMIT, IMAGE_LIMIT, TRANSFER_TIMEOUT_MS};

pub(super) const MAX_REDIRECTS: usize = 6;
const FAILED: &str = "附件下载失败，可以重试。";

pub(super) struct Transfer {
    pub referer: Url,
    pub output: PathBuf,
    pub image: bool,
    pub canceled: AtomicBool,
}

fn sensitive(bytes: &[u8]) -> Result<HeaderValue, String> {
    let mut value = HeaderValue::from_bytes(bytes).map_err(|_| FAILED)?;
    value.set_sensitive(true);
    Ok(value)
}

pub(super) fn cookie_header<'a>(
    cookies: impl IntoIterator<Item = (&'a str, &'a str)>,
) -> Result<Option<HeaderValue>, String> {
    let mut header = Zeroizing::new(String::new());
    for (name, value) in cookies {
        if name.is_empty()
            || !name
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"!#$%&'*+-.^_\x60~|".contains(&c))
            || value.chars().any(|c| c.is_control() || c == ';')
        {
            continue;
        }
        if !header.is_empty() {
            header.push_str("; ");
        }
        header.push_str(name);
        header.push('=');
        header.push_str(value);
    }
    (!header.is_empty())
        .then(|| sensitive(header.as_bytes()))
        .transpose()
}

fn client_config() -> ConfigBuilder<AgentScope> {
    let tls = TlsConfig::builder()
        .provider(TlsProvider::NativeTls)
        .root_certs(RootCerts::PlatformVerifier)
        .build();
    Agent::config_builder()
        .tls_config(tls)
        .https_only(true)
        .max_redirects(0)
        .timeout_global(Some(Duration::from_millis(TRANSFER_TIMEOUT_MS.into())))
        .timeout_resolve(Some(Duration::from_secs(8)))
        .timeout_connect(Some(Duration::from_secs(8)))
        .timeout_recv_response(Some(Duration::from_secs(12)))
        .timeout_per_read(Some(Duration::from_secs(12)))
}

impl Transfer {
    // The previous CourseMediaPane allocated an empty image temp file before
    // invoking the helper. Its narrow filename pattern is the only exception
    // to the native caller's create-new output policy.
    pub fn image_placeholder(&self) -> bool {
        self.image
            && self
                .output
                .file_name()
                .and_then(|name| name.to_str())
                .and_then(|name| name.strip_prefix("easyddl-course-image-"))
                .and_then(|name| name.strip_suffix(".tmp"))
                .is_some_and(|id| !id.is_empty() && id.bytes().all(|b| b.is_ascii_digit()))
            && self
                .output
                .symlink_metadata()
                .is_ok_and(|meta| meta.is_file() && meta.len() == 0)
    }

    pub fn limit(&self) -> u64 {
        if self.image {
            IMAGE_LIMIT
        } else {
            DOWNLOAD_LIMIT
        }
    }

    pub fn request(
        &self,
        target: Url,
        cookies: Option<HeaderValue>,
    ) -> Result<Option<Url>, String> {
        self.get(&client_config().build().new_agent(), &target, cookies)
    }

    fn get(
        &self,
        agent: &Agent,
        target: &Url,
        cookies: Option<HeaderValue>,
    ) -> Result<Option<Url>, String> {
        self.check()?;
        if target.scheme() != "https" || secure_media_url(target.as_str()).is_none() {
            return Err(FAILED.into());
        }
        let mut request = agent
            .get(target.as_str())
            .header(header::ACCEPT_ENCODING, "identity")
            .header(
                header::REFERER,
                sensitive(self.referer.as_str().as_bytes())?,
            );
        if let Some(header) = cookies {
            request = request.header(header::COOKIE, header);
        }
        self.receive(target, request.call().map_err(|_| FAILED)?)
    }

    fn check(&self) -> Result<(), String> {
        if self.canceled.load(Ordering::Acquire) {
            return Err(FAILED.into());
        }
        Ok(())
    }

    fn receive(&self, target: &Url, response: Response<Body>) -> Result<Option<Url>, String> {
        self.check()?;
        let headers = response.headers();
        match response.status().as_u16() {
            301 | 302 | 303 | 307 | 308 => {
                let location = headers
                    .get(header::LOCATION)
                    .and_then(|v| v.to_str().ok())
                    .ok_or(FAILED)?;
                return Ok(Some(redirect(target, location).ok_or(FAILED)?));
            }
            200 => (),
            _ => return Err(FAILED.into()),
        }

        let limit = self.limit();
        let expected = expected_size(headers, limit, self.image)?;
        let placeholder = self.image_placeholder();
        let rights = if placeholder {
            FILE_READ_ATTRIBUTES
        } else {
            DELETE
        };
        let mut file = OpenOptions::new()
            .write(true)
            .create_new(!placeholder)
            .access_mode(GENERIC_WRITE.0 | rights.0)
            .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT.0)
            .share_mode(0)
            .open(&self.output)
            .map_err(|_| FAILED)?;
        if placeholder {
            // Recheck the opened handle under exclusive access. Never follow
            // a link or truncate a file changed since the initial path check.
            if !single_empty_file(&file) {
                return Err(FAILED.into());
            }
        } else {
            // A fresh staging file is deleted automatically on failure or
            // process exit, including when blocked in a read at cancellation.
            delete_pending(&file, true).map_err(|_| FAILED)?;
        }
        let mut body = response.into_body().into_reader();
        let result = self
            .stream(&mut body, &mut file, limit, expected)
            .and_then(|_| file.flush().map_err(|_| FAILED.to_owned()))
            .and_then(|_| self.check());
        if placeholder && result.is_err() {
            let _ = file.set_len(0);
        }
        result?;
        if !placeholder {
            delete_pending(&file, false).map_err(|_| FAILED)?;
        }
        Ok(None)
    }

    fn stream(
        &self,
        from: &mut impl Read,
        to: &mut impl Write,
        limit: u64,
        expected: Option<u64>,
    ) -> Result<(), String> {
        let mut buffer = [0u8; 32 * 1024];
        let mut total = 0;
        loop {
            self.check()?;
            let read = from.read(&mut buffer).map_err(|_| FAILED)?;
            self.check()?;
            if read == 0 {
                break;
            }
            total += read as u64;
            if total > limit || expected.is_some_and(|size| total > size) {
                return Err(FAILED.into());
            }
            to.write_all(&buffer[..read]).map_err(|_| FAILED)?;
        }
        if total == 0 || expected.is_some_and(|size| total != size) {
            return Err(FAILED.into());
        }
        Ok(())
    }
}

fn single_empty_file(file: &File) -> bool {
    let mut info = BY_HANDLE_FILE_INFORMATION::default();
    // SAFETY: the file owns the live handle and info is valid output storage.
    let result = unsafe { GetFileInformationByHandle(HANDLE(file.as_raw_handle()), &mut info) };
    result.is_ok()
        && info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY.0 | FILE_ATTRIBUTE_REPARSE_POINT.0)
            == 0
        && info.nNumberOfLinks == 1
        && info.nFileSizeHigh == 0
        && info.nFileSizeLow == 0
}

fn delete_pending(file: &File, pending: bool) -> windows::core::Result<()> {
    let info = FILE_DISPOSITION_INFO {
        DeleteFile: pending,
    };
    // SAFETY: file owns a live handle with DELETE access. The struct is valid
    // for the synchronous call, and its ABI matches FileDispositionInfo.
    unsafe {
        SetFileInformationByHandle(
            HANDLE(file.as_raw_handle()),
            FileDispositionInfo,
            (&raw const info).cast(),
            std::mem::size_of_val(&info) as u32,
        )?;
    }
    Ok(())
}

fn redirect(base: &Url, location: &str) -> Option<Url> {
    if location.is_empty()
        || location.trim() != location
        || location.chars().any(char::is_control)
        || location.contains('\\')
    {
        return None;
    }
    let mut next = if location.starts_with("//") {
        secure_media_url(&format!("https:{location}"))?
    } else if Url::parse(location).is_ok() {
        secure_media_url(location)?
    } else {
        secure_media_url(base.join(location).ok()?.as_str())?
    };
    next.set_fragment(None);
    (next != *base).then_some(next)
}

fn expected_size(headers: &HeaderMap, limit: u64, image: bool) -> Result<Option<u64>, String> {
    let length = headers
        .get(header::CONTENT_LENGTH)
        .map(|raw| {
            raw.to_str()
                .ok()
                .and_then(|n| n.parse::<u64>().ok())
                .ok_or(FAILED)
        })
        .transpose()?;
    if length.is_some_and(|size| size == 0 || size > limit) {
        return Err(FAILED.into());
    }
    let token = |name| {
        headers
            .get(name)
            .and_then(|v| v.as_bytes().split(|c| *c == b';').next())
            .unwrap_or_default()
            .trim_ascii()
    };
    let media_type = token(header::CONTENT_TYPE);
    let disposition = token(header::CONTENT_DISPOSITION);
    if image {
        if !media_type
            .get(..6)
            .is_some_and(|prefix| prefix.eq_ignore_ascii_case(b"image/"))
            || media_type.len() == 6
        {
            return Err(FAILED.into());
        }
    } else if media_type.eq_ignore_ascii_case(b"text/html")
        && !disposition.eq_ignore_ascii_case(b"attachment")
    {
        // A course sign-in page is not the selected attachment.
        return Err(FAILED.into());
    }
    Ok(length)
}

#[cfg(test)]
mod tests;
