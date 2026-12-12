//! All tests use an isolated, synthetic directory. Even the enabled Agent
//! tests use in-process transcripts, never a bridge, provider or credentials.
mod assistant;
mod lookups;
mod receipts;

use super::*;
use easyddl_channels::App;
use easyddl_domain::{Evidence, Item};
use easyddl_lectures as lectures;
use easyddl_model::TransportError;
use easyddl_rules::{InstructionMemory, Rule, Scope};
use serde_json::{json, Value};
use std::{
    path::PathBuf,
    sync::{
        atomic::{AtomicUsize, Ordering},
        Mutex,
    },
    time::{Duration, Instant},
};
use worker::Clients;

const NOW: i64 = 1_796_385_600_000; // 2026-12-04 12:00 UTC

#[derive(Default)]
struct Script {
    requests: Mutex<Vec<Value>>,
    replies: Mutex<VecDeque<Result<Value, TransportError>>>,
    logins: Mutex<Vec<bool>>,
    lectures: Mutex<VecDeque<Result<lectures::Outcome, String>>>,
    catalogs: AtomicUsize,
    filters: Mutex<Vec<String>>,
}

impl Clients for Script {
    fn request(&self, _: &Configuration, body: Value) -> Result<Value, TransportError> {
        self.requests.lock().unwrap().push(body);
        self.replies
            .lock()
            .unwrap()
            .pop_front()
            .unwrap_or_else(|| Err(TransportError::Failed("未安排的模拟请求。".into())))
    }
    fn catalog(&self) -> Result<Vec<App>, String> {
        self.catalogs.fetch_add(1, Ordering::SeqCst);
        Ok(easyddl_channels::installed(vec![(
            "Fixture.Identity".into(),
            "模拟应用".into(),
        )]))
    }
    fn scope(
        &self,
        _: &Configuration,
        text: &str,
        _: Option<&Scope>,
        _: &InstructionMemory,
    ) -> Result<Scope, String> {
        self.filters.lock().unwrap().push(text.to_owned());
        Ok(Scope::new(&["EVENT"]))
    }
    fn lectures(
        &self,
        _: &lectures::Request,
        interactive: bool,
        active: &dyn Fn() -> bool,
    ) -> Result<lectures::Outcome, String> {
        if !active() {
            return Err("已取消模拟查询。".into());
        }
        self.logins.lock().unwrap().push(interactive);
        self.lectures
            .lock()
            .unwrap()
            .pop_front()
            .unwrap_or_else(|| Err("未安排的模拟讲座查询。".into()))
    }
}

fn tool(name: &str, args: Value) -> Value {
    json!({"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
        {"type":"function","id":"fixture-call","function":{"name":name,"arguments":args.to_string()}}
    ]}}]})
}

fn answer(text: &str) -> Value {
    json!({"choices":[{"message":{"role":"assistant","content":text}}]})
}

struct Fixture {
    chat: Conversation,
    inbox: Inbox,
    script: Arc<Script>,
    directory: tempfile::TempDir,
}

impl Fixture {
    fn new(offline: bool) -> Self {
        let root = std::env::var_os("CARGO_TARGET_DIR")
            .map(PathBuf::from)
            .unwrap_or_else(std::env::temp_dir);
        let directory = tempfile::Builder::new()
            .prefix("conversation-synthetic-")
            .tempdir_in(root)
            .unwrap();
        let script = Arc::new(Script::default());
        let mut chat = Conversation::new(directory.path(), offline);
        chat.env.clients = script.clone();
        Self {
            chat,
            inbox: Inbox::default(),
            script,
            directory,
        }
    }
    fn configure(&mut self) {
        self.chat
            .env
            .model
            .configure("https://fixture.invalid/v1", "synthetic", "", false)
            .unwrap();
        self.chat.refresh_model();
    }
    fn agent() -> Self {
        let mut f = Self::new(false);
        f.configure();
        f.chat.set_agent(true).unwrap();
        f
    }
    fn item(&mut self) -> i64 {
        let key = format!("{:064x}", self.inbox.next_id);
        self.inbox.insert(Item {
            title: "模拟作业".into(),
            kind: "HOMEWORK".into(),
            identity: format!("fixture-{key}"),
            updated: NOW,
            evidence: vec![Evidence {
                channel: "WECHAT".into(),
                origin: "实验课程".into(),
                key,
                time: NOW,
                body: "模拟作业，12月20日截止。".into(),
                ..Default::default()
            }],
            ..Default::default()
        })
    }
    fn wechat(&mut self) {
        let mut rules = Rule::from_inbox(&self.inbox);
        rules.sources.insert("WECHAT".into());
        rules
            .chat_groups
            .insert("WECHAT".into(), vec!["实验课程".into()]);
        rules.write(&mut self.inbox).unwrap();
    }
    fn queue(&self, replies: impl IntoIterator<Item = Value>) {
        self.script
            .replies
            .lock()
            .unwrap()
            .extend(replies.into_iter().map(Ok));
    }
    fn ask(&mut self, text: &str) -> Vec<Effect> {
        self.chat
            .submit(&mut self.inbox, text, Context::General, NOW)
    }
    fn poll(&mut self) -> Vec<Effect> {
        let mut effects = Vec::new();
        let deadline = Instant::now() + Duration::from_secs(15);
        while self.chat.busy() && !self.chat.current.saving() {
            effects.extend(self.chat.poll(&mut self.inbox, NOW + 5));
            assert!(Instant::now() < deadline, "synthetic worker timed out");
            std::thread::yield_now();
        }
        effects
    }
    fn latest(&self) -> &Message {
        self.chat.transcript().last().unwrap()
    }
    fn buttons(&self) -> impl Iterator<Item = &Button> {
        self.chat.transcript().iter().flat_map(|m| m.buttons.iter())
    }
    fn button(&self, kind: ButtonKind) -> ButtonId {
        self.buttons()
            .find(|b| b.kind == kind)
            .unwrap_or_else(|| panic!("missing {kind:?} in {}", self.latest().text))
            .id
    }
    fn label(&self, text: &str) -> ButtonId {
        self.buttons()
            .find(|b| b.label.contains(text))
            .unwrap_or_else(|| panic!("missing {text} in {}", self.latest().text))
            .id
    }
    fn press(&mut self, id: ButtonId) -> Vec<Effect> {
        self.chat.press(&mut self.inbox, id, NOW + 10)
    }
    fn click(&mut self, kind: ButtonKind) -> Vec<Effect> {
        self.press(self.button(kind))
    }
    fn save(&mut self) -> Vec<Effect> {
        self.chat.saved(true, NOW + 11)
    }
    fn no_external_calls(&self) {
        assert!(self.script.requests.lock().unwrap().is_empty());
        assert!(self.script.logins.lock().unwrap().is_empty());
        assert!(self.script.filters.lock().unwrap().is_empty());
        assert_eq!(self.script.catalogs.load(Ordering::SeqCst), 0);
    }
}

#[test]
fn first_open_uses_example_reopen_preserves_drafts_and_new_conversation_is_blank() {
    let mut f = Fixture::new(true);
    assert_eq!(f.chat.draft(), INTAKE_EXAMPLE);
    assert!(!f.chat.configured() && !f.chat.agent());
    assert!(f.chat.set_agent(true).is_err());
    assert_eq!(f.chat.examples().len(), 3);
    f.chat.set_draft("  保留\r\n  草稿  ");
    let before = f.chat.revision();
    f.chat.open(Context::General, "");
    assert_eq!(before, f.chat.revision());
    f.chat.open(Context::Item(8), "事项草稿");
    assert!(f.chat.examples().is_empty());
    f.chat.open(Context::Deadline(8), "截止时间草稿");
    f.chat.open(Context::Item(8), "");
    assert_eq!(f.chat.draft(), "事项草稿");
    f.chat.open(Context::General, "");
    assert_eq!(f.chat.draft(), "  保留\r\n  草稿  ");
    f.chat.reset();
    assert!(f.chat.draft().is_empty() && f.chat.transcript().is_empty());
    f.chat.open(Context::Item(8), "");
    assert_eq!(f.chat.draft(), "");
    f.no_external_calls();
}

#[test]
fn local_preview_preserves_original_text_and_stale_handles_are_inert() {
    let mut f = Fixture::new(true);
    let text = format!("  {INTAKE_EXAMPLE}\r\n");
    let original = f.inbox.clone();
    assert!(f.ask(&text).is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Preview, "{}", f.latest().text);
    let preview = f.latest().text.clone();
    assert_eq!(f.buttons().filter(|b| b.label == "修改要求").count(), 1);
    assert_eq!(f.chat.transcript()[0].text, text);
    assert_eq!(f.chat.transcript()[0].role, Role::User);
    assert_eq!(f.latest().role, Role::Local);
    assert_eq!(f.latest().at, NOW);
    let old = f.button(ButtonKind::Confirm);
    f.chat.open(Context::Item(7), "");
    assert!(f.press(old).is_empty());
    f.chat.open(Context::General, "");
    assert_eq!(f.latest().text, preview);
    assert_eq!(
        f.click(ButtonKind::Refine),
        [Effect::Compose {
            context: Context::General,
            text: text.clone()
        }]
    );
    assert_eq!(f.chat.draft(), text);
    assert_eq!(f.latest().text, preview);
    assert!(f.press(old).is_empty());
    assert_eq!(f.inbox, original);
    f.ask(&text);
    let cancel = f.button(ButtonKind::Cancel);
    let confirm = f.button(ButtonKind::Confirm);
    f.press(cancel);
    assert_eq!(f.latest().kind, ReplyKind::Cancelled);
    f.press(confirm);
    assert_eq!(f.inbox, original);
    f.no_external_calls();
}

#[test]
fn saving_is_a_barrier_rollback_restores_local_approval_and_undo_requires_save() {
    let mut f = Fixture::new(true);
    let before = f.inbox.clone();
    f.ask(INTAKE_EXAMPLE);
    let first = f.button(ButtonKind::Confirm);
    assert_eq!(f.press(first), [Effect::Changed]);
    assert_ne!(f.inbox, before);
    assert!(f.chat.busy());
    assert_ne!(f.latest().kind, ReplyKind::Applied);
    assert!(f.press(first).is_empty());
    assert!(f.ask("其他问题").is_empty());
    f.inbox = before.clone();
    assert!(f.chat.saved(false, NOW + 11).is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert!(!f.chat.busy());
    assert!(f.press(first).is_empty());
    assert_eq!(f.inbox, before);
    assert_ne!(f.button(ButtonKind::Confirm), first);
    assert_eq!(f.click(ButtonKind::Confirm), [Effect::Changed]);
    assert!(f.save().is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Applied);
    let undo = f.button(ButtonKind::Undo);
    assert_eq!(f.press(undo), [Effect::Changed]);
    assert!(f.save().is_empty());
    assert!(f.press(undo).is_empty());
    assert_eq!(Rule::from_inbox(&f.inbox), Rule::from_inbox(&before));
    assert!(f.save().is_empty());
    f.no_external_calls();
}

#[test]
fn explicit_memory_shortcut_is_local_and_reset_does_not_clear_saved_facts() {
    let mut f = Fixture::agent();
    let mut memory = InstructionMemory::from_inbox(&f.inbox);
    memory.edit_note("模拟课程周五上课", false).unwrap();
    memory.write(&mut f.inbox).unwrap();
    let before = f.inbox.clone();
    f.chat.memory(&f.inbox, NOW);
    assert!(f.latest().text.contains("模拟课程"));
    let clear = f.label("清除记忆");
    f.press(clear);
    assert_eq!(f.latest().kind, ReplyKind::Preview);
    let confirmation = f.button(ButtonKind::Confirm);
    f.chat.reset();
    assert!(f.chat.agent() && f.chat.transcript().is_empty());
    assert!(f.press(confirmation).is_empty());
    assert_eq!(f.inbox, before);
    f.ask("清除记忆");
    assert_eq!(f.click(ButtonKind::Confirm), [Effect::Changed]);
    f.save();
    assert_eq!(f.latest().kind, ReplyKind::Applied);
    assert!(InstructionMemory::from_inbox(&f.inbox).notes.is_empty());
    f.no_external_calls();
}

#[test]
fn dedicated_import_usage_and_paste_examples_remain_local_in_agent_mode() {
    let mut f = Fixture::agent();
    f.ask(PASTE_EXAMPLE);
    assert_eq!(f.latest().role, Role::Local);
    let placeholder = f.label("填入粘贴示例");
    assert_eq!(
        f.press(placeholder),
        [Effect::Compose {
            context: Context::General,
            text: PASTE_EXAMPLE.into()
        }]
    );
    let text = "模拟课程作业\n请于12月20日前提交模拟报告。\n自动处理";
    assert_eq!(f.ask(text), [Effect::Changed]);
    assert_eq!(f.latest().text, text);
    f.save();
    assert_eq!(f.latest().kind, ReplyKind::Applied);
    assert!(!f.inbox.items.is_empty());
    assert_eq!(
        f.chat.manual(
            &mut f.inbox,
            "IMPORT",
            "模拟来源",
            "另一份模拟笔记",
            "REFERENCE",
            NOW
        ),
        [Effect::Changed]
    );
    f.save();
    assert_eq!(f.latest().role, Role::Local);
    assert!(f.ask("查看模型用量").is_empty());
    assert!(f.latest().text.contains("本机"));
    f.chat.rules(&mut f.inbox, NOW);
    assert_eq!(f.latest().role, Role::Local);
    f.no_external_calls();
}

#[test]
fn history_limits_lengths_and_debug_output() {
    let mut f = Fixture::new(true);
    let long = "😀".repeat(501);
    f.ask(&long);
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert_eq!(f.chat.draft(), long);
    let item = f.item();
    f.chat.submit(
        &mut f.inbox,
        &"字".repeat(201),
        Context::Deadline(item),
        NOW,
    );
    assert_eq!(f.latest().kind, ReplyKind::Error);
    f.ask("帮我把界面改成蓝色");
    assert!(f.latest().text.contains("Agent"));
    for n in 1..=14 {
        f.chat
            .submit(&mut f.inbox, "帮助", Context::General, NOW + n);
    }
    assert_eq!(
        f.chat
            .transcript()
            .iter()
            .filter(|m| m.role == Role::User)
            .count(),
        12
    );
    assert_eq!(f.chat.transcript()[0].at, NOW + 3);
    let rendered = format!("{:?}", f.chat.transcript());
    assert!(!rendered.contains("帮助"));
    assert!(!format!(
        "{:?}",
        Effect::Compose {
            context: Context::General,
            text: "模拟内容".into()
        }
    )
    .contains("模拟内容"));
    f.no_external_calls();
}

#[test]
fn replaced_item_cannot_inherit_a_prior_composer_context() {
    let mut f = Fixture::new(true);
    let item = f.item();
    f.chat
        .submit(&mut f.inbox, "什么时候截止", Context::Item(item), NOW);
    if f.chat.busy() {
        f.save();
    }
    f.inbox.items[0].evidence[0].key = "f".repeat(64);
    let before = f.inbox.clone();
    assert!(f
        .chat
        .submit(
            &mut f.inbox,
            "把这条标记为已处理",
            Context::Item(item),
            NOW + 1
        )
        .is_empty());
    assert_eq!(f.latest().kind, ReplyKind::Error);
    assert_eq!(f.inbox, before);
    f.no_external_calls();
}

#[test]
fn opening_a_recycled_item_id_clears_only_that_items_draft() {
    let mut f = Fixture::new(true);
    let item = f.item();
    let context = Context::Item(item);
    f.chat.set_draft("普通草稿");
    f.chat.open_in(&f.inbox, context, "第一条的草稿").unwrap();
    f.chat.open(Context::General, "");
    f.inbox.items[0].evidence[0].key = "c".repeat(64);
    f.chat.open_in(&f.inbox, context, "").unwrap();
    assert!(f.chat.draft().is_empty());
    assert!(f.chat.transcript().is_empty());
    assert!(f.chat.open_in(&f.inbox, Context::Item(999), "").is_err());
    f.chat.open(Context::General, "");
    assert_eq!(f.chat.draft(), "普通草稿");
    f.no_external_calls();
}
