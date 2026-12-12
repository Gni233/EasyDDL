//! Receipt probing never drives the user's editor. The secondary controller is
//! read-only and has no message, download, or popup privileges.
use std::{
    cell::RefCell,
    collections::{HashSet, VecDeque},
    future::Future,
    rc::Rc,
    time::{Duration, Instant},
};

use easyddl_browser::{Browser, Event, Handler, Navigation};
use easyddl_course_links::same_assignment_list;
use easyddl_coursebridge::{is_provider, parse_receipt_page, receipt_list_for, same_receipt_list};
use serde_json::{json, Value};
use url::Url;

use crate::{protocol::emit, scripts, submission::Returned};

const MAX_PAGES: usize = 10;

pub(crate) fn flag(page: &Value, key: &str) -> bool {
    page.get(key).and_then(Value::as_bool) == Some(true)
}

fn page_link(first: &str, page: &Value, direction: &str, strict: bool) -> Option<String> {
    let address = page.get(direction)?.as_str()?;
    if !is_provider(address) || !same_assignment_list(first, address) {
        return None;
    }
    // Old account-wide lists omit class identifiers. Only an ordinary return
    // check can follow those links; a submission always needs the exact class.
    if (strict || same_receipt_list(first, first)) && !same_receipt_list(first, address) {
        return None;
    }
    let mut url = Url::parse(address).ok()?;
    url.set_fragment(None);
    Some(url.into())
}

/// Return only a complete bounded chain, including pages preceding the
/// original landing page. An ambiguous list never becomes a "missing" result.
async fn read_chain<F, Fut>(start: &str, mut load: F) -> Option<Vec<Value>>
where
    F: FnMut(String) -> Fut,
    Fut: Future<Output = Option<Value>>,
{
    let mut current = start.to_owned();
    let mut seen = HashSet::from([current.clone()]);
    let mut page = load(current.clone()).await?;
    while flag(&page, "earlier") {
        current = page_link(start, &page, "previous", false)?;
        if seen.len() >= MAX_PAGES || !seen.insert(current.clone()) {
            return None;
        }
        page = load(current.clone()).await?;
    }
    seen.clear();
    seen.insert(current);
    let mut pages = Vec::new();
    loop {
        let next = page_link(start, &page, "next", false);
        if next.is_none()
            && (flag(&page, "more") || page["next"].as_str().is_some_and(|url| !url.is_empty()))
        {
            return None;
        }
        let object = page.as_object_mut()?;
        object.remove("previous");
        object.remove("next");
        object.insert("more".into(), Value::Bool(false));
        pages.push(page);
        let Some(next) = next else { return Some(pages) };
        if pages.len() >= MAX_PAGES || !seen.insert(next.clone()) {
            return None;
        }
        page = load(next).await?;
    }
}

/// A submission can be confirmed by a single matching page. Do not needlessly
/// walk the entire course list; request another page only with parent approval.
struct Frontier {
    seen: HashSet<String>,
    pending: VecDeque<String>,
}

impl Frontier {
    fn new(first: &str, page: &Value) -> Self {
        let mut result = Self {
            seen: HashSet::from([first.to_owned()]),
            pending: VecDeque::new(),
        };
        result.enqueue(first, page);
        result
    }

    fn enqueue(&mut self, first: &str, page: &Value) {
        for direction in ["previous", "next"] {
            if let Some(link) = page_link(first, page, direction, true) {
                if self.seen.insert(link.clone()) {
                    self.pending.push_back(link);
                }
            }
        }
    }
}

enum Purpose {
    Submission(u64, Rc<Returned>),
    Returning(Instant),
}

impl Purpose {
    fn current(&self) -> bool {
        match self {
            Self::Submission(navigation, returned) => returned.current(*navigation),
            Self::Returning(deadline) => Instant::now() < *deadline,
        }
    }
}

#[derive(Default)]
struct Request {
    requested: String,
    navigation: Option<u64>,
    landing: String,
    loaded: Option<bool>,
}

impl Request {
    fn start(&mut self, first: &str, strict: bool, nav: &Navigation) -> bool {
        let valid = self.loaded.is_none()
            && !self.requested.is_empty()
            && if let Some(id) = self.navigation {
                id == nav.id
                    && if strict {
                        same_receipt_list(first, &nav.url)
                    } else {
                        self.requested == nav.url
                    }
            } else {
                self.requested == nav.url
            };
        if valid {
            self.navigation = Some(nav.id);
            self.landing.clone_from(&nav.url);
        } else {
            self.loaded = Some(false);
        }
        valid
    }
}

struct Reader {
    first: String,
    purpose: Purpose,
    request: RefCell<Request>,
}

struct ReadHandler(Rc<Reader>);

impl Handler for ReadHandler {
    fn navigation(&self, _: Browser, nav: Navigation) -> bool {
        let reader = &self.0;
        reader.purpose.current()
            && is_provider(&nav.url)
            && reader.request.borrow_mut().start(
                &reader.first,
                matches!(reader.purpose, Purpose::Submission(..)),
                &nav,
            )
    }

    fn resource(&self, _: Browser, url: String, method: String) -> bool {
        self.0.purpose.current() && matches!(method.as_str(), "GET" | "HEAD") && is_provider(&url)
    }

    fn event(&self, _: Browser, event: Event) {
        let mut request = self.0.request.borrow_mut();
        match event {
            Event::Completed(done)
                if request.navigation == Some(done.id) && request.loaded.is_none() =>
            {
                request.loaded = Some(done.success);
            }
            Event::ProcessFailed => request.loaded = Some(false),
            _ => {}
        }
    }
}

struct ListView {
    browser: Browser,
    reader: Rc<Reader>,
    script: String,
}

impl ListView {
    async fn open(parent: &Browser, first: &str, purpose: Purpose) -> Option<Self> {
        if !purpose.current() || !is_provider(first) || !same_assignment_list(first, first) {
            return None;
        }
        let reader = Rc::new(Reader {
            first: first.into(),
            purpose,
            request: RefCell::default(),
        });
        let browser = parent.hidden(ReadHandler(reader.clone())).await.ok()?;
        Some(Self {
            browser,
            reader,
            script: scripts::status_script(),
        })
    }

    fn current(&self) -> bool {
        !self.browser.closed() && self.reader.purpose.current()
    }

    async fn load(&self, address: String) -> Option<Value> {
        if !self.current() {
            return None;
        }
        let submission = matches!(self.reader.purpose, Purpose::Submission(..));
        self.reader.request.replace(Request {
            requested: address.clone(),
            ..Default::default()
        });
        self.browser.navigate_fresh(&address).ok()?;
        let started = Instant::now();
        let landing = loop {
            if !self.current() || (submission && started.elapsed() >= Duration::from_millis(6500)) {
                return None;
            }
            let loaded = self.reader.request.borrow().loaded;
            match loaded {
                Some(true) => break self.reader.request.borrow().landing.clone(),
                Some(false) => return None,
                None => self.browser.delay(20).await,
            }
        };
        let (tries, interval) = if submission { (5, 300) } else { (6, 500) };
        let same_page = || {
            self.current()
                && self.browser.source() == landing
                && self.reader.request.borrow().loaded == Some(true)
        };
        for _ in 0..tries {
            if !same_page() {
                return None;
            }
            let raw = scripts::eval(&self.browser, &landing, &self.script).await?;
            if !same_page() {
                return None;
            }
            if raw != "null" {
                return parse_receipt_page(&raw);
            }
            self.browser.delay(interval).await;
        }
        None
    }
}

impl Drop for ListView {
    fn drop(&mut self) {
        self.browser.close(0);
    }
}

pub(crate) async fn on_return(
    view: &Browser,
    start: &str,
    deadline: Instant,
) -> Option<Vec<Value>> {
    let reader = ListView::open(view, start, Purpose::Returning(deadline)).await?;
    read_chain(start, |url| reader.load(url)).await
}

pub(crate) struct Proof<'a> {
    pub view: &'a Browser,
    pub reference: &'a str,
    pub address: &'a str,
    pub navigation: u64,
    pub attempt: Rc<Returned>,
}

impl Proof<'_> {
    fn current(&self) -> bool {
        !self.view.closed()
            && self.attempt.current(self.navigation)
            && self.view.source() == self.address
    }

    async fn request_more(&self, kind: &str, proof: &Value) -> bool {
        if !self.current() {
            return false;
        }
        let Some(event) = self
            .attempt
            .offer(self.navigation, self.address, kind, proof)
        else {
            return false;
        };
        emit(event);
        let started = Instant::now();
        while started.elapsed() < Duration::from_millis(1500) && self.current() {
            if self.attempt.wants_more() {
                return true;
            }
            self.view.delay(15).await;
        }
        false
    }

    pub async fn offer(&self, kind: &str, proof: &Value) -> bool {
        if self.request_more(kind, proof).await
            && kind == "list"
            && self.current()
            && receipt_list_for(self.reference, self.address)
        {
            self.scan(proof).await;
        }
        self.attempt.confirmed()
    }

    async fn scan(&self, first: &Value) {
        let mut frontier = Frontier::new(self.address, first);
        if frontier.pending.is_empty() {
            return;
        }
        let purpose = Purpose::Submission(self.navigation, self.attempt.clone());
        let Some(reader) = ListView::open(self.view, self.address, purpose).await else {
            return;
        };
        let mut pages = vec![first.clone()];
        while pages.len() < MAX_PAGES && self.current() {
            let Some(link) = frontier.pending.pop_front() else {
                break;
            };
            let Some(page) = reader.load(link).await else {
                break;
            };
            frontier.enqueue(self.address, &page);
            pages.push(page);
            if !self.request_more("pages", &json!({"pages": pages})).await {
                break;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        future::ready,
        pin::pin,
        task::{Context, Poll, Waker},
    };

    fn url(number: usize) -> String {
        format!(
            "https://mooc.ucas.edu.cn/a/work/studentworklist.do?courseId=1&classId=2&page={number}"
        )
    }

    fn page(number: usize, total: usize) -> Value {
        json!({
            "page":url(number),
            "earlier":number > 1,
            "more":number < total,
            "next":if number < total { url(number+1) } else { String::new() },
            "previous":if number > 1 { url(number-1) } else { String::new() },
        })
    }

    fn read(first: usize, pages: &[Value]) -> Option<Vec<Value>> {
        let initial = url(first);
        let mut future = pin!(read_chain(&initial, |requested| {
            ready(pages.iter().find(|p| p["page"] == requested).cloned())
        }));
        match future
            .as_mut()
            .poll(&mut Context::from_waker(Waker::noop()))
        {
            Poll::Ready(result) => result,
            Poll::Pending => panic!("a synchronous synthetic list should always be ready"),
        }
    }

    #[test]
    fn close_walks_back_then_forward_and_redacts_pagination_links() {
        let pages: Vec<_> = (1..=10).map(|n| page(n, 10)).collect();
        for first in [1, 5, 10] {
            let chain = read(first, &pages).unwrap();
            assert_eq!(chain.len(), 10);
            for (index, item) in chain.iter().enumerate() {
                assert_eq!(item["page"], url(index + 1));
                assert_eq!(item["more"], false);
                assert!(item.get("next").is_none() && item.get("previous").is_none());
            }
        }
    }

    #[test]
    fn incomplete_chains_and_cycles_do_not_turn_into_completion_proof() {
        let mut pages = [page(1, 3), page(2, 3), page(3, 3)];
        assert!(read(1, &pages[..2]).is_none());
        pages[1]["next"] = json!(url(1));
        assert!(read(1, &pages).is_none());
        pages[1]["previous"] = json!(url(3));
        assert!(read(3, &pages).is_none());
        let eleven: Vec<_> = (1..=11).map(|n| page(n, 11)).collect();
        assert!(read(1, &eleven).is_none());
        assert!(read(11, &eleven).is_none());
    }

    #[test]
    fn submission_breadth_first_scan_queues_each_same_class_page_once() {
        let address = url(3);
        let mut frontier = Frontier::new(&address, &page(3, 6));
        assert_eq!(frontier.pending.pop_front(), Some(url(2)));
        frontier.enqueue(&address, &page(2, 6));
        frontier.enqueue(&address, &page(2, 6));
        assert_eq!(frontier.pending.pop_front(), Some(url(4)));
        assert_eq!(frontier.pending.pop_front(), Some(url(1)));
        assert!(frontier.pending.is_empty());
        for link in [
            url(5).replace("classId=2", "classId=7"),
            url(5).replace("courseId=1", "courseId=2"),
            url(5).replace("mooc.ucas.edu.cn", "example.invalid"),
            url(5).replace("studentworklist", "detail"),
            url(5).replace("https:", "http:"),
        ] {
            frontier.enqueue(&address, &json!({"previous":link,"next":link}));
            assert!(frontier.pending.is_empty());
        }
    }

    #[test]
    fn hidden_reader_rejects_unrelated_navigation_and_cross_class_redirects() {
        let first = url(1);
        let nav = |id, address: String| Navigation {
            id,
            url: address,
            redirected: false,
            user: false,
        };
        let request = || Request {
            requested: url(2),
            ..Default::default()
        };
        assert!(!request().start(&first, true, &nav(2, url(1))));
        let mut scoped = request();
        assert!(scoped.start(&first, true, &nav(2, url(2))));
        assert!(scoped.start(&first, true, &nav(2, format!("{}&redirect=1", url(2)))));
        assert!(!scoped.start(&first, true, &nav(3, url(2))));
        let mut other_class = request();
        assert!(other_class.start(&first, true, &nav(2, url(2))));
        assert!(!other_class.start(
            &first,
            true,
            &nav(2, url(2).replace("classId=2", "classId=55"))
        ));
        let mut returning = request();
        assert!(returning.start(&first, false, &nav(2, url(2))));
        assert!(!returning.start(&first, false, &nav(2, url(3))));
    }
}
