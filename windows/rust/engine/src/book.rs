//! One writer and exactly one last-published value. No network reader keeps
//! a lock while waiting. Failed disk writes restore the previous revision and
//! never advance cursors or publish a speculative update to the UI.
use super::{Change, EditItem};
use easyddl_actions as actions;
use easyddl_domain::Inbox;
use easyddl_reminders as reminders;
use easyddl_store as store;
use std::{path::Path, sync::Arc};

pub(crate) struct Book {
    pub value: Inbox,
    pub published: Arc<Inbox>,
    pub recovery: Option<store::Recovery>,
}
impl Book {
    pub fn open(root: &Path) -> Result<Self, String> {
        let store::Loaded { inbox, recovery } = store::load_with_recovery(root)?;
        Ok(Self {
            value: inbox.clone(),
            published: Arc::new(inbox),
            recovery,
        })
    }
    pub fn rollback(&mut self) {
        self.value.clone_from(&self.published);
    }
    pub fn commit(&mut self, root: &Path) -> Result<bool, String> {
        if self.value == *self.published {
            return Ok(false);
        }
        if self.recovery.is_some() {
            self.rollback();
            return Err("正在保护原始文件，请先处理数据恢复。".into());
        }
        if let Err(error) = store::save(root, &self.value) {
            self.rollback();
            return Err(error);
        }
        self.published = Arc::new(self.value.clone());
        Ok(true)
    }
    pub fn restore(&self, root: &Path) -> Result<(), String> {
        let backup = self.recovery.as_ref().ok_or("当前没有需要恢复的事项。")?;
        store::save_recovered(root, &self.value, backup)
    }
    pub fn edit(&mut self, request: EditItem, now: i64) -> Result<EditResult, String> {
        let EditItem {
            id,
            action,
            observed,
        } = request;
        let item = self.value.item(id).ok_or(STALE)?;
        if Some(item) != observed.item(id) {
            return Err(STALE.into());
        }
        let mut undo = None;
        let mut removed = None;
        let mut select = None;
        let label = match action {
            Change::Done(done) => {
                if !actions::set_done(&mut self.value, id, done, now)? {
                    return Err(STALE.into());
                }
                undo = Some(Change::Done(!done));
                if done {
                    "已标记为已处理"
                } else {
                    "已恢复为待办"
                }
            }
            Change::Delete => {
                removed = Some(item.link.clone());
                if !actions::delete(&mut self.value, id, now) {
                    return Err(STALE.into());
                }
                "事项已删除"
            }
            Change::Correct(raw) => {
                let item = self.value.item_mut(id).ok_or(STALE)?;
                if !easyddl_dates::correct(item, &raw, now)? {
                    return Err("截止时间没有变化。".into());
                }
                actions::mark_changes(&self.published, &mut self.value, now);
                "已更新截止时间"
            }
            Change::Remind(minutes) => {
                let target = reminders::reminder_target(&self.value, item, now)
                    .ok_or("确认完整的截止时间后就能设置提醒。")?;
                let previous = target.previous;
                let edit = reminders::AgendaReminder::new(minutes, None)?;
                if !reminders::apply_reminder(&mut self.value, &[target], &edit, now)? {
                    return Err("提醒时间未改变。".into());
                }
                undo = Some(Change::Remind(previous));
                "已更新提醒"
            }
            Change::Combine(other, preference) => {
                let preview = easyddl_ingest::preview(&observed, id, other)?;
                select = Some(easyddl_ingest::resolve(
                    &mut self.value,
                    &preview,
                    preference,
                    now,
                )?);
                "已合并，原文都已保留"
            }
            Change::Separate(other) => {
                if self.value.item(other).is_none()
                    || observed.item(other) != self.value.item(other)
                {
                    return Err(STALE.into());
                }
                easyddl_ingest::separate(&mut self.value, id, other)?;
                "将分别保留这两条事项"
            }
        };
        Ok(EditResult {
            label,
            removed,
            undo,
            select,
        })
    }
}

const STALE: &str = "事项已更新，请重新查看后再操作。";
pub(crate) struct EditResult {
    pub label: &'static str,
    pub removed: Option<String>,
    pub undo: Option<Change>,
    pub select: Option<i64>,
}
