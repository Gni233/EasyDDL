//! Native window lifetime, presentation and geometry. Control owns the
//! HWND and its font. Callbacks share only the field state.

use super::display::{Font, FontKey, Palette};
use super::input::edit_proc;
use super::*;
use windows_sys::Win32::Graphics::Gdi::*;

#[derive(Clone, Copy, PartialEq, Eq)]
struct Position {
    x: i32,
    y: i32,
    width: i32,
    height: i32,
    clip: (i32, i32, i32, i32),
}

impl Position {
    fn hidden(&self) -> bool {
        let (left, top, right, bottom) = self.clip;
        right <= left || bottom <= top
    }

    fn new(scale: f32, rect: Bounds, clip: Bounds, line: Option<i32>) -> Self {
        let px = |v: f32| (v * scale).round() as i32;
        let x = px(rect.0);
        let mut y = px(rect.1);
        let width = px(rect.0 + rect.2).saturating_sub(x).max(0);
        let mut height = px(rect.1 + rect.3).saturating_sub(y).max(0);
        if let Some(line) = line {
            // Single-line EDIT aligns to the top and ignores EM_SETRECT.
            y = y.saturating_add((height - line).max(0) / 2);
            height = height.min(line);
        }
        let dx = |v| px(v).saturating_sub(x).clamp(0, width);
        let dy = |v| px(v).saturating_sub(y).clamp(0, height);
        Self {
            x,
            y,
            width,
            height,
            clip: (
                dx(clip.0),
                dy(clip.1),
                dx(clip.0 + clip.2),
                dy(clip.1 + clip.3),
            ),
        }
    }

    fn apply(self, hwnd: HWND, old: Option<Self>) -> Result<(), String> {
        let (left, top, right, bottom) = self.clip;
        unsafe {
            if self.hidden() {
                ShowWindow(hwnd, SW_HIDE);
                return Ok(());
            }
            if SetWindowPos(
                hwnd,
                null_mut(),
                self.x,
                self.y,
                self.width,
                self.height,
                SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOOWNERZORDER,
            ) == 0
            {
                return Err("无法定位输入框。".into());
            }
            if old.map(|p| p.clip) != Some(self.clip) {
                let region = CreateRectRgn(left, top, right, bottom);
                if region.is_null() || SetWindowRgn(hwnd, region, 1) == 0 {
                    if !region.is_null() {
                        DeleteObject(region);
                    }
                    ShowWindow(hwnd, SW_HIDE);
                    return Err("无法设置输入框可见范围。".into());
                }
            }
            if IsWindowVisible(hwnd) == 0 {
                ShowWindow(hwnd, SW_SHOWNA);
            }
        }
        Ok(())
    }
}

pub(super) struct Control {
    pub(super) field: Rc<Field>,
    pub(super) image: RefCell<Option<Rc<FieldImage>>>,
    last_position: Option<Position>,
    last_options: Option<(bool, bool, usize)>,
    hint: String,
    label: String,
    font: Option<Font>,
}

impl Control {
    pub(super) fn new(
        parent: HWND,
        edit: &Edit,
        queue: Rc<Queue>,
        services: Rc<Services>,
    ) -> Result<Self, String> {
        let style = if edit.kind.multiline() {
            WS_VSCROLL | (ES_AUTOVSCROLL | ES_MULTILINE | ES_WANTRETURN) as u32
        } else if edit.kind == Kind::Password {
            (ES_AUTOHSCROLL | ES_PASSWORD) as u32
        } else {
            ES_AUTOHSCROLL as u32
        };
        let hwnd = unsafe {
            CreateWindowExW(
                0,
                w!("EDIT"),
                null(),
                WS_CHILD | WS_TABSTOP | style,
                0,
                0,
                0,
                0,
                parent,
                edit.id as usize as HMENU,
                null_mut(),
                null(),
            )
        };
        if hwnd.is_null() {
            return Err("无法创建输入框。".into());
        }
        // Reusing an ID for another control must never carry over a queued
        // value or action, especially when replacing a password field.
        queue
            .events
            .borrow_mut()
            .retain(|event| event.field_id() != edit.id);
        let field = Rc::new(Field {
            id: edit.id,
            hwnd: Cell::new(hwnd),
            kind: edit.kind,
            queue,
            committed: RefCell::new(String::new()),
            composing: Cell::new(false),
            high_surrogate: Cell::new(None),
            setting: Cell::new(false),
            writable: Cell::new(true),
            palette: Cell::default(),
            reflow: Cell::new(true),
            services,
            hint: RefCell::default(),
            drops: transfer::Drops::default(),
        });
        unsafe {
            if SetWindowSubclass(hwnd, Some(edit_proc), 1, 0) == 0 {
                DestroyWindow(hwnd);
                return Err("无法初始化输入框。".into());
            }
            FIELDS.with(|fields| fields.borrow_mut().insert(hwnd, field.clone()));
            field.register_drop();
            if edit.kind == Kind::Password {
                SendMessageW(hwnd, EM_SETPASSWORDCHAR, '●' as usize, 0);
            } else if edit.kind.multiline() {
                ShowScrollBar(hwnd, SB_VERT, 0);
                SendMessageW(
                    hwnd,
                    EM_SETEXTENDEDSTYLE,
                    ES_EX_CONVERT_EOL_ON_PASTE as usize,
                    ES_EX_CONVERT_EOL_ON_PASTE as isize,
                );
            }
        }
        Ok(Self {
            field,
            last_position: None,
            image: RefCell::new(None),
            last_options: None,
            hint: String::new(),
            label: String::new(),
            font: None,
        })
    }

    pub(super) fn update(&mut self, scale: f32, edit: &Edit) -> Result<(), String> {
        let hwnd = self.field.hwnd.get();
        if edit.clip.2 > 0. || self.field.committed.borrow().as_str() != edit.text {
            self.image.get_mut().take();
        }
        if self.hint != edit.hint || self.label != edit.label {
            self.hint.clone_from(&edit.hint);
            self.label.clone_from(&edit.label);
            self.field.hint.replace(edit.hint.encode_utf16().collect());
            self.field.services.annotate(hwnd, &edit.label, &edit.hint);
            unsafe {
                InvalidateRect(hwnd, null(), 1);
            }
        }
        let options = (edit.disabled, edit.read_only, edit.limit);
        if self.last_options != Some(options) {
            self.field.writable.set(!edit.disabled && !edit.read_only);
            let limit = if edit.limit == 0 {
                8_388_608
            } else {
                edit.limit.min(i32::MAX as usize - 1)
            };
            unsafe {
                EnableWindow(hwnd, (!edit.disabled).into());
                SendMessageW(hwnd, EM_SETREADONLY, edit.read_only.into(), 0);
                SendMessageW(hwnd, EM_LIMITTEXT, limit, 0);
            }
            self.last_options = Some(options);
        }
        let palette = Palette::new(edit);
        let before = self.field.palette.replace(palette);
        if self.last_position.is_none() || before.dark() != palette.dark() {
            unsafe {
                SetWindowTheme(
                    hwnd,
                    if palette.dark() {
                        w!("DarkMode_Explorer")
                    } else {
                        w!("Explorer")
                    },
                    null(),
                );
            }
        }
        if before != palette {
            unsafe {
                InvalidateRect(hwnd, null(), 1);
            }
        }
        let key = FontKey::new(scale, edit);
        if self.font.as_ref().map(|f| f.key) != Some(key) {
            self.font = Some(Font::install(hwnd, key)?);
            self.field.reflow.set(true);
        }
        self.field.set_text(&edit.text)?;
        let line = if edit.kind.multiline() {
            None
        } else {
            self.font.as_ref().map(|f| f.height)
        };
        let position = Position::new(scale, edit.rect, edit.clip, line);
        if self.last_position != Some(position) {
            position.apply(hwnd, self.last_position)?;
            if self.last_position.is_none_or(|old| {
                old.hidden() || old.width != position.width || old.height != position.height
            }) {
                self.field.reflow.set(true);
            }
            self.last_position = Some(position);
        }
        self.reflow();
        Ok(())
    }

    /// Keep the full input width while the content fits. Do this outside
    /// EN_CHANGE because a scroll bar transition synchronously sends WM_SIZE.
    pub(super) fn reflow(&self) {
        if !self.field.kind.multiline()
            || self.field.composing.get()
            || !self.field.reflow.replace(false)
        {
            return;
        }
        let hwnd = self.field.hwnd.get();
        let Some(font) = self.font.as_ref() else {
            return;
        };
        unsafe {
            let mut rect = RECT::default();
            if GetClientRect(hwnd, &mut rect) == 0 || rect.bottom == 0 {
                return;
            }
            let page = (rect.bottom / font.height).max(1);
            let needed = SendMessageW(hwnd, EM_GETLINECOUNT, 0, 0) > page as isize;
            let visible = GetWindowLongW(hwnd, GWL_STYLE) as u32 & WS_VSCROLL != 0;
            if needed != visible {
                ShowScrollBar(hwnd, SB_VERT, needed.into());
                GetClientRect(hwnd, &mut rect);
            }
            // Keep the last line legible instead of drawing a strip of glyphs.
            rect.bottom = rect.bottom.min(page * font.height);
            let mut current = RECT::default();
            SendMessageW(hwnd, EM_GETRECT, 0, (&mut current as *mut RECT) as isize);
            if current.right != rect.right || current.bottom != rect.bottom {
                SendMessageW(hwnd, EM_SETRECTNP, 0, (&rect as *const RECT) as isize);
                InvalidateRect(hwnd, null(), 1);
            }
        }
    }
}

impl Drop for Control {
    fn drop(&mut self) {
        let hwnd = self.field.hwnd.get();
        if !hwnd.is_null() {
            unsafe {
                DestroyWindow(hwnd);
            }
        }
    }
}

/// EDIT sees CRLF. The model generally stores LF, but restored drafts can
/// contain either form. Compare logical text to avoid false IME commits and
/// losing the undo buffer when equivalent model snapshots arrive.
pub(super) fn units(text: &str, multi: bool) -> impl Iterator<Item = u16> + '_ {
    let mut cr = false;
    text.encode_utf16().filter_map(move |unit| {
        let next = match unit {
            0 => Some(0xfffd),
            10 if cr => None,
            10 | 13 if multi => Some(10),
            10 | 13 => Some(32),
            _ => Some(unit),
        };
        cr = unit == 13;
        next
    })
}

pub(super) fn native_text(text: &str, multi: bool) -> Vec<u16> {
    let mut result = Vec::with_capacity(text.len().saturating_add(1));
    for unit in units(text, multi) {
        if unit == 10 {
            result.push(13);
        }
        result.push(unit);
    }
    result.push(0);
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_mixed_line_endings_without_dropping_blank_lines() {
        let text = "甲\r\n\r乙\n🌊\0丙";
        assert_eq!(
            String::from_utf16(&native_text(text, true)).unwrap(),
            "甲\r\n\r\n乙\r\n🌊�丙\0"
        );
        assert_eq!(
            String::from_utf16(&native_text(text, false)).unwrap(),
            "甲  乙 🌊�丙\0"
        );
    }

    #[test]
    fn clipping_uses_rounded_edges_and_preserves_vertical_center() {
        let pos = Position::new(1.25, (-3.2, 10., 200., 30.), (5., 15., 115., 17.), Some(26));
        assert_eq!((pos.x, pos.y, pos.width, pos.height), (-4, 18, 250, 26));
        assert_eq!(pos.clip, (10, 1, 154, 22));
        assert!(!pos.hidden());
        assert!(Position::new(1., (0., 0., 100., 80.), (101., 10., 30., 20.), None).hidden());
    }
}
