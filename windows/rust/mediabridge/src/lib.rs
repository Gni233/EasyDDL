//! Native Windows course attachment handling.

mod bridge;
mod native;
mod transfer;

pub use bridge::run;
pub use native::{decode_image, save_as, Thumbnail};

use easyddl_coursebridge::secure_media_url;

const IMAGE_LIMIT: u64 = easyddl_work::media::MAX_IMAGE as u64;
const DOWNLOAD_LIMIT: u64 = easyddl_work::media::MAX_DOWNLOAD;
const TRANSFER_TIMEOUT_MS: u32 = 120_000;
