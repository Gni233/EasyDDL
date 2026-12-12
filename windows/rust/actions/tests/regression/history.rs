use super::*;
use easyddl_rules::website_key;
use serde_json::json;

fn connected(key: &str, at: i64) -> Connection {
    Connection {
        key: key.to_owned(),
        label: key.to_owned(),
        configured: true,
        connected: true,
        automatic: true,
        recent_health: Health::Healthy,
        last_attempt_at: at,
        last_success_at: at,
        current_coverage: true,
    }
}

#[test]
fn intake_uses_local_ingest_time_and_keeps_only_opaque_source_keys() {
    let now = at("2026-12-03T00:15");
    let sent = at("2026-11-10T07:00");
    let mut inbox = Inbox::default();
    inbox.insert(row("原始群消息", "QQ", sent));
    let mut page = row("网站原文", "WEB", sent);
    let site1 = website_key("https://example.org/topic?filter=private");
    let site2 = website_key("https://example.org/second");
    page.evidence[0].provenance = format!("{site1}\n{site2}:42\nbroken");
    inbox.insert(page);
    let mut homework = row("正式作业", "CHAOXING", sent);
    homework.evidence[0].link =
        "https://mooc.mooc.ucas.edu.cn/work/task?courseId=2&clazzId=4&workId=3".into();
    inbox.insert(homework);
    let mut approximate = row("日期不确定", "WECHAT", sent);
    approximate.evidence[0].approximate = true;
    inbox.insert(approximate);
    inbox.insert(Item {
        identity: "live:sync:local".into(),
        kind: "EVENT".into(),
        ..Default::default()
    });
    load_sample(&mut inbox, now).unwrap();
    mark_changes(&Inbox::default(), &mut inbox, now);
    let history = source_history(&inbox);
    assert_eq!(history.started_at, now);
    assert_eq!(history.items.len(), 3);
    assert_eq!(history.originals.len(), 4);
    assert!(history
        .originals
        .iter()
        .all(|o| o.intake_at == now && o.identity.len() == 64));
    assert!(history.items.iter().all(|i| i.intake_at == now));
    let wire = inbox.get("intakeStatistics.originals");
    for private in [
        "测试班",
        "原始群消息",
        "网站原文",
        "正式作业",
        "测试正文",
        "example.org",
        "private",
        "courseId",
    ] {
        assert!(!wire.contains(private));
    }
    let keys = [
        "notification:QQ",
        &site1,
        &site2,
        "course:UCAS",
        "notification:WECHAT",
    ];
    let connections = keys.iter().map(|k| connected(k, now)).collect::<Vec<_>>();
    let stats = statistics(&inbox, now, &connections).unwrap();
    assert_eq!((stats.week_originals, stats.week_new_items), (3, 3));
    for key in &keys[..4] {
        assert_eq!(stats.sources[*key].total_originals, 1);
    }
    assert_eq!(stats.sources[keys[4]].total_originals, 0);
    assert!(!stats.week_coverage_complete);
    let before = inbox.clone();
    inbox
        .item_mut(1)
        .unwrap()
        .evidence
        .push(original("QQ", "原始群消息", now + 1000));
    mark_changes(&before, &mut inbox, now + 1000);
    assert_eq!(source_history(&inbox), history);
    assert!(delete(&mut inbox, 1, now + 2000));
    assert_eq!(source_history(&inbox), history);
    let before = inbox.clone();
    inbox.insert(row("原始群消息", "QQ", now + 3000));
    mark_changes(&before, &mut inbox, now + 3000);
    let updated = source_history(&inbox);
    assert_eq!(updated.originals, history.originals);
    assert_eq!(updated.items.len(), history.items.len() + 1);
}

#[test]
fn local_clicks_and_empty_captures_only_trim_when_the_window_advances() {
    let start = at("2026-12-01T15:00");
    let last = at("2026-12-14T23:59");
    let boundary = at("2026-12-15T00:00");
    let mut inbox = Inbox::default();
    let id = inbox.insert(row("历史", "QQ", start));
    mark_changes(&Inbox::default(), &mut inbox, start);
    let saved = source_history(&inbox);
    assert!(set_done(&mut inbox, id, true, last).unwrap());
    assert_eq!(source_history(&inbox), saved);
    let before = inbox.clone();
    mark_changes(&before, &mut inbox, last + 1);
    assert_eq!(inbox, before);
    let mut clicked = inbox.clone();
    assert!(set_done(&mut clicked, id, false, boundary).unwrap());
    let mut empty = inbox.clone();
    mark_changes(&before, &mut empty, boundary);
    let mut removed = inbox.clone();
    assert!(delete(&mut removed, id, boundary));
    for updated in [clicked, empty, removed] {
        let history = source_history(&updated);
        assert_eq!(history.started_at, at("2026-12-02T00:00"));
        assert!(history.originals.is_empty() && history.items.is_empty());
    }
}

#[test]
fn fourteen_local_days_keep_midnight_and_prune_older_records() {
    let now = at("2026-12-15T21:00");
    let boundary = at("2026-12-02T00:00");
    let mut inbox = Inbox::default();
    inbox.set("intakeStatistics.startedAt", at("2026-11-01T00:00"));
    inbox.set(
        "intakeStatistics.originals",
        json!([
            [hash("old"), boundary - 1, ["original:IMPORT"]],
            [hash("edge"), boundary, ["notification:QQ"]]
        ]),
    );
    inbox.set(
        "intakeStatistics.items",
        json!([[7, boundary - 1], [9, boundary]]),
    );
    retain_history(&mut inbox, now);
    let history = source_history(&inbox);
    assert_eq!(history.started_at, boundary);
    assert_eq!(history.originals.len(), 1);
    assert_eq!(history.originals[0].identity, hash("edge"));
    assert_eq!(history.items.len(), 1);
    assert_eq!(history.items[0].canonical_identity, "9");
    retain_history(&mut inbox, at("2026-12-16T00:00"));
    let history = source_history(&inbox);
    assert_eq!(history.started_at, at("2026-12-03T00:00"));
    assert!(history.items.is_empty() && history.originals.is_empty());
    let stats = statistics(&inbox, at("2026-12-16T00:00"), &[]).unwrap();
    assert!(stats.week_coverage_complete);
    assert_eq!(stats.week_originals, 0);
}

#[test]
fn preexisting_unknown_birth_wins_when_a_new_copy_is_merged() {
    let now = at("2026-12-03T00:15");
    for keep_old in [true, false] {
        let mut inbox = Inbox::default();
        let older = inbox.insert(row("原条目", "QQ", now - 1000));
        let mut before = inbox.clone();
        let newer = inbox.insert(row("重复转发", "WECHAT", now));
        mark_changes(&before, &mut inbox, now);
        assert_eq!(source_history(&inbox).items.len(), 1);
        before = inbox.clone();
        let (from, to) = if keep_old {
            (newer, older)
        } else {
            (older, newer)
        };
        let old = inbox.item(from).unwrap().evidence.clone();
        inbox.items.retain(|i| i.id != from);
        inbox.item_mut(to).unwrap().evidence.extend(old);
        inbox.set(&format!("merged.{from}"), to);
        mark_sync_changes(&before, &mut inbox, now + 1);
        let history = source_history(&inbox);
        assert_eq!(history.items.len(), 0);
        assert_eq!(history.originals.len(), 1);
    }
}

#[test]
fn synced_and_repaired_data_do_not_increment_local_intake() {
    let now = at("2026-12-03T00:15");
    let mut inbox = Inbox::default();
    inbox.insert(row("同步资料", "QQ", now - 200));
    mark_sync_changes(&Inbox::default(), &mut inbox, now);
    assert!(source_history(&inbox).items.is_empty());
    assert_eq!(updates(&inbox)[0].sequence, 1);
    let previous = inbox.clone();
    inbox
        .item_mut(1)
        .unwrap()
        .evidence
        .push(original("QQ", "新原文", now));
    mark_changes(&previous, &mut inbox, now + 1);
    let h = source_history(&inbox);
    assert_eq!(h.originals.len(), 1);
    assert!(h.items.is_empty());
    assert_eq!(h.originals[0].identity, hash("新原文"));
}

#[test]
fn malformed_analytics_never_invent_coverage_or_corrupt_originals() {
    let now = at("2026-12-03T00:15");
    let mut inbox = Inbox::default();
    inbox.insert(row("旧记录", "QQ", now - 100));
    inbox.set("intakeStatistics.startedAt", now - 10);
    inbox.set(
        "intakeStatistics.originals",
        json!([["not-a-hash", now - 1, ["raw"]]]),
    );
    inbox.set("intakeStatistics.items", json!([[1, now - 1]]));
    let stats = statistics(&inbox, now, &[connected("notification:QQ", now)]).unwrap();
    assert_eq!((stats.week_originals, stats.week_new_items), (0, 0));
    assert!(!stats.week_coverage_complete);
    assert!(stats.sources["notification:QQ"]
        .days
        .iter()
        .all(|d| !d.coverage_complete));
    let preserved = inbox.items.clone();
    retain_history(&mut inbox, now);
    assert_eq!(inbox.items, preserved);
    assert_eq!(inbox.get("intakeStatistics.originals"), "[]");
    assert_eq!(source_history(&inbox).started_at, now);
    assert!(statistics(&inbox, 0, &[]).is_err());
}

#[test]
fn source_statistics_follow_local_monday_and_first_acquisition_per_source() {
    let now = at("2026-12-03T00:15");
    let monday = at("2026-11-30T00:00");
    let sunday = monday - 1;
    let today = at("2026-12-03T00:00");
    let o = |id: &str, source: &str, t| Original {
        identity: id.to_owned(),
        source_key: source.to_owned(),
        intake_at: t,
    };
    let i = |id: &str, t| NewItem {
        canonical_identity: id.to_owned(),
        intake_at: t,
    };
    let originals = vec![
        o("same", "chat", sunday),
        o("same", "chat", monday),
        o("shared", "course", monday),
        o("shared", "course", now),
        o("shared", "chat", now),
        o("today", "course", today),
        o("unlisted", "unlisted", now),
        o("missing", "course", 0),
        o("later", "course", now + 1),
    ];
    let items = vec![
        i("old", sunday),
        i("old", today),
        i("merged", now),
        i("merged", monday),
        i("today", today),
        i("missing", 0),
        i("later", now + 1),
    ];
    let connections = [connected("course", monday), connected("chat", monday)];
    let result = compute_statistics(now, monday, &connections, &originals, &items).unwrap();
    assert_eq!(result.today.to_string(), "2026-12-03");
    assert_eq!(result.week_started.to_string(), "2026-11-30");
    assert_eq!((result.week_originals, result.week_new_items), (3, 2));
    assert!(result.week_coverage_complete);
    let course = &result.sources["course"];
    assert_eq!(course.days.len(), 7);
    assert_eq!(course.days[0].date.to_string(), "2026-11-27");
    assert_eq!(
        (
            course.total_originals,
            course.days[3].originals,
            course.days[6].originals
        ),
        (2, 1, 1)
    );
    let chat = &result.sources["chat"];
    assert_eq!(
        (
            chat.total_originals,
            chat.days[2].originals,
            chat.days[6].originals
        ),
        (2, 1, 1)
    );
    assert!(!chat.days[2].coverage_complete && chat.days[3].coverage_complete);
    let partial = compute_statistics(now, today, &connections, &originals, &items).unwrap();
    let days = &partial.sources["course"].days;
    assert!(
        !partial.week_coverage_complete && !days[5].coverage_complete && days[6].coverage_complete
    );
}

#[test]
fn automatic_health_depends_on_current_verified_scope_not_intake_count() {
    let now = at("2026-12-03T00:15");
    let prior = at("2026-11-30T00:00");
    let rows = vec![
        connected("校历", prior),
        Connection {
            recent_health: Health::Paused,
            automatic: false,
            ..connected("QQ", prior)
        },
        Connection {
            automatic: false,
            ..connected("群聊", prior)
        },
        Connection {
            current_coverage: false,
            ..connected("网页", prior)
        },
        Connection {
            recent_health: Health::Attention,
            last_attempt_at: now,
            ..connected("课程", prior)
        },
        Connection {
            recent_health: Health::Checking,
            last_attempt_at: now,
            current_coverage: false,
            ..connected("日历", prior)
        },
        Connection {
            configured: false,
            connected: false,
            automatic: false,
            recent_health: Health::Unknown,
            ..connected("未接入", 0)
        },
        connected("校历", prior),
    ];
    let result = compute_statistics(now, prior, &rows, &[], &[]).unwrap();
    assert_eq!(
        (
            result.configured_count,
            result.connected_count,
            result.automatic_healthy_count
        ),
        (6, 6, 1)
    );
    assert_eq!(result.week_originals, 0);
    assert!(result.sources["校历"].automatic_healthy);
    assert_eq!(
        brief(now, &rows),
        "课程需处理。\nQQ已暂停。\n日历检查中。\n网页待检查。\n校历自动汇入正常。\n群聊按需检查。"
    );
    assert!(brief(now, &rows[6..7]).starts_with("还没有设置"));
    let mut failed = connected("较新检查", prior);
    failed.last_attempt_at = now;
    assert!(!failed.automatic_healthy(now));
    assert!(!connected("未来", now + 1).automatic_healthy(now));
    assert!(!connected("未知", 0).automatic_healthy(now));
    assert!(compute_statistics(
        now,
        prior,
        &[connected("冲突", prior), connected("冲突", now)],
        &[],
        &[]
    )
    .is_err());
}
