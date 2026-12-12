//! A hidden, read-only detail probe. The host rejects popups, downloads,
//! permissions, non-GET/HEAD requests and resources outside provider domains.
use crate::{
    is_provider, parse_receipt_page, receipt_document, wire, work::same_summary_work, WorkLinks,
    DETAIL_SCRIPT,
};
use easyddl_browser::{open, Browser, Event, Handler, Navigation, Options};
use serde_json::{json, Value};
use std::{
    cell::{Cell, RefCell},
    io::{self, Write},
    path::Path,
    rc::Rc,
};

fn diagnostic(message: &str) {
    let _ = writeln!(io::stderr().lock(), "{message}");
}

pub(crate) fn read(profile: &Path, reference: &str) -> i32 {
    if receipt_document(reference).is_none() {
        diagnostic("作业入口无法识别。");
        return 0;
    }
    let mut options = Options::new(profile);
    options.size = (900, 660);
    options.visible = false;
    options.read_only = true;
    options.locked = true;
    options.dialogs = false;
    options.timeout_ms = 12_000;
    let reader = Summary {
        links: WorkLinks::for_profile(profile),
        reference: Rc::new(RefCell::new(reference.to_owned())),
        navigation: Rc::new(Cell::new(None)),
    };
    if open(options, reader).is_err() {
        diagnostic("无法初始化作业详情阅读器。");
    }
    // The parent treats an empty payload as unavailable, including timeout.
    0
}

#[derive(Clone)]
struct Summary {
    links: WorkLinks,
    reference: Rc<RefCell<String>>,
    navigation: Rc<Cell<Option<u64>>>,
}

impl Summary {
    fn current(&self, v: &Browser, id: u64, source: &str) -> bool {
        !v.closed() && self.navigation.get() == Some(id) && v.source() == source
    }

    async fn start(&self, v: Browser) {
        let reference = self.reference.borrow().clone();
        let Some(target) = self.links.resolve(&v, &reference).await else {
            diagnostic("作业入口需要刷新。");
            v.close(0);
            return;
        };
        self.reference.replace(target.reference);
        if v.navigate(&target.address).is_err() {
            diagnostic("无法打开作业详情。");
            v.close(0);
        }
    }

    async fn extract(&self, v: Browser, id: u64) {
        let source = v.source();
        if !self.current(&v, id, &source) {
            return;
        }
        let Some(page) = receipt_document(&source)
            .filter(|_| same_summary_work(&self.reference.borrow(), &source))
        else {
            v.close(0);
            return;
        };
        let mut work = None;
        for attempt in 0..9 {
            if !self.current(&v, id, &source) {
                return;
            }
            let Ok(raw) = v.eval(DETAIL_SCRIPT).await else {
                break;
            };
            if !self.current(&v, id, &source) {
                return;
            }
            if let Some(detail) = parse_receipt_page(&raw) {
                let complete = ready(&detail);
                work = Some(detail);
                if complete {
                    break;
                }
            }
            if attempt < 8 {
                v.delay(350).await;
            }
        }
        if !self.current(&v, id, &source) {
            return;
        }
        if let Some(work) = work {
            let payload = wire::encode(&json!({"page":page,"work":work}));
            if payload.len() < 150_000 {
                wire::send(&payload);
            }
        } else {
            diagnostic("尚未识别到作业题目。");
        }
        v.close(0);
    }
}

fn ready(work: &Value) -> bool {
    work.get("prompts")
        .and_then(Value::as_str)
        .is_some_and(|text| !text.trim().is_empty())
        && work.get("attachmentsScanned").and_then(Value::as_bool) == Some(true)
}

impl Handler for Summary {
    fn resource(&self, _: Browser, url: String, method: String) -> bool {
        matches!(method.as_str(), "GET" | "HEAD") && is_provider(&url)
    }

    fn navigation(&self, v: Browser, n: Navigation) -> bool {
        if !same_summary_work(&self.reference.borrow(), &n.url) {
            diagnostic("作业详情已跳转至其他页面。");
            v.close(0);
            return false;
        }
        self.navigation.set(Some(n.id));
        true
    }

    fn event(&self, v: Browser, event: Event) {
        match event {
            Event::Ready => {
                let reader = self.clone();
                let view = v.clone();
                v.spawn(async move { reader.start(view).await });
            }
            Event::Completed(done) if self.navigation.get() == Some(done.id) => {
                if !done.success || done.status == 401 {
                    diagnostic("无法加载作业详情。");
                    v.close(0);
                    return;
                }
                let reader = self.clone();
                let view = v.clone();
                v.spawn(async move { reader.extract(view, done.id).await });
            }
            Event::Timeout => {
                diagnostic("读取作业详情超时。");
                v.close(0);
            }
            Event::ProcessFailed => v.close(0),
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn complete_detail_needs_prompts_and_an_attachment_scan() {
        assert!(ready(&json!({"prompts":"题目","attachmentsScanned":true})));
        for incomplete in [
            json!({"prompts":"题目"}),
            json!({"prompts":" ","attachmentsScanned":true}),
            json!({"prompts":"题目","attachmentsScanned":false}),
            json!({"prompts":"题目","attachmentsScanned":"true"}),
        ] {
            assert!(!ready(&incomplete));
        }
    }
}
