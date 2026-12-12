use super::Window;
use crate::{
    catalog::{Catalog, Course, CourseView},
    urls::{is_campus, is_official, session_page, UCAS_COURSES},
    wire::{self, Goal, COURSE_LIMIT, FRAME_LIMIT, PAGE_LIMIT, PREVIEW_LIMIT},
};
use easyddl_browser::Browser;
use std::collections::BTreeSet;

impl Window {
    fn pause(&self, v: &Browser) -> bool {
        if v.closed() {
            return true;
        }
        if self.navigation.borrow().document().is_none() {
            return false;
        }
        let source = v.source();
        if self.study_ready.get() && is_official(&source, false) {
            return false;
        }
        let login = is_official(&source, true);
        if self.background.get() {
            self.finish(
                v,
                if login {
                    wire::LOGIN
                } else {
                    wire::NAVIGATION_ERROR
                },
            );
        } else if login {
            self.after_login.set(true);
            self.attempts.set(0);
            v.status("课程平台需要登录。完成登录后继续同步。");
        }
        true
    }

    fn retry_catalog(&self, v: &Browser, waiting_for_term: bool) {
        let attempts = self.attempts.get().saturating_add(1);
        self.attempts.set(attempts);
        if attempts < 8 {
            if waiting_for_term {
                v.status("正在按学校的学期筛选课程…");
            }
            self.pending.set(if waiting_for_term { 2 } else { 1 });
        } else {
            self.after_login.set(false);
            v.status(if waiting_for_term {
                "学校的学期筛选未加载。可刷新课程列表后重试。"
            } else {
                "未确认课程列表。再次同步时可重试。"
            });
            self.finish(v, wire::CATALOG_UNKNOWN);
        }
    }

    pub(super) async fn discover(&self, v: &Browser) -> Result<(), String> {
        // A cached catalog can still be visible behind a sign-in form. The
        // normal list reader must honor the same guard as the session probe.
        let source = v.source();
        if self.request.campus && session_page(&source) {
            let Some(id) = self.navigation.borrow().document() else {
                return Ok(());
            };
            let form = v
                .eval(r#"document.querySelector('input[type="password"]') !== null"#)
                .await;
            if !self.current(v, id, &source) {
                return Ok(());
            }
            if form? == "true" {
                self.authenticated.set(false);
                // Some QR sign-in forms disappear in place. Keep checking
                // without emitting the same login event on every timer tick.
                self.pending.set(2);
                if !self.waiting_for_login.replace(true) {
                    v.status("请在当前官方页面登录。");
                    self.finish(v, wire::LOGIN);
                }
                return Ok(());
            }
            self.waiting_for_login.set(false);
        }
        let first = self.read_course(v, "list").await?;
        if self.pause(v) {
            return Ok(());
        }
        let Some(first) = first else {
            self.retry_catalog(v, false);
            return Ok(());
        };
        if first.state == "portal" {
            if v.navigate(UCAS_COURSES).is_err() {
                self.finish(v, wire::NAVIGATION_ERROR);
            }
            return Ok(());
        }
        if first.state == "term-wait" {
            self.retry_catalog(v, true);
            return Ok(());
        }
        self.after_login.set(false);
        self.preview_budget.set(PREVIEW_LIMIT);
        let request = &self.request;
        if is_campus(&v.source()) != request.campus {
            v.status("当前页面与选定平台不一致。请从EasyDDL重新打开课程平台。");
            self.finish(v, wire::CATALOG_UNKNOWN);
            return Ok(());
        }
        self.authenticated.set(true);
        self.handoff(v);
        self.remember_session(v).await;
        if self.pause(v) {
            return Ok(());
        }
        self.send(v, wire::SCANNING);

        let mut catalog = self.read_catalog(v, first, "list", None).await?;
        if self.pause(v) {
            return Ok(());
        }
        if request.campus && catalog.verified() {
            if let Some(line) = catalog.catalog_line() {
                self.send(v, &line);
            } else {
                catalog.partial = true;
            }
        }
        let verified = catalog.verified();
        if request.goal == Goal::Catalog {
            v.status(if verified {
                "已检查本学期课程目录。"
            } else {
                "本学期课程目录待核对。"
            });
            let total = catalog.courses.len();
            self.finish(
                v,
                &wire::report(
                    request.provider(),
                    &catalog.term,
                    if verified { total } else { 0 },
                    total,
                    !verified,
                    &[],
                ),
            );
            return Ok(());
        }
        if request.goal == Goal::Review {
            catalog.filter_for_review(&request.tracked, verified);
        }

        let missing = catalog.missing(&request.tracked);
        if request.campus && !missing.is_empty() && catalog.courses.len() < COURSE_LIMIT {
            v.status("正在查找已有作业所属课程…");
            if self.navigate(v, UCAS_COURSES).await {
                if let Some(all) = self.wait_course(v, "review-all").await? {
                    let older = self
                        .read_catalog(v, all, "review-all", Some(&missing))
                        .await?;
                    catalog.supplement(older);
                }
            }
        }
        if self.pause(v) {
            return Ok(());
        }
        catalog.partial |= !catalog.missing(&request.tracked).is_empty();
        if catalog.courses.is_empty() {
            v.status(if catalog.partial {
                "已有课程暂未查到，稍后重试。"
            } else {
                "当前课程平台显示暂无课程。"
            });
            self.finish(
                v,
                &wire::report(
                    request.provider(),
                    &catalog.term,
                    0,
                    0,
                    catalog.partial || !catalog.empty,
                    &[],
                ),
            );
            return Ok(());
        }
        let key = catalog.checkpoint_key(request, verified);
        catalog.sort_for_deadlines(&request.priority);
        self.scan_courses(v, catalog, key.as_deref()).await
    }

    async fn read_catalog(
        &self,
        v: &Browser,
        first: CourseView,
        action: &str,
        only: Option<&BTreeSet<String>>,
    ) -> Result<Catalog, String> {
        let mut catalog = Catalog::new(&first);
        let mut page = first;
        let mut seen = BTreeSet::from([v.source()]);
        for index in 0..PAGE_LIMIT {
            let next = std::mem::take(&mut page.next);
            catalog.absorb(page, only);
            if next.trim().is_empty() {
                return Ok(catalog);
            }
            if index + 1 == PAGE_LIMIT
                || catalog.courses.len() >= COURSE_LIMIT
                || !seen.insert(next.clone())
                || !self.navigate(v, &next).await
            {
                break;
            }
            let Some(loaded) = self.wait_course(v, action).await? else {
                break;
            };
            page = loaded;
        }
        catalog.partial = true;
        Ok(catalog)
    }

    async fn open_work_tab(&self, v: &Browser, course: &Course) -> Result<bool, String> {
        if !self.navigate(v, &course.url).await || self.pause(v) {
            return Ok(false);
        }
        let Some(tab) = self.wait_course(v, "work").await? else {
            return Ok(false);
        };
        Ok(tab.next.trim().is_empty() || self.navigate(v, &tab.next).await)
    }

    async fn scan_courses(
        &self,
        v: &Browser,
        catalog: Catalog,
        checkpoint: Option<&str>,
    ) -> Result<(), String> {
        let request = &self.request;
        let total = catalog.courses.len();
        let mut scanned = 0;
        let mut failures = Vec::new();
        let mut partial = catalog.partial;
        for (index, course) in catalog.courses.iter().enumerate() {
            if v.closed() {
                return Ok(());
            }
            if request.can_resume(checkpoint, &course.key) {
                scanned += 1;
                continue;
            }
            v.status(&format!("正在同步课程作业 · {} / {total}", index + 1));
            if !self.open_work_tab(v, course).await? {
                if self.pause(v) {
                    return Ok(());
                }
                failures.push(course.title.clone());
                continue;
            }
            let review = request.goal == Goal::Review || course.supplemental;
            let pages = self.read_series(v, &course.title, review).await?;
            if self.pause(v) {
                return Ok(());
            }
            let Some(pages) = pages else {
                failures.push(course.title.clone());
                continue;
            };
            scanned += 1;
            self.emit(v, &pages, review, course.scope.as_deref());
            if !review {
                self.collect_previews(v, &pages).await;
            }
            if v.closed() {
                return Ok(());
            }
            if pages.partial || v.frame_count() > FRAME_LIMIT {
                partial = true;
                failures.push(course.title.clone());
            } else if let Some(key) = checkpoint {
                self.send(
                    v,
                    &format!("CHAO_COURSE\t{}\t{key}\t{}", request.provider(), course.key),
                );
            }
        }
        if v.closed() || self.after_login.get() {
            return Ok(());
        }
        self.remember_session(v).await;
        if v.closed() {
            return Ok(());
        }
        let mut summary = "课程同步".to_owned();
        if !catalog.term.trim().is_empty() {
            summary.push_str(" · ");
            summary.push_str(&catalog.term);
        }
        summary.push_str(&format!(" · 已检查 {scanned} / {total} 门"));
        if !failures.is_empty() {
            summary.push_str(&format!(" · {} 门未能确认", failures.len()));
        }
        if partial {
            summary.push_str(" · 课程列表可能仍有未覆盖内容");
        }
        v.status(&summary);
        self.finish(
            v,
            &wire::report(
                request.provider(),
                &catalog.term,
                scanned,
                total,
                partial || !failures.is_empty() || total == 0,
                &failures,
            ),
        );
        Ok(())
    }
}
