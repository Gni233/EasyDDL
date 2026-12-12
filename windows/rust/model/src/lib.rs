//! Desktop Chat Completions transport and model settings.
//!
//! Blocking calls belong on a worker. Clones share the HTTP pool. A new client
//! does not contact a provider, load a credential or touch the inbox.
macro_rules! pattern {
    ($literal:literal) => {{
        static RE: std::sync::LazyLock<regex::Regex> =
            std::sync::LazyLock::new(|| regex::Regex::new($literal).expect("static model pattern"));
        &*RE
    }};
}

mod agenda;
mod applications;
mod config;
mod guidance;
mod intake;
mod planner;
mod prompt;
mod protocol;
mod scope;
mod tasks;
mod transport;
mod usage;
mod wire;

use std::{
    path::{Path, PathBuf},
    sync::{Arc, OnceLock},
};

pub use applications::AppRequest;
pub use config::{endpoint, models_endpoint, Configuration, DEFAULT_MODEL};
pub use planner::{instruction_plan_or_local_with, instruction_plan_with};
pub use prompt::{apply_to_structured_request, AgentEffort, Tone, DEFAULT_PROMPT};
pub use protocol::{json_request, model_ids, object, test_request};
pub use scope::scope_with;
pub use tasks::SearchTerms;
pub use transport::{http_error, TransportError};
pub use usage::{requests_report, Snapshot, Summary, Tokens};

#[derive(Clone)]
pub struct DesktopModel {
    directory: PathBuf,
    client: Arc<OnceLock<ureq::Agent>>,
}

impl DesktopModel {
    pub fn new(directory: impl AsRef<Path>) -> Self {
        Self {
            directory: directory.as_ref().to_owned(),
            client: Arc::default(),
        }
    }

    pub fn directory(&self) -> &Path {
        &self.directory
    }
}

#[cfg(test)]
mod tests;
