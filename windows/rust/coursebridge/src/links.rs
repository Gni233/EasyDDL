//! Signed launch routes and list observations use the same two DPAPI maps as
//! the Windows client. Cookie values are never persisted in either map.
use crate::{
    now_ms,
    work::{issued_answer_of, same_work, Route},
};
use easyddl_browser::Browser;
use easyddl_osbridge::{read_protected_text, write_protected};
use sha2::{Digest, Sha256};
use std::{
    collections::{BTreeMap, HashMap},
    fs,
    path::{Path, PathBuf},
};
use zeroize::Zeroizing;

const ENTROPY: &[u8] = b"EasyDdl.CourseWorkLinks.v1";
const MAX_FILE_BYTES: u64 = 3_000_000;
const MAX_ROUTES: usize = 3_000;
const MAX_LISTS: usize = 600;
const MAX_AGE: i64 = 86_400_000;
pub(crate) type Routes = BTreeMap<String, String>;

#[derive(Clone)]
pub struct WorkLinks {
    routes: PathBuf,
    lists: PathBuf,
}

pub struct Target {
    pub reference: String,
    pub address: String,
}

struct Observation<'a> {
    seen: i64,
    stamp: &'a str,
    address: &'a str,
}

fn observation<'a>(reference: &str, value: &'a str, now: i64) -> Option<Observation<'a>> {
    let mut fields = value.split('\t');
    let seen = fields.next()?.parse::<i64>().ok()?;
    let stamp = fields.next()?;
    let address = fields.next()?;
    if fields.next().is_some()
        || seen <= 0
        || seen > now
        || now - seen > MAX_AGE
        || stamp.len() != 64
        || !stamp.bytes().all(|b| b.is_ascii_hexdigit())
        || !Route::work(reference)?.accepts_list(&Route::list(address)?)
    {
        return None;
    }
    Some(Observation {
        seen,
        stamp,
        address,
    })
}

fn hash_cookie_fields(fields: Vec<String>) -> Option<String> {
    if fields.is_empty() {
        return None;
    }
    // Match .NET's StringComparer.Ordinal over UTF-16 code units.
    let mut fields = Zeroizing::new(fields);
    fields.sort_unstable_by(|a, b| a.encode_utf16().cmp(b.encode_utf16()));
    let mut hash = Sha256::new();
    for (i, field) in fields.iter().enumerate() {
        if i > 0 {
            hash.update(b"\n");
        }
        hash.update(field.as_bytes());
    }
    Some(format!("{:X}", hash.finalize()))
}

async fn session_stamp(v: &Browser, address: &str) -> Option<String> {
    let cookies = v.cookies(address).await.ok()?;
    let fields = cookies
        .iter()
        .map(|c| format!("{}\t{}\t{}\t{}", c.domain, c.path, c.name, c.value))
        .collect();
    hash_cookie_fields(fields)
}

fn read(file: &Path) -> Routes {
    if !fs::metadata(file).is_ok_and(|meta| meta.is_file() && meta.len() <= MAX_FILE_BYTES) {
        return Routes::new();
    }
    let Ok(raw) = read_protected_text(file, ENTROPY).map(Zeroizing::new) else {
        return Routes::new();
    };
    serde_json::from_str(&raw).unwrap_or_default()
}

fn write(file: &Path, entries: &Routes) -> Result<(), String> {
    let text = Zeroizing::new(serde_json::to_string(entries).map_err(|_| "无法保存作业入口。")?);
    // Leave space for DPAPI's envelope so the next read cannot discard an
    // entire previously valid map due to the encrypted-file size limit.
    if text.len() as u64 > MAX_FILE_BYTES - 4096 {
        return Err("作业入口记录过多。".to_owned());
    }
    write_protected(file, ENTROPY, &text)
}

fn direct_target(reference: &str, route: &Route, routes: &Routes) -> Option<Target> {
    if let Some(address) = routes
        .get(reference)
        .filter(|s| same_work(reference, s, true))
    {
        return Some(Target {
            reference: reference.to_owned(),
            address: address.clone(),
        });
    }
    // A task must be opened through the signed URL issued in its work list.
    (!route.task()).then(|| Target {
        reference: reference.to_owned(),
        address: reference.to_owned(),
    })
}

struct Issued {
    target: Target,
    seen: i64,
}

fn choose_issued(
    previous: Option<Issued>,
    reference: &str,
    address: &str,
    seen: i64,
) -> Option<Issued> {
    if let Some(previous) = previous {
        // Never guess between two answers, even if one was seen more recently.
        if !same_work(&previous.target.reference, reference, false)
            || !same_work(reference, &previous.target.reference, false)
        {
            return None;
        }
        if seen <= previous.seen {
            return Some(previous);
        }
    }
    Some(Issued {
        target: Target {
            reference: reference.to_owned(),
            address: address.to_owned(),
        },
        seen,
    })
}

impl WorkLinks {
    pub fn new(directory: impl AsRef<Path>) -> Self {
        let dir = directory.as_ref();
        Self {
            routes: dir.join("course-work-links.dpapi"),
            lists: dir.join("course-work-lists.dpapi"),
        }
    }

    pub(crate) fn for_profile(profile: &Path) -> Self {
        Self::new(profile.parent().unwrap_or_else(|| Path::new(".")))
    }

    pub async fn resolve(&self, v: &Browser, reference: &str) -> Option<Target> {
        let route = Route::work(reference)?;
        let path = self.routes.clone();
        let routes = v.blocking(move || Ok(read(&path))).await.ok()?;
        if route.has_placeholder() {
            if let Some(issued) = self.issued(v, reference, &routes).await {
                return Some(issued);
            }
        }
        direct_target(reference, &route, &routes)
    }

    async fn issued(&self, v: &Browser, reference: &str, routes: &Routes) -> Option<Target> {
        let path = self.lists.clone();
        let lists = v.blocking(move || Ok(read(&path))).await.ok()?;
        let mut found = None;
        let mut stamps = HashMap::new();
        let now = now_ms();
        for (key, signed) in routes {
            let Some(value) = lists.get(key) else {
                continue;
            };
            if !issued_answer_of(reference, key) || !same_work(key, signed, true) {
                continue;
            }
            let Some(list) = observation(key, value, now) else {
                continue;
            };
            if !crate::receipt_list_for(key, list.address) {
                continue;
            }
            if !stamps.contains_key(list.address) {
                stamps.insert(list.address, session_stamp(v, list.address).await);
            }
            if stamps.get(list.address).and_then(Option::as_deref) != Some(list.stamp) {
                continue;
            }
            found = Some(choose_issued(found, key, signed, list.seen)?);
        }
        found.map(|i| i.target)
    }

    pub async fn receipt_list(&self, v: &Browser, reference: &str) -> Option<String> {
        let path = self.lists.clone();
        let entries = v.blocking(move || Ok(read(&path))).await.ok()?;
        let list = observation(reference, entries.get(reference)?, now_ms())?;
        (list.stamp == session_stamp(v, list.address).await?).then(|| list.address.to_owned())
    }

    pub(crate) async fn observe_list(&self, v: &Browser, page: &str) -> Option<String> {
        let list = Route::list(page)?;
        let address = list.url.as_str();
        let stamp = session_stamp(v, address).await?;
        Some(format!("{}\t{}\t{}", now_ms(), stamp, address))
    }

    pub(crate) fn save(&self, targets: Routes, lists: Routes) -> Result<(), String> {
        if !targets.is_empty() {
            let mut stored = read(&self.routes);
            let mut changed = false;
            for (reference, address) in targets {
                if !same_work(&reference, &address, true)
                    || stored.get(&reference) == Some(&address)
                    || (stored.len() >= MAX_ROUTES && !stored.contains_key(&reference))
                {
                    continue;
                }
                stored.insert(reference, address);
                changed = true;
            }
            if changed {
                write(&self.routes, &stored)?;
            }
        }
        if !lists.is_empty() {
            let now = now_ms();
            let mut stored = read(&self.lists);
            stored.extend(
                lists
                    .into_iter()
                    .filter(|(k, v)| observation(k, v, now).is_some()),
            );
            stored.retain(|k, v| observation(k, v, now).is_some());
            if stored.len() > MAX_LISTS {
                let mut by_age: Vec<_> = stored.iter().collect();
                by_age.sort_by(|a, b| a.1.cmp(b.1));
                let discard: Vec<_> = by_age
                    .into_iter()
                    .take(stored.len() - MAX_LISTS)
                    .map(|(k, _)| k.clone())
                    .collect();
                for key in discard {
                    stored.remove(&key);
                }
            }
            // Receipt history is optional. Keep delivering the assignment list
            // even when Windows temporarily cannot update that history.
            let _ = write(&self.lists, &stored);
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const REF: &str = "https://mooc.ucas.edu.cn/work/task?courseId=C&classId=A&workId=W&answerId=0";
    const LIST: &str = "https://mooc.ucas.edu.cn/work/list?courseId=C&classId=A";

    #[test]
    fn session_stamps_are_sorted_uppercase_and_require_cookies() {
        let a = "a\t/\tname\tvalue".to_owned();
        let b = "b\t/x\tkey\tother".to_owned();
        let value = hash_cookie_fields(vec![b.clone(), a.clone()]).unwrap();
        assert_eq!(
            Some(value.clone()),
            hash_cookie_fields(vec![a.clone(), b.clone()])
        );
        assert_eq!(value, format!("{:X}", Sha256::digest(format!("{a}\n{b}"))));
        assert_eq!(hash_cookie_fields(vec![]), None);
    }

    #[test]
    fn observations_are_exclusive_to_one_host_and_expire_after_one_day() {
        let now = 1_800_000_000_000;
        let stamp = "A".repeat(64);
        for time in [now - MAX_AGE, now] {
            assert!(observation(REF, &format!("{time}\t{stamp}\t{LIST}"), now).is_some());
        }
        for time in [0, now + 1, now - MAX_AGE - 1] {
            assert!(observation(REF, &format!("{time}\t{stamp}\t{LIST}"), now).is_none());
        }
        let cross_host = LIST.replace("mooc.ucas.edu.cn", "i.chaoxing.com");
        assert!(observation(REF, &format!("{now}\t{stamp}\t{cross_host}"), now).is_none());
        let wrong_class = LIST.replace("classId=A", "classId=B");
        assert!(observation(REF, &format!("{now}\t{stamp}\t{wrong_class}"), now).is_none());
        let legacy = "https://mooc.ucas.edu.cn/work/list?page=1";
        assert!(observation(REF, &format!("{now}\t{stamp}\t{legacy}"), now).is_some());
        assert!(observation(REF, &format!("{now}\t{stamp}\t{LIST}\textra"), now).is_none());
    }

    #[test]
    fn task_needs_a_matching_signed_route_and_ambiguous_answers_do_not_win() {
        let task = Route::work(REF).unwrap();
        let mut routes = Routes::new();
        assert!(direct_target(REF, &task, &routes).is_none());
        routes.insert(REF.to_owned(), REF.replace("workId=W", "workId=Z"));
        assert!(direct_target(REF, &task, &routes).is_none());
        let signed = format!("{REF}&sig=synthetic");
        routes.insert(REF.to_owned(), signed.clone());
        assert_eq!(direct_target(REF, &task, &routes).unwrap().address, signed);
        let detail = REF.replace("/task", "/detail");
        assert_eq!(
            direct_target(&detail, &Route::work(&detail).unwrap(), &routes)
                .unwrap()
                .address,
            detail
        );
        let answer = REF.replace("answerId=0", "answerId=1");
        let first = choose_issued(None, &answer, "first", 10);
        let newest = choose_issued(first, &answer, "second", 20).unwrap();
        assert_eq!(newest.target.address, "second");
        let other = REF.replace("answerId=0", "answerId=2");
        assert!(choose_issued(Some(newest), &other, "other", 30).is_none());
    }

    #[test]
    fn dpapi_round_trip_keeps_the_old_entropy_and_discards_invalid_routes() {
        let directory = std::env::temp_dir().join(format!(
            "easyddl-synthetic-links-{}-{}",
            std::process::id(),
            now_ms()
        ));
        fs::create_dir(&directory).unwrap();
        let links = WorkLinks::new(&directory);
        let signed = format!("{REF}&sig=synthetic");
        let observation = format!("{}\t{}\t{LIST}", now_ms(), "F".repeat(64));
        let targets = Routes::from([
            (REF.to_owned(), signed.clone()),
            (REF.replace("workId=W", "workId=Z"), signed.clone()),
        ]);
        links
            .save(
                targets,
                Routes::from([(REF.to_owned(), observation.clone())]),
            )
            .unwrap();
        let encrypted = fs::read(&links.routes).unwrap();
        assert!(!encrypted
            .windows(signed.len())
            .any(|s| s == signed.as_bytes()));
        let legacy = read_protected_text(&links.routes, b"EasyDdl.CourseWorkLinks.v1").unwrap();
        assert_eq!(
            serde_json::from_str::<Routes>(&legacy).unwrap(),
            Routes::from([(REF.to_owned(), signed)])
        );
        assert_eq!(read(&links.lists).get(REF), Some(&observation));
        fs::write(&links.routes, b"invalid").unwrap();
        assert!(read(&links.routes).is_empty());
        fs::remove_file(links.routes).unwrap();
        fs::remove_file(links.lists).unwrap();
        fs::remove_dir(directory).unwrap();
    }
}
