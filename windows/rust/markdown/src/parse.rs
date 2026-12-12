//! Flatten CommonMark events into native text and structural blocks. No HTML
//! or URI is interpreted by the paint backend, even for raw HTML events.

use easyddl_paint::Align;
use pulldown_cmark::{Alignment, Event, Options, Parser, Tag, TagEnd};
use std::{mem, ops::Range, sync::Arc};
use url::Url;

/// Match the desktop link policy before handing a target to the host. Require
/// the explicit authority syntax too, since browsers can repair ambiguous URLs.
pub fn web_link(source: &str) -> Option<String> {
    let (scheme, rest) = source.split_once("://")?;
    if !scheme.eq_ignore_ascii_case("https") && !scheme.eq_ignore_ascii_case("http") {
        return None;
    }
    let authority = rest.split(['/', '?', '#']).next()?;
    if authority.is_empty()
        || authority.contains(['@', '%'])
        || source.chars().any(|c| {
            c.is_control() || c.is_whitespace()
                || matches!(c, '\\' | '<' | '>' | '"' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        })
    {
        return None;
    }
    let url = Url::parse(source).ok()?;
    (url.has_host() && url.username().is_empty() && url.password().is_none()).then(|| url.into())
}

#[derive(Default)]
pub(crate) struct Source {
    pub plain: String,
    pub blocks: Vec<Block>,
    pub lists: Vec<List>,
}

pub(crate) struct List {
    pub parent: Option<usize>,
    pub last_number: Option<u64>,
}

pub(crate) struct Block {
    pub quote: usize,
    pub list: Option<usize>,
    pub marker: Option<Marker>,
    pub body: Body,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Marker {
    Bullet,
    Number(u64),
    Task(bool),
}

impl Marker {
    pub fn label(self) -> String {
        match self {
            Self::Bullet => "•".into(),
            Self::Number(n) => format!("{n}."),
            Self::Task(true) => "[x]".into(),
            Self::Task(false) => "[ ]".into(),
        }
    }
}

pub(crate) enum Body {
    Text { level: u8, text: Arc<Inline> },
    Code(Arc<Inline>),
    Rule,
    Table(Table),
}

pub(crate) struct Table {
    pub alignment: Vec<Align>,
    /// Row zero contains the column labels.
    pub rows: Vec<Vec<Arc<Inline>>>,
}

#[derive(Default)]
pub(crate) struct Inline {
    pub text: String,
    pub runs: Vec<Run>,
    pub links: Vec<Target>,
}

pub(crate) struct Run {
    pub range: Range<usize>,
    pub style: Style,
}

pub(crate) struct Target {
    pub range: Range<usize>,
    pub url: String,
}

#[derive(Clone, Copy, Default, PartialEq, Eq)]
pub(crate) struct Style {
    pub bold: bool,
    pub italic: bool,
    pub mono: bool,
    pub strike: bool,
    pub link: bool,
}

impl Inline {
    fn push(&mut self, s: &str, style: Style) {
        let start = self.text.len();
        if s.contains('\0') {
            self.text.push_str(&s.replace('\0', "�"));
        } else {
            self.text.push_str(s);
        }
        if style == Style::default() || s.is_empty() {
            return;
        }
        if let Some(last) = self.runs.last_mut() {
            if last.range.end == start && last.style == style {
                last.range.end = self.text.len();
                return;
            }
        }
        self.runs.push(Run {
            range: start..self.text.len(),
            style,
        });
    }
}

struct ListFrame {
    id: usize,
    next: Option<u64>,
    marker: Option<Marker>,
}

#[derive(Default)]
struct Reader {
    source: Source,
    lists: Vec<ListFrame>,
    quote: usize,
    level: u8,
    code: bool,
    table: Option<Table>,
    current: Inline,
    style: Style,
    styles: Vec<Style>,
    pending: Option<(usize, String)>,
    images: usize,
}

impl Source {
    pub fn parse(input: &str) -> Self {
        let options =
            Options::ENABLE_TABLES | Options::ENABLE_STRIKETHROUGH | Options::ENABLE_TASKLISTS;
        let mut reader = Reader::default();
        for event in Parser::new_ext(input, options) {
            reader.consume(event);
        }
        reader.flush();
        reader.source
    }
}

impl Reader {
    fn consume(&mut self, event: Event<'_>) {
        match event {
            Event::Start(tag) => self.start(tag),
            Event::End(tag) => self.end(tag),
            Event::Text(text) | Event::Html(text) | Event::InlineHtml(text) => {
                self.current.push(&text, self.style)
            }
            Event::Code(text) => self.current.push(
                &text,
                Style {
                    mono: true,
                    ..self.style
                },
            ),
            Event::SoftBreak | Event::HardBreak => self.current.push("\n", self.style),
            Event::Rule => {
                self.flush();
                self.emit(Body::Rule);
            }
            Event::TaskListMarker(done) => {
                if let Some(list) = self.lists.last_mut() {
                    list.marker = Some(Marker::Task(done));
                }
            }
            // The extensions producing these events are disabled.
            Event::InlineMath(_) | Event::DisplayMath(_) | Event::FootnoteReference(_) => {}
        }
    }

    fn start(&mut self, tag: Tag<'_>) {
        match tag {
            Tag::Paragraph | Tag::HtmlBlock => self.flush(),
            Tag::Heading { level, .. } => {
                self.flush();
                self.level = level as u8;
            }
            Tag::CodeBlock(_) => {
                self.flush();
                self.code = true;
            }
            Tag::BlockQuote(_) => {
                self.flush();
                self.quote += 1;
            }
            Tag::List(next) => {
                self.flush();
                let id = self.source.lists.len();
                self.source.lists.push(List {
                    parent: self.list_id(),
                    last_number: next,
                });
                self.lists.push(ListFrame {
                    id,
                    next,
                    marker: None,
                });
            }
            Tag::Item => {
                self.flush();
                if let Some(frame) = self.lists.last_mut() {
                    frame.marker = Some(match frame.next {
                        Some(n) => {
                            self.source.lists[frame.id].last_number = Some(n);
                            frame.next = Some(n.saturating_add(1));
                            Marker::Number(n)
                        }
                        None => Marker::Bullet,
                    });
                }
            }
            Tag::Table(cols) => {
                self.flush();
                self.table = Some(Table {
                    alignment: cols
                        .into_iter()
                        .map(|align| match align {
                            Alignment::None | Alignment::Left => Align::Left,
                            Alignment::Center => Align::Center,
                            Alignment::Right => Align::Right,
                        })
                        .collect(),
                    rows: Vec::new(),
                });
            }
            Tag::TableHead | Tag::TableRow => {
                if let Some(table) = &mut self.table {
                    table.rows.push(Vec::new());
                }
            }
            Tag::Strong | Tag::Emphasis | Tag::Strikethrough => {
                self.styles.push(self.style);
                match tag {
                    Tag::Strong => self.style.bold = true,
                    Tag::Emphasis => self.style.italic = true,
                    _ => self.style.strike = true,
                }
            }
            Tag::Image { .. } => self.images += 1,
            // Image alt text is retained. Discard its destination and suppress
            // links inside the alt text, including nested images.
            Tag::Link { dest_url, .. } if self.images == 0 => {
                if let Some(url) = web_link(&dest_url) {
                    self.pending = Some((self.current.text.len(), url));
                    self.style.link = true;
                }
            }
            _ => {}
        }
    }

    fn end(&mut self, tag: TagEnd) {
        match tag {
            TagEnd::Paragraph | TagEnd::Heading(_) | TagEnd::Item => self.flush(),
            TagEnd::HtmlBlock | TagEnd::CodeBlock => {
                if self.current.text.ends_with('\n') {
                    self.current.text.pop();
                }
                self.flush();
            }
            TagEnd::BlockQuote(_) => {
                self.flush();
                self.quote = self.quote.saturating_sub(1);
            }
            TagEnd::List(_) => {
                self.flush();
                self.lists.pop();
            }
            TagEnd::TableCell => {
                let cell = Arc::new(mem::take(&mut self.current));
                if let Some(row) = self.table.as_mut().and_then(|t| t.rows.last_mut()) {
                    row.push(cell);
                }
            }
            TagEnd::Table => {
                if let Some(table) = self.table.take() {
                    self.emit(Body::Table(table));
                }
            }
            TagEnd::Strong | TagEnd::Emphasis | TagEnd::Strikethrough => {
                self.style = self.styles.pop().unwrap_or_default();
            }
            TagEnd::Image => self.images = self.images.saturating_sub(1),
            TagEnd::Link if self.images == 0 => {
                self.style.link = false;
                if let Some((start, url)) = self.pending.take() {
                    let range = start..self.current.text.len();
                    if !self.current.text[range.clone()].trim().is_empty() {
                        self.current.links.push(Target { range, url });
                    }
                }
            }
            _ => {}
        }
    }

    fn list_id(&self) -> Option<usize> {
        self.lists.last().map(|frame| frame.id)
    }

    fn flush(&mut self) {
        let level = mem::take(&mut self.level);
        if self.code {
            self.code = false;
            let text = Arc::new(mem::take(&mut self.current));
            self.emit(Body::Code(text));
        } else if !self.current.text.is_empty() {
            let text = Arc::new(mem::take(&mut self.current));
            self.emit(Body::Text { level, text });
        }
    }

    fn emit(&mut self, body: Body) {
        let marker = self.lists.last_mut().and_then(|list| list.marker.take());
        let list = self.list_id();
        let plain = &mut self.source.plain;
        if !plain.is_empty() {
            plain.push('\n');
        }
        if let Some(marker) = marker {
            for _ in 1..self.lists.len().min(8) {
                plain.push_str("  ");
            }
            plain.push_str(&marker.label());
            plain.push(' ');
        }
        match &body {
            Body::Text { text, .. } | Body::Code(text) => plain.push_str(&text.text),
            Body::Table(table) => {
                for (r, row) in table.rows.iter().enumerate() {
                    if r > 0 {
                        plain.push('\n');
                    }
                    for (i, cell) in row.iter().enumerate() {
                        if i > 0 {
                            plain.push('\t');
                        }
                        plain.push_str(&cell.text);
                    }
                }
            }
            Body::Rule => {}
        }
        self.source.blocks.push(Block {
            quote: self.quote,
            list,
            marker,
            body,
        });
    }
}
