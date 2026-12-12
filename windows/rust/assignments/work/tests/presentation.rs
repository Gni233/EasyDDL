use easyddl_domain::Work;
use easyddl_work::{
    attachments as files, available, has_assignment_content, media, Section, WorkBrief,
};
use serde_json::json;

const REFERENCE: &str = "https://mooc.mooc.ucas.edu.cn/work/task?courseId=17&clazzId=21&workId=8";
const LINK: &str = "https://mooc.mooc.ucas.edu.cn/resource/lab.zip";
const PICTURE: &str = "https://pu.ananas.chaoxing.com/photo.png";

#[test]
fn strips_only_platform_headings_and_completed_metadata_rows() {
    let title = "练习 1";
    let mut brief = WorkBrief {
        overview: concat!(
            "练习　1\r\n题量: 1 满分: 100\r\n作答时间:12-02 20:33至12-06 17:00\n",
            "开放时间：2026年6月2日 12:03:01 ～ 本周三 18:11\n",
            "发布时间: 昨晚请核对通知\n",
            "提交状态：已提交\u{2028}1. （问答题，10分）写出证明。\n",
            "满分: 100，请附源代码。\n  作答时间：请以老师发的通知为准。"
        )
        .into(),
        prompts: "作业题目\n1. (简答题，10分) 写出证明。\n\n\n2、（判断题）给出理由。".into(),
        ..Default::default()
    };
    let (overview, prompts) = brief.sections(title);
    assert_eq!(prompts, "1. 写出证明。\n\n2、 给出理由。");
    assert_eq!(
        overview,
        "发布时间: 昨晚请核对通知\n满分: 100，请附源代码。\n  作答时间：请以老师发的通知为准。"
    );
    assert_eq!(brief.display_overview(title), overview);
    brief.prompts =
        "作业题目：\r1. (简答题)\r写出推导过程。\n\n2. （计算题，10分）给出结果。".into();
    assert_eq!(brief.display_prompts(), "写出推导过程。\n\n2. 给出结果。");
}

#[test]
fn distinguishes_preview_data_from_a_complete_body() {
    let mut work = Work {
        overview: "题量: 1 满分: 100\n作答时间: 11-24 21:06 至 12-06 23:00".into(),
        ..Default::default()
    };
    assert!(!available(&work, "练习"));
    work.prompts = "1. (简答题)".into();
    assert!(available(&work, "练习"));
    assert!(!has_assignment_content(&work, "练习"));
    work.prompts.clear();
    work.attachments = "teacher.docx".into();
    assert!(available(&work, "练习"));
    assert!(!has_assignment_content(&work, "练习"));
    work.overview.push_str("\n请写出证明。");
    assert!(has_assignment_content(&work, "练习"));
    assert!(WorkBrief::from(&work).has_assignment_content("练习"));
}

#[test]
fn excerpts_are_deduplicated_and_truncate_by_code_point() {
    let long = "📚".repeat(110);
    let brief = WorkBrief {
        overview: format!("题目要求\n题目要求\n{long}人\n另一行"),
        prompts: "第一段\n换行\n  \n第二段\n\n第二段\n\n第三段".into(),
        attachments: "练习题.docx\r\n练习题.docx\n2\n3\n4\n5".into(),
    };
    assert_eq!(
        brief.excerpt(Section::Overview, "练习"),
        format!("题目要求\n{long}…\n其余内容可在详情查看。")
    );
    assert_eq!(
        brief.excerpt(Section::Prompts, "练习"),
        "第一段 换行\n第二段\n其余内容可在详情查看。"
    );
    assert_eq!(
        brief.excerpt(Section::Attachments, "练习"),
        "练习题.docx\n2\n3\n4\n其余内容可在详情查看。"
    );
    assert_eq!(Section::Prompts.label(), "作业题目");
}

#[test]
fn validates_per_file_and_prefers_first_usable_duplicate() {
    let stored = files::from_page(
        &json!({
            "files":[
                {"name":"lab.zip","href":"javascript:alert(1)"},
                {"name":"lab.zip","size":"840 KB","href":LINK},
                {"name":"lab.zip","href":"https://elsewhere.example/bad.zip"},
                {"name":"\u{202e}manual.pdf","size":"unknown","href":"javascript:alert(1)"},
                {"name":"teacher.docx","size":"23.06 KiB","embedId":"example123"},
                {"name":"fake.pdf","embedId":"example123?extra=1"},
                {"name": "📕".repeat(121)}
            ]
        }),
        "old.zip",
    );
    assert!(stored.starts_with("easyddl-files:2\n"));
    let rows = files::read(&stored);
    assert_eq!(rows.len(), 4);
    assert_eq!(rows[0].href, LINK);
    assert_eq!(rows[0].metadata(), "ZIP · 840 KB");
    assert_eq!(rows[1].metadata(), "PDF");
    assert!(rows[1].href.is_empty());
    assert_eq!(rows[2].metadata(), "DOCX · 23.06 KiB");
    assert_eq!(rows[2].embed_id, "example123");
    assert!(rows[3].embed_id.is_empty());
    assert_eq!(files::prefer("legacy.txt", &stored), stored);
    assert_eq!(files::read(&stored.replace("files:2", "files:1")), rows);
    assert!(files::read("easyddl-files:3\n{invalid").is_empty());
    assert_eq!(
        files::from_page(&json!({"attachmentsScanned":true}), "legacy.txt"),
        "legacy.txt"
    );
}

#[test]
fn accepts_numeric_object_ids_from_older_json_serializers() {
    let encoded = files::from_page(
        &json!({"files":[
            {"name":"sample.txt","embedId":12345678},
            {"name":"invalid.txt","embedId":{"value":"12345678"}}
        ]}),
        "",
    );
    let rows = files::read(&encoded);
    assert_eq!(rows[0].embed_id, "12345678");
    assert!(rows[1].embed_id.is_empty());
}

#[test]
fn merge_full_scan_preserves_preexisting_filenames_and_new_illustrations() {
    let legacy = "old.docx\nmanual.pdf";
    let stored = files::from_page(
        &json!({
            "files":[], "attachmentsScanned":true,
            "images":[
                {"image":PICTURE,"caption":" 示意图 "},
                {"image":PICTURE,"caption":"重复"},
                {"image":"https://unrelated.example/photo.png"}
            ]
        }),
        "",
    );
    assert!(files::scanned(&stored));
    let work = Work {
        attachments: stored.clone(),
        ..Default::default()
    };
    assert!(has_assignment_content(&work, ""));
    assert!(available(&work, ""));
    for merged in [
        files::prefer(legacy, &stored),
        files::prefer(&stored, legacy),
    ] {
        let (rows, images) = files::read_all(&merged);
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].metadata(), "DOCX");
        assert_eq!(images.len(), 1);
        assert_eq!(images[0].href, PICTURE);
        assert_eq!(images[0].caption, "示意图");
        assert!(files::scanned(&merged));
    }
    let empty = files::from_page(&json!({"attachmentsScanned": true, "files":[]}), "");
    assert!(files::scanned(&empty));
    assert!(!available(
        &Work {
            attachments: empty,
            ..Default::default()
        },
        ""
    ));
}

#[test]
fn limits_records_and_serialized_utf16_length_without_partial_json() {
    let rows: Vec<_> = (0..60)
        .map(|i| json!({"name":format!("{i}.txt")}))
        .collect();
    let images: Vec<_> = (0..24)
        .map(|i| json!({"image":format!("{PICTURE}?x={i}"), "caption":"📖".repeat(520)}))
        .collect();
    let stored = files::from_page(
        &json!({"files":rows,"images":images,"attachmentsScanned":true}),
        "",
    );
    let (files, graphics) = files::read_all(&stored);
    assert_eq!(files.len(), 24);
    assert!((1..24).contains(&graphics.len()));
    assert!(stored.encode_utf16().count() <= files::LIMIT);
    assert_eq!(graphics[0].caption.chars().count(), 520);
    let legacy = (0..45)
        .map(|n| n.to_string())
        .collect::<Vec<_>>()
        .join("\n");
    assert_eq!(files::read(&legacy).len(), 24);
}

#[test]
fn validates_authority_and_restricts_untrusted_redirect_hosts() {
    for invalid in [
        "javascript:alert(1)",
        "file:///C:/example",
        "https://mooc.mooc.ucas.edu.cn:1443/work",
        "https://@mooc.mooc.ucas.edu.cn/work",
        "https://u@cs.mooc.ucas.edu.cn/work",
        "https://cs.mooc.ucas.edu.cn.invalid/work",
        "https://cs.mooc.ucas.edu.cn\\evil",
        "https://mooc.mooc.ucas.edu.cn/login",
        "https://cs.mooc.ucas.edu.cn/work/%-",
        "https://evil.example/image.jpg",
        "https://passport.chaoxing.com/download",
    ] {
        assert!(files::safe_url(invalid).is_empty(), "{invalid}");
        assert!(media::address(invalid).is_empty(), "{invalid}");
    }
    let cloud = "https://pan.mooc.ucas.edu.cn/file";
    assert!(files::safe_url(cloud).is_empty());
    assert_eq!(media::address(cloud), cloud);
    assert!(files::safe_url("http://cs.mooc.ucas.edu.cn/download/item").is_empty());
    assert_eq!(
        media::address("http://cs.mooc.ucas.edu.cn/download/item"),
        "https://cs.mooc.ucas.edu.cn/download/item"
    );
    assert!(files::safe_url(&format!("{LINK}?{}", "📂".repeat(1100))).is_empty());
}

#[test]
fn previews_only_supported_types_and_encodes_untrusted_names() {
    let mut file = files::File {
        name: "作业 格式&1.docx".into(),
        embed_id: "example123".into(),
        ..Default::default()
    };
    assert!(media::downloadable(&file));
    assert!(media::previewable(&file));
    let preview = media::preview(REFERENCE, &file);
    assert!(preview.starts_with("https://mooc.mooc.ucas.edu.cn/mooc-ans/ueditorupload/read?objectId=example123&fileOriName="));
    assert!(preview.contains("%20") && preview.contains("%26"));
    assert!(media::preview("https://unrelated.example/work", &file).is_empty());
    file.embed_id = "x&evil=y".into();
    assert!(media::preview(REFERENCE, &file).is_empty());
    assert!(!media::downloadable(&file));
    file.href = LINK.into();
    assert!(media::downloadable(&file));
    assert!(!media::previewable(&file));
    file.name = "diagram.PNG".into();
    assert!(media::previewable(&file));
}

#[test]
fn sanitizes_windows_device_names_traversal_and_long_unicode() {
    assert_eq!(media::filename("  con.TXT... "), "_con.TXT");
    assert_eq!(media::filename("Lpt3"), "_Lpt3");
    assert_eq!(media::filename("CONOUT$.pdf"), "_CONOUT$.pdf");
    assert_eq!(media::filename("conin$"), "_conin$");
    assert_eq!(media::filename(&format!("con{}x", " ".repeat(180))), "_con");
    assert_eq!(
        media::filename(&format!("Nul.{}", "x".repeat(200))).len(),
        180
    );
    assert_eq!(media::filename("Lpt¹ .txt"), "_Lpt¹ .txt");
    assert_eq!(media::filename("...."), "attachment");
    assert_eq!(media::filename(r"a\b/c:d?.*"), "a_b_c_d_._");
    assert_eq!(media::filename(&"📙".repeat(100)), "📙".repeat(90));
}
