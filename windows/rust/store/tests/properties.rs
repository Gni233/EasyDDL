use easyddl_store::{encode_properties, parse_properties, Fields};

#[test]
fn java_reader_natural_lines_and_escapes() {
    let text = concat!(
        "\u{feff}  # comment lines ending with a slash do not join\\\r\n",
        "\t ! another \\\r",
        "k\\ ey\\:x\\=y\t = :a=b  \r",
        " \\!a : \\ \\b\\t\\r\\n\\f\\#\\\\\r\n",
        "continued=一行\\\r\n\t   #two\\\n  !three\n",
        "even = ends\\\\\n next: ok\n",
        "odd = ends\\\\\\\r  now\n",
        "  short\n=empty-key\n",
        "empty:   \r\n",
        "duplicate=old\nduplicate=new\n",
        "unicode=\\u4e2D\\u6587\\uD83D\\uDE80\n",
        "combined=\\uD83D\\\r\n  \\uDE80\n",
        "last=trailing\\"
    );
    let data = parse_properties(text.as_bytes()).unwrap();
    assert_eq!(data["k ey:x=y"], ":a=b  ");
    assert_eq!(data["!a"], " b\t\r\n\x0c#\\");
    assert_eq!(data["continued"], "一行#two!three");
    assert_eq!(data["even"], "ends\\");
    assert_eq!(data["odd"], "ends\\now");
    assert_eq!(data["next"], "ok");
    assert_eq!(data["short"], "");
    assert_eq!(data[""], "empty-key");
    assert_eq!(data["empty"], "");
    assert_eq!(data["duplicate"], "new");
    assert_eq!(data["unicode"], "中文🚀");
    assert_eq!(data["combined"], "🚀");
    assert_eq!(data["last"], "trailing");
    assert!(parse_properties(b"\\\r\n").unwrap().is_empty());
    assert_eq!(parse_properties(b"\\\n").unwrap()[""], "");
}

#[test]
fn ascii_stream_roundtrip_including_controls_and_supplementary_planes() {
    let mut fields = Fields::new();
    for key in [
        "",
        " ",
        "    ",
        "\t\n",
        "a #=b!",
        "中文🚀",
        r"\u1234",
        "==:#!",
    ] {
        fields.insert(
            key.into(),
            format!("  {key}=\\\n𝄞🚀\0\u{7f}\u{80}\u{feff}\t"),
        );
    }
    let controls = (0..=255).map(char::from).collect::<String>();
    fields.insert(controls.clone(), controls);
    fields.insert("long".into(), "行尾\\\t".repeat(6000));
    let bytes = encode_properties(&fields);
    assert!(bytes.is_ascii());
    assert_eq!(parse_properties(&bytes).unwrap(), fields);
    assert_eq!(encode_properties(&fields), bytes);
}

#[test]
fn malformed_text_is_never_lossily_replaced() {
    for invalid in [
        "k=\\u",
        "k=\\uFFF",
        "k=\\uABxF",
        "k=\\uDDDD",
        "\\uD800=x",
        "k=\\uD800\\u0061",
        "k=\\uD800\\uD800",
        "k=\\uD800x",
    ] {
        assert!(parse_properties(invalid.as_bytes()).is_err());
    }
    assert!(parse_properties(b"k=\xFF").is_err());
    assert!(parse_properties(b"! ignored \\uZZZZ\n").unwrap().is_empty());
}
