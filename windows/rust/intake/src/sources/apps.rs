use super::*;
use easyddl_channels::{self as channels, App, Binding, Change};
use easyddl_dates::{suggest_application_deadline, AppDeadlineSuggestion};

const SCOPE_HELP: &str =
    "请一次指定一个已接入的应用和一种通知，例如「从钉钉审批通知中学习截止提示语」。";
const STALE: &str = "原文或规则已变化，请重新生成建议。";
const NO_SAMPLES: &str = "近四个月还没有两条独立原文使用同一个明确的截止字段。";
const NOT_BOUND: &str = "请先接入该应用的其他事项通知。";

#[derive(Clone)]
pub(super) struct Learning {
    key: String,
    topic: String,
    pub(super) suggestion: AppDeadlineSuggestion,
}

impl Learning {
    pub(super) fn validate(&self, inbox: &Inbox, now: i64) -> Result<(), String> {
        let active = channels::bindings(inbox)?;
        if !active.values().any(|binding| {
            rules::application_key(&binding.identity) == self.key
                && binding.scope.kinds.contains("OTHER")
        }) {
            return Err(STALE.into());
        }
        if suggest_application_deadline(inbox, &self.key, &self.topic, now).as_ref()
            != Some(&self.suggestion)
        {
            return Err(STALE.into());
        }
        Ok(())
    }
}

fn target_phrase(text: &str) -> Result<Option<&str>, String> {
    let input = rx!(r"^(?:\s*事项规则\s*[:：]\s*)?(?:(?:请|帮我|我想)\s*){0,3}")
        .find(text)
        .map_or(text, |s| &text[s.end()..]);
    let Some(suffix)=rx!(r"(?:截止(?:时间|日期)?(?:的)?(?:提示语|字段)|提取截止(?:时间|日期)的规律)\s*[。！!？?]*\s*$").find(input)else{
        if rx!(r"^(?:(?:从|根据).{0,180}?)?(?:学习|学一下|学)\s*.{0,180}?(?:截止(?:时间|日期)?的?(?:提示语|字段)|提取截止(?:时间|日期)的规律)").is_match(input){
            return Err(SCOPE_HELP.into());
        }
        return Ok(None);
    };
    let lead = input[..suffix.start()].trim_end();
    if let Some(c)=rx!(r"^(?:从|根据)\s*(.+?)(?:的?原文)?(?:里|中|里面)?\s*(?:学习|学一下|学|识别|找出)\s*(?:它的|其中的)?$").captures(lead){
        return Ok(c.get(1).map(|s|s.as_str()));
    }
    if let Some(c) = rx!(r"^(?:学习|学一下|学|识别|找出)\s*(.+?)(?:的)?$").captures(lead)
    {
        return Ok(c.get(1).map(|s| s.as_str()));
    }
    Ok(None)
}

fn topic_for(text: &str, binding: &Binding) -> Option<(usize, String)> {
    let name = normalized(&binding.label);
    let id = normalized(&binding.identity);
    let text = text.trim().trim_start_matches("应用").trim_start();
    // Compare normalized prefixes, preserving the original spelling in the topic.
    let (end, _) = text
        .char_indices()
        .chain(std::iter::once((text.len(), '\0')))
        .take(517)
        .filter(|(i, _)| {
            let word = normalized(unquote(&text[..*i]));
            word == name || word == id
        })
        .last()?;
    let tail = rx!(r"^\s*的?\s*(?:所有|全部)?\s*").replace(&text[end..], "");
    let tail = tail.trim().trim_end_matches('的').trim_end();
    let quoted = unquote(tail);
    let topic = if quoted != tail {
        quoted
    } else {
        let word = tail
            .strip_suffix("通知")
            .or_else(|| tail.strip_suffix("事项"))
            .unwrap_or(tail)
            .trim_end();
        if !rx!(r"^[\p{L}\p{N}_· -]{1,40}$").is_match(word)
            || rx!(r"以及|或者|同时|除了|或|和|与|的|都|只|通常|暂时").is_match(word)
            || matches!(
                word,
                "作业"
                    | "报名"
                    | "活动报名"
                    | "资料"
                    | "会议"
                    | "日程"
                    | "其他"
                    | "消息"
                    | "事项"
                    | "通知"
            )
        {
            return None;
        }
        word
    };
    if topic.is_empty()
        || topic.encode_utf16().count() > 40
        || topic.chars().any(char::is_control)
        || rx!(r"标题|不要|不再|不用|不必|别再|无需|停止|取消|停用|例如|比如|如果|假如")
            .is_match(topic)
    {
        return None;
    }
    Some((end, topic.into()))
}

pub(super) fn learning(
    conversation: &Conversation,
    inbox: &Inbox,
    raw: &str,
    now: i64,
) -> Result<Option<Draft>, String> {
    let Some(target) = target_phrase(raw)? else {
        return Ok(None);
    };
    let active = channels::bindings(inbox)?;
    let mut selected = active
        .values()
        .filter_map(|binding| {
            topic_for(target, binding).map(|(length, topic)| (length, binding, topic))
        })
        .collect::<Vec<_>>();
    selected.sort_by_key(|(length, _, _)| *length);
    let Some((length, binding, topic)) = selected.pop() else {
        return Err(SCOPE_HELP.into());
    };
    if selected.last().is_some_and(|(n, _, _)| *n == length) {
        return Err("有同名应用，请用应用标识指定。".into());
    }
    if !binding.scope.kinds.contains("OTHER") {
        return Err(NOT_BOUND.into());
    }
    let key = rules::application_key(&binding.identity);
    let (rule, items, memory) = current(inbox)?;
    for row in &items.rules {
        if row.application.as_ref().is_some_and(|app| app.key == key)
            && !row.deadline_marker.is_empty()
        {
            let previous = normalized(&row.contains);
            let requested = normalized(&topic);
            if previous.contains(&requested) || requested.contains(&previous) {
                return Err("该范围已有截止提示语。".into());
            }
        }
    }
    let suggestion = suggest_application_deadline(inbox, &key, &topic, now).ok_or(NO_SAMPLES)?;
    let application = rules::Application {
        key: key.clone(),
        label: binding.label.clone(),
    };
    let items =
        items.with_application_deadline_marker(application, &topic, &suggestion.marker, None)?;
    let plan = rules::preview_changes(inbox, raw, rule, items, memory)?;
    let learned = Some(Learning {
        key,
        topic,
        suggestion,
    });
    Prepared {
        plan,
        raw: raw.into(),
        learned,
    }
    .review(conversation, inbox, now)
    .map(Some)
}

fn combined(
    conversation: &Conversation,
    inbox: &Inbox,
    raw: &str,
    changes: &[Change],
    now: i64,
) -> Response {
    if changes.is_empty() {
        return rule_preview(conversation, inbox, raw, now);
    }
    let mut proposed = settings(inbox);
    channels::change_bindings(&mut proposed, changes)?;
    let requests = channels::app_requests(raw);
    let dedicated = channels::dedicated_instruction(&requests);
    let plan = if dedicated.is_empty() {
        let (rule, items, memory) = current(inbox)?;
        rules::preview_changes(inbox, raw, rule, items, memory)?
    } else {
        let base = rules::preview(inbox, &dedicated)?;
        let sources = base.sources();
        rules::preview_with_sources(
            inbox,
            raw,
            base.intake,
            base.items,
            InstructionMemory::try_from_inbox(inbox)?,
            sources,
        )?
    };
    review(
        conversation,
        inbox,
        raw,
        rules::preview_with_applications(inbox, &plan, &proposed)?,
        now,
    )
}

fn stopping(inbox: &Inbox, raw: &str) -> Result<Option<Change>, String> {
    let Some(c)=rx!(r"^(?:(?:请|帮我|我想)\s*)?(?:停止|暂停|取消|不再)(?:接收|汇入|收录|收)\s*(应用)?\s*(.+?)(?:的)?(?:全部|所有)?(?:通知|消息)?[。!！]*$").captures(raw)
        else{return Ok(None);};
    let active = channels::bindings(inbox)?;
    let token = normalized(unquote(&c[2]));
    let matched = active
        .values()
        .filter(|b| normalized(&b.label) == token || normalized(&b.identity) == token)
        .collect::<Vec<_>>();
    match matched.as_slice() {
        [] if c.get(1).is_some() => Err("尚未接入这个应用。".into()),
        [] => Ok(None),
        [binding] => Ok(Some(Change {
            before: Some((*binding).clone()),
            after: None,
        })),
        _ => Err("有同名应用，请用应用标识指定。".into()),
    }
}

/// Keep requests that need an application catalog, existing local binding,
/// or private evidence on the dedicated confirmation path even in Agent mode.
pub fn application_request(inbox: &Inbox, raw: &str) -> bool {
    let raw = raw.trim();
    !raw.is_empty()
        && raw.encode_utf16().count() <= 1000
        && (!matches!(target_phrase(raw), Ok(None))
            || !matches!(stopping(inbox, raw), Ok(None))
            || channels::app_requests(raw).iter().any(|r| !r.dedicated()))
}

pub(super) fn request(
    conversation: &Conversation,
    inbox: &Inbox,
    raw: &str,
    now: i64,
) -> Result<Option<Draft>, String> {
    if let Some(change) = stopping(inbox, raw)? {
        return combined(conversation, inbox, raw, &[change], now).map(Some);
    }
    if !channels::app_requests(raw).iter().any(|r| !r.dedicated()) {
        return Ok(None);
    }
    let mut draft = Draft::new(ReplyKind::Working, "正在本机核对应用名称。")
        .effect(Effect::AppCatalog { turn: 0 })
        .cancel("取消", REJECTED);
    draft.waiting = Some(Waiting::Catalog(raw.to_owned(), now));
    Ok(Some(draft))
}

impl Conversation {
    pub fn catalog(
        &mut self,
        inbox: &Inbox,
        turn: u64,
        apps: Result<Vec<App>, String>,
    ) -> Option<Reply> {
        if turn != self.turn {
            return None;
        }
        let Waiting::Catalog(raw, now) = self.waiting.as_ref()? else {
            return None;
        };
        let result = apps.and_then(|apps| {
            let requests = channels::app_requests(raw);
            let changes = channels::prepare_apps(inbox, &apps, &requests)?;
            combined(self, inbox, raw, &changes, *now)
        });
        Some(self.publish(result, None))
    }

    /// Worker-assisted interpretation may propose a filter for an unresolved
    /// application. Names, identity, prior state, dedicated clauses and all
    /// locally understood scopes are independently resolved again here.
    pub fn catalog_with_changes(
        &mut self,
        inbox: &Inbox,
        turn: u64,
        apps: Vec<App>,
        changes: Result<Vec<Change>, String>,
    ) -> Option<Reply> {
        if turn != self.turn {
            return None;
        }
        let Waiting::Catalog(raw, now) = self.waiting.as_ref()? else {
            return None;
        };
        let result = changes.and_then(|changes| {
            let requests = channels::app_requests(raw);
            let expected = channels::prepare_apps_with(inbox, &apps, &requests, |request, _| {
                let matched = channels::matching(&apps, &request.name);
                let [app] = matched.as_slice() else {
                    return Err(crate::STALE.into());
                };
                changes
                    .iter()
                    .filter_map(|c| c.after.as_ref())
                    .find(|b| b.identity == app.identity)
                    .map(|binding| binding.scope.clone())
                    .ok_or_else(|| crate::STALE.to_string())
            })?;
            if expected != changes {
                return Err(crate::STALE.into());
            }
            combined(self, inbox, raw, &changes, *now)
        });
        Some(self.publish(result, None))
    }
}
