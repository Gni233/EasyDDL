mod common;
use common::*;
use easyddl_domain::{Evidence, Inbox, Input, Item, Work};
use easyddl_ingest::*;
use sha2::{Digest, Sha256};

fn course(label: &str, title: &str, section: &str, work: u32) -> Input {
    let link = format!(
        "https://mooc.mooc.ucas.edu.cn/work/task?courseId=269&clazzId={section}&workId={work}"
    );
    Input {
        kind: "HOMEWORK".into(),
        title: title.into(),
        identity: format!("chaoxing:work:{link}"),
        status: "未交".into(),
        deadline: "2026-12-20 20:00".into(),
        due: Some(time(12, 20, 20)),
        evidence: Evidence {
            channel: "CHAOXING".into(),
            origin: label.into(),
            time: time(12, 4, 12),
            body: format!("{title}\n未交\n截止时间：2026-12-20 20:00"),
            key: format!("official:{section}:{work}"),
            link,
            ..Default::default()
        },
        extra: [
            ("provider".into(), "UCAS".into()),
            ("course.target".into(), format!("269/{section}")),
        ]
        .into(),
        ..Default::default()
    }
}
fn saved(input: Input) -> Item {
    let mut inbox = Inbox::default();
    let batch = capture(&mut inbox, vec![input], now()).unwrap();
    assert_eq!(batch.added, 1);
    inbox.items.pop().unwrap()
}

#[test]
fn formal_title_and_user_settings_survive_recapture() {
    let row = course("高等数学", "第三次作业", "137", 38);
    let wechat = history(
        "WECHAT",
        "高数交流群",
        "第三次作业：重积分，提交截止 12月20日 20:00。",
        time(12, 1, 12),
    );
    let qq = history(
        "QQ",
        "高数教学群",
        "【高数】第3次作业：重积分，请完成后提交。",
        time(12, 3, 9),
    );
    let mut inbox = Inbox::default();
    let first = capture(&mut inbox, vec![wechat.clone(), qq.clone()], now()).unwrap();
    assert_eq!(first.added, 2);
    assert_eq!(inbox.items.len(), 1);
    let original = first.ids[0];
    let notice = inbox.item_mut(original).unwrap();
    notice.done = true;
    notice.completed_at = Some(time(12, 4, 10));
    notice.reminder_override = Some(240);
    notice.reminded = row.due;
    let second = capture(&mut inbox, vec![row.clone()], now()).unwrap();
    assert_eq!(second.added, 1);
    assert_eq!(inbox.items.len(), 1);
    let item = &inbox.items[0];
    assert!(official(item));
    assert_eq!(item.title, "第三次作业");
    assert!(item.done && !item.submitted);
    assert_eq!(item.completed_at, Some(time(12, 4, 10)));
    assert_eq!(item.reminder_override, Some(240));
    assert_eq!(item.reminded, row.due);
    assert_eq!(item.due, row.due);
    assert_eq!(item.evidence.len(), 3);
    assert_eq!(second.transfers.get(&original), Some(&item.id));
    assert_eq!(
        inbox.get(&format!("merged.{original}")),
        item.id.to_string()
    );
    let previous = inbox.clone();
    let replay = capture(&mut inbox, vec![row, wechat, qq], now() + 4000).unwrap();
    assert_eq!((replay.added, replay.changed, replay.skipped), (0, 0, 0));
    assert_eq!(inbox, previous);
    repair(&mut inbox, now() + 5000).unwrap();
    assert_eq!(inbox, previous);
}

#[test]
fn course_papers_without_homework_keyword_and_unrelated_calls() {
    let text="【马克思主义基本原理】课程论文要求如下，围绕本学期阅读材料写一篇论文，请于 11月28日 20:00 前提交。";
    let paper = history("WECHAT", "马克思主义基本原理课程群", text, time(10, 17, 10));
    let news = history(
        "WECHAT",
        "学术交流",
        "转发：学术会议论文投稿截止。",
        time(10, 17, 10),
    );
    let question = history(
        "QQ",
        "马克思主义基本原理课程群",
        "请问这次作业什么时候截止？",
        now(),
    );
    let stale = history(
        "QQ",
        "马克思主义基本原理课程群",
        "第四次作业要求如下。",
        time(8, 3, 23),
    );
    let mut inbox = Inbox::default();
    assert!(probe(&inbox, &paper, now()).included);
    assert_eq!(probe(&inbox, &question, now()).cause, "NOT_ANNOUNCEMENT");
    assert_eq!(probe(&inbox, &stale, now()).cause, "HOMEWORK_DATE");
    let batch = capture(&mut inbox, vec![news, paper, question, stale], now()).unwrap();
    assert_eq!((batch.added, batch.skipped), (1, 3));
    let item = &inbox.items[0];
    assert_eq!(item.kind, "HOMEWORK");
    assert_eq!(item.evidence[0].body, text);
    assert_eq!(item.due, Some(time(11, 28, 20)));
    assert!(easyddl_actions::visible(item));
}

#[test]
fn title_and_bound_work_detail_merge_only_with_corroboration() {
    let mut work = course("大学英语IV", "Methods and Results", "137", 32);
    work.work = Some(Work {
        overview: "Read and rewrite both sections".into(),
        prompts: "1. Methods\n2. Results".into(),
        ..Default::default()
    });
    let chat = history(
        "QQ",
        "大学英语IV课程群",
        "作业要求：请完成 Methods and Results，截止时间：12月20日 20:00。请查看附件。",
        time(12, 1, 12),
    );
    let vague = history(
        "QQ",
        "大学英语IV课程群",
        "作业要求：请完成课程报告，截止时间：12月20日 20:00。",
        time(12, 1, 12),
    );
    let mut inbox = Inbox::default();
    capture(&mut inbox, vec![chat, vague, work.clone()], now()).unwrap();
    assert_eq!(inbox.items.len(), 2);
    let item = inbox.items.iter().find(|i| official(i)).unwrap();
    assert_eq!(item.work, work.work);
    assert_eq!(item.title, "Methods and Results");
    assert_eq!(item.evidence.len(), 2);
    assert!(item.evidence.iter().any(|e| e.body.contains("附件")));
}

#[test]
fn verified_chat_is_bound_to_exact_course_and_class() {
    let work1 = course("C语言", "第六次作业", "134", 38);
    let work2 = course("C语言", "第六次作业", "137", 38);
    let msg = history("QQ", "C语言", "第六次作业，请完成链表。", time(12, 1, 12));
    let mut inbox = Inbox::default();
    capture(&mut inbox, vec![work1, work2, msg], now()).unwrap();
    assert_eq!(inbox.items.len(), 3);
    let verified = [(easyddl_rules::group_key("QQ", "C语言"), "269/137".into())].into();
    let batch = repair_with_groups(&mut inbox, now(), &verified).unwrap();
    assert_eq!(batch.transfers.len(), 1);
    assert_eq!(inbox.items.len(), 2);
    let selected = inbox.items.iter().find(|i| i.from_channel("QQ")).unwrap();
    assert!(selected.link.contains("clazzId=137"));
    assert_eq!(verified_classes(selected, &verified, 0).len(), 1);
    assert!(verified_classes(selected, &verified, now()).is_empty());
}

#[test]
fn manual_separation_survives_repair_and_stale_previews_cannot_merge() {
    let mut chat = saved(history(
        "QQ",
        "高数教学群",
        "第六次作业，请于 12月20日20:00 前提交。",
        now(),
    ));
    let mut source = saved(course("高等数学", "第六次作业", "137", 38));
    chat.id = 3;
    source.id = 5;
    chat.done = true;
    chat.completed_at = Some(now());
    chat.reminder_override = Some(80);
    source.reminder_override = Some(45);
    let mut inbox = Inbox {
        items: vec![chat, source],
        next_id: 6,
        ..Default::default()
    };
    let choice = preview(&inbox, 3, 5).unwrap();
    assert!(choice.can_merge && choice.choose);
    assert!(!duplicates(&inbox, 3).is_empty());
    assert!(resolve(&mut inbox, &choice, 0, now()).is_err());
    resolve(&mut inbox, &choice, -1, now()).unwrap();
    assert!(kept_apart(&inbox, 3, 5));
    assert!(duplicates(&inbox, 3).is_empty());
    repair(&mut inbox, now()).unwrap();
    assert_eq!(inbox.items.len(), 2);
    assert!(resolve(&mut inbox, &choice, 1, now()).is_err());
    let current = preview(&inbox, 3, 5).unwrap();
    inbox.item_mut(3).unwrap().reminder_override = Some(120);
    assert!(resolve(&mut inbox, &current, 1, now()).is_err());
    let id = merge(&mut inbox, 3, 5, now()).unwrap();
    assert_eq!(id, 5);
    let selected = inbox.item(id).unwrap();
    assert_eq!(selected.reminder_override, Some(120));
    assert!(selected.done);
    assert!(official(selected));
    assert_eq!(selected.evidence.len(), 2);
    assert_eq!(inbox.get("merged.3"), "5");
    assert!(inbox.get("duplicate.separate").is_empty());
}

#[test]
fn no_cross_section_or_number_merge() {
    let mut inbox = Inbox::default();
    let group = |label: &str, n: &str| {
        history(
            "WECHAT",
            label,
            &format!("【物理实验】第{n}次作业，请提交原始数据。"),
            time(12, 3, 14),
        )
    };
    capture(
        &mut inbox,
        vec![
            group("物理实验一班", "三"),
            group("物理实验二班", "三"),
            group("物理实验一班", "四"),
        ],
        now(),
    )
    .unwrap();
    assert_eq!(inbox.items.len(), 3);
    assert!(!preview(&inbox, 1, 2).unwrap().can_merge);
    assert!(!preview(&inbox, 1, 3).unwrap().can_merge);
    assert!(merge(&mut inbox, 1, 2, now()).is_err());
}

#[test]
fn disambiguate_legacy_whitespace_with_real_body() {
    let group = "程序设计";
    let body = "作业要求：编写 A BC";
    let original = history("WECHAT", group, body, time(12, 1, 8));
    let mut prior = saved(original.clone());
    let preimage = format!(
        "live:wechat-copy:{group}\n{}\n作业要求：编写ABC",
        original.evidence.time
    );
    let legacy = hex::encode(Sha256::digest(preimage));
    prior.evidence[0].key = legacy.clone();
    let mut inbox = Inbox {
        items: vec![prior],
        next_id: 2,
        ..Default::default()
    };
    let equal = capture(&mut inbox, vec![original.clone()], now()).unwrap();
    assert_eq!(equal.added, 0);
    assert_eq!(inbox.items[0].evidence[0].key, legacy);
    let different = history(
        "WECHAT",
        group,
        "作业要求：编写 AB C",
        original.evidence.time,
    );
    let extra = capture(&mut inbox, vec![different], now()).unwrap();
    assert_eq!(extra.added, 1);
    assert_eq!(
        inbox
            .items
            .iter()
            .map(|item| item.evidence.len())
            .sum::<usize>(),
        2
    );
}

#[test]
fn reliable_submission_and_reopening_have_ordered_receipts() {
    let mut row = course("机械制图", "第五次作业", "137", 38);
    row.status = "已提交".into();
    let mut inbox = Inbox::default();
    capture(&mut inbox, vec![row.clone()], now()).unwrap();
    assert!(!inbox.items[0].closed());
    row.submitted = true;
    row.evidence.time += 1000;
    capture(&mut inbox, vec![row.clone()], now()).unwrap();
    assert!(inbox.items[0].submitted);
    let mut reopen = row.clone();
    reopen.submitted = false;
    reopen.evidence.time += 1000;
    reopen.extra.insert("receipt".into(), "REOPENED".into());
    capture(&mut inbox, vec![reopen], now()).unwrap();
    assert!(!inbox.items[0].closed());
    capture(&mut inbox, vec![row], now()).unwrap();
    assert!(!inbox.items[0].closed());
    assert!(easyddl_actions::last_reopen(&inbox.items[0]) > 0);
}

#[test]
fn invalid_or_overflowing_identifiers_roll_back_whole_batch() {
    let mut inbox = Inbox {
        next_id: i64::MAX - 1,
        ..Default::default()
    };
    let original = inbox.clone();
    let first = course("高等数学", "第四次作业", "137", 8);
    let second = course("植物学", "第五次作业", "138", 7);
    assert!(capture(&mut inbox, vec![first, second], now()).is_err());
    assert_eq!(inbox, original);
}

#[test]
fn placeholder_answer_cannot_prefer_first_of_two_issued_answers() {
    let template = course("计算机组成原理", "第六次作业", "137", 35);
    let issued = |answer: u32| {
        let mut row = template.clone();
        row.evidence.link.push_str(&format!("&answerId={answer}"));
        row.identity = format!("chaoxing:work:{}", row.evidence.link);
        row.evidence.key.push_str(&format!(":{answer}"));
        row
    };
    let url = issued(0).evidence.link;
    let chat = history(
        "QQ",
        "计组教学群",
        &format!("第六次作业，请于 12月20日 20:00 前提交。 {url}"),
        time(12, 1, 18),
    );
    for rows in [
        vec![issued(129), issued(130), chat.clone()],
        vec![chat.clone(), issued(129), issued(130)],
        vec![issued(130), chat.clone(), issued(129)],
    ] {
        let mut inbox = Inbox::default();
        capture(&mut inbox, rows, now()).unwrap();
        assert_eq!(inbox.items.len(), 3);
        assert!(inbox.items.iter().all(|item| item.evidence.len() == 1));
        repair(&mut inbox, now()).unwrap();
        assert_eq!(inbox.items.len(), 3);
    }
    for rows in [vec![chat.clone(), issued(129)], vec![issued(129), chat]] {
        let mut inbox = Inbox::default();
        capture(&mut inbox, rows, now()).unwrap();
        assert_eq!(inbox.items.len(), 1);
        assert_eq!(inbox.items[0].evidence.len(), 2);
        assert!(inbox.items[0].link.ends_with("answerId=129"));
    }
}

#[test]
fn transitive_matching_cannot_bind_distinct_assignments() {
    let linked = |work| {
        let link = course("数理逻辑", "第七次作业", "137", work).evidence.link;
        history(
            "QQ",
            "数理逻辑课程群",
            &format!("第七次作业，请完成后提交。 {link}"),
            time(12, 2, 8),
        )
    };
    let plain = history(
        "WECHAT",
        "数理逻辑课程群",
        "第七次作业，请完成后提交。",
        time(12, 1, 8),
    );
    let mut inbox = Inbox::default();
    capture(&mut inbox, vec![plain, linked(12), linked(13)], now()).unwrap();
    assert!(inbox.items.len() >= 2);
    assert!(inbox
        .items
        .iter()
        .all(|i| describe(i, &inbox).links.len() < 2));
}

#[test]
fn compact_lab_section_aliases_are_distinct_from_other_groups() {
    let lab =
        |label: &str, at: i64| history("QQ", label, "【物理实验】第五次作业，请提交实验报告。", at);
    let mut inbox = Inbox::default();
    capture(
        &mut inbox,
        vec![
            lab("物理实验 1-03 课程群", time(12, 1, 7)),
            lab("物理实验１－０３交流群", time(12, 2, 7)),
            lab("物理实验 1-04 课程群", time(12, 1, 7)),
            lab("物理实验 2-03 课程群", time(12, 2, 7)),
        ],
        now(),
    )
    .unwrap();
    assert_eq!(inbox.items.len(), 3);
    assert_eq!(inbox.items[0].evidence.len(), 2);
    assert!(
        !preview(&inbox, inbox.items[0].id, inbox.items[1].id)
            .unwrap()
            .can_merge
    );
}

#[test]
fn conflicting_official_batch_clears_persisted_due_and_later_exact_reobservation_restores_it() {
    let mut early = course("合成课程", "合成作业", "137", 88);
    early.deadline = "2026-12-20 18:00".into();
    early.due = Some(time(12, 20, 18));
    early.evidence.body = "合成作业\n截止时间 2026-12-20 18:00".into();
    early.evidence.key = "synthetic-early".into();
    let mut late = early.clone();
    late.deadline = "2026-12-20 20:00".into();
    late.due = Some(time(12, 20, 20));
    late.evidence.body = "合成作业\n截止时间 2026-12-20 20:00".into();
    late.evidence.key = "synthetic-late".into();
    for rows in [
        vec![early.clone(), late.clone()],
        vec![late.clone(), early.clone()],
    ] {
        let mut inbox = Inbox::default();
        capture(&mut inbox, rows, now()).unwrap();
        assert_eq!(inbox.items.len(), 1);
        let item = &inbox.items[0];
        assert!(item.attention && item.due.is_none() && !item.done);
        let mut day_only = late.clone();
        day_only.deadline = "2026-12-20".into();
        day_only.due = None;
        day_only.evidence.body = "合成作业\n截止时间 2026-12-20".into();
        day_only.evidence.key = "synthetic-day".into();
        day_only.evidence.time += 1000;
        capture(&mut inbox, vec![day_only], now() + 1000).unwrap();
        assert!(inbox.items[0].attention && inbox.items[0].due.is_none());
        let mut confirmed = late.clone();
        confirmed.evidence.time += 2000;
        capture(&mut inbox, vec![confirmed], now() + 2000).unwrap();
        assert_eq!(inbox.items.len(), 1);
        assert_eq!(inbox.items[0].due, late.due);
        assert!(!inbox.items[0].attention && !inbox.items[0].done);
    }
}
