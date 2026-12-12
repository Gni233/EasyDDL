use chrono::DateTime;
use easyddl_lectures::{
    lectures, local_at, preview, request, Availability, Page, Preview, LECTURE_EXAMPLE,
};
use serde_json::json;
use std::fmt::Write;

fn instant(stamp: &str) -> i64 {
    DateTime::parse_from_rfc3339(stamp)
        .unwrap()
        .timestamp_millis()
}

fn now() -> i64 {
    instant("2026-12-04T12:00:00Z")
}

fn grid(weekday: usize, section: usize) -> String {
    let mut html = String::from("<table><tr><th>节次</th>");
    for day in "一二三四五六日".chars() {
        write!(html, "<th>星期{day}</th>").unwrap();
    }
    html.push_str("</tr>");
    for row in 1..=12 {
        write!(html, "<tr><th>{row}</th>").unwrap();
        for day in 1..=7 {
            if row == section && day == weekday {
                html.push_str("<td>数学</td>");
            } else {
                html.push_str("<td></td>");
            }
        }
        html.push_str("</tr>");
    }
    html.push_str("</table>");
    html
}

const LISTING: &str = r#"
    <table>
    <tr><th>主题</th><th>讲座名称</th><th>报告人</th><th>讲座时间</th></tr>
    <tr><td>科学前沿进展名家系列讲座III</td><td>可参加场次</td><td>教师</td><td>2026-12-05 16:00~17:00</td></tr>
    <tr><td>科学前沿进展名家系列讲座III</td><td>可能占用场次</td><td>教师</td><td>2026-12-05 19:00--20:00</td></tr>
    <tr><td>科学前沿进展名家系列讲座II</td><td>其他系列</td><td>教师</td><td>2026-12-05 16:00~17:00</td></tr>
    <tr><td>科学前沿进展名家系列讲座Ⅲ</td><td>结束待定</td><td>教师</td><td>2026-12-05 18:00</td></tr>
    </table>"#;

fn check(schedule: &str, listing: &str, instruction: &str) -> Preview {
    let query = local_at(instruction, now()).unwrap();
    preview(
        &Page {
            schedule: schedule.to_owned(),
            lectures: listing.to_owned(),
        },
        &query,
        now(),
    )
    .unwrap()
}

#[test]
fn official_weekly_table_only_selects_known_free_lectures() {
    let result = check(&grid(6, 10), LISTING, LECTURE_EXAMPLE);
    assert!(result.timetable_available && result.listings_available);
    assert_eq!(result.free, 1);
    assert_eq!(result.unverified, 2);
    assert_eq!(result.possible_conflicts, 1);
    assert_eq!(result.overlaps, 0);
    assert!(result
        .status
        .contains("可汇入 1 场，撞课 0 场，待核对 2 场"));
    assert!(result.coverage.contains("两个校区"));
    assert_eq!(result.rows.len(), 3);
    assert_eq!(result.rows[0].title, "可参加场次");
    assert_eq!(result.rows[0].availability, Availability::Free);
    assert_eq!(result.rows[1].title, "结束待定");
    assert_eq!(result.rows[1].availability, Availability::Unverified);
    assert_eq!(result.rows[2].title, "可能占用场次");
    assert_eq!(result.rows[2].availability, Availability::PossibleConflict);
    assert_eq!(result.selectable_indices(), [0]);
    assert!(result.inputs(&[0, 1]).is_err());
    assert!(result.inputs(&[2]).is_err());
    assert!(result.inputs(&[999]).is_err());
    assert!(result.inputs(&[]).is_err());
    let imported = result.inputs(&[0, 0]).unwrap();
    assert_eq!(imported.len(), 1);
    let first = &imported[0];
    assert_eq!(first.kind, "SCHEDULE");
    assert_eq!(first.title, "可参加场次");
    assert_eq!(first.due, Some(instant("2026-12-05T08:00:00Z")));
    assert_eq!(first.evidence.time, first.due.unwrap());
    assert_eq!(first.evidence.channel, "IMPORT");
    assert_eq!(first.evidence.origin, "国科大 · 科沿三");
    assert_eq!(first.evidence.link, lectures(false));
    assert!(first.identity.is_empty() && first.evidence.key.is_empty());
    assert_eq!(
        first.evidence.body,
        "可参加场次\n开始 2026-12-05 16:00\n结束 2026-12-05 17:00\n科学前沿进展名家系列讲座III 可参加场次 教师 2026-12-05 16:00~17:00\nhttps://jwxk.ucas.ac.cn/subject/lecture"
    );
    assert!(!first.evidence.body.contains("数学"));
}

#[test]
fn listing_queries_never_need_a_personal_schedule_or_allow_import() {
    let result = check(&grid(6, 10), LISTING, "查询科沿三讲座");
    assert!(!result.timetable_available && result.listings_available);
    assert!(result.answer.contains("3 场"));
    assert!(result.answer.contains("12月5日 18:00"));
    assert!(result.answer.contains("可能占用场次"));
    assert!(!result.answer.contains("其他系列"));
    assert!(result
        .rows
        .iter()
        .all(|row| row.availability == Availability::Unchecked));
    assert!(result.selectable_indices().is_empty());
    assert!(result.inputs(&[0]).is_err());
    let compared = check(&grid(6, 10), LISTING, "只查询不撞课的科沿三讲座");
    assert_eq!(compared.free, 1);
    assert!(compared.selectable_indices().is_empty());
    assert!(compared.inputs(&[0]).is_err());
    let all_science = check("", LISTING, "查询科学前沿讲座");
    assert_eq!(all_science.rows.len(), 4);
    assert!(all_science.answer.contains("其他系列"));
}

#[test]
fn unreadable_grids_never_grant_availability() {
    let standard = grid(6, 10);
    for schedule in [
        String::new(),
        "<table></table>".into(),
        standard.replace("<th>12</th>", "<th>11</th>"),
        standard.replace("<th>12</th>", "<th>13</th>"),
        standard.replace("<th>12</th>", "<th>0</th>"),
        standard.replace("<th>12</th>", "<th>未知</th>"),
        standard.replace("<th>星期日</th>", "<th>星期一</th>"),
        standard.replace("<td>数学</td>", ""),
        standard.replace("<td>数学</td>", "<td rowspan='2'>数学</td>"),
        standard.replace("<td>数学</td>", "<td colspan='2'>数学</td>"),
        standard.replace("<td>数学</td>", "<td><img alt='数学'></td>"),
        standard.replace(
            "<td>数学</td>",
            "<td><table><tr><td>数学</td></tr></table></td>",
        ),
    ] {
        let result = check(&schedule, LISTING, LECTURE_EXAMPLE);
        assert!(!result.timetable_available);
        assert_eq!(result.free, 0);
        assert_eq!(result.unverified, 3);
        assert!(result.answer.contains("个人课表"));
        assert!(result.selectable_indices().is_empty());
    }
}

#[test]
fn separate_date_and_end_columns_honor_inclusive_filters_and_keywords() {
    let html = r#"<table><thead>
       <tr><th>讲 座 题 目</th><th>报告日期</th><th>开始时间</th><th>报告结束时间</th><th>举办地点</th><th>报告人</th></tr>
       </thead><tbody>
       <tr><td>报告乙</td><td>2026年12月6日</td><td>16：00</td><td>17：30</td><td>教室 Ａ</td><td>吴老师</td></tr>
       <tr><td>报告<b>甲</b><script>忽略</script></td><td>2026/12/5</td><td>9:05</td><td>10:20</td><td>教室 A</td><td>周老师</td></tr>
       <tr><td>报告丙</td><td>2026/12/6</td><td>13:00</td><td>14:20</td><td>教室 B</td><td>吴老师</td></tr>
       <tr><td>超出日期</td><td>2026/12/7</td><td>13:00</td><td>14:20</td><td>教室 A</td><td>吴老师</td></tr>
       <tr><td>日期待定</td><td>待定</td><td>13:00</td><td>14:20</td><td>教室 A</td><td>吴老师</td></tr>
       </tbody></table>"#;
    let input = Page {
        schedule: grid(1, 10),
        lectures: html.repeat(2),
    };
    let args = json!({"series":"humanities", "from":"2026-12-05", "through":"2026-12-06",
        "checkSchedule":true,"importItems":true,"keyword":"教室 a"});
    let mut query = request(&args, "汇入不撞课的人文讲座").unwrap();
    let result = preview(&input, &query, now()).unwrap();
    assert_eq!(result.rows.len(), 2);
    assert!(result.answer.contains("2026-12-05 至 2026-12-06"));
    assert!(result.answer.contains("关键词「教室 a」"));
    assert_eq!(result.rows[0].title, "报告甲");
    assert_eq!(result.rows[0].timing, "12月5日 09:05–10:20");
    assert_eq!(result.rows[1].timing, "12月6日 16:00–17:30");
    assert_eq!(result.rows[1].location, "教室 Ａ");
    assert!(!result.rows[0].detail.contains("忽略"));
    assert_eq!(result.selectable_indices(), [0, 1]);
    let selected = result.inputs(&[1]).unwrap();
    assert_eq!(selected[0].title, "报告乙");
    assert_eq!(selected[0].evidence.origin, "国科大 · 人文讲座");
    assert_eq!(selected[0].evidence.link, lectures(true));
    query.keyword = "周老师".into();
    let result = preview(&input, &query, now()).unwrap();
    assert_eq!(result.rows.len(), 1);
    assert_eq!(result.rows[0].title, "报告甲");
}

fn lecture_rows(list: &[(&str, &str)]) -> String {
    let mut table = String::from("<table><tr><th>报告主题</th><th>讲座起止时间</th></tr>");
    for (name, time) in list {
        write!(table, "<tr><td>{name}</td><td>{time}</td></tr>").unwrap();
    }
    table.push_str("</table>");
    table
}

#[test]
fn crossing_a_period_boundary_and_touching_it_have_different_outcomes() {
    let html = lecture_rows(&[
        ("恰好在上课前结束", "2026-12-05 18:00～19:00"),
        ("恰好在下课时开始", "2026-12-05 19:50—20:50"),
        ("提前一分钟", "2026-12-05 19:49–20:45"),
        ("延后一分钟", "2026-12-05 18:00 至 19:01"),
        ("其他星期", "2026年12月6日 19:00 - 19:40"),
    ]);
    let schedule = grid(6, 10)
        .replace("星期", "周")
        .replace("周日", "周天")
        .replace(">10<", ">第 10 节<")
        .replace("<td></td>", "<td>&nbsp;<br></td>");
    let result = check(&schedule, &html, "汇入不撞课的人文讲座");
    assert_eq!(result.free, 3);
    assert_eq!(result.unverified, 2);
    assert_eq!(result.selectable_indices(), [0, 3, 4]);
    let free = result.inputs(&[4, 3, 0]).unwrap();
    assert_eq!(
        free.iter()
            .map(|item| item.title.as_str())
            .collect::<Vec<_>>(),
        ["恰好在上课前结束", "恰好在下课时开始", "其他星期"]
    );
}

#[test]
fn missing_and_invalid_intervals_are_shown_but_never_selected() {
    let html = lecture_rows(&[
        ("已过期", "2026-12-04 19:59-20:30"),
        ("不明日期", "待定"),
        ("日期错误", "2026-02-29 12:00-13:00"),
        ("时间错误", "2026-12-05 25:00-26:00"),
        ("次日", "2026-12-05 23:00 至 2026-12-06 01:00"),
        ("逆序", "2026-12-05 17:00~16:00"),
        ("零时长", "2026-12-05 17:00~17:00"),
        ("待公布", ""),
    ]);
    let result = check(&grid(1, 1), &html, "汇入不撞课的人文讲座");
    assert_eq!(result.rows.len(), 7);
    assert_eq!(result.unverified, 7);
    assert_eq!(result.free, 0);
    assert!(result.selectable_indices().is_empty());
    let listing = check("", &html, "查询人文讲座");
    assert!(listing.answer.contains("时间待公布"));
    assert!(listing.answer.contains("12月5日 23:00–12月6日 01:00"));
    assert!(!listing.answer.contains("已过期"));
    let historical = check(&grid(1, 1), &html, "汇入12月4日不撞课的人文讲座");
    assert_eq!(historical.rows.len(), 1);
    assert_eq!(historical.rows[0].availability, Availability::Closed);
    assert!(historical.selectable_indices().is_empty());
}

#[test]
fn a_recognized_empty_listing_is_distinct_from_an_unreadable_page() {
    let empty = check("", &lecture_rows(&[]), "查询人文讲座");
    assert!(empty.listings_available);
    assert!(empty.answer.contains("没有列出符合条件"));
    let unreadable = check("", "<table><tr><td>登录</td></tr></table>", "查询人文讲座");
    assert!(!unreadable.listings_available);
    assert!(unreadable.answer.contains("无法读取"));
    let schedule = check(&grid(1, 1), "<html>登录</html>", LECTURE_EXAMPLE);
    assert!(!schedule.listings_available);
    assert!(schedule.selectable_indices().is_empty());
    let listing = check("", &lecture_rows(&[("a*[b]_", "待定")]), "查询人文讲座");
    assert!(listing.answer.contains(r"a\*\[b]\_"));
}

#[test]
fn safely_limits_summary_without_truncating_the_candidates() {
    let items: Vec<_> = (1..=16).map(|i| format!("测试讲座 {i}")).collect();
    let rows: Vec<_> = items
        .iter()
        .map(|title| (title.as_str(), "2026-12-05 14:00~15:00"))
        .collect();
    let html = lecture_rows(&rows);
    let listing = check("", &html, "查询人文讲座");
    assert_eq!(listing.rows.len(), 16);
    assert!(listing.answer.contains("已显示前 12 场"));
    assert!(!listing.answer.contains("测试讲座 13"));
    let selected = check(&grid(1, 1), &html, "汇入不撞课的人文讲座");
    assert_eq!(selected.selectable_indices().len(), 16);
    assert!(selected.answer.contains("已显示前 8 场"));
    assert_eq!(selected.inputs(&[15]).unwrap()[0].title, "测试讲座 16");
}

#[test]
fn multiple_sessions_and_cancelled_notices_never_become_free() {
    let html = r#"<table><tr><th>讲座名称</th><th>讲座时间</th><th>状态</th></tr>
        <tr><td>多场</td><td>2026-12-05 14:00-15:00,19:00-20:00</td><td></td></tr>
        <tr><td>【已取消】讲座</td><td>2026-12-05 15:00-16:00</td><td></td></tr>
        <tr><td>延期讲座</td><td>2026-12-05 16:30-17:00</td><td>延期</td></tr>
        </table>"#;
    let result = check(&grid(6, 10), html, "汇入不撞课的人文讲座");
    assert_eq!(result.closed, 2);
    assert_eq!(result.unverified, 1);
    assert!(result.selectable_indices().is_empty());
    assert!(result.inputs(&[1]).is_err());
}

#[test]
fn normal_capture_keeps_distinct_lectures_and_deduplicates_repeated_selections() {
    let html = lecture_rows(&[
        ("科沿三讲座 动力系统", "2026-12-05 14:00-15:00"),
        ("科沿三讲座 分子物理", "2026-12-05 14:00-15:00"),
        ("科沿三讲座 动力系统", "2026-12-06 14:00-15:00"),
        ("科沿三讲座 时间冲突", "2026-12-05 19:00-19:40"),
    ]);
    let third = check(&grid(6, 10), &html, LECTURE_EXAMPLE);
    let all = check(&grid(6, 10), &html, "汇入不撞课的科学前沿讲座");
    let mut inbox = easyddl_domain::Inbox::default();
    let selected = third.inputs(&third.selectable_indices()).unwrap();
    let first = easyddl_ingest::capture(&mut inbox, selected, now()).unwrap();
    assert_eq!(first.added, 3);
    assert_eq!(inbox.items.len(), 3);
    let ids = first.ids;
    for item in &inbox.items {
        assert_eq!(item.kind, "SCHEDULE");
        assert_eq!(item.link, lectures(false));
        assert_eq!(item.evidence.len(), 1);
        assert!(!item.evidence[0].key.is_empty());
        assert!(!item.evidence[0].body.contains("数学"));
        assert!(!item.title.contains("时间冲突"));
    }
    let selected = all.inputs(&all.selectable_indices()).unwrap();
    let second = easyddl_ingest::capture(&mut inbox, selected, now()).unwrap();
    assert_eq!(second.added, 0);
    assert_eq!(second.ids, ids);
    assert_eq!(inbox.items.len(), 3);
    assert!(inbox.items.iter().all(|item| item.evidence.len() == 1));
}
