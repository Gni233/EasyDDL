use super::common::{date, now, rows, stamp, text, Checks};
use easyddl_course_links as links;
use easyddl_dates as dates;
use easyddl_rules::{Exclusion, Rule, Scope};
use easyddl_work::{Section, WorkBrief};
use serde_json::{json, Value};
use std::collections::BTreeSet;

#[test]
fn date_fields_and_revisions() {
    let at = now();
    let mut checks = Checks::default();
    for row in rows(include_str!("dates.json")) {
        let body = text(&row[0]);
        checks.check(
            body,
            &row,
            json!([
                body,
                stamp(dates::deadline(body, at)),
                dates::deadline_day(body, at)
                    .map(|day| day.to_string())
                    .unwrap_or_default(),
                date(dates::notice_deadline(body, at)),
                date(dates::revision(body, at)),
                stamp(dates::list_time(body, at)),
                stamp(dates::detail_time(body, at)),
            ]),
        );
    }
    checks.finish();
}

#[test]
fn local_corrections_reset_and_refusal() {
    let mut checks = Checks::default();
    for row in rows(include_str!("edits.json")) {
        let phrase = text(&row[0]);
        let result = match dates::parse_edit(phrase, now()) {
            Ok(edit) if edit.day.is_none() => "reset".to_owned(),
            Ok(edit) => date(edit.date()),
            Err(_) => "invalid".to_owned(),
        };
        checks.check(phrase, &row[1], json!(result));
    }
    checks.finish();
}

#[test]
fn admission_scopes_exclusions_and_topics() {
    let mut checks = Checks::default();
    for group in rows(include_str!("rules.json")) {
        let source = text(&group[0]);
        let mut scope = Scope::new(&["HOMEWORK", "OTHER"]);
        scope.keywords = vec!["期末".into(), "ABC".into()];
        scope.excluded_keywords = vec!["测试".into()];
        scope.topic_keywords = vec!["审批".into()];
        scope.require_all_keywords = group[1].as_bool().expect("all keywords");
        let rule = Rule::from_scope(source, scope, vec!["广告".into()]);
        for row in group[2].as_array().expect("scope cases") {
            let result = rule.admission(
                text(&row[0]),
                text(&row[1]),
                text(&row[2]),
                text(&row[3]),
                text(&row[4]),
            );
            let reason = match result.exclusion {
                Some(Exclusion::Source) => "SOURCE",
                Some(Exclusion::Kind) => "KIND",
                Some(Exclusion::ExcludedWord) => "EXCLUDED_WORD",
                Some(Exclusion::RequiredWord) => "REQUIRED_WORD",
                Some(Exclusion::Topic) => "TOPIC",
                None => "",
            };
            checks.check(
                &format!("{source} all={} {row}", group[1]),
                &json!([row[5], row[6]]),
                json!([reason, result.word]),
            );
        }
    }
    checks.finish();
}

#[test]
fn class_and_answer_identity_matrix() {
    const LIST: &str = "https://mooc.mooc.ucas.edu.cn/work/worklist?courseId=543&clazzId=7";
    let entries = rows(include_str!("links.json"));
    let keys: Vec<_> = entries
        .iter()
        .map(|row| text(&row[1]))
        .filter(|s| !s.is_empty())
        .collect();
    let known: BTreeSet<_> = keys.iter().map(|s| (*s).to_owned()).collect();
    let mut checks = Checks::default();
    for row in &entries {
        let url = text(&row[0]);
        let key = links::assignment_key(url).unwrap_or_default();
        checks.check(url, &row[1], json!(key));
        checks.check(
            url,
            &row[2],
            json!(links::assignment_course_target(url).unwrap_or_default()),
        );
        if let Some(expected) = row.get(3) {
            checks.check(url, expected, json!(links::assignment_list_for(&key, LIST)));
            checks.check(
                url,
                &row[4],
                json!(links::ambiguous_assignment(&key, &known, None)),
            );
            // Each cell records match strength, placeholder → issued answer,
            // and whether the variant is safe given all the other answers.
            let matrix = text(&row[5]);
            assert_eq!(matrix.len(), keys.len() * 3);
            for (i, peer) in keys.iter().enumerate() {
                let issued = links::issued_answer_of(&key, peer);
                let safe = links::unambiguous_variant(&key, peer, &known);
                let cell = format!(
                    "{}{}{}",
                    links::assignment_match(&key, peer),
                    if issued { 'Y' } else { '-' },
                    if safe { 'Y' } else { '-' }
                );
                checks.check(
                    &format!("{url} → {peer}"),
                    &json!(&matrix[i * 3..i * 3 + 3]),
                    json!(cell),
                );
            }
        }
    }
    checks.finish();
}

fn brief_view(work: &WorkBrief, title: &str) -> Value {
    let files = work
        .files()
        .iter()
        .map(|file| json!([file.name, file.metadata(), file.href, file.embed_id]))
        .collect::<Vec<_>>();
    let images = work
        .images()
        .iter()
        .map(|image| json!([image.href, image.caption]))
        .collect::<Vec<_>>();
    json!([
        work.has_assignment_content(title),
        work.display_overview(title),
        work.display_prompts(),
        work.excerpt(Section::Overview, title),
        work.excerpt(Section::Prompts, title),
        work.excerpt(Section::Attachments, title),
        files,
        images
    ])
}

#[test]
fn assignment_content_legacy_files_and_images() {
    let mut checks = Checks::default();
    for (i, row) in rows(include_str!("work.json")).iter().enumerate() {
        let work = WorkBrief {
            overview: text(&row[0]).to_owned(),
            prompts: text(&row[1]).to_owned(),
            attachments: text(&row[2]).to_owned(),
        };
        checks.check(
            &format!("assignment {i}"),
            &row[3],
            brief_view(&work, "第八次作业"),
        );
    }
    checks.finish();
}

#[cfg(windows)]
#[test]
fn release_order_and_windows_filenames() {
    use easyddl_updates::{newer, valid_version, Kind};
    let mut checks = Checks::default();
    for row in rows(include_str!("releases.json")) {
        let version = text(&row[0]);
        let mut actual = vec![
            json!(version),
            json!(valid_version(version)),
            json!(newer(version, "0.5.173")),
            json!(newer("0.6.0", version)),
        ];
        if valid_version(version) {
            for kind in [Kind::Portable, Kind::Setup, Kind::Notifications] {
                actual.push(json!(kind.file_name(version)));
            }
        }
        checks.check(version, &row, Value::Array(actual));
    }
    checks.finish();
}
