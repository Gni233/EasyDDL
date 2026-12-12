use super::*;
use std::{
    collections::hash_map::DefaultHasher,
    hash::{Hash, Hasher},
};

type LinearBrushes = Cache<(u32, u32, u32), ID2D1LinearGradientBrush>;
type RadialBrushes = Cache<Veil, ID2D1RadialGradientBrush>;

#[derive(Copy, Clone, PartialEq, Eq, Hash)]
enum Veil {
    Dim(bool),
    Paper(u32),
}

pub(super) struct Effects {
    linear: RefCell<LinearBrushes>,
    radial: RefCell<RadialBrushes>,
    shadows: RefCell<Cache<ShadowMask, ID2D1Bitmap>>,
    // Only the source drawing commands participate in the cache key. Animating the
    // radius of the overlay never triggers another capture of the same content.
    commands: RefCell<DefaultHasher>,
    backdrop: RefCell<Option<(u64, ID2D1Bitmap)>>,
    used: Cell<bool>,
}

impl Effects {
    pub(super) fn new() -> Self {
        Self {
            linear: RefCell::new(Cache::new(48, 48)),
            radial: RefCell::new(Cache::new(6, 6)),
            shadows: RefCell::new(Cache::new(24, 4 * 1024 * 1024)),
            commands: RefCell::new(DefaultHasher::new()),
            backdrop: RefCell::new(None),
            used: Cell::new(false),
        }
    }
    pub(super) fn begin(&mut self, pixels: D2D_SIZE_U, scale: f32, bg: u32, opacity: f32) {
        *self.commands.get_mut() = DefaultHasher::new();
        self.used.set(false);
        self.record((
            pixels.width,
            pixels.height,
            scale.to_bits(),
            bg,
            opacity.to_bits(),
        ));
    }
    pub(super) fn record(&self, command: impl Hash) {
        command.hash(&mut *self.commands.borrow_mut());
    }
    pub(super) fn end(&mut self) {
        if !self.used.get() {
            *self.backdrop.get_mut() = None
        }
    }
}

impl Canvas {
    pub fn gradient(&self, b: Rect, color: u32, from: f32, to: f32, vertical: bool) {
        let b = b.snapped(self.scale);
        if !self.drawing || !b.valid() {
            return;
        }
        let from = alpha(from);
        let to = alpha(to);
        if from == to {
            return self.fade(b, 0.0, color, from);
        }
        let id = (color, from.to_bits(), to.to_bits());
        self.effects.record((9u8, b.bits(), id, vertical));
        let start = point(b.x, b.y);
        let end = if vertical {
            point(b.x, b.bottom())
        } else {
            point(b.right(), b.y)
        };
        let mut cache = self.effects.linear.borrow_mut();
        let brush = if let Some(brush) = cache.get(&id) {
            unsafe {
                brush.SetStartPoint(start);
                brush.SetEndPoint(end);
            }
            brush
        } else {
            let stops = [
                D2D1_GRADIENT_STOP {
                    position: 0.0,
                    color: rgb(color, from),
                },
                D2D1_GRADIENT_STOP {
                    position: 1.0,
                    color: rgb(color, to),
                },
            ];
            let props = D2D1_LINEAR_GRADIENT_BRUSH_PROPERTIES {
                startPoint: start,
                endPoint: end,
            };
            let Ok(gradient) = (unsafe {
                self.rt
                    .CreateGradientStopCollection(&stops, D2D1_GAMMA_2_2, D2D1_EXTEND_MODE_CLAMP)
            }) else {
                return;
            };
            let Ok(brush) = (unsafe { self.rt.CreateLinearGradientBrush(&props, None, &gradient) })
            else {
                return;
            };
            cache.insert(id, brush.clone(), 1);
            brush
        };
        unsafe { self.rt.FillRectangle(&b.raw(), &brush) }
    }
    pub fn shadow(&self, b: Rect, radius: f32, blur: f32, dy: f32, opacity: f32) {
        let b = b.shift(0.0, dy).snapped(self.scale);
        if !self.drawing || !b.valid() || alpha(opacity) == 0.0 {
            return;
        }
        if blur <= 0.0 || !blur.is_finite() {
            return self.fade(b, radius, 0, opacity);
        }
        let opacity = alpha(opacity);
        if let Some(mask) = ShadowMask::new(b, radius, blur, self.scale) {
            if mask.draw(self, b, opacity).is_ok() {
                self.effects
                    .record((11u8, mask, b.bits(), opacity.to_bits()));
                return;
            }
        }
        // Older effect interfaces can still approximate the profile with
        // concentric fills. Keep every increment above an 8-bit alpha step.
        let steps = (blur * self.scale)
            .ceil()
            .clamp(1., (opacity * 180.).clamp(1., 32.)) as usize;
        let mut outer = 0.0;
        for i in (0..steps).rev() {
            let x = (i as f32 + 0.5) / steps as f32;
            let a = opacity * (1.0 - x) * (1.0 - x) * (1.0 + 2.0 * x);
            let spread = (x - 0.5) * blur * 2.0;
            self.fade(
                b.inset(-spread, -spread),
                radius + spread,
                0,
                (a - outer) / (1.0 - outer),
            );
            outer = a;
        }
    }
    /// Blur only the content already painted into this canvas, then draw the opening
    /// welcome spotlight. The center uses this frame's background color.
    pub fn spotlight(&self, b: Rect, x: f32, y: f32, radius: f32, dark: bool, opacity: f32) {
        self.draw_spotlight(b, x, y, radius, dark, opacity, None);
    }

    /// Keep the live control sharp during a guided step without redrawing the page.
    pub fn spotlight_target(&self, b: Rect, target: Rect, radius: f32, dark: bool, opacity: f32) {
        self.draw_spotlight(
            b,
            target.cx(),
            target.cy(),
            radius,
            dark,
            opacity,
            Some(target.inset(-2.0, -2.0)),
        );
    }

    fn draw_spotlight(
        &self,
        b: Rect,
        x: f32,
        y: f32,
        radius: f32,
        dark: bool,
        opacity: f32,
        hole: Option<Rect>,
    ) {
        let opacity = alpha(opacity);
        if !self.drawing
            || !b.valid()
            || radius <= 0.0
            || opacity == 0.0
            || ![x, y, radius].iter().all(|v| v.is_finite())
        {
            return;
        }
        let full = Rect::new(
            0.,
            0.,
            self.pixels.width as f32 / self.scale,
            self.pixels.height as f32 / self.scale,
        );
        let b = b.intersect(full).snapped(self.scale);
        if !b.valid() {
            return;
        }
        if let Ok(backdrop) = self.backdrop() {
            let draw = |clip: Rect| {
                if !clip.valid() {
                    return;
                }
                self.clip(clip);
                unsafe {
                    self.rt.DrawBitmap(
                        &backdrop,
                        Some(&full.raw()),
                        opacity,
                        D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                        None,
                    )
                }
                self.unclip();
            };
            match hole
                .map(|h| h.intersect(b).snapped(self.scale))
                .filter(|h| h.valid())
            {
                Some(h) => {
                    draw(Rect::new(b.x, b.y, b.w, h.y - b.y));
                    draw(Rect::new(b.x, h.bottom(), b.w, b.bottom() - h.bottom()));
                    draw(Rect::new(b.x, h.y, h.x - b.x, h.h));
                    draw(Rect::new(h.right(), h.y, b.right() - h.right(), h.h));
                }
                None => draw(b),
            }
        }
        if hole.is_none() {
            self.radial(
                b,
                point(x, y),
                radius.max(300.0),
                Veil::Paper(self.background),
                opacity,
            );
        }
        self.radial(b, point(x, y), radius, Veil::Dim(dark), opacity);
    }

    fn radial(&self, b: Rect, center: Vector2, radius: f32, key: Veil, opacity: f32) {
        let mut cache = self.effects.radial.borrow_mut();
        let brush = if let Some(brush) = cache.get(&key) {
            unsafe {
                brush.SetCenter(center);
                brush.SetRadiusX(radius);
                brush.SetRadiusY(radius);
            }
            brush
        } else {
            let props = D2D1_RADIAL_GRADIENT_BRUSH_PROPERTIES {
                center,
                gradientOriginOffset: point(0.0, 0.0),
                radiusX: radius,
                radiusY: radius,
            };
            let stops = match key {
                Veil::Dim(dark) => {
                    let levels = if dark {
                        [0., 0., 12., 53., 119., 176., 197.]
                    } else {
                        [0., 0., 10., 38., 84., 125., 142.]
                    };
                    let color = if dark { 0x030303 } else { 0x343434 };
                    let stops = [0., 0.42, 0.53, 0.62, 0.75, 0.89, 1.0];
                    let gradient: [D2D1_GRADIENT_STOP; 7] =
                        std::array::from_fn(|i| D2D1_GRADIENT_STOP {
                            position: stops[i],
                            color: rgb(color, levels[i] / 255.0),
                        });
                    unsafe {
                        self.rt.CreateGradientStopCollection(
                            &gradient,
                            D2D1_GAMMA_2_2,
                            D2D1_EXTEND_MODE_CLAMP,
                        )
                    }
                }
                Veil::Paper(color) => {
                    let gradient = [
                        D2D1_GRADIENT_STOP {
                            position: 0.0,
                            color: rgb(color, 1.0),
                        },
                        D2D1_GRADIENT_STOP {
                            position: 0.52,
                            color: rgb(color, 1.0),
                        },
                        D2D1_GRADIENT_STOP {
                            position: 1.0,
                            color: rgb(color, 0.0),
                        },
                    ];
                    unsafe {
                        self.rt.CreateGradientStopCollection(
                            &gradient,
                            D2D1_GAMMA_2_2,
                            D2D1_EXTEND_MODE_CLAMP,
                        )
                    }
                }
            };
            let Ok(stops) = stops else { return };
            let Ok(brush) = (unsafe { self.rt.CreateRadialGradientBrush(&props, None, &stops) })
            else {
                return;
            };
            cache.insert(key, brush.clone(), 1);
            brush
        };
        unsafe {
            brush.SetOpacity(opacity);
            self.rt.FillRectangle(&b.raw(), &brush)
        }
    }

    fn backdrop(&self) -> WinResult<ID2D1Bitmap> {
        let scene = self.effects.commands.borrow().finish();
        self.effects.used.set(true);
        let mut cache = self.effects.backdrop.borrow_mut();
        if let Some((previous, bitmap)) = &*cache {
            if *previous == scene {
                return Ok(bitmap.clone());
            }
        }
        // This copy stays inside the target's Direct2D device. No CPU readback,
        // desktop DC or retained swap-chain contents are involved.
        let props = D2D1_BITMAP_PROPERTIES {
            pixelFormat: unsafe { self.rt.GetPixelFormat() },
            dpiX: 96.0 * self.scale,
            dpiY: 96.0 * self.scale,
        };
        let src = unsafe { self.rt.CreateBitmap(self.pixels, None, 0, &props) }?;
        unsafe { src.CopyFromRenderTarget(None, &self.rt, None) }?;
        // A half-resolution surface retains the blur at all common client sizes.
        // At high DPI cap it to one sample per two logical pixels.
        let size = unsafe { self.rt.GetSize() };
        let samples = D2D_SIZE_U {
            width: (size.width * 0.5).ceil().max(1.0) as u32,
            height: (size.height * 0.5).ceil().max(1.0) as u32,
        };
        let small = unsafe {
            self.rt.CreateCompatibleRenderTarget(
                Some(&size),
                Some(&samples),
                Some(&props.pixelFormat),
                D2D1_COMPATIBLE_RENDER_TARGET_OPTIONS_NONE,
            )
        }?;
        let bounds = Rect::new(0.0, 0.0, size.width, size.height).raw();
        unsafe {
            small.BeginDraw();
            small.DrawBitmap(
                &src,
                Some(&bounds),
                1.0,
                D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                None,
            );
            small.EndDraw(None, None)?;
        }
        let sample = unsafe { small.GetBitmap() }?;
        let blurred = gaussian(&small, &sample, 5.4).or_else(|_| binomial(&small, &sample))?;
        *cache = Some((scene, blurred.clone()));
        Ok(blurred)
    }
    /// Capture this frame's client pixels before end(), top down in BGRA order.
    /// No desktop DC or screen capture is involved.
    pub fn snapshot(&self) -> Result<(u32, u32, Vec<u8>), String> {
        if !self.drawing {
            return Err("只能在绘制中读取画面".into());
        }
        let D2D_SIZE_U { width, height } = self.pixels;
        let stride = width as usize * 4;
        let Some(len) = stride.checked_mul(height as usize) else {
            return Err("绘制区域过大".into());
        };
        let mut data = Vec::new();
        data.try_reserve_exact(len)
            .map_err(|_| "画面缓存不足".to_string())?;
        let mut read = || -> WinResult<()> {
            let context = self.rt.cast::<ID2D1DeviceContext>()?;
            unsafe {
                let props = D2D1_BITMAP_PROPERTIES1 {
                    pixelFormat: self.rt.GetPixelFormat(),
                    dpiX: 96.0 * self.scale,
                    dpiY: 96.0 * self.scale,
                    bitmapOptions: D2D1_BITMAP_OPTIONS_CPU_READ | D2D1_BITMAP_OPTIONS_CANNOT_DRAW,
                    ..Default::default()
                };
                let buffer = context.CreateBitmap(self.pixels, None, 0, &props)?;
                buffer.CopyFromRenderTarget(None, &self.rt, None)?;
                let map = buffer.Map(D2D1_MAP_OPTIONS_READ)?;
                // Successful Map owns height complete rows until Unmap. Skip pitch padding.
                if !map.bits.is_null() && map.pitch as usize >= stride {
                    for y in 0..height as usize {
                        let row = map.bits.add(y * map.pitch as usize);
                        data.extend_from_slice(std::slice::from_raw_parts(row, stride));
                    }
                }
                buffer.Unmap()?;
            }
            Ok(())
        };
        read().map_err(|e| message("读取画面", e))?;
        if data.len() != len {
            return Err("读取画面不完整".into());
        }
        if unsafe { self.rt.GetPixelFormat() }.alphaMode == D2D1_ALPHA_MODE_IGNORE {
            for a in data.iter_mut().skip(3).step_by(4) {
                *a = 255;
            }
        }
        Ok((width, height, data))
    }
}

/// A nine-slice alpha mask. Preserve all corners and the complete penumbra,
/// stretching only the constant middle of long straight edges.
#[derive(Clone, Copy, PartialEq, Eq, Hash)]
struct ShadowMask {
    width: u32,
    height: u32,
    radius: u32,
    pad: u32,
}
impl ShadowMask {
    fn new(b: Rect, radius: f32, blur: f32, scale: f32) -> Option<Self> {
        let width = (b.w * scale).round() as u32;
        let height = (b.h * scale).round() as u32;
        let radius = ((radius * scale).round() as u32).min(width.min(height) / 2);
        let pad = (blur * scale * 1.2).ceil() as u32;
        if pad == 0 || pad > 128 || radius > 256 || width == 0 || height == 0 {
            return None;
        }
        let limit = 2 * (radius + pad) + 2;
        let width = width.min(limit) + 2 * pad;
        let height = height.min(limit) + 2 * pad;
        Some(Self {
            width,
            height,
            radius,
            pad,
        })
    }

    fn bitmap(self, rt: &ID2D1RenderTarget) -> WinResult<ID2D1Bitmap> {
        let size = D2D_SIZE_F {
            width: self.width as f32,
            height: self.height as f32,
        };
        let pixels = D2D_SIZE_U {
            width: self.width,
            height: self.height,
        };
        let inner =
            Rect::new(0., 0., size.width, size.height).inset(self.pad as f32, self.pad as f32);
        unsafe {
            let surface = rt.CreateCompatibleRenderTarget(
                Some(&size),
                Some(&pixels),
                Some(&pixel_format(D2D1_ALPHA_MODE_PREMULTIPLIED)),
                D2D1_COMPATIBLE_RENDER_TARGET_OPTIONS_NONE,
            )?;
            let ink = surface.CreateSolidColorBrush(&rgb(0, 1.), None)?;
            surface.BeginDraw();
            surface.Clear(Some(&rgb(0, 0.)));
            surface.FillRoundedRectangle(&inner.rounded(self.radius as f32), &ink);
            surface.EndDraw(None, None)?;
            let source = surface.GetBitmap()?;
            gaussian(&surface, &source, self.pad as f32 / 3.)
        }
    }

    fn draw(self, c: &Canvas, b: Rect, opacity: f32) -> WinResult<()> {
        let mut masks = c.effects.shadows.borrow_mut();
        let bitmap = if let Some(bitmap) = masks.get(&self) {
            bitmap
        } else {
            let bitmap = self.bitmap(&c.rt)?;
            masks.insert(
                self,
                bitmap.clone(),
                (self.width * self.height * 4) as usize,
            );
            bitmap
        };
        let side = (2 * self.pad + self.radius) as f32;
        let pad = self.pad as f32;
        let cuts = |src: u32, span: f32| {
            let src = src as f32;
            let dst = (span * c.scale).round() + pad * 2.;
            if src == dst {
                ([0., src, src, src], [0., dst, dst, dst])
            } else {
                ([0., side, src - side, src], [0., side, dst - side, dst])
            }
        };
        let (sx, dx) = cuts(self.width, b.w);
        let (sy, dy) = cuts(self.height, b.h);
        for y in 0..3 {
            if sy[y] == sy[y + 1] {
                break;
            }
            for x in 0..3 {
                if sx[x] == sx[x + 1] {
                    break;
                }
                let src = D2D_RECT_F {
                    left: sx[x],
                    top: sy[y],
                    right: sx[x + 1],
                    bottom: sy[y + 1],
                };
                let dest = D2D_RECT_F {
                    left: b.x + (dx[x] - pad) / c.scale,
                    top: b.y + (dy[y] - pad) / c.scale,
                    right: b.x + (dx[x + 1] - pad) / c.scale,
                    bottom: b.y + (dy[y + 1] - pad) / c.scale,
                };
                unsafe {
                    c.rt.DrawBitmap(
                        &bitmap,
                        Some(&dest),
                        opacity,
                        D2D1_BITMAP_INTERPOLATION_MODE_NEAREST_NEIGHBOR,
                        Some(&src),
                    )
                };
            }
        }
        Ok(())
    }
}

/// Render a hard-border Gaussian into a separate target on the same device.
fn gaussian(
    target: &ID2D1RenderTarget,
    source: &ID2D1Bitmap,
    sigma: f32,
) -> WinResult<ID2D1Bitmap> {
    unsafe {
        // HWND targets ignore alpha. Letting Direct2D choose a premultiplied
        // destination would blend undefined swap-chain alpha back over the page.
        let output = target.CreateCompatibleRenderTarget(
            None,
            None,
            Some(&target.GetPixelFormat()),
            D2D1_COMPATIBLE_RENDER_TARGET_OPTIONS_NONE,
        )?;
        let context = output.cast::<ID2D1DeviceContext>()?;
        let effect = context.CreateEffect(&CLSID_D2D1GaussianBlur)?;
        effect.SetInput(0, source, true);
        effect.SetValue(
            D2D1_GAUSSIANBLUR_PROP_STANDARD_DEVIATION.0 as u32,
            D2D1_PROPERTY_TYPE_FLOAT,
            &sigma.to_ne_bytes(),
        )?;
        effect.SetValue(
            D2D1_GAUSSIANBLUR_PROP_BORDER_MODE.0 as u32,
            D2D1_PROPERTY_TYPE_ENUM,
            &D2D1_BORDER_MODE_HARD.0.to_ne_bytes(),
        )?;
        let image = effect.GetOutput()?;
        context.BeginDraw();
        context.DrawImage(
            &image,
            None,
            None,
            D2D1_INTERPOLATION_MODE_LINEAR,
            D2D1_COMPOSITE_MODE_SOURCE_COPY,
        );
        context.EndDraw(None, None)?;
        output.GetBitmap()
    }
}

/// Legacy Direct2D drivers may lack the effect interface. Perform the original
/// separable 1:4:6:4:1 convolution with weighted source-over draws on opaque pixels.
fn binomial(target: &ID2D1RenderTarget, source: &ID2D1Bitmap) -> WinResult<ID2D1Bitmap> {
    let mut input = source.clone();
    let size = unsafe { target.GetSize() };
    for horizontal in [true, false] {
        let out = unsafe {
            target.CreateCompatibleRenderTarget(
                None,
                None,
                Some(&target.GetPixelFormat()),
                D2D1_COMPATIBLE_RENDER_TARGET_OPTIONS_NONE,
            )
        }?;
        unsafe { out.BeginDraw() };
        let mut total = 0.0;
        for (delta, weight) in [(0., 6.), (-5., 4.), (5., 4.), (-10., 1.), (10., 1.)] {
            let (x, y) = if horizontal { (delta, 0.) } else { (0., delta) };
            let rect = Rect::new(x, y, size.width, size.height);
            total += weight;
            unsafe {
                out.DrawBitmap(
                    &input,
                    Some(&rect.raw()),
                    weight / total,
                    D2D1_BITMAP_INTERPOLATION_MODE_LINEAR,
                    None,
                )
            };
        }
        unsafe {
            out.EndDraw(None, None)?;
            input = out.GetBitmap()?;
        }
    }
    Ok(input)
}
