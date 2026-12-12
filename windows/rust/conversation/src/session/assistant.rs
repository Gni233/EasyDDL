use super::{Lecture, Origin, Save, Session};
use crate::{
    view::{Card, Operation},
    worker::{Assistant, Prompt, Worker, SETTINGS},
    ButtonKind, Effect, Environment, ReplyKind, Role,
};
use easyddl_agent as agent;
use easyddl_domain::Inbox;
use easyddl_intake::ActionKind;
use easyddl_sources::Action;

impl Session {
    pub(super) fn start_agent(
        &mut self,
        env: &Environment,
        inbox: &Inbox,
        prompt: Prompt,
        now: i64,
    ) -> Vec<Effect> {
        let Some(config) = env.configuration.as_ref().filter(|_| env.authorized()) else {
            self.invalidate_agent();
            return self.error(SETTINGS, now);
        };
        let worker = Worker::agent(
            self.agent.clone(),
            env,
            config.clone(),
            inbox.clone(),
            prompt,
            now,
        );
        match worker {
            Ok(worker) => {
                let progress = Card::new(Role::Agent, ReplyKind::Working, "正在处理…", now);
                self.start_worker(worker, progress);
                Vec::new()
            }
            Err(error) => self.error(error, now),
        }
    }

    pub(super) fn agent_arrival(
        &mut self,
        env: &Environment,
        answer: Result<Assistant, String>,
        now: i64,
    ) -> Vec<Effect> {
        if !env.authorized() {
            self.invalidate_agent();
            return self.error(SETTINGS, now);
        }
        match answer {
            Ok(response) => {
                let (mut engine, reply) = *response;
                engine.set_system_dark(env.dark);
                engine.set_connections(&env.connections);
                self.agent = engine;
                self.present_agent(env, reply, Origin::Model, now)
            }
            Err(error) => self.error(error, now),
        }
    }

    pub(super) fn agent_press(
        &mut self,
        env: &Environment,
        inbox: &mut Inbox,
        action: agent::Action,
        now: i64,
    ) -> Vec<Effect> {
        if action.needs_model() {
            return self.start_agent(env, inbox, Prompt::Continue(action), now);
        }
        if !env.authorized() {
            self.invalidate_agent();
            return self.error(SETTINGS, now);
        }
        let result = agent::Profile::from_model(&env.model).and_then(|profile| {
            // Even a misclassified continuation cannot call a provider on the actor.
            self.agent.press_with(inbox, &profile, action, now, |_| {
                Err(agent::TransportError::Failed("该请求须在后台处理。".into()))
            })
        });
        match result {
            Ok(reply) if reply.changed => {
                self.save = Some(Save::Agent(Box::new(reply)));
                vec![Effect::Changed]
            }
            Ok(reply) => {
                let reload = action.applies_appearance() && reply.kind == ReplyKind::Applied;
                let mut effects = self.present_agent(env, reply, Origin::Press(action.kind()), now);
                if reload {
                    effects.push(Effect::AppearanceChanged);
                }
                effects
            }
            Err(error) => self.error(error, now),
        }
    }

    pub(crate) fn agent_buttons(card: &mut Card, buttons: Vec<agent::Button>) {
        for button in buttons {
            let action = button.action;
            let kind = if action.needs_model() && action.kind() == ActionKind::Select {
                ButtonKind::Continue
            } else {
                action.kind().into()
            };
            card.button(button.label, kind, Operation::Agent(action));
        }
    }

    pub(super) fn present_agent(
        &mut self,
        env: &Environment,
        reply: agent::Reply,
        origin: Origin,
        now: i64,
    ) -> Vec<Effect> {
        if let Some(effect) = reply.effect {
            let (action, receipt) = match (effect, origin, reply.receipt) {
                (agent::Effect::Sources { source }, Origin::Press(ActionKind::Navigate), _) => {
                    return vec![Effect::Sources { source }];
                }
                (agent::Effect::Lectures(request), Origin::Model, Some(receipt)) => {
                    self.lecture = Some(Lecture {
                        receipt,
                        lookup: None,
                    });
                    let local = self.local.start_lectures(request);
                    return self.present_local(env, local, 0, now);
                }
                // Only the agent's validated approval handler can enter this
                // route. Ordinary commands always require a source dialog.
                (
                    agent::Effect::ChatCheck {
                        source,
                        index,
                        full,
                    },
                    Origin::Press(ActionKind::Confirm),
                    Some(receipt),
                ) => (
                    Action::HistoryConfirmed {
                        source,
                        index,
                        full,
                    },
                    receipt,
                ),
                (
                    agent::Effect::ConnectUcas,
                    Origin::Press(ActionKind::Navigate),
                    Some(receipt),
                ) => (Action::LoginUcas, receipt),
                (
                    agent::Effect::EnableNotifications,
                    Origin::Press(ActionKind::Navigate),
                    Some(receipt),
                ) => (Action::EnableNotifications, receipt),
                _ => return self.error("没有可核对的授权，未执行来源操作。", now),
            };
            self.log.retire();
            return self.request_source(action, None, Some(receipt), env.offline, &reply.text, now);
        }
        let role = if matches!(origin, Origin::Model) {
            Role::Agent
        } else {
            Role::Local
        };
        let mut card = Card::new(role, reply.kind, reply.text, now);
        card.message.ids = reply.ids;
        card.message.appearance = reply.appearance;
        Self::agent_buttons(&mut card, reply.buttons);
        if !card.message.ids.is_empty()
            && matches!(reply.kind, ReplyKind::Answer | ReplyKind::Applied)
        {
            card.button("查看事项", ButtonKind::Navigate, Operation::View);
        }
        if self.can_refine && matches!(reply.kind, ReplyKind::Preview | ReplyKind::Error) {
            card.refine();
        }
        self.log.show(card);
        Vec::new()
    }
}
