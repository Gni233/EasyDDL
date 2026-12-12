use url::Url;

pub(crate) const HOME: &str = "https://i.chaoxing.com/";
pub(crate) const UCAS_LOGIN: &str = "https://sep.ucas.ac.cn/d_index/Z2tkenhfbG9jYWw=/";
pub(crate) const UCAS_COURSES: &str = "https://mooc.ucas.edu.cn/courselist/mycourse";
pub(crate) const UCAS_PASSPORT: &str = "passport.mooc.ucas.edu.cn";
const UCAS_LEGACY: &str = "ecourse.ucas.ac.cn";
const UCAS: &str = "mooc.ucas.edu.cn";

/// The URL parser also accepts malformed input such as "https:host", embedded
/// newlines and backslashes. Reject those before a string reaches WebView2.
fn web_url(address: &str) -> Option<Url> {
    let (scheme, rest) = address.split_once("://")?;
    if !(scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http"))
        || address.chars().any(char::is_control)
        || address.contains('\\')
        || address.trim() != address
    {
        return None;
    }
    let authority = rest.split(['/', '?', '#']).next()?;
    if authority.is_empty() || authority.contains(['@', '%']) {
        return None;
    }
    let url = Url::parse(address).ok()?;
    (url.host_str()
        .is_some_and(|h| !h.starts_with('.') && !h.contains(".."))
        && url.username().is_empty()
        && url.password().is_none())
    .then_some(url)
}

fn https_url(address: &str) -> Option<Url> {
    web_url(address).filter(|u| u.scheme() == "https" && u.port().is_none())
}

pub(crate) fn is_web_page(address: &str) -> bool {
    web_url(address).is_some_and(|u| u.scheme() == "https")
}

pub(crate) fn display_address(address: &str) -> String {
    web_url(address)
        .map(|u| u[..url::Position::AfterPath].to_owned())
        .unwrap_or_default()
}

pub(crate) fn host(address: &str) -> Option<String> {
    web_url(address)?.host_str().map(ToOwned::to_owned)
}

fn chaoxing(host: &str) -> bool {
    host == "chaoxing.com" || host.ends_with(".chaoxing.com")
}

fn media_host(host: &str) -> bool {
    chaoxing(host) || host == UCAS || host.ends_with(".mooc.ucas.edu.cn")
}

fn is_ucas_host(host: &str) -> bool {
    matches!(host, UCAS | "mooc.mooc.ucas.edu.cn")
}

fn sep_host(host: &str) -> bool {
    matches!(host, "sep.ucas.ac.cn" | "sep.ucas.edu.cn")
}

pub(crate) fn is_sep(address: &str) -> bool {
    https_url(address).is_some_and(|u| u.host_str().is_some_and(sep_host))
}

pub(crate) fn is_campus(address: &str) -> bool {
    web_url(address)
        .as_ref()
        .and_then(Url::host_str)
        .is_some_and(|h| is_ucas_host(h) || sep_host(h) || h == UCAS_PASSPORT || h == UCAS_LEGACY)
}

pub(crate) fn is_catalog(address: &str) -> bool {
    https_url(address).is_some_and(|u| {
        u.path().to_ascii_lowercase().starts_with("/courselist/")
            || (u.host_str() == Some("i.chaoxing.com") && u.path() == "/base")
    })
}

pub(crate) fn is_portal(address: &str) -> bool {
    https_url(address)
        .is_some_and(|u| u.host_str() == Some(UCAS) && matches!(u.path(), "/portal" | "/portal/"))
}

pub(crate) fn session_page(address: &str) -> bool {
    is_portal(address)
        || https_url(address).is_some_and(|u| {
            u.host_str() == Some(UCAS)
                && matches!(
                    u.path().to_ascii_lowercase().as_str(),
                    "/courselist/mycourse" | "/courselist/mycourse/"
                )
        })
}

/// Web resources can be served by provider subdomains that are not study pages.
pub fn is_provider(address: &str) -> bool {
    provider_url(address).is_some()
}

pub(crate) fn provider_url(address: &str) -> Option<Url> {
    https_url(address).filter(|u| u.host_str().is_some_and(|h| media_host(h) || sep_host(h)))
}

/// Background scans must stop at sign-in, including sign-in paths on study hosts.
pub fn is_official(address: &str, allow_login: bool) -> bool {
    let Some(u) = https_url(address) else {
        return false;
    };
    let h = u.host_str().unwrap_or_default();
    if sep_host(h) || h == UCAS_PASSPORT {
        return allow_login;
    }
    if !is_ucas_host(h) && !chaoxing(h) {
        return false;
    }
    if allow_login {
        return true;
    }
    let path = u.path().to_ascii_lowercase();
    !h.starts_with("passport")
        && !h.starts_with("sso.")
        && !h.starts_with("cas.")
        && !["login", "signin", "captcha", "passport"]
            .iter()
            .any(|marker| path.contains(marker))
}

/// Accept only course media hosts. In particular, SEP is never a media source.
pub fn secure_media_url(address: &str) -> Option<Url> {
    let mut u = web_url(address)?;
    if u.port().is_some() || !media_host(u.host_str()?) {
        return None;
    }
    u.set_scheme("https").ok()?;
    Some(u)
}

fn upgrade(mut u: Url) -> Option<Url> {
    if u.port().is_some() {
        return None;
    }
    u.set_scheme("https").ok()?;
    if u.host_str()? == UCAS_LEGACY {
        u.set_host(Some(UCAS)).ok()?;
    }
    Some(u)
}

fn campus_return(value: &str) -> Option<String> {
    let target = upgrade(web_url(value)?)?;
    is_ucas_host(target.host_str()?).then(|| target.into())
}

/// Return a replacement only when the current navigation needs upgrading.
/// Preserve provider-issued parameters and the course-specific campus return URL.
pub fn secure_target(address: &str) -> Option<String> {
    let original = web_url(address)?;
    let mut target = upgrade(original.clone())?;
    if matches!(
        target.host_str(),
        Some("passport2.chaoxing.com" | UCAS_PASSPORT)
    ) && target.path() == "/login"
    {
        let pairs: Vec<_> = target.query_pairs().into_owned().collect();
        let mut fids = pairs.iter().filter(|(k, _)| k.eq_ignore_ascii_case("fid"));
        let mut refers = pairs
            .iter()
            .filter(|(k, _)| k.eq_ignore_ascii_case("refer"));
        let refer = refers.next().map(|(_, v)| v.as_str()).unwrap_or_default();
        if fids.next().is_some_and(|(_, v)| v == "35014")
            && fids.next().is_none()
            && refers.next().is_none()
        {
            let replacement = if refer.trim().is_empty() {
                Some(UCAS_COURSES.to_owned())
            } else {
                campus_return(refer)
            };
            if let Some(destination) = replacement {
                target.set_host(Some(UCAS_PASSPORT)).ok()?;
                if refer != destination {
                    let mut query = target.query_pairs_mut();
                    query.clear();
                    let mut replaced = false;
                    for (key, value) in &pairs {
                        if key.eq_ignore_ascii_case("refer") {
                            query.append_pair("refer", &destination);
                            replaced = true;
                        } else {
                            query.append_pair(key, value);
                        }
                    }
                    if !replaced {
                        query.append_pair("refer", &destination);
                    }
                }
            }
        }
    }
    (target != original).then(|| target.into())
}

/// An SEP portal may place the signed redirect in a frame or a new window.
pub(crate) fn campus_handoff(current: &str, address: &str) -> Option<String> {
    if !is_sep(current) {
        return None;
    }
    let secure = secure_target(address).unwrap_or_else(|| address.to_owned());
    (is_official(&secure, true) && is_campus(&secure) && !is_sep(&secure)).then_some(secure)
}

pub(crate) fn valid_id(value: &str) -> bool {
    (1..=100).contains(&value.len())
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-'))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn provider_and_login_boundaries() {
        for page in [
            HOME,
            UCAS_COURSES,
            "https://mooc.mooc.ucas.edu.cn/a",
            "https://m.chaoxing.com:443/work/list",
        ] {
            assert!(is_official(page, false));
            assert!(is_provider(page));
        }
        for login in [
            UCAS_LOGIN,
            "https://sep.ucas.edu.cn/",
            "https://passport.mooc.ucas.edu.cn/",
            "https://passport2.chaoxing.com/",
            "https://sso.chaoxing.com/",
            "https://cas.chaoxing.com/",
            "https://mooc.ucas.edu.cn/LogIn/",
            "https://i.chaoxing.com/captcha",
        ] {
            assert!(is_official(login, true));
            assert!(!is_official(login, false));
        }
        for invalid in [
            "javascript:alert(1)",
            "http://chaoxing.com/",
            "https://chaoxing.com.invalid/",
            "https://x..chaoxing.com/",
            "https://%63haoxing.com/",
            "https://chaoxing.com@site.invalid/",
            "https://@chaoxing.com/",
            "https://user:pwd@mooc.ucas.edu.cn/",
            "https://a.chaoxing.com:9000/",
            "https:////chaoxing.com",
            "https://chaoxing.com\\@x/",
            "https://chaoxing.com/\n",
            "https://examplemooc.ucas.edu.cn/",
        ] {
            assert!(!is_official(invalid, true));
            assert!(!is_provider(invalid));
        }
        assert!(is_provider("https://img.mooc.ucas.edu.cn/"));
        assert!(!is_official("https://img.mooc.ucas.edu.cn/", true));
        assert!(is_official("https://chaoxing.com/path?refer=login", false));
        assert_eq!(
            display_address("https://chaoxing.com/a?secret=1#b"),
            "https://chaoxing.com/a"
        );
    }

    #[test]
    fn course_redirects_upgrade_once_and_keep_campus_origin() {
        let original = "http://ecourse.ucas.ac.cn:80/portal?token=a%2Bb#course";
        let secure = secure_target(original).unwrap();
        assert_eq!(secure, "https://mooc.ucas.edu.cn/portal?token=a%2Bb#course");
        assert_eq!(secure_target(&secure), None);
        assert_eq!(campus_handoff(UCAS_LOGIN, original), Some(secure));
        assert!(campus_handoff("https://sep.ucas.edu.cn/", UCAS_COURSES).is_some());
        for other in [
            HOME,
            UCAS_LOGIN,
            "https://untrusted.invalid/",
            "https://evil.mooc.ucas.edu.cn/",
        ] {
            assert!(campus_handoff(UCAS_LOGIN, other).is_none());
        }
        assert!(campus_handoff(HOME, UCAS_COURSES).is_none());
    }

    #[test]
    fn campus_passport_rewrites_only_valid_fid_and_return() {
        for (url, expected) in [
            ("https://passport2.chaoxing.com/login?fid=35014&x=a%2Bb", UCAS_COURSES),
            ("http://passport.mooc.ucas.edu.cn/login?FID=35014&refer=http%3A%2F%2Fecourse.ucas.ac.cn%2Fwork%2Flist%3Fid%3D42&x=a%2Bb",
             "https://mooc.ucas.edu.cn/work/list?id=42"),
        ] {
            let changed = secure_target(url).unwrap();
            let changed = Url::parse(&changed).unwrap();
            assert_eq!(changed.host_str(), Some(UCAS_PASSPORT));
            assert!(changed.query_pairs().any(|(k,v)| k == "refer" && v == expected));
            assert!(changed.query_pairs().any(|(k,v)| k == "x" && v == "a+b"));
            assert!(secure_target(changed.as_str()).is_none());
        }
        for query in [
            "fid=123",
            "fid=35014&refer=https://outside.invalid/",
            "fid=35014&fid=55",
            "fid=35014&refer=https://mooc.ucas.edu.cn/&refer=https://outside.invalid/",
            "fid=35014&refer=https://user@mooc.ucas.edu.cn/",
        ] {
            assert!(
                secure_target(&format!("https://passport2.chaoxing.com/login?{query}")).is_none()
            );
        }
    }

    #[test]
    fn media_uses_narrower_hosts_and_upgrades_http() {
        let address = "http://img.mooc.ucas.edu.cn:80/photo.jpg?key=a%2Fb";
        assert_eq!(
            secure_media_url(address).unwrap().as_str(),
            "https://img.mooc.ucas.edu.cn/photo.jpg?key=a%2Fb"
        );
        for blocked in [
            UCAS_LOGIN,
            "https://sep.ucas.edu.cn/",
            "https://ecourse.ucas.ac.cn/",
            "https://user@chaoxing.com/",
            "http://i.chaoxing.com:443/",
            "https://site.invalid/",
        ] {
            assert!(secure_media_url(blocked).is_none());
        }
    }
}
