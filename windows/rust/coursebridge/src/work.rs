use crate::urls::{provider_url, valid_id};
use serde_json::Value;
use std::collections::BTreeMap;
use url::{Position, Url};

const IDS: [&str; 9] = [
    "courseId",
    "clazzId",
    "classId",
    "cpi",
    "workId",
    "answerId",
    "workAnswerId",
    "workRelationId",
    "homeworkId",
];

fn is_work_path(path: &str) -> bool {
    let path = path.strip_suffix('/').unwrap_or(path);
    let mut segments = path.rsplit('/');
    matches!(
        segments.next(),
        Some(
            "task"
                | "dowork"
                | "dohomework"
                | "dohomeworknew"
                | "detail"
                | "answer"
                | "read"
                | "view"
        )
    ) && matches!(segments.next(), Some("work" | "homework"))
}

fn is_list_path(path: &str) -> bool {
    let mut segments = path.split('/').peekable();
    while let Some(segment) = segments.next() {
        if !matches!(segment, "work" | "homework") {
            continue;
        }
        let name = segments.peek().and_then(|s| s.split('.').next());
        if matches!(
            name,
            Some(
                "studentworklist" | "worklist" | "work-list" | "getworklist" | "listwork" | "list"
            )
        ) {
            return true;
        }
    }
    false
}

pub(crate) fn placeholder(id: &str) -> bool {
    matches!(id, "0" | "-1")
        || id.eq_ignore_ascii_case("null")
        || id.eq_ignore_ascii_case("undefined")
}

fn assigned(id: &str) -> bool {
    valid_id(id) && !placeholder(id)
}

/// Query keys are case-insensitive. Reject conflicting duplicates and class
/// aliases instead of letting one list or answer stand for a different class.
pub(crate) struct Route {
    pub(crate) url: Url,
    ids: BTreeMap<&'static str, String>,
}

impl Route {
    fn parse(value: &str, list: bool) -> Option<Self> {
        if value.len() >= 3000 && value.encode_utf16().take(3000).count() >= 3000 {
            return None;
        }
        let url = provider_url(value)?;
        let path = url.path().to_ascii_lowercase();
        let supported = if list {
            is_list_path(&path)
        } else {
            is_work_path(&path)
        };
        if !supported {
            return None;
        }
        let mut ids = BTreeMap::new();
        for (key, value) in url.query_pairs() {
            let Some(&canonical) = IDS.iter().find(|k| key.eq_ignore_ascii_case(k)) else {
                continue;
            };
            if ids
                .get(canonical)
                .is_some_and(|previous: &String| previous != value.as_ref())
            {
                return None;
            }
            ids.insert(canonical, value.into_owned());
        }
        if let (Some(a), Some(b)) = (ids.get("classId"), ids.get("clazzId")) {
            if a != b {
                return None;
            }
        }
        if !list
            && !IDS[4..]
                .iter()
                .any(|k| ids.get(k).is_some_and(|v| !v.trim().is_empty()))
        {
            return None;
        }
        Some(Self { url, ids })
    }

    pub(crate) fn work(value: &str) -> Option<Self> {
        Self::parse(value, false)
    }

    pub(crate) fn list(value: &str) -> Option<Self> {
        Self::parse(value, true)
    }

    fn id(&self, name: &str) -> Option<&str> {
        self.ids.get(name).map(String::as_str)
    }

    fn class_id(&self) -> Option<&str> {
        self.id("classId").or_else(|| self.id("clazzId"))
    }

    pub(crate) fn has_placeholder(&self) -> bool {
        ["answerId", "workAnswerId"]
            .iter()
            .any(|k| self.id(k).is_some_and(placeholder))
    }

    pub(crate) fn task(&self) -> bool {
        self.url
            .path()
            .trim_end_matches('/')
            .to_ascii_lowercase()
            .ends_with("/task")
    }

    pub(crate) fn same_host(&self, other: &Self) -> bool {
        self.url.host_str() == other.url.host_str()
    }

    fn shares(&self, other: &Self, name: &str) -> bool {
        self.id(name)
            .is_some_and(|id| assigned(id) && other.id(name) == Some(id))
    }

    pub(crate) fn same_class(&self, other: &Self) -> bool {
        self.same_host(other)
            && self.shares(other, "courseId")
            && self
                .class_id()
                .is_some_and(|id| assigned(id) && other.class_id() == Some(id))
    }

    /// Older account-wide work lists may omit the course or class entirely.
    /// A list with an explicit conflicting identity must never be reused.
    pub(crate) fn accepts_list(&self, list: &Self) -> bool {
        let compatible = |left: Option<&str>, right: Option<&str>| {
            left.zip(right)
                .is_none_or(|(a, b)| a == b || placeholder(a) || placeholder(b))
        };
        self.same_host(list)
            && compatible(self.id("courseId"), list.id("courseId"))
            && compatible(self.class_id(), list.class_id())
    }

    fn matches_work(&self, other: &Self, same_path: bool) -> bool {
        self.same_host(other)
            && (!same_path || self.url.path() == other.url.path())
            && self
                .ids
                .iter()
                .all(|(k, v)| other.id(k) == Some(v.as_str()))
    }

    fn issued_to(&self, other: &Self) -> bool {
        if !self.same_class(other)
            || !(self.shares(other, "workId") || self.shares(other, "homeworkId"))
        {
            return false;
        }
        for key in ["workId", "homeworkId", "workRelationId"] {
            if let (Some(a), Some(b)) = (self.id(key), other.id(key)) {
                if a != b {
                    return false;
                }
            }
        }
        let mut issued = false;
        for key in ["answerId", "workAnswerId"] {
            let Some(known) = self.id(key) else { continue };
            if placeholder(known) {
                issued |= other.id(key).is_some_and(assigned);
            } else if other.id(key) != Some(known) {
                return false;
            }
        }
        issued
    }
}

pub fn is_work_page(address: &str) -> bool {
    Route::work(address).is_some()
}

/// Preview selection crosses the process boundary. Do not include launch
/// signatures, arbitrary parameters or write-capable task routes in offers.
pub(crate) fn public_preview(reference: &str, address: &str) -> bool {
    let Some((work, candidate)) = Route::work(reference).zip(Route::work(address)) else {
        return false;
    };
    let clean = |route: &Route| {
        route.url.fragment().is_none()
            && route
                .url
                .query_pairs()
                .all(|(k, v)| IDS.iter().any(|name| name.eq_ignore_ascii_case(&k)) && valid_id(&v))
    };
    let path = candidate
        .url
        .path()
        .trim_end_matches('/')
        .to_ascii_lowercase();
    matches!(path.rsplit('/').next(), Some("detail" | "read" | "view"))
        && work.matches_work(&candidate, false)
        && clean(&work)
        && clean(&candidate)
}

/// A signed target can carry additional provider fields, but cannot lose or
/// change any identifier present in the reference.
pub fn same_work(reference: &str, candidate: &str, same_path: bool) -> bool {
    Route::work(reference)
        .zip(Route::work(candidate))
        .is_some_and(|(left, right)| left.matches_work(&right, same_path))
}

/// A placeholder answer may become a real answer after a submission. The
/// course, class and assigned task must all still match.
pub fn issued_answer_of(reference: &str, candidate: &str) -> bool {
    Route::work(reference)
        .zip(Route::work(candidate))
        .is_some_and(|(left, right)| left.issued_to(&right))
}

pub fn receipt_list_for(reference: &str, page: &str) -> bool {
    Route::work(reference)
        .zip(Route::list(page))
        .is_some_and(|(work, list)| work.same_class(&list))
}

pub fn same_receipt_list(first: &str, page: &str) -> bool {
    Route::list(first)
        .zip(Route::list(page))
        .is_some_and(|(a, b)| a.url.path() == b.url.path() && a.same_class(&b))
}

/// Produce the token-free document identity expected by the submission reader.
pub fn receipt_document(address: &str) -> Option<String> {
    let work = Route::work(address)?;
    let mut result = work.url[..Position::AfterPath].to_owned();
    let mut separator = '?';
    for key in IDS {
        if key == "cpi" {
            continue;
        }
        let Some(value) = work.id(key) else { continue };
        if !valid_id(value) {
            return None;
        }
        result.push(separator);
        result.push_str(key);
        result.push('=');
        result.push_str(value);
        separator = '&';
    }
    Some(result)
}

pub fn parse_receipt_page(raw: &str) -> Option<Value> {
    serde_json::from_str::<Value>(raw)
        .ok()
        .filter(Value::is_object)
}

pub(crate) fn same_summary_work(reference: &str, address: &str) -> bool {
    receipt_document(reference)
        .zip(receipt_document(address))
        .is_some_and(|(a, b)| same_work(&a, &b, false) || issued_answer_of(&a, &b))
}

#[cfg(test)]
mod tests {
    use super::*;

    const REF: &str =
        "https://mooc.ucas.edu.cn/a/work/task?courseId=C&clazzId=A&workId=W&answerId=0";
    const ANSWER: &str =
        "https://mooc.ucas.edu.cn/a/work/detail?courseid=C&classid=A&workid=W&answerid=43";
    const LIST: &str =
        "https://mooc.ucas.edu.cn/a/work/studentWorkList.do?courseId=C&classId=A&page=1";

    #[test]
    fn preview_offers_cannot_leak_signed_queries_or_open_task_pages() {
        let detail = REF.replace("/task?", "/detail?");
        assert!(public_preview(REF, &detail));
        for invalid in [
            format!("{detail}&token=hidden"),
            format!("{detail}#private"),
            REF.to_owned(),
            REF.replace("/task?", "/doWork?"),
        ] {
            assert!(!public_preview(REF, &invalid));
        }
        assert!(!public_preview(&format!("{REF}&signature=secret"), &detail));
    }

    #[test]
    fn signed_tasks_require_their_original_document_and_identifiers() {
        let signed = format!("{REF}&cpi=x&signature=opaque");
        assert!(is_work_page(&signed));
        assert!(same_work(REF, &signed, true));
        assert!(!same_work(&signed, REF, true));
        let detail = signed.replace("/task?", "/detail?");
        assert!(same_work(REF, &detail, false));
        assert!(!same_work(REF, &detail, true));
        assert!(!same_work(
            REF,
            &signed.replace("workId=W", "workId=V"),
            true
        ));
        assert!(!same_work(
            REF,
            &signed.replace("mooc.ucas.edu.cn", "chaoxing.com"),
            true
        ));
        assert!(!is_work_page(&format!("{REF}&CLASSID=X")));
        assert!(!is_work_page(&format!("{REF}&workId=Q")));
        assert!(!is_work_page(
            "https://mooc.ucas.edu.cn/work/detail?courseId=C"
        ));
        assert!(!is_work_page(&format!("{REF}&x={}", "a".repeat(3000))));
        assert!(Route::work(&REF.replace("task?", "TASK/?")).unwrap().task());
    }

    #[test]
    fn issued_answers_preserve_class_and_stable_work() {
        for placeholder in ["0", "-1", "NULL", "undefined"] {
            let reference = REF.replace("answerId=0", &format!("answerId={placeholder}"));
            assert!(issued_answer_of(&reference, ANSWER));
        }
        assert!(!issued_answer_of(ANSWER, REF));
        for mismatch in ["classid=B", "courseid=Y", "workid=K", "answerid=0"] {
            let field = mismatch.split('=').next().unwrap();
            let previous = ANSWER
                .split(['?', '&'])
                .find(|v| v.starts_with(field))
                .unwrap();
            assert!(!issued_answer_of(REF, &ANSWER.replace(previous, mismatch)));
        }
        assert!(!issued_answer_of(
            &format!("{REF}&workRelationId=R"),
            &format!("{ANSWER}&workRelationId=S")
        ));
        assert!(!issued_answer_of(&format!("{REF}&workAnswerId=A"), ANSWER));
        assert!(!issued_answer_of(
            REF,
            &ANSWER.replace("answerid=43", "answerid=x%20y")
        ));
        assert!(same_summary_work(REF, ANSWER));
        assert!(!same_summary_work(
            REF,
            &ANSWER.replace("workid=W", "workid=K")
        ));
    }

    #[test]
    fn receipt_identity_strips_secrets_and_keeps_canonical_order() {
        let address = "https://mooc.ucas.edu.cn/homework/doHomeworkNew/?sig=x&answerid=33&CourseId=C&CLASSid=A&cpi=personal&workid=W#private";
        assert_eq!(receipt_document(address).as_deref(),
            Some("https://mooc.ucas.edu.cn/homework/doHomeworkNew/?courseId=C&classId=A&workId=W&answerId=33"));
        assert!(receipt_document(&address.replace("answerid=33", "answerid=a%26b")).is_none());
        assert!(parse_receipt_page(r#"{"prompts":"题目"}"#).is_some());
        for non_object in ["null", "", "[]", "true", "{"] {
            assert!(parse_receipt_page(non_object).is_none());
        }
    }

    #[test]
    fn receipt_pages_match_host_path_and_class_across_query_changes() {
        assert!(receipt_list_for(REF, LIST));
        assert!(same_receipt_list(LIST, &LIST.replace("page=1", "page=2")));
        assert!(same_receipt_list(LIST, &LIST.replace("classId", "clazzId")));
        for invalid in [
            LIST.replace("classId=A", "classId=0"),
            LIST.replace("classId=A", "classId=B"),
            LIST.replace("courseId=C", "courseId=D"),
            LIST.replace("work/", "homework/"),
            LIST.replace("mooc.ucas.edu.cn", "i.chaoxing.com"),
            LIST.replace("studentWorkList.do", "studentWorkListExtra"),
        ] {
            assert!(!same_receipt_list(LIST, &invalid));
        }
    }
}
