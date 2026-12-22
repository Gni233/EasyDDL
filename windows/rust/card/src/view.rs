use crate::placement::{Bounds, Point, Scale};
use easyddl_reminders::CardRow;
use std::rc::Rc;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;

pub const TITLE: &str = "最近截止";
pub(crate) const EMPTY: &str = "暂无可显示的近期事项";
pub(crate) fn time_note(row: &CardRow) -> &str {
    if row.all_day {
        "全天"
    } else if row.deadline.time.is_none() {
        "时刻待确认"
    } else {
        ""
    }
}
pub(crate) const OPEN: &str = "打开事项列表";
pub(crate) const WIDTH: i32 = 314;
pub(crate) const LIMIT: usize = 3;
pub(crate) const HEADER: i32 = 40;
pub(crate) const ROW: i32 = 48;
pub(crate) const MAIN_LINE: f32 = 25.;
pub(crate) const SECOND_LINE: f32 = 19.;
pub(crate) const ARROW: i32 = 270;

/// Role colors use the same 0xRRGGBB format as the main application.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Theme {
    pub surface: u32,
    pub edge: u32,
    pub ink: u32,
    pub muted: u32,
    pub urgent: u32,
    pub text: i32,
    pub corners: i32,
}

impl Theme {
    pub const LIGHT: Self = Self::palette(easyddl_appearance::LIGHT);
    pub const DARK: Self = Self::palette(easyddl_appearance::DARK);
    pub const LIME: Self = Self {
        surface: 0xfffffa,
        edge: 0xd6ddb5,
        ink: 0x242c16,
        muted: 0x5a633f,
        ..Self::LIGHT
    };

    const fn palette(p: easyddl_appearance::Palette) -> Self {
        Self {
            surface: p.surface,
            edge: p.edge,
            ink: p.ink,
            muted: p.muted,
            urgent: p.urgent_text,
            text: 100,
            corners: 100,
        }
    }

    pub fn size(self, base: f32) -> f32 {
        base * self.text.clamp(100, 120) as f32 / 100.
    }

    pub fn radius(self, base: f32) -> f32 {
        base * self.corners.clamp(0, 150) as f32 / 100.
    }
}

impl From<&easyddl_appearance::Theme> for Theme {
    fn from(theme: &easyddl_appearance::Theme) -> Self {
        Self {
            text: theme.style.text,
            corners: theme.style.corners,
            ..Self::palette(theme.palette)
        }
    }
}

impl Default for Theme {
    fn default() -> Self {
        Self::LIGHT
    }
}

#[derive(Clone, Default)]
pub(crate) struct View {
    pub rows: Rc<[CardRow]>,
    pub countdown: String,
    pub theme: Theme,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Action {
    Summary(usize),
    Submission(usize),
    Open,
    Close,
}

impl Action {
    pub const ALL: [Self; 8] = [
        Self::Summary(0),
        Self::Submission(0),
        Self::Summary(1),
        Self::Submission(1),
        Self::Summary(2),
        Self::Submission(2),
        Self::Open,
        Self::Close,
    ];

    pub fn id(self) -> i32 {
        match self {
            Self::Summary(i) => 101 + 2 * i as i32,
            Self::Submission(i) => 102 + 2 * i as i32,
            Self::Open => 107,
            Self::Close => 108,
        }
    }

    pub fn from_id(id: i32) -> Option<Self> {
        Self::ALL.into_iter().find(|action| action.id() == id)
    }

    pub fn active(self, count: usize) -> bool {
        match self {
            Self::Summary(i) | Self::Submission(i) => i < count,
            Self::Open => count == 0,
            Self::Close => true,
        }
    }

    pub fn name(self, rows: &[CardRow]) -> String {
        match self {
            Self::Summary(i) => {
                let row = &rows[i];
                let course = if row.course.is_empty() {
                    String::new()
                } else {
                    format!("，课程：{}", row.course)
                };
                let note = time_note(row);
                let time = if !note.is_empty() {
                    format!("，{note}")
                } else {
                    String::new()
                };
                format!(
                    "{}{course}，截止：{}{time}，打开事项摘要",
                    row.title, row.deadline_label
                )
            }
            Self::Submission(i) if !rows[i].can_submit => {
                format!("打开事项详情，{}，暂无提交入口", rows[i].title)
            }
            Self::Submission(i) => format!("打开提交页，{}", rows[i].title),
            Self::Open => format!("{EMPTY}，{OPEN}"),
            Self::Close => "关闭桌面卡片".into(),
        }
    }

    pub fn tooltip(self, rows: &[CardRow]) -> Option<String> {
        match self {
            Self::Submission(i) if !rows[i].can_submit => {
                Some(format!("暂无提交入口，打开「{}」的详情", rows[i].title))
            }
            Self::Submission(i) => Some(format!("打开「{}」的提交入口", rows[i].title)),
            Self::Close => Some("关闭后可在「设置 → 桌面与启动」重新开启".into()),
            _ => None,
        }
    }

    /// Keep keyboard focus with the evidence reference through a row reorder.
    pub fn remap(self, old: &[CardRow], new: &[CardRow]) -> Option<Self> {
        match self {
            Self::Summary(i) | Self::Submission(i) => {
                let row = old.get(i)?;
                let index = new.iter().position(|candidate| {
                    candidate.id == row.id && candidate.evidence_key == row.evidence_key
                })?;
                Some(if matches!(self, Self::Summary(_)) {
                    Self::Summary(index)
                } else {
                    Self::Submission(index)
                })
            }
            _ => self.active(new.len()).then_some(self),
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub(crate) enum Hit {
    #[default]
    Outside,
    Surface,
    Header,
    Action(Action),
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub(crate) struct Interaction {
    pub hover: Hit,
    pub pressed: Option<Action>,
    pub focused: Option<Action>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Layout {
    pub scale: Scale,
    pub count: usize,
}

impl Layout {
    pub fn new(scale: Scale, count: usize) -> Self {
        Self {
            scale,
            count: count.min(LIMIT),
        }
    }

    pub fn height_dip(count: usize) -> i32 {
        if count == 0 {
            108
        } else {
            HEADER + ROW * count.min(LIMIT) as i32 + 8
        }
    }

    pub fn width(self) -> i32 {
        self.scale.px(WIDTH)
    }
    pub fn height(self) -> i32 {
        self.scale.px(Self::height_dip(self.count))
    }

    pub fn rect(self, action: Action) -> Bounds {
        let (x, y, right, bottom) = match action {
            Action::Close => (274, 7, 305, 38),
            Action::Open => (10, 64, WIDTH - 10, 101),
            Action::Summary(i) => (
                5,
                HEADER + ROW * i as i32,
                ARROW,
                HEADER + ROW * (i + 1) as i32,
            ),
            Action::Submission(i) => (
                ARROW,
                HEADER + ROW * i as i32,
                WIDTH - 5,
                HEADER + ROW * (i + 1) as i32,
            ),
        };
        let px = |v| self.scale.px(v);
        Bounds::new(px(x), px(y), px(right) - px(x), px(bottom) - px(y))
    }

    pub fn hit(self, point: Point) -> Hit {
        if !Bounds::new(0, 0, self.width(), self.height()).contains(point) {
            return Hit::Outside;
        }
        if let Some(action) = self.buttons().find(|a| self.rect(*a).contains(point)) {
            return Hit::Action(action);
        }
        if point.y < self.scale.px(HEADER) {
            Hit::Header
        } else {
            Hit::Surface
        }
    }

    pub fn buttons(self) -> impl DoubleEndedIterator<Item = Action> {
        Action::ALL
            .into_iter()
            .filter(move |a| a.active(self.count))
    }

    pub fn first(self) -> Action {
        if self.count == 0 {
            Action::Open
        } else {
            Action::Summary(0)
        }
    }

    pub fn navigate(self, from: Option<Action>, key: u16, shift: bool) -> Option<Action> {
        use Action::*;
        let current = from.filter(|a| a.active(self.count));
        let tab = |reverse: bool| {
            if reverse {
                self.buttons()
                    .take_while(|a| Some(*a) != current)
                    .last()
                    .unwrap_or(Close)
            } else {
                self.buttons()
                    .skip_while(|a| Some(*a) != current)
                    .nth(1)
                    .unwrap_or_else(|| self.first())
            }
        };
        Some(match key {
            VK_TAB => tab(shift),
            VK_HOME => self.first(),
            VK_END => Close,
            VK_LEFT => match current {
                Some(Submission(i)) => Summary(i),
                _ => tab(true),
            },
            VK_RIGHT => match current {
                Some(Summary(i)) => Submission(i),
                _ => tab(false),
            },
            VK_UP | VK_DOWN => {
                let delta = if key == VK_UP { -1 } else { 1 };
                match current {
                    Some(Summary(i) | Submission(i)) => {
                        let index = i as i32 + delta;
                        if !(0..self.count as i32).contains(&index) {
                            Close
                        } else if matches!(current, Some(Summary(_))) {
                            Summary(index as usize)
                        } else {
                            Submission(index as usize)
                        }
                    }
                    Some(Close) if delta < 0 && self.count > 0 => Summary(self.count - 1),
                    Some(Open) => Close,
                    _ => self.first(),
                }
            }
            _ => return None,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use Action::*;

    #[test]
    fn fractional_scaling_keeps_touching_targets_distinct() {
        for dpi in [96, 120, 144, 168, 192, 288, 384] {
            let layout = Layout::new(Scale::new(dpi), 3);
            for action in layout.buttons() {
                let bounds = layout.rect(action);
                assert_eq!(layout.hit(bounds.origin()), Hit::Action(action));
                assert_eq!(
                    layout.hit(Point {
                        x: bounds.x + bounds.w - 1,
                        y: bounds.y + bounds.h - 1
                    }),
                    Hit::Action(action)
                );
                assert_eq!(Action::from_id(action.id()), Some(action));
            }
            for i in 0..3 {
                let left = layout.rect(Summary(i));
                let right = layout.rect(Submission(i));
                assert_eq!(left.x + left.w, right.x);
            }
            assert_eq!(layout.hit(Point { x: -1, y: 0 }), Hit::Outside);
            assert_eq!(layout.hit(Point { x: 15, y: 12 }), Hit::Header);
        }
    }

    #[test]
    fn two_line_card_keeps_text_bands_inside_scaled_clickable_rows() {
        let large = Theme { text: 120, ..Theme::LIGHT };
        assert!(large.size(15.) < MAIN_LINE);
        assert!(large.size(12.) < SECOND_LINE);
        for dpi in [96, 120, 144, 168, 192, 288] {
            let l = Layout::new(Scale::new(dpi), LIMIT);
            for index in 0..LIMIT {
                let row = l.rect(Summary(index));
                let content_bottom =
                    l.scale.px(HEADER + ROW * index as i32 + (MAIN_LINE + SECOND_LINE) as i32);
                assert!(content_bottom < row.y + row.h);
                assert_eq!(row, Bounds::new(row.x, l.rect(Submission(index)).y, row.w, l.rect(Submission(index)).h));
            }
        }
    }

    #[test]
    fn keyboard_reaches_every_action_in_both_directions() {
        for count in 0..=LIMIT {
            let layout = Layout::new(Scale::new(96), count);
            let expected: Vec<_> = layout.buttons().collect();
            let mut selected = None;
            for &action in &expected {
                selected = layout.navigate(selected, VK_TAB, false);
                assert_eq!(selected, Some(action));
            }
            assert_eq!(
                layout.navigate(selected, VK_TAB, false),
                Some(layout.first())
            );
            selected = None;
            for &action in expected.iter().rev() {
                selected = layout.navigate(selected, VK_TAB, true);
                assert_eq!(selected, Some(action));
            }
        }
        let layout = Layout::new(Scale::new(96), 3);
        assert_eq!(
            layout.navigate(Some(Submission(1)), VK_UP, false),
            Some(Submission(0))
        );
        assert_eq!(
            layout.navigate(Some(Summary(2)), VK_RIGHT, false),
            Some(Submission(2))
        );
        assert_eq!(
            layout.navigate(Some(Summary(2)), VK_DOWN, false),
            Some(Close)
        );
    }
}
