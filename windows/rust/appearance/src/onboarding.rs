use crate::{preferences::optional_text, spotlight};
use easyddl_domain::Item;
use easyddl_store::atomic_write;
use std::{
    fs,
    path::{Path, PathBuf},
};

const COMPLETED: &str = "onboarding.completed";
const IN_PROGRESS: &str = "onboarding.inprogress";
const SAVED_STEP: &str = "onboarding.step";

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Step {
    #[default]
    AddHomework,
    DesktopCard,
    Reminder,
    Done,
}

impl Step {
    pub fn next(self) -> Self {
        match self {
            Self::AddHomework => Self::DesktopCard,
            Self::DesktopCard => Self::Reminder,
            Self::Reminder | Self::Done => Self::Done,
        }
    }

    pub fn previous(self) -> Self {
        match self {
            Self::AddHomework | Self::DesktopCard => Self::AddHomework,
            Self::Reminder => Self::DesktopCard,
            Self::Done => Self::Reminder,
        }
    }

    pub fn resume(mut self, evidence: Evidence) -> Self {
        while self != Self::Done && evidence.satisfies(self) {
            self = self.next();
        }
        self
    }

    pub fn parse(value: &str, fallback: Self) -> Self {
        match value.trim().to_ascii_lowercase().replace('-', "_").as_str() {
            "add_homework" => Self::AddHomework,
            "desktop_card" => Self::DesktopCard,
            "reminder" => Self::Reminder,
            "done" => Self::Done,
            _ => fallback,
        }
    }

    pub fn write(self) -> &'static str {
        match self {
            Self::AddHomework => "add_homework\n",
            Self::DesktopCard => "desktop_card\n",
            Self::Reminder => "reminder\n",
            Self::Done => "done\n",
        }
    }

    pub fn title(self) -> &'static str {
        match self {
            Self::AddHomework => spotlight::HEADING,
            Self::DesktopCard => "开启桌面卡片",
            Self::Reminder => "接收群聊通知",
            Self::Done => "最近截止",
        }
    }

    pub fn description(self, summary: &Summary) -> String {
        match self {
            Self::AddHomework => spotlight::EXPLANATION.into(),
            Self::DesktopCard => "关掉主窗口后，桌面上仍能看到最近的截止时间。".into(),
            Self::Reminder => "允许读取系统通知后，才能从微信和 QQ 通知中汇入作业。".into(),
            Self::Done => summary.completion_text("通知读取"),
        }
    }
}

/// Facts from the app. Windows requires the listener to be running *and*
/// notification access to be allowed for the reminder step to count.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Evidence {
    pub homework_added: bool,
    pub desktop_card: bool,
    pub reminder: bool,
}

impl Evidence {
    pub fn from_items(items: &[Item], desktop_card: bool, reminder: bool) -> Self {
        Self {
            homework_added: items.iter().any(|i| !i.sample),
            desktop_card,
            reminder,
        }
    }

    pub fn satisfies(self, step: Step) -> bool {
        match step {
            Step::AddHomework => self.homework_added,
            Step::DesktopCard => self.desktop_card,
            Step::Reminder => self.reminder,
            Step::Done => true,
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Summary {
    pub homework_count: usize,
    pub nearest_deadline: String,
    pub desktop_card: bool,
    pub reminder: bool,
}

impl Summary {
    pub fn from_items(
        items: &[Item],
        desktop_card: bool,
        reminder: bool,
        format_date: impl FnOnce(i64) -> String,
    ) -> Self {
        let real = items.iter().filter(|item| !item.sample);
        let homework_count = real.clone().count();
        let nearest_deadline = real
            .filter(|item| !item.closed())
            .filter_map(|item| item.due)
            .min()
            .map(format_date)
            .unwrap_or_default();
        Self {
            homework_count,
            nearest_deadline,
            desktop_card,
            reminder,
        }
    }

    fn deadline(&self) -> &str {
        if self.homework_count == 0 || self.nearest_deadline.trim().is_empty() {
            "暂无"
        } else {
            self.nearest_deadline.trim()
        }
    }

    pub fn homework_text(&self) -> String {
        format!("作业 {} 项 · {}", self.homework_count, self.nearest_text())
    }

    pub fn nearest_text(&self) -> String {
        format!("最近截止：{}", self.deadline())
    }

    pub fn card_text(&self) -> &'static str {
        if self.desktop_card {
            "桌面卡片已开启"
        } else {
            "桌面卡片未设置"
        }
    }

    pub fn reminder_text(&self) -> &'static str {
        if self.reminder {
            "系统提醒已开启"
        } else {
            "系统提醒未设置"
        }
    }

    pub fn status_line(&self) -> String {
        format!("{} · {}", self.card_text(), self.reminder_text())
    }

    pub fn completion_text(&self, permission: &str) -> String {
        let state = |enabled| if enabled { "已开启" } else { "未设置" };
        format!(
            "作业{}项 · 最近{}\n卡片{} · {permission}{}",
            self.homework_count,
            self.deadline(),
            state(self.desktop_card),
            state(self.reminder)
        )
    }
}

/// Owns first-run persistence. Replaying from settings is entirely in memory.
#[derive(Debug)]
pub struct Onboarding {
    dir: PathBuf,
    active: bool,
    replay: bool,
    reviewing: bool,
    step: Step,
}

impl Onboarding {
    /// Never starts a tour for an existing inbox unless a previous first run
    /// was interrupted. This read is safe for hidden startup.
    pub fn read(dir: &Path, inbox_existed: bool) -> Self {
        let active = !dir.join(COMPLETED).is_file()
            && (dir.join(IN_PROGRESS).is_file()
                || !inbox_existed && !dir.join("inbox.properties").exists());
        let step = optional_text(&dir.join(SAVED_STEP))
            .ok()
            .flatten()
            .map(|value| Step::parse(&value, Step::default()))
            .unwrap_or_default();
        Self {
            dir: dir.to_owned(),
            active,
            replay: false,
            reviewing: false,
            step,
        }
    }

    pub fn active(&self) -> bool {
        self.active
    }

    pub fn replaying(&self) -> bool {
        self.replay
    }

    pub fn completed(&self) -> bool {
        self.dir.join(COMPLETED).is_file()
    }

    pub fn step(&self) -> Step {
        self.step
    }

    pub fn can_continue(&self, evidence: Evidence) -> bool {
        self.active && (self.replay || evidence.satisfies(self.step))
    }

    /// Mark the guide visible before any import can create the inbox.
    pub fn enter(&mut self, evidence: Evidence) -> Result<(), String> {
        if self.active && !self.replay {
            atomic_write(&self.dir.join(IN_PROGRESS), b"true\n")
                .map_err(|_| "首次使用引导的进度暂时无法保存。")?;
            self.refresh(evidence)?;
        }
        Ok(())
    }

    /// A manual Back to a completed step must survive subsequent timer ticks.
    pub fn refresh(&mut self, evidence: Evidence) -> Result<bool, String> {
        if !self.active || self.replay || self.reviewing && evidence.satisfies(self.step) {
            return Ok(false);
        }
        self.move_to(self.step.resume(evidence), false)
    }

    pub fn advance(&mut self, evidence: Evidence) -> Result<bool, String> {
        if !self.can_continue(evidence) || self.step == Step::Done {
            return Ok(false);
        }
        self.move_to(self.step.next(), false)
    }

    pub fn back(&mut self, evidence: Evidence) -> Result<bool, String> {
        let previous = self.step.previous();
        self.move_to(previous, evidence.satisfies(previous))
    }

    pub fn skip_step(&mut self) -> Result<bool, String> {
        self.move_to(self.step.next(), false)
    }

    pub fn skip_to_done(&mut self) -> Result<bool, String> {
        self.move_to(Step::Done, false)
    }

    fn move_to(&mut self, step: Step, reviewing: bool) -> Result<bool, String> {
        if !self.active {
            return Ok(false);
        }
        let changed = step != self.step;
        if changed && !self.replay {
            atomic_write(&self.dir.join(SAVED_STEP), step.write().as_bytes())
                .map_err(|_| "引导进度暂时无法保存，请稍后重试。")?;
        }
        self.reviewing = reviewing;
        self.step = step;
        Ok(changed)
    }

    /// Use for both Finish and Skip. Keep the guide open if the completion
    /// marker failed so the user can retry without losing their place.
    pub fn finish(&mut self) -> Result<(), String> {
        if !self.active {
            return Ok(());
        }
        if !self.replay {
            if !self.completed() {
                atomic_write(&self.dir.join(COMPLETED), b"true\n")
                    .map_err(|_| "无法保存首次使用设置，请稍后重试。")?;
            }
            // A stale in-progress flag is harmless after a durable completion.
            let _ = fs::remove_file(self.dir.join(IN_PROGRESS));
        }
        self.active = false;
        self.replay = false;
        self.reviewing = false;
        Ok(())
    }

    pub fn replay(&mut self) {
        if !self.active {
            self.active = true;
            self.replay = true;
            self.reviewing = false;
            self.step = Step::AddHomework;
        }
    }
}
