//! End-to-end, in-memory conversation flows. No operating system, account,
//! notification, network or model access in any fixture.
use super::*;
use chrono::{Local, TimeZone};
use easyddl_domain::{Evidence, Item};
use easyddl_rules::{self as rules, InstructionMemory, ItemRules, Rule};

mod intake;
mod lectures;

const HOUR: i64 = 3_600_000;
const DAY: i64 = 24 * HOUR;

fn now() -> i64 {
    Local
        .with_ymd_and_hms(2026, 12, 12, 10, 0, 0)
        .single()
        .unwrap()
        .timestamp_millis()
}

fn item(id: i64, kind: &str, title: &str, channel: &str, due: Option<i64>) -> Item {
    Item {
        id,
        kind: kind.into(),
        title: title.into(),
        due,
        identity: format!("synthetic-{id}"),
        updated: now() - DAY + id,
        evidence: vec![Evidence {
            channel: channel.into(),
            origin: "工程群".into(),
            time: now() - DAY + id,
            key: format!("{id:064x}"),
            body: format!("{title}\n请同学们完成并提交，详见课程说明。"),
            ..Default::default()
        }],
        ..Default::default()
    }
}

#[derive(Default)]
struct Fixture {
    db: Inbox,
    session: Conversation,
}
#[test]
fn today_only_lists_unfinished_homework_and_reset_drops_the_references_only() {
    let mut f = Fixture::agenda();
    f.db.set("rule.memory", "[]");
    let items = f.db.items.clone();
    f.search("今天有哪些作业？", &[1]);
    assert_eq!(recent_selection(&f.db), [1]);
    let habits = f.db.get("rule.memory").to_owned();
    assert!(habits.contains("agendaHabits"));
    assert!(forget_context(&mut f.db));
    assert!(!forget_context(&mut f.db));
    assert_eq!(items, f.db.items);
    assert_eq!(habits, f.db.get("rule.memory"));
    assert!(recent_selection(&f.db).is_empty());
}
impl Fixture {
    fn agenda() -> Self {
        let mut f = Self::default();
        f.db.items = vec![
            item(1, "HOMEWORK", "电路 · 实验一", "QQ", Some(now() + HOUR * 5)),
            item(
                2,
                "HOMEWORK",
                "高数 · 第三章",
                "WECHAT",
                Some(now() + DAY + 4 * HOUR),
            ),
            item(3, "EVENT", "科学节报名", "QQ", Some(now() + 2 * HOUR)),
            item(
                4,
                "HOMEWORK",
                "英语 · 书面报告",
                "QQ",
                Some(now() + DAY * 4),
            ),
            item(5, "SCHEDULE", "讨论会", "IMPORT", Some(now() + 2 * DAY)),
            item(6, "REFERENCE", "论文阅读清单", "IMPORT", None),
        ];
        f.db.next_id = 7;
        f
    }

    fn ask(&mut self, text: &str) -> Reply {
        self.in_context(text, Context::General)
    }
    fn in_context(&mut self, text: &str, context: Context) -> Reply {
        self.session.submit(&mut self.db, text, context, now())
    }
    fn by(&self, kind: ActionKind) -> Action {
        let reply = self.session.current();
        reply
            .buttons
            .iter()
            .find(|b| b.action.kind == kind)
            .unwrap_or_else(|| panic!("missing {kind:?} on {reply:?}"))
            .action
    }
    fn label(&self, text: &str) -> Action {
        let reply = self.session.current();
        reply
            .buttons
            .iter()
            .find(|b| b.label.contains(text))
            .unwrap_or_else(|| panic!("missing {text} on {reply:?}"))
            .action
    }
    fn press(&mut self, action: Action) -> Reply {
        self.session.press(&mut self.db, action, now())
    }
    fn tap(&mut self, text: &str) -> Reply {
        self.press(self.label(text))
    }
    fn confirm(&mut self) -> Reply {
        self.press(self.by(ActionKind::Confirm))
    }
    fn cancel(&mut self) -> Reply {
        self.press(self.by(ActionKind::Cancel))
    }
    fn preview(&mut self, text: &str) -> Reply {
        let db = self.db.clone();
        let reply = self.ask(text);
        assert_eq!(reply.kind, ReplyKind::Preview, "{text} => {reply:?}");
        assert!(!reply.changed && reply.effect.is_none());
        assert_eq!(db, self.db);
        reply
    }
    fn approve(&mut self, text: &str) -> Reply {
        self.preview(text);
        let reply = self.confirm();
        assert_eq!(reply.kind, ReplyKind::Applied, "{text} => {reply:?}");
        assert!(reply.changed);
        reply
    }

    fn search(&mut self, text: &str, ids: &[i64]) -> Reply {
        let reply = self.ask(text);
        assert_eq!(reply.kind, ReplyKind::Answer, "{text} => {reply:?}");
        assert_eq!(reply.ids, ids, "{text} => {reply:?}");
        reply
    }
}
