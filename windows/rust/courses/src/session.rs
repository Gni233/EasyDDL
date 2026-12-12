//! Assignment and embedded media windows. Internal submission acknowledgments
//! never pass through the public editor-command interface.
use crate::checks::{Checks, Receipt};
use crate::details;
use crate::evidence;
use crate::links::{self, assignment_address, assignment_key, assignment_match, Provider};
use crate::pending::Queue;
use crate::state;
use crate::wire::{self, Bridge, Message, Pipe};
use crate::{Event, Update};
use easyddl_actions::{item_ref, remembered_item, ItemRef};
use easyddl_domain::{Inbox, Item, Work};
use std::path::Path;

#[derive(Debug)]
pub(crate) struct Binding {
    pub work: ItemRef,
    pub key: String,
    pub address: String,
    pub provider: Provider,
}
impl Binding {
    pub fn new(inbox: &Inbox, id: i64) -> Option<Self> {
        let item = inbox.item(id).filter(|i| details::eligible(i))?;
        let address = assignment_address(&item.link)?;
        let provider = Provider::for_assignment(&address)?;
        let key = assignment_key(&item.link)?;
        if assignment_match(&key, &assignment_key(&address)?) != 2 {
            return None;
        }
        let work = item_ref(inbox, id)?;
        Some(Self {
            work,
            key,
            address,
            provider,
        })
    }
    fn current<'a>(&self, inbox: &'a Inbox) -> Option<&'a Item> {
        let item = remembered_item(inbox, &self.work)?;
        if !details::eligible(item)
            || !self.provider.accepts(&item.link)
            || assignment_match(&self.key, &assignment_key(&item.link)?) == 0
        {
            return None;
        }
        Some(item)
    }
}

pub(crate) struct Content {
    pub binding: Binding,
    pub force: bool,
    pipe: Pipe,
    result: Option<Work>,
}

impl Content {
    pub fn open(bridge: &Bridge, binding: Binding, force: bool) -> Result<Self, String> {
        let pipe = bridge.open(
            &[
                "assignment-content".into(),
                bridge.profile(),
                binding.address.clone().into(),
            ],
            true,
        )?;
        Ok(Self {
            binding,
            force,
            pipe,
            result: None,
        })
    }
    pub fn poll(&mut self, inbox: &mut Inbox) -> Option<Update> {
        let mut update = Update::default();
        if !self.pipe.timed_out(45) {
            match self.pipe.poll()? {
                Message::Line(raw) => {
                    self.result = wire::json(&raw)
                        .and_then(|packet| details::read_content(&packet, &self.binding.address));
                    return None;
                }
                Message::Closed(true) => {
                    let Some(item) = self.binding.current(inbox) else {
                        return Some(update);
                    };
                    if assignment_key(&item.link)
                        .is_some_and(|key| assignment_match(&self.binding.key, &key) == 2)
                    {
                        if let Some(work) = self.result.take() {
                            update.changed = details::apply_detail(
                                inbox,
                                item.id,
                                &self.binding.key,
                                work,
                                false,
                            );
                            if self.force {
                                update.feedback = Some(
                                    if update.changed {
                                        "已更新作业正文。"
                                    } else {
                                        "作业正文已核对。"
                                    }
                                    .into(),
                                );
                            }
                            return Some(update);
                        }
                    }
                }
                _ => {}
            }
        }
        if self.force {
            update.feedback = Some("读取作业正文失败，请登录课程平台后重试。".into());
        }
        Some(update)
    }
}

pub(crate) struct Window {
    pub token: u64,
    pub binding: Option<Binding>,
    pub attachment: String,
    pub inline: bool,
    pub dirty: bool,
    pub backed_up: bool,
    pub closed: bool,
    ready: bool,
    baseline: Option<Receipt>,
    attempt: Option<(String, i64)>,
    pipe: Pipe,
}

impl Window {
    pub fn assignment(
        bridge: &Bridge,
        token: u64,
        binding: Binding,
        hwnd: isize,
        attachment: &str,
        now: i64,
    ) -> Result<Self, String> {
        let inline = hwnd != 0;
        if !attachment.is_empty()
            && (inline || !easyddl_work::attachments::valid_embed_id(attachment))
        {
            return Err("作业附件编号无效。".into());
        }
        let args = if inline {
            vec![
                "assignment-inline".into(),
                bridge.profile(),
                binding.address.clone().into(),
                hwnd.to_string().into(),
                std::process::id().to_string().into(),
                binding.key.clone().into(),
            ]
        } else {
            vec![
                "assignment".into(),
                bridge.profile(),
                binding.address.clone().into(),
                binding.key.clone().into(),
                attachment.into(),
            ]
        };
        let prior = Checks::read(&bridge.root, binding.provider, now)?.detail(&binding.key);
        let baseline = prior.receipt.filter(|_| prior.unconfirmed_at == 0);
        let pipe = bridge.open(&args, false)?;
        Ok(Self {
            token,
            binding: Some(binding),
            attachment: attachment.into(),
            inline,
            dirty: false,
            backed_up: false,
            closed: false,
            ready: false,
            baseline,
            attempt: None,
            pipe,
        })
    }
    pub fn preview(
        bridge: &Bridge,
        token: u64,
        address: &str,
        hwnd: isize,
    ) -> Result<Self, String> {
        if hwnd == 0 {
            return Err("无法嵌入作业附件。".into());
        }
        let address = crate::media::address(address)?;
        let args = [
            "course-media".into(),
            "preview".into(),
            bridge.profile(),
            address.into(),
            hwnd.to_string().into(),
            std::process::id().to_string().into(),
        ];
        let pipe = bridge.open(&args, false)?;
        Ok(Self {
            token,
            binding: None,
            attachment: String::new(),
            inline: true,
            dirty: false,
            backed_up: true,
            closed: false,
            ready: false,
            baseline: None,
            attempt: None,
            pipe,
        })
    }
    pub fn command(&self, line: &str) -> Result<(), String> {
        if !self.inline || self.closed {
            return Err("作答窗口未打开。".into());
        }
        let view = matches!(line, "show" | "hide" | "resize" | "focus");
        let draft = self.binding.is_some()
            && line.strip_prefix("draft ").is_some_and(|payload| {
                !payload.is_empty()
                    && line.len() < 32 * 1024 * 1024
                    && payload
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'/' | b'='))
            });
        if !view && !draft {
            return Err("无法识别作答窗口操作。".into());
        }
        self.pipe.send(line.into())
    }

    pub fn next(&mut self) -> Option<Message> {
        if !self.ready && self.pipe.timed_out(90) {
            return Some(Message::Failed);
        }
        self.pipe.poll()
    }

    pub fn confirm(&mut self, id: &str) -> Result<(), String> {
        if !self.attempt.as_ref().is_some_and(|(prior, _)| prior == id) {
            return Ok(());
        }
        self.pipe.send(format!("confirm-submission {id}"))?;
        self.attempt = None;
        Ok(())
    }

    pub fn consume(
        &mut self,
        root: &Path,
        inbox: &mut Inbox,
        now: i64,
        message: Message,
        events: &mut Vec<Event>,
    ) -> Result<Update, String> {
        let mut update = Update::default();
        let line = match message {
            Message::Line(line) => line,
            Message::Closed(success) => {
                self.closed = true;
                if !success || !self.ready {
                    if self.binding.is_some() {
                        events.push(Event::Work(self.token, "WORK_INTERRUPTED".into()));
                    }
                    update.feedback = Some(
                        if self.binding.is_some() {
                            "作答窗口读取中断，可以重新打开。"
                        } else {
                            "附件预览未能打开，可以重试。"
                        }
                        .into(),
                    );
                }
                return Ok(update);
            }
            Message::Oversize | Message::Failed => {
                self.closed = true;
                if self.binding.is_some() {
                    events.push(Event::Work(self.token, "WORK_INTERRUPTED".into()));
                }
                return Err("课程窗口读取中断，可以重新打开。".into());
            }
        };
        let Some(binding) = self.binding.as_ref() else {
            if line == "MEDIA_READY" {
                self.ready = true;
                events.push(Event::Work(self.token, line));
            }
            return Ok(update);
        };
        let (kind, raw) = line.split_once('\t').unwrap_or((&line, ""));
        match kind {
            "WORK_SUBMIT_STARTED" => {
                let Some((id, sent)) = raw.split_once('\t') else {
                    return Ok(update);
                };
                if !evidence::valid_id(id)
                    || sent.len() != 13
                    || !sent.bytes().all(|b| b.is_ascii_digit())
                {
                    return Ok(update);
                }
                let Ok(at) = sent.parse::<i64>() else {
                    return Ok(update);
                };
                if at <= 0 || at > now || now - at >= 20_000 || binding.current(inbox).is_none() {
                    return Ok(update);
                }
                Queue::read(root)?.add(root, binding.work.clone(), &binding.key, at, true, true)?;
                self.attempt = Some((id.into(), at));
                self.pipe.send(format!("recorded-submission {id}"))?;
            }
            "WORK_SUBMISSION_EVIDENCE" | "WORK_STATUS" | "WORK_DETAIL" => {
                let max = if kind == "WORK_DETAIL" {
                    150_000
                } else {
                    500_000
                };
                if line.len() >= max {
                    return Ok(update);
                }
                let Some(packet) = wire::json(raw) else {
                    return Err("作业平台返回的记录无法识别，未变更提交状态。".into());
                };
                let Some(item) = binding.current(inbox) else {
                    return Ok(update);
                };
                let item_id = item.id;
                let mut approval = None;
                let mut detail = None;
                let proof = match kind {
                    "WORK_SUBMISSION_EVIDENCE" => {
                        let id = wire::text(&packet, "id");
                        let at = wire::number(&packet, "sentAt");
                        if !self
                            .attempt
                            .as_ref()
                            .is_some_and(|(current, sent)| current == id && *sent == at)
                        {
                            return Ok(update);
                        }
                        let proof = evidence::confirmed_redirect(
                            &binding.address,
                            self.baseline,
                            &packet,
                            now,
                        );
                        if proof.is_some() {
                            approval = Some((self.token, id.to_owned()));
                        } else if evidence::submission_continuation(
                            &binding.address,
                            self.baseline,
                            &packet,
                            now,
                        ) {
                            self.pipe.send(format!("continue-submission {id}"))?;
                        }
                        proof
                    }
                    "WORK_STATUS" => evidence::assignment_receipt(&binding.address, &packet, now),
                    _ => {
                        detail = details::read_detail(&packet, &binding.key);
                        evidence::detail_receipt(binding.provider, &binding.key, &packet, now)
                    }
                };
                if let Some(receipt) = proof {
                    let mut checks = Checks::read(root, binding.provider, now)?;
                    if let Some(changed) = checks.apply(inbox, item_id, receipt, now)? {
                        if changed || self.baseline != Some(receipt) || approval.is_some() {
                            update.feedback = Some(crate::receipt_message(receipt).into());
                        }
                        self.baseline = Some(receipt);
                        update.confirmation = approval;
                        update.changed |= changed;
                        if checks.dirty() {
                            update.checks = Some(checks);
                        }
                    }
                }
                if let Some(work) = detail {
                    update.changed |=
                        details::apply_detail(inbox, item_id, &binding.key, work, false);
                }
            }
            _ => {
                match kind {
                    "WORK_READY" | "WORK_LOGIN" => self.ready = true,
                    "WORK_DRAFT_DIRTY" => self.dirty = true,
                    "WORK_DRAFT_CLEAN" => self.dirty = false,
                    "WORK_EDITOR_BACKED_UP" => self.backed_up = true,
                    "WORK_EDITOR_UNSAVED" => self.backed_up = false,
                    "WORK_EDITOR_SAVE_FAILED"
                    | "WORK_EDITOR_UNMATCHED"
                    | "WORK_EDITOR_ATTACHMENT_UNAVAILABLE"
                    | "WORK_NATIVE_DRAFT_ACTION_UNAVAILABLE"
                    | "WORK_NATIVE_DRAFT_UNAVAILABLE"
                    | "WORK_NATIVE_DRAFT_CONFIRMED"
                    | "WORK_FOCUS_NEXT"
                    | "WORK_FOCUS_PREVIOUS" => {}
                    "WORK_RETURN" | "WORK_STALE" => {
                        self.ready = true;
                        if self.inline && kind == "WORK_STALE" {
                            self.closed = true;
                        }
                        if let Some(item) = binding.current(inbox) {
                            if state::target(item, binding.provider, state::cutoff(now))
                                .is_some_and(|class| links::exact_class(&class))
                            {
                                if let Err(error) = Queue::read(root).and_then(|mut queue| {
                                    queue.add(
                                        root,
                                        binding.work.clone(),
                                        &binding.key,
                                        now,
                                        true,
                                        false,
                                    )
                                }) {
                                    // The owner must still receive STALE to
                                    // detach the editor and retain its draft.
                                    events.push(Event::Status(error));
                                }
                            }
                        }
                    }
                    "WORK_ERROR" | "WORK_INTERRUPTED" => self.closed = self.inline,
                    _ => return Ok(update),
                }
                if !self.inline {
                    update.feedback = match kind {
                        "WORK_READY" => Some("已在 EasyDDL 内打开作答窗口。".into()),
                        "WORK_LOGIN" => Some("请在作答窗口内完成课程平台登录。".into()),
                        "WORK_STALE" => Some("作业入口需要更新，请重新同步课程。".into()),
                        "WORK_ERROR" | "WORK_INTERRUPTED" => {
                            Some("作答窗口启动失败，可以重新打开。".into())
                        }
                        _ => None,
                    };
                }
                if line.len() <= 512 {
                    events.push(Event::Work(self.token, line));
                }
            }
        }
        Ok(update)
    }
}
