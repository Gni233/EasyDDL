//! Monitor-relative coordinates survive taskbar, resolution and scaling changes.
//! Keep the Java ordinal as well as the Win32 name. Falling back to another
//! display must not overwrite the saved location of a disconnected monitor.

use std::{
    mem::size_of,
    ptr::{null, null_mut},
};
use windows_sys::Win32::{
    Foundation::{HWND, LPARAM, RECT},
    Graphics::Gdi::*,
    UI::{HiDpi::*, WindowsAndMessaging::MONITORINFOF_PRIMARY},
};

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Point {
    pub x: i32,
    pub y: i32,
}

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Bounds {
    pub x: i32,
    pub y: i32,
    pub w: i32,
    pub h: i32,
}

impl Bounds {
    pub fn new(x: i32, y: i32, w: i32, h: i32) -> Self {
        Self { x, y, w, h }
    }

    pub fn origin(self) -> Point {
        Point {
            x: self.x,
            y: self.y,
        }
    }

    pub fn contains(self, p: Point) -> bool {
        (self.x..self.x + self.w).contains(&p.x) && (self.y..self.y + self.h).contains(&p.y)
    }

    fn distance(self, x: f64, y: f64) -> f64 {
        let dx = x - x.clamp(self.x as f64, (self.x + self.w) as f64);
        let dy = y - y.clamp(self.y as f64, (self.y + self.h) as f64);
        dx * dx + dy * dy
    }
}

impl From<RECT> for Bounds {
    fn from(r: RECT) -> Self {
        Self::new(r.left, r.top, r.right - r.left, r.bottom - r.top)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Scale(u32);

impl Scale {
    pub fn new(dpi: u32) -> Self {
        // Bound the backing bitmap even when a display driver returns bad data.
        Self(if (72..=768).contains(&dpi) { dpi } else { 96 })
    }

    pub fn px(self, dip: i32) -> i32 {
        (dip * self.0 as i32 + 48) / 96
    }

    pub fn factor(self) -> f32 {
        self.0 as f32 / 96.0
    }
}

/// Windows changes a thread's context to that of the target window while
/// dispatching. Keep calls made by the host outside DispatchMessage consistent.
pub(crate) struct PerMonitor(DPI_AWARENESS_CONTEXT);

impl PerMonitor {
    pub fn enter() -> Self {
        Self(unsafe { SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2) })
    }
}

impl Drop for PerMonitor {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe {
                SetThreadDpiAwarenessContext(self.0);
            }
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub(crate) struct Anchor {
    pub screen: String,
    pub device: String,
    pub x: f64,
    pub y: f64,
}

#[derive(Debug, Clone)]
pub(crate) struct Screen {
    legacy_id: String,
    device: String,
    area: Bounds,
    monitor: Bounds,
    preferred: bool,
    primary: bool,
    pub scale: Scale,
}

pub(crate) struct Screens(Vec<Screen>);

impl Screens {
    pub fn current(agenda_hwnd: isize) -> Result<Self, String> {
        let preferred = unsafe { MonitorFromWindow(agenda_hwnd as HWND, MONITOR_DEFAULTTOPRIMARY) };
        let mut collection = Collection {
            preferred,
            screens: vec![],
        };
        let ok = unsafe {
            EnumDisplayMonitors(
                null_mut(),
                null(),
                Some(collect),
                (&mut collection as *mut Collection) as LPARAM,
            )
        };
        if ok == 0 || collection.screens.is_empty() {
            return Err("无法读取桌面显示器信息".into());
        }
        collection.screens.sort_by_key(|screen| !screen.primary);
        for (index, screen) in collection.screens.iter_mut().enumerate() {
            screen.legacy_id = format!(r"\Display{index}");
        }
        Ok(Self(collection.screens))
    }

    pub fn target(&self, anchor: Option<&Anchor>) -> &Screen {
        let saved = anchor.and_then(|anchor| {
            self.0.iter().find(|screen| {
                if !anchor.device.is_empty() {
                    screen.device.eq_ignore_ascii_case(&anchor.device)
                } else {
                    screen.legacy_id.eq_ignore_ascii_case(&anchor.screen)
                        || screen.device.eq_ignore_ascii_case(&anchor.screen)
                }
            })
        });
        // Construction rejects an empty monitor list.
        saved
            .or_else(|| self.0.iter().find(|s| s.preferred))
            .unwrap_or(&self.0[0])
    }

    pub fn capture(&self, card: Bounds) -> Anchor {
        let center = (
            card.x as f64 + card.w as f64 / 2.,
            card.y as f64 + card.h as f64 / 2.,
        );
        let distance = |s: &Screen| s.area.distance(center.0, center.1);
        let screen = self
            .0
            .iter()
            .min_by(|a, b| distance(a).total_cmp(&distance(b)))
            .unwrap_or(&self.0[0]);
        screen.capture(card)
    }

    pub fn resume(&self, point: Point, height: i32) -> Option<Anchor> {
        self.0.iter().find_map(|screen| {
            let w = screen.scale.px(crate::view::WIDTH);
            let h = screen.scale.px(height);
            let center = Point {
                x: point.x.saturating_add(w / 2),
                y: point.y.saturating_add(h / 2),
            };
            screen
                .monitor
                .contains(center)
                .then(|| screen.capture(Bounds::new(point.x, point.y, w, h)))
        })
    }
}

impl Screen {
    pub fn place(&self, anchor: Option<&Anchor>, w: i32, h: i32) -> Point {
        let width = (self.area.w - w).max(0);
        let height = (self.area.h - h).max(0);
        let offset = self.scale.px(24);
        let (x, y) = match anchor {
            None => ((width - offset).max(0), offset.min(height)),
            Some(a) => (
                (width as f64 * a.x).round() as i32,
                (height as f64 * a.y).round() as i32,
            ),
        };
        Point {
            x: self.area.x + x,
            y: self.area.y + y,
        }
    }

    fn capture(&self, card: Bounds) -> Anchor {
        fn ratio(offset: i32, available: i32) -> f64 {
            if available > 0 {
                (offset as f64 / available as f64).clamp(0., 1.)
            } else {
                0.
            }
        }
        Anchor {
            screen: self.legacy_id.clone(),
            device: self.device.clone(),
            x: ratio(card.x - self.area.x, self.area.w - card.w),
            y: ratio(card.y - self.area.y, self.area.h - card.h),
        }
    }
}

struct Collection {
    preferred: HMONITOR,
    screens: Vec<Screen>,
}

unsafe extern "system" fn collect(monitor: HMONITOR, _: HDC, _: *mut RECT, data: LPARAM) -> i32 {
    // EnumDisplayMonitors calls this synchronously with the stack-owned list.
    let collection = unsafe { &mut *(data as *mut Collection) };
    let mut info = MONITORINFOEXW::default();
    info.monitorInfo.cbSize = size_of::<MONITORINFOEXW>() as u32;
    if unsafe { GetMonitorInfoW(monitor, &mut info.monitorInfo) } == 0 {
        return 1;
    }
    let area = Bounds::from(info.monitorInfo.rcWork);
    if area.w <= 0 || area.h <= 0 {
        return 1;
    }
    let name_len = info
        .szDevice
        .iter()
        .position(|n| *n == 0)
        .unwrap_or(info.szDevice.len());
    let (mut dpi, mut vertical) = (0, 0);
    if unsafe { GetDpiForMonitor(monitor, MDT_EFFECTIVE_DPI, &mut dpi, &mut vertical) } < 0 {
        dpi = unsafe { GetDpiForSystem() };
    }
    collection.screens.push(Screen {
        area,
        monitor: info.monitorInfo.rcMonitor.into(),
        legacy_id: String::new(),
        device: String::from_utf16_lossy(&info.szDevice[..name_len]),
        preferred: monitor == collection.preferred,
        primary: info.monitorInfo.dwFlags & MONITORINFOF_PRIMARY != 0,
        scale: Scale::new(dpi),
    });
    1
}

#[cfg(test)]
mod tests {
    use super::*;

    fn display(index: usize, area: Bounds, dpi: u32) -> Screen {
        Screen {
            legacy_id: format!(r"\Display{index}"),
            device: format!(r"\\.\DISPLAY{}", index + 1),
            area,
            monitor: area,
            preferred: index == 0,
            primary: index == 0,
            scale: Scale::new(dpi),
        }
    }

    #[test]
    fn negative_coordinates_and_detached_displays_keep_their_anchor() {
        let first = display(0, Bounds::new(0, 0, 1440, 860), 96);
        let left = display(1, Bounds::new(-1366, 24, 1366, 736), 96);
        let all = Screens(vec![first.clone(), left]);
        let original = Bounds::new(-912, 309, 314, 162);
        let saved = all.capture(original);
        assert_eq!(saved.screen, r"\Display1");
        let restore = |list: &Screens| list.target(Some(&saved)).place(Some(&saved), 314, 162);
        assert_eq!(restore(&all), original.origin());
        let single = Screens(vec![first.clone()]);
        let fallback = restore(&single);
        assert!(first.area.contains(fallback));
        assert!(fallback.x <= 1126 && fallback.y <= 698);
        assert_eq!(restore(&all), original.origin());
        let moved = display(1, Bounds::new(1440, -220, 1024, 710), 144);
        let changed = restore(&Screens(vec![first, moved.clone()]));
        assert!(moved.area.contains(changed));
        assert!(changed.x + 314 <= 2464 && changed.y + 162 <= 490);
        let edge = all.capture(Bounds::new(-100, 793, 314, 162));
        assert_eq!(
            all.target(Some(&edge)).place(Some(&edge), 314, 162),
            Point { x: 0, y: 698 }
        );
    }

    #[test]
    fn only_valid_physical_positions_migrate_and_offsets_scale() {
        let screens = Screens(vec![display(0, Bounds::new(0, 0, 1920, 1080), 144)]);
        assert_eq!(
            screens.target(None).place(None, 471, 252),
            Point { x: 1413, y: 36 }
        );
        let point = Point { x: 214, y: 79 };
        let anchor = screens.resume(point, 168).unwrap();
        assert_eq!(
            screens.target(Some(&anchor)).place(Some(&anchor), 471, 252),
            point
        );
        assert_eq!(
            screens.resume(
                Point {
                    x: i32::MAX,
                    y: i32::MIN
                },
                168
            ),
            None
        );
        assert_eq!(
            screens.target(None).place(None, 3000, 2000),
            Point::default()
        );
    }
}
