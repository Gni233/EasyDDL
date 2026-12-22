//! Native desktop deadline card. Keep one instance on the Win32 UI thread, also
//! while the main window is closed. Call update on agenda or clock changes and
//! drain poll_event after DispatchMessageW. Dropping it never exits the app or
//! changes the user's saved visibility preference.
#![deny(unsafe_op_in_unsafe_fn)]

mod input;
mod placement;
mod render;
mod settings;
#[cfg(test)]
mod tests;
mod view;
mod window;

pub use easyddl_reminders::CardRow;
pub use view::{Theme, TITLE};

use input::{CLOSE, OWNER, PAINT, PLACE, SAVE};
use placement::{Anchor, PerMonitor, Point, Screens};
use settings::Settings;
use std::path::{Path, PathBuf};
use view::{Layout, View, LIMIT};
use window::Window;

/// The navigation target is a snapshot. Resolve its evidence against the live
/// inbox before showing details or opening an eligible submission link.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum CardEvent {
    OpenAgenda,
    Summary(CardRow),
    Submission(CardRow),
    Changed,
}

pub struct DesktopCard {
    path: PathBuf,
    settings: Settings,
    agenda_hwnd: isize,
    view: View,
    window: Option<Window>,
    attached: bool,
    changed: bool,
    preference_problem: String,
    window_problem: String,
}

impl DesktopCard {
    /// A zero agenda handle uses the primary monitor for new cards.
    /// Creation is deferred to the first update so no placeholder flashes.
    pub fn new(directory: &Path, agenda_hwnd: isize) -> Self {
        let path = directory.join(settings::FILE);
        let (settings, problem) = match Settings::read(&path) {
            Ok(settings) => (settings, String::new()),
            Err(problem) => (Settings::default(), problem),
        };
        Self {
            path,
            settings,
            agenda_hwnd,
            view: View::default(),
            window: None,
            attached: false,
            changed: false,
            preference_problem: problem,
            window_problem: String::new(),
        }
    }

    pub fn enabled(&self) -> bool {
        self.settings.enabled
    }
    pub fn pin(&self) -> bool {
        self.settings.pin
    }
    pub fn hwnd(&self) -> isize {
        self.window.as_ref().map_or(0, |w| w.hwnd() as isize)
    }
    pub fn set_agenda_hwnd(&mut self, hwnd: isize) {
        self.agenda_hwnd = hwnd;
    }

    pub fn message(&self) -> String {
        if !self.window_problem.is_empty() {
            return self.window_problem.clone();
        }
        if !self.preference_problem.is_empty() {
            return self.preference_problem.clone();
        }
        if !self.enabled() || !self.pin() {
            return String::new();
        }
        if self.attached {
            "已关联 Windows 桌面"
        } else {
            "当前桌面无法固定，卡片可继续使用"
        }
        .into()
    }

    pub fn recommendation_due(&self) -> bool {
        self.settings.recommendation_due()
    }

    /// Record before displaying the one-time offer. Declining or manually
    /// disabling the card is durable, including across application upgrades.
    pub fn claim_recommendation(
        &mut self,
        first_run: bool,
        agenda_visible: bool,
    ) -> Result<bool, String> {
        if first_run || !agenda_visible || !self.recommendation_due() || self.view.rows.is_empty() {
            return Ok(false);
        }
        let mut next = self.settings.clone();
        next.recommended = true;
        self.save(next, false)?;
        Ok(true)
    }

    pub fn decline_recommendation(&mut self) -> Result<(), String> {
        let mut next = self.settings.clone();
        next.recommended = true;
        next.dismissed = true;
        self.save(next, true)
    }

    /// A failed preference write must not leave an unclosable card behind.
    pub fn set_enabled(&mut self, enabled: bool) -> Result<(), String> {
        if enabled == self.enabled() {
            return if enabled && self.hwnd() == 0 {
                self.refresh(true)
            } else {
                Ok(())
            };
        }
        let mut next = self.settings.clone();
        next.enabled = enabled;
        next.recommended = true;
        next.dismissed |= !enabled;
        let mut result = self.save(next, true);
        if result.is_err() {
            self.preference_problem = if enabled {
                "卡片仅本次显示，无法保存设置"
            } else {
                "卡片已关闭，但未能保存。下次启动时可能再次显示。"
            }
            .into();
            result = Err(self.preference_problem.clone());
        }
        if enabled {
            self.refresh(true)?;
        } else {
            self.window = None;
            self.attached = false;
            self.window_problem.clear();
        }
        result
    }

    pub fn set_pin(&mut self, pin: bool) -> Result<(), String> {
        if self.pin() == pin {
            return Ok(());
        }
        let mut next = self.settings.clone();
        next.pin = pin;
        self.save(next, false)?;
        if self.enabled() && self.hwnd() == 0 {
            return self.refresh(true);
        }
        let _dpi = PerMonitor::enter();
        let result = self.attach();
        self.record_display(result)
    }

    pub fn focus(&mut self) -> Result<(), String> {
        if !self.enabled() {
            return Err("桌面卡片尚未开启".into());
        }
        if self.hwnd() == 0 {
            self.refresh(true)?;
        }
        let window = self.window.as_ref().ok_or("桌面卡片暂不可用")?;
        window.focus()
    }

    /// Supply the same projection used for reminders, including while disabled
    /// if the agenda is checking whether to offer the card for the first time.
    pub fn update(
        &mut self,
        rows: &[CardRow],
        countdown: &str,
        theme: Theme,
    ) -> Result<(), String> {
        let rows = &rows[..rows.len().min(LIMIT)];
        let countdown = if rows.is_empty() { "" } else { countdown };
        let different = self.view.rows.as_ref() != rows;
        let resize = self.view.rows.len() != rows.len();
        let changed = different || self.view.countdown != countdown || self.view.theme != theme;
        if different {
            self.view.rows = rows.into();
        }
        if self.view.countdown != countdown {
            countdown.clone_into(&mut self.view.countdown);
        }
        self.view.theme = theme;
        if self.enabled() && (changed || self.hwnd() == 0 || !self.window_problem.is_empty()) {
            self.refresh(resize || !self.window_problem.is_empty())?;
        }
        Ok(())
    }

    /// Import the final physical position of a pre-migration resident window.
    pub fn resume_position(&mut self, x: i32, y: i32) -> Result<(), String> {
        if !self.enabled() || self.pin() {
            return Ok(());
        }
        let _dpi = PerMonitor::enter();
        let screens = Screens::current(self.agenda_hwnd)?;
        let height = Layout::height_dip(self.view.rows.len());
        if let Some(anchor) = screens.resume(Point { x, y }, height) {
            let saved = self.remember(anchor);
            self.refresh(true)?;
            saved?;
        }
        Ok(())
    }

    /// Drain this after dispatch, even when the main window is hidden. Settings
    /// writes, desktop attachment and rendering run outside native callbacks.
    pub fn poll_event(&mut self) -> Option<CardEvent> {
        if let Some(window) = &self.window {
            if let Some(event) = window.input.pop() {
                return Some(event);
            }
            let pending = window.input.pending.replace(0);
            if pending & CLOSE != 0 {
                let _ = self.set_enabled(false);
            } else if self.hwnd() == 0 {
                let _ = self.refresh(true);
                self.changed = true;
            } else if pending != 0 {
                let _dpi = PerMonitor::enter();
                if pending & SAVE != 0 {
                    let _ = self.save_position();
                }
                if pending & (PLACE | PAINT) != 0 {
                    let _ = self.refresh(pending & PLACE != 0);
                }
                if pending & OWNER != 0
                    && (self.pin() || self.window.as_ref().is_some_and(Window::watching))
                {
                    if let Err(problem) = self.attach() {
                        let _ = self.record_display(Err(problem));
                    }
                }
            }
        }
        std::mem::take(&mut self.changed).then_some(CardEvent::Changed)
    }

    fn save(&mut self, next: Settings, keep_if_failed: bool) -> Result<(), String> {
        let result = next.save(&self.path);
        if result.is_ok() || keep_if_failed {
            self.settings = next;
        }
        self.preference_problem = result.as_ref().err().cloned().unwrap_or_default();
        self.changed = true;
        result
    }

    fn remember(&mut self, anchor: Anchor) -> Result<(), String> {
        if self.settings.anchor.as_ref() == Some(&anchor) {
            return Ok(());
        }
        let mut next = self.settings.clone();
        next.anchor = Some(anchor);
        self.save(next, true)
    }

    fn save_position(&mut self) -> Result<(), String> {
        if let Some(card) = self
            .window
            .as_ref()
            .and_then(|window| window.input.bounds())
        {
            let screens = Screens::current(self.agenda_hwnd)?;
            self.remember(screens.capture(card))?;
        }
        Ok(())
    }

    fn placement(&self) -> Result<(Layout, Point), String> {
        let count = self.view.rows.len();
        if let Some(placement) = self.window.as_ref().and_then(|w| w.drag_placement(count)) {
            return Ok(placement);
        }
        let screens = Screens::current(self.agenda_hwnd)?;
        let anchor = self.settings.anchor.as_ref();
        let monitor = screens.target(anchor);
        let layout = Layout::new(monitor.scale, count);
        let point = monitor.place(anchor, layout.width(), layout.height());
        Ok((layout, point))
    }

    fn record_display(&mut self, result: Result<(), String>) -> Result<(), String> {
        let problem = result.as_ref().err().cloned().unwrap_or_default();
        self.changed |= problem != self.window_problem;
        self.window_problem = problem;
        result
    }

    fn refresh(&mut self, place: bool) -> Result<(), String> {
        let _dpi = PerMonitor::enter();
        let result = self.redraw(place);
        self.record_display(result)
    }

    fn redraw(&mut self, place: bool) -> Result<(), String> {
        if self.hwnd() == 0 {
            self.window = None;
            self.attached = false;
            let (layout, point) = self.placement()?;
            self.window = Some(Window::new(&self.view, layout, point)?);
            if self.pin() {
                self.attach()?;
            }
            return Ok(());
        }
        let resize = self
            .window
            .as_ref()
            .is_some_and(|w| w.input.layout.get().count != self.view.rows.len());
        let placement = if place || resize {
            Some(self.placement()?)
        } else {
            None
        };
        if let Some(window) = &mut self.window {
            let layout = placement.map_or_else(|| window.input.layout.get(), |(layout, _)| layout);
            window.configure(&self.view, layout)?;
            window.paint(&self.view, placement.map(|(_, p)| p))?;
        }
        Ok(())
    }

    fn attach(&mut self) -> Result<(), String> {
        let pin = self.pin();
        let Some(window) = &mut self.window else {
            return Ok(());
        };
        if window.input.dragging() {
            return Ok(());
        }
        let status = window.owner(pin);
        self.changed |= self.attached != (status == 1);
        self.attached = status == 1;
        if status == 2 {
            // Failed restoration can also leave a valid but unusable HWND.
            // Rebuild once as a standalone card, retry only on the next tick.
            self.window = None;
            let (layout, point) = self.placement()?;
            let mut replacement = Window::new(&self.view, layout, point)?;
            replacement.watch_owner(pin);
            self.window = Some(replacement);
            self.changed = true;
        }
        Ok(())
    }
}
