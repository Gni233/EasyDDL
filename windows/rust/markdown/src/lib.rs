//! Native Markdown replies for the Windows conversation view.
//! No HTML renderer, external images, network calls or link activation.
#![forbid(unsafe_code)]

mod layout;
mod parse;
mod row;

#[cfg(test)]
mod tests;

use easyddl_appearance::{Palette, Theme};
use easyddl_paint::{Canvas, Rect};
use layout::Layout;
pub use parse::web_link;
use parse::Source;
use std::{
    fmt,
    sync::{Arc, Mutex},
};

/// A single visible fragment of a validated, explicitly marked link.
/// A link wrapping onto another line has another fragment with the same label.
#[derive(Clone, Debug, PartialEq)]
pub struct Link {
    pub rect: Rect,
    pub label: String,
    pub url: String,
}

/// Parse an answer once, retaining its most recent measured layout across
/// scrolling, viewport movement and repeated frames. Clones share this cache.
#[derive(Clone)]
pub struct Document(Arc<Inner>);

struct Inner {
    source: Source,
    cached: Mutex<Option<(Key, Arc<Layout>)>>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct Key {
    width: u32,
    palette: Palette,
    text: i32,
    spacing: i32,
    corners: i32,
}

impl fmt::Debug for Document {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Document")
            .field("blocks", &self.0.source.blocks.len())
            .field("bytes", &self.0.source.plain.len())
            .finish_non_exhaustive()
    }
}

impl Document {
    pub fn parse(markdown: &str) -> Self {
        Self(Arc::new(Inner {
            source: Source::parse(markdown),
            cached: Mutex::new(None),
        }))
    }

    /// Accessible reading order, including alternate text, list markers and
    /// tab-delimited table cells. Link destinations stay separate from labels.
    pub fn plain(&self) -> &str {
        &self.0.source.plain
    }

    pub fn height(&self, canvas: &Canvas, theme: &Theme, width: f32) -> f32 {
        self.layout(canvas, theme, width).map_or(0.0, |l| l.height)
    }

    /// Draw in an active frame. Both bounds and clip are client coordinates in
    /// logical pixels. Only the host may activate returned links on a user event.
    pub fn draw(&self, canvas: &Canvas, theme: &Theme, bounds: Rect, clip: Rect) -> Vec<Link> {
        if !valid(bounds) || !valid(clip) {
            return Vec::new();
        }
        let visible = bounds.intersect(clip);
        if !valid(visible) {
            return Vec::new();
        }
        self.layout(canvas, theme, bounds.w)
            .map_or_else(Vec::new, |layout| layout.draw(canvas, bounds, visible))
    }

    fn layout(&self, canvas: &Canvas, theme: &Theme, width: f32) -> Option<Arc<Layout>> {
        if !width.is_finite() || width <= 0.0 {
            return None;
        }
        let key = Key {
            width: width.to_bits(),
            palette: theme.palette,
            text: theme.style.text,
            spacing: theme.style.spacing,
            corners: theme.style.corners,
        };
        let cache = || self.0.cached.lock().unwrap_or_else(|e| e.into_inner());
        if let Some((saved, layout)) = &*cache() {
            if *saved == key {
                return Some(layout.clone());
            }
        }
        // Do not hold a document lock across DirectWrite calls.
        let layout = Arc::new(Layout::new(canvas, theme, width, &self.0.source));
        *cache() = Some((key, layout.clone()));
        Some(layout)
    }
}

fn valid(b: Rect) -> bool {
    b.w > 0.0 && b.h > 0.0 && b.right().is_finite() && b.bottom().is_finite()
}
