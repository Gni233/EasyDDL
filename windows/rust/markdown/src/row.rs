use crate::{parse::Inline, valid, Link};
use easyddl_appearance::Theme;
use easyddl_paint::{Align, Canvas, Rect, Span};
use std::{ops::Range, sync::Arc};

#[derive(Clone, Copy)]
pub(crate) struct Font {
    pub size: f32,
    pub line: f32,
    pub weight: u16,
    pub color: u32,
    pub align: Align,
    pub mono: bool,
}

pub(crate) enum Shape {
    Fill(Rect, f32, u32),
    Outline(Rect, f32, u32),
    Bullet {
        x: f32,
        y: f32,
        radius: f32,
        color: u32,
    },
    Number(Rect, String, f32, u32),
    Check(Rect, u32),
}

impl Shape {
    fn draw(&self, c: &Canvas, x: f32, y: f32) {
        match self {
            Self::Fill(r, radius, color) => c.fill(r.shift(x, y), *radius, *color),
            Self::Outline(r, radius, color) => c.stroke(r.shift(x, y), *radius, *color, 1.0),
            Self::Bullet {
                x: left,
                y: top,
                radius,
                color,
            } => c.dot(x + left, y + top, *radius, *color),
            Self::Number(rect, label, size, color) => {
                c.text(rect.shift(x, y), label, *size, 500, *color, Align::Right);
            }
            Self::Check(r, color) => {
                let r = r.shift(x, y);
                let (cx, cy) = (r.x + r.w * 0.42, r.y + r.h * 0.70);
                c.line(r.x + r.w * 0.21, r.cy(), cx, cy, *color, 1.5);
                c.line(cx, cy, r.x + r.w * 0.79, r.y + r.h * 0.31, *color, 1.5);
            }
        }
    }
}

/// Rows are vertical non-overlapping units. Table columns share a row, so
/// scrolling can skip past off-screen cells with one binary search.
pub(crate) struct Row {
    pub top: f32,
    pub bottom: f32,
    pub shapes: Vec<Shape>,
    paragraphs: Vec<Paragraph>,
}

impl Row {
    pub fn new(y: f32) -> Self {
        Self {
            top: y,
            bottom: y,
            shapes: Vec::new(),
            paragraphs: Vec::new(),
        }
    }

    /// The paragraph's measured height sets the final lower edge. The input
    /// bounds supply the origin and wrapping width.
    pub fn paragraph(
        &mut self,
        c: &Canvas,
        theme: &Theme,
        bounds: Rect,
        font: Font,
        content: &Arc<Inline>,
    ) -> f32 {
        let mut height = font.line;
        if !content.text.is_empty() && bounds.w > 0.0 {
            let p = Paragraph::new(c, theme, bounds, font, content);
            height = p.rect.h;
            self.paragraphs.push(p);
        }
        self.bottom = self.bottom.max(bounds.y + height);
        height
    }

    pub fn draw(&self, c: &Canvas, origin: Rect, visible: Rect, links: &mut Vec<Link>) {
        for shape in &self.shapes {
            shape.draw(c, origin.x, origin.y);
        }
        for p in &self.paragraphs {
            p.draw(c, origin, visible, links);
        }
    }
}

struct Paragraph {
    rect: Rect,
    content: Arc<Inline>,
    font: Font,
    spans: Vec<Span>,
    code: Vec<Shape>,
    anchors: Vec<(Rect, usize)>,
}

impl Paragraph {
    fn new(c: &Canvas, theme: &Theme, mut rect: Rect, font: Font, content: &Arc<Inline>) -> Self {
        let colors = theme.palette;
        let spans: Vec<Span> = if font.mono {
            vec![Span {
                end: content.text.len(),
                mono: true,
                color: font.color,
                ..Span::default()
            }]
        } else {
            content
                .runs
                .iter()
                .map(|run| {
                    let s = run.style;
                    let color = if s.link {
                        colors.accent_text
                    } else if s.strike {
                        colors.muted
                    } else if s.bold || s.mono {
                        colors.ink
                    } else {
                        font.color
                    };
                    Span {
                        start: run.range.start,
                        end: run.range.end,
                        weight: if s.bold { 700 } else { 0 },
                        italic: s.italic,
                        mono: s.mono,
                        underline: s.link,
                        strike: s.strike,
                        color,
                    }
                })
                .collect()
        };
        rect.h = c
            .rich_wrapped(
                &content.text,
                &spans,
                rect.w,
                font.size,
                font.weight,
                font.line,
                font.align,
            )
            .h
            .max(font.line)
            .ceil();
        let mut p = Self {
            rect,
            content: content.clone(),
            font,
            spans,
            code: Vec::new(),
            anchors: Vec::new(),
        };
        if !font.mono {
            for run in &content.runs {
                if run.style.mono {
                    for fragment in p.fragments(c, run.range.clone()) {
                        let padding = ((font.line - font.size) * 0.26).max(0.5);
                        let b = fragment.inset(-1.0, padding).intersect(rect);
                        p.code
                            .push(Shape::Fill(b, theme.style.radius(3.0), colors.panel));
                    }
                }
            }
            for (index, target) in content.links.iter().enumerate() {
                for fragment in p.fragments(c, target.range.clone()) {
                    p.anchors.push((fragment, index));
                }
            }
        }
        p
    }

    /// DirectWrite can divide one link at font, script and bidi boundaries.
    /// Combine only touching runs on the same line. These are local coordinates
    /// so changing the client origin or scrolling does not repeat hit testing.
    fn fragments(&self, c: &Canvas, range: Range<usize>) -> Vec<Rect> {
        let f = self.font;
        let b = self.rect;
        let mut fragments = c.rich_range(
            Rect::new(0.0, 0.0, b.w, b.h),
            &self.content.text,
            &self.spans,
            f.size,
            f.weight,
            f.line,
            f.align,
            range.start,
            range.end,
        );
        fragments.sort_unstable_by(|a, b| a.y.total_cmp(&b.y).then(a.x.total_cmp(&b.x)));
        let mut merged: Vec<Rect> = Vec::with_capacity(fragments.len());
        for r in fragments {
            let r = r.shift(b.x, b.y);
            if let Some(prev) = merged.last_mut() {
                if (prev.y - r.y).abs() < 0.5
                    && (prev.h - r.h).abs() < 0.5
                    && r.x <= prev.right() + 0.5
                {
                    prev.w = prev.right().max(r.right()) - prev.x;
                    continue;
                }
            }
            merged.push(r);
        }
        merged
    }

    fn draw(&self, c: &Canvas, origin: Rect, visible: Rect, links: &mut Vec<Link>) {
        let b = self.rect.shift(origin.x, origin.y);
        if !valid(b.intersect(visible)) {
            return;
        }
        for shape in &self.code {
            shape.draw(c, origin.x, origin.y);
        }
        let f = self.font;
        c.rich_paragraph(
            b,
            &self.content.text,
            &self.spans,
            f.size,
            f.weight,
            f.line,
            f.color,
            f.align,
        );
        for (bounds, index) in &self.anchors {
            let rect = bounds.shift(origin.x, origin.y).intersect(visible);
            if valid(rect) {
                let target = &self.content.links[*index];
                links.push(Link {
                    rect,
                    url: target.url.clone(),
                    label: self.content.text[target.range.clone()]
                        .trim()
                        .replace('\n', " "),
                });
            }
        }
    }
}
