//! Reuse the application's card surface during idle periods. No screen capture,
//! inbox parsing or editable state here. The Java owner handles all user edits.
use crate::{standby::Action, wide};
use std::{
    mem::size_of,
    ptr::{null, null_mut},
};
use windows_sys::Win32::{
    Foundation::*,
    Graphics::Gdi::*,
    Security::Cryptography::*,
    System::LibraryLoader::GetModuleHandleW,
    UI::{Input::KeyboardAndMouse::*, WindowsAndMessaging::*},
};
const MOUSE_LEAVE: u32 = 0x02a3;

#[derive(Debug, PartialEq, Clone, Copy)]
enum Hit {
    Header,
    Action(Action),
    None,
}

struct Surface {
    anchor: usize,
    width: i32,
    height: i32,
    close: RECT,
    top: i32,
    bottom: i32,
    arrow: i32,
    count: i32,
    pixels: Vec<u8>,
}

impl Surface {
    fn parse(frame: &str) -> Option<Self> {
        let (meta, bytes) = frame.split_once(':')?;
        if meta.len() > 120 || bytes.len() > 5_100_000 {
            return None;
        }
        let mut values = meta.split(',');
        let anchor: usize = values.next()?.parse().ok()?;
        let [width, height, x, y, w, h, top, bottom, arrow, count]: [i32; 10] = values
            .map(str::parse)
            .collect::<Result<Vec<_>, _>>()
            .ok()?
            .try_into()
            .ok()?;
        if !(100..=1280).contains(&width)
            || !(40..=720).contains(&height)
            || !(1..=width).contains(&w)
            || !(1..=height).contains(&h)
            || !(0..=width - w).contains(&x)
            || !(0..=height - h).contains(&y)
            || !(1..=height).contains(&bottom)
            || !(y + h..bottom).contains(&top)
            || !(1..=width).contains(&arrow)
            || !(0..=3).contains(&count)
        {
            return None;
        }
        let mut n = 4 * (width * height + w * h) as u32;
        let mut pixels = vec![0u8; n as usize];
        let ok = unsafe {
            CryptStringToBinaryA(
                bytes.as_ptr(),
                bytes.len() as u32,
                CRYPT_STRING_BASE64,
                pixels.as_mut_ptr(),
                &mut n,
                null_mut(),
                null_mut(),
            )
        };
        if ok == 0 || n as usize != pixels.len() {
            return None;
        }
        Some(Self {
            anchor,
            width,
            height,
            close: RECT {
                left: x,
                top: y,
                right: x + w,
                bottom: y + h,
            },
            top,
            bottom,
            arrow,
            count,
            pixels,
        })
    }

    fn hit(&self, x: i32, y: i32) -> Hit {
        if x < 0 || y < 0 || x >= self.width || y >= self.bottom {
            return Hit::None;
        }
        let r = self.close;
        if x >= r.left && x < r.right && y >= r.top && y < r.bottom {
            return Hit::Action(Action::Close);
        }
        if y < self.top {
            return Hit::Header;
        }
        if self.count == 0 {
            return Hit::Action(Action::Open);
        }
        let index = ((y - self.top) * self.count / (self.bottom - self.top)) as u8;
        Hit::Action(if x >= self.arrow {
            Action::Answer(index)
        } else {
            Action::Row(index)
        })
    }

    fn copy(&self, dest: &mut [u8], hover: bool) {
        let size = dest.len();
        dest.copy_from_slice(&self.pixels[..size]);
        if !hover {
            return;
        }
        let r = self.close;
        let stride = ((r.right - r.left) * 4) as usize;
        for row in r.top..r.bottom {
            let i = ((row * self.width + r.left) * 4) as usize;
            let j = size + (row - r.top) as usize * stride;
            dest[i..i + stride].copy_from_slice(&self.pixels[j..j + stride]);
        }
    }
}

unsafe extern "system" fn window(hwnd: HWND, msg: u32, w: WPARAM, l: LPARAM) -> LRESULT {
    match msg {
        WM_MOUSEACTIVATE => MA_NOACTIVATE as _,
        WM_SETCURSOR => 1,
        WM_CLOSE => {
            PostMessageW(hwnd, crate::CLOSE_CARD, 0, 0);
            0
        }
        _ => DefWindowProcW(hwnd, msg, w, l),
    }
}

pub struct Card {
    hwnd: HWND,
    surface: Surface,
    hover: bool,
    pressed: Hit,
}
impl Drop for Card {
    fn drop(&mut self) {
        unsafe {
            DestroyWindow(self.hwnd);
        }
    }
}

impl Card {
    pub fn prepare(data: &str, owner: u32) -> Option<Self> {
        let surface = Surface::parse(data)?;
        unsafe {
            let mut reader = 0i32;
            if SystemParametersInfoW(SPI_GETSCREENREADER, 0, (&mut reader as *mut i32).cast(), 0)
                == 0
                || reader != 0
            {
                return None;
            }
            let parent = GetAncestor(surface.anchor as HWND, GA_ROOT);
            let mut pid = 0;
            let mut rect = RECT::default();
            if parent.is_null()
                || GetWindowThreadProcessId(parent, &mut pid) == 0
                || pid != owner
                || IsWindowVisible(parent) == 0
                || GetWindowRect(parent, &mut rect) == 0
                || (rect.right - rect.left - surface.width).abs() > 1
                || (rect.bottom - rect.top - surface.height).abs() > 1
            {
                return None;
            }
            let instance = GetModuleHandleW(null());
            let class = wide("EasyDDL.StandbyCard");
            let wc = WNDCLASSW {
                lpfnWndProc: Some(window),
                hInstance: instance,
                lpszClassName: class.as_ptr(),
                ..Default::default()
            };
            if RegisterClassW(&wc) == 0 && GetLastError() != ERROR_CLASS_ALREADY_EXISTS {
                return None;
            }
            let hwnd = CreateWindowExW(
                WS_EX_NOACTIVATE | WS_EX_LAYERED | WS_EX_TOOLWINDOW,
                class.as_ptr(),
                wide("最近DDL").as_ptr(),
                WS_POPUP,
                rect.left,
                rect.top,
                surface.width,
                surface.height,
                null_mut(),
                null_mut(),
                instance,
                null_mut(),
            );
            if hwnd.is_null() {
                return None;
            }
            let card = Self {
                hwnd,
                surface,
                hover: false,
                pressed: Hit::None,
            };
            card.paint().then_some(card)
        }
    }

    unsafe fn paint(&self) -> bool {
        let frame = &self.surface;
        let info = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: size_of::<BITMAPINFOHEADER>() as _,
                biWidth: frame.width,
                biHeight: -frame.height,
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB,
                ..Default::default()
            },
            ..Default::default()
        };
        let dc = CreateCompatibleDC(null_mut());
        if dc.is_null() {
            return false;
        }
        let mut bytes = null_mut();
        let bitmap = CreateDIBSection(dc, &info, DIB_RGB_COLORS, &mut bytes, null_mut(), 0);
        if bitmap.is_null() || bytes.is_null() {
            if !bitmap.is_null() {
                DeleteObject(bitmap);
            }
            DeleteDC(dc);
            return false;
        }
        let old = SelectObject(dc, bitmap);
        // 32 bits per pixel, top-down. The checked dimensions match the DIB allocation.
        frame.copy(
            std::slice::from_raw_parts_mut(
                bytes.cast::<u8>(),
                (frame.width * frame.height * 4) as usize,
            ),
            self.hover,
        );
        let blend = BLENDFUNCTION {
            BlendOp: AC_SRC_OVER as _,
            BlendFlags: 0,
            SourceConstantAlpha: 255,
            AlphaFormat: AC_SRC_ALPHA as _,
        };
        let size = SIZE {
            cx: frame.width,
            cy: frame.height,
        };
        let ok = UpdateLayeredWindow(
            self.hwnd,
            null_mut(),
            null(),
            &size,
            dc,
            &POINT::default(),
            0,
            &blend,
            ULW_ALPHA,
        ) != 0;
        SelectObject(dc, old);
        DeleteObject(bitmap);
        DeleteDC(dc);
        ok
    }

    pub fn show(&self) -> bool {
        unsafe {
            SetWindowPos(
                self.hwnd,
                HWND_BOTTOM,
                0,
                0,
                0,
                0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOACTIVATE | SWP_SHOWWINDOW,
            ) != 0
        }
    }

    pub fn owns(&self, hwnd: HWND) -> bool {
        self.hwnd == hwnd
    }

    pub fn input(&mut self, msg: &MSG) -> Option<Action> {
        let hwnd = self.hwnd;
        let x = msg.lParam as i16 as i32;
        let y = (msg.lParam >> 16) as i16 as i32;
        let hit = self.surface.hit(x, y);
        unsafe {
            match msg.message {
                WM_MOUSEMOVE => {
                    SetCursor(LoadCursorW(
                        null_mut(),
                        match hit {
                            Hit::Header => IDC_SIZEALL,
                            Hit::Action(_) => IDC_HAND,
                            Hit::None => IDC_ARROW,
                        },
                    ));
                    if !self.hover {
                        let mut track = TRACKMOUSEEVENT {
                            cbSize: size_of::<TRACKMOUSEEVENT>() as _,
                            dwFlags: TME_LEAVE,
                            hwndTrack: hwnd,
                            dwHoverTime: 0,
                        };
                        self.hover = TrackMouseEvent(&mut track) != 0;
                        if !self.paint() {
                            return Some(Action::Background);
                        }
                    }
                }
                MOUSE_LEAVE => {
                    self.hover = false;
                    if !self.paint() {
                        return Some(Action::Background);
                    }
                }
                WM_LBUTTONDOWN => {
                    self.pressed = hit;
                    if hit == Hit::Header {
                        let mut before = RECT::default();
                        let mut after = RECT::default();
                        GetWindowRect(hwnd, &mut before);
                        SendMessageW(hwnd, WM_NCLBUTTONDOWN, HTCAPTION as _, GetMessagePos() as _);
                        if GetWindowRect(hwnd, &mut after) != 0
                            && (after.left != before.left || after.top != before.top)
                        {
                            return Some(Action::Move(after.left, after.top));
                        }
                    } else {
                        SetCapture(hwnd);
                    }
                }
                WM_LBUTTONUP => {
                    if GetCapture() == hwnd {
                        ReleaseCapture();
                    }
                    if let Hit::Action(action) = std::mem::replace(&mut self.pressed, Hit::None) {
                        if hit == Hit::Action(action) {
                            return Some(action);
                        }
                    }
                }
                crate::CLOSE_CARD => return Some(Action::Close),
                _ => {
                    TranslateMessage(msg);
                    DispatchMessageW(msg);
                }
            }
        }
        None
    }

    pub fn hide(&self) {
        unsafe {
            ShowWindow(self.hwnd, SW_HIDE);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn card_actions_are_distinct_and_bounded() {
        let mut frame = Surface {
            anchor: 0,
            width: 314,
            height: 168,
            close: RECT {
                left: 274,
                top: 8,
                right: 304,
                bottom: 33,
            },
            top: 40,
            bottom: 160,
            arrow: 268,
            count: 3,
            pixels: Vec::new(),
        };
        assert_eq!(frame.hit(291, 18), Hit::Action(Action::Close));
        assert_eq!(frame.hit(84, 19), Hit::Header);
        assert_eq!(frame.hit(72, 60), Hit::Action(Action::Row(0)));
        assert_eq!(frame.hit(295, 98), Hit::Action(Action::Answer(1)));
        assert_eq!(frame.hit(267, 159), Hit::Action(Action::Row(2)));
        assert_eq!(frame.hit(268, 159), Hit::Action(Action::Answer(2)));
        assert_eq!(frame.hit(268, 160), Hit::None);
        assert_eq!(frame.hit(-1, 100), Hit::None);
        frame.count = 0;
        assert_eq!(frame.hit(295, 70), Hit::Action(Action::Open));
    }
    #[test]
    fn rejects_bad_geometry_and_short_pixels() {
        assert!(Surface::parse("1,314,168,270,8,30,22,40,160,268,3:AAAA").is_none());
        assert!(Surface::parse("1,314,168,270,8,50,22,40,160,268,3:AAAA").is_none());
        assert!(Surface::parse("1,-2147483648,80,55,30,0,20,1,5,0,0:").is_none());
    }
}
