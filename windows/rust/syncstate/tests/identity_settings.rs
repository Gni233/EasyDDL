//! Tests at the boundary between the Windows inbox, local journal, and Android state.
use chrono::{Local, TimeZone};
use easyddl_course_links::assignment_key;
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_rules::{website_key, InstructionMemory, ItemRules, Rule, Scope};
use easyddl_syncstate::*;
use serde_json::{json, Value};

const WS: &str = "e821fae5-53cf-4b73-b5d6-a2b3f0ba76ac";
const NOW: i64 = 1_795_000_000_000;
const UCAS: &str = "https://bkjy.ucas.edu.cn/";
const HOST: &str = "https://bkjy.ucas.edu.cn";
const DOC: &str = "https://campus.example.test/notes/optics.pdf";
const FORM: &str = "https://forms.example.test/signup/workshop2026";
const PAGE: &str = "https://bkjy.ucas.edu.cn/index.php/jzyg/8070-12-64";
const ARTICLE: &str = "https://bkjy.ucas.edu.cn/info/registration.htm";
const WORK: &str = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=543&clazzId=7&workId=102";
const DOCUMENT: &str = "光学实验数据处理讲义";
const PRIVATE: &str = "https://example.org/feeds?fixture=private";
const ASSIGNMENT_ID: &str = "live:sync:1cb19c50-b06e-37fe-8fee-aa7d33500e76";
const DOCUMENT_ID: &str = "live:sync:741d97a1-446c-3b06-853b-d009d2f4d362";
const ARTICLE_ID: &str = "live:sync:4f3efa47-b437-50ba-8136-479d979fb2e1";

fn java(n: usize) -> Value {
    serde_json::from_str(
        include_str!("fixtures/java-formats.ndjson")
            .lines()
            .nth(n - 1)
            .unwrap(),
    )
    .unwrap()
}
fn setup_websites(inbox: &mut Inbox) {
    inbox.set("feeds", 2);
    inbox.set("feed.0", UCAS);
    inbox.set("feed.1", PRIVATE);
    let mut rule = Rule::default();
    rule.web_scopes
        .insert(UCAS.into(), Scope::new(&["EVENT", "SCHEDULE"]));
    rule.web_scopes
        .insert(PRIVATE.into(), Scope::new(&["REFERENCE"]));
    rule.write(inbox).unwrap();
}
fn record(kind: &str, source: &str, body: &str, link: &str, token: &str) -> Item {
    Item {
        title: body.lines().next().unwrap().into(),
        kind: kind.into(),
        identity: format!("live:fixture:{token}"),
        updated: NOW,
        link: link.into(),
        evidence: vec![Evidence {
            channel: source.into(),
            origin: if source == "WEB" {
                "本科教育网 · 公告正文"
            } else {
                "测试来源"
            }
            .into(),
            body: body.into(),
            link: link.into(),
            time: NOW,
            provenance: if source == "WEB" {
                website_key(UCAS)
            } else {
                String::new()
            },
            key: token.repeat(64),
            ..Default::default()
        }],
        ..Default::default()
    }
}
fn article() -> Item {
    record(
        "EVENT",
        "WEB",
        &format!("关于举办校园学术研讨会的通知\n{ARTICLE}\n请扫码报名。\n报名截止日\n2026-12-05"),
        ARTICLE,
        "a",
    )
}

#[test]
fn desktop_assignments_actions_and_inspected_articles_match_java() {
    let mut inbox = Inbox::default();
    setup_websites(&mut inbox);
    prepare(&mut inbox, WS).unwrap();
    let course = record("HOMEWORK", "CHAOXING", "离散数学作业", WORK, "1");
    let doc = record(
        "REFERENCE",
        "WECHAT",
        &format!("{DOCUMENT}\n下载资料 {DOC}"),
        DOC,
        "2",
    );
    let event = article();
    assert_eq!(
        restored_assignment(WS, &assignment_key(WORK).unwrap()).as_deref(),
        Some(ASSIGNMENT_ID)
    );
    for (item, expected) in [
        (course, ASSIGNMENT_ID),
        (doc, DOCUMENT_ID),
        (event, ARTICLE_ID),
    ] {
        assert_eq!(
            restored_identity_for(&inbox, &item.kind, &item.evidence[0]).as_deref(),
            Some(expected)
        );
        inbox.insert(item);
    }
    let out = prepare(&mut inbox, WS).unwrap();
    let rows = out["items"].as_array().unwrap();
    assert_eq!(rows.len(), 3);
    for id in [ASSIGNMENT_ID, DOCUMENT_ID, ARTICLE_ID] {
        assert!(rows
            .iter()
            .any(|r| r["id"] == id.trim_start_matches("live:sync:")));
    }
    for private in [
        WORK,
        DOC,
        ARTICLE,
        PRIVATE,
        "扫码报名",
        "下载资料",
        "测试来源",
        "公告正文",
    ] {
        assert!(!out.to_string().contains(private));
    }
    let mut peer = Inbox::default();
    let accepted = apply(&mut peer, WS, &out).unwrap();
    assert!(same_revision(&accepted, &out).unwrap());
    assert!(peer
        .items
        .iter()
        .all(|i| i.link.is_empty() && i.evidence.is_empty()));
    assert_eq!(peer.items.len(), 3);
}

#[test]
fn registration_and_schedule_keys_use_explicit_occurrences_and_verified_sites() {
    let body =
        format!("城市观测工作坊报名\n报名截止 2026-11-27 18:00\n报名入口 {FORM}?utm_source=web");
    let schedule = format!("讲座预告12-03\n{PAGE}\n开始时间 2026-12-03 18:30 至 20:05");
    let event = restored_action(WS, "EVENT", &body, FORM, NOW, "", false).unwrap();
    let lecture = restored_action(WS, "SCHEDULE", &schedule, PAGE, NOW, HOST, false).unwrap();
    // Java's time parser uses the device zone. The fixture was generated for Shanghai.
    if Local
        .with_ymd_and_hms(2026, 11, 27, 18, 0, 0)
        .earliest()
        .unwrap()
        .timestamp_millis()
        == 1_795_773_600_000
    {
        assert_eq!(event, "live:sync:2a2b6ab0-ed26-30ad-bb69-daf77861a815");
        assert_eq!(lecture, "live:sync:c0a3c715-ebd6-3527-9529-46b1cb720ec9");
    }
    assert_eq!(
        restored_action(
            WS,
            "EVENT",
            &body.replace("?utm_source=web", ""),
            FORM,
            NOW,
            "",
            false
        )
        .unwrap(),
        event
    );
    assert_ne!(
        restored_action(
            WS,
            "EVENT",
            &body.replace("11-27", "11-28"),
            FORM,
            NOW,
            "",
            false
        )
        .unwrap(),
        event
    );
    for invalid in [
        body.replace("报名截止", "报名截止待定"),
        body.replace("2026-11-27 ", ""),
        body.replace("报名入口", "参考资料"),
        format!("{body}\n报名入口 https://example.org/signup/123"),
    ] {
        assert!(
            restored_action(WS, "EVENT", &invalid, FORM, NOW, "", false).is_none(),
            "{invalid}"
        );
    }
    assert!(restored_action(WS, "SCHEDULE", &schedule, PAGE, NOW, "", false).is_none());
    assert!(restored_action(
        WS,
        "SCHEDULE",
        &schedule.replace("2026-12-", "12-"),
        PAGE,
        NOW,
        HOST,
        false
    )
    .is_none());
    assert!(restored_action(
        WS,
        "SCHEDULE",
        &schedule,
        PAGE,
        NOW,
        "https://other.example.org",
        false
    )
    .is_none());
    let mut item = article();
    let mut inbox = Inbox::default();
    prepare(&mut inbox, WS).unwrap();
    assert!(restored_identity_for(&inbox, "EVENT", &item.evidence[0]).is_none());
    setup_websites(&mut inbox);
    item.evidence[0].approximate = true;
    assert!(restored_identity_for(&inbox, "EVENT", &item.evidence[0]).is_none());
    item.evidence[0].approximate = false;
    item.evidence[0].origin = "本科教育网".into();
    assert!(restored_identity_for(&inbox, "EVENT", &item.evidence[0]).is_none());
    item.evidence[0].origin = "本科教育网 · 公告正文".into();
    item.evidence[0].provenance = website_key(PRIVATE);
    assert!(restored_identity_for(&inbox, "EVENT", &item.evidence[0]).is_none());
}

#[test]
fn outgoing_aliases_are_deferred_and_a_new_separation_vetoes_a_retry() {
    let mut inbox = Inbox::default();
    inbox.insert(record("REFERENCE", "QQ", DOCUMENT, "", "a"));
    inbox.insert(record("REFERENCE", "WECHAT", DOCUMENT, "", "b"));
    let initial = prepare(&mut inbox, WS).unwrap();
    assert_eq!(initial["items"].as_array().unwrap().len(), 2);
    for item in &mut inbox.items {
        item.link = DOC.into();
        item.evidence[0].link = DOC.into();
    }
    let outgoing = prepare(&mut inbox, WS).unwrap();
    assert_eq!(outgoing["actionRedirects"].as_array().unwrap().len(), 2);
    let journal: Value = serde_json::from_str(inbox.get("sync.journal")).unwrap();
    assert!(same_revision(&initial, &journal["state"]).unwrap());
    assert_eq!(inbox.items.len(), 2);
    inbox.set("duplicate.separate", "1:2");
    let before = inbox.clone();
    assert!(verify(&inbox, WS, &outgoing)
        .unwrap_err()
        .contains("分别保留"));
    assert!(apply(&mut inbox, WS, &outgoing)
        .unwrap_err()
        .contains("分别保留"));
    assert_eq!(before, inbox);
    let safe = prepare(&mut inbox, WS).unwrap();
    assert!(safe.get("actionRedirects").is_none());
    inbox.set("duplicate.separate", "");
    let actual = apply(&mut inbox, WS, &outgoing).unwrap();
    assert_eq!(inbox.items.len(), 1);
    assert_eq!(inbox.items[0].id, 1);
    assert_eq!(inbox.items[0].evidence.len(), 2);
    assert_eq!(inbox.get("merged.2"), "1");
    assert_eq!(receipt_index(&inbox)[&1].len(), 2);
    assert_eq!(action_reference_aliases(&inbox)[&1].len(), 2);
    // On the following observation Java promotes both original receipts into
    // the canonical record. This advances the clock once without editing fields.
    let reopened = prepare(&mut inbox, WS).unwrap();
    assert_eq!(reopened["clock"], actual["clock"].as_i64().unwrap() + 1);
    let canonical = reopened["items"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r["id"] == DOCUMENT_ID.trim_start_matches("live:sync:"))
        .unwrap();
    assert_eq!(canonical["receipts"], json!({"QQ":NOW,"WECHAT":NOW}));
    assert!(same_revision(&prepare(&mut inbox, WS).unwrap(), &reopened).unwrap());
}

#[test]
fn attaching_a_native_assignment_retains_the_restored_item_and_local_decisions() {
    let mut original = Inbox::default();
    original.insert(record("HOMEWORK", "QQ", "离散数学作业", WORK, "a"));
    let state = prepare(&mut original, WS).unwrap();
    let mut peer = Inbox::default();
    apply(&mut peer, WS, &state).unwrap();
    assert_eq!(peer.items[0].identity, ASSIGNMENT_ID);
    let mut item = record("HOMEWORK", "CHAOXING", "离散数学作业第二版", WORK, "b");
    item.due = Some(NOW + 100_000);
    item.local_deadline = format!("2026-12-02\t\t{}", NOW + 5000);
    item.done = true;
    item.completed_at = Some(NOW + 10_000);
    item.reminder_override = Some(25);
    peer.insert(item);
    peer.set("duplicate.separate", "2:1");
    assert!(attach_restored(&mut peer, WS).is_empty());
    assert_eq!(peer.items.len(), 2);
    peer.set("duplicate.separate", "");
    let changes = attach_restored(&mut peer, WS);
    assert_eq!(changes.get(&2), Some(&1));
    let survivor = &peer.items[0];
    assert_eq!(survivor.identity, ASSIGNMENT_ID);
    assert!(survivor.done);
    assert_eq!(survivor.link, WORK);
    assert_eq!(survivor.due, Some(NOW + 100_000));
    assert_eq!(survivor.reminder_override, Some(25));
    assert_eq!(survivor.evidence.len(), 1);
    assert!(survivor.local_deadline.starts_with("2026-12-02"));
    let observed = prepare(&mut peer, WS).unwrap();
    assert_eq!(observed["items"].as_array().unwrap().len(), 1);
    assert_eq!(observed["items"][0]["id"], state["items"][0]["id"]);
    assert_eq!(receipt_index(&peer)[&1].len(), 2);
}

#[test]
fn public_feed_is_just_an_offer_until_confirmed_and_removal_is_scoped() {
    let mut source = Inbox::default();
    setup_websites(&mut source);
    let first = prepare(&mut source, WS).unwrap();
    assert_eq!(first["publicWebsites"].as_object().unwrap().len(), 1);
    assert!(!first.to_string().contains(PRIVATE));
    assert_eq!(first["publicWebsites"][UCAS][2]["section"], "ANY");
    assert!(first.get("intake").is_none());
    apply(&mut source, WS, &first).unwrap();
    assert_eq!(source.get("rememberedPublicWebsites"), UCAS);
    let mut peer = Inbox::default();
    let accepted = apply(&mut peer, WS, &first).unwrap();
    assert!(same_revision(&accepted, &first).unwrap());
    assert!(peer.get("feed.0").is_empty());
    let offers: Value = serde_json::from_str(peer.get("pendingWebsites")).unwrap();
    assert_eq!(offers[0]["address"], UCAS);
    assert_eq!(offers[0]["attempts"], 0);
    assert!(Rule::try_from_inbox(&peer)
        .unwrap()
        .verified_websites
        .is_empty());
    let pending = peer.get("pendingWebsites").to_string();
    apply(&mut peer, WS, &first).unwrap();
    assert_eq!(peer.get("pendingWebsites"), pending);
    peer.set("pendingWebsites", "");
    let removed = prepare(&mut peer, WS).unwrap();
    assert!(removed["publicWebsites"][UCAS][2].is_null());
    apply(&mut source, WS, &removed).unwrap();
    assert_eq!(source.get("feeds"), "1");
    assert_eq!(source.get("feed.0"), PRIVATE);
    assert!(source.get("feed.1").is_empty());
    assert!(Rule::try_from_inbox(&source)
        .unwrap()
        .web_scopes
        .contains_key(PRIVATE));
    apply(&mut peer, WS, &first).unwrap();
    assert!(peer.get("pendingWebsites").is_empty());
}

#[test]
fn off_device_queries_cannot_claim_a_local_target_or_replace_private_memory() {
    let mut remote = Inbox::default();
    let portable = java(6)["savedQueries"]["工作清点"][2].clone();
    let default_query = json!({"kinds":["HOMEWORK"],"sources":[],"keywords":[],"status":"OPEN","period":"TODAY","dateBy":"DEADLINE"});
    let mut memory = InstructionMemory {
        notes: vec!["只在本机保留".into()],
        saved_queries: vec![portable.clone()],
        agenda_defaults: json!({"HOMEWORK":default_query}),
        ..Default::default()
    };
    memory.write(&mut remote).unwrap();
    let state = prepare(&mut remote, WS).unwrap();
    assert_eq!(state["format"], 6);
    assert!(!state.to_string().contains("只在本机保留"));
    let mut query = default_query.clone();
    query["target"] = json!({"platform":"QQ","label":"本机群名","key":"c".repeat(64)});
    query["sources"] = json!(["QQ"]);
    let local = json!({"name":"工作清点","query":query});
    let mut peer = Inbox::default();
    let memory_before = InstructionMemory {
        notes: vec!["本机偏好".into()],
        saved_queries: vec![local.clone()],
        agenda_defaults: json!({"HOMEWORK":query}),
        ..Default::default()
    };
    memory_before.write(&mut peer).unwrap();
    let first = apply(&mut peer, WS, &state).unwrap();
    assert_eq!(
        memory_before,
        InstructionMemory::try_from_inbox(&peer).unwrap()
    );
    assert!(!first.to_string().contains("本机群名"));
    assert!(!first.to_string().contains(&"c".repeat(64)));
    assert_eq!(first["savedQueries"]["工作清点"][2], portable);
    assert!(same_revision(&prepare(&mut peer, WS).unwrap(), &first).unwrap());
    memory.saved_queries.clear();
    memory.agenda_defaults = json!({});
    memory.write(&mut remote).unwrap();
    let removed = prepare(&mut remote, WS).unwrap();
    assert!(removed["savedQueries"]["工作清点"][2].is_null());
    apply(&mut peer, WS, &removed).unwrap();
    assert_eq!(
        memory_before,
        InstructionMemory::try_from_inbox(&peer).unwrap()
    );
    let mut forged = state.clone();
    forged["savedQueries"]["工作清点"][2]["query"]["anyOf"][0]["target"]["key"] =
        json!("a".repeat(64));
    assert!(encode(&forged).is_err());
    forged["savedQueries"]["工作清点"][2] = local;
    assert!(encode(&forged).is_err());
}

#[test]
fn concurrent_intake_and_item_edits_keep_local_website_permissions() {
    let mut a = Inbox::default();
    let mut b = Inbox::default();
    setup_websites(&mut a);
    let first = java(18);
    let baseline = apply(&mut a, WS, &first).unwrap();
    apply(&mut b, WS, &baseline).unwrap();
    let mut changed = Rule::try_from_inbox(&a).unwrap();
    changed.reminder_hours = 36;
    changed.write(&mut a).unwrap();
    let items = ItemRules::default();
    items.write(&mut b).unwrap();
    let left = prepare(&mut a, WS).unwrap();
    let right = prepare(&mut b, WS).unwrap();
    let result = apply(&mut a, WS, &right).unwrap();
    assert!(same_revision(&result, &merge(&left, &right).unwrap()).unwrap());
    assert_eq!(ItemRules::try_from_inbox(&a).unwrap(), items);
    assert_eq!(Rule::try_from_inbox(&a).unwrap(), changed);
    assert!(!result.to_string().contains(PRIVATE));
    assert_eq!(a.get("feed.1"), PRIVATE);
    assert!(b.get("feed.1").is_empty());
    assert!(same_revision(&prepare(&mut a, WS).unwrap(), &result).unwrap());
}
