//! Freeze the client area of one owned EDIT while its HWND is behind a modal.
//! This preserves the real GDI line breaks, selection and scroll position.
use super::*;
use windows_sys::Win32::Graphics::Gdi::*;

pub struct FieldImage {
    pub x: i32,
    pub y: i32,
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

impl Edits {
    /// Only the control with the matching identity and committed text can be
    /// copied. Never select a screen DC or send WM_PRINTCLIENT to a password.
    pub fn cover(&self, spec: &Edit) -> Option<Rc<FieldImage>> {
        let control = self.controls.get(&spec.id)?;
        let field = &control.field;
        if field.kind != spec.kind
            || spec.kind == Kind::Password
            || field.composing.get()
            || field.committed.borrow().as_str() != spec.text
        {
            return None;
        }
        let hwnd = field.hwnd.get();
        if hwnd.is_null() {
            return None;
        }
        if let Some(image) = control.image.borrow().as_ref() {
            return Some(Rc::clone(image));
        }
        // FIELDS retires the handle on WM_NCDESTROY. HWND reuse must not
        // expose another edit to the renderer.
        if !lookup(hwnd).is_some_and(|v| Rc::ptr_eq(&v, field)) {
            return None;
        }
        let image = Rc::new(unsafe { capture(hwnd, self.parent) }?);
        control.image.replace(Some(Rc::clone(&image)));
        Some(image)
    }
}

unsafe fn capture(hwnd: HWND, parent: HWND) -> Option<FieldImage> {
    let mut bounds = RECT::default();
    if IsWindowVisible(hwnd) == 0 || GetClientRect(hwnd, &mut bounds) == 0 {
        return None;
    }
    let (width, height) = (bounds.right, bounds.bottom);
    if width < 1 || height < 1 || i64::from(width) * i64::from(height) > 3_145_728 {
        return None;
    }
    let mut origin = POINT::default();
    MapWindowPoints(hwnd, parent, &mut origin, 1);
    let info = BITMAPINFO {
        bmiHeader: BITMAPINFOHEADER {
            biSize: size_of::<BITMAPINFOHEADER>() as u32,
            biWidth: width,
            biHeight: -height,
            biPlanes: 1,
            biBitCount: 32,
            biCompression: BI_RGB,
            ..Default::default()
        },
        ..Default::default()
    };
    let dc = CreateCompatibleDC(null_mut());
    if dc.is_null() {
        return None;
    }
    let mut bits = null_mut();
    let bitmap = CreateDIBSection(dc, &info, DIB_RGB_COLORS, &mut bits, null_mut(), 0);
    let old = if bitmap.is_null() || bits.is_null() {
        null_mut()
    } else {
        SelectObject(dc, bitmap)
    };
    let image = if old.is_null() {
        None
    } else {
        let len = width as usize * height as usize * 4;
        std::ptr::write_bytes(bits.cast::<u8>(), 0, len);
        SendMessageW(
            hwnd,
            WM_PRINTCLIENT,
            dc as usize,
            (PRF_CLIENT | PRF_ERASEBKGND) as isize,
        );
        GdiFlush();
        let mut pixels = std::slice::from_raw_parts(bits.cast::<u8>(), len).to_vec();
        SelectObject(dc, old);
        for alpha in pixels.iter_mut().skip(3).step_by(4) {
            *alpha = 255;
        }
        Some(FieldImage {
            x: origin.x,
            y: origin.y,
            width: width as u32,
            height: height as u32,
            pixels,
        })
    };
    if !bitmap.is_null() {
        DeleteObject(bitmap);
    }
    DeleteDC(dc);
    image
}
