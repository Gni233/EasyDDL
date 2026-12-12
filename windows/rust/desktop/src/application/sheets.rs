use super::*;

impl App {
    pub(super) fn popup(&mut self, m: Menu) {
        self.input.reset_focus();
        self.input.scroll(MORE).top();
        self.menu = Some(m);
        self.dirty = true;
    }

    pub(super) fn show(&mut self, mut d: Dialog) {
        self.transaction = self.transaction.wrapping_add(1);
        d.tx = self.transaction;
        if self.dialog.is_some() {
            self.queue.push_back(d);
        } else {
            self.present(d);
        }
    }

    fn present(&mut self, d: Dialog) {
        self.menu = None;
        self.input.reset_focus();
        self.input.scroll(POPUP).top();
        self.window.focus();
        self.focus_next = d.first_field().map(|id| (id, false));
        self.dialog = Some(d);
        self.dirty = true;
    }

    pub(super) fn finish_dialog(&mut self) {
        self.dialog = None;
        self.input.reset_focus();
        self.window.focus();
        self.dirty = true;
        if let Some(d) = self.queue.pop_front() {
            self.present(d);
        }
    }

    pub(super) fn dismiss(&mut self) -> Result {
        self.dirty = true;
        self.input.reset_focus();
        if self.menu.take().is_some() {
            return Ok(());
        }
        if let Some(d) = &self.dialog {
            if d.disabled() {
                return Ok(());
            }
            match &d.intent {
                Intent::Source(_, Some(receipt)) => self.send(Command::CancelSource(*receipt)),
                Intent::Device => self.send(Command::Sync(Sync::Cancel)),
                Intent::Leave(_) => {
                    self.next = None;
                    self.install = None;
                }
                _ => {}
            }
            self.finish_dialog();
        } else {
            self.settings.section = None;
        }
        self.guide_state()
    }

    pub(super) fn submit_dialog(&mut self) -> Result {
        let Some(d) = self.dialog.as_ref() else {
            return Ok(());
        };
        if d.disabled() {
            return Ok(());
        }
        match &d.intent {
            Intent::Model => return self.pref(Pref::ModelSave),
            Intent::Feedback => return self.pref(Pref::SendFeedback),
            Intent::Prompt => return self.pref(Pref::PromptSave),
            Intent::Device => self.external(easyddl_sync::VERIFY)?,
            Intent::Link(url) => self.external(url)?,
            Intent::SourceText(_) | Intent::Website(_) | Intent::Manual | Intent::RestoreKey
                if d.value(VALUE).trim().is_empty() =>
            {
                return Err("请先填写内容。".into());
            }
            Intent::Edit(e) => match &e.action {
                Change::Correct(_) => {
                    easyddl_dates::parse_edit(d.value(VALUE).trim(), wall())?;
                }
                Change::Remind(_) => {
                    parse_reminder(d.value(VALUE))?;
                }
                _ => {}
            },
            Intent::RemoveModel => self.clear_model()?,
            _ => {}
        }
        let Some(mut d) = self.dialog.take() else {
            return Ok(());
        };
        let value = d.values.remove(&VALUE).unwrap_or_default();
        self.finish_dialog();
        match d.intent {
            Intent::Close
            | Intent::Link(_)
            | Intent::Device
            | Intent::SyncKey
            | Intent::RemoveModel
            | Intent::Pair(_) => {}
            Intent::Model | Intent::Prompt | Intent::Feedback => {
                unreachable!("handled before closing")
            }
            Intent::Direct(a) => self.request(Next::Inbox(a))?,
            Intent::Edit(mut edit) => {
                match &mut edit.action {
                    Change::Correct(raw) => *raw = value,
                    Change::Remind(minutes) => *minutes = parse_reminder(&value)?,
                    _ => {}
                }
                self.send(Command::Edit(edit));
            }
            Intent::RestoreInbox => self.send(Command::RestoreRecovery),
            Intent::Source(action, receipt) => self.send(Command::Source(action, receipt)),
            Intent::SourceText(field) => self.source(Source::Edit { field, value }),
            Intent::Website(calendar) => self.send(Command::Address(calendar, value.trim().into())),
            Intent::Leave(reason) => {
                if let Some(next) = self.next.take().filter(|n| n.reason() == reason) {
                    self.resume(next)?;
                }
            }
            Intent::Submit(id, revision) => {
                if self.agenda.selected != Some(id) {
                    return Err("作业已切换，请重新确认。".into());
                }
                self.work(id, Assignment::SubmitConfirmed { revision });
            }
            Intent::Disconnect => self.send(Command::Sync(Sync::Disconnect)),
            Intent::RestoreKey => self.send(Command::Sync(Sync::Restore(value.trim().into()))),
            Intent::Manual => {
                let mut origin = d.values.remove(&FORM_2).unwrap_or_default();
                if origin.trim().is_empty() {
                    origin = "手动汇入".into();
                }
                self.chat(Chat::Manual {
                    channel: "IMPORT".into(),
                    origin,
                    body: value,
                    kind: String::new(),
                });
            }
        }
        Ok(())
    }
}

fn parse_reminder(value: &str) -> Result<Option<i32>> {
    let value = value.trim();
    let minutes = if value.is_empty() {
        None
    } else {
        Some(value.parse::<i32>().map_err(|_| "请填写整数分钟。")?)
    };
    easyddl_reminders::AgendaReminder::new(minutes, None)?;
    Ok(minutes)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn reminder_empty_and_disabled_are_different() {
        assert_eq!(parse_reminder("  ").unwrap(), None);
        assert_eq!(parse_reminder("0").unwrap(), Some(0));
        assert_eq!(parse_reminder("10080").unwrap(), Some(10080));
        for bad in ["1.2", "10081", "-1", "∞"] {
            assert!(parse_reminder(bad).is_err());
        }
    }
}
