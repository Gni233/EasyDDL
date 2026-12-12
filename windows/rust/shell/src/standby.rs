//! Compatibility with 0.5.173 DesktopStandby and its old resident.
//! Only fixed verbs, an opaque nonce and bounded numeric arguments cross the
//! handoff. No external commands, links or free-form text are accepted.

use crate::Event;

pub(crate) const MAX_MARKER: usize = 1024;
pub(crate) const MAX_REQUEST: usize = 96;

/// Optional agenda state from an outgoing Java session. Dates are ISO local
/// dates. The host checks screen bounds and item identity before restoring.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SavedView {
    pub date: String,
    pub bounds: (i32, i32, i32, i32),
    pub maximized: bool,
    pub selected_day: Option<String>,
    pub selected_item: Option<(i64, String)>,
    pub opened_from_axis: bool,
    pub show_originals: bool,
    pub axis: (i32, i32),
    pub list: (i32, i32),
    pub detail: (i32, i32),
}

pub(crate) struct Lease {
    token: String,
    rows: Vec<(i64, String)>,
    pub(crate) view: SavedView,
}

enum Verb {
    Row(usize),
    Answer(usize),
    Close,
    Move(i32, i32),
}

pub(crate) struct Request {
    token: String,
    verb: Verb,
}

fn hex(s: &str, len: usize) -> bool {
    s.len() == len
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

fn number(s: &str) -> Option<i32> {
    let n = s.parse().ok()?;
    (-1_000_000..=1_000_000).contains(&n).then_some(n)
}

fn slot(s: &str) -> Option<usize> {
    match s {
        "0" => Some(0),
        "1" => Some(1),
        "2" => Some(2),
        _ => None,
    }
}

impl Request {
    pub(crate) fn from_args(args: &[String]) -> Option<Self> {
        if !(2..=4).contains(&args.len())
            || args
                .iter()
                .any(|arg| arg.len() > MAX_REQUEST || arg.contains(' '))
        {
            return None;
        }
        Self::parse(&args.join(" "))
    }

    pub(crate) fn parse(line: &str) -> Option<Self> {
        if line.len() > MAX_REQUEST || !line.is_ascii() {
            return None;
        }
        let mut fields = line.split(' ');
        let flag = fields.next()?;
        let token = fields.next()?;
        if !hex(token, 32) {
            return None;
        }
        let verb = match flag {
            "--resident-row" => Verb::Row(slot(fields.next()?)?),
            "--resident-answer" => Verb::Answer(slot(fields.next()?)?),
            "--resident-close" => Verb::Close,
            "--resident-move" => Verb::Move(number(fields.next()?)?, number(fields.next()?)?),
            _ => return None,
        };
        fields.next().is_none().then(|| Self {
            token: token.into(),
            verb,
        })
    }

    pub(crate) fn background(&self) -> bool {
        matches!(self.verb, Verb::Close | Verb::Move(..))
    }
}

fn date(s: &str) -> Option<String> {
    let [year, month, day]: [&str; 3] = s.split('-').collect::<Vec<_>>().try_into().ok()?;
    if year.len() != 4
        || month.len() != 2
        || day.len() != 2
        || ![year, month, day]
            .iter()
            .all(|s| s.bytes().all(|b| b.is_ascii_digit()))
    {
        return None;
    }
    let y: i32 = year.parse().ok()?;
    let last = match month {
        "01" | "03" | "05" | "07" | "08" | "10" | "12" => 31,
        "04" | "06" | "09" | "11" => 30,
        "02" if y % 4 == 0 && (y % 100 != 0 || y % 400 == 0) => 29,
        "02" => 28,
        _ => return None,
    };
    (1..=last)
        .contains(&day.parse::<i32>().ok()?)
        .then(|| s.into())
}

fn reference(s: &str) -> Option<(i64, String)> {
    let (id, key) = s.split_once(' ')?;
    let n: i64 = id.parse().ok()?;
    (n > 0 && n.to_string() == id && hex(key, 64)).then(|| (n, key.into()))
}

fn point(s: &str) -> Option<(i32, i32)> {
    let (x, y) = s.split_once(' ')?;
    Some((number(x)?.max(0), number(y)?.max(0)))
}

impl Lease {
    pub(crate) fn parse(text: &str) -> Option<Self> {
        if text.len() > MAX_MARKER || !text.is_ascii() {
            return None;
        }
        let mut lines = text.lines();
        let token = lines.next()?;
        if !hex(token, 32) {
            return None;
        }
        let today = date(lines.next()?)?;
        let [x, y, w, h, state]: [i32; 5] = lines
            .next()?
            .split(' ')
            .map(number)
            .collect::<Option<Vec<_>>>()?
            .try_into()
            .ok()?;
        if !(840..=16384).contains(&w) || !(575..=16384).contains(&h) {
            return None;
        }
        let selected_day = match lines.next()? {
            "-" => None,
            s => Some(date(s)?),
        };
        let selected_item = match lines.next()? {
            "-" => None,
            s => Some(reference(s)?),
        };
        let (axis @ ("0" | "1"), originals @ ("0" | "1")) = lines.next()?.split_once(' ')? else {
            return None;
        };
        let view = SavedView {
            date: today,
            bounds: (x, y, w, h),
            maximized: state & 6 != 0,
            selected_day,
            show_originals: originals == "1" && selected_item.is_some(),
            selected_item,
            opened_from_axis: axis == "1",
            axis: point(lines.next()?)?,
            list: point(lines.next()?)?,
            detail: point(lines.next()?)?,
        };
        let rows: Vec<_> = lines.map(reference).collect::<Option<_>>()?;
        (rows.len() <= 3).then(|| Self {
            token: token.into(),
            rows,
            view,
        })
    }

    pub(crate) fn resolve(&self, request: Request) -> Option<Event> {
        if request.token != self.token {
            return None;
        }
        Some(match request.verb {
            Verb::Row(i) => {
                let (id, evidence_key) = self.rows.get(i)?.clone();
                Event::Open { id, evidence_key }
            }
            Verb::Answer(i) => {
                let (id, evidence_key) = self.rows.get(i)?.clone();
                Event::Answer { id, evidence_key }
            }
            Verb::Close => Event::CloseCard,
            Verb::Move(x, y) => Event::MoveCard { x, y },
        })
    }
}
