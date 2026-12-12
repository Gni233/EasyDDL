//! Stable identities are hashes of narrowly matched actions. Neither the
//! source text nor the address used to identify an action is sent to peers.
use crate::{model::action_kind, web, wire::id};
use easyddl_action_links::{link_key, signup_key, signup_links, urls};
use easyddl_course_links::assignment_key;
use easyddl_dates::deadline;
use easyddl_domain::{Evidence, Inbox, Item};
use easyddl_rules::{normalize, Rule};
use md5::{Digest, Md5};
use std::collections::BTreeMap;
use url::Url;
use uuid::Uuid;

pub(crate) const RESTORED: &str = "live:sync:";
pub(crate) fn restored(id: Uuid) -> String {
    format!("{RESTORED}{id}")
}
pub(crate) fn sync_only(item: &Item) -> bool {
    item.identity.starts_with(RESTORED) && item.evidence.is_empty()
}

fn name_id(name: String) -> Uuid {
    // java.util.UUID.nameUUIDFromBytes hashes only the bytes passed to it.
    // The workspace is included as a canonical string, not a UUID namespace.
    let mut bytes: [u8; 16] = Md5::digest(name.as_bytes()).into();
    bytes[6] = (bytes[6] & 0x0f) | 0x30;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    Uuid::from_bytes(bytes)
}
pub(crate) fn assignment_id(workspace: Uuid, key: &str) -> Uuid {
    name_id(format!("{workspace}\nassignment\n{key}"))
}
pub(crate) fn action_id(workspace: Uuid, key: &str) -> Uuid {
    if key.starts_with("EVENT\narticle\n") {
        Uuid::new_v5(&workspace, key.as_bytes())
    } else {
        name_id(format!("{workspace}\naction\n{key}"))
    }
}

pub fn restored_assignment(workspace: &str, assignment_key: &str) -> Option<String> {
    if assignment_key.is_empty() {
        return None;
    }
    Some(restored(assignment_id(id(workspace).ok()?, assignment_key)))
}
pub fn restored_action(
    workspace: &str,
    kind: &str,
    body: &str,
    link: &str,
    observed_at: i64,
    public_origin: &str,
    inspected_article: bool,
) -> Option<String> {
    let key = action_key(
        kind,
        body,
        link,
        observed_at,
        public_origin,
        inspected_article,
    )?;
    Some(restored(action_id(id(workspace).ok()?, &key)))
}

/// Immutable lookup for one intake batch. Keeps the workspace and verified
/// publication origins without borrowing the mutable inbox or its journal.
pub struct IdentityContext {
    workspace: Uuid,
    origins: BTreeMap<String, String>,
}
impl IdentityContext {
    pub fn from_inbox(inbox: &Inbox) -> Option<Self> {
        let workspace = crate::bound_workspace(inbox)?;
        let origins = Rule::try_from_inbox(inbox)
            .and_then(|rule| web::capture(inbox, &rule))
            .map(|web| web.origins)
            .unwrap_or_default();
        Some(Self { workspace, origins })
    }

    pub fn restored_identity_for(&self, kind: &str, evidence: &Evidence) -> Option<String> {
        if evidence.approximate || evidence.time <= 0 {
            return None;
        }
        if kind == "HOMEWORK" {
            return Some(restored(assignment_id(
                self.workspace,
                &assignment_key(&evidence.link)?,
            )));
        }
        let key = action_key(
            kind,
            &evidence.body,
            &evidence.link,
            evidence.time,
            origin(&self.origins, evidence),
            inspected(evidence),
        )?;
        Some(restored(action_id(self.workspace, &key)))
    }
}

/// For a single original. Capture loops should reuse an IdentityContext.
pub fn restored_identity_for(inbox: &Inbox, kind: &str, evidence: &Evidence) -> Option<String> {
    IdentityContext::from_inbox(inbox)?.restored_identity_for(kind, evidence)
}

fn origin<'a>(origins: &'a BTreeMap<String, String>, evidence: &Evidence) -> &'a str {
    if evidence.channel != "WEB" {
        return "";
    }
    let mut found = "";
    for line in evidence.provenance.lines() {
        let (key, time) = line
            .split_once(':')
            .map_or((line, None), |(k, t)| (k, Some(t)));
        if time.is_some_and(|v| v.parse::<i64>().is_err()) {
            continue;
        }
        if let Some(o) = origins.get(key) {
            if !found.is_empty() && found != o {
                return "";
            }
            found = o;
        }
    }
    found
}
fn inspected(e: &Evidence) -> bool {
    e.channel == "WEB" && e.origin.ends_with(" · 公告正文")
}

pub(crate) fn confirmed_action(item: &Item, origins: &BTreeMap<String, String>) -> Option<String> {
    if !action_kind(&item.kind) {
        return None;
    }
    let address = link_key(&item.link)?;
    let mut confirmed = None;
    for e in item.evidence.iter().filter(|e| !e.approximate) {
        if item.kind != "EVENT" && link_key(&e.link).as_ref() != Some(&address) {
            continue;
        }
        let Some(key) = action_key(
            &item.kind,
            &e.body,
            &item.link,
            e.time,
            origin(origins, e),
            inspected(e),
        ) else {
            continue;
        };
        if confirmed.as_ref().is_some_and(|old| old != &key) {
            return None;
        }
        confirmed = Some(key);
    }
    confirmed
}

pub(crate) fn prefix_units(text: &str, limit: usize) -> &str {
    let mut units = 0;
    for (index, c) in text.char_indices() {
        units += c.len_utf16();
        if units > limit {
            return &text[..index];
        }
    }
    text
}

fn title(body: &str) -> String {
    let plain = urls().replace_all(body, "");
    let plain = pattern!(r"^\s*【[^】]+】\s*").replace(&plain, "");
    let first = plain
        .trim()
        .split(['\r', '\n', '，', ',', '。', '；', ';'])
        .next()
        .unwrap_or_default()
        .trim();
    if first.is_empty() {
        return "分享的链接".into();
    }
    if first.encode_utf16().count() > 72 {
        format!("{}…", prefix_units(first, 71))
    } else {
        first.to_string()
    }
}
fn distinctive(name: &str) -> bool {
    pattern!(r"[\p{L}\p{N}]").find_iter(name).take(5).count() == 5
}
fn signup_prefix() -> &'static regex::Regex {
    pattern!(r"^(?:【(?:报名|报名通知|活动报名)】|(?:报名通知|开始报名|活动报名)\s*:)\s*")
}
fn signup_title(headline: &str) -> Option<String> {
    let title = normalize(headline);
    let title = signup_prefix().replace(&title, "");
    if title.contains('?') {
        return None;
    }
    let title =
        pattern!(r"[\s:!。]*(?:的?报名(?:通知|公告|已?开始|已?开放)?|开始报名|开放报名)[\s:!。]*$")
            .replace(&title, "");
    let title = title.trim();
    let generic = pattern!(
        r"^(?:本次|本场|此次|今日|今天|明天)?(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课|项目|活动通知)$"
    );
    if title.encode_utf16().count() > 120 || !distinctive(title) || generic.is_match(title) {
        return None;
    }
    Some(title.into())
}
fn headline(body: &str) -> Option<(&str, &str)> {
    for (i, c) in body.char_indices() {
        let remainder = &body[i + c.len_utf8()..];
        if matches!(
            c,
            '\r' | '\n' | '\u{000b}' | '\u{000c}' | '\u{0085}' | '\u{2028}' | '\u{2029}'
        ) || matches!(c, '，' | ',' | '。' | '；' | ';' | '！' | '!')
            && pattern!(r"^(?:报名|登记|注册|申报|申请)(?:截止|截至|时间|期限)")
                .is_match(remainder.trim_start())
        {
            return Some((&body[..i], remainder.trim_start()));
        }
    }
    None
}

fn uncertain() -> &'static regex::Regex {
    pattern!(r"暂定|待定|预计|拟于|以.{0,10}(?:另行通知|为准)|示例")
}
fn question(text: &str) -> bool {
    pattern!(
        r"请问|我想问|问一下|有人知道|是否(?:已经|还可以|能)?报名|还能报名吗|怎么报名|如何取消报名"
    )
    .is_match(text)
}
fn opening_notice(text: &str) -> bool {
    let closed = pattern!(
        r"恢复报名|重新开放报名|重新开始报名|报名重新开放|取消(?:本次|此次|本场)(?:活动|讲座|比赛|会议|论坛)"
    );
    let cancel = pattern!(
        r"(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)(?:已|已经|现已|确认|决定|将)?取消"
    );
    let except = pattern!(r"^(?:方式|规则|条件|报名|按钮|说明|申请|权限|吗)");
    !question(text)
        && !closed.is_match(text)
        && cancel
            .find_iter(text)
            .all(|m| except.is_match(&text[m.end()..]))
}
fn status_changed(line: &str, next: Option<&String>) -> bool {
    if line.contains('?') || uncertain().is_match(line) || question(line) {
        return false;
    }
    // A question about cancellations, or instructions for cancelling a place,
    // cannot be interpreted as a change of status of the entire occurrence.
    let updated = pattern!(
        r"^(?:(?:更新|最新通知|重要通知|活动变更)[:：]\s*)?(?:(?:本次|本场|此次)(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)(?:已|已经|现已|将|决定)?取消(?:举办|举行)?|(?:(?:本次|本场|此次)(?:活动|讲座|讲堂|研讨会|工作坊|比赛|会议|论坛|公开课)\s*)?(?:恢复报名|重新开放报名|报名(?:已|现已)?(?:重新开放|恢复)))(?:$|[，。；！,!;\s])"
    );
    let pending = pattern!(
        r"^(?:(?:更新|最新通知|重要通知|活动变更)[:：]\s*)?(?:原(?:定)?(?:的)?)?(?:报名|登记)(?:(?:的)?截止(?:时间|日期|时刻)?)?(?:已|现已|因故)?(?:延期|推迟|延后|取消|作废|失效)\s*[，,。；;\n]+\s*(?:新的?|具体(?:的)?)?(?:(?:报名|登记)?截止(?:时间|日期|时刻)?|时间|日期)(?:将|会)?(?:另行(?:通知|公布)|待(?:公布|通知))(?:$|[。！!])"
    );
    updated.is_match(line)
        || pending.is_match(line)
        || next.is_some_and(|next| pending.is_match(&format!("{line}\n{next}")))
}

fn signup_deadline(body: &str, observed: i64) -> Option<i64> {
    let lines = pattern!(r"[\n\r\x0b\x0c\u{85}\u{2028}\u{2029}]+")
        .split(body)
        .map(normalize)
        .collect::<Vec<_>>();
    if lines
        .iter()
        .enumerate()
        .any(|(i, line)| status_changed(line, lines.get(i + 1)))
    {
        return None;
    }
    let mut result = None;
    let mut carry = false;
    for s in lines
        .iter()
        .flat_map(|line| line.split(['。', '；', ';', '，', ',']))
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let previous = pattern!(
            r"^(?:原定的?|原来的?|原|旧的?|之前的?|此前的?)(?:报名|登记|注册|申报|申请)(?:时间|截止|截至|期限)"
        );
        if previous.is_match(s) {
            carry = false;
            continue;
        }
        let marker=pattern!(r"^(?:(?:[一二三四五六七八九十0-9]+[.、)]|\([一二三四五六七八九十0-9]+\))\s*)?(?:新(?:的)?|调整后的)?(?:报名|登记|注册|申报|申请)(?:时间|截止(?:时间|日期|日)?|截至|期限)").find(s);
        let carried = carry;
        let heading = marker.map_or("", |m| m.as_str());
        let suffix = s[heading.len()..].trim();
        carry = marker.is_some() && suffix.trim_matches([':', '：', ' ']).is_empty();
        if carry
            || marker.is_some()
                && (suffix.starts_with('后')
                    || suffix.starts_with("之后")
                    || suffix.starts_with("以后"))
        {
            continue;
        }
        let bound = pattern!(r"截止(?:时间|日期)?|截至|最晚|之前|以前|前|之内")
            .find_iter(s)
            .any(|m| {
                let rest = &s[m.end()..];
                if m.as_str() == "前" {
                    !rest.starts_with(['往', '期'])
                } else {
                    !rest.starts_with('后')
                        && !rest.starts_with("以后")
                        && !rest.starts_with("之后")
                }
            });
        if !(heading.contains("截止")
            || heading.contains("截至")
            || bound
                && (marker.is_some()
                    || carried
                    || pattern!(r"报名|报名表|登记|注册|申报|申请").is_match(s)))
        {
            continue;
        }
        if uncertain().is_match(s)
            || !pattern!(
                r"(?:[0-9]{4}\s*[年/.\-]\s*)?[0-9]{1,2}\s*[月/.\-]\s*[0-9]{1,2}(?:[日号]|[^0-9]|$)"
            )
            .is_match(s)
        {
            return None;
        }
        let time = deadline(s, observed)?;
        if time < observed || result.is_some_and(|old| old != time) {
            return None;
        }
        result = Some(time);
    }
    result
}
fn signup(body: &str, link: &str, observed: i64) -> Option<(String, i64)> {
    let form = signup_key(link)?;
    let forms = signup_links(body);
    if forms.len() != 1 || signup_key(&forms[0]).as_deref() != Some(&form) {
        return None;
    }
    let (mut label, mut original) = headline(body.trim())?;
    if signup_prefix().replace(&normalize(label), "").is_empty() {
        (label, original) = headline(original)?;
    }
    if !opening_notice(&signup_prefix().replace(&normalize(label), "")) {
        return None;
    }
    Some((signup_title(label)?, signup_deadline(original, observed)?))
}

fn schedule(body: &str, observed: i64) -> Option<(String, i64)> {
    let subject = pattern!(
        r"会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试"
    );
    let generic = pattern!(
        r"^(?:本次|近期|下次|本周|每周)?(?:会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试|活动|日程)(?:通知|安排)?$"
    );
    let timing = urls().replace_all(body, " ");
    let name = pattern!(r"^【([^】]{4,72})】")
        .captures(body.trim_start())
        .and_then(|c| c.get(1))
        .map(|m| m.as_str())
        .filter(|s| subject.is_match(s) && !generic.is_match(s))
        .map(str::to_owned)
        .unwrap_or_else(|| title(&timing));
    let name = normalize(&name);
    let other = pattern!(r"原定|改期|调整|推迟|提前|延期|取消|报名|截止|截至|签到");
    if !subject.is_match(&name)
        || other.is_match(&name)
        || pattern!(r"请问|是否|能否|要不要|可以吗|有空吗|暂定|待定|建议|如果|可能|[?？]")
            .is_match(&timing)
    {
        return None;
    }
    let mut result = None;
    let start = pattern!(
        r"^(?:(?:会议|例会|周会|组会|讨论会|交流会|研讨会|分享会|报告会|答辩|讲座|工作坊|开会|面试|活动)的?)?(?:(?:开始|召开|举办|举行)(?:时间|时刻)?|时间)[:\s]+(.+)$"
    );
    for line in normalize(&timing).split(['\n', '\r', ',', '，', '。', '；', ';']) {
        let Some(value) = start
            .captures(line.trim())
            .and_then(|c| c.get(1))
            .map(|m| m.as_str())
        else {
            continue;
        };
        if other.is_match(value) {
            continue;
        }
        let mut first = value.split(['至', '到', '~', '—', '–']).next()?;
        if let Some(m) = pattern!(r":[0-9]{2}-[0-9]").find(first) {
            first = &first[..m.start() + 3];
        }
        if !pattern!(r"(?:^|[^0-9])[0-9]{4}[-./年][0-9]{1,2}[-./月][0-9]{1,2}(?:$|[^0-9])")
            .is_match(first)
        {
            return None;
        }
        let begins = deadline(first, observed)?;
        if result.is_some_and(|v| v != begins) {
            return None;
        }
        result = Some(begins);
    }
    let name = pattern!(r"[^\p{L}\p{N}]").replace_all(&name, "");
    let name = name.strip_prefix("关于").unwrap_or(&name);
    let name = pattern!(r"(?:的通知|通知|安排)$").replace(name, "");
    if name.encode_utf16().count() < 4 || generic.is_match(&name) {
        return None;
    }
    Some((name.into_owned(), result?))
}

fn action_key(
    kind: &str,
    body: &str,
    link: &str,
    observed: i64,
    public_origin: &str,
    inspected: bool,
) -> Option<String> {
    if !action_kind(kind) || observed <= 0 || body.encode_utf16().count() > 12_000 {
        return None;
    }
    let address = link_key(link)?;
    let page = Url::parse(&address).ok()?;
    let official = !public_origin.is_empty()
        && page.origin().ascii_serialization() == public_origin
        && page.fragment().is_none()
        && page.query().is_none();
    match kind {
        "EVENT" => {
            if let Some((name, time)) = signup(body, link, observed) {
                return Some(format!("EVENT\n{address}\n{name}\n{time}"));
            }
            if !official || !inspected {
                return None;
            }
            let mut lines = pattern!(r"\r\n|[\n\r\x0b\x0c\u{85}\u{2028}\u{2029}]").splitn(body, 3);
            let name = signup_title(lines.next()?)?;
            if link_key(lines.next()?)? != address || lines.next().is_none() {
                return None;
            }
            Some(format!("EVENT\narticle\n{address}\n{name}"))
        }
        "SCHEDULE" if official => {
            let (name, begins) = schedule(body, observed)?;
            Some(format!("SCHEDULE\n{address}\n{name}\n{begins}"))
        }
        "REFERENCE"
            if official
                || pattern!(
                    r"(?i)^.+\.(?:pdf|docx?|pptx?|xlsx?|od[stp]|zip|rar|7z|epub|txt|md|csv)$"
                )
                .is_match(page.path()) =>
        {
            let name = normalize(&title(body));
            if name.ends_with('…') || !distinctive(&name) || name == "分享的链接" {
                return None;
            }
            Some(format!("REFERENCE\n{address}\n{name}"))
        }
        _ => None,
    }
}
