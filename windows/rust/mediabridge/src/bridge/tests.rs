use super::*;
use crate::IMAGE_LIMIT;

const URL: &str = "http://i.chaoxing.com:80/course-file?id=1#view";
const OUTPUT: &str = r"C:\staging\附件";

fn args(parts: &[&str]) -> Vec<String> {
    parts.iter().map(|s| (*s).to_owned()).collect()
}

#[test]
fn invalid_inputs_fail_before_opening_any_view() {
    assert_eq!(run(&[]), None);
    assert_eq!(run(&args(&["assignment"])), None);
    for command in [
        vec!["course-media"],
        vec!["course-media", "read", "profile", URL, OUTPUT],
        vec!["course-media", "preview", "profile", URL, "1"],
        vec!["course-media", "preview", "profile", URL, "0", "1"],
        vec!["course-media", "preview", "profile", URL, "123", "-1"],
        vec!["course-media", "preview", "profile", URL, "invalid", "1"],
        vec!["course-media", "image", "", URL, OUTPUT],
        vec!["course-media", "image", "profile", URL, OUTPUT, "extra"],
        vec!["course-media", "download", "profile", URL, "relative.txt"],
        vec![
            "course-media",
            "download",
            "profile",
            "https://outside.invalid/",
            OUTPUT,
        ],
        vec![
            "course-media",
            "download-preview",
            "profile",
            "file:///x",
            OUTPUT,
        ],
    ] {
        assert_eq!(run(&args(&command)), Some(2));
    }
}

#[test]
fn preview_is_embedded_read_only_and_emits_the_legacy_ready_line() {
    let (options, media) = parse(
        &args(&["preview", "profile", URL, "4294967297", "33"]),
        Some("44"),
    )
    .unwrap();
    assert!(options.visible && options.stdin && options.read_only && options.locked);
    assert!(!options.messages && !options.dialogs);
    assert_eq!(options.parent, Some((4294967297, 33)));
    assert_eq!(options.parent_pid, None);
    assert_eq!(options.timeout_ms, 18000);
    assert_eq!(
        media.target.as_str(),
        "https://i.chaoxing.com/course-file?id=1#view"
    );
    assert!(media.output().is_none());
    let mut out = Vec::new();
    announce(&mut out).unwrap();
    assert_eq!(out, b"MEDIA_READY\r\n");
}

#[test]
fn hidden_modes_have_separate_limits_and_cancel_on_drop() {
    for (mode, limit) in [
        ("download", DOWNLOAD_LIMIT),
        ("image", IMAGE_LIMIT),
        ("download-preview", DOWNLOAD_LIMIT),
    ] {
        let (options, media) = parse(&args(&[mode, "profile", URL, OUTPUT]), Some("44")).unwrap();
        assert!(!options.visible && !options.stdin && options.parent.is_none());
        assert_eq!(options.parent_pid, Some(44));
        assert!(options.locked && options.read_only && !options.messages && !options.dialogs);
        assert_eq!(options.timeout_ms, 120000);
        assert_eq!(media.output(), Some((Path::new(OUTPUT), limit)));
        if let Mode::Copy(task) = &media.mode {
            assert_eq!(
                task.referer.as_str(),
                "https://i.chaoxing.com/course-file?id=1"
            );
            let worker = Arc::clone(task);
            assert!(!worker.canceled.load(Ordering::Acquire));
            drop(media);
            assert!(worker.canceled.load(Ordering::Acquire));
        } else {
            assert_eq!(mode, "download-preview");
        }
    }
}

#[test]
fn preview_allows_only_approved_frames_and_bounded_https_downloads() {
    let allowed = "https://pan.mooc.ucas.edu.cn/file";
    assert!(embedded(allowed));
    assert!(embedded("about:blank"));
    assert!(embedded("blob:https://i.chaoxing.com/media"));
    let download = |url: &str, total| {
        allowed_download(&Download {
            url: url.into(),
            total,
        })
    };
    assert!(download(allowed, -1));
    assert!(!download(allowed, -2));
    assert!(download(allowed, DOWNLOAD_LIMIT as i64));
    assert!(!download(allowed, DOWNLOAD_LIMIT as i64 + 1));
    for url in [
        "file:///x",
        "blob:https://outside.invalid/x",
        "javascript:void(0)",
        "http://chaoxing.com/insecure",
        "https://outside.invalid/",
        "https://u@chaoxing.com/",
        "data:text/html,test",
        "https://chaoxing.com:1234/doc",
    ] {
        assert!(!embedded(url), "{url}");
        assert!(!download(url, 1), "{url}");
    }
}

#[test]
fn click_is_bound_to_a_validated_button_and_upgrades_http() {
    let script = click_script("http://chaoxing.com/file?a=1").unwrap();
    assert!(script.contains("a.href !== \"http://chaoxing.com/file?a=1\""));
    assert!(script.contains("a.href = \"https://chaoxing.com/file?a=1\""));
    assert!(script.contains("a.removeAttribute('target')"));
    assert!(click_script("javascript:alert(1)").is_none());
    assert!(click_script("https://outside.invalid/").is_none());
    assert!(click_script("https://u@chaoxing.com/").is_none());
}
