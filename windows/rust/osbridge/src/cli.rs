use std::io::{self, Read, Write};
use std::path::Path;
use zeroize::Zeroizing;

use crate::{appearance, notifications, protected};

const KEY_INPUT_LIMIT: usize = 4 + 4 * 2048 + 1;

/// Bridge command dispatcher. The command is args[0]. Unrelated commands are
/// left to the other bridges, including their input and output streams.
pub fn run(args: &[String]) -> Option<i32> {
    dispatch(args, &mut io::stdin(), &mut io::stdout())
}

fn report_animations(value: Option<bool>, out: &mut impl Write) -> i32 {
    let Some(enabled) = value else {
        return 1;
    };
    let line = if enabled { b"1\r\n" } else { b"0\r\n" };
    i32::from(out.write_all(line).and_then(|_| out.flush()).is_err())
}

fn dispatch(args: &[String], input: &mut impl Read, out: &mut impl Write) -> Option<i32> {
    let (command, fields) = args.split_first()?;
    let code = match (command.as_str(), fields) {
        ("ui-animations", []) => report_animations(appearance::query_animations(), out),
        ("key-read" | "draft-read", [path]) => {
            match protected::read_optional(Path::new(path), command == "key-read") {
                Ok(secret) => {
                    let value = Zeroizing::new(secret);
                    i32::from(
                        out.write_all(value.as_bytes())
                            .and_then(|_| out.flush())
                            .is_err(),
                    )
                }
                Err(exit) => exit,
            }
        }
        ("key-write" | "draft-write", [path]) => {
            let key = command == "key-write";
            // Even a BOM-prefixed UTF-32 key fits within 8196 bytes. Read a
            // single excess byte and drain the rest without storing it.
            let limit = if key {
                KEY_INPUT_LIMIT as u64
            } else {
                u64::MAX
            };
            let mut bounded = input.take(limit);
            let Ok(secret) = read_text(&mut bounded) else {
                return Some(1);
            };
            if key && bounded.limit() == 0 {
                let _ = io::copy(input, &mut io::sink());
                return Some(2);
            }
            if key && !protected::valid_key(&secret) {
                return Some(2);
            }
            let writer = if key {
                protected::write_key
            } else {
                protected::write_draft
            };
            i32::from(writer(Path::new(path), &secret).is_err())
        }
        ("watch" | "notification-snapshot" | "notification-app-snapshot", _) => {
            notifications::run(args, input, out)
        }
        ("ui-animations" | "key-read" | "key-write" | "draft-read" | "draft-write", _) => 2,
        _ => return None,
    };
    Some(code)
}

// Match the bridge's UTF-8 StreamReader, including BOM detection for Windows
// programs that redirect UTF-16 or UTF-32. Input is never run through a shell.
pub(crate) fn read_text(input: &mut impl Read) -> io::Result<Zeroizing<String>> {
    let mut bytes = Zeroizing::new(Vec::with_capacity(KEY_INPUT_LIMIT));
    input.read_to_end(&mut bytes)?;
    let raw = bytes.as_slice();
    let value = if raw.starts_with(&[0xff, 0xfe, 0, 0]) || raw.starts_with(&[0, 0, 0xfe, 0xff]) {
        let mut text = String::new();
        for part in raw[4..].chunks(4) {
            let Ok(unit) = <[u8; 4]>::try_from(part) else {
                text.push(char::REPLACEMENT_CHARACTER);
                break;
            };
            let point = if raw[0] == 0xff {
                u32::from_le_bytes(unit)
            } else {
                u32::from_be_bytes(unit)
            };
            text.push(char::from_u32(point).unwrap_or(char::REPLACEMENT_CHARACTER));
        }
        text
    } else if raw.starts_with(&[0xff, 0xfe]) || raw.starts_with(&[0xfe, 0xff]) {
        let units = Zeroizing::new(
            raw[2..]
                .as_chunks::<2>()
                .0
                .iter()
                .map(|&unit| {
                    if raw[0] == 0xff {
                        u16::from_le_bytes(unit)
                    } else {
                        u16::from_be_bytes(unit)
                    }
                })
                .collect::<Vec<_>>(),
        );
        let mut text = String::from_utf16_lossy(&units);
        if !raw.len().is_multiple_of(2) {
            text.push(char::REPLACEMENT_CHARACTER);
        }
        text
    } else {
        String::from_utf8_lossy(raw.strip_prefix(b"\xef\xbb\xbf").unwrap_or(raw)).into_owned()
    };
    Ok(Zeroizing::new(value))
}

#[cfg(test)]
mod tests;
