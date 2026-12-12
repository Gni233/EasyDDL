use crate::{key, reader::Entry};
use easyddl_domain::Inbox;
use easyddl_ingest::{link_key, receipts};
use easyddl_rules::{website_key, Rule, WebsiteName, KINDS};
use std::collections::BTreeMap;

#[derive(Clone)]
pub(crate) struct Selection {
    pub rule: Rule,
    pub name: Option<WebsiteName>,
    pub calendar: bool,
    pub verified: bool,
    pub key: String,
    pub schedule_key: String,
    followed: BTreeMap<(String, String), i64>,
}

impl Selection {
    pub fn for_feed(rule: &Rule, address: &str) -> Self {
        let effective = rule.for_web(address);
        let calendar = rule.calendar_feed(address);
        let kinds = KINDS
            .iter()
            .copied()
            .filter(|name| effective.kinds.contains(*name))
            .collect::<Vec<_>>()
            .join(", ");
        let mut text = format!("[{kinds}]\n{}", effective.keywords.join("\n"));
        if effective.require_all_keywords {
            text.push_str("\n同时包含")
        }
        if !effective.excluded_keywords.is_empty() {
            text.push_str("\n排除\n");
            text.push_str(&effective.excluded_keywords.join("\n"))
        }
        if !effective.topic_keywords.is_empty() {
            text.push_str("\n主题\n");
            text.push_str(&effective.topic_keywords.join("\n"))
        }
        if calendar {
            text.push_str("\n日历")
        }
        let scope_key = key(&text);
        let verified = rule.verified_websites.contains(address);
        let name = rule.website_names.get(address).cloned();
        let encoded_name = name
            .as_ref()
            .map(|n| {
                format!(
                    "WebsiteName[publisher={}, section={}, discoveryAddress={}]",
                    n.publisher, n.section, n.discovery_address
                )
            })
            .unwrap_or_else(|| "null".to_owned());
        let schedule_key = key(&format!("{scope_key}\n{verified}\n{encoded_name}"));
        Self {
            rule: effective,
            name,
            calendar,
            verified,
            key: scope_key,
            schedule_key,
            followed: BTreeMap::new(),
        }
    }
    pub fn has(&self, kind: &str) -> bool {
        self.rule.kinds.contains(kind)
    }
    pub fn checks_detail(&self, kind: &str) -> bool {
        matches!(kind, "EVENT" | "REFERENCE" | "HOMEWORK") && self.has(kind)
    }
    pub fn topics(&self) -> bool {
        self.has("OTHER") && !self.rule.topic_keywords.is_empty()
    }
    pub fn schedules(&self) -> bool {
        !self.calendar && self.has("SCHEDULE")
    }
    pub fn supports_detail(&self, kind: &str) -> bool {
        self.checks_detail(kind) || self.topics() && kind != "HOMEWORK"
    }
    pub fn collect_topics(&mut self, inbox: &Inbox, address: &str) {
        if !self.topics() {
            return;
        }
        let source = website_key(address);
        for item in inbox
            .items
            .iter()
            .filter(|item| !item.sample && item.kind == "OTHER")
        {
            let Some((reference, _)) = item.general.split_once('\t').filter(|(v, _)| !v.is_empty())
            else {
                continue;
            };
            let Some(page) = link_key(&item.link) else {
                continue;
            };
            let proof = item.evidence.iter().any(|e| {
                e.channel == "WEB"
                    && !e.approximate
                    && e.origin.ends_with(" · 公告正文")
                    && receipts(&e.provenance, e.time).contains_key(&source)
                    && self.rule.accepts("IMPORT", "OTHER", &e.origin, &e.body, "")
                    && link_key(&e.link).as_ref() == Some(&page)
            });
            if proof {
                self.followed
                    .entry((reference.into(), page))
                    .and_modify(|old| {
                        if *old != item.id {
                            *old = -1
                        }
                    })
                    .or_insert(item.id);
            }
        }
        self.followed.retain(|_, id| *id > 0);
    }
    pub fn follows(&self, entry: &Entry) -> Option<i64> {
        if self.followed.is_empty() || entry.reference().is_empty() {
            return None;
        }
        self.followed
            .get(&(entry.reference().to_owned(), entry.page_key()?))
            .copied()
    }
}
