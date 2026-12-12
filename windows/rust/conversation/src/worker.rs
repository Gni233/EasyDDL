//! Read-only workers receive immutable snapshots. Approval writes always
//! run on the owning actor against the current inbox, never a copied inbox.
use crate::{Context, Environment};
use easyddl_agent as agent;
use easyddl_channels::{App, AppRequest, Change};
use easyddl_domain::Inbox;
use easyddl_lectures as lectures;
use easyddl_model::{Configuration, DesktopModel, TransportError};
use easyddl_rules::{InstructionMemory, Scope};
use serde_json::Value;
use std::{
    sync::{
        mpsc::{self, Receiver, TryRecvError},
        Arc,
    },
    thread,
};

const LAUNCH: &str = "无法启动后台任务，请稍后重试。";
const STOPPED: &str = "后台任务意外停止，请重试。";
pub(crate) const SETTINGS: &str = "模型设置已变化，请重新确认后再试。";

pub(crate) enum Prompt {
    Text(String, Context),
    Continue(agent::Action),
}

type Response<T> = Result<T, String>;
pub(crate) type Assistant = Box<(agent::Conversation, agent::Reply)>;
type Review = (Vec<App>, Response<Vec<Change>>);

/// External access stays behind the worker boundary. Tests provide scripted
/// replies without credentials, a network stack, a bridge or a real catalog.
pub(crate) trait Clients: Send + Sync {
    fn request(&self, config: &Configuration, body: Value) -> Result<Value, TransportError>;
    fn catalog(&self) -> Response<Vec<App>>;
    fn scope(
        &self,
        config: &Configuration,
        text: &str,
        before: Option<&Scope>,
        memory: &InstructionMemory,
    ) -> Response<Scope>;
    fn lectures(
        &self,
        request: &lectures::Request,
        interactive: bool,
        active: &dyn Fn() -> bool,
    ) -> Response<lectures::Outcome>;
}

impl Clients for DesktopModel {
    fn request(&self, config: &Configuration, body: Value) -> Result<Value, TransportError> {
        self.tool_request(config, body)
    }
    fn catalog(&self) -> Response<Vec<App>> {
        easyddl_channels::catalog()
    }
    fn scope(
        &self,
        config: &Configuration,
        text: &str,
        before: Option<&Scope>,
        memory: &InstructionMemory,
    ) -> Response<Scope> {
        self.app_notice_scope(config, text, before, memory)
    }
    fn lectures(
        &self,
        request: &lectures::Request,
        interactive: bool,
        active: &dyn Fn() -> bool,
    ) -> Response<lectures::Outcome> {
        lectures::query_while(self.directory(), request, interactive, active)
    }
}

pub(crate) enum Arrival {
    Agent(Response<Assistant>),
    Catalog(u64, Response<Vec<App>>),
    Scopes(u64, Response<Review>),
    Lectures(u64, bool, Response<lectures::Outcome>),
}

pub(crate) enum Worker {
    Agent(Receiver<Response<Assistant>>),
    Catalog(u64, Receiver<Response<Vec<App>>>),
    Scopes {
        turn: u64,
        _active: Arc<()>,
        rx: Receiver<Response<Review>>,
    },
    Lectures {
        turn: u64,
        check: bool,
        _active: Arc<()>,
        rx: Receiver<Response<lectures::Outcome>>,
    },
}

fn launch<T: Send + 'static>(
    job: impl FnOnce() -> Response<T> + Send + 'static,
) -> Response<Receiver<Response<T>>> {
    let (send, receive) = mpsc::sync_channel(1);
    thread::Builder::new()
        .name("easyddl-conversation".into())
        .spawn(move || {
            // Resetting, cancelling or evicting a session drops the receiver.
            let _ = send.send(job());
        })
        .map_err(|_| LAUNCH.to_owned())?;
    Ok(receive)
}

fn take<T>(receive: &Receiver<Response<T>>) -> Option<Response<T>> {
    match receive.try_recv() {
        Ok(result) => Some(result),
        Err(TryRecvError::Empty) => None,
        Err(TryRecvError::Disconnected) => Some(Err(STOPPED.into())),
    }
}

impl Worker {
    pub fn agent(
        mut engine: agent::Conversation,
        env: &Environment,
        config: Configuration,
        mut inbox: Inbox,
        prompt: Prompt,
        now: i64,
    ) -> Response<Self> {
        let clients = env.clients.clone();
        let model = env.model.clone();
        launch(move || {
            let profile = agent::Profile::from_model(&model)?;
            if profile.configuration != config {
                return Err(SETTINGS.into());
            }
            let send = |body| clients.request(&config, body);
            let reply = match prompt {
                Prompt::Text(text, context) => {
                    engine.submit_with(&inbox, &profile, &text, context, now, send)?
                }
                Prompt::Continue(action) if action.needs_model() => {
                    engine.press_with(&mut inbox, &profile, action, now, send)?
                }
                Prompt::Continue(_) => return Err("请在当前预览中确认这项操作。".into()),
            };
            if reply.changed {
                // The worker has no authority to commit any mutation. Never
                // substitute an older inbox, even if background sync raced us.
                return Err("事项已变化，请重新预览后再确认。".into());
            }
            Ok(Box::new((engine, reply)))
        })
        .map(Self::Agent)
    }

    pub fn catalog(turn: u64, clients: Arc<dyn Clients>) -> Response<Self> {
        launch(move || clients.catalog()).map(|rx| Self::Catalog(turn, rx))
    }

    /// Agent-only fallback. Installed identities stay local, and the model
    /// sees just an unresolved filter, not the Start menu or notification body.
    pub fn scopes(
        turn: u64,
        apps: Vec<App>,
        requests: Vec<AppRequest>,
        inbox: Inbox,
        env: &Environment,
        config: Configuration,
    ) -> Response<Self> {
        let active = Arc::new(());
        let token = Arc::downgrade(&active);
        let clients = env.clients.clone();
        let model = env.model.clone();
        launch(move || {
            let memory = easyddl_rules::InstructionMemory::from_inbox(&inbox);
            let changes =
                easyddl_channels::prepare_apps_with(&inbox, &apps, &requests, |request, before| {
                    if token.strong_count() == 0 || !model.matches_configuration(&config) {
                        return Err(SETTINGS.into());
                    }
                    clients.scope(&config, &request.filters, before, &memory)
                });
            Ok((apps, changes))
        })
        .map(|rx| Self::Scopes {
            turn,
            _active: active,
            rx,
        })
    }

    pub fn lectures(
        clients: Arc<dyn Clients>,
        turn: u64,
        request: lectures::Request,
        interactive: bool,
    ) -> Response<Self> {
        let check = request.check_schedule;
        let active = Arc::new(());
        let token = Arc::downgrade(&active);
        launch(move || clients.lectures(&request, interactive, &|| token.strong_count() != 0)).map(
            |rx| Self::Lectures {
                turn,
                check,
                _active: active,
                rx,
            },
        )
    }

    pub fn poll(&self) -> Option<Arrival> {
        match self {
            Self::Agent(rx) => take(rx).map(Arrival::Agent),
            Self::Catalog(turn, rx) => take(rx).map(|result| Arrival::Catalog(*turn, result)),
            Self::Scopes { turn, rx, .. } => take(rx).map(|result| Arrival::Scopes(*turn, result)),
            Self::Lectures {
                turn, check, rx, ..
            } => take(rx).map(|result| Arrival::Lectures(*turn, *check, result)),
        }
    }
}
