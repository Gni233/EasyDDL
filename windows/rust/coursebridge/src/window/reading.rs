use super::{Window, COURSE_SCRIPT};
use crate::{
    assignments::{AssignmentBatch, AssignmentRead, Preview},
    catalog::CourseView,
    links::Routes,
    navigation::timed,
    urls::{is_campus, is_official},
    wire::{encode, FRAME_LIMIT, PAGE_LIMIT, PREVIEW_LIMIT},
    DETAIL_SCRIPT,
};
use easyddl_browser::Browser;
use futures_channel::oneshot;
use serde_json::Value;
use std::{collections::BTreeSet, sync::LazyLock};

pub(super) const ASSIGNMENTS: &str =
    include_str!("../../../../../core/src/main/assets/chaoxing-assignments.js");
pub(super) static PREVIEW_SCRIPT: LazyLock<String> = LazyLock::new(|| {
    include_str!("../../../../../core/src/main/assets/chaoxing-work-previews.js")
        .replace("__EASYDDL_PREVIEW_DETAIL__", DETAIL_SCRIPT)
});

impl Window {
    pub(super) async fn read_course(
        &self,
        v: &Browser,
        action: &str,
    ) -> Result<Option<CourseView>, String> {
        if !self.study_page(v) {
            return Ok(None);
        }
        let source = v.source();
        let Some(id) = self.navigation.borrow().document() else {
            return Ok(None);
        };
        let script = COURSE_SCRIPT.replace("__EASYDDL_ACTION__", action);
        let results = v.evaluate(&script, action == "work").await?;
        // Opening the work tab can itself change the course page.
        if action != "work" && !self.current(v, id, &source) {
            return Ok(None);
        }
        Ok(results
            .iter()
            .find_map(|raw| CourseView::decode(raw, action)))
    }

    pub(super) async fn wait_course(
        &self,
        v: &Browser,
        action: &str,
    ) -> Result<Option<CourseView>, String> {
        for _ in 0..8 {
            if v.closed() || !is_official(&v.source(), false) {
                break;
            }
            if let Some(page) = self.read_course(v, action).await? {
                if page.state == "list" || page.state == "work" {
                    return Ok(Some(page));
                }
            }
            v.delay(850).await;
        }
        Ok(None)
    }

    async fn read_assignments(
        &self,
        v: &Browser,
        title: &str,
        wait_ready: bool,
        status_only: bool,
    ) -> Result<Option<AssignmentBatch>, String> {
        if !self.study_page(v) {
            return Ok(None);
        }
        let source = v.source();
        let Some(id) = self.navigation.borrow().document() else {
            return Ok(None);
        };
        let frames = v.frame_count();
        let results = v.evaluate(ASSIGNMENTS, false).await;
        if !self.current(v, id, &source) {
            return Ok(None);
        }
        let Some(mut reading) = AssignmentRead::parse(results?, title, wait_ready, status_only)?
        else {
            return Ok(None);
        };
        if frames > FRAME_LIMIT || v.frame_count() > FRAME_LIMIT {
            reading.batch.mark_incomplete();
        }
        let mut lists = Routes::new();
        for (url, references) in reading.observations {
            let observation = self.links.observe_list(v, &url).await;
            if !self.current(v, id, &source) {
                return Ok(None);
            }
            if let Some(observed) = observation {
                for reference in references {
                    lists.insert(reference, observed.clone());
                }
            }
        }
        if !lists.is_empty() || !reading.targets.is_empty() {
            let links = self.links.clone();
            v.blocking(move || links.save(reading.targets, lists))
                .await?;
        }
        Ok(self.current(v, id, &source).then_some(reading.batch))
    }

    async fn wait_assignments(
        &self,
        v: &Browser,
        title: &str,
        status_only: bool,
    ) -> Result<Option<AssignmentBatch>, String> {
        for _ in 0..8 {
            if v.closed() || !is_official(&v.source(), false) {
                break;
            }
            if let Some(batch) = self.read_assignments(v, title, true, status_only).await? {
                return Ok(Some(batch));
            }
            v.delay(850).await;
        }
        Ok(None)
    }

    pub(super) async fn read_series(
        &self,
        v: &Browser,
        title: &str,
        status_only: bool,
    ) -> Result<Option<AssignmentBatch>, String> {
        let mut batch = AssignmentBatch::default();
        let mut targets = BTreeSet::from([v.source()]);
        for index in 0..PAGE_LIMIT {
            let Some(page) = self.wait_assignments(v, title, status_only).await? else {
                batch.mark_incomplete();
                break;
            };
            if !batch.append(page) {
                break;
            }
            let Some(next) = batch.next.take() else { break };
            if index + 1 == PAGE_LIMIT
                || !targets.insert(next.clone())
                || !self.navigate(v, &next).await
            {
                batch.mark_incomplete();
                break;
            }
        }
        Ok((!batch.pages.is_empty()).then_some(batch))
    }

    pub(super) fn emit(
        &self,
        v: &Browser,
        batch: &AssignmentBatch,
        status_only: bool,
        scope: Option<&str>,
    ) {
        for line in batch.lines(v.frame_count(), status_only, scope) {
            self.send(v, &line);
            if v.closed() {
                break;
            }
        }
    }

    pub(super) async fn manual_scan(&self, v: &Browser) -> Result<(), String> {
        let source = v.source();
        if !self.study_page(v) || is_campus(&source) != self.request.campus {
            return Ok(());
        }
        let result = self.read_assignments(v, "", false, false).await?;
        if v.closed() || source != v.source() {
            return Ok(());
        }
        let Some(batch) = result else {
            v.status("未识别到作业列表。请打开一门课的「作业」页，加载完后再试。");
            return Ok(());
        };
        self.emit(v, &batch, false, None);
        self.preview_budget.set(PREVIEW_LIMIT);
        self.collect_previews(v, &batch).await;
        if !v.closed() {
            v.status("已将当前页面的扫描结果交给EasyDDL。可打开下一门课继续补扫。");
        }
        Ok(())
    }

    pub(super) async fn collect_previews(&self, v: &Browser, batch: &AssignmentBatch) {
        let budget = self.preview_budget.get();
        if budget == 0 || batch.previews.is_empty() || !self.study_page(v) {
            return;
        }
        let source = v.source();
        let Some(id) = self.navigation.borrow().document() else {
            return;
        };
        let serial = self.preview_serial.get().wrapping_add(1);
        self.preview_serial.set(serial);
        let (tx, rx) = oneshot::channel();
        self.preview_reply.replace(Some(tx));
        self.send(
            v,
            &format!(
                "CHAO_PREVIEW_SELECT\t{serial}\t{budget}\t{}",
                encode(&batch.previews)
            ),
        );
        let reply = timed(rx, v.delay(2_200)).await;
        self.preview_reply.take();
        let Some(Ok(allowed)) = reply else { return };
        if !self.current(v, id, &source) {
            return;
        }
        let requests = batch.approved(&allowed, budget);
        if requests.is_empty() {
            return;
        }
        self.preview_budget.set(budget - requests.len());
        self.poll_preview(v, id, &source, &requests).await;
    }

    async fn poll_preview(&self, v: &Browser, id: u64, source: &str, requests: &[Preview]) {
        let Ok(json) = serde_json::to_string(requests) else {
            return;
        };
        let script = PREVIEW_SCRIPT.replace("__EASYDDL_PREVIEW_REQUESTS__", &json);
        let references: Vec<_> = requests.iter().map(|request| &request.reference).collect();
        for poll in 0..24 {
            if !self.current(v, id, source) {
                return;
            }
            if poll == 0 {
                self.send(v, &format!("CHAO_PREVIEW_STARTED\t{}", encode(&references)));
            }
            let Some(Ok(answers)) = timed(v.evaluate(&script, true), v.delay(1_000)).await else {
                return;
            };
            if !self.current(v, id, source) {
                return;
            }
            let Some(value) = answers
                .first()
                .and_then(|s| serde_json::from_str::<Value>(s).ok())
            else {
                return;
            };
            if let Some(results) = value.get("results").and_then(Value::as_array) {
                let filtered: Vec<_> = results
                    .iter()
                    .filter(|row| {
                        row.get("reference")
                            .and_then(Value::as_str)
                            .is_some_and(|r| {
                                references.iter().any(|expected| expected.as_str() == r)
                            })
                            && row.get("work").is_some_and(Value::is_object)
                    })
                    .take(requests.len())
                    .collect();
                self.send(v, &format!("CHAO_PREVIEW_RESULT\t{}", encode(&filtered)));
                return;
            }
            v.delay(350).await;
        }
    }
}
