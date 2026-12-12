use super::{cloud, Actor, Chat, Destination, Event};
use easyddl_conversation::{Context, Effect, Receipt};
use easyddl_sources::{Action, Event as Source, Outcome};

impl Actor {
    pub(crate) fn conversation(&mut self, cmd: Chat, now: i64) -> Result<(), String> {
        use Chat::*;
        if matches!(cmd, Chat::Reset) && easyddl_intake::forget_context(&mut self.book.value) {
            self.commit(now)?;
        }
        let inbox = &mut self.book.value;
        let chat = &mut self.notes;
        let effects = match cmd {
            Submit(context, input) => {
                if chat.busy() {
                    return Err("上一条消息还在处理中。".into());
                }
                if input.trim().is_empty() {
                    return Ok(());
                }
                chat.set_connections(self.sources.connections(inbox, now));
                chat.submit(inbox, &input, context, now)
            }
            Button(id) => chat.press(inbox, id, now),
            Manual {
                channel,
                origin,
                body,
                kind,
            } => chat.manual(inbox, &channel, &origin, &body, &kind, now),
            Rules => chat.rules(inbox, now),
            Memory => chat.memory(inbox, now),
            other => {
                match other {
                    Switch(context, draft) => chat.open_in(inbox, context, &draft)?,
                    Mode(enabled) => chat.set_agent(enabled)?,
                    Draft(text) => chat.set_draft(&text),
                    Theme(dark) => chat.set_system_dark(dark),
                    Reset => {
                        self.receipts.clear();
                        chat.reset();
                    }
                    ModelChanged => chat.refresh_model(),
                    _ => unreachable!(),
                }
                self.sources.set_model_enabled(chat.agent());
                return Ok(());
            }
        };
        self.effects(effects, now);
        Ok(())
    }

    pub(crate) fn effects(&mut self, mut effects: Vec<Effect>, now: i64) {
        if effects.contains(&Effect::Changed) {
            let result = self.commit(now);
            let more = self.notes.saved(result.is_ok(), now);
            if let Err(e) = result {
                self.out.error(e);
                effects.clear();
            }
            effects.extend(more);
        }
        for effect in effects {
            let next = match effect {
                Effect::Changed => continue,
                Effect::AppearanceChanged => Destination::Theme,
                Effect::Items(ids) => Destination::Agenda(ids),
                Effect::OpenItem(id) => Destination::Item(id),
                Effect::Compose { context, text } => {
                    if let Err(error) = self.notes.open_in(&self.book.value, context, &text) {
                        self.out.error(error);
                        continue;
                    }
                    Destination::Chat(context, text)
                }
                Effect::Sources { source } => Destination::Sources(source),
                Effect::ModelUsage => Destination::ModelUsage,
                Effect::SourceAddress { calendar } => Destination::Address(calendar),
                Effect::Source { action, receipt } => {
                    self.action(action, Some(receipt), now);
                    continue;
                }
            };
            self.out.send(Event::Navigate(next));
        }
    }

    pub(crate) fn action(&mut self, action: Action, receipt: Option<Receipt>, now: i64) {
        self.sources.set_model_enabled(self.notes.agent());
        self.sources.set_model_busy(self.notes.busy());
        self.update_dashboard = true;
        let result = self
            .sources
            .run(&mut self.book.value, action, now)
            .and_then(|response| {
                if response.changed {
                    self.commit(now)?;
                }
                Ok(response)
            });
        let (outcome, text) = match result {
            Ok(response) => {
                if let Some(question) = response.confirm {
                    self.out.send(Event::SourceConfirm(question, receipt));
                    return;
                }
                if let Some(request) = response.request {
                    if let Some(receipt) = receipt {
                        self.receipts.insert(request, receipt);
                    }
                    if !response.text.is_empty() {
                        self.out.send(Event::Status(response.text));
                    }
                    return;
                }
                (Outcome::Succeeded { added: 0 }, response.text)
            }
            Err(error) => {
                self.book.rollback();
                (Outcome::Failed, error)
            }
        };
        if let Some(receipt) = receipt {
            let effects = self.notes.finish(receipt, outcome, &text, now);
            self.effects(effects, now);
        } else if !text.is_empty() {
            if outcome == Outcome::Failed {
                self.out.error(text)
            } else {
                self.out.send(Event::Status(text));
            }
        }
    }

    pub(crate) fn source_events(&mut self, events: Vec<Source>, now: i64) {
        for event in events {
            match event {
                Source::Course(event) => {
                    self.work.on_course(&event);
                    self.update_work = true;
                }
                Source::Changed | Source::Refresh => self.update_dashboard = true,
                Source::Status(text) => self.out.send(Event::Status(text)),
                Source::Error(text) => self.out.error(text),
                Source::Notify { title, message } => {
                    self.out.send(Event::Notice { title, message })
                }
                Source::Checked(checked) => {
                    self.update_dashboard = true;
                    if let Some(receipt) = self.receipts.remove(&checked.request) {
                        let effects = self.notes.finish_checked(receipt, &checked, now);
                        self.effects(effects, now);
                    } else if !checked.text.is_empty() {
                        self.out.send(Event::Status(checked.text));
                    }
                }
                Source::Compose(draft) => self
                    .out
                    .send(Event::Navigate(Destination::Chat(Context::General, draft))),
                Source::Address { calendar } => self
                    .out
                    .send(Event::Navigate(Destination::Address(calendar))),
                Source::NotificationSettings => {
                    self.out.send(Event::Navigate(Destination::Notifications))
                }
                Source::Edit {
                    prompt,
                    value,
                    field,
                } => self.out.send(Event::SourceEdit {
                    prompt,
                    value,
                    field,
                }),
            }
        }
    }

    pub(crate) fn receive_sync(&mut self, change: cloud::Update, now: i64) {
        use easyddl_syncstate as state;
        let cloud::Update::Request(req) = change else {
            self.cloud.signal(change, now);
            return;
        };
        let result = if self.cloud.cancelled() {
            Err(easyddl_sync::CANCELLED.to_owned())
        } else {
            let workspace = &req.workspace;
            let inbox = &mut self.book.value;
            match req.operation {
                cloud::Call::Prepare => state::prepare(inbox, workspace),
                cloud::Call::Apply(data) => state::apply(inbox, workspace, &data),
                cloud::Call::Verify(data) => {
                    state::verify(inbox, workspace, &data).map(|_| serde_json::Value::Null)
                }
            }
            .and_then(|data| {
                if self.book.value != *self.book.published {
                    self.commit(now)?;
                }
                Ok(data)
            })
        };
        if result.is_err() {
            self.book.rollback();
        }
        let _ = req.response.send(result);
    }
}
