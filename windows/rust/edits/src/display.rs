//! EDIT owns the caret, selection, text, scroll bars and IME. Only the empty
//! hint needs a custom drawing pass. This also keeps it out of copied text.

use super::*;
use windows_sys::Win32::Graphics::Gdi::*;

#[derive(Clone, Copy, Default, PartialEq)]
pub(super) struct Palette {
    pub(super) color: u32,
    muted: u32,
    pub(super) surface: u32,
}

fn bgr(rgb: u32) -> u32 {
    (rgb & 0x00ff00) | ((rgb & 0xff) << 16) | ((rgb >> 16) & 0xff)
}

impl Palette {
    pub(super) fn new(edit: &Edit) -> Self {
        Self {
            color: bgr(if edit.disabled {
                edit.muted
            } else {
                edit.color
            }),
            muted: bgr(edit.muted),
            surface: bgr(edit.surface),
        }
    }

    pub(super) fn dark(self) -> bool {
        let rgb = self.surface;
        299 * (rgb & 255) + 587 * ((rgb >> 8) & 255) + 114 * (rgb >> 16) < 128_000
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) struct FontKey {
    pixels: i32,
    weight: i32,
}

impl FontKey {
    pub(super) fn new(scale: f32, edit: &Edit) -> Self {
        let size = if edit.size > 0.0 { edit.size } else { 14.0 };
        Self {
            pixels: ((size * scale).round() as i32).clamp(1, 4096),
            weight: if edit.weight == 0 {
                400
            } else {
                edit.weight.min(1000) as i32
            },
        }
    }
}

pub(super) struct Font {
    pub(super) key: FontKey,
    handle: HFONT,
    pub(super) height: i32,
}

impl Font {
    pub(super) fn install(hwnd: HWND, key: FontKey) -> Result<Self, String> {
        unsafe {
            let handle = CreateFontW(
                -key.pixels,
                0,
                0,
                0,
                key.weight,
                0,
                0,
                0,
                DEFAULT_CHARSET.into(),
                OUT_DEFAULT_PRECIS.into(),
                CLIP_DEFAULT_PRECIS.into(),
                CLEARTYPE_QUALITY.into(),
                DEFAULT_PITCH.into(),
                w!("Microsoft YaHei UI"),
            );
            if handle.is_null() {
                return Err("无法创建输入字体。".into());
            }
            let dc = GetDC(hwnd);
            let mut metrics = TEXTMETRICW::default();
            if !dc.is_null() {
                let old = SelectObject(dc, handle);
                GetTextMetricsW(dc, &mut metrics);
                SelectObject(dc, old);
                ReleaseDC(hwnd, dc);
            }
            SendMessageW(hwnd, WM_SETFONT, handle as usize, 0);
            // The parent already allocated the desired left and right padding.
            SendMessageW(
                hwnd,
                EM_SETMARGINS,
                (EC_LEFTMARGIN | EC_RIGHTMARGIN) as usize,
                0,
            );
            InvalidateRect(hwnd, null(), 1);
            Ok(Self {
                key,
                handle,
                height: metrics.tmHeight.max(key.pixels),
            })
        }
    }
}

impl Drop for Font {
    fn drop(&mut self) {
        unsafe {
            DeleteObject(self.handle);
        }
    }
}

impl Field {
    pub(super) fn draw_hint(&self, supplied: HDC) {
        let hwnd = self.hwnd.get();
        if hwnd.is_null() || self.composing.get() || self.hint.borrow().is_empty() {
            return;
        }
        unsafe {
            if GetWindowTextLengthW(hwnd) != 0 {
                return;
            }
            let mut rect = RECT::default();
            if GetClientRect(hwnd, &mut rect) == 0 || rect.right <= 0 || rect.bottom <= 0 {
                return;
            }
            let dc = if supplied.is_null() {
                GetDC(hwnd)
            } else {
                supplied
            };
            if dc.is_null() {
                return;
            }
            let saved = SaveDC(dc);
            if saved != 0 {
                let hide = supplied.is_null() && GetFocus() == hwnd && HideCaret(hwnd) != 0;
                let font = SendMessageW(hwnd, WM_GETFONT, 0, 0) as HFONT;
                if !font.is_null() {
                    SelectObject(dc, font);
                }
                let palette = self.palette.get();
                SetBkMode(dc, TRANSPARENT as i32);
                SetTextColor(dc, palette.muted);
                SetDCBrushColor(dc, palette.surface);
                FillRect(dc, &rect, GetStockObject(DC_BRUSH));
                let hint = self.hint.borrow();
                DrawTextW(
                    dc,
                    hint.as_ptr(),
                    hint.len() as i32,
                    &mut rect,
                    DT_NOPREFIX | DT_SINGLELINE | DT_END_ELLIPSIS,
                );
                drop(hint);
                RestoreDC(dc, saved);
                if hide {
                    ShowCaret(hwnd);
                }
            }
            if supplied.is_null() {
                ReleaseDC(hwnd, dc);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn palette_uses_colorref_channel_order() {
        assert_eq!(bgr(0x153571), 0x713515);
        let mut edit = Edit {
            surface: 0x232428,
            color: 0x112233,
            muted: 0x556677,
            ..Edit::default()
        };
        let palette = Palette::new(&edit);
        assert!(palette.dark());
        assert_eq!(palette.color, 0x332211);
        edit.disabled = true;
        edit.surface = 0xf7f7f7;
        let palette = Palette::new(&edit);
        assert!(!palette.dark());
        assert_eq!(palette.color, 0x776655);
    }
}
