//! Native WebView2 course browser, signed work links, and read-only detail reader.
//! Public URLs are token-free. The signed routes stay in current-user DPAPI storage.

mod assignments;
mod catalog;
mod links;
mod navigation;
mod summary;
mod urls;
mod window;
mod wire;
mod work;

pub use links::{Target, WorkLinks};
pub use urls::{is_official, is_provider, secure_media_url, secure_target};
pub use work::{
    is_work_page, issued_answer_of, parse_receipt_page, receipt_document, receipt_list_for,
    same_receipt_list, same_work,
};

const DETAIL_SCRIPT: &str =
    include_str!("../../../../core/src/main/assets/chaoxing-work-detail.js");

/// Process the native course commands. Unrecognized commands belong to other
/// bridge modules. No browser is started for an invalid argument shape.
pub fn run(args: &[String]) -> Option<i32> {
    match args.first()?.as_str() {
        "chaoxing" => Some(match wire::Request::parse(args) {
            Ok(request) => window::open(request).unwrap_or_else(|_| {
                wire::send(wire::ERROR);
                1
            }),
            Err(wire::ArgumentError::Usage) => 2,
            Err(wire::ArgumentError::InvalidData) => {
                wire::send(wire::ERROR);
                1
            }
        }),
        "assignment-content" if args.len() == 3 && !args[1].is_empty() => {
            Some(summary::read(std::path::Path::new(&args[1]), &args[2]))
        }
        "assignment-content" => Some(2),
        _ => None,
    }
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis()
        .min(i64::MAX as u128) as i64
}
