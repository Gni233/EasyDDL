//! Synthetic end-to-end fixtures. No transport in this module opens sockets.
use super::*;
use crate::{
    net::{Failure, Reply, Transport},
    refresh::run,
    selection::Selection,
    time::Zone,
};
use chrono::{DateTime, NaiveDateTime};
use easyddl_domain::{Fields, Inbox, Input};
use easyddl_rules::{Rule, Scope};
use std::{cell::RefCell, collections::BTreeMap, time::Duration};
use url::Url;

const MINUTE: i64 = 60_000;
const NOW: i64 = 1_795_953_600_000; // 2026-11-29 12:00 UTC
const FEED: &str = "https://notices.example.test/meetings.xml";
const PAGE: &str = "https://notices.example.test/meetings/project-review.html";
const JOIN: &str = "https://meeting.example.test/project/room-147";
const SIGNUP: &str = "https://notices.example.test/registration/review-2";
const DIARY: &str = "https://calendar.example.org/days.ics?key=offline-secret";
const EMPTY: &str = r#"<rss version="2.0"><channel><title>项目公告</title></channel></rss>"#;

fn local(raw: &str) -> i64 {
    Zone::System
        .millis(raw.parse::<NaiveDateTime>().unwrap())
        .unwrap()
}

#[derive(Default)]
struct Fixture {
    routes: BTreeMap<String, Reply>,
    calls: RefCell<Vec<String>>,
}

impl Fixture {
    fn reply(mut self, url: &str, reply: Reply) -> Self {
        self.routes.insert(url.into(), reply);
        self
    }
    fn error(self, url: &str, status: u16) -> Self {
        self.reply(
            url,
            Reply {
                status,
                ..Reply::default()
            },
        )
    }
    fn html(self, url: &str, html: &str) -> Self {
        self.document(url, html, "text/html; charset=utf-8")
    }
    fn feed(self, url: &str, xml: &str) -> Self {
        self.document(url, xml, "application/rss+xml")
    }
    fn document(self, url: &str, content: &str, mime: &str) -> Self {
        self.reply(
            url,
            Reply {
                status: 200,
                mime: mime.into(),
                bytes: content.as_bytes().to_vec(),
                ..Reply::default()
            },
        )
    }
    fn count(&self, url: &str) -> usize {
        self.calls
            .borrow()
            .iter()
            .filter(|r| r.as_str() == url)
            .count()
    }
    fn requests(&self) -> Vec<String> {
        self.calls.borrow().clone()
    }
}
impl Transport for Fixture {
    fn read(&self, destination: &Url, remaining: Duration) -> Result<Reply, Failure> {
        assert!(!remaining.is_zero() && remaining <= Duration::from_secs(25));
        self.calls.borrow_mut().push(destination.to_string());
        self.routes
            .get(destination.as_str())
            .cloned()
            .ok_or_else(|| Failure::http(404))
    }
}

fn subscribed(address: &str, kinds: &[&str]) -> Inbox {
    let mut inbox = Inbox::default();
    add(&mut inbox, address, false).unwrap();
    let mut rule = Rule::from_inbox(&inbox);
    rule.web_scopes.insert(address.into(), Scope::new(kinds));
    rule.write(&mut inbox).unwrap();
    inbox
}

fn planned(inbox: &Inbox, checks: &Fields, address: &str, when: i64) -> Job {
    plan(inbox, checks, when, true)
        .into_iter()
        .find(|job| job.address == address)
        .unwrap()
}

fn processed(
    inbox: &mut Inbox,
    checks: &mut Fields,
    address: &str,
    when: i64,
    fixture: &Fixture,
) -> Report {
    let job = planned(inbox, checks, address, when);
    let check = run(job, when, fixture);
    let report = apply(inbox, checks, check, when).unwrap();
    assert!(!report.stale);
    report
}

fn replay(inbox: &mut Inbox, checks: &mut Fields, address: &str, when: i64, body: &str) -> Report {
    let job = planned(inbox, checks, address, when);
    let check = from_bytes(job, when, body.as_bytes());
    assert!(check.problem.is_empty(), "{}", check.problem);
    let report = apply(inbox, checks, check, when).unwrap();
    assert!(!report.stale);
    report
}

fn detail(entries: &[Input], kind: &str) -> Input {
    entries
        .iter()
        .find(|entry| entry.kind == kind && entry.extra.get("article").is_some_and(|s| s == "true"))
        .unwrap()
        .clone()
}

fn meeting(phase: i64, html_list: bool, timed_preview: bool) -> Fixture {
    let day = "2026-12-02";
    let heading = "关于科研项目周会的通知";
    let preview = if timed_preview {
        "会议时间：2026-12-02 14:00"
    } else {
        "完整安排请查看公告。"
    };
    let rss=format!("<rss version='2.0'><channel><title>项目公告</title><item><guid>project-review</guid><title>{heading}</title>
        <link>{PAGE}</link><pubDate>2026-11-29T12:00:00Z</pubDate><description>{preview}</description></item></channel></rss>");
    let listing_time = "<time datetime='2026-11-29T12:00:00Z'>2026-11-30</time>";
    let list=format!("<html><head><title>项目公告</title></head><body><main><ul><li><a href='{PAGE}'>{heading}</a>
        {listing_time}</li><li><a href='/notices/resources.html'>项目组资料索引</a>{listing_time}</li></ul></main></body></html>");
    let notice = match phase {
        2 => "本次会议已取消。",
        1 => "会议时间：2026-12-02 16:00",
        _ => "会议时间：2026-12-02 14:00",
    };
    let hour = 12 + phase * 2;
    let detail=format!("<html><head><meta property='article:modified_time' content='2026-11-29T{hour}:00:00Z'></head><body><article><h1>
        {heading}</h1><p>请项目组成员围绕当前进度准备详细议程和技术讨论材料。</p><p>{notice}</p>
        <p>报名截止时间：{day} 09:00。</p><p><a href='{SIGNUP}'>报名入口</a></p>
        <p><a href='{JOIN}'>加入会议</a></p></article></body></html>");
    let fixture = Fixture::default().html(PAGE, &detail);
    if html_list {
        fixture.html(FEED, &list)
    } else {
        fixture.feed(FEED, &rss)
    }
}

#[test]
fn meeting_revision_changes_the_original_without_overwriting_signup_time() {
    let now = DateTime::parse_from_rfc3339("2026-11-29T12:00:00Z")
        .unwrap()
        .timestamp_millis();
    assert_eq!(now, NOW);
    let mut inbox = subscribed(FEED, &["SCHEDULE", "EVENT", "REFERENCE"]);
    let mut checks = Fields::new();
    let first = meeting(0, false, false);
    let next = |inbox: &Inbox, checks: &Fields, now: i64, fixture: &Fixture| {
        let checked = run(planned(inbox, checks, FEED, now), now, fixture);
        assert!(checked.problem.is_empty(), "{}", checked.problem);
        checked
    };
    let initial = next(&inbox, &checks, now + 1000, &first);
    assert_eq!(first.requests(), [FEED, PAGE]);
    assert_eq!(initial.entries.len(), 2);
    let schedule = detail(&initial.entries, "SCHEDULE");
    let event = detail(&initial.entries, "EVENT");
    assert_eq!(schedule.evidence.link, JOIN);
    assert_eq!(event.extra["signup"], SIGNUP);
    assert_eq!(event.evidence.link, PAGE);
    assert_eq!(schedule.due, Some(local("2026-12-02T14:00:00")));
    assert_eq!(event.due, Some(local("2026-12-02T09:00:00")));
    let report = apply(&mut inbox, &mut checks, initial, now + 1000).unwrap();
    assert_eq!(report.added, 2);
    assert_eq!(inbox.items.len(), 2);
    assert_eq!(report.refs.len(), 2);
    let cached = next(&inbox, &checks, now + MINUTE, &first);
    assert!(cached.entries.is_empty());
    assert_eq!(first.count(FEED), 2);
    assert_eq!(first.count(PAGE), 1);
    let later = now + 120 * MINUTE + 1000;
    let revised = next(&inbox, &checks, later, &meeting(1, false, false));
    let moved = detail(&revised.entries, "SCHEDULE");
    assert_eq!(moved.extra["reference"], schedule.extra["reference"]);
    let report = apply(&mut inbox, &mut checks, revised, later).unwrap();
    assert_eq!(inbox.items.len(), 2);
    let uid = inbox
        .items
        .iter()
        .find(|item| item.kind == "SCHEDULE")
        .unwrap()
        .id;
    let item = inbox.items.iter().find(|item| item.id == uid).unwrap();
    assert_eq!(item.due, Some(local("2026-12-02T16:00:00")));
    assert!(item.general.ends_with("\tRESCHEDULED"), "{}", item.general);
    assert!(report.changed_ids.contains(&uid));
    let latest = later + 120 * MINUTE;
    let reverted = next(&inbox, &checks, latest, &first);
    apply(&mut inbox, &mut checks, reverted, latest).unwrap();
    assert_eq!(
        inbox.items.iter().find(|item| item.id == uid).unwrap().due,
        moved.due
    );
    let cancel = next(
        &inbox,
        &checks,
        latest + 120 * MINUTE,
        &meeting(2, false, false),
    );
    assert_eq!(detail(&cancel.entries, "SCHEDULE").status, "CANCELLED");
    apply(&mut inbox, &mut checks, cancel, latest + 120 * MINUTE).unwrap();
    let cancelled = inbox.items.iter().find(|item| item.id == uid).unwrap();
    assert!(cancelled.general.ends_with("\tCANCELLED") && cancelled.done);
    let scoped = subscribed(FEED, &["SCHEDULE"]);
    let single = next(&scoped, &Fields::new(), now + 1000, &first);
    assert_eq!(single.entries.len(), 1);
    let listed = next(
        &scoped,
        &Fields::new(),
        now + 1000,
        &meeting(0, true, false),
    );
    assert_eq!(detail(&listed.entries, "SCHEDULE").due, schedule.due);
    let timed = next(&inbox, &Fields::new(), now + 1000, &meeting(0, false, true));
    assert_eq!(timed.entries.len(), 2);
}

#[test]
fn explicit_schedule_cards_require_consistent_dates_and_clocks() {
    let site = "https://notices.example.test/";
    let mut inbox = subscribed(site, &["SCHEDULE"]);
    let mut rule = Rule::from_inbox(&inbox);
    rule.web_scopes.get_mut(site).unwrap().excluded_keywords = vec!["广告".into(), "营销".into()];
    rule.write(&mut inbox).unwrap();
    let page = r#"<html><head><title>校园公告</title></head><body><main>
        <ul>
        <li><span class="event-date"><span>2026.12</span><span>03</span></span>
          <a href="/lecture/physics">物理前沿讲座</a><span>18:30-20:05 教室 106</span></li>
        <li><span class="event-date"><span>2026.12</span><span>04</span></span>
          <a href="/lecture/history">科学史讲座</a><span>13:30-15:00 教室 205</span></li>
        <li><span class="event-date"><span>2026.12</span><span>05</span></span>
          <a href="/lecture/ads">广告讲座</a><span>13:30-15:00 教室 205</span></li>
        <li><span class="event-date">2026.12.06</span>
          <a href="/lecture/pending">计算机讲座</a><span>13:30-15:00 暂定</span></li>
        <li><span class="event-date">2026.12.07</span>
          <a href="/lecture/signup">文学讲座</a><span>13:30-15:00 报名</span></li>
        <li><span class="event-date">2026.12.08</span>
          <a href="/lecture/conflict">数学讲座</a><span>13:30-15:00 研究楼</span></li>
        <li><span class="event-date">2026.12.08</span>
          <a href="/lecture/conflict">数学讲座</a><span>14:30-16:00 研究楼</span></li>
        </ul>
        <ul>
          <li><time datetime="2026-11-28">11月28日</time><a href="/notice/materials">材料领取通知</a></li>
          <li><time datetime="2026-11-29">11月29日</time><a href="/notice/results">竞赛结果通知</a></li>
        </ul>
        </main></body></html>"#;
    let mut checks = Fields::new();
    let job = planned(&inbox, &checks, site, NOW);
    let first = from_bytes(job, NOW, page.as_bytes());
    assert!(first.problem.is_empty(), "{}", first.problem);
    let keys = |rows: &[Input]| {
        rows.iter()
            .filter(|e| e.kind == "SCHEDULE")
            .map(|e| e.evidence.key.clone())
            .collect::<Vec<_>>()
    };
    let old = keys(&first.entries);
    assert_eq!(old.len(), 3);
    assert_eq!(first.entries[0].due, Some(local("2026-12-03T18:30:00")));
    assert!(first
        .entries
        .iter()
        .any(|e| e.evidence.link.ends_with("/notice/materials") && e.kind != "SCHEDULE"));
    let report = apply(&mut inbox, &mut checks, first, NOW).unwrap();
    assert_eq!(report.added, 2);
    assert!(!inbox.items.iter().any(|item| item.link.ends_with("/ads")));
    let job = planned(&inbox, &checks, site, NOW + MINUTE);
    let again = from_bytes(job, NOW + MINUTE, page.as_bytes());
    assert_eq!(keys(&again.entries), old);
    let without = subscribed(site, &["REFERENCE"]);
    let job = planned(&without, &Fields::new(), site, NOW);
    assert!(keys(&from_bytes(job, NOW, page.as_bytes()).entries).is_empty());
}

const EMPTY_DIARY: &str = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR";
const SINGLE_DIARY:&str="BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:seminar\r\nDTSTART:20261203T120000Z\r\nSUMMARY:项目周会\r\nSEQUENCE:1\r\nEND:VEVENT\r\nEND:VCALENDAR";

fn roundtrip(checks: &Fields) -> Fields {
    easyddl_store::parse_properties(&easyddl_store::encode_properties(checks)).unwrap()
}

#[test]
fn attempt_scope_and_prior_success_remain_independent() {
    let mut inbox = subscribed(FEED, &["SCHEDULE"]);
    let mut checks = Fields::new();
    let initial = status(&inbox, &checks).remove(0);
    assert_eq!(initial.health, "UNKNOWN");
    assert_eq!(initial.announcements, -1);
    assert_eq!(next_due(&inbox, &checks, NOW), Some(0));
    let first = replay(&mut inbox, &mut checks, FEED, NOW, EMPTY);
    assert_eq!(first.added + first.changed, 0);
    let retained = status(&inbox, &roundtrip(&checks)).remove(0);
    assert_eq!(retained.health, "HEALTHY");
    assert_eq!(retained.coverage, "CURRENT");
    assert_eq!(retained.last_attempt, NOW);
    assert_eq!(retained.last_success, NOW);
    assert_eq!(retained.next_check, NOW + INTERVAL);
    let old = planned(&inbox, &checks, FEED, NOW);
    let mut rule = Rule::from_inbox(&inbox);
    rule.web_scopes
        .get_mut(FEED)
        .unwrap()
        .keywords
        .push("项目".into());
    rule.write(&mut inbox).unwrap();
    let unverified = status(&inbox, &checks).remove(0);
    assert_eq!(unverified.coverage, "PREVIOUS");
    assert_eq!(unverified.health, "UNKNOWN");
    assert!(!old.matches(&inbox));
    assert_eq!(plan(&inbox, &checks, NOW, false).len(), 1);
    let denial = Fixture::default().error(FEED, 403);
    let failed = processed(&mut inbox, &mut checks, FEED, NOW + MINUTE, &denial);
    assert!(failed.problem.contains("403"));
    let denied = status(&inbox, &roundtrip(&checks)).remove(0);
    assert_eq!(denied.last_success, NOW);
    assert_eq!(denied.last_attempt, NOW + MINUTE);
    assert_eq!(denied.attempt, "PERMISSION_REQUIRED");
    assert_eq!(denied.coverage, "PREVIOUS");
    assert_eq!(denied.health, "ATTENTION");
    let obsolete = from_bytes(old, NOW, EMPTY.as_bytes());
    assert!(
        apply(&mut inbox, &mut checks, obsolete, NOW + MINUTE * 2)
            .unwrap()
            .stale
    );
    assert_eq!(status(&inbox, &checks)[0], denied);
    let in_flight = planned(&inbox, &checks, FEED, NOW + MINUTE * 2);
    replay(&mut inbox, &mut checks, FEED, NOW + MINUTE * 2, EMPTY);
    let previous = run(in_flight, NOW + MINUTE * 2, &denial);
    assert!(
        apply(&mut inbox, &mut checks, previous, NOW + MINUTE * 3)
            .unwrap()
            .stale
    );
    let offline = Fixture::default().error(FEED, 503);
    processed(&mut inbox, &mut checks, FEED, NOW + MINUTE * 4, &offline);
    let failed = status(&inbox, &checks).remove(0);
    assert_eq!(failed.attempt, "FAILED");
    assert_eq!(failed.health, "ATTENTION");
    assert_eq!(failed.last_success, NOW + MINUTE * 2);
    assert_eq!(failed.coverage, "CURRENT");
    rule.sources.remove("IMPORT");
    rule.write(&mut inbox).unwrap();
    assert!(plan(&inbox, &checks, NOW, true).is_empty());
    assert_eq!(next_due(&inbox, &checks, NOW), None);
    assert_eq!(status(&inbox, &checks)[0].health, "PAUSED");
}

#[test]
fn independent_scheduler_backoff_recovery_and_pruning() {
    let mut inbox = subscribed(FEED, &["SCHEDULE"]);
    add(&mut inbox, DIARY, true).unwrap();
    let mut checks = Fields::new();
    let eligible = |inbox: &Inbox, checks: &Fields, now: i64| {
        plan(inbox, checks, now, false)
            .into_iter()
            .map(|j| j.address)
            .collect::<Vec<_>>()
    };
    assert_eq!(eligible(&inbox, &checks, NOW), [FEED, DIARY]);
    replay(&mut inbox, &mut checks, FEED, NOW, EMPTY);
    replay(&mut inbox, &mut checks, DIARY, NOW, EMPTY_DIARY);
    let offline = Fixture::default().error(DIARY, 503);
    processed(&mut inbox, &mut checks, DIARY, NOW + MINUTE, &offline);
    let mut checks = roundtrip(&checks);
    assert!(eligible(&inbox, &checks, NOW + 2 * MINUTE).is_empty());
    assert_eq!(
        next_due(&inbox, &checks, NOW + 2 * MINUTE),
        Some(NOW + 3 * MINUTE)
    );
    assert_eq!(eligible(&inbox, &checks, NOW + 3 * MINUTE), [DIARY]);
    let detail = status(&inbox, &checks).remove(1);
    assert!(detail.text.contains("上次成功"));
    assert!(!detail.text.contains("offline-secret") && !detail.label.contains('?'));
    processed(&mut inbox, &mut checks, DIARY, NOW + 3 * MINUTE, &offline);
    assert_eq!(
        next_due(&inbox, &checks, NOW + 4 * MINUTE),
        Some(NOW + 7 * MINUTE)
    );
    replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + 7 * MINUTE,
        EMPTY_DIARY,
    );
    assert_eq!(eligible(&inbox, &checks, NOW + 15 * MINUTE), [FEED]);
    let mut rule = Rule::from_inbox(&inbox);
    rule.sources.remove("IMPORT");
    rule.write(&mut inbox).unwrap();
    assert_eq!(eligible(&inbox, &checks, NOW + 22 * MINUTE), [DIARY]);
    let mut now = NOW + 22 * MINUTE;
    for minutes in [2, 4, 8, 16, 32, 60, 60] {
        let failed = processed(&mut inbox, &mut checks, DIARY, now, &offline);
        assert!(failed.problem.contains("503") && !failed.text.contains("offline-secret"));
        assert_eq!(next_due(&inbox, &checks, now), Some(now + minutes * MINUTE));
        now += minutes * MINUTE;
    }
    processed(
        &mut inbox,
        &mut checks,
        DIARY,
        now,
        &Fixture::default().error(DIARY, 401),
    );
    assert_eq!(next_due(&inbox, &checks, now), Some(now + INTERVAL));
    let late = planned(&inbox, &checks, DIARY, now);
    remove(&mut inbox, DIARY).unwrap();
    assert!(prune_checks(&inbox, &mut checks));
    assert!(!prune_checks(&inbox, &mut checks));
    assert!(!checks.keys().any(|k| k.ends_with(&key(DIARY))));
    let removed = from_bytes(late, now, SINGLE_DIARY.as_bytes());
    assert!(apply(&mut inbox, &mut checks, removed, now).unwrap().stale);
    assert!(inbox.items.is_empty());
    assert_eq!(next_due(&inbox, &checks, now), None);
}

#[test]
fn legacy_scheduler_never_invents_a_scope_or_unobserved_coverage() {
    let inbox = subscribed(FEED, &["SCHEDULE"]);
    let scope = Selection::for_feed(&Rule::from_inbox(&inbox), FEED).schedule_key;
    let field = |name: &str| format!("{}.{}", name, key(FEED));
    let mut old = Fields::from([
        (field("success"), NOW.to_string()),
        (field("problem"), String::new()),
        (field("address"), FEED.to_owned()),
        (field("timing"), format!("{scope}:{}:0", NOW + INTERVAL)),
    ]);
    let view = |fields: &Fields| status(&inbox, &roundtrip(fields)).remove(0);
    assert_eq!(view(&old).health, "HEALTHY");
    old.insert(
        field("calendar"),
        "本次读取 0 条日程 · 本次仅核对明确更新".into(),
    );
    assert_eq!(view(&old).coverage, "PARTIAL");
    old.remove(&field("calendar"));
    old.insert(field("problem"), "网页源返回 HTTP 401。".into());
    old.insert(field("timing"), format!("{scope}:{}:1", NOW + 3 * MINUTE));
    let denied = view(&old);
    assert_eq!(denied.attempt, "PERMISSION_REQUIRED");
    assert_eq!(denied.last_attempt, NOW + MINUTE);
    assert_eq!(denied.last_success, NOW);
    assert_eq!(denied.coverage, "UNKNOWN");
    old.insert(field("problem"), String::new());
    old.remove(&field("timing"));
    let unscoped = view(&old);
    assert_eq!(unscoped.last_attempt, NOW);
    assert_eq!(unscoped.last_success, NOW);
    assert_eq!(unscoped.health, "UNKNOWN");
    old.insert(field("timing"), format!("{scope}:{}:0", NOW + INTERVAL));
    old.insert(
        field("attempt"),
        format!("{}:{scope}:SUCCEEDED", NOW + MINUTE),
    );
    old.insert(field("success-scope"), format!("{scope}:true"));
    let malformed = view(&old);
    assert_eq!(malformed.attempt, "UNKNOWN");
    assert_eq!(malformed.health, "UNKNOWN");
    assert_eq!(malformed.last_success, NOW);
}

#[test]
fn calendar_coverage_requires_two_confirmations_without_leaking_token() {
    let mut inbox = Inbox::default();
    add(&mut inbox, DIARY, true).unwrap();
    let mut checks = Fields::new();
    let first = replay(&mut inbox, &mut checks, DIARY, NOW, SINGLE_DIARY);
    assert_eq!(first.added, 1);
    assert!(!first.text.contains("offline-secret"));
    let item = &inbox.items[0];
    let id = item.id;
    let original = item.general.clone();
    assert!(!format!("{item:?}").contains("offline-secret"));
    let only_updates = EMPTY_DIARY.replace("VERSION:2.0", "VERSION:2.0\r\nMETHOD:REQUEST");
    let partial = replay(&mut inbox, &mut checks, DIARY, NOW + MINUTE, &only_updates);
    assert!(partial.partial);
    let progress = status(&inbox, &checks).remove(0);
    assert_eq!(progress.attempt, "PARTIAL");
    assert_eq!(progress.coverage, "PARTIAL");
    assert_eq!(progress.health, "CHECKING");
    assert_eq!(inbox.items[0].general, original);
    let missing = replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 2,
        EMPTY_DIARY,
    );
    assert!(missing.changed_ids.is_empty());
    assert_ne!(inbox.items[0].general, original);
    assert!(!inbox.items[0].done);
    replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 3,
        SINGLE_DIARY,
    );
    assert!(inbox.items[0].general.ends_with(":0\tOPEN"));
    assert_eq!(
        inbox.items[0].due,
        Some(
            DateTime::parse_from_rfc3339("2026-12-03T12:00:00Z")
                .unwrap()
                .timestamp_millis()
        )
    );
    replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 4,
        EMPTY_DIARY,
    );
    let too_soon = replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 14 - 1,
        EMPTY_DIARY,
    );
    assert!(too_soon.changed_ids.is_empty() && !inbox.items[0].done);
    let partial = replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 14,
        &only_updates,
    );
    assert!(partial.changed_ids.is_empty() && !inbox.items[0].done);
    let gone = replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 15,
        EMPTY_DIARY,
    );
    assert_eq!(gone.changed_ids, [id]);
    assert_eq!(gone.changed, 1);
    assert!(inbox.items[0].done);
    assert_eq!(inbox.items[0].completed_at, Some(NOW + MINUTE * 15));
    assert!(inbox.items[0].general.ends_with("\tSOURCE_MISSING"));
    let again = replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 16,
        EMPTY_DIARY,
    );
    assert!(again.changed_ids.is_empty());
    let reappears = SINGLE_DIARY.replace("SEQUENCE:1", "SEQUENCE:2");
    replay(
        &mut inbox,
        &mut checks,
        DIARY,
        NOW + MINUTE * 17,
        &reappears,
    );
    assert_eq!(inbox.items.len(), 1);
    assert_eq!(inbox.items[0].id, id);
    assert!(!inbox.items[0].done);
}
