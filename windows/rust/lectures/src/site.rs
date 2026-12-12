use url::Url;

pub const ORIGIN: &str = "https://jwxk.ucas.ac.cn";
pub const SCHEDULE: &str = "https://jwxk.ucas.ac.cn/course/personSchedule";
pub const LOGIN: &str = "https://sep.ucas.ac.cn/portal/site/226/821";

pub fn lectures(humanities: bool) -> &'static str {
    if humanities {
        "https://jwxk.ucas.ac.cn/subject/humanityLecture"
    } else {
        "https://jwxk.ucas.ac.cn/subject/lecture"
    }
}

fn selection_host(host: &str) -> bool {
    matches!(
        host,
        "jwxk.ucas.ac.cn" | "xkcts.ucas.ac.cn" | "xkgo.ucas.ac.cn"
    )
}

fn official(address: &str) -> Option<Url> {
    // The URL standard allows empty userinfo, backslash separators and
    // whitespace cleanup. A login redirect should not require any of them.
    if address.contains(['\\', '\0'])
        || address
            .chars()
            .any(|ch| ch.is_control() || ch.is_whitespace())
    {
        return None;
    }
    let (scheme, rest) = address.split_once("://")?;
    let authority = rest.split(['/', '?', '#']).next()?;
    if !scheme.eq_ignore_ascii_case("https")
        || authority.is_empty()
        || !authority.is_ascii()
        || authority.contains(['@', '%'])
    {
        return None;
    }
    let url = Url::parse(address).ok()?;
    let host = url.host_str()?;
    if selection_host(host)
        || matches!(
            host,
            "sep.ucas.ac.cn"
                | "sep.ucas.edu.cn"
                | "passport.ucas.ac.cn"
                | "pass.ucas.ac.cn"
                | "passport.escience.cn"
        )
    {
        Some(url)
    } else {
        None
    }
}

pub fn trusted(address: &str) -> bool {
    official(address).is_some()
}

fn selection_url(address: &str) -> Option<Url> {
    official(address).filter(|url| url.host_str().is_some_and(selection_host))
}

pub fn selection_site(address: &str) -> bool {
    selection_url(address).is_some()
}

/// Resolve a fixed selection-site destination on the signed-in school host.
/// Never carry a login ticket or a fragment from an earlier page forward.
pub fn on_site(address: &str, destination: &str) -> String {
    match (selection_url(address), selection_url(destination)) {
        (Some(mut base), Some(target)) => {
            base.set_query(None);
            base.set_fragment(None);
            base.set_path(target.path());
            base.into()
        }
        _ => destination.to_owned(),
    }
}

pub fn same_path(address: &str, target: &str) -> bool {
    match (selection_url(address), selection_url(target)) {
        (Some(here), Some(expected)) => here.path() == expected.path(),
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn selection_hosts_are_separate_from_login_hosts() {
        assert!(trusted(LOGIN));
        assert!(!selection_site(LOGIN));
        assert!(trusted("https://passport.escience.cn/"));
        assert!(trusted("https://sep.ucas.edu.cn/login"));
        assert!(trusted("https://pass.ucas.ac.cn/auth"));
        assert!(trusted("https://passport.ucas.ac.cn/"));
        assert!(selection_site("https://XKGO.ucas.ac.cn/"));
        assert_eq!(lectures(true), format!("{ORIGIN}/subject/humanityLecture"));
        assert_eq!(lectures(false), format!("{ORIGIN}/subject/lecture"));
        let address = "https://xkcts.ucas.ac.cn:8443/main?example=123#test";
        assert_eq!(
            on_site(address, SCHEDULE),
            "https://xkcts.ucas.ac.cn:8443/course/personSchedule"
        );
        assert_eq!(on_site(LOGIN, SCHEDULE), SCHEDULE);
        assert!(same_path(
            "https://xkgo.ucas.ac.cn/subject/lecture?example=1",
            lectures(false)
        ));
        assert!(!same_path(lectures(true), lectures(false)));
        assert!(!same_path(
            "https://sep.ucas.ac.cn/subject/lecture",
            lectures(false)
        ));
    }

    #[test]
    fn navigation_rejects_credentials_and_lookalikes() {
        for address in [
            "",
            "http://jwxk.ucas.ac.cn/subject/lecture",
            "https://jwxk.ucas.ac.cn.example.org",
            "https://jwxk.ucas.ac.cn@example.org/",
            "https://user:pass@jwxk.ucas.ac.cn/",
            "https://@jwxk.ucas.ac.cn/",
            "https://%6awxk.ucas.ac.cn/",
            "https://jwxk.ucas.ac.cn\\@example.org",
            "https:////jwxk.ucas.ac.cn/",
            "https://jwxk.ucas.ac.cn\n",
            "file:///jwxk.ucas.ac.cn",
            "javascript:void(0)",
        ] {
            assert!(!trusted(address), "{address}");
            assert!(!selection_site(address));
            assert!(!same_path(address, lectures(false)));
        }
    }
}
