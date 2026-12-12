//! Win32 UI Automation for the controls painted directly into the workbench.
//!
//! Create `Access` on the owning UI thread, publish the painted controls in
//! keyboard order after layout, and drain `poll` after dispatching each message.
//! An accessibility client never calls the app's action handlers directly.
//! Native EDIT children keep their own Win32 providers.

mod events;
mod provider;
mod tree;
mod window;

pub use window::Access;

/// Client x, y, width and height in logical pixels at 96 DPI.
pub type Bounds = (f32, f32, f32, f32);

/// State values are the current values shown to the user.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Role {
    #[default]
    Button,
    Link,
    CheckBox(bool),
    Switch(bool),
    Tab(bool),
    ListItem(bool),
    MenuItem,
    /// Read-only text in the accessibility tree, outside the tab stops.
    Text,
}

/// A visible, labelled, owner-drawn element. Clip to the pane before passing
/// it to `sync`. IDs must be stable per action and unique within a frame.
/// Supply the accessible label, never a password or a hidden field value.
#[derive(Clone, Default, PartialEq)]
pub struct Element {
    pub id: u32,
    pub name: String,
    pub rect: Bounds,
    pub role: Role,
    pub disabled: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Event {
    /// Move the app's keyboard focus to this painted control.
    Focus(u32),
    /// Run the same action as a user activation, including normal validation.
    Invoke(u32),
}

#[cfg(test)]
mod tests;
