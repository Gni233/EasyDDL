//! Native Windows services shared by the desktop program and its bridge process.
//! Notification access is confined to explicit bridge commands.

mod appearance;
mod catalog;
mod cli;
mod desktop;
mod notifications;
mod protected;

pub use appearance::{
    animations_enabled, has_package, high_contrast, style_caption, system_uses_dark_apps,
};
pub use catalog::installed_apps;
pub use cli::run;
pub use desktop::desktop_owner;
pub use protected::{
    protect, read_draft, read_key, read_protected_text, unprotect, write_draft, write_key,
    write_protected,
};

use windows::Win32::System::WinRT::{RoInitialize, RoUninitialize, RO_INIT_SINGLETHREADED};

// The WinRT notification listener and shell enumeration both use an STA.
// Keep the matching uninitialization on the same thread.
struct Apartment(std::marker::PhantomData<*mut ()>);

impl Apartment {
    fn start() -> windows::core::Result<Self> {
        unsafe { RoInitialize(RO_INIT_SINGLETHREADED)? };
        Ok(Self(std::marker::PhantomData))
    }
}

impl Drop for Apartment {
    fn drop(&mut self) {
        unsafe { RoUninitialize() };
    }
}
