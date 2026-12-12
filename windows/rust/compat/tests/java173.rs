//! Golden data recorded from Java .173 with synthetic inputs only.
//! Times are local civil values, not a dependency on the system date or UTC+8.

#![forbid(unsafe_code)]

#[path = "java173/commands.rs"]
mod commands;
#[path = "java173/common.rs"]
mod common;
#[path = "java173/facts.rs"]
mod facts;
#[path = "java173/flows.rs"]
mod flows;
#[path = "java173/history.rs"]
mod history;
#[path = "java173/notices.rs"]
mod notices;
#[path = "java173/view.rs"]
mod view;
