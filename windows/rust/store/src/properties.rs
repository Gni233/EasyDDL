//! Java Properties supports both UTF-8 Readers and legacy byte streams.
//! Produce escaped ASCII for shared sidecars, UTF-8 for the desktop inbox.
use crate::{atomic_write, files::read_optional, Fields};
use std::path::Path;

/// Missing sidecar settings are empty. Access errors and malformed data are
/// distinct failures, never silently reset to defaults.
pub fn read_properties(path: &Path) -> Result<Fields, String> {
    match read_optional(path)? {
        Some(bytes) => parse_properties(&bytes),
        None => Ok(Fields::new()),
    }
}

/// Replace a complete settings file. No copies of credentials or other sidecars
/// are included in inbox backups.
pub fn write_properties(path: &Path, fields: &Fields) -> Result<(), String> {
    let bytes = encode_properties(fields);
    if let Some(existing) = read_optional(path)? {
        if existing == bytes {
            return Ok(());
        }
        // A caller falling back to defaults after a load failure must not
        // then silently replace the malformed original with those defaults.
        parse_properties(&existing)?;
    }
    atomic_write(path, &bytes)
}

/// Read Properties written by Java's UTF-8 Writer or ASCII-escaping OutputStream.
/// As with Properties.load, the final occurrence of a key wins.
pub fn parse_properties(bytes: &[u8]) -> Result<Fields, String> {
    parse(bytes).map(|(fields, _)| fields)
}

// Duplicate keys are legal in general settings, but a duplicate in an inbox
// could discard a record. Tell the inbox reader so it can retain the original.
pub(crate) fn parse(bytes: &[u8]) -> Result<(Fields, bool), String> {
    let bytes = bytes.strip_prefix(b"\xef\xbb\xbf").unwrap_or(bytes);
    let mut text = std::str::from_utf8(bytes)
        .map_err(|_| "文件不是有效的 UTF-8 文本，已保留原件。".to_owned())?;
    let mut result = Fields::new();
    let mut duplicate = false;
    let mut joined = String::new();
    let mut line_number = 0;
    while !text.is_empty() {
        line_number += 1;
        let end = text.find(['\r', '\n']).unwrap_or(text.len());
        let (line, rest) = text.split_at(end);
        text = if let Some(rest) = rest.strip_prefix('\r') {
            rest.strip_prefix('\n').unwrap_or(rest)
        } else {
            rest.strip_prefix('\n').unwrap_or(rest)
        };
        let line = line.trim_start_matches(space);
        if joined.is_empty() && (line.is_empty() || line.starts_with(['#', '!'])) {
            continue;
        }
        let continued = line
            .as_bytes()
            .iter()
            .rev()
            .take_while(|&&c| c == b'\\')
            .count()
            % 2
            != 0;
        let line = if continued {
            &line[..line.len() - 1]
        } else {
            line
        };
        if continued && !text.is_empty() {
            joined.push_str(line);
            continue;
        }
        // Java consumes both characters of a terminal CRLF on continuation.
        // A backslash alone then leaves no logical line, unlike a plain LF.
        if continued && joined.is_empty() && line.is_empty() && rest == "\r\n" {
            continue;
        }
        let line = if joined.is_empty() {
            line
        } else {
            joined.push_str(line);
            &joined
        };
        let (key, value) = entry(line)
            .ok_or_else(|| format!("第 {line_number} 行的 Unicode 转义无效，已保留原件。"))?;
        duplicate |= result.insert(key, value).is_some();
        joined.clear();
    }
    Ok((result, duplicate))
}

// Properties uses only these three characters, not Unicode whitespace, as
// separators. A key or value can begin with an escaped space.
fn space(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\x0c')
}

fn entry(line: &str) -> Option<(String, String)> {
    let mut escaped = false;
    let mut end = line.len();
    for (i, c) in line.bytes().enumerate() {
        if !escaped && matches!(c, b'=' | b':' | b' ' | b'\t' | b'\x0c') {
            end = i;
            break;
        }
        escaped = !escaped && c == b'\\';
    }
    let (key, rest) = line.split_at(end);
    let value = rest.trim_start_matches(space);
    let value = value
        .strip_prefix([':', '='])
        .unwrap_or(value)
        .trim_start_matches(space);
    Some((unescape(key)?, unescape(value)?))
}

fn unescape(s: &str) -> Option<String> {
    if !s.contains('\\') {
        return Some(s.to_owned());
    }
    let mut out = String::with_capacity(s.len());
    let mut chars = s.chars();
    while let Some(c) = chars.next() {
        if c != '\\' {
            out.push(c);
            continue;
        }
        out.push(match chars.next()? {
            't' => '\t',
            'r' => '\r',
            'n' => '\n',
            'f' => '\x0c',
            'u' => {
                let first = code_unit(&mut chars)?;
                if (0xd800..=0xdbff).contains(&first) {
                    if chars.next()? != '\\' || chars.next()? != 'u' {
                        return None;
                    }
                    let second = code_unit(&mut chars)?;
                    char::decode_utf16([first, second]).next()?.ok()?
                } else {
                    char::from_u32(first as u32)?
                }
            }
            // Java ignores the backslash on all other escape sequences.
            other => other,
        });
    }
    Some(out)
}

fn code_unit(chars: &mut std::str::Chars<'_>) -> Option<u16> {
    let mut unit = 0;
    for _ in 0..4 {
        unit = (unit << 4) | chars.next()?.to_digit(16)? as u16;
    }
    Some(unit)
}

/// Stable keys and ASCII output are accepted by both Java load overloads.
pub fn encode_properties(fields: &Fields) -> Vec<u8> {
    encode(fields, true)
}

pub(crate) fn encode(fields: &Fields, ascii: bool) -> Vec<u8> {
    let mut out = String::with_capacity(fields.iter().map(|(k, v)| k.len() + v.len() + 2).sum());
    for (key, value) in fields {
        escape(&mut out, key, true, ascii);
        out.push('=');
        escape(&mut out, value, false, ascii);
        out.push('\n');
    }
    out.into_bytes()
}

fn escape(out: &mut String, text: &str, key: bool, ascii: bool) {
    const HEX: &[u8; 16] = b"0123456789ABCDEF";
    for (i, c) in text.char_indices() {
        match c {
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\x0c' => out.push_str("\\f"),
            ' ' if key || i == 0 => out.push_str("\\ "),
            '=' | ':' | '#' | '!' => {
                out.push('\\');
                out.push(c);
            }
            c if c.is_control() || (ascii && !c.is_ascii()) => {
                for unit in c.encode_utf16(&mut [0; 2]) {
                    out.push_str("\\u");
                    for shift in [12, 8, 4, 0] {
                        out.push(HEX[((*unit >> shift) & 15) as usize] as char);
                    }
                }
            }
            c => out.push(c),
        }
    }
}
