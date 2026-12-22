//! Shared presentation contract. No disk, network or notifications during paint.
use chrono::NaiveDate;
use easyddl_conversation::ButtonId;
use easyddl_engine::{EditItem, Sample};
pub(crate) use easyddl_surface::*;
use std::{hash::Hash, time::Instant};

pub(crate) type Ui<'a> = Scene<'a, Act>;
pub(crate) const AXIS: u32 = 1;
pub(crate) const LIST: u32 = 2;
pub(crate) const READER: u32 = 3;
pub(crate) const ANSWER_PANE: u32 = 4;
pub(crate) const THREAD: u32 = 5;
pub(crate) const SOURCES: u32 = 6;
pub(crate) const CONNECTION: u32 = 7;
pub(crate) const PREFERENCES: u32 = 8;
pub(crate) const POPUP: u32 = 9;
pub(crate) const HISTORY: u32 = 10;
pub(crate) const MORE: u32 = 11;

pub(crate) const SEARCH: u32 = 100;
pub(crate) const COMPOSER: u32 = 101;
pub(crate) const VALUE: u32 = 102;
pub(crate) const FORM_2: u32 = 103;
pub(crate) const PASSWORD: u32 = 105;
pub(crate) const FEEDBACK: u32 = 106;
pub(crate) const PROMPT: u32 = 107;
pub(crate) fn answer_field(id: i64) -> u32 {
    (id_of(("answer", id)) & 0x0fff_ffff) + 300
}

pub(crate) struct Time {
    origin: Instant,
}
impl Time {
    pub(crate) fn new() -> Self {
        Self {
            origin: Instant::now(),
        }
    }
    pub(crate) fn now(&self) -> i64 {
        self.origin.elapsed().as_millis() as i64
    }
}

pub(crate) fn wall() -> i64 {
    chrono::Utc::now().timestamp_millis()
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash)]
pub(crate) enum Page {
    #[default]
    Agenda,
    Intake,
    Health,
}
impl Page {
    pub(crate) const ALL: [Self; 3] = [Self::Agenda, Self::Intake, Self::Health];
    pub(crate) fn icon(self) -> Icon {
        match self {
            Self::Agenda => Icon::Agenda,
            Self::Intake => Icon::Import,
            Self::Health => Icon::Sources,
        }
    }
    pub(crate) fn title(self) -> &'static str {
        match self {
            Self::Agenda => "事项",
            Self::Intake => "汇入",
            Self::Health => "来源",
        }
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash)]
pub(crate) enum Section {
    #[default]
    General,
    Assistant,
    Sync,
    About,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum EditKind {
    Done(bool),
    Delete,
    Correct,
    Remind,
    Combine,
    Ask,
    Activity,
    OpenLink,
    ClearTime,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum WorkAct {
    Attach,
    Save,
    Submit,
    Platform,
    Inline,
    Summary,
    File(usize),
    Image(usize),
    Download(usize),
    Remove(usize),
    Refresh,
    Review,
    Archive,
    CopyPath(usize, usize),
    RetryDraft,
    RetryImage(usize),
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum Pref {
    Card,
    Pin,
    FindCard,
    Startup,
    Replay,
    Theme(usize),
    ResetStyle,
    ReadingOptions,
    TextScale(i32),
    InterfaceMotion,
    Model,
    Usage,
    Prompt,
    Tone(usize),
    ModelTest,
    ModelSave,
    ModelRemove,
    PromptSave,
    PromptReset,
    Login,
    FinishSetup,
    SyncNow,
    Key,
    Restore,
    Disconnect,
    CancelLogin,
    Feedback,
    AddImages,
    RemoveImage(usize),
    SendFeedback,
    AutomaticUpdate,
    ManualUpdate,
    Notes,
    DownloadInstall,
    Download,
    Ignore,
    HideNotice,
    Project,
    Recovery,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum Guide {
    Connect,
    Next,
    Previous,
    Skip,
    TryDemo,
    DesktopCard,
    Reminder,
    OpenSources,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum Compose {
    Reset,
    More,
    Mode,
    Send,
    Option(usize),
    Reply(ButtonId),
    Copy(u64),
    Link(u64, usize),
    Memory,
    Rules,
    Fill,
    Manual,
    ContextOff,
    JumpEnd,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum Demo {
    Load,
    Clear,
    Change,
}
impl Demo {
    pub(crate) fn command(self) -> Sample {
        match self {
            Self::Load => Sample::Load,
            Self::Clear => Sample::Clear,
            Self::Change => Sample::Reschedule,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub(crate) enum Act {
    Page(Page),
    Settings(Section),
    Pref(Pref),
    Guide(Guide),
    Demo(Demo),
    Compose(Compose),
    Search,
    ClearSearch,
    ResetFilter,
    CheckAll,
    Sources,
    LinkCampus,
    SwitchList,
    AcceptCard,
    HideCard,
    Pick(i64),
    Locate(i64),
    Day(NaiveDate, bool),
    Item(i64, EditKind),
    Work(i64, WorkAct),
    More(i64),
    ToggleEvidence(i64),
    CopyText(i64, usize),
    Combine(i64, i64),
    UpdateList,
    MarkUpdates(i64),
    Source(u32),
    SourceAction(u32, usize, u32),
    Manage,
    Dismiss,
    SubmitDialog,
    CopyDialog,
    Choice(usize),
    DismissToast,
    Undo,
    RetryRecovery,
    RestoreRecovery,
}
#[derive(Default)]
pub(crate) struct Navigate {
    pub(crate) page: Page,
    pub(crate) before: Page,
    pub(crate) started: i64,
}
impl Navigate {
    pub(crate) fn set(&mut self, next: Page, now: i64) {
        if self.page != next {
            self.before = self.page;
            self.page = next;
            self.started = now;
        }
    }
    pub(crate) fn shift(&self, s: &mut Ui<'_>) -> f32 {
        if !s.motion || self.before == self.page {
            return 0.;
        }
        let f = (s.now - self.started) as f32 / 175.;
        if f >= 1. {
            return 0.;
        }
        s.map.animate = true;
        // Keep all text and native editor positions on the physical pixel
        // grid. A small translation avoids changing glyph metrics in transit.
        let dir = if (self.page as u8) > (self.before as u8) {
            1.
        } else {
            -1.
        };
        ((1. - ease_out(f)) * 14. * dir).round()
    }
}
pub(crate) fn field(id: u32, kind: Kind, label: &str, value: &str) -> Edit {
    Edit {
        id,
        kind,
        text: value.to_owned(),
        label: label.to_owned(),
        ..Default::default()
    }
}
pub(crate) fn button_flow(
    s: &mut Ui<'_>,
    b: Rect,
    choices: impl IntoIterator<Item = (Act, String, Tone)>,
    gap: f32,
    height: f32,
) -> f32 {
    let mut x = b.x;
    let mut y = b.y;
    let mut bottom = b.y;
    for (a, label, tone) in choices {
        let w = s.button_width(&label, None).min(b.w);
        if x > b.x && x + w > b.right() + 0.5 {
            x = b.x;
            y += height + gap;
        }
        let b = rect(x, y, w, height);
        s.button(b, a, &label, tone);
        x += w + gap;
        bottom = b.bottom();
    }
    bottom
}

pub(crate) struct Toast {
    pub(crate) text: String,
    pub(crate) error: bool,
    pub(crate) undo: Option<EditItem>,
    pub(crate) since: i64,
    pub(crate) until: i64,
}
impl Toast {
    pub(crate) fn new(text: String, error: bool, undo: Option<EditItem>, now: i64) -> Self {
        let duration = if error || undo.is_some() {
            7200
        } else {
            (text.chars().count() as i64 * 140).clamp(2900, 6200)
        };
        Self {
            text,
            error,
            undo,
            since: now,
            until: now + duration,
        }
    }
    pub(crate) fn draw(&self, s: &mut Ui<'_>, y: f32) {
        if s.now >= self.until {
            return;
        }
        let p = s.p;
        let w = (s.text_width(&self.text, 14., 500) + if self.undo.is_some() { 145. } else { 90. })
            .min((s.root.w - 32.).min(570.))
            .max(168.);
        let text_width = w - if self.undo.is_some() { 136. } else { 82. };
        let time = (s.now - self.since) as f32 / 140.;
        let m = if s.motion && time < 1. {
            s.map.animate = true;
            (1. - ease_out(time)) * 7.
        } else {
            0.
        };
        let h =
            s.c.wrapped(&self.text, text_width, s.sz(14.), 500, s.sz(21.))
                .h
                .min(s.sz(84.));
        let b = rect(
            s.root.right() - w - 18.,
            y + m.round(),
            w,
            (h + 22.).max(48.),
        );
        let r = s.rad(14.);
        s.c.shadow(b, r, 16., 4., 0.17);
        s.c.fill(b, r, p.surface);
        s.c.stroke(b, r, p.edge, 1.);
        let icon = if self.error { Icon::Alert } else { Icon::Check };
        icon.draw(
            s.c,
            rect(b.x + 14., b.cy() - 9., 18., 18.),
            if self.error { p.urgent_text } else { p.body },
        );
        let title = rect(b.x + 41., b.cy() - h * 0.5, text_width, h);
        s.c.paragraph(
            title,
            &self.text,
            s.sz(14.),
            500,
            s.sz(21.),
            p.body,
            Align::Left,
        );
        s.accessible(title, &self.text);
        if self.undo.is_some() {
            s.button(
                rect(b.right() - 92., b.cy() - 16., 52., 32.),
                Act::Undo,
                "撤销",
                Tone::On,
            );
        }
        s.glyph(
            rect(b.right() - 36., b.cy() - 15., 30., 30.),
            Act::DismissToast,
            Icon::Close,
            "关闭提示",
            Tone::Subtle,
            16.,
        );
    }
}
