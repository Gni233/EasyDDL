use super::*;
use crate::{apps::Binding, test_support::Temp};
use easyddl_domain::Inbox;
use easyddl_rules::{Rule, Scope};

fn wire(source: &str, stamp: i64) -> String {
    format!(
        "TOAST\t{source}\t{stamp}\t{}\t{}\t{}",
        encode("窗口"),
        encode("第3次作业已发布"),
        encode(&format!("fixture-{stamp}"))
    )
}

fn reader(target: &Target, lines: &[&str]) -> Snapshot {
    let mut parser = Reader::default();
    for line in lines {
        parser.line(target, line);
    }
    parser.finish()
}

fn qq() -> Target {
    let temp = Temp::new();
    Target::chat(temp.path(), &Rule::default(), &Inbox::default(), "QQ")
}

#[test]
fn decode_requires_complete_message_and_valid_code() {
    let toast = Toast::decode(&wire("QQ", 10)).unwrap().chat_input();
    assert_eq!(toast.evidence.origin, "窗口");
    assert_eq!(toast.evidence.key, "windows-notification:fixture-10");
    assert!(Toast::decode(&wire("APP", 13)).is_none());
    assert!(Toast::decode(&wire("QQ", 0)).is_none());
    assert!(Toast::decode(&format!("{}\textra", wire("QQ", 1))).is_none());
    assert!(Toast::decode("TOAST\tQQ\t1\t%%%\t%%%\t%%%").is_none());
    assert!(Toast::decode(&format!(
        "TOAST\tQQ\t1\t\t{}\t{}",
        encode("  "),
        encode("id")
    ))
    .is_none());
    assert!(Toast::decode(&format!(
        "APPTOAST\t1\t{}\t\t{}",
        encode("scope\nid"),
        encode("正文")
    ))
    .is_none());
    assert!(Toast::decode(&"X".repeat(76_000)).is_none());
}

#[test]
fn snapshot_fails_closed_on_permission_loss_and_incomplete_framing() {
    let qq = qq();
    let msg = wire("QQ", 2);
    let start = "STATE\tALLOWED\t";
    let end = "STATE\tDONE\t";
    for lines in [
        vec![],
        vec![start],
        vec![&msg, start, end],
        vec![start, &msg],
        vec![start, &msg, "STATE\tDENIED\t"],
        vec![start, &msg, end, end],
        vec![start, start, end],
        vec![start, &msg, "STATE\tDONE\tWECHAT"],
        vec![start, &msg, end, &msg],
    ] {
        let decoded = reader(&qq, &lines);
        assert!(!decoded.available);
        assert!(decoded.messages.is_empty());
    }
    let sorted = reader(&qq, &[start, &msg, &wire("QQ", 1), &msg, end]);
    assert!(sorted.available && !sorted.partial);
    assert_eq!(
        sorted.messages.iter().map(|m| m.time).collect::<Vec<_>>(),
        [1, 2]
    );
    let partial = reader(&qq, &[start, &msg, "TOAST\tQQ\tbad", end]);
    assert!(partial.available && partial.partial);
    assert_eq!(partial.messages.len(), 1);
}

#[test]
fn limits_unique_deliveries_and_scopes_application_identity() {
    let qq = qq();
    let mut stream = Reader::default();
    stream.line(&qq, "STATE\tALLOWED\t");
    for stamp in 1..=100 {
        stream.line(&qq, &wire("QQ", stamp));
    }
    stream.line(&qq, &wire("QQ", 100));
    assert!(!stream.partial);
    stream.line(&qq, &wire("QQ", 101));
    stream.line(&qq, "STATE\tDONE\t");
    let snapshot = stream.finish();
    assert!(snapshot.available && snapshot.partial);
    assert_eq!(snapshot.messages.len(), 100);
    let app = Target::application(
        &Rule::default(),
        Binding {
            identity: "fixture!app".into(),
            label: "验证应用".into(),
            scope: Scope::new(&["OTHER"]),
        },
        "",
    );
    let row = |identity: &str| {
        format!(
            "APPTOAST\t1\t{}\t{}\t{}",
            encode(identity),
            encode("审核"),
            encode("采购审批")
        )
    };
    let snapshot = reader(
        &app,
        &[
            "STATE\tALLOWED\t",
            &row("Fixture!App"),
            &row("other"),
            "STATE\tDONE\t",
        ],
    );
    assert!(snapshot.available && snapshot.partial);
    assert_eq!(snapshot.messages.len(), 1);
    assert_eq!(snapshot.messages[0].target, "fixture!app");
    assert!(reader(&app, &["STATE\tALLOWED\t", "STATE\tDONE\tAPP"]).partial);
}
