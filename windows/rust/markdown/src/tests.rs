use crate::{
    parse::{Body, Inline, Marker, Source},
    web_link, Document,
};
use easyddl_paint::Align;

fn text_of(body: &Body) -> &Inline {
    match body {
        Body::Text { text, .. } | Body::Code(text) => text,
        _ => panic!("expected text block"),
    }
}

#[test]
fn baseline_reply_keeps_alt_text_and_table_labels_without_image_requests() {
    let reply = "在 **12 月 6 日** 截止。\n\n| 学科 | 截止 |\n| --- | --- |\n| 英语 | `17:00` |\n\n![图片](https://example.test/pixel) [学校](https://example.test/) [执行](javascript:alert)";
    let doc = Document::parse(reply);
    assert_eq!(
        doc.plain(),
        "在 12 月 6 日 截止。\n学科\t截止\n英语\t17:00\n图片 学校 执行"
    );
    let blocks = &doc.0.source.blocks;
    assert_eq!(blocks.len(), 3);
    let first = text_of(&blocks[0].body);
    assert!(first.runs[0].style.bold);
    assert_eq!(&first.text[first.runs[0].range.clone()], "12 月 6 日");
    let Body::Table(table) = &blocks[1].body else {
        panic!("missing GFM table")
    };
    assert!(table.rows[1][1].runs[0].style.mono);
    let last = text_of(&blocks[2].body);
    assert_eq!(last.links.len(), 1);
    assert_eq!(last.links[0].url, "https://example.test/");
    assert_eq!(&last.text[last.links[0].range.clone()], "学校");
    assert!(!format!("{doc:?}").contains("学校"));
}

#[test]
fn unsafe_destinations_do_not_become_actions() {
    for raw in [
        "javascript:alert('x')",
        "mailto:a@example.test",
        "file:///C:/private",
        "data:text/html,hello",
        "//example.test/",
        "http:example.test",
        "http:/example.test",
        "https:///example.test",
        "https://u:p@example.test/",
        "https://user@example.test",
        "https://@example.test/",
        "https://example.test%40target/",
        "https://example.test\\@target/",
        "https://test.example\n/",
        "https://te st.example/",
        "https://t/\0a",
        "https://a\u{202e}.example",
        "https://[::1",
        "http://#example.test",
        "http://?example.test",
        "https://example.test:98765/",
    ] {
        assert!(web_link(raw).is_none(), "{raw}");
    }
    assert_eq!(
        web_link("HTTP://Example.Test#time").as_deref(),
        Some("http://example.test/#time")
    );
    assert_eq!(
        web_link("https://example.test/path?q=a&b=2").as_deref(),
        Some("https://example.test/path?q=a&b=2")
    );
    assert!(web_link("https://学校.example/入口")
        .unwrap()
        .starts_with("https://xn--"));
    assert!(web_link("https://[::1]:8433/test").is_some());
}

#[test]
fn raw_html_and_embedded_links_are_inert() {
    let source = Source::parse("<script>alert(1)</script>\n\n<a href='https://evil.example'>literal</a>\n\n![see [hidden](https://hidden.example)](https://evil.example/pixel) [no](java&#x73;cript:alert) [ok](https://safe.example)");
    let targets: Vec<_> = source
        .blocks
        .iter()
        .flat_map(|block| &text_of(&block.body).links)
        .collect();
    assert!(source.plain.contains("<script>alert(1)</script>"));
    assert!(source.plain.contains("see hidden"));
    assert!(!source.plain.contains("pixel"));
    assert_eq!(targets.len(), 1);
    assert_eq!(targets[0].url, "https://safe.example/");
}

#[test]
fn nested_formatting_uses_exact_utf8_offsets() {
    let source = Source::parse("开始 👩🏽‍💻 [课程 **重点** 和 *斜体* `A1`](https://example.test) 与 ~~旧版~~\n第二行  \n第三行");
    let p = text_of(&source.blocks[0].body);
    assert_eq!(
        p.text,
        "开始 👩🏽‍💻 课程 重点 和 斜体 A1 与 旧版\n第二行\n第三行"
    );
    assert_eq!(&p.text[p.links[0].range.clone()], "课程 重点 和 斜体 A1");
    let run = |name| {
        p.runs
            .iter()
            .find(|r| &p.text[r.range.clone()] == name)
            .unwrap()
            .style
    };
    assert!(run("重点").link && run("重点").bold);
    assert!(run("斜体").link && run("斜体").italic);
    assert!(run("A1").link && run("A1").mono);
    assert!(run("旧版").strike && !run("旧版").link);
    assert!(p
        .runs
        .windows(2)
        .all(|pair| pair[0].range.end <= pair[1].range.start));
}

#[test]
fn nested_lists_continue_their_own_numbers_and_quotes() {
    let source = Source::parse("# 计划\n\n9. 第一项\n   - [x] 做完\n   - [ ] 待做\n10. 第二项\n\n> 引用第一行\n>\n> **引用第二行**\n\n---\n\n收尾");
    let b = &source.blocks;
    assert!(matches!(b[0].body, Body::Text { level: 1, .. }));
    assert_eq!(b[1].marker, Some(Marker::Number(9)));
    assert_eq!(b[2].marker, Some(Marker::Task(true)));
    assert_eq!(b[3].marker, Some(Marker::Task(false)));
    assert_eq!(b[4].marker, Some(Marker::Number(10)));
    assert_eq!(source.lists[1].parent, Some(0));
    assert_eq!(source.lists[0].last_number, Some(10));
    assert_eq!((b[5].quote, b[6].quote, b[8].quote), (1, 1, 0));
    assert!(matches!(b[7].body, Body::Rule));
    assert!(source
        .plain
        .contains("9. 第一项\n  [x] 做完\n  [ ] 待做\n10. 第二项"));
}

#[test]
fn code_preserves_indentation_and_never_creates_actions() {
    let source = Source::parse("~~~rust\r\nfn main() {\r\n    **literal**\r\n    [link](https://example.test)\r\n}\r\n~~~\r\n\r\n    单独缩进");
    assert_eq!(source.blocks.len(), 2);
    for b in &source.blocks {
        assert!(matches!(b.body, Body::Code(_)));
        assert!(text_of(&b.body).links.is_empty());
    }
    assert_eq!(
        source.plain,
        "fn main() {\n    **literal**\n    [link](https://example.test)\n}\n单独缩进"
    );
}

#[test]
fn table_alignment_escaped_separators_and_reference_targets_survive() {
    let source = Source::parse("| 科目 | 时间 | 入口 |\n| :--- | :---: | ---: |\n| A\\|B | 17:30 | [课程][ref] |\n\n[ref]: https://example.test/item");
    let Body::Table(table) = &source.blocks[0].body else {
        panic!("missing table")
    };
    assert_eq!(table.alignment, [Align::Left, Align::Center, Align::Right]);
    assert_eq!(table.rows[1][0].text, "A|B");
    assert_eq!(table.rows[1][2].links[0].url, "https://example.test/item");
}

#[test]
fn incomplete_streaming_fragments_are_safe_to_parse() {
    let draft = "## 结果\n\n*重点 **加粗** 👋🏽* [看这里](https://example.test)\n\n|甲|乙|\n|---|---|\n|1|2|\n\n~~~rs\nfn main() { }\n~~~";
    for (end, _) in draft.char_indices() {
        let source = Source::parse(&draft[..end]);
        for block in &source.blocks {
            if let Body::Text { text, .. } = &block.body {
                assert!(text
                    .runs
                    .iter()
                    .all(|run| text.text.get(run.range.clone()).is_some()));
                assert!(text
                    .links
                    .iter()
                    .all(|link| text.text.get(link.range.clone()).is_some()));
            }
        }
    }
    assert!(Document::parse("\n\n  ").plain().is_empty());
}
