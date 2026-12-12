//! The bridge returns concatenated outerHTML of tables. Read actual HTML
//! rows and text nodes, never attributes or script contents.
use scraper::{ElementRef, Html};

pub(crate) struct Cell {
    pub text: String,
    pub ambiguous: bool,
    pub opaque: bool,
}

pub(crate) type Table = Vec<Vec<Cell>>;

impl Cell {
    fn read(element: ElementRef<'_>) -> Self {
        let mut ambiguous = ["rowspan", "colspan"]
            .iter()
            .filter_map(|attr| element.attr(attr))
            .any(|value| value.trim() != "1");
        let mut text = String::new();
        let mut opaque = false;
        for node in element.descendants().skip(1) {
            if let Some(child) = node.value().as_element() {
                match child.name() {
                    // The embedded table will also be supplied independently.
                    "table" => {
                        ambiguous = true;
                        break;
                    }
                    "br" | "p" | "div" | "li" | "section" | "hr" => text.push(' '),
                    "img" | "canvas" | "svg" | "object" | "iframe" | "input" => opaque = true,
                    _ => {}
                }
            } else if let Some(value) = node.value().as_text() {
                if node
                    .parent()
                    .and_then(ElementRef::wrap)
                    .is_some_and(|parent| {
                        matches!(
                            parent.value().name(),
                            "script" | "style" | "noscript" | "template"
                        )
                    })
                {
                    continue;
                }
                text.push_str(value);
            }
        }
        let text = text
            .replace(['\u{200b}', '\u{feff}'], "")
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ");
        Self {
            text,
            ambiguous,
            opaque,
        }
    }
}

fn read_row(row: ElementRef<'_>) -> Vec<Cell> {
    row.child_elements()
        .filter(|cell| matches!(cell.value().name(), "th" | "td"))
        .map(Cell::read)
        .collect()
}

fn read_table(table: ElementRef<'_>) -> Table {
    let mut rows = Table::new();
    for section in table.child_elements() {
        match section.value().name() {
            "tr" => rows.push(read_row(section)),
            "tbody" | "thead" | "tfoot" => {
                rows.extend(
                    section
                        .child_elements()
                        .filter(|row| row.value().name() == "tr")
                        .map(read_row),
                );
            }
            _ => {}
        }
    }
    rows
}

pub(crate) fn tables(page: &Html) -> impl Iterator<Item = Table> + '_ {
    page.root_element()
        .descendent_elements()
        .filter(|element| element.value().name() == "table")
        .map(read_table)
}
