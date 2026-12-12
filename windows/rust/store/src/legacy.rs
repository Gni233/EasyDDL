//! Compatibility with DesktopInbox, ChatHistory and older split settings files.
use crate::Fields;
use easyddl_domain::Evidence;
use sha2::{Digest, Sha256};
use std::fs;
use std::path::Path;
use unicode_normalization::UnicodeNormalization;

const DEFAULTS: &[(&str, &str)] = &[
    ("rule.sources", "QQ,WECHAT,CHAOXING,IMPORT"),
    ("rule.kinds", "HOMEWORK,EVENT,REFERENCE,OTHER,SCHEDULE"),
    ("rule.hours", "24"),
    ("rule.change", "true"),
    ("rule.keywords", ""),
    ("rule.requireAllKeywords", "false"),
    ("rule.excludedKeywords", ""),
    ("rule.topicKeywords", ""),
    ("rule.sourceScopes", ""),
    ("rule.chatGroups", ""),
    ("rule.chatAdditions", ""),
    ("rule.webScopes", ""),
    ("rule.verifiedWebsites", ""),
    ("rule.websiteNames", ""),
    ("rule.courseProviders", ""),
    ("rule.currentQqCourses", "false"),
    ("rule.itemRules", r#"{"rules":[]}"#),
    ("application.bindings", ""),
    ("application.names", ""),
    ("feeds", "0"),
    ("pendingWebsites", ""),
];

/// Keep the legacy files in place for a downgrade. Explicit empty fields in
/// the inbox represent user choices and take precedence over older files.
pub(crate) fn apply_defaults(dir: &Path, fields: &mut Fields) {
    if !fields.contains_key("application.bindings") {
        import(
            dir,
            fields,
            "application.bindings",
            "application-notifications.json",
            u64::MAX,
        );
        import(
            dir,
            fields,
            "application.names",
            "application-notice-names.json",
            u64::MAX,
        );
    }
    import(dir, fields, "rule.itemRules", "item-rules.json", 16_000);
    import(
        dir,
        fields,
        "homework.patterns",
        "homework-patterns.json",
        32_000,
    );
    for &(key, value) in DEFAULTS {
        fields
            .entry(key.to_owned())
            .or_insert_with(|| value.to_owned());
    }
}

fn import(dir: &Path, fields: &mut Fields, key: &str, name: &str, max: u64) {
    if fields.contains_key(key) {
        return;
    }
    let path = dir.join(name);
    if fs::symlink_metadata(&path).is_ok_and(|m| m.is_file() && m.len() <= max) {
        if let Ok(raw) = fs::read_to_string(path) {
            fields.insert(key.to_owned(), raw);
        }
    }
}

pub(crate) fn digest(data: &[u8]) -> String {
    format!("{:x}", Sha256::digest(data))
}

/// Java Character.isWhitespace and the default Java regex \s have different
/// definitions. They must stay distinct in the persisted chat hashes.
fn java_space(c: char) -> bool {
    matches!(c, '\x1c'..='\x1f')
        || (c.is_whitespace() && !matches!(c, '\u{85}' | '\u{a0}' | '\u{2007}' | '\u{202f}'))
}

fn regex_space(c: char) -> bool {
    matches!(c, ' ' | '\t'..='\r')
}

fn compact(text: &str) -> String {
    text.chars().filter(|&c| !regex_space(c)).collect()
}

fn group_key(channel: &str, origin: &str) -> String {
    let normalized: String = origin
        .nfkc()
        .collect::<String>()
        .to_lowercase()
        .chars()
        .filter(|&c| !c.is_whitespace() && !matches!(c, '\x1c'..='\x1f'))
        .collect();
    digest(format!("agenda-group\n{channel}\n{normalized}").as_bytes())
}

/// Older histories had neither an approximation flag nor a source receipt.
/// Only recognize a group if the saved content hash confirms its origin.
pub(crate) fn restore_chat(evidence: &mut Evidence) {
    let protocol = match evidence.channel.as_str() {
        "QQ" => "qq-history",
        "WECHAT" => "wechat-copy",
        _ => return,
    };
    if evidence.approximate || evidence.key.len() != 64 {
        return;
    }
    let origin = compact(&evidence.origin);
    let time = evidence.time;
    let legacy_body = compact(&evidence.body);
    let matches_old = |name: &str| {
        digest(format!("live:{name}:{origin}\n{time}\n{legacy_body}").as_bytes()) == evidence.key
    };
    if evidence.channel == "WECHAT" && matches_old("wechat-history") {
        evidence.approximate = true;
        return;
    }
    if !evidence.provenance.is_empty() || evidence.origin.trim_matches(java_space).is_empty() {
        return;
    }
    let body = evidence
        .body
        .trim_matches(java_space)
        .split(regex_space)
        .filter(|word| !word.is_empty())
        .collect::<Vec<_>>()
        .join(" ");
    let current = format!("live:{protocol}:2:{origin}\n{time}\n{body}");
    if matches_old(protocol) || digest(current.as_bytes()) == evidence.key {
        evidence.provenance = group_key(&evidence.channel, &evidence.origin);
    }
}

#[cfg(test)]
mod tests {
    //! Synthetic fixtures emitted by Java ChatHistory and AgendaSource on JDK 21.
    use easyddl_domain::Evidence;

    // Java applies NFKC to a group name, ASCII regex whitespace to evidence hashes,
    // and Character.isWhitespace to strip the newer body. NBSP is deliberate.
    fn legacy_evidence() -> Vec<Evidence> {
        let keys = [
            (
                "QQ",
                "54edbbe54713401e8594bd2e6a72fce2152f2e60fd090297a52d7b8be6ea34fc",
            ),
            (
                "QQ",
                "e8dbfff81c842efa073ea7ad942723a563faa0412a8ab06be3ccab0612c2a68b",
            ),
            (
                "WECHAT",
                "4696899d1452ca67fdbab723c920676616facc9425a9d3b602c52f102b9315a2",
            ),
            (
                "WECHAT",
                "7ca4f3ec67d3b49beb0e90663b71733de4a148357a869e68ba4b0d256a8afe44",
            ),
        ];
        keys.into_iter()
            .enumerate()
            .map(|(i, (channel, key))| Evidence {
                channel: channel.into(),
                origin: "ＱＱ １２班　　　作业\u{a0}群".into(),
                body: "　离散数学 \t \n   作业 \u{a0} ABC🚀　".into(),
                time: 1797069600001 + i as i64,
                key: key.into(),
                ..Evidence::default()
            })
            .collect()
    }

    #[test]
    fn restored_receipts_match_java_for_both_protocols_and_old_approximate_history() {
        const QQ: &str = "403497ef8b99e2d3751cedad6ef87a0fcba2a36ea2436699edfd19982061d58a";
        const WECHAT: &str = "deaa208bcc58c55d9f9cd045bf0c3787d30b65f236210e4d32cba94e29063669";
        let mut entries = legacy_evidence();
        for evidence in &mut entries {
            super::restore_chat(evidence);
        }
        assert_eq!(entries[0].provenance, QQ);
        assert_eq!(entries[1].provenance, QQ);
        assert_eq!(entries[2].provenance, WECHAT);
        assert_eq!(entries[3].provenance, "");
        assert!(entries[3].approximate);
        assert!(entries[..3].iter().all(|e| !e.approximate));
        let mut changed = legacy_evidence();
        changed[0].body.push('!');
        changed[1].provenance = "existing".into();
        changed[2].approximate = true;
        changed[3].time += 1;
        let original = changed.clone();
        for evidence in &mut changed {
            super::restore_chat(evidence);
        }
        assert_eq!(changed, original);
    }
}
