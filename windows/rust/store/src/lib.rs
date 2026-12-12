//! EasyDDL's Java-compatible local inbox and sidecar files.
//!
//! The process holding the desktop instance lock owns migrations and serializes
//! commits. Publish a changed snapshot to the rest of the application only
//! after its synchronous write succeeds.
mod files;
mod inbox;
mod legacy;
mod paths;
mod properties;
mod records;

pub use easyddl_domain::Fields;
pub use files::atomic_write;
pub use inbox::{load, load_with_recovery, save, save_recovered, Loaded, Recovery, INBOX_FILE};
pub use paths::data_directory;
pub use properties::{encode_properties, parse_properties, read_properties, write_properties};
