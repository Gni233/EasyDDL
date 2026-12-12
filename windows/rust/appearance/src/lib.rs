//! Native presentation preferences and first-run decisions. The host supplies
//! Windows settings, draws the views and owns the user's confirmation.
#![forbid(unsafe_code)]

mod agent;
mod interface;
pub mod metrics;
mod onboarding;
mod palette;
mod preferences;
pub mod spotlight;

pub use agent::{
    context, parameters, propose, requested, requests_hidden_timeline, Change, DESCRIPTION, TOOL,
};
pub use easyddl_domain::DeadlineStatus;
pub use interface::{Block, InterfaceStyle, MIN_TEXT};
pub use onboarding::{Evidence, Onboarding, Step, Summary};
pub use palette::{blend, contrast, ensure_readable, hex, CustomAppearance, Palette, DARK, LIGHT};
pub use preferences::{DesktopAppearance, Theme};

#[cfg(test)]
mod tests;
