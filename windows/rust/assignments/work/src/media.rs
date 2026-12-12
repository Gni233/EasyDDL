//! Derive media operations only from official study pages and sanitized rows.
//! Network transfers are performed by the course bridge.

use crate::attachments::{official, valid_embed_id, File};
use easyddl_course_links::{parse_url, study_page};
use regex::Regex;
use std::sync::LazyLock;

pub const MAX_IMAGE: usize = 12 * 1024 * 1024;
pub const MAX_DOWNLOAD: u64 = 512 * 1024 * 1024;

static UNSAFE_FILENAME: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r#"[\p{Cc}\p{Cf}<>:"/\\|?*]"#).expect("Windows filename restrictions")
});
static DEVICE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i)^(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|COM[1-9¹²³]|LPT[1-9¹²³]) *(?:\..*)?$")
        .expect("reserved Windows filenames")
});

pub fn downloadable(file: &File) -> bool {
    official(&file.href, false) || valid_embed_id(&file.embed_id)
}

pub fn previewable(file: &File) -> bool {
    if !downloadable(file) {
        return false;
    }
    let Some((_, ext)) = file.name.rsplit_once('.') else {
        return false;
    };
    let kind = ext.to_ascii_lowercase();
    matches!(
        kind.as_str(),
        "png" | "jpeg" | "jpg" | "gif" | "webp" | "bmp"
    ) || valid_embed_id(&file.embed_id)
        && matches!(
            kind.as_str(),
            "pdf"
                | "doc"
                | "docx"
                | "xls"
                | "xlsx"
                | "ppt"
                | "pptx"
                | "txt"
                | "csv"
                | "rtf"
                | "odt"
                | "ods"
                | "odp"
                | "mp4"
        )
}

/// Return the official embedded viewer URL. Callers may preview a directly
/// linked image through its validated href if this file has no embedded id.
pub fn preview(reference: &str, file: &File) -> String {
    if !valid_embed_id(&file.embed_id) || !study_page(reference) {
        return String::new();
    }
    let Some(page) = parse_url(reference) else {
        return String::new();
    };
    let name: String = url::form_urlencoded::byte_serialize(file.name.as_bytes()).collect();
    let target = format!(
        "{}/mooc-ans/ueditorupload/read?objectId={}&fileOriName={}",
        page.origin().ascii_serialization(),
        file.embed_id,
        name.replace('+', "%20")
    );
    address(&target)
}

/// Sanitize the suggestion before passing it to the native Save As dialog.
pub fn filename(suggested: &str) -> String {
    let sanitized = UNSAFE_FILENAME.replace_all(suggested, "_");
    let clean = sanitized.trim().trim_end_matches(['.', ' ']);
    if clean.is_empty() {
        return "attachment".into();
    }
    let mut name = String::new();
    let mut chars = 0;
    for ch in clean.chars() {
        chars += ch.len_utf16();
        if chars > 180 {
            break;
        }
        name.push(ch);
    }
    name.truncate(name.trim_end_matches(['.', ' ']).len());
    if DEVICE.is_match(&name) {
        name.insert(0, '_');
        if name.encode_utf16().count() > 180 {
            name.pop();
            name.truncate(name.trim_end_matches(['.', ' ']).len());
        }
    }
    if name.is_empty() {
        "attachment".into()
    } else {
        name
    }
}

/// The download helper can follow the UCAS cloud host. Raw attachment rows do
/// not acquire that extra trust. Historical HTTP redirects are always upgraded.
pub fn address(value: &str) -> String {
    let secure = match value.strip_prefix("http://") {
        Some(tail) => format!("https://{tail}"),
        None => value.into(),
    };
    if official(&secure, true) {
        secure
    } else {
        String::new()
    }
}
