use super::*;
use crate::{Attachment, Image};
use std::{
    io::Write,
    time::{Duration, Instant},
};
use tempfile::tempdir;

fn fixture_image(href: &str) -> Image {
    Image {
        href: href.into(),
        caption: "图".into(),
        state: ImageState::Loading,
    }
}

fn fixture_file(source: &str, via_preview: bool) -> Attachment {
    Attachment {
        name: "练习.pdf".into(),
        metadata: "PDF".into(),
        suggested_name: "练习.pdf".into(),
        previewable: via_preview,
        downloadable: true,
        downloading: false,
        preview_url: String::new(),
        download_url: source.into(),
        via_preview,
    }
}

fn read_fixture(_: &Path, source: &str) -> Result<Thumbnail, String> {
    if source == "invalid" {
        return Err("模拟无效图像".into());
    }
    Ok(Thumbnail {
        width: 1,
        height: 1,
        bgra: vec![1, 2, 3, 255],
    })
}

fn write_fixture(_: &Path, source: &str, via_preview: bool, dest: &Path) -> Result<(), String> {
    if source == "fail" {
        return Err("模拟下载失败".into());
    }
    let mut output = fs::File::create_new(dest).map_err(|e| e.to_string())?;
    write!(output, "{source} {via_preview}").map_err(|e| e.to_string())
}

fn finish(media: &mut Media, view: &mut View, notices: &mut Vec<Notice>) {
    let deadline = Instant::now() + Duration::from_secs(5);
    while !media.loading.is_empty() || media.downloading() {
        media.poll(view, true, notices);
        assert!(media.loading.len() <= MAX_IMAGES);
        assert!(Instant::now() < deadline);
        thread::yield_now();
    }
}

#[test]
fn runs_only_visible_image_reads_with_bounded_concurrency_and_shared_pixels() {
    let root = tempdir().unwrap();
    let mut media = Media::new(root.path());
    media.read_image = read_fixture;
    let mut view = View {
        id: 1,
        images: (0..15).map(|i| fixture_image(&i.to_string())).collect(),
        ..Default::default()
    };
    view.images.push(fixture_image("invalid"));
    let mut notices = Vec::new();
    media.poll(&mut view, false, &mut notices);
    assert!(media.loading.is_empty());
    view.inline_title = Some("模拟平台".into());
    media.poll(&mut view, true, &mut notices);
    assert!(media.loading.is_empty());
    view.inline_title = None;
    media.poll(&mut view, true, &mut notices);
    assert_eq!(media.loading.len(), 3);
    finish(&mut media, &mut view, &mut notices);
    assert_eq!(media.cache.len(), 12);
    assert!(matches!(view.images[15].state, ImageState::Unavailable));
    assert!(view.images[..15]
        .iter()
        .all(|image| matches!(image.state, ImageState::Ready(_))));
    let (url, pixels) = media.cache.front().unwrap().clone();
    let mut next = View {
        id: 2,
        images: vec![fixture_image(&url)],
        ..Default::default()
    };
    media.bind(&mut next, &view);
    let ImageState::Ready(shared) = &next.images[0].state else {
        panic!("missing image")
    };
    assert!(Arc::ptr_eq(shared, &pixels));
    assert_eq!(media.cache.back().unwrap().0, url);
}

#[test]
fn late_image_results_never_replace_a_different_question() {
    let root = tempdir().unwrap();
    let mut media = Media::new(root.path());
    media.read_image = read_fixture;
    let mut previous = View {
        id: 1,
        images: vec![fixture_image("invalid")],
        ..Default::default()
    };
    let mut next = View {
        id: 2,
        images: vec![fixture_image("other")],
        ..Default::default()
    };
    let mut notices = Vec::new();
    media.poll(&mut previous, true, &mut notices);
    media.bind(&mut next, &previous);
    finish(&mut media, &mut next, &mut notices);
    assert!(matches!(next.images[0].state, ImageState::Ready(_)));
}

#[test]
fn explicit_downloads_reserve_target_and_preserve_source_mode_across_selection() {
    let root = tempdir().unwrap();
    let mut media = Media::new(root.path());
    media.download = write_fixture;
    let mut view = View {
        files: vec![
            fixture_file("direct", false),
            fixture_file("embedded", true),
            fixture_file("fail", false),
        ],
        ..Default::default()
    };
    let direct = root.path().join("直接.pdf");
    let embedded = root.path().join("预览.pdf");
    let failed = root.path().join("失败.pdf");
    let mut notices = Vec::new();
    assert!(media
        .download(&mut view, 0, Path::new("relative.pdf"))
        .is_err());
    media.download(&mut view, 0, &direct).unwrap();
    assert!(view.files[0].downloading && media.downloading());
    assert!(media.download(&mut view, 1, &direct).is_err());
    assert!(media.download(&mut view, 0, &embedded).is_err());
    media.download(&mut view, 1, &embedded).unwrap();
    media.download(&mut view, 2, &failed).unwrap();
    let mut next = View {
        files: vec![fixture_file("embedded", true)],
        ..Default::default()
    };
    media.bind(&mut next, &view);
    assert!(next.files[0].downloading);
    finish(&mut media, &mut next, &mut notices);
    assert!(!next.files[0].downloading);
    assert_eq!(fs::read_to_string(&direct).unwrap(), "direct false");
    assert_eq!(fs::read_to_string(&embedded).unwrap(), "embedded true");
    assert!(!failed.exists());
    assert!(notices.contains(&Notice::Status(DOWNLOAD_ERROR.into())));
    assert!(notices.contains(&Notice::Status("已下载 预览.pdf".into())));
    assert!(media.download(&mut next, 0, &direct).is_err());
}
