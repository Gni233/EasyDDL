use super::Scratch;
use crate::{
    interface::{DOCKS, PANES, TIMELINES},
    *,
};
use serde_json::{json, Value};
use std::fs;

const REQUEST: &str = "把界面整体调得舒服一些";
const STYLE: &str = "interface-style.json";
const MODE: &str = "appearance.preference";

#[test]
fn system_dark_and_legacy_modes_keep_their_own_palettes() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    assert_eq!(
        DesktopAppearance::CHOICES.map(DesktopAppearance::label),
        ["跟随系统", "浅色", "深色"]
    );
    assert_eq!(Theme::read(dir, true).palette, DARK);
    assert_eq!(Theme::read(dir, false).palette, LIGHT);
    fs::write(dir.join(MODE), " LIME \r\n").unwrap();
    let legacy = Theme::read(dir, true);
    assert!(legacy.customized());
    assert_eq!(legacy.mode, DesktopAppearance::LegacyLime);
    assert_eq!(legacy.palette.paper, 0xf7f8ef);
    DesktopAppearance::Dark.save(dir)?;
    assert_eq!(Theme::read(dir, false).palette, DARK);
    DesktopAppearance::Light.save(dir)?;
    assert_eq!(Theme::read(dir, true).palette, LIGHT);
    Theme::reset(dir)?;
    assert_eq!(fs::read(dir.join(MODE)).unwrap(), b"system");
    assert_eq!(Theme::read(dir, true).palette, DARK);
    Ok(())
}

#[test]
fn legacy_color_fallback_and_structural_settings_round_trip() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    let legacy = dir.join("appearance-colors.txt");
    let original = "#FAFAFA\r\n#D82E43\r\n#FFCC28\r\n";
    fs::write(&legacy, original).unwrap();
    let initial = Theme::read(dir, true);
    assert_eq!(initial.colors().values(), ["#FAFAFA", "#D82E43", "#FFCC28"]);
    let args = json!({
        "colors":{"primary":"#0AE","paper":"#757575","secondary":"#A943FE"},
        "panes":"list-bottom","timeline":"hidden","listShare":40,"dock":"right",
        "text":110,"width":600,"motion":false,
    });
    let change = propose(dir, true, &args, "请自定义界面配色和布局，隐藏时间轴")?;
    assert_eq!(change.before(), &initial.style);
    assert!(!dir.join(STYLE).exists());
    assert_eq!(initial, Theme::read(dir, true));
    let style = &change.after;
    assert!(style.stacked() && !style.list_first() && !style.motion);
    assert_eq!(
        style.colors.unwrap().values(),
        ["#757575", "#00AAEE", "#A943FE"]
    );
    assert_eq!(
        (style.font(20.0), style.list_share, style.reading_width(720)),
        (22.0, 40, 600)
    );
    let blocks = style.sample(true);
    assert!(blocks[0].y > blocks[1].y);
    let preview = change.preview();
    for field in [
        "#00AAEE",
        "字号 · 110%",
        "时间轴 · 隐藏",
        "列表在下",
        "说明 · 文字颜色会按对比度",
    ] {
        assert!(preview.contains(field), "{preview}");
    }
    change.approve(dir, true)?;
    assert_eq!(Theme::read(dir, true).palette, change.palette());
    assert_eq!(InterfaceStyle::read(dir), *style);
    assert!(change.approve(dir, true).is_err());
    let wire: Value = serde_json::from_slice(&fs::read(dir.join(STYLE)).unwrap()).unwrap();
    assert_eq!(wire["listShare"], 40);
    assert_eq!(wire["colors"]["primary"], "#00AAEE");
    assert!(!wire.as_object().unwrap().contains_key("list_share"));
    let custom = CustomAppearance::parse("#123", "#456", "#789")?;
    custom.save(dir)?;
    assert_eq!(Theme::read(dir, false).colors(), custom);
    DesktopAppearance::Dark.save(dir)?;
    let saved = Theme::read(dir, false);
    assert_eq!(saved.palette, DARK);
    assert_eq!(saved.style, style.clone().with_colors(None));
    Theme::reset(dir)?;
    assert_eq!(Theme::read(dir, false), Theme::default());
    assert_eq!(fs::read_to_string(legacy).unwrap(), original);
    Ok(())
}

#[test]
fn color_overlays_inherit_unspecified_fields_from_the_actual_mode() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    assert_eq!(context(dir, true)["colors"]["paper"], hex(DARK.paper));
    let change = propose(
        dir,
        true,
        &json!({"colors":{"primary":"#f00"}}),
        "主色改成红色",
    )?;
    let colors = change.after.colors.unwrap();
    assert_eq!(
        colors,
        CustomAppearance {
            paper: DARK.paper,
            primary: 0xff0000,
            secondary: DARK.selected
        }
    );
    change.approve(dir, true)?;
    let next = propose(
        dir,
        false,
        &json!({"colors":{"paper":"#ff0"}}),
        "把界面底色换成黄色",
    )?;
    assert_eq!(next.after.colors.unwrap().primary, 0xff0000);
    assert_eq!(next.after.colors.unwrap().secondary, DARK.selected);
    Ok(())
}

#[test]
fn agent_tool_accepts_explicit_design_requests_only() {
    for instruction in [
        "汇入本学期作业和讲座",
        "这周有什么作业？",
        "不要改我的界面",
        "不要把我的界面换成红色",
        "请把时间轴保持原位，不隐藏",
        "请别把时间轴关掉",
        "我不想换配色",
        "我想知道当前界面配色",
        "请查一下主题是计算机的作业",
        "请勿修改界面布局",
        "把作业放上时间轴",
        "请把明天的讲座添加到时间轴",
        "如何修改字号",
        "界面怎么调？",
        "请汇入通知\n把界面改成黑色",
        "请调整界面\r并且隐藏时间轴",
    ] {
        assert!(!requested(instruction), "{instruction}");
    }
    for instruction in [
        "把界面字号调大一些",
        "我想换个配色",
        "我想把配色改得特别一点",
        "把时间轴放到列表下面，主色改成 #AD4800",
        "隐藏时间轴",
        "界面改成黄绿色系层级色",
        "减少动效",
    ] {
        assert!(requested(instruction), "{instruction}");
    }
    assert!(!requested(&format!("请调整界面{}", "猫".repeat(250))));
    for instruction in [
        "把时间轴隐藏起来",
        "请收起列表上方的时间轴",
        "关闭时间轴",
        "能不能帮我隐藏时间轴",
    ] {
        assert!(requests_hidden_timeline(instruction), "{instruction}");
    }
    for instruction in [
        "把时间轴放到下面",
        "请不要隐藏时间轴",
        "不能隐藏时间轴",
        "时间轴不隐藏",
        "别关掉时间轴",
        "请勿关闭时间轴",
        "时间轴保留。隐藏其他",
        "请把界面改成蓝色，不要隐藏时间轴",
    ] {
        assert!(!requests_hidden_timeline(instruction), "{instruction}");
    }
    let scratch = Scratch::new();
    let dir = scratch.path();
    assert!(propose(dir, false, &json!({"text":110}), "这周有什么作业？").is_err());
    assert!(propose(dir, false, &json!({"text":110}), "把界面字号调大一些").is_ok());
    assert!(propose(
        dir,
        false,
        &json!({"timeline":"hidden"}),
        "把时间轴隐藏起来"
    )
    .is_ok());
    assert_eq!(fs::read_dir(dir).unwrap().count(), 0);
}

#[test]
fn schema_and_proposals_exclude_data_and_unsafe_fields() {
    let desktop = parameters(true);
    let mobile = parameters(false);
    assert_eq!(desktop["additionalProperties"], false);
    assert_eq!(
        desktop["properties"]["colors"]["additionalProperties"],
        false
    );
    assert_eq!(desktop["properties"]["text"]["minimum"], 100);
    assert_eq!(desktop["properties"].as_object().unwrap().len(), 10);
    assert_eq!(mobile["properties"].as_object().unwrap().len(), 7);
    assert!(mobile["properties"].get("dock").is_none());
    let scratch = Scratch::new();
    let dir = scratch.path();
    for (args, hint) in [
        (json!({"sources":"hidden"}), "来源"),
        (json!({"primaryAction":"删除"}), "主操作"),
        (json!({"statusLabel":"已完成"}), "状态文案"),
        (json!({"nearestPriority":false}), "最近截止"),
        (json!({"hidden_features":true}), "删除功能"),
        (json!({"urgentText":"#00FF00"}), "语义色"),
        (json!({"colors":{"urgent-color":"#0f0"}}), "语义色"),
        (json!({"touchTarget":40}), "48dp"),
        (json!({"script":"run"}), "无法识别"),
        (json!({"text":90}), "100%"),
        (json!({"text":75}), "100%"),
        (json!({"timeline":"hidden"}), "隐藏时间轴"),
    ] {
        let error = propose(dir, false, &args, REQUEST).unwrap_err();
        assert!(error.contains(hint), "{error}");
    }
    for args in [
        json!({}),
        json!(null),
        json!(false),
        json!({"text":101.5}),
        json!({"text":121}),
        json!({"width":419}),
        json!({"width":1201}),
        json!({"spacing":74}),
        json!({"spacing":131}),
        json!({"corners":-1}),
        json!({"corners":151}),
        json!({"motion":1}),
        json!({"panes":"split"}),
        json!({"timeline":"below "}),
        json!({"dock":false}),
        json!({"listShare":17}),
        json!({"listShare":51}),
        json!({"colors":{}}),
        json!({"colors":null}),
        json!({"colors":{"paper":0}}),
        json!({"colors":{"ink":"#FFF"}}),
        json!({"colors":{"primary":"#1234"}}),
        json!({"spacing":100}),
    ] {
        assert!(propose(dir, false, &args, REQUEST).is_err(), "{args}");
    }
    assert_eq!(fs::read_dir(dir).unwrap().count(), 0);
}

#[test]
fn stale_preview_cannot_overwrite_later_preferences_or_a_modified_proposal() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    let args = json!({"spacing":92,"corners":120,"width":640,"timeline":"below","listShare":30,"dock":"left"});
    let preview = propose(dir, false, &args, REQUEST)?;
    assert!(preview.approve(dir, true).is_err());
    let mut tampered = preview.clone();
    tampered.after.timeline = "hidden".into();
    assert!(tampered.approve(dir, false).is_err());
    assert_eq!(fs::read_dir(dir).unwrap().count(), 0);
    DesktopAppearance::Light.save(dir)?;
    assert!(preview.approve(dir, false).is_err());
    let preview = propose(dir, false, &args, REQUEST)?;
    let changed = InterfaceStyle {
        width: 720,
        ..Default::default()
    };
    changed.save(dir)?;
    assert!(preview.approve(dir, false).is_err());
    assert_eq!(InterfaceStyle::read(dir), changed);
    Ok(())
}

#[test]
fn invalid_preferences_are_not_overwritten_by_an_implicit_default() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    let invalid = br#"{"text":90,"future_field":"preserve"}"#;
    fs::write(dir.join(STYLE), invalid).unwrap();
    assert_eq!(Theme::read(dir, true).palette, DARK);
    assert!(Theme::try_read(dir, true).is_err());
    assert!(propose(dir, true, &json!({"text":110}), REQUEST).is_err());
    assert!(DesktopAppearance::Dark.save(dir).is_err());
    assert_eq!(fs::read(dir.join(STYLE)).unwrap(), invalid);
    Theme::reset(dir)?;
    assert_eq!(Theme::try_read(dir, false)?, Theme::default());
    Ok(())
}

#[test]
fn rollback_restores_mode_if_style_cannot_be_written() {
    let scratch = Scratch::new();
    let dir = scratch.path();
    fs::create_dir(dir.join(STYLE)).unwrap();
    assert!(Theme::reset(dir).is_err());
    assert!(!dir.join(MODE).exists());
    fs::write(dir.join(MODE), b" DARK \r\n").unwrap();
    assert!(Theme::reset(dir).is_err());
    assert_eq!(fs::read(dir.join(MODE)).unwrap(), b" DARK \r\n");
    assert_eq!(fs::read_dir(dir).unwrap().count(), 2);
}

#[test]
fn explicit_reset_can_repair_a_non_utf8_preference() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    let broken = [0xff, 0xfe, 0xf3];
    fs::write(dir.join(MODE), broken).unwrap();
    assert_eq!(Theme::read(dir, false).mode, DesktopAppearance::System);
    assert!(Theme::try_read(dir, false).is_err());
    assert_eq!(fs::read(dir.join(MODE)).unwrap(), broken);
    Theme::reset(dir)?;
    assert_eq!(Theme::try_read(dir, false)?, Theme::default());
    Ok(())
}

#[test]
fn partial_edits_preserve_older_font_sizes_and_mobile_bounds() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    fs::write(
        dir.join(STYLE),
        br#"{"text":90,"width":560,"timeline":"hidden"}"#,
    )
    .unwrap();
    let preview = propose(dir, false, &json!({"spacing":105}), REQUEST)?;
    assert_eq!((preview.after.text, preview.after.spacing), (90, 105));
    assert!(preview.preview().contains("保留现有字号"));
    preview.approve(dir, false)?;
    let saved = InterfaceStyle::read(dir);
    assert_eq!(saved.width, 560);
    let mobile = saved.overlay(&json!({"colors":{"primary":"#f00"}}), LIGHT, false)?;
    assert_eq!(mobile.timeline, "hidden");
    assert!(mobile
        .overlay(&json!({"dock":"right"}), LIGHT, false)
        .is_err());
    assert!(mobile.context(LIGHT, false).get("panes").is_none());
    Ok(())
}

#[test]
fn layout_previews_have_the_requested_axis_and_no_overlap() {
    for timeline in TIMELINES {
        for panes in PANES {
            for dock in DOCKS {
                for list_share in [18, 25, 50] {
                    let style = InterfaceStyle {
                        timeline: timeline.into(),
                        panes: panes.into(),
                        dock: dock.into(),
                        list_share,
                        spacing: 75,
                        corners: 150,
                        ..Default::default()
                    };
                    assert_eq!(
                        (style.gap(12), style.radius(10.0), style.reading_width(720)),
                        (9, 15.0, 720)
                    );
                    for desktop in [false, true] {
                        let blocks = style.sample(desktop);
                        assert_eq!(
                            blocks.len(),
                            2 + usize::from(desktop) + usize::from(timeline != "hidden")
                        );
                        for (i, b) in blocks.iter().enumerate() {
                            assert!(
                                b.x >= 0.0
                                    && b.y >= 0.0
                                    && b.x + b.width <= 1.0
                                    && b.y + b.height <= 1.0
                            );
                            for other in &blocks[..i] {
                                assert!(
                                    b.x + b.width <= other.x
                                        || other.x + other.width <= b.x
                                        || b.y + b.height <= other.y
                                        || other.y + other.height <= b.y
                                );
                            }
                        }
                        if desktop {
                            let list = blocks.iter().find(|b| b.role == "事项列表").unwrap();
                            let detail = blocks.iter().find(|b| b.role == "事项详情").unwrap();
                            let (first, ratio) = if style.stacked() {
                                (
                                    list.y < detail.y,
                                    list.height / (list.height + detail.height),
                                )
                            } else {
                                (list.x < detail.x, list.width / (list.width + detail.width))
                            };
                            assert_eq!(style.list_first(), first);
                            assert!((ratio - list_share as f32 / 100.0).abs() < 0.00001);
                        }
                    }
                }
            }
        }
    }
}
