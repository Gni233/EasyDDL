//! Local follow-up checks survive restart. A submit click is written before
//! the editor receives its acknowledgement. It is never a success receipt.
use crate::checks::{plausible, Receipt, Status};
use crate::links::{assignment_key, assignment_match, issued_answer_of, valid_hash, Provider};
use crate::state::{cutoff, RETRY};
use easyddl_actions::{remembered_item, ItemRef};
use easyddl_domain::{Fields, Inbox, Item};
use easyddl_store::{read_properties, write_properties};
use std::collections::BTreeMap;
use std::path::Path;

const FILE: &str = "course-return-checks.properties";
const NOTICE_FILE: &str = "course-notice-checks.properties";
const GRACE: i64 = 20_000;
const EXPIRY: i64 = 30 * 60_000;
const SAVE_FAILED: &str = "待核对作业暂时无法保存。";

#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct Request {
    pub work: ItemRef,
    pub key: String,
    pub at: i64,
    pub earliest: i64,
    pub retry: bool,
    pub submitted_only: bool,
}

impl Request {
    fn decode(key: &str, value: &str) -> Option<Self> {
        if !plausible(key) {
            return None;
        }
        let mut lines = value.split('\n');
        let mut entry = lines.next()?.split('\t');
        let id = entry.next()?.parse().ok()?;
        let evidence = entry.next()?;
        let at = entry.next()?.parse().ok()?;
        let earliest = lines.next()?.parse().ok()?;
        if id <= 0 || at <= 0 || earliest < at || !valid_hash(evidence) || entry.count() > 1 {
            return None;
        }
        let (retry, submitted_only) = match lines.next() {
            None => (true, false),
            Some("submission") => (true, true),
            Some("once") => (false, false),
            _ => return None,
        };
        if lines.next().is_some() {
            return None;
        }
        Some(Self {
            work: ItemRef {
                id,
                key: evidence.into(),
            },
            key: key.into(),
            at,
            earliest,
            retry,
            submitted_only,
        })
    }
    fn encode(&self) -> String {
        let kind = if self.submitted_only {
            "\nsubmission"
        } else if self.retry {
            ""
        } else {
            "\nonce"
        };
        format!(
            "{}\t{}\t{}\n{}{kind}",
            self.work.id, self.work.key, self.at, self.earliest
        )
    }
    pub fn accepts(&self, receipt: Receipt) -> bool {
        receipt.checked_at >= self.at
            && (!self.submitted_only || receipt.status == Status::Submitted)
    }
    fn past_window(&self, now: i64) -> bool {
        self.submitted_only && now.saturating_sub(self.at) >= EXPIRY
    }
    pub fn expired(&self, now: i64) -> bool {
        self.past_window(now) && self.earliest > self.at.saturating_add(GRACE)
    }
    pub fn item<'a>(&self, inbox: &'a Inbox) -> Option<&'a Item> {
        let item = remembered_item(inbox, &self.work)?;
        if item.sample || item.kind != "HOMEWORK" || easyddl_actions::source_closed(item) {
            return None;
        }
        let key = assignment_key(&item.link)?;
        let score = assignment_match(&self.key, &key);
        if score == 0 || self.submitted_only && score != 2 && !issued_answer_of(&self.key, &key) {
            return None;
        }
        Some(item)
    }
}

#[derive(Debug, Default)]
pub(crate) struct Queue(BTreeMap<String, Request>);

impl Queue {
    pub fn read(root: &Path) -> Result<Self, String> {
        let map = read_properties(&root.join(FILE)).map_err(|_| "待核对作业暂时无法读取。")?;
        Ok(Self(
            map.into_iter()
                .filter_map(|(k, v)| Request::decode(&k, &v).map(|r| (k, r)))
                .collect(),
        ))
    }
    pub fn ordered(&self) -> Vec<Request> {
        let mut requests: Vec<_> = self.0.values().cloned().collect();
        requests.sort_by_key(|r| r.earliest);
        requests
    }
    pub fn current(&self, request: &Request) -> bool {
        self.0.get(&request.key) == Some(request)
    }
    pub fn add(
        &mut self,
        root: &Path,
        work: ItemRef,
        key: &str,
        now: i64,
        retry: bool,
        submitted_only: bool,
    ) -> Result<(), String> {
        if now <= 0 || !plausible(key) || work.id <= 0 || !valid_hash(&work.key) {
            return Err("无法确认要核对的作业。".into());
        }
        let mut entries = self.0.clone();
        let mut keep_retry = retry;
        if submitted_only {
            if entries
                .get(key)
                .is_some_and(|r| r.submitted_only && r.at >= now)
            {
                return Ok(());
            }
            entries.retain(|_, r| {
                r.submitted_only || r.work != work || !issued_answer_of(&r.key, key)
            });
            keep_retry = true;
        } else {
            if entries.values().any(|r| {
                r.submitted_only
                    && !r.expired(now)
                    && (r.key == key || r.work == work && issued_answer_of(key, &r.key))
            }) {
                return Ok(());
            }
            keep_retry |= entries
                .values()
                .any(|r| r.retry && assignment_match(key, &r.key) > 0);
            entries.retain(|_, r| {
                assignment_match(key, &r.key) == 0 || r.submitted_only && !r.expired(now)
            });
        }
        let earliest = if submitted_only {
            now.saturating_add(GRACE)
        } else {
            now
        };
        entries.insert(
            key.into(),
            Request {
                work,
                key: key.into(),
                at: now,
                earliest,
                retry: keep_retry,
                submitted_only,
            },
        );
        self.save(root, entries)
    }
    pub fn finish(
        &mut self,
        root: &Path,
        request: &Request,
        received: bool,
        now: i64,
    ) -> Result<(), String> {
        if !self.current(request) {
            return Ok(());
        }
        let mut entries = self.0.clone();
        if received || !request.retry || request.past_window(now) {
            entries.remove(&request.key);
        } else if let Some(next) = entries.get_mut(&request.key) {
            next.earliest = now.saturating_add(RETRY);
        }
        self.save(root, entries)
    }
    fn save(&mut self, root: &Path, entries: BTreeMap<String, Request>) -> Result<(), String> {
        let values = entries
            .iter()
            .map(|(key, request)| (key.clone(), request.encode()))
            .collect();
        write_properties(&root.join(FILE), &values).map_err(|_| SAVE_FAILED)?;
        self.0 = entries;
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum NoticeStatus {
    NoUniqueMatch,
    Incomplete,
    StatusUnconfirmed,
}

impl NoticeStatus {
    fn name(self) -> &'static str {
        match self {
            Self::NoUniqueMatch => "NO_UNIQUE_MATCH",
            Self::Incomplete => "INCOMPLETE",
            Self::StatusUnconfirmed => "STATUS_UNCONFIRMED",
        }
    }
    fn parse(value: &str) -> Option<Self> {
        match value {
            "NO_UNIQUE_MATCH" => Some(Self::NoUniqueMatch),
            "INCOMPLETE" => Some(Self::Incomplete),
            "STATUS_UNCONFIRMED" => Some(Self::StatusUnconfirmed),
            _ => None,
        }
    }
    pub fn description(self, provider: Provider, at: i64) -> String {
        let label = provider.label();
        let date = crate::state::date(at);
        match self {
            Self::NoUniqueMatch => {
                format!("{label}已核对该班作业，暂无法唯一对应。\n核对时间 · {date}")
            }
            Self::Incomplete => format!("上次未能完整核对{label}的该班作业。\n尝试时间 · {date}"),
            Self::StatusUnconfirmed => {
                format!("{label}有可能对应的作业，平台状态仍待确认。\n核对时间 · {date}")
            }
        }
    }
}

fn notices(root: &Path, now: i64) -> Result<BTreeMap<String, (NoticeStatus, i64)>, String> {
    let since = cutoff(now);
    let data =
        read_properties(&root.join(NOTICE_FILE)).map_err(|_| "群作业核对记录暂时无法读取。")?;
    Ok(data
        .into_iter()
        .filter_map(|(key, value)| {
            let (status, at) = value.split_once('\t')?;
            let status = NoticeStatus::parse(status)?;
            let at = at.parse().ok()?;
            (valid_hash(&key) && at > 0 && at >= since && at <= now).then_some((key, (status, at)))
        })
        .collect())
}

pub(crate) fn notice_check(root: &Path, key: &str, now: i64) -> Option<(NoticeStatus, i64)> {
    notices(root, now).ok()?.get(key).copied()
}

pub(crate) fn record_notices(
    root: &Path,
    updates: BTreeMap<String, NoticeStatus>,
    now: i64,
) -> Result<(), String> {
    if updates.is_empty() {
        return Ok(());
    }
    let mut recorded = notices(root, now)?;
    for (key, status) in updates {
        if valid_hash(&key) {
            recorded.insert(key, (status, now));
        }
    }
    let mut entries: Vec<_> = recorded.into_iter().collect();
    entries.sort_by_key(|(_, (_, at))| std::cmp::Reverse(*at));
    let data: Fields = entries
        .into_iter()
        .take(512)
        .map(|(key, (status, at))| (key, format!("{}\t{at}", status.name())))
        .collect();
    write_properties(&root.join(NOTICE_FILE), &data)
        .map_err(|_| "群作业核对记录暂时无法保存。".into())
}
