//! A bounded run may pause on a typed proposal. A continuation reuses the same
//! budget, tool protocol, original authorization text and result slots.

use crate::answer::Facts;
use crate::records;
use crate::tools::{self, Output, Proposal, Workspace};
use crate::wire::{self, Slot, Spec, Transcript};
use easyddl_actions::{item_ref, ItemRef, StatusUndo};
use easyddl_domain::Inbox;
use easyddl_intake::Context;
use easyddl_model::{AgentEffort, Configuration, DesktopModel, TransportError};
use easyddl_rules::InstructionPlan;
use serde_json::{json, Value};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};

/// Credentials belong exclusively to the transport. The profile is also the
/// boundary for in-memory context reuse. Use a different endpoint for each
/// injected backend that should not share history.
#[derive(Clone, PartialEq, Eq)]
pub struct Profile {
    pub directory: PathBuf,
    pub configuration: Configuration,
    pub guidance: String,
}

impl Profile {
    pub fn from_model(model: &DesktopModel) -> Result<Self, String> {
        Ok(Self {
            directory: model.directory().to_owned(),
            configuration: model.configuration()?,
            guidance: model.effective_prompt(),
        })
    }
}

pub(crate) type Complete<'a> = dyn FnMut(Value) -> Result<Value, TransportError> + 'a;

pub(crate) struct Driver<'a, 'transport> {
    pub inbox: &'a Inbox,
    pub now: i64,
    pub system_dark: bool,
    pub history_only: bool,
    pub cancelled: &'a AtomicBool,
    pub complete: &'a mut Complete<'transport>,
}

impl Driver<'_, '_> {
    fn check(&self) -> Result<(), String> {
        if self.cancelled.load(Ordering::Acquire) {
            return Err("这次对话已结束。".into());
        }
        Ok(())
    }
}

pub(crate) enum Step {
    Answer(String),
    Limit(&'static str),
    Preview(Box<Proposal>, Option<Slot>),
    Plan(Box<InstructionPlan>, Option<Slot>),
}

#[derive(Clone)]
pub(crate) struct Session {
    pub profile: Profile,
    pub focus: Context,
    pub instruction: String,
    pub facts: Facts,
    pub transcript: Transcript,
    pub effort: Option<AgentEffort>,
    pub resolved: Vec<String>,
    pub undo: Option<String>,
    pub status_undo: Option<StatusUndo>,
    // Preserve ordinal positions even when a result becomes unavailable.
    selection: Vec<Option<ItemRef>>,
}

impl Session {
    pub fn new(profile: Profile, focus: Context, inbox: &Inbox) -> Self {
        Self {
            profile,
            focus,
            instruction: String::new(),
            facts: Facts::default(),
            transcript: Transcript::default(),
            effort: None,
            resolved: vec![],
            selection: easyddl_intake::recent_selection(inbox)
                .into_iter()
                .map(|id| item_ref(inbox, id))
                .collect(),
            undo: None,
            status_undo: None,
        }
    }

    pub fn begin(&mut self, instruction: &str) {
        self.instruction = instruction.into();
        self.facts = Facts::default();
        self.effort = None;
        self.undo = None;
        self.status_undo = None;
        self.resolved.clear();
        self.transcript.begin(&easyddl_rules::redact(instruction));
    }

    pub fn resolve(&mut self, slot: Option<&Slot>, name: &str, result: Value) {
        self.transcript.resolve(slot, &result);
        if !self.resolved.iter().any(|r| r == name) {
            self.resolved.push(name.into());
        }
    }

    pub fn run(&mut self, driver: &mut Driver<'_, '_>) -> Result<Step, String> {
        driver.check()?;
        let mut context = records::context(
            driver.inbox,
            &self.profile.directory,
            driver.system_dark,
            driver.now,
            self.focus,
            &self.instruction,
        )?;
        if driver.history_only {
            context["windowsNotificationAccess"] = easyddl_channels::MANUAL_CHAT.into();
        }
        let specs = tools::specs(
            AgentEffort::depth_requested(&self.instruction),
            &self.resolved,
        );
        loop {
            if let Some(limit) = self.transcript.limit() {
                return Ok(Step::Limit(limit));
            }
            let request = self.transcript.request(
                &self.profile.configuration.model,
                &self.profile.guidance,
                &context,
                &specs,
            );
            let response = match self.send(driver, request) {
                Ok(response) => response,
                Err(TransportError::ToolsUnsupported)
                    if self.transcript.turns == 1 && !self.transcript.prompt_only =>
                {
                    self.transcript
                        .switch_to_prompt(&easyddl_rules::redact(&self.instruction));
                    continue;
                }
                Err(error) => return Err(error.to_string()),
            };
            driver.check()?;
            let reply = self.transcript.read_reply(&response)?;
            if reply.calls.is_empty() {
                if self.instruction == easyddl_rules::INTAKE_EXAMPLE
                    && !self.resolved.iter().any(|r| r == tools::RULE)
                {
                    self.transcript
                        .append("assistant", "正在准备汇入和事项规则预览。");
                    return self.plan(driver, None);
                }
                let answer = self.facts.answer(&self.instruction, &reply.content);
                // Bind pointers to results actually returned to the user. A
                // provider cannot silently renumber them by issuing a new
                // list_items immediately before a write proposal.
                if self.facts.has_items_result() {
                    self.selection = self
                        .facts
                        .ids
                        .iter()
                        .map(|&id| item_ref(driver.inbox, id))
                        .collect();
                }
                self.transcript.append("assistant", &answer);
                return Ok(Step::Answer(answer));
            }
            self.transcript.announce(&reply);
            let mut pending = None;
            for call in &reply.calls {
                driver.check()?;
                let output = if pending.is_some() {
                    Err("已有一项待确认操作。".into())
                } else if self.transcript.tokens >= wire::MAX_TOKENS {
                    Err("已达到模型用量上限。".into())
                } else {
                    self.execute(driver, &specs, call)
                };
                match output {
                    Ok(Output::Observation(data)) => {
                        self.facts.observe(&call.name, &data);
                        self.transcript.observe(call, &data);
                    }
                    Ok(Output::Pending(action)) => {
                        let slot = self.transcript.observe(
                            call,
                            &json!({
                                "status":"pending_confirmation", "summary":action.summary()
                            }),
                        );
                        pending = Some((action, slot));
                    }
                    Err(message) => {
                        if pending.is_none() {
                            self.facts.refusal = Some(message.clone());
                        }
                        self.transcript.observe(call, &json!({"error":message}));
                    }
                }
            }
            if let Some((action, slot)) = pending {
                return match *action {
                    Proposal::Plan => self.plan(driver, Some(slot)),
                    _ => Ok(Step::Preview(action, Some(slot))),
                };
            }
        }
    }

    fn execute(
        &self,
        driver: &Driver<'_, '_>,
        specs: &[Spec],
        call: &wire::Call,
    ) -> Result<Output, String> {
        let spec = specs
            .iter()
            .find(|s| s.name == call.name)
            .ok_or_else(|| format!("未知工具：{}", call.name))?;
        let args = call
            .arguments
            .as_ref()
            .ok_or("工具参数必须是有效的 JSON 对象。")?;
        let workspace = Workspace {
            directory: &self.profile.directory,
            inbox: driver.inbox,
            now: driver.now,
            focus: self.focus,
            instruction: &self.instruction,
            system_dark: driver.system_dark,
            history_only: driver.history_only,
            selection: &self.selection,
        };
        workspace.execute(spec, args)
    }

    fn send(
        &mut self,
        driver: &mut Driver<'_, '_>,
        mut request: Value,
    ) -> Result<Value, TransportError> {
        driver.check()?;
        if let Some(limit) = self.transcript.limit() {
            return Err(TransportError::Failed(limit.into()));
        }
        if let Some(effort) = self.effort {
            effort.apply(&mut request);
        }
        let wanted = request["max_tokens"].as_u64().unwrap_or(1200);
        request["max_tokens"] =
            json!(wanted.min(wire::MAX_TOKENS.saturating_sub(self.transcript.tokens)));
        request["stream"] = Value::Bool(false);
        self.transcript.turns += 1;
        (driver.complete)(request)
    }

    fn plan(&mut self, driver: &mut Driver<'_, '_>, slot: Option<Slot>) -> Result<Step, String> {
        driver.check()?;
        let instruction = self.instruction.clone();
        let model = self.profile.configuration.model.clone();
        let inbox = driver.inbox;
        let previous = easyddl_intake::AgendaQuery::stored(inbox.get("agenda.query"))
            .map(|query| query.json());
        let result = easyddl_model::instruction_plan_with(
            &model,
            inbox,
            &instruction,
            previous.as_ref(),
            |mut request| {
                easyddl_model::apply_to_structured_request(&mut request, &self.profile.guidance)?;
                let response = self.send(driver, request).map_err(|err| err.to_string())?;
                driver.check()?;
                self.transcript.tokens = self
                    .transcript
                    .tokens
                    .saturating_add(wire::tokens(&response));
                if self.transcript.tokens >= wire::MAX_TOKENS {
                    return Err(wire::OVER_BUDGET.into());
                }
                response
                    .pointer("/choices/0/message/content")
                    .and_then(Value::as_str)
                    .filter(|s| !wire::over(s, 32_768))
                    .map(str::to_owned)
                    .ok_or_else(|| "模型没有给出可验证的规则预览。".to_owned())
            },
        );
        driver.check()?;
        match result {
            Ok(plan) if !plan.preview.trim().is_empty() => Ok(Step::Plan(Box::new(plan), slot)),
            Ok(_) => Err("规则预览没有可确认的内容。".into()),
            Err(error) => {
                self.resolve(slot.as_ref(), tools::RULE, json!({"status":"failed"}));
                Err(error)
            }
        }
    }
}
