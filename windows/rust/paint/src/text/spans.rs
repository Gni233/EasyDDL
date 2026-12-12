use super::*;

/// A half-open range in UTF-8 bytes. Weight zero inherits the paragraph's
/// weight. All colors are explicit opaque RGB. Overlapping decorations combine.
#[derive(Debug, Clone, Copy, Default, Eq, PartialEq, Hash)]
pub struct Span {
    pub start: usize,
    pub end: usize,
    pub weight: u16,
    pub italic: bool,
    pub mono: bool,
    pub underline: bool,
    pub strike: bool,
    pub color: u32,
}

/// Markdown links and code fragments ask for many positions in one paragraph.
/// Sparse checkpoints keep each lookup within one short run of UTF-8 bytes
/// without expanding a large document into an offset pair per character.
#[derive(Default)]
pub(super) struct Styles {
    pub(super) spans: Box<[Span]>,
    positions: Box<[(u32, u32)]>,
    painted: Cell<bool>,
}

impl Styles {
    pub(super) fn new(s: &str, spans: &[Span]) -> Self {
        let positions = if spans.is_empty() || s.is_ascii() {
            Box::default()
        } else {
            let mut units = 0;
            let mut next = 0;
            let mut offsets = Vec::with_capacity(s.len() / 64 + 2);
            for (i, c) in s.char_indices() {
                if i >= next {
                    offsets.push((i as u32, units));
                    next = i + 64;
                }
                units += c.len_utf16() as u32;
            }
            offsets.push((s.len() as u32, units));
            offsets.into_boxed_slice()
        };
        Self {
            spans: spans.into(),
            positions,
            painted: Cell::new(false),
        }
    }

    pub(super) fn cost(&self) -> usize {
        std::mem::size_of_val(&*self.spans) + std::mem::size_of_val(&*self.positions)
    }

    pub(super) fn units(&self, s: &str, byte: usize) -> u32 {
        if self.spans.is_empty() {
            return byte_to_utf16(s, byte);
        }
        let byte = byte.min(s.len()) as u32;
        if self.positions.is_empty() {
            return byte;
        }
        let i = self.positions.partition_point(|&(b, _)| b <= byte);
        let (base, units) = self.positions[i.saturating_sub(1)];
        units + byte_to_utf16(&s[base as usize..], (byte - base) as usize)
    }

    pub(super) fn byte(&self, s: &str, units: u32) -> usize {
        if self.spans.is_empty() {
            return utf16_to_byte(s, units);
        }
        if self.positions.is_empty() {
            return (units as usize).min(s.len());
        }
        let i = self.positions.partition_point(|&(_, u)| u <= units);
        let (base, offset) = self.positions[i.saturating_sub(1)];
        base as usize + utf16_to_byte(&s[base as usize..], units - offset)
    }

    fn ranges<'a>(
        &'a self,
        s: &'a str,
    ) -> impl Iterator<Item = (&'a Span, DWRITE_TEXT_RANGE)> + 'a {
        self.spans.iter().filter_map(move |span| {
            let start = self.units(s, span.start);
            let length = self.units(s, span.end).saturating_sub(start);
            (length > 0).then_some((
                span,
                DWRITE_TEXT_RANGE {
                    startPosition: start,
                    length,
                },
            ))
        })
    }

    pub(super) fn shape(&self, s: &str, layout: &IDWriteTextLayout) -> WinResult<()> {
        for (span, range) in self.ranges(s) {
            unsafe {
                if span.mono {
                    layout.SetFontFamilyName(w!("Consolas"), range)?;
                }
                if span.weight != 0 {
                    layout.SetFontWeight(DWRITE_FONT_WEIGHT(span.weight.min(999) as i32), range)?;
                }
                if span.italic {
                    layout.SetFontStyle(DWRITE_FONT_STYLE_ITALIC, range)?;
                }
                if span.underline {
                    layout.SetUnderline(true, range)?;
                }
                if span.strike {
                    layout.SetStrikethrough(true, range)?;
                }
            }
        }
        Ok(())
    }

    /// Measurement can run outside a frame. Install target-local brushes just
    /// before the first draw of this immutable layout.
    pub(super) fn colors(&self, canvas: &Canvas, s: &str, layout: &IDWriteTextLayout) {
        if self.painted.get() || self.spans.is_empty() {
            return;
        }
        for (span, range) in self.ranges(s) {
            let Some(ink) = canvas.brush(span.color, 1.) else {
                return;
            };
            if unsafe { layout.SetDrawingEffect(&ink, range) }.is_err() {
                return;
            }
        }
        self.painted.set(true);
    }
}

#[test]
fn utf16_checkpoints_preserve_partial_surrogates_and_character_boundaries() {
    for s in ["abc".repeat(120), "课程资料 👩🏽‍💻 A\r\n㐀".repeat(32)] {
        let styles = Styles::new(
            &s,
            &[Span {
                start: 0,
                end: s.len(),
                ..Span::default()
            }],
        );
        assert!(styles.positions.len() <= s.len() / 64 + 2);
        for i in 0..=s.len() + 1 {
            assert_eq!(styles.units(&s, i), byte_to_utf16(&s, i));
            assert_eq!(styles.byte(&s, i as u32), utf16_to_byte(&s, i as u32));
        }
    }
}
