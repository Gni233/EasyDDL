use super::*;
use crate::test_support::{chat_inbox, Temp};
use chrono::Days;
use easyddl_course_links::Roster;
use easyddl_rules::{ChatAddition, Rule, Scope};

fn date(text: &str) -> NaiveDate {
    text.parse().unwrap()
}
fn search(ctx: &Context, state: &State, mode: HistoryMode) -> Search {
    Search::prepare(
        ctx,
        state,
        plan::build(ctx, &[], &[], false, 0),
        date("2026-12-04"),
        mode,
    )
    .unwrap()
}
fn line(source: &str, room: &str, at: &str, body: &str) -> String {
    format!(
        "{source}_MSG\t{}\t{}\t{}",
        encode(room),
        encode(at),
        encode(body)
    )
}
fn group(source: &str, requested: &str, title: &str) -> String {
    format!("{source}_GROUP\t{}\t{}", encode(requested), encode(title))
}
fn scan(ctx: &Context, inbox: &Inbox, saved: &State, mode: HistoryMode, rows: &[String]) -> Scan {
    let job = search(ctx, saved, mode);
    let mut capture = Capture::default();
    for row in rows {
        capture.line(ctx, &job, row).unwrap();
    }
    let stamp = Local
        .from_local_datetime(&date("2026-12-04").and_hms_opt(18, 30, 0).unwrap())
        .earliest()
        .unwrap()
        .timestamp_millis();
    capture
        .finish(
            ctx.clone(),
            job,
            saved.clone(),
            inbox,
            stamp,
            &Cancel::default(),
        )
        .unwrap()
}

#[test]
fn history_arguments_and_automatic_round_robin_keep_separate_dates() {
    let temp = Temp::new();
    let inbox = chat_inbox("QQ", &["HOMEWORK", "EVENT"], &["物理实验"]);
    let ctx = Context::all(temp.path(), &inbox, "QQ", now()).remove(0);
    let mut state = State::default();
    let first = search(&ctx, &state, HistoryMode::Append);
    assert_eq!(
        &first.command[..4],
        [
            "qq-history",
            "manual",
            "2026-12-04",
            "2026-08-04,all,2026-08-04,2026-08-04,2026-08-04,all,all"
        ]
    );
    assert_eq!(decode(&first.command[5]).unwrap(), "物理实验\n");
    assert_eq!(first.command[6], "12");
    let done = [
        group("QQ", "物理实验", "26秋物理实验讨论群"),
        "QQ_DONE\t1\t0\t0".into(),
    ];
    let partial = [
        group("QQ", "物理实验", "26秋物理实验讨论群"),
        "QQ_DONE\t1\t0\t1".into(),
    ];
    state = scan(&ctx, &inbox, &state, HistoryMode::Automatic, &partial)
        .checked
        .progress;
    let first_pass = state.pass.as_ref().unwrap();
    assert_eq!(first_pass.depths, [6, 3, 3, 3, 3, 3, 3]);
    assert_eq!(first_pass.next, 1);
    assert_eq!(state.next_at - state.checked_at, FOLLOW_UP);
    let second = search(&ctx, &state, HistoryMode::Automatic);
    assert_eq!(second.command[3], "all");
    assert_eq!(
        decode(&second.command[5]).unwrap(),
        "物理实验\n26秋物理实验讨论群"
    );
    assert_eq!(&second.command[6..], ["3", "报名"]);
    for _ in 1..7 {
        state = scan(&ctx, &inbox, &state, HistoryMode::Automatic, &done)
            .checked
            .progress;
    }
    let retry = search(&ctx, &state, HistoryMode::Automatic);
    assert_eq!(&retry.command[6..], ["6", "作业"]);
    assert!(state.covered.is_none());
    state = scan(&ctx, &inbox, &state, HistoryMode::Automatic, &done)
        .checked
        .progress;
    assert_eq!(state.covered, Some(date("2026-12-04")));
    assert!(state.pass.is_none());
    assert_eq!(state.next_at - state.checked_at, INTERVAL);
    let append = search(&ctx, &state, HistoryMode::Append);
    assert!(append.command[3].starts_with("2026-12-02,all,"));
    let full = search(&ctx, &state, HistoryMode::Full);
    assert!(full.command[3].starts_with("2026-08-04,all,"));
    state = scan(
        &ctx,
        &inbox,
        &state,
        HistoryMode::Append,
        &["QQ_STATE\tLOGIN_REQUIRED".into()],
    )
    .checked
    .progress;
    assert_eq!(state.covered, Some(date("2026-12-04")));
    assert_eq!(state.checked_groups, 1);
    assert_eq!(state.next_at - state.checked_at, INTERVAL);
}

#[test]
fn learning_resets_homework_coverage_and_auto_pass_recovers_across_midnight() {
    let temp = Temp::new();
    let inbox = chat_inbox("WECHAT", &["HOMEWORK"], &[]);
    let mut ctx = Context::all(temp.path(), &inbox, "WECHAT", now()).remove(0);
    let saved = State {
        plan: Some(plan::build(&ctx, &[], &[], false, 0)),
        covered: Some(date("2026-12-01")),
        next_at: 400_000,
        pass: Some(Pass {
            through: date("2026-12-03"),
            since: "2026-08-03".into(),
            next: 2,
            depths: vec![-1, -1, 6, 3],
        }),
        ..Default::default()
    };
    let resumed = search(&ctx, &saved, HistoryMode::Automatic);
    assert_eq!(resumed.command[3], "2026-08-04");
    assert_eq!(&resumed.command[6..], ["6", "实验报告"]);
    assert!(!saved.due(&ctx, 300_000));
    ctx.learned.insert("第{n}次课后练习".into());
    assert!(saved.due(&ctx, 300_000));
    let fresh = search(&ctx, &saved, HistoryMode::Append);
    assert!(fresh.covered.is_none());
    assert!(fresh.pass.is_none());
    assert_eq!(fresh.command.last().unwrap(), "课后练习");
    assert!(fresh.command[3].split(',').all(|s| s == "2026-08-04"));
    let focused = scan(
        &ctx,
        &inbox,
        &State::default(),
        HistoryMode::Automatic,
        &["WECHAT_STATE\tFOCUS".into()],
    )
    .checked
    .progress;
    assert_eq!(
        search(&ctx, &focused, HistoryMode::Automatic).command[1],
        "focused"
    );
    assert_eq!(
        search(&ctx, &focused, HistoryMode::Append).command[1],
        "manual"
    );
}

#[test]
fn scoped_wechat_retracts_ambiguous_rooms_and_saves_only_after_commit() {
    let temp = Temp::new();
    let inbox = chat_inbox("WECHAT", &["HOMEWORK"], &["工程制图", "数据分析"]);
    let ctx = Context::all(temp.path(), &inbox, "WECHAT", now()).remove(0);
    let paper = "马克思主义基本原理\n课程论文要求如下。请于11月28日前提交。";
    let sample = line("WECHAT", "工程制图", "2026-10-17T14:00", paper);
    let scan = scan(
        &ctx,
        &inbox,
        &State::default(),
        HistoryMode::Append,
        &[
            sample.clone(),
            sample,
            line("WECHAT", "工程制图旁听群", "2026-10-17T14:00", paper),
            line("WECHAT", "工程制图", "2026-08-03T23:59", paper),
            line(
                "WECHAT",
                "数据分析",
                "2026-11-01T19:00",
                "第3次作业已发布，请于周五提交。",
            ),
            group("WECHAT", "工程制图", "工程制图"),
            group("WECHAT", "数据分析", "数据分析"),
            format!("WECHAT_ROOM_UNCLEAR\t{}", encode("数据分析")),
            "WECHAT_COVERAGE\t4\t1\t1".into(),
            "WECHAT_DONE\t2\t5\t0".into(),
        ],
    );
    assert_eq!(scan.messages.len(), 1);
    let msg = &scan.messages[0];
    assert_eq!(msg.evidence.origin, "工程制图");
    assert_eq!(msg.kind, "HOMEWORK");
    assert_eq!(msg.evidence.body, paper);
    assert!(msg.evidence.key.starts_with("wechat-copy:2:"));
    assert!(scan.checked.progress.partial);
    assert!(scan.checked.progress.covered.is_none());
    assert!(!ctx.path.exists());
    assert!(scan
        .checked
        .save(temp.path(), &inbox, 1)
        .unwrap()
        .contains("部分历史未覆盖"));
    let state = State::read(&ctx.path);
    assert!(state.ambiguous.contains("数据分析"));
    assert_eq!(state.wechat.unwrap().unread, 1);
    assert_eq!(state.bindings["工程制图"], "工程制图");
    assert!(!state.bindings.contains_key("数据分析"));
}

#[test]
fn qq_partial_title_can_bind_once_but_exclusive_additions_require_exact_match() {
    let temp = Temp::new();
    let mut inbox = chat_inbox("QQ", &["HOMEWORK"], &["制图"]);
    let mut full = Rule::from_inbox(&inbox);
    full.append_chat(ChatAddition {
        source: "QQ".into(),
        groups: vec!["制图小组".into()],
        scope: Scope::new(&["HOMEWORK"]),
        exclusive: true,
        ..Default::default()
    })
    .unwrap();
    full.write(&mut inbox).unwrap();
    let routes = Context::all(temp.path(), &inbox, "QQ", now());
    let base = &routes[0];
    let extra = &routes[1];
    let msg = |title: &str| {
        line(
            "QQ",
            title,
            "2026-11-25T08:30",
            "第3次作业已发布，请于下周五提交。",
        )
    };
    let done = "QQ_DONE\t1\t1\t0".to_owned();
    let first = scan(
        base,
        &inbox,
        &State::default(),
        HistoryMode::Append,
        &[
            group("QQ", "制图", "工程制图讨论群"),
            msg("工程制图讨论群"),
            msg("制图小组"),
            done.clone(),
        ],
    );
    assert_eq!(first.messages.len(), 1);
    assert_eq!(first.messages[0].evidence.origin, "工程制图讨论群");
    let changed = scan(
        base,
        &inbox,
        &first.checked.progress,
        HistoryMode::Append,
        &[
            group("QQ", "制图", "工程制图旁听群"),
            msg("工程制图旁听群"),
            done.clone(),
        ],
    );
    assert!(changed.messages.is_empty());
    assert!(changed.checked.progress.missing.contains("制图"));
    let duplicate = scan(
        base,
        &inbox,
        &State::default(),
        HistoryMode::Append,
        &[
            group("QQ", "制图", "工程制图讨论群"),
            group("QQ", "制图", "工程制图旁听群"),
            msg("工程制图讨论群"),
            done.clone(),
        ],
    );
    assert!(duplicate.messages.is_empty());
    assert!(duplicate.checked.progress.ambiguous.contains("制图"));
    assert_eq!(
        decode(&search(extra, &State::default(), HistoryMode::Append).command[5]).unwrap(),
        "制图小组\n制图小组"
    );
    let similar = scan(
        extra,
        &inbox,
        &State::default(),
        HistoryMode::Append,
        &[
            group("QQ", "制图小组", "工程制图小组"),
            msg("工程制图小组"),
            done,
        ],
    );
    assert!(similar.messages.is_empty());
    assert!(similar.checked.progress.partial);
}

#[test]
fn current_course_has_provenance_only_for_the_confirmed_title() {
    let temp = Temp::new();
    let stamp = now();
    let mut roster = Roster::verified("2026-2027秋季学期", &["物理实验".into()], stamp).unwrap();
    roster.targets.insert("物理实验".into(), "456/123".into());
    roster.save(temp.path()).unwrap();
    let mut inbox = chat_inbox("QQ", &["HOMEWORK", "EVENT"], &[]);
    let mut rule = Rule::from_inbox(&inbox);
    rule.current_qq_courses = true;
    rule.write(&mut inbox).unwrap();
    let ctx = Context::all(temp.path(), &inbox, "QQ", stamp).remove(0);
    let args = search(&ctx, &State::default(), HistoryMode::Append).command;
    assert_eq!(
        decode(&args[5]).unwrap(),
        "current:2026-2027秋季学期\n物理实验\n"
    );
    let rows = [
        group("QQ", "物理实验", "26秋物理实验课程群"),
        line(
            "QQ",
            "26秋物理实验课程群",
            "2026-11-25T08:30",
            "第3次作业已发布，请于下周五提交。",
        ),
        line(
            "QQ",
            "无关群",
            "2026-11-25T08:30",
            "第3次作业已发布，请于下周五提交。",
        ),
        "QQ_DONE\t1\t2\t0".into(),
    ];
    let first = scan(&ctx, &inbox, &State::default(), HistoryMode::Append, &rows);
    assert_eq!(first.messages.len(), 1);
    assert_eq!(first.messages[0].extra["courseMatch"], "true");
    assert_eq!(first.messages[0].extra["course.target"], "456/123");
    let pending = scan(
        &ctx,
        &inbox,
        &State::default(),
        HistoryMode::Automatic,
        &["QQ_STATE\tGROUP_SCOPE_PENDING".into()],
    );
    assert_eq!(pending.checked.progress.pass.as_ref().unwrap().next, 1);
    let general = search(&ctx, &pending.checked.progress, HistoryMode::Automatic);
    assert_eq!(general.command.last().unwrap(), "报名");
    assert_eq!(
        decode(&general.command[5]).unwrap(),
        "current:2026-2027秋季学期"
    );
}

#[test]
fn corrupted_or_cancelled_records_do_not_advance_progress() {
    let temp = Temp::new();
    let inbox = chat_inbox("WECHAT", &["HOMEWORK"], &[]);
    let ctx = Context::all(temp.path(), &inbox, "WECHAT", now()).remove(0);
    let damaged = scan(
        &ctx,
        &inbox,
        &State::default(),
        HistoryMode::Append,
        &[
            "WECHAT_MSG\t%%\t%%\t%%".into(),
            "WECHAT_DONE\t1\t1\t0".into(),
        ],
    );
    assert!(damaged.messages.is_empty());
    assert!(damaged.checked.progress.partial);
    assert_eq!(damaged.checked.progress.covered, None);
    let mut raw = Capture::default();
    let job = search(&ctx, &State::default(), HistoryMode::Append);
    assert!(raw.line(&ctx, &job, "WECHAT_DONE\t-1\t0\t0").is_err());
    raw.line(&ctx, &job, "WECHAT_DONE\t1\t0\t0").unwrap();
    assert!(raw.line(&ctx, &job, "WECHAT_DONE\t0\t0\t0").is_err());
    let stale = scan(
        &ctx,
        &inbox,
        &State::default(),
        HistoryMode::Append,
        &["WECHAT_DONE\t0\t0\t0".into()],
    );
    let changed = chat_inbox("WECHAT", &["EVENT"], &[]);
    assert!(stale.checked.save(temp.path(), &changed, 0).is_err());
    assert!(!ctx.path.exists());
    let old = date("2026-12-04").checked_sub_days(Days::new(3)).unwrap();
    let saved = State {
        plan: Some(plan::build(&ctx, &[], &[], false, 0)),
        pass: Some(Pass {
            through: old,
            since: "2026-08-01".into(),
            next: 2,
            depths: vec![6, 6, 6, 6],
        }),
        ..Default::default()
    };
    let job = search(&ctx, &saved, HistoryMode::Automatic);
    assert_eq!(&job.command[6..], ["3", "作业"]);
}
