use super::*;
use easyddl_lectures::{self as lectures, Outcome, Page, LECTURE_EXAMPLE};
use std::fmt::Write;

fn fixture() -> Page {
    let mut grid = String::from("<table><tr><th>节次</th>");
    for day in "一二三四五六日".chars() {
        write!(grid, "<th>星期{day}</th>").unwrap();
    }
    grid.push_str("</tr>");
    for section in 1..=12 {
        write!(grid, "<tr><th>{section}</th>").unwrap();
        for weekday in 1..=7 {
            let text = if weekday == 6 && section == 10 {
                "本学期课程"
            } else {
                ""
            };
            write!(grid, "<td>{text}</td>").unwrap();
        }
        grid.push_str("</tr>");
    }
    grid.push_str("</table>");
    let listing = r#"<table><tr><th>主题</th><th>讲座名称</th><th>讲座时间</th></tr>
        <tr><td>科学前沿进展名家系列讲座III</td><td>量子光学</td><td>2026-12-19 16:00~17:00</td></tr>
        <tr><td>科学前沿进展名家系列讲座III</td><td>神经网络</td><td>2026-12-19 19:00~20:00</td></tr>
        <tr><td>科学前沿进展名家系列讲座III</td><td>天体进化</td><td>2026-12-19 18:00</td></tr>
        <tr><td>科学前沿进展名家系列讲座II</td><td>化学前沿</td><td>2026-12-19 14:00~16:00</td></tr>
        <tr><td>科学前沿进展名家系列讲座III</td><td>科学史</td><td>2026-12-20 14:00~15:00</td></tr>
        </table>"#;
    Page {
        schedule: grid,
        lectures: listing.into(),
    }
}

fn begin(f: &mut Fixture, text: &str) -> (u64, Request) {
    let reply = f.ask(text);
    let Some(Effect::Lectures {
        turn,
        request,
        interactive: false,
    }) = reply.effect
    else {
        panic!("{text} => {reply:?}");
    };
    (turn, request)
}

#[test]
fn campus_queries_go_only_to_the_correct_portal_and_ask_before_login() {
    for (text, humanities) in [("查询科沿三讲座", false), ("查询人文讲座", true)] {
        let mut f = Fixture::default();
        let (turn, request) = begin(&mut f, text);
        assert_eq!(request.humanities(), humanities);
        assert!(!request.import_items);
        let next = f
            .session
            .lectures(turn, Ok(Outcome::LoginRequired))
            .unwrap();
        assert!(next.text.contains("登录国科大选课系统"));
        assert!(next.effect.is_none());
        let Some(Effect::Lectures {
            turn: login,
            request: resumed,
            interactive: true,
        }) = f.tap("登录").effect
        else {
            panic!();
        };
        assert_ne!(login, turn);
        assert_eq!(resumed, request);
        assert!(f
            .session
            .lectures(turn, Ok(Outcome::LoginRequired))
            .is_none());
        let err = f
            .session
            .lectures(login, Err("cookie=value https://example.test".into()))
            .unwrap();
        assert!(!err.text.contains("value") && !err.text.contains("//"));
        let Some(Effect::Lectures {
            turn: retry,
            interactive: false,
            ..
        }) = f.tap("重试").effect
        else {
            panic!();
        };
        f.session.reset();
        assert!(f
            .session
            .lectures(retry, Ok(Outcome::LoginRequired))
            .is_none());
        assert_eq!(f.db, Inbox::default());
    }
}

#[test]
fn readonly_and_unknown_timetables_offer_no_import() {
    for (text, clear_schedule) in [("查询科沿三讲座", false), (LECTURE_EXAMPLE, true)] {
        let mut f = Fixture::default();
        let (turn, request) = begin(&mut f, text);
        let mut page = fixture();
        if clear_schedule {
            page.schedule.clear();
        }
        let result = lectures::preview(&page, &request, now()).unwrap();
        let reply = f
            .session
            .lectures(turn, Ok(Outcome::Preview(result)))
            .unwrap();
        assert_eq!(reply.kind, ReplyKind::Answer, "{reply:?}");
        assert!(reply
            .buttons
            .iter()
            .all(|b| b.action.kind != ActionKind::Confirm));
        assert_eq!(f.db, Inbox::default());
    }
}

#[test]
fn import_selects_only_known_available_lectures_once_even_after_semester_configuration() {
    let mut f = Fixture::default();
    f.approve(INTAKE_EXAMPLE);
    let (turn, request) = begin(&mut f, LECTURE_EXAMPLE);
    assert!(request.check_schedule && request.import_items);
    let result = lectures::preview(&fixture(), &request, now()).unwrap();
    assert_eq!(result.selectable_indices().len(), 2, "{result:?}");
    let first = f
        .session
        .lectures(turn, Ok(Outcome::Preview(result)))
        .unwrap();
    assert_eq!(first.kind, ReplyKind::Preview, "{first:?}");
    let initial = f.by(ActionKind::Confirm);
    let options = f.tap("选择场次");
    assert!(options.text.contains("量子光学") && options.text.contains("科学史"));
    assert!(!options.text.contains("神经网络") && !options.text.contains("天体进化"));
    let selected = f.tap("取消第 1 场");
    assert!(selected.text.contains("已选 1 场"));
    assert_eq!(f.press(initial).kind, ReplyKind::Error);
    assert!(f.db.items.is_empty());
    let reply = f.confirm();
    assert_eq!(reply.kind, ReplyKind::Applied, "{reply:?}");
    assert!(reply.changed);
    assert_eq!(f.db.items.len(), 1);
    assert_eq!(f.db.items[0].title, "科学史");
    assert_eq!(f.db.items[0].kind, "SCHEDULE");
    assert_eq!(f.db.items[0].evidence[0].link, lectures::lectures(false));
}

#[test]
fn cancellation_and_time_invalidity_prevent_late_import() {
    let mut f = Fixture::default();
    let (turn, request) = begin(&mut f, LECTURE_EXAMPLE);
    f.cancel();
    assert!(f
        .session
        .lectures(turn, Ok(Outcome::LoginRequired))
        .is_none());
    let (turn, _) = begin(&mut f, LECTURE_EXAMPLE);
    let result = lectures::preview(&fixture(), &request, now()).unwrap();
    f.session
        .lectures(turn, Ok(Outcome::Preview(result)))
        .unwrap();
    let action = f.by(ActionKind::Confirm);
    let late = f.session.press(&mut f.db, action, now() + 12 * DAY);
    assert_eq!(late.kind, ReplyKind::Error);
    assert!(f.db.items.is_empty());
}
