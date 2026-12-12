//! Synthetic two-window clients. No Windows API, keystroke, clipboard call,
//! desktop capture, network operation or real account is used by these tests.
use base64::{engine::general_purpose::STANDARD, Engine};
use chrono::NaiveDate;
use std::{
    cell::{Cell, RefCell},
    collections::VecDeque,
};

use crate::{
    dates,
    protocol::{Client, Command, History, Scan, State, Wire},
    qq::{self, Control, GroupRow, Message, Pane, QqUi, RosterRow},
    screen::{Desktop, Point, Rect, Window},
    wechat::{self, Line, WechatUi},
};

const MAIN: Window = Window { id: 1, pid: 110 };
const SEARCH: Window = Window { id: 2, pid: 110 };
const BOUNDS: Rect = Rect::new(0, 0, 900, 720);
const LINK: Rect = Rect::new(80, 170, 180, 186);
const MENU: Rect = Rect::new(50, 144, 296, 720);
const PANEL: Rect = Rect::new(304, 180, 894, 716);
const COPY: Point = Point::new(510, 350);

fn plan(client: Client, scope: &str, dates: &str, terms: &[&str]) -> History {
    let mut args = vec![
        match client {
            Client::Qq => "qq-history",
            Client::Wechat => "wechat-history",
        }
        .to_owned(),
        "manual".into(),
        "2026-12-12".into(),
        dates.into(),
        "".into(),
        STANDARD.encode(scope),
        "3".into(),
    ];
    args.extend(terms.iter().map(|term| term.to_string()));
    let Some(Command::History(job)) = Command::parse(&args) else {
        panic!("invalid fixture")
    };
    job
}

fn execute(ui: &Fixture, job: &History) -> Vec<String> {
    let mut bytes = vec![];
    let mut wire = Wire::new(job.client, &mut bytes);
    let result = match job.client {
        Client::Qq => qq::scan(ui, job, MAIN, &mut wire),
        Client::Wechat => wechat::scan(ui, job, Some(MAIN), ui.search_window(), &mut wire),
    };
    match result {
        Ok(summary) => wire.finish(summary).unwrap(),
        Err(state) => wire.state(state).unwrap(),
    }
    // Decode only payload fields. Assert what the downstream parser receives.
    String::from_utf8(bytes)
        .unwrap()
        .lines()
        .map(|record| {
            let (tag, rest) = record.split_once('\t').unwrap();
            if tag.ends_with("_DONE") || tag.ends_with("_COVERAGE") || tag.ends_with("_STATE") {
                record.to_owned()
            } else {
                let payloads: Vec<_> = rest
                    .split('\t')
                    .map(|token| String::from_utf8(STANDARD.decode(token).unwrap()).unwrap())
                    .collect();
                format!("{tag}\t{}", payloads.join("\t"))
            }
        })
        .collect()
}

#[derive(Default)]
struct Fixture {
    active: Cell<Option<Window>>,
    opened: Cell<bool>,
    interrupted: Cell<bool>,
    interrupt_on_delay: Option<u64>,
    clicks: RefCell<Vec<(Window, Point)>>,
    queries: RefCell<Vec<String>>,
    scrolls: RefCell<Vec<(Window, i32)>>,
    roster: Vec<&'static str>,
    members: Vec<&'static str>,
    rooms: Vec<(&'static str, usize)>,
    page: Cell<usize>,
    pages: Vec<Vec<(&'static str, &'static str)>>,
    no_history_link: bool,
    images: RefCell<VecDeque<(Rect, Vec<Line>)>>,
    verified_header: bool,
    no_menu_uia: bool,
    escaped: Cell<bool>,
    foreign_copy: bool,
    pending_copy: Cell<bool>,
    copies: RefCell<VecDeque<&'static str>>,
    originals_read: Cell<usize>,
}

impl Fixture {
    fn wechat() -> Self {
        Self {
            opened: Cell::new(true),
            ..Self::default()
        }
    }

    fn image(&self, rect: Rect, content: Vec<Line>) {
        self.images.borrow_mut().push_back((rect, content));
    }

    fn catalog(&self, titles: &[(&str, usize)]) {
        self.image(BOUNDS, vec![line("共3条聊天记录", 310, 60)]);
        let mut lines = vec![];
        for (i, &(title, count)) in titles.iter().enumerate() {
            let y = 160 + i as i32 * 70;
            lines.push(line(title, 80, y));
            lines.push(line(&format!("共{count}条聊天记录"), 80, y + 25));
        }
        self.image(MENU, lines);
    }

    fn panel(&self, records: &[(&str, &str, &str)]) {
        let mut lines = vec![];
        for (i, &(author, when, body)) in records.iter().enumerate() {
            let y = 200 + i as i32 * 70;
            lines.push(line(author, 350, y));
            lines.push(line(when, 750, y));
            if !body.is_empty() {
                lines.push(line(body, 360, y + 23));
            }
        }
        self.image(PANEL, lines);
    }
}

fn line(label: &str, left: i32, top: i32) -> Line {
    Line::new(label.to_owned(), Rect::new(left, top, left + 100, top + 16))
}

impl Desktop for Fixture {
    fn bounds(&self, _: Window) -> Rect {
        BOUNDS
    }

    fn search_window(&self) -> Option<Window> {
        self.opened.get().then_some(SEARCH)
    }

    fn check(&self, window: Window) -> Scan {
        if self.interrupted.get() || self.active.get() != Some(window) {
            return Err(State::Interrupted);
        }
        Ok(())
    }

    fn focus(&self, window: Window) -> Scan {
        if self.interrupted.get() {
            return Err(State::Interrupted);
        }
        assert!(window == MAIN || self.opened.get() && window == SEARCH);
        self.active.set(Some(window));
        Ok(())
    }

    fn delay(&self, millis: u64) -> Scan {
        if self.interrupt_on_delay == Some(millis) {
            self.interrupted.set(true);
        }
        if self.interrupted.get() {
            return Err(State::Interrupted);
        }
        Ok(())
    }

    fn click(&self, window: Window, point: Point) -> Scan {
        self.check(window)?;
        assert!(BOUNDS.contains(point));
        self.clicks.borrow_mut().push((window, point));
        if window == MAIN && point == LINK.center() {
            self.opened.set(true);
            self.active.set(Some(SEARCH));
        }
        if window == SEARCH && point.x < 300 {
            self.page.set(0);
        }
        Ok(())
    }

    fn scroll(&self, window: Window, point: Point, delta: i32) -> Scan {
        self.check(window)?;
        assert!(BOUNDS.contains(point));
        self.scrolls.borrow_mut().push((window, delta));
        if window == SEARCH && point.x > 300 {
            self.page.set(self.page.get() + 1);
        }
        Ok(())
    }
}

impl QqUi for Fixture {
    fn control(&self, window: Window, which: Control) -> Option<Rect> {
        assert_eq!(window, MAIN);
        match which {
            Control::Conversations => Some(Rect::new(10, 40, 110, 300)),
            Control::Contacts => Some(Rect::new(10, 70, 30, 90)),
            Control::GroupsTab => Some(Rect::new(120, 90, 200, 115)),
            Control::ContactsList => Some(Rect::new(50, 140, 260, 700)),
            Control::Messages => Some(Rect::new(5, 32, 35, 60)),
            Control::MoreHistory => (!self.no_history_link).then_some(LINK),
        }
    }

    fn roster(&self, window: Window) -> Vec<RosterRow> {
        assert_eq!(window, MAIN);
        std::iter::once("置顶群聊 0")
            .chain(self.roster.iter().copied())
            .enumerate()
            .map(|(i, name)| {
                let top = 155 + i as i32 * 50;
                RosterRow {
                    name: name.into(),
                    position: Rect::new(70, top, 210, top + 25),
                    visible: true,
                }
            })
            .collect()
    }

    fn search_field(&self, window: Window) -> Option<Rect> {
        assert_eq!(window, MAIN);
        Some(Rect::new(50, 25, 210, 50))
    }

    fn set_query(&self, window: Window, area: Option<Rect>, text: &str) -> Scan<bool> {
        self.check(window)?;
        assert_eq!(area.is_some(), window == MAIN);
        self.queries.borrow_mut().push(text.into());
        Ok(true)
    }

    fn group_items(&self, window: Window) -> Vec<String> {
        assert_eq!(window, MAIN);
        self.members.iter().map(|&s| s.to_owned()).collect()
    }

    fn results(&self, window: Window) -> Option<Pane<GroupRow>> {
        assert_eq!(window, SEARCH);
        if self.rooms.is_empty() {
            return None;
        }
        let rows = self
            .rooms
            .iter()
            .enumerate()
            .map(|(i, &(title, count))| {
                let y = 200 + i as i32 * 40;
                GroupRow {
                    title: title.into(),
                    count: format!("{count}条相关聊天记录"),
                    position: Rect::new(50, y, 250, y + 32),
                }
            })
            .collect();
        Some(Pane { area: MENU, rows })
    }

    fn empty_results(&self, _: Window) -> bool {
        true
    }

    fn messages(&self, window: Window, today: NaiveDate) -> Option<Pane<Message>> {
        assert_eq!(window, SEARCH);
        let slice = self
            .pages
            .get(self.page.get())
            .or_else(|| self.pages.last())?;
        let rows = slice
            .iter()
            .map(|&(when, body)| Message {
                when: dates::timestamp(when, today).unwrap().0,
                body: body.into(),
            })
            .collect();
        Some(Pane { area: PANEL, rows })
    }
}

impl WechatUi for Fixture {
    fn open_search(&self, window: Window) -> Scan {
        assert_eq!(window, MAIN);
        self.check(window)
    }
    fn enter_query(&self, window: Window, term: &str) -> Scan {
        self.check(window)?;
        self.queries.borrow_mut().push(term.to_owned());
        Ok(())
    }

    fn ocr(&self, window: Window, area: Rect) -> Scan<Vec<Line>> {
        self.check(window)?;
        let (expected, image) = self
            .images
            .borrow_mut()
            .pop_front()
            .expect("unexpected screenshot");
        assert_eq!(area, expected);
        assert!(image.iter().all(|line| area.contains(line.area.center())));
        Ok(image)
    }

    fn group_header(&self, window: Window, heading: Rect, _: &str) -> bool {
        assert_eq!(window, SEARCH);
        assert_eq!(heading, Rect::new(PANEL.left, 18, PANEL.right, PANEL.top));
        self.verified_header
    }

    fn text_at(&self, _: Window, point: Point, panel: Rect) -> Option<String> {
        assert!(panel.contains(point));
        None
    }

    fn right_click(&self, window: Window, point: Point) -> Scan {
        self.check(window)?;
        assert!(PANEL.contains(point));
        Ok(())
    }

    fn copy_menu(&self, _: Window, area: Rect) -> Option<Point> {
        assert!(area.contains(COPY));
        (!self.no_menu_uia).then_some(COPY)
    }

    fn copy_click(&self, window: Window, point: Point) -> Scan {
        assert!(!self.pending_copy.replace(true));
        self.click(window, point)
    }

    fn escape(&self, window: Window) -> Scan {
        self.escaped.set(true);
        self.check(window)
    }

    fn clipboard_available(&self) -> bool {
        !self.pending_copy.get()
    }

    fn copied_text(&self, window: Window) -> Scan<Option<String>> {
        self.check(window)?;
        assert!(self.pending_copy.replace(false));
        if self.foreign_copy {
            return Err(State::Interrupted);
        }
        self.originals_read.set(self.originals_read.get() + 1);
        Ok(Some(
            self.copies
                .borrow_mut()
                .pop_front()
                .expect("unexpected Copy")
                .to_owned(),
        ))
    }
}

#[test]
fn qq_qualifies_one_group_excludes_people_and_deduplicates_scrolled_messages() {
    let ui = Fixture {
        members: vec!["高数作业群 (42人)", "高数朋友", "无关群 (10人)"],
        rooms: vec![("高数朋友", 1), ("高数作业群", 4), ("无关群", 8)],
        pages: vec![
            vec![("今天 08:00", "请提交第一份报告"), ("昨天", "收到")],
            vec![
                ("昨天", "收到"),
                ("前天", "请补交第二份报告"),
                ("12月9日", "过期报告请忽略"),
            ],
        ],
        ..Fixture::default()
    };
    let job = plan(Client::Qq, "高数\n", "2026-12-10", &["报告"]);
    assert_eq!(
        execute(&ui, &job),
        [
            "QQ_GROUP\t高数\t高数作业群",
            "QQ_MSG\t高数作业群\t2026-12-12T08:00\t请提交第一份报告",
            "QQ_MSG\t高数作业群\t2026-12-10T00:00\t请补交第二份报告",
            "QQ_DONE\t1\t2\t0",
        ]
    );
    assert_eq!(*ui.queries.borrow(), ["高数", "报告"]);
    assert_eq!(*ui.scrolls.borrow(), [(SEARCH, -360)]);
    assert_eq!(
        ui.clicks
            .borrow()
            .iter()
            .filter(|(w, _)| *w == SEARCH)
            .count(),
        1
    );
}

#[test]
fn qq_course_jobs_use_current_term_while_general_jobs_use_roster() {
    let ui = Fixture {
        members: vec!["26秋C语言课程群 (35人)", "25秋C语言课程群 (24人)"],
        roster: vec![
            "我加入的群聊 3",
            "26秋C语言课程群",
            "25秋C语言课程群",
            "机器人兴趣群",
        ],
        rooms: vec![
            ("26秋C语言课程群", 1),
            ("25秋C语言课程群", 1),
            ("机器人兴趣群", 1),
            ("个人会话", 1),
        ],
        pages: vec![vec![("今天", "作业资料通知")]],
        ..Fixture::default()
    };
    let job = plan(
        Client::Qq,
        "current:2026-2027秋季学期\nC语言\n",
        "2026-08-12,all",
        &["作业", "资料"],
    );
    let records = execute(&ui, &job);
    assert_eq!(*ui.queries.borrow(), ["26秋C语言课程群", "作业", "资料"]);
    assert_eq!(records.first().unwrap(), "QQ_GROUP\tC语言\t26秋C语言课程群");
    assert_eq!(records.last().unwrap(), "QQ_DONE\t3\t4\t0");
    assert_eq!(records.iter().filter(|msg| msg.contains("25秋")).count(), 1);
    assert_eq!(
        records.iter().filter(|msg| msg.contains("兴趣群")).count(),
        1
    );
    assert!(!records.iter().any(|msg| msg.contains("个人会话")));
}

#[test]
fn qq_ambiguous_or_missing_groups_never_expand_to_all_chats() {
    let ui = Fixture {
        members: vec!["高数A班 (21人)", "高数B班 (32人)"],
        ..Fixture::default()
    };
    let job = plan(Client::Qq, "高数\n", "all", &["作业"]);
    assert_eq!(
        execute(&ui, &job),
        ["QQ_AMBIGUOUS\t高数", "QQ_STATE\tGROUP_SCOPE_PENDING"]
    );
    assert!(!ui.opened.get());
    let bound = plan(Client::Qq, "高数\n高数已绑定群", "all", &["作业"]);
    assert_eq!(execute(&ui, &bound), ["QQ_STATE\tGROUP_SCOPE_PENDING"]);
    let no_groups = plan(Client::Qq, "", "all", &["作业"]);
    assert_eq!(
        execute(&Fixture::default(), &no_groups),
        ["QQ_STATE\tGROUPS_UNAVAILABLE"]
    );
    let mut missing_course = no_groups;
    missing_course.course = "未找到的课程".into();
    assert_eq!(
        execute(&Fixture::default(), &missing_course),
        ["QQ_STATE\tCOURSE_NOT_FOUND"]
    );
}

#[test]
fn qq_partial_search_unavailable_and_activity_cancellation() {
    let job = plan(Client::Qq, "课程群\n", "all", &["作业"]);
    let fixture = || Fixture {
        members: vec!["课程群 (20人)"],
        rooms: vec![("课程群", 99)],
        pages: vec![vec![("今天", "唯一可见消息")]],
        ..Fixture::default()
    };
    assert_eq!(
        execute(&fixture(), &job).last().unwrap(),
        "QQ_DONE\t1\t1\t1"
    );
    let no_link = Fixture {
        no_history_link: true,
        ..fixture()
    };
    assert_eq!(
        execute(&no_link, &job).last().unwrap(),
        "QQ_STATE\tSEARCH_UNAVAILABLE"
    );
    let interrupted = Fixture {
        interrupt_on_delay: Some(290),
        ..fixture()
    };
    assert_eq!(
        execute(&interrupted, &job),
        ["QQ_GROUP\t课程群\t课程群", "QQ_STATE\tINTERRUPTED"]
    );
}

#[test]
fn wechat_opens_history_verifies_original_and_reports_partial_coverage() {
    let ui = Fixture::default();
    ui.image(Rect::new(0, 0, 490, 330), vec![line("最近在搜", 30, 70)]);
    ui.image(
        Rect::new(0, 0, 520, 720),
        vec![line("聊天记录", 70, 80), line("查看全部", 80, 170)],
    );
    ui.catalog(&[("物理实验课 19:40", 3), ("其他群聊", 9)]);
    ui.panel(&[
        ("课程助教", "今天 09:10", "群公告：第3次作业本周交"),
        ("任课老师", "昨天", "第2次作业请补交"),
        ("上届同学", "12月1日", "过期内容不要复制"),
    ]);
    ui.copies
        .borrow_mut()
        .extend(["群公告：第3次作业本周交", "第4次作业请补交"]);
    let job = plan(Client::Wechat, "物理实验课\n", "2026-12-08", &["作业"]);
    assert_eq!(
        execute(&ui, &job),
        [
            "WECHAT_GROUP\t物理实验课\t物理实验课",
            "WECHAT_MSG\t物理实验课\t2026-12-12T09:10\t群公告：第3次作业本周交",
            "WECHAT_COVERAGE\t1\t1\t0",
            "WECHAT_DONE\t1\t1\t1",
        ]
    );
    assert_eq!(ui.originals_read.get(), 2);
    assert!(ui.images.borrow().is_empty());
}

#[test]
fn wechat_repeated_titles_block_both_rooms_and_prior_binding() {
    let ui = Fixture::wechat();
    ui.catalog(&[("Ａ 班", 2), ("A班", 1)]);
    let job = plan(Client::Wechat, "A班\nA班", "all", &["作业"]);
    assert_eq!(
        execute(&ui, &job),
        [
            "WECHAT_ROOM_UNCLEAR\ta班",
            "WECHAT_AMBIGUOUS\tA班",
            "WECHAT_COVERAGE\t0\t0\t1",
            "WECHAT_DONE\t0\t0\t1",
        ]
    );
    assert_eq!(ui.originals_read.get(), 0);
    assert_eq!(ui.clicks.borrow().len(), 1);
}

#[test]
fn wechat_requires_group_evidence_and_deduplicates_across_terms() {
    let ui = Fixture::wechat();
    ui.catalog(&[("课程小组", 1)]);
    ui.panel(&[("王老师", "今天", "第一份报告")]);
    ui.copies.borrow_mut().push_back("第一份报告");
    let job = plan(Client::Wechat, "", "all", &["报告"]);
    assert_eq!(
        execute(&ui, &job),
        ["WECHAT_COVERAGE\t0\t0\t1", "WECHAT_DONE\t0\t0\t1"]
    );
    let ui = Fixture::wechat();
    for _ in 0..2 {
        ui.catalog(&[("课程小组", 3)]);
        ui.panel(&[
            ("王老师", "今天", "第一份报告"),
            ("李同学", "昨天", "第二份报告"),
            ("课程助教", "前天", "第三份报告"),
        ]);
        ui.copies
            .borrow_mut()
            .extend(["第一份报告", "第二份报告", "第三份报告"]);
    }
    let job = plan(Client::Wechat, "", "all", &["报告", "作业"]);
    let records = execute(&ui, &job);
    assert_eq!(records.len(), 5);
    assert_eq!(records[3], "WECHAT_COVERAGE\t3\t0\t0");
    assert_eq!(records[4], "WECHAT_DONE\t1\t3\t0");
    assert_eq!(ui.originals_read.get(), 6);
}

#[test]
fn wechat_menu_fallback_refuses_ambiguous_copy_and_foreign_writes_cancel() {
    let fixture = || {
        let ui = Fixture {
            verified_header: true,
            ..Fixture::wechat()
        };
        ui.catalog(&[("课程小组", 1)]);
        ui.panel(&[("王老师", "今天", "第一份报告")]);
        ui
    };
    let job = plan(Client::Wechat, "", "all", &["报告"]);
    let ui = Fixture {
        no_menu_uia: true,
        ..fixture()
    };
    ui.image(
        Rect::new(180, 0, 680, 551),
        vec![
            line("复制", 440, 270),
            line("复制", 440, 295),
            line("放大阅读", 440, 320),
        ],
    );
    assert_eq!(
        execute(&ui, &job),
        ["WECHAT_COVERAGE\t0\t1\t0", "WECHAT_DONE\t1\t0\t1"]
    );
    assert!(ui.escaped.get());
    assert_eq!(ui.originals_read.get(), 0);
    let foreign = Fixture {
        foreign_copy: true,
        ..fixture()
    };
    assert_eq!(execute(&foreign, &job), ["WECHAT_STATE\tINTERRUPTED"]);
    let interrupted = Fixture {
        interrupt_on_delay: Some(610),
        ..fixture()
    };
    assert_eq!(execute(&interrupted, &job), ["WECHAT_STATE\tINTERRUPTED"]);
    assert_eq!(interrupted.originals_read.get(), 0);
}

#[test]
fn unrelated_commands_and_invalid_arguments_do_not_start_a_desktop_session() {
    assert_eq!(crate::run(&[]), None);
    assert_eq!(crate::run(&["watch".into()]), None);
    assert_eq!(crate::run(&["chat-open".into(), "OTHER".into()]), Some(2));
    assert_eq!(crate::run(&["qq-history".into()]), Some(2));
    assert_eq!(crate::run(&["wechat-history".into()]), Some(2));
}

#[test]
fn wechat_missing_search_dropdown_stops_before_typing_or_copying() {
    let ui = Fixture::default();
    ui.image(Rect::new(0, 0, 490, 330), vec![line("会话列表", 30, 70)]);
    let job = plan(Client::Wechat, "", "all", &["作业", "资料", "讲座"]);
    assert_eq!(
        execute(&ui, &job),
        ["WECHAT_COVERAGE\t0\t0\t0", "WECHAT_DONE\t0\t0\t1"]
    );
    assert!(ui.queries.borrow().is_empty());
    assert!(ui.clicks.borrow().is_empty());
    assert_eq!(ui.originals_read.get(), 0);
}

#[test]
fn wechat_retries_unread_overlap_without_double_counting() {
    let ui = Fixture {
        verified_header: true,
        ..Fixture::wechat()
    };
    ui.catalog(&[("课程小组", 2)]);
    ui.panel(&[("王老师", "今天", "第一份报告")]);
    ui.panel(&[
        ("王老师", "今天", "第一份报告"),
        ("李同学", "昨天", "第二份报告"),
    ]);
    ui.copies
        .borrow_mut()
        .extend(["内容不符", "第一份报告", "第二份报告"]);
    let job = plan(Client::Wechat, "", "all", &["报告"]);
    let records = execute(&ui, &job);
    assert_eq!(records.len(), 4);
    assert_eq!(records[2], "WECHAT_COVERAGE\t2\t0\t0");
    assert_eq!(records[3], "WECHAT_DONE\t1\t2\t0");
    assert_eq!(ui.originals_read.get(), 3);
    assert_eq!(*ui.scrolls.borrow(), [(SEARCH, -360)]);
}

#[test]
fn wechat_a_broad_first_term_never_starves_the_last_learned_cue() {
    let ui = Fixture {
        verified_header: true,
        ..Fixture::wechat()
    };
    let terms = [
        "作业",
        "报名",
        "资料",
        "群公告",
        "实验",
        "论文",
        "练习",
        "报告",
        "数学",
        "程序",
        "答辩",
        "项目",
        "英语",
        "讨论",
        "成绩",
        "选课",
        "补交",
        "重交",
    ];
    for _ in terms {
        ui.catalog(&[("课程小组", 3)]);
        ui.panel(&[
            ("王老师", "今天", "请交报告"),
            ("李同学", "昨天", "请交报告"),
            ("课程助教", "前天", "请交报告"),
        ]);
    }
    ui.copies.borrow_mut().extend(["请交报告"; 48]);
    let records = execute(&ui, &plan(Client::Wechat, "", "all", &terms));
    assert_eq!(*ui.queries.borrow(), terms);
    assert_eq!(ui.originals_read.get(), 48);
    assert!(ui.images.borrow().is_empty());
    assert_eq!(records.last().unwrap(), "WECHAT_DONE\t1\t3\t1");
}
