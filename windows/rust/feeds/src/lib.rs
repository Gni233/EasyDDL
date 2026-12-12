//! Public web subscriptions for EasyDDL. Fetch on bounded background workers.
//! Parsing and changes to the Windows inbox are separate, offline operations.
#![forbid(unsafe_code)]

mod net;
pub use net::{label, validate};

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use sha2::{Digest, Sha256};

const MAX_BYTES: usize = 2 * 1024 * 1024;
const TOO_BIG: &str = "网页源文件超过 2 MB。";
const MAX_SOURCES: usize = 12;
const TOO_MANY: &str = "最多添加 12 个网页源。";
const TWO_DAYS: i64 = 172_800_000;

fn key(text: &str) -> String {
    URL_SAFE_NO_PAD.encode(Sha256::digest(text.as_bytes()))
}

fn cut(input: &str, max: usize) -> &str {
    let mut room = max;
    for (index, ch) in input.char_indices() {
        if room < ch.len_utf16() {
            return &input[..index];
        }
        room -= ch.len_utf16();
    }
    input
}

fn shorten(input: &str, max: usize) -> String {
    if cut(input, max).len() == input.len() {
        return input.to_owned();
    }
    format!("{}…", cut(input, max.saturating_sub(1)))
}

// Expressions here are compile-time constants and have no user interpolation.
macro_rules! re {
    ($pattern:expr) => {{
        static PATTERN: std::sync::LazyLock<regex::Regex> =
            std::sync::LazyLock::new(|| regex::Regex::new($pattern).expect("valid constant regex"));
        &*PATTERN
    }};
}

mod calendar;
mod time;
pub use calendar::{parse_calendar, Calendar, CalendarCoverage};

mod checks;
mod history;
mod html;
mod load;
mod pending;
mod reader;
mod refresh;
mod selection;
mod source;
pub use checks::{prune_checks, read_checks, status, write_checks, Status, INTERVAL};
pub use load::parse;
pub use pending::{correct, correction, edit_pending, pending, propose, suggestion, Pending};
pub use refresh::{apply, fetch, from_bytes, next_due, plan, refresh, Check, Job, Report};
pub use source::{add, discover, list, remove, replace};

#[cfg(test)]
mod source_tests;

#[cfg(test)]
mod refresh_tests;

fn safe_message(raw: &str) -> String {
    let stripped = re!(r"(?i)https?://\S+|\?\S+").replace_all(raw, "〈网址〉");
    shorten(&stripped.replace(['\n', '\t', '\r'], " "), 240)
}
