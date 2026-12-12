//! Verify the platform response to an explicit user action. There is no
//! timer-based or text-search-based inference of a successful submission.
use super::checks::{submitted_row_receipt, Receipt, Status};
use super::links::{
    self, ambiguous_assignment, assignment_key, assignment_list_for, assignment_match,
    full_assignment_identity, issued_answer_of, same_assignment_list, study_page,
    unambiguous_variant, Provider,
};
use super::scan::{scan, Disposition, Keys, Options, Outcome, Row, Submission};
use super::wire::{flag, number, text};
use easyddl_dates::observed_at;
use serde_json::Value;

pub(crate) fn valid_id(id: &str) -> bool {
    id.len() == 32
        && id
            .as_bytes()
            .iter()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(b))
}

fn exact_or_issued(key: &str, observed: &str) -> bool {
    assignment_match(key, observed) == 2 || issued_answer_of(key, observed)
}

pub fn detail_receipt(provider: Provider, key: &str, work: &Value, now: i64) -> Option<Receipt> {
    let receipt = work.get("receipt")?;
    let page = text(receipt, "page");
    if !full_assignment_identity(key) || !provider.accepts(page) || !study_page(page) {
        return None;
    }
    let observed = assignment_key(page)?;
    let path = links::parse_url(page)?.path().to_ascii_lowercase();
    if !matches!(
        path.trim_end_matches('/').rsplit('/').next(),
        Some("detail" | "read" | "view")
    ) || !full_assignment_identity(&observed)
        || !exact_or_issued(key, &observed)
    {
        return None;
    }
    let status = Status::strict(text(receipt, "status"))?;
    (status != Status::Closed).then_some(Receipt {
        status,
        checked_at: now,
    })
}

fn target_keys(provider: Provider, pages: &[Value]) -> Keys {
    let mut known = Keys::new();
    for page in pages {
        for name in [
            "rows",
            "closedRows",
            "completed",
            "explicitCompleted",
            "pendingConflicts",
        ] {
            let Some(values) = page
                .get(name)
                .and_then(Value::as_array)
                .filter(|v| v.len() <= 300)
            else {
                continue;
            };
            for value in values {
                let address = value.as_str().unwrap_or_else(|| text(value, "url"));
                if provider.accepts(address) {
                    if let Some(key) = assignment_key(address) {
                        known.insert(key);
                    }
                }
            }
        }
    }
    known
}

fn targeted_submission(
    provider: Provider,
    key: &str,
    pages: &[Value],
    known: &Keys,
    now: i64,
) -> Option<Receipt> {
    let mut exact = 0;
    let mut variant = 0;
    for page in pages {
        let Some(values) = page
            .get("explicitCompleted")
            .and_then(Value::as_array)
            .filter(|v| v.len() <= 300)
        else {
            continue;
        };
        let at = observed_at(number(page, "capturedAt"), now);
        for address in values
            .iter()
            .filter_map(Value::as_str)
            .filter(|address| provider.accepts(address))
        {
            let Some(reference) = assignment_key(address) else {
                continue;
            };
            match assignment_match(key, &reference) {
                2 => exact = exact.max(at),
                1 if unambiguous_variant(key, &reference, known) => variant = variant.max(at),
                _ => {}
            }
        }
    }
    let checked_at = if exact > 0 { exact } else { variant };
    (checked_at > 0).then_some(Receipt {
        status: Status::Submitted,
        checked_at,
    })
}

pub fn targeted_receipt(
    provider: Provider,
    key: &str,
    outcome: Outcome,
    pages: &[Value],
    now: i64,
) -> Option<Receipt> {
    if key.is_empty() || pages.is_empty() || pages.len() > 10 || outcome == Outcome::Unknown {
        return None;
    }
    let known = target_keys(provider, pages);
    if ambiguous_assignment(key, &known, None) {
        return None;
    }
    if outcome == Outcome::Submitted {
        return targeted_submission(provider, key, pages, &known, now);
    }
    let reopen = outcome == Outcome::Reopened;
    let mut checked_at = 0;
    let mut status = None;
    for page in pages {
        let list = text(page, "page");
        if reopen && (!provider.accepts(list) || !assignment_list_for(key, list)) {
            return None;
        }
        let at = observed_at(number(page, "capturedAt"), now);
        if !reopen {
            checked_at = checked_at.max(at);
        }
        let rows = page.get("rows")?.as_array()?;
        if rows.len() > 300 {
            return None;
        }
        for row in rows {
            let address = text(row, "url");
            if !provider.accepts(address) {
                continue;
            }
            let Some(reference) = assignment_key(address) else {
                continue;
            };
            if !unambiguous_variant(key, &reference, &known) {
                continue;
            }
            let observed = Status::open(text(row, "status").trim())?;
            if status.is_some_and(|s| s != observed) {
                return None;
            }
            status = Some(observed);
            if reopen && assignment_match(key, &reference) == 2 {
                checked_at = checked_at.max(at);
            }
        }
    }
    let receipt = Receipt {
        status: status?,
        checked_at,
    };
    (receipt.reopens() == reopen && checked_at > 0).then_some(receipt)
}

fn series(packet: &Value, min: usize) -> Option<&[Value]> {
    let pages = packet.get("pages")?.as_array()?;
    ((min..=10).contains(&pages.len()) && pages.iter().all(Value::is_object)).then_some(pages)
}

pub fn assignment_receipt(link: &str, packet: &Value, now: i64) -> Option<Receipt> {
    let key = assignment_key(link)?;
    let provider = Provider::for_assignment(link)?;
    let pages = if packet.get("pages").is_some() {
        series(packet, 1)?
    } else {
        std::slice::from_ref(packet)
    };
    let first = pages.first()?;
    let list = text(first, "page");
    if flag(first, "earlier")
        || !provider.accepts(list)
        || pages
            .iter()
            .any(|page| !same_assignment_list(list, text(page, "page")))
    {
        return None;
    }
    let observed = scan(pages, Options::complete(provider), now);
    let reopened = observed
        .inputs
        .iter()
        .filter(|input| matches!(input.status.as_str(), "可补交" | "补交" | "待重做"))
        .filter_map(|input| assignment_key(&input.evidence.link))
        .collect();
    let outcome = observed.completed.status(
        &key,
        &observed.reported_completed,
        &observed.pending,
        &reopened,
        !observed.partial,
        observed.covered,
    );
    if observed.partial && outcome != Outcome::Submitted {
        return None;
    }
    targeted_receipt(provider, &key, outcome, pages, now)
}

fn submission_keys(provider: Provider, page: &Value, field: &str, keys: &mut Keys) -> Option<()> {
    let values = page.get(field)?.as_array()?;
    if values.len() > 300 {
        return None;
    }
    for value in values {
        let address = value.as_str()?;
        if !provider.accepts(address) {
            return None;
        }
        keys.insert(assignment_key(address)?);
    }
    Some(())
}

fn submitted_pages(
    provider: Provider,
    key: &str,
    pages: &[Value],
    earliest: i64,
    now: i64,
    exact_only: bool,
) -> Option<Receipt> {
    if pages.len() > 10 || earliest <= 0 || earliest > now || !full_assignment_identity(key) {
        return None;
    }
    let first = pages.first()?;
    let mut rows = Vec::new();
    let mut completed = Keys::new();
    let mut explicit = Keys::new();
    let mut pending = Keys::new();
    let mut submitted = Keys::new();
    for page in pages {
        let list = text(page, "page");
        let captured = number(page, "capturedAt");
        if captured < earliest
            || captured > now
            || !provider.accepts(list)
            || !assignment_list_for(key, list)
            || !same_assignment_list(text(first, "page"), list)
            || flag(page, "unresolvedPending")
        {
            return None;
        }
        let works = Row::page(provider, page, text(page, "course"), captured)?;
        if works.is_empty() && !flag(page, "empty")
            || !works.is_empty() && number(page, "inspected") <= 0
        {
            return None;
        }
        submission_keys(provider, page, "completed", &mut completed)?;
        submission_keys(provider, page, "explicitCompleted", &mut explicit)?;
        submission_keys(provider, page, "pendingConflicts", &mut pending)?;
        for row in &works {
            if !assignment_list_for(&row.key, list) {
                return None;
            }
            if row.submitted() {
                submitted.insert(row.key.clone());
            }
            if row.disposition() == Disposition::Open {
                pending.insert(row.key.clone());
            }
        }
        rows.extend(works);
    }
    explicit.retain(|reference| {
        submitted.contains(reference) && (!exact_only || exact_or_issued(key, reference))
    });
    let complete = exact_only
        || pages.len() == 1
            && number(first, "inspected") > 0
            && !flag(first, "more")
            && !flag(first, "earlier")
            && number(first, "skipped") == 0
            && text(first, "next").is_empty();
    let observed = Submission::from_rows(&completed, &explicit, &pending, complete, true, &rows);
    if !observed.matches(key) {
        return None;
    }
    if exact_only {
        submitted_row_receipt(provider, key, &rows)
    } else {
        targeted_receipt(provider, key, Outcome::Submitted, pages, now)
    }
}

/// Proof from a later review has no live click context. Require an exact
/// identity (or the answer issued for a placeholder) on a matching page.
pub fn submitted_after_review(
    provider: Provider,
    key: &str,
    pages: &[Value],
    earliest: i64,
    now: i64,
) -> Option<Receipt> {
    submitted_pages(provider, key, pages, earliest, now, true)
}

fn matches_document(provider: Provider, key: &str, document: &str, sample: &Value) -> bool {
    let page = text(sample, "page");
    if !provider.accepts(document)
        || !study_page(document)
        || !provider.accepts(page)
        || !study_page(page)
    {
        return false;
    }
    let Some((current, observed)) = assignment_key(document).zip(assignment_key(page)) else {
        return false;
    };
    full_assignment_identity(&current)
        && full_assignment_identity(&observed)
        && assignment_match(&current, &observed) == 2
        && exact_or_issued(key, &current)
        && links::parse_url(document)
            .zip(links::parse_url(page))
            .is_some_and(|(l, r)| l.path() == r.path())
}

/// Verify the before-click sample only when it came from the same course
/// document. In particular, "提交成功" in a question is never status proof.
fn context(
    link: &str,
    prior: Option<Receipt>,
    attempt: &Value,
    now: i64,
) -> Option<(Provider, String, Option<Receipt>, i64)> {
    let sent = number(attempt, "sentAt");
    if !valid_id(text(attempt, "id")) || sent <= 0 || sent > now || now - sent >= 20_000 {
        return None;
    }
    let key = assignment_key(link)?;
    let provider = Provider::for_assignment(link)?;
    let mut baseline = prior;
    if let Some(sample) = attempt
        .get("before")
        .filter(|sample| matches_document(provider, &key, text(attempt, "document"), sample))
    {
        if flag(sample, "conflicting") {
            return None;
        }
        if let Some(status) = Status::strict(text(sample, "status")) {
            baseline = Some(Receipt {
                status,
                checked_at: sent,
            });
        }
    }
    Some((provider, key, baseline, sent))
}

pub fn confirmed_redirect(
    link: &str,
    prior: Option<Receipt>,
    attempt: &Value,
    now: i64,
) -> Option<Receipt> {
    let (provider, key, prior, sent) = context(link, prior, attempt, now)?;
    let proof = attempt.get("proof")?;
    let kind = text(attempt, "kind");
    let open = prior.is_some_and(|r| r.recently_open(sent));
    if kind == "detail" {
        let explicit = flag(proof.get("receipt")?, "explicitSubmit")
            && prior.is_none_or(|r| !matches!(r.status, Status::Submitted | Status::Closed));
        if !open && !explicit {
            return None;
        }
        return detail_receipt(provider, &key, proof, now)
            .filter(|r| r.status == Status::Submitted);
    }
    if !open {
        return None;
    }
    let pages = match kind {
        "list" => std::slice::from_ref(proof),
        "pages" => series(proof, 2)?,
        _ => return None,
    };
    submitted_pages(provider, &key, pages, sent, now, false)
}

pub fn submission_continuation(
    link: &str,
    prior: Option<Receipt>,
    attempt: &Value,
    now: i64,
) -> bool {
    let Some((_, key, prior, sent)) = context(link, prior, attempt, now) else {
        return false;
    };
    if !prior.is_some_and(|r| r.recently_open(sent)) {
        return false;
    }
    let Some(proof) = attempt.get("proof") else {
        return false;
    };
    let current = |v: &Value| {
        !flag(v, "unresolvedPending")
            && (sent..=now).contains(&number(v, "capturedAt"))
            && assignment_list_for(&key, text(v, "page"))
    };
    match text(attempt, "kind") {
        "list" if current(proof) => {
            let valid = |page: &str| {
                same_assignment_list(text(proof, "page"), page) && assignment_list_for(&key, page)
            };
            valid(text(proof, "next")) || flag(proof, "earlier") && valid(text(proof, "previous"))
        }
        "pages" => {
            series(proof, 2).is_some_and(|pages| pages.len() < 10 && pages.iter().all(current))
        }
        _ => false,
    }
}
