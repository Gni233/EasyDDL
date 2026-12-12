//! Synthetic, non-encrypted data emitted by the Java core's SyncState.encode.
//! The snapshots exercise the smallest compatible format for each wire feature.
use easyddl_domain::{Evidence, Inbox, Item, Work};
use easyddl_syncstate::*;
use serde_json::{json, Value};
use std::collections::BTreeSet;

const WS: &str = "e821fae5-53cf-4b73-b5d6-a2b3f0ba76ac";
const A: &str = "46bbcaba-6972-44a1-9d9a-967eb47dbacf";
const B: &str = "7ab60002-937e-471e-9e74-0a69a8a9906c";
const NEG: &str = "ffbb0002-937e-471e-9e74-0a69a8a9906c";
const MIN: &str = "80000000-0000-0000-8000-000000000000";
const ITEM: &str = "2c546366-76f7-4caa-ac1e-ddcf2066f5f8";
const ORIGIN: i64 = 1_795_000_000_000;
const DUE: i64 = ORIGIN + 100_000;
const WORK: &str = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=543&clazzId=7&workId=102";
const DOCUMENT: &str = "https://campus.example.test/notes/optics.pdf";

fn java(format: usize) -> Value {
    serde_json::from_str(
        include_str!("fixtures/java-formats.ndjson")
            .lines()
            .nth(format - 1)
            .unwrap(),
    )
    .unwrap()
}
fn event() -> Value {
    json!({"format":1,"clock":1,"items":[{"id":ITEM,"summary":[1,A,["EVENT","合成报名",ORIGIN]],
        "deadline":[1,A,[DUE,null,false,false]],"completion":[1,MIN,["OPEN",null]],"reminder":[1,A,null]}]})
}
fn card(kind: &str, body: &str, link: &str) -> Item {
    Item {
        kind: kind.into(),
        title: body.lines().next().unwrap().into(),
        identity: "live:synthetic".into(),
        link: link.into(),
        updated: ORIGIN,
        due: Some(DUE),
        evidence: vec![Evidence {
            channel: "QQ".into(),
            origin: "合成课程".into(),
            body: body.into(),
            time: ORIGIN,
            link: link.into(),
            key: "a".repeat(64),
            ..Default::default()
        }],
        ..Default::default()
    }
}

#[test]
fn all_java_versions_round_trip_through_the_native_inbox() {
    for n in 1..=18 {
        let state = java(n);
        let encoded = encode(&state).unwrap();
        let restored = decode(&encoded).unwrap();
        assert_eq!(restored["format"], n);
        assert!(same_revision(&state, &restored).unwrap());
        assert_eq!(encode(&restored).unwrap(), encoded);
        let mut inbox = Inbox::default();
        let applied = apply(&mut inbox, WS, &state).unwrap();
        assert!(same_revision(&state, &applied).unwrap(), "Java format {n}");
        let journal = inbox.get("sync.journal").to_owned();
        assert_eq!(saved_workspace(&inbox).as_deref(), Some(WS));
        assert_eq!(normalize_journal(&journal, WS).unwrap(), journal);
        let reopened = prepare(&mut inbox, WS).unwrap();
        assert!(
            same_revision(&reopened, &applied).unwrap(),
            "Java format {n}"
        );
        assert_eq!(journal, inbox.get("sync.journal"));
        assert!(inbox
            .items
            .iter()
            .all(|i| i.identity.starts_with("live:sync:")
                && i.evidence.is_empty()
                && i.link.is_empty()));
    }
}

#[test]
fn signed_java_uuid_ties_and_independent_receipts_converge() {
    let mut left = event();
    left["clock"] = json!(2);
    left["format"] = json!(3);
    left["items"][0]["reminder"] = json!([2, NEG, 60]);
    left["items"][0]["receipts"] = json!({"QQ":42,"WEB":55});
    let mut right = left.clone();
    right["items"][0]["reminder"] = json!([2, A, 30]);
    right["items"][0]["receipts"] = json!({"WEB":20,"IMPORT":99});
    let mut merged = merge(&left, &right).unwrap();
    assert_eq!(merged, merge(&right, &left).unwrap());
    assert_eq!(merged["items"][0]["reminder"][2], 30);
    assert_eq!(
        merged["items"][0]["receipts"],
        json!({"QQ":42,"WEB":20,"IMPORT":99})
    );
    assert_eq!(merged, merge(&merged, &merged).unwrap());
    merged["items"][0]["reminder"][2] = json!(10);
    assert!(
        merge(&right, &merged).is_err(),
        "same counter + device cannot disagree"
    );
    let mut low = event();
    low["items"][0]["reminder"] = json!([1, "00000000-0000-0001-ffff-000000000001", 5]);
    let mut high = event();
    high["items"][0]["reminder"] = json!([1, "00000000-0000-0001-0000-000000000001", 10]);
    assert_eq!(merge(&low, &high).unwrap()["items"][0]["reminder"][2], 10);
}

#[test]
fn concurrent_native_edits_after_prepare_survive_a_network_retry() {
    let mut pc = Inbox::default();
    let mut phone = Inbox::default();
    let original = event();
    apply(&mut pc, WS, &original).unwrap();
    apply(&mut phone, WS, &original).unwrap();
    let old = prepare(&mut pc, WS).unwrap();
    phone.items[0].done = true;
    phone.items[0].completed_at = Some(ORIGIN + 1);
    let remote = prepare(&mut phone, WS).unwrap();
    let uploaded = merge(&old, &remote).unwrap();
    pc.items[0].reminder_override = Some(80);
    pc.items[0].title = "本机更名".into();
    let after = apply(&mut pc, WS, &uploaded).unwrap();
    assert!(pc.items[0].done);
    assert_eq!(pc.items[0].reminder_override, Some(80));
    assert_eq!(pc.items[0].title, "本机更名");
    let peer = apply(&mut phone, WS, &after).unwrap();
    assert!(same_revision(&after, &peer).unwrap());
    assert_eq!(phone.items[0].title, pc.items[0].title);
    assert_eq!(
        phone.items[0].reminder_override,
        pc.items[0].reminder_override
    );
    assert_eq!(after, prepare(&mut pc, WS).unwrap());
}

#[test]
fn local_or_remote_delete_is_irreversible_and_has_no_payload() {
    let mut inbox = Inbox::default();
    let id = inbox.insert(card("REFERENCE", "光学实验数据处理讲义", DOCUMENT));
    let first = prepare(&mut inbox, WS).unwrap();
    let original_id = first["items"][0]["id"].clone();
    let mut edit = first.clone();
    edit["clock"] = json!(8);
    edit["items"][0]["reminder"] = json!([8, B, 20]);
    inbox.items.retain(|i| i.id != id);
    let deleted = apply(&mut inbox, WS, &edit).unwrap();
    assert!(inbox.items.is_empty());
    assert_eq!(deleted["items"][0].as_object().unwrap().len(), 2);
    assert!(deleted["items"][0]["deleted"].is_array());
    assert_eq!(deleted, merge(&edit, &deleted).unwrap());
    let mut peer = Inbox::default();
    apply(&mut peer, WS, &edit).unwrap();
    apply(&mut peer, WS, &deleted).unwrap();
    assert!(peer.items.is_empty());
    inbox.insert(card("REFERENCE", "光学实验数据处理讲义", DOCUMENT));
    let again = prepare(&mut inbox, WS).unwrap();
    let rows = again["items"].as_array().unwrap();
    assert_eq!(rows.len(), 2);
    assert!(rows
        .iter()
        .any(|r| r["id"] == original_id && r["deleted"].is_array()));
    assert!(rows
        .iter()
        .any(|r| r["id"] != original_id && r["summary"].is_array()));
}

#[test]
fn original_evidence_and_source_clock_are_not_replaced_by_downloaded_fields() {
    let mut inbox = Inbox::default();
    let mut item = card("HOMEWORK", "第七次作业\n合成原文", WORK);
    item.work = Some(Work {
        overview: "本机附件描述".into(),
        ..Default::default()
    });
    item.local_deadline = format!("2026-12-08\t\t{}", ORIGIN + 1);
    inbox.insert(item.clone());
    let mut remote = prepare(&mut inbox, WS).unwrap();
    assert_eq!(remote["format"], 16);
    assert!(remote["items"][0]["manualDeadline"].is_array());
    for private in [WORK, "合成原文", "合成课程", "本机附件描述"] {
        assert!(!remote.to_string().contains(private));
    }
    remote["clock"] = json!(3);
    remote["items"][0]["sourceDeadline"] = json!([2, B, [DUE + 8000, null, false, false]]);
    remote["items"][0]["manualDeadline"] = json!([3, B, null]);
    remote["items"][0]["summary"] = json!([2, B, ["HOMEWORK", "修订标题", ORIGIN + 10]]);
    let applied = apply(&mut inbox, WS, &remote).unwrap();
    let native = &inbox.items[0];
    assert_eq!(native.evidence, item.evidence);
    assert_eq!(native.work, item.work);
    assert_eq!(native.title, "修订标题");
    assert_eq!(native.updated, ORIGIN);
    assert_eq!(native.due, Some(DUE));
    assert!(native.local_deadline.starts_with("~\t\t"));
    assert_eq!(
        prepare(&mut inbox, WS).unwrap(),
        applied,
        "the native source remains local without a spurious write"
    );
    inbox.items[0].due = None;
    let withdrawal = prepare(&mut inbox, WS).unwrap();
    assert_eq!(
        withdrawal["items"][0]["sourceDeadline"][2],
        json!([null, null, false, false])
    );
}

#[test]
fn independent_manual_deadline_and_reset_do_not_erase_the_source() {
    let mut pc = Inbox::default();
    apply(&mut pc, WS, &event()).unwrap();
    pc.items[0].local_deadline = format!("2026-12-02\t\t{ORIGIN}");
    let manual = prepare(&mut pc, WS).unwrap();
    let mut source = event();
    source["clock"] = json!(2);
    source["items"][0]["deadline"] = json!([2, B, [DUE + 1000, null, false, false]]);
    let merged = apply(&mut pc, WS, &source).unwrap();
    assert_eq!(merged["format"], 16);
    assert_eq!(merged["items"][0]["sourceDeadline"][2][0], DUE + 1000);
    assert_eq!(pc.items[0].due, Some(DUE + 1000));
    assert_eq!(
        pc.items[0].local_deadline,
        format!("2026-12-02\t\t{ORIGIN}")
    );
    pc.items[0].local_deadline = format!("~\t\t{}", ORIGIN + 1);
    let reset = prepare(&mut pc, WS).unwrap();
    assert!(reset["items"][0]["manualDeadline"][2].is_null());
    assert_eq!(merge(&manual, &reset).unwrap(), reset);
    let mut peer = Inbox::default();
    apply(&mut peer, WS, &reset).unwrap();
    assert_eq!(peer.items[0].due, Some(DUE + 1000));
    assert!(peer.items[0].local_deadline.starts_with("~\t\t"));
}

#[test]
fn verified_course_chronology_outweighs_clock_and_scopes_manual_done() {
    let old = java(17);
    let mut newer = old.clone();
    newer["clock"] = json!(5);
    newer["items"][0]["courseOutcome"] = json!([5, A, ["SUBMITTED", 200, true]]);
    let mut stale = old.clone();
    stale["clock"] = json!(100);
    stale["items"][0]["courseOutcome"] = json!([100, B, ["REWORK", 175, true]]);
    let combined = merge(&stale, &newer).unwrap();
    assert_eq!(combined["items"][0]["courseOutcome"][2][1], 200);
    let mut inbox = Inbox::default();
    apply(&mut inbox, WS, &combined).unwrap();
    assert!(inbox.items[0].submitted && inbox.items[0].done);
    assert_eq!(inbox.items[0].completed_at, Some(200));
    let mut rework = combined.clone();
    rework["items"][0]["courseOutcome"] = json!([6, A, ["REWORK", 220, true]]);
    apply(&mut inbox, WS, &rework).unwrap();
    assert!(!inbox.items[0].closed());
    inbox.items[0].done = true;
    inbox.items[0].completed_at = Some(230);
    let after = prepare(&mut inbox, WS).unwrap();
    assert_eq!(
        after["items"][0]["completion"][2],
        json!(["DONE", 230, 220])
    );
    assert_eq!(merge(&stale, &after).unwrap(), after);
}

#[test]
fn legacy_submission_migrates_as_unverified_and_yields_to_current_course_evidence() {
    let mut legacy = event();
    legacy["items"][0]["summary"][2][0] = json!("HOMEWORK");
    legacy["items"][0]["completion"] = json!([1, A, ["SUBMITTED", DUE]]);
    let migrated = merge(&legacy, &legacy).unwrap();
    assert_eq!(migrated["format"], 17);
    assert_eq!(
        migrated["items"][0]["courseOutcome"][2],
        json!(["SUBMITTED", DUE, false])
    );
    assert_eq!(
        migrated["items"][0]["completion"],
        json!([1, MIN, ["OPEN", null, null]])
    );
    let mut verified = migrated.clone();
    verified["clock"] = json!(2);
    verified["items"][0]["courseOutcome"] = json!([2, B, ["REWORK", 100, true]]);
    assert_eq!(merge(&verified, &legacy).unwrap(), verified);
}

#[test]
fn native_course_evidence_wins_only_for_a_matching_assignment() {
    let mut inbox = Inbox::default();
    let mut work = card("HOMEWORK", "第七次作业", WORK);
    work.extra.insert(
        "activity".into(),
        format!(
            "SUBMITTED\tCHAOXING\t{ORIGIN}\nREOPENED\tCHAOXING\t{}\nSUBMITTED\tQQ\t{}",
            ORIGIN + 40,
            ORIGIN + 99
        ),
    );
    inbox.insert(work.clone());
    work.link.clear();
    inbox.insert(work);
    let state = prepare(&mut inbox, WS).unwrap();
    let outcomes: Vec<_> = state["items"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|r| r.get("courseOutcome"))
        .collect();
    assert_eq!(outcomes.len(), 1);
    assert_eq!(outcomes[0][2], json!(["REWORK", ORIGIN + 40, true]));
}

#[test]
fn invalid_input_cannot_mutate_the_inbox() {
    let mut inbox = Inbox::default();
    apply(&mut inbox, WS, &event()).unwrap();
    let before = inbox.clone();
    let mut invalids = Vec::new();
    for (field, value) in [
        ("clock", json!(-1)),
        ("format", json!(19)),
        ("format", json!(16)),
        ("items", json!([{}])),
        ("items", json!([event()["items"][0], event()["items"][0]])),
        ("intake", json!([1, A, {}])),
        ("actionRedirects", json!([[ITEM, ITEM]])),
        ("cutoffLabels", json!([["EVENT", "开场时间"]])),
    ] {
        let mut bad = event();
        bad[field] = value;
        invalids.push(bad);
    }
    for (field, value) in [
        ("completion", json!([1, A, ["OPEN", 3]])),
        ("reminder", json!([1, A, 10081])),
        ("summary", json!([1, A, ["HOMEWORK", "", 1]])),
        ("deadline", json!([1, A, [0, null, false, false]])),
        ("deadline", json!([1, A, [DUE, "2026-12-01", false, false]])),
        ("reminder", json!([2, A, 0])),
        ("courseOutcome", json!([1, A, ["REWORK", 1, true]])),
    ] {
        let mut bad = event();
        bad["items"][0][field] = value;
        invalids.push(bad);
    }
    for bad in invalids {
        assert!(encode(&bad).is_err());
        assert!(apply(&mut inbox, WS, &bad).is_err());
        assert_eq!(inbox, before);
    }
    assert!(prepare(&mut inbox, A).is_err());
    assert_eq!(inbox, before);
    assert!(decode(b"{\"format\":19}").unwrap_err().contains("新版"));
    assert!(decode(&[0xff]).is_err());
}

#[test]
fn duplicate_properties_and_torn_journals_are_rejected_before_observation() {
    assert!(decode(br#"{"format":1,"items":[],"items":[],"clock":1}"#).is_err());
    let bytes = event()
        .to_string()
        .replace(r#""summary":"#, r#""summ\u0061ry":null,"summary":"#);
    assert!(decode(bytes.as_bytes()).is_err());
    let mut inbox = Inbox::default();
    apply(&mut inbox, WS, &event()).unwrap();
    let raw = inbox.get("sync.journal").to_owned();
    let full: Value = serde_json::from_str(&raw).unwrap();
    let mut cases = vec![raw.replacen("{", r#"{"links":[],"#, 1)];
    let mut lost = full.clone();
    lost["links"] = json!([]);
    cases.push(lost.to_string());
    let mut dangling = full.clone();
    dangling["links"][0][1] = json!(A);
    cases.push(dangling.to_string());
    let mut duplicate = full.clone();
    duplicate["links"] = json!([full["links"][0], full["links"][0]]);
    cases.push(duplicate.to_string());
    for raw in cases {
        inbox.set("sync.journal", raw);
        let before = inbox.clone();
        assert!(prepare(&mut inbox, WS).is_err());
        assert!(apply(&mut inbox, WS, &event()).is_err());
        assert_eq!(inbox, before);
    }
}

#[test]
fn format_guards_apply_to_all_new_features() {
    for n in [2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18] {
        let mut state = java(n);
        state["format"] = json!(n - 1);
        assert!(encode(&state).is_err(), "downgraded format {n}");
    }
    let mut state = java(17);
    for invalid in [
        json!(["REWORK", 10, false]),
        json!(["REWORK", 0, true]),
        json!(["SUBMITTED", 1.2, true]),
        json!(["SUBMITTED", 9, "true"]),
    ] {
        state["items"][0]["courseOutcome"][2] = invalid;
        assert!(encode(&state).is_err());
    }
}

#[test]
fn sample_approximate_and_app_origin_metadata_stay_local() {
    let mut inbox = Inbox::default();
    let mut item = card(
        "OTHER",
        "审批测试\n敏感原文",
        "https://example.test/detail?secret=fake",
    );
    item.evidence[0].channel = "APP".into();
    item.evidence[0].provenance = "sensitive-device-id".into();
    inbox.insert(item.clone());
    item.sample = true;
    inbox.insert(item.clone());
    item.sample = false;
    item.evidence[0].approximate = true;
    inbox.insert(item);
    let snapshot = prepare(&mut inbox, WS).unwrap();
    assert_eq!(snapshot["items"].as_array().unwrap().len(), 1);
    for private in [
        "receipts",
        "sensitive-device-id",
        "敏感原文",
        "secret=fake",
        "合成课程",
    ] {
        assert!(!snapshot.to_string().contains(private));
    }
}

#[test]
fn tombstone_for_alias_redacts_legacy_row_and_prevents_its_resurrection() {
    let snapshot = java(4);
    let mut older = snapshot.clone();
    let id = snapshot["actionRedirects"][0][0].clone();
    older["items"][0] = event()["items"][0].clone();
    older["items"][0]["id"] = id.clone();
    older.as_object_mut().unwrap().remove("actionRedirects");
    older["format"] = json!(3);
    let result = merge(&older, &snapshot).unwrap();
    assert_eq!(result, snapshot);
    assert!(!result.to_string().contains("合成报名"));
}

#[test]
fn all_ids_are_unique_even_after_an_automatic_local_merge() {
    let mut inbox = Inbox::default();
    let first = inbox.insert(card("OTHER", "合成一", ""));
    let mut item = card("OTHER", "合成二", "");
    item.evidence[0].channel = "WEB".into();
    let second = inbox.insert(item);
    let state = prepare(&mut inbox, WS).unwrap();
    assert_eq!(state["items"].as_array().unwrap().len(), 2);
    inbox.items.remove(1);
    inbox.set(&format!("merged.{second}"), first);
    let merged = prepare(&mut inbox, WS).unwrap();
    let active = merged["items"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r.get("deleted").is_none())
        .unwrap();
    assert_eq!(active["receipts"], json!({"QQ":ORIGIN,"WEB":ORIGIN}));
    let ids: BTreeSet<_> = merged["items"]
        .as_array()
        .unwrap()
        .iter()
        .map(|r| r["id"].as_str().unwrap())
        .collect();
    assert_eq!(ids.len(), 2);
}
