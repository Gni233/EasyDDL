//! On-demand Direct2D rendering for a single Win32 client area.
//!
//! Create and drop the canvas on the HWND's UI thread. Coordinates and widths are in
//! device-independent pixels except for resize and raw BGRA buffers. Colors are RGB.
#![allow(clippy::too_many_arguments)]

mod cache;
mod effects;
mod geometry;
mod paths;
#[cfg(test)]
mod tests;
mod text;
use cache::Cache;
use geometry::snap;
pub use geometry::{Align, Rect, Size};
use std::{
    cell::{Cell, RefCell},
    marker::PhantomData,
    rc::Rc,
};
pub use text::{byte_to_utf16, utf16_to_byte, Span};
use windows::{
    core::{Interface, Result as WinResult},
    Win32::{
        Foundation::{HWND, RECT},
        Graphics::{
            Direct2D::{Common::*, *},
            Dxgi::Common::DXGI_FORMAT_B8G8R8A8_UNORM,
            Gdi::{
                GetCurrentObject, GetObjectType, GetObjectW, BITMAP, HDC, HGDIOBJ, OBJ_BITMAP,
                OBJ_MEMDC,
            },
        },
        UI::WindowsAndMessaging::{GetClientRect, GetWindowThreadProcessId},
    },
};
use windows_numerics::Vector2;

fn point(x: f32, y: f32) -> Vector2 {
    Vector2 { X: x, Y: y }
}
fn alpha(v: f32) -> f32 {
    if v.is_finite() {
        v.clamp(0.0, 1.0)
    } else {
        0.0
    }
}
fn rgb(color: u32, a: f32) -> D2D1_COLOR_F {
    let channel = |shift: u32| ((color >> shift) & 255) as f32 / 255.0;
    D2D1_COLOR_F {
        r: channel(16),
        g: channel(8),
        b: channel(0),
        a: alpha(a),
    }
}
fn scale_factor(scale: f32) -> f32 {
    if scale.is_finite() && scale > 0.0 {
        scale.clamp(0.5, 8.0)
    } else {
        1.0
    }
}
fn pixel_format(alpha_mode: D2D1_ALPHA_MODE) -> D2D1_PIXEL_FORMAT {
    D2D1_PIXEL_FORMAT {
        format: DXGI_FORMAT_B8G8R8A8_UNORM,
        alphaMode: alpha_mode,
    }
}
fn message(operation: &str, e: windows::core::Error) -> String {
    format!("{operation}失败（0x{:08X}）", e.code().0 as u32)
}

type Images = Cache<(u64, u32, u32), ID2D1Bitmap>;
/// One canvas per HWND. Its single-threaded factory never crosses UI threads.
pub struct Canvas {
    rt: ID2D1RenderTarget,
    factory: ID2D1Factory,
    rounded: ID2D1StrokeStyle,
    brushes: RefCell<Cache<u32, ID2D1SolidColorBrush>>,
    images: RefCell<Images>,
    paths: RefCell<paths::Paths>,
    effects: effects::Effects,
    text: text::Text,
    scale: f32,
    pixels: D2D_SIZE_U,
    drawing: bool,
    clips: Cell<usize>,
    background: u32,
    _thread: PhantomData<Rc<()>>,
}

impl Canvas {
    /// Render into a window owned by this process. Scale is DPI divided by 96.
    /// Hardware is preferred, with a native software fallback.
    pub fn new(hwnd: isize, scale: f32) -> Result<Self, String> {
        Self::open(hwnd, scale, D2D1_RENDER_TARGET_TYPE_HARDWARE)
    }

    fn open(hwnd: isize, scale: f32, kind: D2D1_RENDER_TARGET_TYPE) -> Result<Self, String> {
        let hwnd = HWND(hwnd as *mut _);
        let mut process = 0;
        if hwnd.0.is_null()
            || unsafe { GetWindowThreadProcessId(hwnd, Some(&mut process)) } == 0
            || process != std::process::id()
        {
            return Err("窗口句柄无效".into());
        }
        let scale = scale_factor(scale);
        let mut client = RECT::default();
        unsafe { GetClientRect(hwnd, &mut client) }.map_err(|e| message("获取绘制区域", e))?;
        let pixels = D2D_SIZE_U {
            width: client.right.max(1) as u32,
            height: client.bottom.max(1) as u32,
        };
        let factory: ID2D1Factory =
            unsafe { D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, None) }
                .map_err(|e| message("初始化 Direct2D", e))?;
        let target = |ty| unsafe {
            factory.CreateHwndRenderTarget(
                &D2D1_RENDER_TARGET_PROPERTIES {
                    r#type: ty,
                    pixelFormat: pixel_format(D2D1_ALPHA_MODE_IGNORE),
                    dpiX: 96.0 * scale,
                    dpiY: 96.0 * scale,
                    ..Default::default()
                },
                &D2D1_HWND_RENDER_TARGET_PROPERTIES {
                    hwnd,
                    pixelSize: pixels,
                    presentOptions: D2D1_PRESENT_OPTIONS_NONE,
                },
            )
        };
        let rt = target(kind)
            .or_else(|_| target(D2D1_RENDER_TARGET_TYPE_SOFTWARE))
            .map_err(|e| message("初始化绘制窗口", e))?;
        Self::create(factory, rt.into(), pixels, scale)
    }

    /// Use an existing memory DC with a selected 32-bit BGRA DIB. Keep both
    /// handles valid until drop. Recreate the canvas when the DIB changes.
    pub fn from_dc(hdc: isize, width_px: u32, height_px: u32, scale: f32) -> Result<Self, String> {
        if hdc == 0
            || width_px == 0
            || height_px == 0
            || width_px > i32::MAX as u32
            || height_px > i32::MAX as u32
        {
            return Err("位图绘制区域无效".into());
        }
        let dc = HDC(hdc as *mut _);
        // This path is for application-owned layered bitmaps. Refuse screen DCs
        // and rectangles wider or taller than the selected 32-bit DIB.
        let mut bmp = BITMAP::default();
        let len = std::mem::size_of::<BITMAP>() as i32;
        if unsafe { GetObjectType(HGDIOBJ(dc.0)) } != OBJ_MEMDC.0 as u32
            || unsafe {
                GetObjectW(
                    GetCurrentObject(dc, OBJ_BITMAP),
                    len,
                    Some(std::ptr::from_mut(&mut bmp).cast()),
                )
            } != len
            || bmp.bmBits.is_null()
            || bmp.bmBitsPixel != 32
            || bmp.bmWidth < width_px as i32
            || bmp.bmHeight.unsigned_abs() < height_px
        {
            return Err("需要已选入内存画布的 32 位位图".into());
        }
        let scale = scale_factor(scale);
        let pixels = D2D_SIZE_U {
            width: width_px,
            height: height_px,
        };
        let factory: ID2D1Factory =
            unsafe { D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, None) }
                .map_err(|e| message("初始化 Direct2D", e))?;
        let props = D2D1_RENDER_TARGET_PROPERTIES {
            r#type: D2D1_RENDER_TARGET_TYPE_SOFTWARE,
            pixelFormat: pixel_format(D2D1_ALPHA_MODE_PREMULTIPLIED),
            dpiX: 96.0 * scale,
            dpiY: 96.0 * scale,
            ..Default::default()
        };
        let rt = unsafe { factory.CreateDCRenderTarget(&props) }
            .map_err(|e| message("初始化位图绘制", e))?;
        let bounds = RECT {
            left: 0,
            top: 0,
            right: width_px as i32,
            bottom: height_px as i32,
        };
        unsafe {
            rt.BindDC(dc, &bounds)
                .map_err(|e| message("绑定绘制区域", e))?;
        }
        Self::create(factory, rt.into(), pixels, scale)
    }

    fn create(
        factory: ID2D1Factory,
        rt: ID2D1RenderTarget,
        pixels: D2D_SIZE_U,
        scale: f32,
    ) -> Result<Self, String> {
        let rounded = unsafe {
            factory.CreateStrokeStyle(
                &D2D1_STROKE_STYLE_PROPERTIES {
                    startCap: D2D1_CAP_STYLE_ROUND,
                    endCap: D2D1_CAP_STYLE_ROUND,
                    dashCap: D2D1_CAP_STYLE_ROUND,
                    lineJoin: D2D1_LINE_JOIN_ROUND,
                    miterLimit: 10.0,
                    ..Default::default()
                },
                None,
            )
        }
        .map_err(|e| message("初始化画笔", e))?;
        let text = text::Text::new().map_err(|e| message("初始化 DirectWrite", e))?;
        if unsafe { rt.GetPixelFormat() }.alphaMode == D2D1_ALPHA_MODE_PREMULTIPLIED {
            text.grayscale(&rt);
        }
        Ok(Self {
            rt,
            factory,
            rounded,
            scale,
            pixels,
            drawing: false,
            clips: Cell::new(0),
            background: 0,
            text,
            brushes: RefCell::new(Cache::new(192, 192)),
            images: RefCell::new(Cache::new(96, 32 * 1024 * 1024)),
            paths: RefCell::new(Cache::new(128, 4096)),
            effects: effects::Effects::new(),
            _thread: PhantomData,
        })
    }

    pub fn resize(&mut self, width_px: u32, height_px: u32, scale: f32) -> Result<(), String> {
        if self.drawing {
            return Err("绘制中无法更改窗口大小".into());
        }
        let scale = scale_factor(scale);
        let pixels = D2D_SIZE_U {
            width: width_px.max(1),
            height: height_px.max(1),
        };
        if self.pixels != pixels {
            let window = self
                .rt
                .cast::<ID2D1HwndRenderTarget>()
                .map_err(|_| "请为新位图重新创建画布".to_string())?;
            unsafe { window.Resize(&pixels) }.map_err(|e| message("调整绘制区域", e))?;
            self.pixels = pixels;
        }
        if self.scale != scale {
            self.scale = scale;
            unsafe { self.rt.SetDpi(96.0 * scale, 96.0 * scale) };
        }
        Ok(())
    }

    pub fn begin(&mut self, bg: u32) {
        self.begin_frame(bg, 1.0)
    }
    /// Begin drawing into a transparent memory DC for a layered popup.
    pub fn begin_transparent(&mut self) {
        self.begin_frame(0, 0.0)
    }
    fn begin_frame(&mut self, bg: u32, opacity: f32) {
        if self.drawing {
            self.pop_all()
        } else {
            unsafe { self.rt.BeginDraw() };
            self.drawing = true;
        }
        self.background = bg;
        self.effects.begin(self.pixels, self.scale, bg, opacity);
        unsafe { self.rt.Clear(Some(&rgb(bg, opacity))) };
    }
    /// On error discard this canvas, create a new one and request a single repaint.
    pub fn end(&mut self) -> Result<(), String> {
        if !self.drawing {
            return Err("尚未开始绘制".into());
        }
        self.pop_all();
        self.drawing = false;
        self.effects.end();
        unsafe { self.rt.EndDraw(None, None) }.map_err(|e| message("提交画面", e))
    }
    pub fn clip(&self, b: Rect) {
        if !self.drawing {
            return;
        }
        let b = b.snapped(self.scale);
        self.effects.record((1u8, b.bits()));
        let bounds = b.raw();
        unsafe {
            self.rt
                .PushAxisAlignedClip(&bounds, D2D1_ANTIALIAS_MODE_ALIASED)
        };
        self.clips.set(self.clips.get() + 1);
    }
    pub fn unclip(&self) {
        if self.clips.get() != 0 {
            self.effects.record(2u8);
            unsafe { self.rt.PopAxisAlignedClip() };
            self.clips.set(self.clips.get() - 1);
        }
    }
    fn pop_all(&self) {
        while self.clips.get() != 0 {
            self.unclip();
        }
    }

    fn brush(&self, color: u32, opacity: f32) -> Option<ID2D1SolidColorBrush> {
        let a = (alpha(opacity) * 255.0).round() as u32;
        if a == 0 || !self.drawing {
            return None;
        }
        let key = (color & 0xff_ffff) | (a << 24);
        let mut brushes = self.brushes.borrow_mut();
        if let Some(brush) = brushes.get(&key) {
            return Some(brush);
        }
        let brush = unsafe {
            self.rt
                .CreateSolidColorBrush(&rgb(color, a as f32 / 255.0), None)
        }
        .ok()?;
        brushes.insert(key, brush.clone(), 1);
        Some(brush)
    }
    pub fn fill(&self, b: Rect, radius: f32, color: u32) {
        self.fade(b, radius, color, 1.0)
    }
    pub fn fade(&self, b: Rect, radius: f32, color: u32, opacity: f32) {
        let b = b.snapped(self.scale);
        if !b.valid() {
            return;
        }
        if let Some(brush) = self.brush(color, opacity) {
            self.effects
                .record((3u8, b.bits(), radius.to_bits(), color, opacity.to_bits()));
            unsafe {
                if radius > 0.0 {
                    self.rt.FillRoundedRectangle(&b.rounded(radius), &brush)
                } else {
                    self.rt.FillRectangle(&b.raw(), &brush)
                }
            }
        }
    }
    pub fn stroke(&self, b: Rect, radius: f32, color: u32, px: f32) {
        let b = b.snapped(self.scale);
        if !b.valid() || !px.is_finite() || px <= 0.0 {
            return;
        }
        let px = snap(px, self.scale).max(1.0 / self.scale);
        let inner = b.inset(px * 0.5, px * 0.5);
        if !inner.valid() {
            return self.fill(b, radius, color);
        }
        self.effects
            .record((4u8, b.bits(), radius.to_bits(), color, px.to_bits()));
        if let Some(brush) = self.brush(color, 1.0) {
            unsafe {
                if radius > 0.0 {
                    self.rt.DrawRoundedRectangle(
                        &inner.rounded(radius - px * 0.5),
                        &brush,
                        px,
                        None,
                    )
                } else {
                    self.rt.DrawRectangle(&inner.raw(), &brush, px, None)
                }
            }
        }
    }
    pub fn line(&self, x: f32, y: f32, x2: f32, y2: f32, color: u32, px: f32) {
        if ![x, y, x2, y2, px].iter().all(|z| z.is_finite()) || px <= 0.0 {
            return;
        }
        let width = if x == x2 || y == y2 {
            snap(px, self.scale).max(1.0 / self.scale)
        } else {
            px
        };
        // Break half-pixel ties toward the positive side, including the first
        // physical column and row where round(-0.5) would put the stroke outside.
        let aligned =
            |p: f32| ((p - width * 0.5) * self.scale + 0.5).floor() / self.scale + width * 0.5;
        let (x, x2) = if x == x2 {
            (aligned(x), aligned(x2))
        } else {
            (x, x2)
        };
        let (y, y2) = if y == y2 {
            (aligned(y), aligned(y2))
        } else {
            (y, y2)
        };
        self.effects
            .record((5u8, [x, y, x2, y2, width].map(f32::to_bits), color));
        if let Some(brush) = self.brush(color, 1.0) {
            unsafe {
                self.rt
                    .DrawLine(point(x, y), point(x2, y2), &brush, width, &self.rounded)
            }
        }
    }
    pub fn dot(&self, x: f32, y: f32, radius: f32, color: u32) {
        self.ellipse(x, y, radius, color, 0.0);
    }
    pub fn ring(&self, x: f32, y: f32, radius: f32, color: u32, px: f32) {
        if px.is_finite() && px > 0.0 {
            self.ellipse(x, y, radius, color, px);
        }
    }
    fn ellipse(&self, x: f32, y: f32, r: f32, color: u32, px: f32) {
        if ![x, y, r].iter().all(|p| p.is_finite()) || r <= 0.0 {
            return;
        }
        let ellipse = D2D1_ELLIPSE {
            point: point(x, y),
            radiusX: r,
            radiusY: r,
        };
        self.effects
            .record((6u8, [x, y, r, px].map(f32::to_bits), color));
        if let Some(brush) = self.brush(color, 1.0) {
            unsafe {
                if px == 0.0 {
                    self.rt.FillEllipse(&ellipse, &brush)
                } else {
                    self.rt.DrawEllipse(&ellipse, &brush, px, None)
                }
            }
        }
    }

    /// A key identifies immutable BGRA content. Pass a new key if pixels change.
    /// The source is top-down with exactly four premultiplied bytes per pixel.
    pub fn image(&self, key: u64, b: Rect, width: u32, height: u32, bgra: &[u8]) {
        self.draw_pixels(Some(key), b, width, height, bgra);
    }

    /// One frame only. Native draft and form controls must not live in the
    /// long-lived attachment cache after their overlay has closed.
    pub fn transient_image(&self, b: Rect, width: u32, height: u32, bgra: &[u8]) {
        self.draw_pixels(None, b, width, height, bgra);
    }

    fn draw_pixels(&self, key: Option<u64>, b: Rect, width: u32, height: u32, bgra: &[u8]) {
        let b = b.snapped(self.scale);
        if !self.drawing || !b.valid() || width == 0 || height == 0 {
            return;
        }
        let Some(pitch) = width.checked_mul(4) else {
            return;
        };
        let Some(len) = (pitch as usize).checked_mul(height as usize) else {
            return;
        };
        if bgra.len() < len {
            return;
        }
        let mut images = self.images.borrow_mut();
        let id = key.map(|k| (k, width, height));
        let bitmap = if let Some(bitmap) = id.and_then(|id| images.get(&id)) {
            bitmap
        } else {
            // Direct2D copies this validated slice synchronously during creation.
            let Ok(bitmap) = (unsafe {
                self.rt.CreateBitmap(
                    D2D_SIZE_U { width, height },
                    Some(bgra.as_ptr().cast()),
                    pitch,
                    &D2D1_BITMAP_PROPERTIES {
                        pixelFormat: pixel_format(D2D1_ALPHA_MODE_PREMULTIPLIED),
                        dpiX: 96.0,
                        dpiY: 96.0,
                    },
                )
            }) else {
                return;
            };
            if let Some(id) = id {
                images.insert(id, bitmap.clone(), len);
            }
            bitmap
        };
        self.effects.record((7u8, b.bits(), id));
        unsafe {
            self.rt.DrawBitmap(
                &bitmap,
                Some(&b.raw()),
                1.0,
                D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                None,
            )
        }
    }
}

impl Drop for Canvas {
    fn drop(&mut self) {
        if self.drawing {
            let _ = self.end();
        }
    }
}
