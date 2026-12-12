use super::common::{now, rows, stamp, text, Checks};
use easyddl_domain::{Evidence, Input};
use serde_json::json;

#[test]
fn chat_paste_and_application_classification() {
    let mut checks = Checks::default();
    for row in rows(include_str!("notices.json")) {
        let input = Input {
            evidence: Evidence {
                channel: text(&row[0]).to_owned(),
                origin: text(&row[1]).to_owned(),
                body: text(&row[2]).to_owned(),
                time: now(),
                ..Evidence::default()
            },
            kind: text(&row[3]).to_owned(),
            ..Input::default()
        };
        let result = easyddl_ingest::candidate(&input)
            .map(|c| json!([c.kind, c.title, c.key, c.link, stamp(c.due), c.is_change]));
        checks.check(&input.evidence.body, &row[4], json!(result));
    }
    checks.finish();
}
