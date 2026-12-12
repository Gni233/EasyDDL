//! The list script returns both public work identities and signed navigation
//! URLs. Split them before serializing any CHAO_PAGE line.
use crate::{
    is_official,
    links::Routes,
    wire::{encode, FRAME_LIMIT, PREVIEW_LIMIT},
    work::public_preview,
};
use serde::Serialize;
use serde_json::Value;
use std::collections::BTreeSet;

const OFFER_LIMIT: usize = 300;
// Includes JSON punctuation. Base64 plus the command prefix must fit in the
// receiving client's 410,000-byte preview selection line.
const OFFER_BYTES: usize = 307_000;

#[derive(Serialize, Clone)]
pub(crate) struct Preview {
    pub reference: String,
    pub url: String,
}

#[derive(Default)]
pub(crate) struct AssignmentBatch {
    pub pages: Vec<Value>,
    pub previews: Vec<Preview>,
    offer_bytes: usize,
    pub partial: bool,
    pub missing_pages: bool,
    pub next: Option<String>,
}

impl AssignmentBatch {
    fn offer(&mut self, preview: Preview) {
        let current = self
            .previews
            .iter()
            .position(|p| p.reference == preview.reference);
        if current.is_none() && self.previews.len() >= OFFER_LIMIT {
            return;
        }
        let size = |item: &Preview| serde_json::to_vec(item).map_or(OFFER_BYTES, |v| v.len() + 1);
        let prior = current.map_or(0, |index| size(&self.previews[index]));
        let bytes = self.offer_bytes - prior + size(&preview);
        if bytes + 2 > OFFER_BYTES {
            return;
        }
        self.offer_bytes = bytes;
        if let Some(index) = current {
            self.previews[index] = preview;
        } else {
            self.previews.push(preview);
        }
    }

    pub(crate) fn mark_incomplete(&mut self) {
        self.partial = true;
        self.missing_pages = true;
    }

    pub(crate) fn append(&mut self, page: Self) -> bool {
        // One top-level document plus the first 24 eligible frames.
        if self.pages.len() + page.pages.len() > FRAME_LIMIT + 1 {
            self.mark_incomplete();
            return false;
        }
        self.pages.extend(page.pages);
        for preview in page.previews {
            self.offer(preview);
        }
        self.partial |= page.partial;
        self.missing_pages |= page.missing_pages;
        self.next = page.next;
        true
    }

    pub(crate) fn lines(
        &self,
        frames: usize,
        status_only: bool,
        scope: Option<&str>,
    ) -> impl Iterator<Item = String> + '_ {
        let missing = self.missing_pages || frames > FRAME_LIMIT;
        let partial = self.partial || missing;
        let done = format!(
            "CHAO_DONE\t{}\t{}\t{}\t{}",
            u8::from(partial),
            u8::from(missing),
            if status_only { "review" } else { "intake" },
            scope.unwrap_or_default()
        );
        self.pages
            .iter()
            .map(|page| format!("CHAO_PAGE\t{}", encode(page)))
            .chain(std::iter::once(done))
    }

    pub(crate) fn approved(&self, reply: &[String], budget: usize) -> Vec<Preview> {
        let mut seen = BTreeSet::new();
        reply
            .iter()
            .filter(|reference| seen.insert(reference.as_str()))
            .filter_map(|reference| self.previews.iter().find(|p| &p.reference == reference))
            .take(budget.min(PREVIEW_LIMIT))
            .cloned()
            .collect()
    }
}

#[derive(Default)]
pub(crate) struct AssignmentRead {
    pub batch: AssignmentBatch,
    pub targets: Routes,
    pub observations: Vec<(String, Vec<String>)>,
}

impl AssignmentRead {
    pub(crate) fn parse(
        results: Vec<String>,
        course: &str,
        wait_ready: bool,
        status_only: bool,
    ) -> Result<Option<Self>, String> {
        let mut reading = Self::default();
        let mut next_pages = BTreeSet::new();
        const INVALID: &str = "无法识别作业列表。";
        for result in results {
            let mut value: Value = serde_json::from_str(&result).map_err(|_| INVALID)?;
            let page = value.as_object_mut().ok_or(INVALID)?;
            let inspected = page
                .get("inspected")
                .and_then(Value::as_u64)
                .ok_or(INVALID)?;
            let empty = page.get("empty").and_then(Value::as_bool).ok_or(INVALID)?;
            if wait_ready && inspected == 0 && !empty {
                continue;
            }
            if let Some(Value::String(next)) = page.remove("next") {
                if is_official(&next, false) {
                    next_pages.insert(next);
                    if wait_ready {
                        page.insert("more".into(), Value::Bool(false));
                    }
                }
            }
            page.remove("previous");
            let more = page.get("more").and_then(Value::as_bool).ok_or(INVALID)?;
            let skipped = page.get("skipped").and_then(Value::as_u64).ok_or(INVALID)?;
            reading.batch.partial |= more || skipped > 0;
            reading.batch.missing_pages |= more;
            if !course.trim().is_empty()
                && page
                    .get("course")
                    .and_then(Value::as_str)
                    .is_none_or(|s| s.trim().is_empty())
            {
                page.insert("course".into(), Value::String(course.to_owned()));
            }
            let list = page.remove("listUrl");
            let mut references = Vec::new();
            for kind in ["rows", "closedRows"] {
                let rows = page
                    .get_mut(kind)
                    .and_then(Value::as_array_mut)
                    .ok_or(INVALID)?;
                for row in rows {
                    let fields = row.as_object_mut().ok_or(INVALID)?;
                    let preview = fields.remove("previewUrl");
                    let launch = fields.remove("launchUrl");
                    let Some(reference) = fields
                        .get("url")
                        .and_then(Value::as_str)
                        .filter(|s| !s.trim().is_empty())
                    else {
                        continue;
                    };
                    if let Some(Value::String(url)) = preview {
                        if !status_only
                            && is_official(&url, false)
                            && public_preview(reference, &url)
                        {
                            reading.batch.offer(Preview {
                                reference: reference.to_owned(),
                                url,
                            });
                        }
                    }
                    references.push(reference.to_owned());
                    if let Some(Value::String(url)) = launch {
                        reading.targets.insert(reference.to_owned(), url);
                    }
                }
            }
            if let Some(Value::String(url)) = list {
                if inspected > 0 && !references.is_empty() {
                    reading.observations.push((url, references));
                }
            }
            reading.batch.pages.push(value);
        }
        if next_pages.len() == 1 {
            reading.batch.next = next_pages.pop_first();
        } else if !next_pages.is_empty() {
            reading.batch.mark_incomplete();
        }
        Ok((!reading.batch.pages.is_empty()).then_some(reading))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::{engine::general_purpose::STANDARD, Engine};
    use serde_json::json;

    const REF: &str = "https://mooc.ucas.edu.cn/work/task?courseId=C&classId=A&workId=W";
    const LIST: &str = "https://mooc.ucas.edu.cn/work/list?courseId=C&classId=A";

    fn page() -> Value {
        json!({
            "course":"", "page":LIST, "listUrl":format!("{LIST}&token=private-list"),
            "inspected":2, "empty":false, "more":true, "skipped":0,
            "next":format!("{LIST}&page=2"), "previous":format!("{LIST}&page=0"),
            "rows":[{"url":REF, "title":"作业一", "launchUrl":format!("{REF}&sig=private-work"),
                     "previewUrl":REF.replace("/task", "/detail")}],
            "closedRows":[{"url":REF.replace("workId=W","workId=X"),
                     "launchUrl":format!("{}&sig=private-closed",REF.replace("workId=W","workId=X"))}],
            "unresolvedPending":false,
        })
    }

    #[test]
    fn private_routes_are_split_from_the_payload_before_emission() {
        let read = AssignmentRead::parse(vec![page().to_string()], "高等数学", true, false)
            .unwrap()
            .unwrap();
        assert_eq!(read.targets.len(), 2);
        assert_eq!(read.observations.len(), 1);
        assert_eq!(read.observations[0].1.len(), 2);
        assert_eq!(read.batch.previews.len(), 1);
        assert_eq!(read.batch.next, Some(format!("{LIST}&page=2")));
        let lines: Vec<_> = read.batch.lines(2, false, Some("C/A")).collect();
        assert_eq!(lines.len(), 2);
        let bytes = STANDARD
            .decode(lines[0].strip_prefix("CHAO_PAGE\t").unwrap())
            .unwrap();
        let raw = String::from_utf8(bytes).unwrap();
        for private in [
            "launchUrl",
            "previewUrl",
            "listUrl",
            "next",
            "previous",
            "private-",
        ] {
            assert!(!raw.contains(private));
        }
        let payload: Value = serde_json::from_str(&raw).unwrap();
        assert_eq!(payload["course"], "高等数学");
        assert_eq!(payload["more"], false);
        assert_eq!(lines[1], "CHAO_DONE\t0\t0\tintake\tC/A");
        assert_eq!(
            read.batch.lines(25, true, None).nth(1).unwrap(),
            "CHAO_DONE\t1\t1\treview\t"
        );
    }

    #[test]
    fn manual_rechecks_and_review_scans_never_claim_unvisited_pages() {
        let read = AssignmentRead::parse(vec![page().to_string()], "", false, true)
            .unwrap()
            .unwrap();
        assert!(read.batch.partial && read.batch.missing_pages);
        assert!(read.batch.previews.is_empty());
        let mut next = page();
        next["next"] = json!(format!("{LIST}&page=3"));
        let read =
            AssignmentRead::parse(vec![page().to_string(), next.to_string()], "", true, false)
                .unwrap()
                .unwrap();
        assert!(read.batch.next.is_none());
        assert!(read.batch.missing_pages);
        let mut loading = page();
        loading["inspected"] = json!(0);
        assert!(
            AssignmentRead::parse(vec![loading.to_string()], "", true, false)
                .unwrap()
                .is_none()
        );
        loading["empty"] = json!(true);
        assert!(
            AssignmentRead::parse(vec![loading.to_string()], "", true, false)
                .unwrap()
                .is_some()
        );
    }

    #[test]
    fn skipped_rows_do_not_count_as_missing_pages() {
        let mut data = page();
        data["skipped"] = json!(1);
        let read = AssignmentRead::parse(vec![data.to_string()], "", true, false)
            .unwrap()
            .unwrap();
        assert!(read.batch.partial);
        assert!(!read.batch.missing_pages);
        assert_eq!(
            read.batch.lines(24, true, Some("C/A")).nth(1).unwrap(),
            "CHAO_DONE\t1\t0\treview\tC/A"
        );
    }

    #[test]
    fn long_preview_urls_stay_within_the_parent_reader_limit() {
        let mut batch = AssignmentBatch::default();
        for n in 0..300 {
            batch.offer(Preview {
                reference: format!("{}-{n}", "R".repeat(850)),
                url: "U".repeat(1000),
            });
        }
        assert!(batch.previews.len() < 300);
        assert!(!batch.previews.is_empty());
        assert!(encode(&batch.previews).len() + 64 < 410_000);
    }

    #[test]
    fn preview_requests_are_bounded_deduplicated_and_offer_bound() {
        let mut batch = AssignmentBatch::default();
        for id in 0..302 {
            batch.offer(Preview {
                reference: id.to_string(),
                url: id.to_string(),
            });
        }
        let allowed = ["301", "1", "1", "unknown", "8", "9", "10"].map(str::to_owned);
        let approved = batch.approved(&allowed, 10);
        assert_eq!(
            approved.iter().map(|p| &p.reference).collect::<Vec<_>>(),
            ["1", "8", "9"]
        );
        assert_eq!(batch.approved(&allowed, 1).len(), 1);
        assert!(batch.approved(&allowed, 0).is_empty());
        assert_eq!(batch.previews.len(), 300);
    }

    #[test]
    fn oversized_series_and_invalid_previews_cannot_produce_complete_coverage() {
        let mut input = page();
        input["rows"][0]["previewUrl"] = json!(REF.replace("workId=W", "workId=other"));
        let read = AssignmentRead::parse(vec![input.to_string()], "", true, false)
            .unwrap()
            .unwrap();
        assert!(read.batch.previews.is_empty());
        let mut batch = AssignmentBatch {
            pages: vec![json!({}); 25],
            ..AssignmentBatch::default()
        };
        assert!(!batch.append(read.batch));
        assert_eq!(batch.pages.len(), 25);
        assert!(batch.partial && batch.missing_pages);
    }
}
