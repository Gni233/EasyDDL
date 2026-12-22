//! Offline intake shared by manual imports, notifications, history, course and web services.
//!
//! Input keys are *unhashed* source delivery IDs. An empty key means the user supplied
//! the original directly. All timestamps are epoch milliseconds. No item status change
//! here authorizes an external submission, network request or notification.

macro_rules! re {
    ($pattern:expr) => {{
        static PATTERN: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| {
            regex::Regex::new($pattern).expect("literal regular expression")
        });
        &*PATTERN
    }};
}

mod approval;
mod assignments;
mod capture;
mod chat;
mod classify;
mod duplicate;
mod general;
mod homework;
mod matching;
pub mod patterns;
mod transfer;
mod util;

pub use capture::repair_with_groups;
pub use capture::{capture, repair, Batch, Delivery};
pub use chat::{manual, pasted, split_chat, Pasted};
pub use classify::{candidate, probe, schedule_start, schedule_title, Candidate, Probe};
pub use duplicate::{duplicates, duplicates_at, merge, preview, resolve, separate, Preview};
pub use homework::{combine, verified_classes};
pub use matching::{
    course_caption, describe, identifies_work, notice_envelope, official, same_work, score, signatures,
    title_facts, Proof, TitleFacts,
};
pub use transfer::{kept_apart, transfer};
pub use util::{assignment_links, link_key, receipts, same_work_link, signup_key, signup_links};
