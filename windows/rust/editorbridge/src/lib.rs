//! Native Windows assignment bridge. All entry points are command scoped.
//! The parent handles explicit user intent and validates returned receipts.

mod editor;
mod protocol;
mod receipts;
mod scripts;
mod session;
mod store;
mod submission;
mod window;

#[cfg(test)]
mod tests;
#[cfg(test)]
mod web_fixture;

pub use store::{editor_draft_path, read_editor_drafts, EditorDraft};

use std::{
    io::{self, Write},
    path::Path,
};

use easyddl_browser::valid_parent;
use easyddl_course_links::{assignment_key, assignment_match};
use easyddl_coursebridge::is_work_page;

fn valid_attachment(value: &str) -> bool {
    value.is_empty()
        || ((8..=96).contains(&value.len())
            && value
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'_' | b'-')))
}

fn matches_key(reference: &str, key: &str) -> bool {
    is_work_page(reference)
        && assignment_key(reference)
            .is_some_and(|actual| key.is_empty() || assignment_match(&actual, key) == 2)
}

fn assignment(args: &[String]) -> i32 {
    let inline = args[0] == "assignment-inline";
    if (inline && args.len() != 6) || (!inline && !matches!(args.len(), 4 | 5)) {
        return 2;
    }
    let (parent, key, attachment) = if inline {
        let (Ok(hwnd), Ok(owner)) = (args[3].parse::<isize>(), args[4].parse::<u32>()) else {
            protocol::emit("WORK_ERROR");
            return 1;
        };
        if !valid_parent(hwnd, owner) {
            protocol::emit("WORK_ERROR");
            return 2;
        }
        (Some((hwnd, owner)), &args[5], "")
    } else {
        let attachment = args.get(4).map_or("", String::as_str);
        if !valid_attachment(attachment) {
            return 2;
        }
        (None, &args[3], attachment)
    };
    if !matches_key(&args[2], key) {
        protocol::emit("WORK_STALE");
        return 0;
    }
    match window::run(Path::new(&args[1]), &args[2], key, attachment, parent) {
        Ok(code) => code,
        Err(_) => {
            protocol::emit("WORK_ERROR");
            1
        }
    }
}

fn drafts(args: &[String]) -> Result<(), String> {
    let values = read_editor_drafts(Path::new(&args[1]), &args[2])?;
    let mut output = io::stdout().lock();
    serde_json::to_writer(&mut output, &values).map_err(|_| "无法读取本机草稿。")?;
    output.flush().map_err(|_| "无法读取本机草稿。".into())
}

/// Receives the command name as the first argument. Unrelated commands fall
/// through to the other native bridge modules.
pub fn run(args: &[String]) -> Option<i32> {
    Some(match args.first()?.as_str() {
        "assignment" | "assignment-inline" => assignment(args),
        "editor-drafts-read" if args.len() == 3 => {
            if drafts(args).is_ok() {
                0
            } else {
                1
            }
        }
        "editor-drafts-read" => 2,
        _ => return None,
    })
}
