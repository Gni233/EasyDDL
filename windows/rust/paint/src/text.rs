use super::*;
mod spans;
pub use spans::Span;
use spans::Styles;
use std::{
    cell::OnceCell,
    collections::hash_map::DefaultHasher,
    hash::{Hash, Hasher},
    rc::Weak,
};
use windows::{
    core::{w, BOOL},
    Win32::Graphics::DirectWrite::*,
};

/// Convert a Rust byte offset to the UTF-16 units used by DirectWrite and Win32.
/// An index inside a code point rounds down to its first byte.
pub fn byte_to_utf16(s: &str, byte: usize) -> u32 {
    let mut byte = byte.min(s.len());
    while !s.is_char_boundary(byte) {
        byte -= 1;
    }
    s[..byte].encode_utf16().count().min(u32::MAX as usize) as u32
}

/// Convert a UTF-16 position to a valid byte index, rounding a partial surrogate
/// pair down and clamping any excess to the end.
pub fn utf16_to_byte(s: &str, offset: u32) -> usize {
    let mut left = offset as usize;
    for (i, ch) in s.char_indices() {
        if left < ch.len_utf16() {
            return i;
        }
        left -= ch.len_utf16();
    }
    s.len()
}

const UNBOUNDED: f32 = 16_777_216.0;
#[derive(Clone)]
struct Font {
    format: IDWriteTextFormat,
    sign: IDWriteInlineObject,
    baseline: f32,
    height: f32,
}

#[derive(Clone, Copy, PartialEq, Eq, Hash)]
enum Mode {
    Natural,
    Single,
    Wrap,
}
#[derive(Clone, Copy, PartialEq, Eq, Hash)]
struct Key {
    hash: u64,
    size: u32,
    weight: u16,
    width: u32,
    leading: u32,
    align: Align,
    mode: Mode,
}

struct Layout {
    key: Key,
    color_font: bool,
    source: Box<str>,
    styles: Styles,
    native: IDWriteTextLayout,
    size: Size,
}
impl Layout {
    fn origin(&self, b: Rect, scale: f32) -> Vector2 {
        let y = if self.key.mode == Mode::Single {
            b.cy() - self.size.h * 0.5
        } else {
            b.y
        };
        point(snap(b.x, scale), snap(y, scale))
    }
}
pub(super) struct Text {
    factory: IDWriteFactory,
    fonts: RefCell<Cache<(u32, u16), Font>>,
    layouts: RefCell<Cache<Key, Rc<Layout>>>,
    color_runs: RefCell<ColorRuns>,
    grayscale: OnceCell<Option<IDWriteRenderingParams>>,
}

/// Color emoji require an expensive font fallback pass. Cache their rendered
/// pixels at the current DPI, keeping them on the same Direct2D device.
type ColorKey = (Key, u32, u32, u32, u32, i32);
type ColorRuns = Cache<ColorKey, (Weak<Layout>, ID2D1Bitmap)>;

impl Canvas {
    fn draw_color(&self, layout: &Rc<Layout>, b: Rect, origin: Vector2, color: u32) -> Option<()> {
        let b = b.snapped(self.scale);
        let width = (b.w * self.scale).round() as u32;
        let height = (b.h * self.scale).round() as u32;
        let bytes = (width as usize)
            .checked_mul(height as usize)?
            .checked_mul(4)?;
        if bytes == 0 || bytes > 1024 * 1024 {
            return None;
        }
        let y = ((origin.Y - b.y) * self.scale).round() as i32;
        let key = (layout.key, color, self.scale.to_bits(), width, height, y);
        let mut runs = self.text.color_runs.borrow_mut();
        let cached = runs
            .get(&key)
            .filter(|(entry, _)| entry.as_ptr() == Rc::as_ptr(layout));
        let bitmap = if let Some((_, bitmap)) = cached {
            bitmap
        } else {
            let bitmap = unsafe {
                let source = self
                    .rt
                    .CreateCompatibleRenderTarget(
                        None,
                        Some(&D2D_SIZE_U { width, height }),
                        Some(&pixel_format(D2D1_ALPHA_MODE_PREMULTIPLIED)),
                        D2D1_COMPATIBLE_RENDER_TARGET_OPTIONS_NONE,
                    )
                    .ok()?;
                source.SetDpi(96. * self.scale, 96. * self.scale);
                self.text.grayscale(&source);
                let brush = source.CreateSolidColorBrush(&rgb(color, 1.), None).ok()?;
                source.BeginDraw();
                source.Clear(Some(&rgb(0, 0.)));
                source.DrawTextLayout(
                    point(0., y as f32 / self.scale),
                    &layout.native,
                    &brush,
                    D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                );
                source.EndDraw(None, None).ok()?;
                source.GetBitmap().ok()?
            };
            runs.insert(key, (Rc::downgrade(layout), bitmap.clone()), bytes);
            bitmap
        };
        unsafe {
            self.rt.DrawBitmap(
                &bitmap,
                Some(&b.raw()),
                1.,
                D2D1_BITMAP_INTERPOLATION_MODE_NEAREST_NEIGHBOR,
                None,
            )
        }
        Some(())
    }
}

impl Text {
    pub(super) fn new() -> WinResult<Self> {
        let factory = unsafe { DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED) }?;
        Ok(Self {
            factory,
            fonts: RefCell::new(Cache::new(64, 64)),
            layouts: RefCell::new(Cache::new(640, 384 * 1024)),
            color_runs: RefCell::new(Cache::new(128, 12 * 1024 * 1024)),
            grayscale: OnceCell::new(),
        })
    }

    pub(super) fn grayscale(&self, target: &ID2D1RenderTarget) {
        // A layered bitmap cannot use subpixel ClearType. The default software
        // grayscale path has very few coverage levels at 200% and above. Vector
        // outlines retain the fine strokes of small Chinese labels on alpha.
        let parameters = self.grayscale.get_or_init(|| unsafe {
            let defaults = self.factory.CreateRenderingParams().ok()?;
            self.factory
                .CreateCustomRenderingParams(
                    defaults.GetGamma(),
                    defaults.GetEnhancedContrast(),
                    0.,
                    DWRITE_PIXEL_GEOMETRY_FLAT,
                    DWRITE_RENDERING_MODE_OUTLINE,
                )
                .ok()
        });
        unsafe {
            target.SetTextAntialiasMode(D2D1_TEXT_ANTIALIAS_MODE_GRAYSCALE);
            if let Some(parameters) = parameters {
                target.SetTextRenderingParams(parameters);
            }
        }
    }

    fn font(&self, size: f32, weight: u16) -> WinResult<Font> {
        let key = (size.to_bits(), weight);
        if let Some(f) = self.fonts.borrow_mut().get(&key) {
            return Ok(f);
        }
        let font = unsafe {
            let format = self.factory.CreateTextFormat(
                w!("Microsoft YaHei UI"),
                None,
                DWRITE_FONT_WEIGHT(weight as i32),
                DWRITE_FONT_STYLE_NORMAL,
                DWRITE_FONT_STRETCH_NORMAL,
                size,
                w!("zh-CN"),
            )?;
            let sign = self.factory.CreateEllipsisTrimmingSign(&format)?;
            let sample = self.factory.CreateTextLayout(
                &[0x56fd, 0x41, 0x67],
                &format,
                UNBOUNDED,
                UNBOUNDED,
            )?;
            let mut line = [DWRITE_LINE_METRICS::default()];
            let mut count = 0;
            sample.GetLineMetrics(Some(&mut line), &mut count)?;
            Font {
                format,
                sign,
                baseline: line[0].baseline,
                height: line[0].height,
            }
        };
        self.fonts.borrow_mut().insert(key, font.clone(), 1);
        Ok(font)
    }

    fn layout(
        &self,
        s: &str,
        spans: &[Span],
        size: f32,
        weight: u16,
        width: f32,
        line: f32,
        align: Align,
        mode: Mode,
    ) -> Option<Rc<Layout>> {
        if !size.is_finite()
            || size <= 0.0
            || !width.is_finite()
            || width <= 0.0
            || s.len() > u32::MAX as usize
        {
            return None;
        }
        let width = width.min(UNBOUNDED);
        let size = size.min(4096.0);
        let weight = weight.clamp(1, 999);
        let line = if line.is_finite() && line > 0.0 {
            line.min(UNBOUNDED)
        } else {
            0.0
        };
        let mut h = DefaultHasher::new();
        s.hash(&mut h);
        spans.hash(&mut h);
        let key = Key {
            hash: h.finish(),
            size: size.to_bits(),
            weight,
            width: width.to_bits(),
            leading: line.to_bits(),
            align,
            mode,
        };
        // Verify the string as well as its digest. Hits allocate neither UTF-16 nor UTF-8.
        if let Some(entry) = self.layouts.borrow_mut().get(&key) {
            if entry.source.as_ref() == s && entry.styles.spans.as_ref() == spans {
                return Some(entry);
            }
        }
        let font = self.font(size, weight).ok()?;
        let styles = Styles::new(s, spans);
        let mut previous_cr = false;
        let units: Vec<u16> = s
            .encode_utf16()
            .map(|c| {
                if mode == Mode::Wrap {
                    return c;
                }
                // Flatten Windows CRLF as one visible space while retaining
                // both UTF-16 positions for hit testing and selections.
                let pair = previous_cr && c == 10;
                previous_cr = c == 13;
                if pair {
                    0x200b
                } else if matches!(c, 10..=13 | 0x85 | 0x2028 | 0x2029) {
                    32
                } else {
                    c
                }
            })
            .collect();
        let (native, metrics) = unsafe {
            let layout = self
                .factory
                .CreateTextLayout(&units, &font.format, width, UNBOUNDED)
                .ok()?;
            styles.shape(s, &layout).ok()?;
            layout
                .SetTextAlignment(match align {
                    Align::Left => DWRITE_TEXT_ALIGNMENT_LEADING,
                    Align::Center => DWRITE_TEXT_ALIGNMENT_CENTER,
                    Align::Right => DWRITE_TEXT_ALIGNMENT_TRAILING,
                })
                .ok()?;
            if mode == Mode::Wrap {
                layout.SetWordWrapping(DWRITE_WORD_WRAPPING_WRAP).ok()?;
                if line > 0.0 {
                    let baseline = (font.baseline + (line - font.height) * 0.5).clamp(0.0, line);
                    layout
                        .SetLineSpacing(DWRITE_LINE_SPACING_METHOD_UNIFORM, line, baseline)
                        .ok()?;
                }
            } else {
                layout.SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP).ok()?;
                if mode == Mode::Single {
                    // Keep the baseline fixed even when fallback glyphs are taller.
                    layout
                        .SetLineSpacing(
                            DWRITE_LINE_SPACING_METHOD_UNIFORM,
                            font.height,
                            font.baseline,
                        )
                        .ok()?;
                    let trim = DWRITE_TRIMMING {
                        granularity: DWRITE_TRIMMING_GRANULARITY_WORD,
                        ..Default::default()
                    };
                    layout.SetTrimming(&trim, &font.sign).ok()?;
                }
            }
            let mut metrics = DWRITE_TEXT_METRICS::default();
            layout.GetMetrics(&mut metrics).ok()?;
            if mode == Mode::Single && metrics.width < width * 0.55 {
                // A long first word (URL, filename, course code) otherwise collapses
                // to one character and an ellipsis. Keep ordinary word boundaries
                // but use a cluster boundary for this degenerate case.
                let mut one = [DWRITE_LINE_METRICS::default()];
                let mut count = 0;
                if layout.GetLineMetrics(Some(&mut one), &mut count).is_ok()
                    && one[0].isTrimmed.as_bool()
                {
                    let trim = DWRITE_TRIMMING {
                        granularity: DWRITE_TRIMMING_GRANULARITY_CHARACTER,
                        ..Default::default()
                    };
                    layout.SetTrimming(&trim, &font.sign).ok()?;
                    layout.GetMetrics(&mut metrics).ok()?;
                }
            }
            (layout, metrics)
        };
        let entry = Rc::new(Layout {
            key,
            color_font: s
                .chars()
                .any(|c| matches!(c as u32, 0x1f000..=0x1faff | 0xfe0f | 0x20e3)),
            source: s.into(),
            styles,
            native,
            size: Size {
                w: metrics.widthIncludingTrailingWhitespace,
                h: metrics.height,
            },
        });
        self.layouts.borrow_mut().insert(
            key,
            entry.clone(),
            s.len() + units.len() * 2 + entry.styles.cost(),
        );
        Some(entry)
    }
}

impl Canvas {
    /// Intrinsic single-line advance, including trailing spaces.
    pub fn measure(&self, s: &str, size: f32, weight: u16) -> f32 {
        if s.is_empty() {
            return 0.0;
        }
        self.text
            .layout(
                s,
                &[],
                size,
                weight,
                UNBOUNDED,
                0.0,
                Align::Left,
                Mode::Natural,
            )
            .map_or(0.0, |l| l.size.w)
    }
    pub fn text(&self, b: Rect, s: &str, size: f32, weight: u16, color: u32, align: Align) {
        self.draw_text(b, s, &[], size, weight, 0.0, color, align, Mode::Single);
    }
    pub fn wrapped(&self, s: &str, width: f32, size: f32, weight: u16, line_height: f32) -> Size {
        self.rich_wrapped(s, &[], width, size, weight, line_height, Align::Left)
    }
    /// Measure a styled paragraph with the same wrapping rules used to draw it.
    pub fn rich_wrapped(
        &self,
        s: &str,
        spans: &[Span],
        width: f32,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
    ) -> Size {
        self.text
            .layout(
                s,
                spans,
                size,
                weight,
                width,
                line_height,
                align,
                Mode::Wrap,
            )
            .map_or(Size::default(), |l| l.size)
    }
    pub fn paragraph(
        &self,
        b: Rect,
        s: &str,
        size: f32,
        weight: u16,
        line_height: f32,
        color: u32,
        align: Align,
    ) {
        self.rich_paragraph(b, s, &[], size, weight, line_height, color, align);
    }
    /// Draw a styled paragraph. Text outside all spans uses the base color.
    pub fn rich_paragraph(
        &self,
        b: Rect,
        s: &str,
        spans: &[Span],
        size: f32,
        weight: u16,
        line_height: f32,
        color: u32,
        align: Align,
    ) {
        self.draw_text(
            b,
            s,
            spans,
            size,
            weight,
            line_height,
            color,
            align,
            Mode::Wrap,
        );
    }
    fn draw_text(
        &self,
        b: Rect,
        s: &str,
        spans: &[Span],
        size: f32,
        weight: u16,
        line_height: f32,
        color: u32,
        align: Align,
        mode: Mode,
    ) {
        if !self.drawing || !b.valid() || s.is_empty() {
            return;
        }
        let Some(layout) = self
            .text
            .layout(s, spans, size, weight, b.w, line_height, align, mode)
        else {
            return;
        };
        let Some(brush) = self.brush(color, 1.0) else {
            return;
        };
        let origin = layout.origin(b, self.scale);
        layout.styles.colors(self, s, &layout.native);
        self.effects.record((8u8, b.bits(), layout.key, color));
        self.clip(b);
        let cached = layout.color_font && self.draw_color(&layout, b, origin, color).is_some();
        if !cached {
            unsafe {
                self.rt.DrawTextLayout(
                    origin,
                    &layout.native,
                    &brush,
                    D2D1_DRAW_TEXT_OPTIONS_ENABLE_COLOR_FONT,
                )
            }
        }
        self.unclip();
    }

    fn positioned_layout(
        &self,
        b: Rect,
        s: &str,
        spans: Option<&[Span]>,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
    ) -> Option<(Rc<Layout>, Vector2)> {
        if !b.valid() {
            return None;
        }
        let mode = if spans.is_some() || line_height > 0.0 {
            Mode::Wrap
        } else {
            Mode::Single
        };
        let layout = self.text.layout(
            s,
            spans.unwrap_or_default(),
            size,
            weight,
            b.w,
            line_height,
            align,
            mode,
        )?;
        let origin = layout.origin(b, self.scale);
        Some((layout, origin))
    }

    /// Return a UTF-8 byte boundary nearest to a logical client point. Use the
    /// paragraph's line height, or zero for a vertically centered single line.
    pub fn hit_test(
        &self,
        b: Rect,
        s: &str,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        x: f32,
        y: f32,
    ) -> usize {
        self.hit(b, s, None, size, weight, line_height, align, x, y)
    }
    /// Nearest insertion point inside a styled paragraph, as a UTF-8 byte offset.
    pub fn rich_hit_test(
        &self,
        b: Rect,
        s: &str,
        spans: &[Span],
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        x: f32,
        y: f32,
    ) -> usize {
        self.hit(b, s, Some(spans), size, weight, line_height, align, x, y)
    }
    fn hit(
        &self,
        b: Rect,
        s: &str,
        spans: Option<&[Span]>,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        x: f32,
        y: f32,
    ) -> usize {
        if s.is_empty() || !x.is_finite() || !y.is_finite() {
            return 0;
        }
        let Some((layout, origin)) =
            self.positioned_layout(b, s, spans, size, weight, line_height, align)
        else {
            return 0;
        };
        let mut hit = DWRITE_HIT_TEST_METRICS::default();
        let mut trailing = BOOL::default();
        let mut inside = BOOL::default();
        if unsafe {
            layout.native.HitTestPoint(
                x - origin.X,
                y - origin.Y,
                &mut trailing,
                &mut inside,
                &mut hit,
            )
        }
        .is_err()
        {
            return 0;
        }
        let end = if trailing.as_bool() {
            hit.textPosition.saturating_add(hit.length)
        } else {
            hit.textPosition
        };
        layout.styles.byte(s, end)
    }

    /// Caret in logical client coordinates at a UTF-8 byte boundary.
    pub fn caret(
        &self,
        b: Rect,
        s: &str,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        byte: usize,
    ) -> Rect {
        self.position(b, s, None, size, weight, line_height, align, byte)
    }
    pub fn rich_caret(
        &self,
        b: Rect,
        s: &str,
        spans: &[Span],
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        byte: usize,
    ) -> Rect {
        self.position(b, s, Some(spans), size, weight, line_height, align, byte)
    }
    fn position(
        &self,
        b: Rect,
        s: &str,
        spans: Option<&[Span]>,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        byte: usize,
    ) -> Rect {
        let Some((layout, origin)) =
            self.positioned_layout(b, s, spans, size, weight, line_height, align)
        else {
            return Rect::default();
        };
        let mut hit = DWRITE_HIT_TEST_METRICS::default();
        let (mut x, mut y) = (0.0, 0.0);
        if unsafe {
            layout.native.HitTestTextPosition(
                layout.styles.units(s, byte),
                false,
                &mut x,
                &mut y,
                &mut hit,
            )
        }
        .is_err()
        {
            return Rect::default();
        }
        Rect::new(
            snap(origin.X + x, self.scale),
            snap(origin.Y + y, self.scale),
            1.0 / self.scale,
            hit.height,
        )
    }

    /// Visible selection fragments for a half-open UTF-8 byte range, respecting
    /// wrapping, bidirectional text, clipped content and font fallback.
    pub fn selection(
        &self,
        b: Rect,
        s: &str,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        range: std::ops::Range<usize>,
    ) -> Vec<Rect> {
        self.fragments(b, s, None, size, weight, line_height, align, range)
    }
    /// Visible rectangles of a link, code run or selection in a styled paragraph.
    /// End is an exclusive UTF-8 byte offset.
    pub fn rich_range(
        &self,
        b: Rect,
        s: &str,
        spans: &[Span],
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        start: usize,
        end: usize,
    ) -> Vec<Rect> {
        self.fragments(
            b,
            s,
            Some(spans),
            size,
            weight,
            line_height,
            align,
            start..end,
        )
    }
    fn fragments(
        &self,
        b: Rect,
        s: &str,
        spans: Option<&[Span]>,
        size: f32,
        weight: u16,
        line_height: f32,
        align: Align,
        range: std::ops::Range<usize>,
    ) -> Vec<Rect> {
        if range.is_empty() || range.start >= s.len() {
            return Vec::new();
        }
        let Some((layout, origin)) =
            self.positioned_layout(b, s, spans, size, weight, line_height, align)
        else {
            return Vec::new();
        };
        let start = layout.styles.units(s, range.start);
        let len = layout.styles.units(s, range.end).saturating_sub(start);
        if len == 0 {
            return Vec::new();
        }
        let query = |hits: &mut [DWRITE_HIT_TEST_METRICS], count: &mut u32| unsafe {
            layout
                .native
                .HitTestTextRange(start, len, origin.X, origin.Y, Some(hits), count)
        };
        let mut small = [DWRITE_HIT_TEST_METRICS::default(); 8];
        let mut large = Vec::new();
        let mut count = 0;
        let hits: &[DWRITE_HIT_TEST_METRICS] = if query(&mut small, &mut count).is_ok() {
            &small
        } else {
            let required = count as usize;
            if required <= small.len() || large.try_reserve_exact(required).is_err() {
                return Vec::new();
            }
            large.resize(required, DWRITE_HIT_TEST_METRICS::default());
            if query(&mut large, &mut count).is_err() {
                return Vec::new();
            }
            &large
        };
        hits.iter()
            .take(count as usize)
            .map(|hit| {
                Rect::new(
                    hit.left,
                    hit.top,
                    hit.width.max(1.0 / self.scale),
                    hit.height,
                )
                .intersect(b)
            })
            .filter(|rect| rect.valid())
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn single_line_prefers_words_but_retains_meaningful_unbroken_prefixes() {
        let text = Text::new().unwrap();
        for (s, granularity) in [
            (
                "one two three four five six seven eight nine ten",
                DWRITE_TRIMMING_GRANULARITY_WORD,
            ),
            (
                "Supercalifragilisticexpialidocious",
                DWRITE_TRIMMING_GRANULARITY_CHARACTER,
            ),
        ] {
            let line = || {
                text.layout(s, &[], 16., 400, 144., 0., Align::Left, Mode::Single)
                    .unwrap()
            };
            let l = line();
            assert!(Rc::ptr_eq(&l, &line()));
            let mut trim = DWRITE_TRIMMING::default();
            let mut sign = None;
            let mut metrics = [DWRITE_LINE_METRICS::default()];
            let mut n = 0;
            unsafe {
                l.native.GetTrimming(&mut trim, &mut sign).unwrap();
                l.native.GetLineMetrics(Some(&mut metrics), &mut n).unwrap();
            }
            assert!(metrics[0].isTrimmed.as_bool());
            assert!(sign.is_some());
            assert_eq!(trim.granularity, granularity);
            assert!(l.size.w > 85. && l.size.w <= 144.1);
        }
    }
}
