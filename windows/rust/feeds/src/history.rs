//! Resume announcement pagination only when the leading page, layout, filters,
//! and intake scope still match the saved cursor.
use crate::{
    html::{list, Document},
    key,
    net::{same_site, source_url, Session},
    reader::Entry,
    time::Zone,
};
use chrono::Months;
use easyddl_ingest::link_key;
use std::collections::HashSet;
use url::Url;

const MAX_PAGES: usize = 8;
const PAGES_PER_REFRESH: usize = 3;

#[derive(Clone, Debug)]
pub(crate) struct Progress {
    scope: String,
    head: String,
    seen: Vec<String>,
    next: String,
    pages: usize,
    stop: &'static str,
    issue: String,
}

pub(crate) struct Next {
    pub url: Option<Url>,
    pub uncertain: bool,
}

impl Next {
    fn stop(&self) -> &'static str {
        if self.uncertain {
            "UNVERIFIED"
        } else {
            "END"
        }
    }
}

pub(crate) fn digest(value: &str) -> bool {
    value.len() == 43
        && value
            .bytes()
            .all(|v| v.is_ascii_alphanumeric() || matches!(v, b'-' | b'_'))
}

impl Progress {
    pub fn encode(&self) -> String {
        format!(
            "{}\n{}\n{}\n{}\n{}\n{}\n{}",
            self.scope,
            self.head,
            self.seen.join(","),
            self.next,
            self.pages,
            self.stop,
            self.issue
        )
    }
    pub fn decode(raw: &str) -> Option<Self> {
        let mut parts = raw.splitn(7, '\n');
        let scope = parts.next()?;
        let head = parts.next()?;
        let seen = parts
            .next()?
            .split(',')
            .take(MAX_PAGES * 2 + 1)
            .map(str::to_owned)
            .collect::<Vec<_>>();
        let next = parts.next()?;
        let pages = parts.next()?.parse().ok()?;
        let stop = match parts.next()? {
            "MORE" => "MORE",
            "END" => "END",
            "AGE" => "AGE",
            "LIMIT" => "LIMIT",
            "UNVERIFIED" => "UNVERIFIED",
            _ => return None,
        };
        let issue = parts.next()?;
        if !(1..=MAX_PAGES).contains(&pages)
            || !digest(scope)
            || !digest(head)
            || pages * 2 != seen.len()
            || !seen.iter().all(|v| digest(v))
            || issue.encode_utf16().count() > 240
            || if stop == "MORE" {
                source_url(next).is_err()
            } else {
                !next.is_empty()
            }
        {
            return None;
        }
        Some(Self {
            scope: scope.into(),
            head: head.into(),
            seen,
            next: next.into(),
            pages,
            stop,
            issue: issue.into(),
        })
    }
    pub fn description(&self) -> String {
        let details = match self.stop {
            "MORE" if self.issue.is_empty() => "将继续补查".into(),
            "MORE" => format!("下次重试 · {}", self.issue),
            "END" if self.pages == 1 => "已核对当前页".into(),
            "END" => "已到可识别末页".into(),
            "AGE" => "已到作业四个月边界".into(),
            "LIMIT" => format!("已达 {MAX_PAGES} 页补查上限"),
            _ if self.issue.is_empty() => "后续页待核对".into(),
            _ => self.issue.clone(),
        };
        format!("已核对 {} 页 · {details}", self.pages)
    }
    pub fn partial(&self) -> bool {
        matches!(self.stop, "MORE" | "LIMIT" | "UNVERIFIED")
    }
}

fn filters(address: &Url) -> Vec<&str> {
    let mut values = address
        .query()
        .unwrap_or_default()
        .split('&')
        .filter(|s| {
            !s.is_empty()
                && *s != "type=0"
                && !re!(r"(?i)^(?:page|p|pageno|pageindex|pagenum|page_number|offset|start)$")
                    .is_match(s.split('=').next().unwrap_or_default())
        })
        .collect::<Vec<_>>();
    values.sort_unstable();
    values
}

pub(crate) fn same_list(first: &Url, target: &Url) -> bool {
    if first.origin() != target.origin() || filters(first) != filters(target) {
        return false;
    }
    let (a, b) = (first.path(), target.path());
    if a == b {
        return true;
    }
    let static_page = re!(r"(?i)^(.*?)(?:[_-]?[0-9]+)?(\.s?html?)$");
    if let (Some(a), Some(b)) = (static_page.captures(a), static_page.captures(b)) {
        if a[1] == b[1] && a[2].eq_ignore_ascii_case(&b[2]) {
            return true;
        }
    }
    let dir = re!(r"(?i)^(.*?/)(?:page/[0-9]+/?|)$");
    matches!((dir.captures(a),dir.captures(b)),(Some(a),Some(b)) if a[1]==b[1])
}

fn page_key(url: &Url) -> String {
    let canonical = link_key(url.as_str()).unwrap_or_else(|| url.origin().ascii_serialization());
    key(&format!("url:{canonical}"))
}

fn content_key(rows: &[Entry]) -> String {
    let mut ids = rows.iter().map(Entry::reference).collect::<Vec<_>>();
    ids.sort_unstable();
    key(&format!("list:{}", ids.join("\n")))
}

pub(crate) fn homework_cutoff(now: i64) -> i64 {
    Zone::System
        .day(now)
        .and_then(|day| day.checked_sub_months(Months::new(4)))
        .and_then(|day| day.and_hms_opt(0, 0, 0))
        .and_then(|day| Zone::System.millis(day))
        .unwrap_or(i64::MIN)
}

pub(crate) struct Walk<'a> {
    pub source: &'a str,
    pub first: &'a Document,
    pub shape: &'a str,
    pub scope: &'a str,
    pub homework_only: bool,
    pub previous: Option<&'a Progress>,
    pub now: i64,
    pub identity: Option<&'a Url>,
}

impl Walk<'_> {
    pub fn run(&self, session: &mut Session<'_>, entries: &mut Vec<Entry>) -> Progress {
        let first = &self.first.page;
        let next = list::next(self.first, first);
        let first_key = page_key(first);
        let content = content_key(entries);
        let head = key(&format!(
            "{}\n{first_key}\n{content}\nNext[url={}, uncertain={}]",
            self.shape,
            next.url.as_ref().map(Url::as_str).unwrap_or("null"),
            next.uncertain
        ));
        let mut progress = Progress {
            scope: self.scope.into(),
            head,
            seen: vec![first_key, content],
            next: String::new(),
            pages: 1,
            stop: next.stop(),
            issue: String::new(),
        };
        let mut cursor = next.url;
        if let Some(old) = self
            .previous
            .filter(|v| v.scope == self.scope && v.head == progress.head)
        {
            if old.stop != "MORE" {
                return old.clone();
            }
            if let Some(saved) =
                same_site(first, first, &old.next).filter(|url| same_list(first, url))
            {
                progress.seen.clone_from(&old.seen);
                progress.pages = old.pages;
                cursor = Some(saved);
            }
        }
        let recent = homework_cutoff(self.now);
        let old_homework = |rows: &[Entry]| {
            self.homework_only && rows.iter().all(|e| e.input.evidence.time < recent)
        };
        if old_homework(entries) {
            cursor = None;
            progress.stop = "AGE";
        }
        let mut seen: HashSet<String> = entries.iter().map(|e| e.raw_key().to_owned()).collect();
        for _ in 1..PAGES_PER_REFRESH {
            let Some(target) = cursor.take() else { break };
            if progress.seen.contains(&page_key(&target)) {
                progress.stop = "UNVERIFIED";
                progress.issue = "下一页入口重复".into();
                break;
            }
            if progress.pages >= MAX_PAGES {
                progress.stop = "LIMIT";
                break;
            }
            let page = session
                .follow(&target, |url| same_list(first, url))
                .map_err(|e| e.message)
                .and_then(|p| {
                    if p.reply.looks_html() {
                        Document::read(&p)
                    } else {
                        Err("后续页未返回公告网页。".into())
                    }
                });
            let page = match page {
                Ok(p) => p,
                Err(problem) => {
                    progress.issue = problem;
                    cursor = Some(target);
                    break;
                }
            };
            let rows = list::read(
                &page,
                self.source,
                first,
                Some(self.shape),
                self.now,
                self.identity,
                false,
            )
            .entries;
            if rows.is_empty() {
                progress.issue = "后续页的公告结构待核对。".into();
                cursor = Some(target);
                break;
            }
            let page_hash = page_key(&page.page);
            let list_hash = content_key(&rows);
            if progress.seen.contains(&page_hash) || progress.seen.contains(&list_hash) {
                progress.stop = "UNVERIFIED";
                progress.issue = "后续页重复显示已核对的内容".into();
                break;
            }
            progress.seen.extend([page_hash, list_hash]);
            progress.pages += 1;
            let next = list::next(&page, first);
            progress.stop = next.stop();
            cursor = next.url;
            if cursor.is_some() && progress.pages >= MAX_PAGES {
                cursor = None;
                progress.stop = "LIMIT"
            } else if old_homework(&rows) {
                cursor = None;
                progress.stop = "AGE"
            }
            entries.extend(
                rows.into_iter()
                    .filter(|e| seen.insert(e.raw_key().to_owned())),
            );
        }
        if let Some(url) = cursor {
            progress.stop = "MORE";
            progress.next = url.to_string();
        }
        progress
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn allows_only_same_list_with_unchanged_section_filters() {
        let base = Url::parse("https://example.org/news/index.htm?section=all").unwrap();
        for raw in [
            "?page=2&section=all",
            "index_2.htm?section=all",
            "?section=all&type=0&start=20",
        ] {
            assert!(same_list(&base, &base.join(raw).unwrap()), "{raw}")
        }
        for raw in [
            "?section=other&page=2",
            "?page=2",
            "/other/index.htm?section=all",
            "https://other.example.org/news/index.htm?section=all",
        ] {
            assert!(!same_list(&base, &base.join(raw).unwrap()), "{raw}")
        }
        let dir = Url::parse("https://example.org/news/").unwrap();
        assert!(same_list(&dir, &dir.join("page/2/").unwrap()));
    }
    #[test]
    fn progress_codec_is_fail_closed() {
        let progress = Progress {
            scope: key("scope"),
            head: key("head"),
            seen: vec![key("a"), key("b")],
            next: "https://public.example.org/news?page=2".into(),
            pages: 1,
            stop: "MORE",
            issue: String::new(),
        };
        let raw = progress.encode();
        assert_eq!(Progress::decode(&raw).unwrap().encode(), raw);
        for invalid in [
            raw.replace("MORE", "END"),
            raw.replace("MORE", "OTHER"),
            raw.replace("public.example.org", "127.0.0.1"),
            raw.replace("\n1\n", "\n9\n"),
        ] {
            assert!(Progress::decode(&invalid).is_none())
        }
    }
}
