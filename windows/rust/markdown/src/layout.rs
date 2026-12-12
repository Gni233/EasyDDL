use crate::{
    parse::{Block, Body, Marker, Source, Table},
    row::{Font, Row, Shape},
    Link,
};
use easyddl_appearance::{blend, Theme};
use easyddl_paint::{Align, Canvas, Rect};

#[derive(Default)]
pub(crate) struct Layout {
    pub height: f32,
    rows: Vec<Row>,
}

impl Layout {
    pub fn new(canvas: &Canvas, theme: &Theme, width: f32, source: &Source) -> Self {
        let mut builder = Builder {
            c: canvas,
            theme,
            width,
            indents: Vec::with_capacity(source.lists.len()),
            layout: Layout::default(),
        };
        // Reserve a common gutter for all numbers, including 9 followed by 10.
        // Keep the remaining text width usable even in a deeply nested list.
        let size = theme.style.font(14.0);
        for list in &source.lists {
            let parent = list.parent.map_or(0.0, |id| builder.indents[id]);
            let mut width = theme.style.font(21.0);
            if let Some(last) = list.last_number {
                width = width.max(canvas.measure(&format!("{last}."), size, 500).ceil() + 8.0);
            }
            builder.indents.push(parent + width);
        }
        let mut previous = None;
        for block in &source.blocks {
            builder.block(block, previous);
            previous = Some(block);
        }
        builder.layout
    }

    pub fn draw(&self, c: &Canvas, bounds: Rect, visible: Rect) -> Vec<Link> {
        let mut hits = Vec::new();
        let top = visible.y - bounds.y;
        let bottom = visible.bottom() - bounds.y;
        let first = self.rows.partition_point(|r| r.bottom <= top);
        c.clip(visible);
        for row in &self.rows[first..] {
            if row.top >= bottom {
                break;
            }
            row.draw(c, bounds, visible, &mut hits);
        }
        c.unclip();
        hits
    }
}

struct Builder<'a> {
    c: &'a Canvas,
    theme: &'a Theme,
    width: f32,
    indents: Vec<f32>,
    layout: Layout,
}

impl Builder<'_> {
    fn font(&self, size: f32, line: f32, weight: u16, color: u32) -> Font {
        Font {
            size: self.theme.style.font(size),
            line: self.theme.style.font(line),
            weight,
            color,
            align: Align::Left,
            mono: false,
        }
    }

    fn gap(&self, logical: i32) -> f32 {
        self.theme.style.gap(logical) as f32
    }

    fn finish(&mut self, row: Row) {
        self.layout.height = row.bottom;
        self.layout.rows.push(row);
    }

    fn block(&mut self, block: &Block, previous: Option<&Block>) {
        if let Some(previous) = previous {
            let gap = if block.list.is_some() && previous.list.is_some()
                || block.quote > 0 && previous.quote > 0
            {
                3
            } else if matches!(block.body, Body::Text { level: 1.., .. }) {
                15
            } else if matches!(previous.body, Body::Text { level: 1.., .. }) {
                5
            } else {
                9
            };
            self.layout.height += self.gap(gap);
        }
        let first = self.layout.rows.len();
        let p = self.theme.palette;
        let level = block.quote.min(3);
        let quote_width = if level > 0 {
            (self.gap(14) + (level - 1) as f32 * 7.0).min(self.width * 0.22)
        } else {
            0.0
        };
        let indent = block
            .list
            .map_or(0.0, |id| self.indents[id])
            .min(self.width * 0.38);
        let x = quote_width + indent;
        let w = self.width - x;
        let y = self.layout.height;
        let mut marker_y = y + self.theme.style.font(12.0);
        match &block.body {
            Body::Text { level, text } => {
                let font = match level {
                    0 => self.font(
                        15.0,
                        24.0,
                        400,
                        if block.quote > 0 { p.muted } else { p.body },
                    ),
                    1 => self.font(24.0, 34.0, 650, p.ink),
                    2 => self.font(20.0, 30.0, 650, p.ink),
                    3 => self.font(17.0, 27.0, 650, p.ink),
                    _ => self.font(15.0, 24.0, 650, p.ink),
                };
                marker_y = y + font.line * 0.5;
                let mut row = Row::new(y);
                row.paragraph(self.c, self.theme, Rect::new(x, y, w, 0.0), font, text);
                self.finish(row);
            }
            Body::Code(text) => {
                let (px, py) = (self.gap(12).min(w * 0.12), self.gap(9));
                let mut row = Row::new(y);
                let font = Font {
                    mono: true,
                    ..self.font(14.0, 22.0, 400, p.ink)
                };
                marker_y = y + py + font.line * 0.5;
                row.paragraph(
                    self.c,
                    self.theme,
                    Rect::new(x + px, y + py, w - 2.0 * px, 0.0),
                    font,
                    text,
                );
                row.bottom += py;
                let b = Rect::new(x, y, w, row.bottom - y);
                row.shapes
                    .push(Shape::Fill(b, self.theme.style.radius(7.0), p.rail));
                self.finish(row);
            }
            Body::Rule => {
                let mut row = Row::new(y);
                row.bottom += self.gap(6);
                marker_y = (y + row.bottom) * 0.5;
                row.shapes
                    .push(Shape::Fill(Rect::new(x, marker_y, w, 1.0), 0.0, p.edge));
                self.finish(row);
            }
            Body::Table(table) => {
                marker_y += self.gap(6);
                self.table(table, x, w);
            }
        }
        if let (Some(marker), Some(row)) = (block.marker, self.layout.rows.get_mut(first)) {
            add_marker(row, self.theme, marker, quote_width, indent, marker_y);
        }
        if level > 0 {
            let ink = blend(p.edge, p.muted, 0.28);
            for row in &mut self.layout.rows[first..] {
                for i in 0..level {
                    let x = (i as f32 * 7.0).min(quote_width * 0.67);
                    row.shapes.push(Shape::Fill(
                        Rect::new(x, row.top, 2.5, row.bottom - row.top),
                        1.0,
                        ink,
                    ));
                }
            }
        }
    }

    fn table(&mut self, table: &Table, x: f32, w: f32) {
        let columns = table.alignment.len();
        if columns == 0 || table.rows.is_empty() {
            return;
        }
        let minimum = self.theme.style.font(80.0);
        if w < minimum * columns as f32 {
            self.compact(table, x, w);
            return;
        }
        let px = self.gap(10);
        let py = self.gap(7);
        let p = self.theme.palette;
        let widths = self.table_widths(table, w, minimum, px);
        for (index, cells) in table.rows.iter().enumerate() {
            let head = index == 0;
            let font = if head {
                self.font(14.0, 22.0, 650, p.ink)
            } else {
                self.font(14.0, 22.0, 400, p.body)
            };
            let y = self.layout.height;
            let mut row = Row::new(y);
            let mut left = x;
            for (column, &span) in widths.iter().enumerate() {
                if let Some(cell) = cells.get(column) {
                    let aligned = Font {
                        align: table.alignment[column],
                        ..font
                    };
                    row.paragraph(
                        self.c,
                        self.theme,
                        Rect::new(left + px, y + py, span - 2.0 * px, 0.0),
                        aligned,
                        cell,
                    );
                }
                left += span;
            }
            row.bottom = row.bottom.max(y + py + font.line) + py;
            let h = row.bottom - y;
            if head {
                row.shapes
                    .push(Shape::Fill(Rect::new(x, y, w, h), 0.0, p.rail));
                row.shapes
                    .push(Shape::Fill(Rect::new(x, y, w, 1.0), 0.0, p.edge));
            }
            row.shapes.push(Shape::Fill(
                Rect::new(x, row.bottom - 1.0, w, 1.0),
                0.0,
                p.edge,
            ));
            left = x;
            for span in &widths {
                row.shapes
                    .push(Shape::Fill(Rect::new(left, y, 1.0, h), 0.0, p.edge));
                left += span;
            }
            row.shapes
                .push(Shape::Fill(Rect::new(x + w - 1.0, y, 1.0, h), 0.0, p.edge));
            self.finish(row);
        }
    }

    /// Sample the first few rows to give longer cells the spare width without
    /// letting a single very long identifier collapse all other columns.
    fn table_widths(&self, table: &Table, w: f32, minimum: f32, pad: f32) -> Vec<f32> {
        let size = self.theme.style.font(14.0);
        let mut preferred = vec![minimum; table.alignment.len()];
        for (index, cells) in table.rows.iter().take(24).enumerate() {
            let weight = if index == 0 { 650 } else { 400 };
            for (target, cell) in preferred.iter_mut().zip(cells) {
                let width = self.c.measure(&cell.text, size, weight) + 2.0 * pad + 3.0;
                *target = target.max(width.min(size * 19.0));
            }
        }
        let count = preferred.len() as f32;
        let total: f32 = preferred.iter().sum();
        if total <= w {
            let extra = (w - total) / count;
            for span in &mut preferred {
                *span += extra;
            }
        } else {
            let base = minimum * count;
            let fraction = (w - base) / (total - base);
            for span in &mut preferred {
                *span = minimum + (*span - minimum) * fraction;
            }
        }
        preferred
    }

    /// At narrow widths keep the label next to its value for every record.
    /// A taller one-column variant prevents splitting both sides into glyphs.
    fn compact(&mut self, table: &Table, x: f32, w: f32) {
        let p = self.theme.palette;
        let label = self.font(13.0, 21.0, 600, p.muted);
        let body = self.font(14.0, 22.0, 400, p.body);
        let stacked = w < self.theme.style.font(190.0);
        let header = &table.rows[0];
        let has_body = table.rows.len() > 1;
        let key_width = header
            .iter()
            .map(|c| self.c.measure(&c.text, label.size, label.weight))
            .fold(0.0_f32, f32::max)
            .ceil()
            .min(w * 0.36);
        let gap = self.gap(10).min(w * 0.1);
        for cells in &table.rows[usize::from(has_body)..] {
            for (i, cell) in cells.iter().enumerate() {
                let y = self.layout.height;
                let mut row = Row::new(y);
                if i == 0 {
                    row.shapes
                        .push(Shape::Fill(Rect::new(x, y, w, 1.0), 0.0, p.edge));
                    row.bottom += self.gap(7);
                }
                let top = row.bottom;
                let mut value = Rect::new(x, top, w, 0.0);
                if let Some(key) = header
                    .get(i)
                    .filter(|k| has_body && !k.text.trim().is_empty())
                {
                    let key = if stacked {
                        row.paragraph(self.c, self.theme, Rect::new(x, top, w, 0.0), label, key);
                        value.y = row.bottom;
                        0.0
                    } else {
                        row.paragraph(
                            self.c,
                            self.theme,
                            Rect::new(x, top, key_width, 0.0),
                            label,
                            key,
                        );
                        key_width + gap
                    };
                    value.x += key;
                    value.w -= key;
                }
                row.paragraph(self.c, self.theme, value, body, cell);
                row.bottom += self.gap(if i + 1 == cells.len() { 7 } else { 4 });
                self.finish(row);
            }
        }
    }
}

fn add_marker(row: &mut Row, theme: &Theme, marker: Marker, left: f32, indent: f32, y: f32) {
    if indent < 8.0 {
        return;
    }
    let right = left + indent;
    let ink = theme.palette.muted;
    let marker_width = theme.style.font(21.0).min(indent);
    let cx = right - marker_width * 0.55;
    match marker {
        Marker::Bullet => row.shapes.push(Shape::Bullet {
            x: cx,
            y,
            radius: theme.style.font(2.25),
            color: ink,
        }),
        Marker::Number(_) => {
            let size = theme.style.font(14.0);
            let height = theme.style.font(24.0);
            row.shapes.push(Shape::Number(
                Rect::new(left, y - height * 0.5, indent - 6.0, height),
                marker.label(),
                size,
                ink,
            ));
        }
        Marker::Task(done) => {
            let side = marker_width * 0.63;
            let rect = Rect::new(cx - side * 0.5, y - side * 0.5, side, side);
            let color = if done { theme.palette.green } else { ink };
            row.shapes
                .push(Shape::Outline(rect, theme.style.radius(3.0), color));
            if done {
                row.shapes.push(Shape::Check(rect, color));
            }
        }
    }
}
