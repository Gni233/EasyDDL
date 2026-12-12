use crate::{metrics::*, palette::LEGACY_LIME, spotlight::*, *};
use DeadlineStatus::*;

fn neutral(rgb: u32) -> bool {
    let [alpha, r, g, b] = rgb.to_be_bytes();
    alpha == 0 && r == g && g == b
}

fn surfaces(p: Palette) -> [u32; 5] {
    [p.paper, p.surface, p.rail, p.panel, p.selected]
}

fn deadline_contrast(p: Palette) {
    ensure_readable(p).unwrap_or_else(|error| panic!("{} {error} {p:?}", hex(p.paper)));
    for bg in surfaces(p) {
        for status in [Past, Urgent, Future, Completed, Undated] {
            for history in [true, false] {
                let mark = p
                    .deadline_mark_outline(status)
                    .unwrap_or_else(|| p.deadline_mark(status, history));
                assert!(contrast(mark, bg) >= 3.0);
                assert!(contrast(p.deadline_text(status, history), bg) >= 4.5);
            }
        }
    }
}

#[test]
fn neutral_reading_roles_and_semantic_colors() {
    assert_eq!(contrast(0, 0xffffff), 21.0);
    assert_eq!(contrast(0x787878, 0x787878), 1.0);
    for p in [LIGHT, DARK] {
        assert!([p.ink, p.body, p.muted].into_iter().all(neutral));
        for bg in surfaces(p) {
            assert!(neutral(bg));
            assert!(contrast(p.ink, bg) > contrast(p.body, bg));
            assert!(contrast(p.body, bg) > contrast(p.muted, bg));
            assert!(contrast(p.muted, bg) >= 4.5);
            assert!(contrast(p.accent_text, bg) >= 3.0);
        }
        assert_eq!(p.deadline_mark(Past, true), p.past_text);
        assert_eq!(p.deadline_mark(Past, false), p.urgent_mark);
        assert_eq!(p.deadline_text(Past, true), p.past_text);
        assert_eq!(p.deadline_text(Past, false), p.urgent_text);
        assert_eq!(p.deadline_text(Future, false), p.ochre);
        assert_eq!(p.deadline_text(Completed, true), p.green);
        assert_eq!(p.deadline_mark(Undated, false), p.undated_mark);
        let [_, r, g, b] = p.future_mark.to_be_bytes();
        assert!(r > 240 && g > 180 && g < r && b < 100);
        let [_, r, g, b] = p.urgent_mark.to_be_bytes();
        assert!(r > g && r > b);
        let [_, r, g, b] = p.completed_mark.to_be_bytes();
        assert!(g > r && g > b);
        let [_, r, g, b] = p.undated_mark.to_be_bytes();
        assert!(b > r && b > g);
        deadline_contrast(p);
    }
    deadline_contrast(LEGACY_LIME);
    assert!(!LIGHT.dark() && DARK.dark());
}

#[test]
fn malformed_colors_and_broken_palette_roles_are_refused() {
    let custom = CustomAppearance::parse(" #0aE ", "#fA0", "#ffcc28").unwrap();
    assert_eq!(custom.values(), ["#00AAEE", "#FFAA00", "#FFCC28"]);
    for invalid in [
        "",
        "fff",
        "#1245",
        "#fffff",
        "#00ABCDEF",
        "#-00",
        "#f 0",
        "#1234ZZ",
        "#蓝",
        "#１２３",
    ] {
        assert!(
            CustomAppearance::parse("#fff", invalid, "#000").is_err(),
            "{invalid}"
        );
    }
    let broken = Palette {
        body: LIGHT.paper,
        ..LIGHT
    };
    assert!(ensure_readable(broken).unwrap_err().contains("正文对比度"));
    let broken = Palette {
        urgent_text: LIGHT.green,
        ..LIGHT
    };
    assert!(ensure_readable(broken).unwrap_err().contains("绿色"));
}

#[test]
fn arbitrary_custom_colors_remain_readable_across_luminance_thresholds() {
    let mut papers = vec![0x757575, 0xffcc28, 0x542aff, 0x0a0a0a];
    papers.extend((0..=255).map(|v| v * 0x010101));
    for r in (0..=255).step_by(51) {
        for g in (0..=255).step_by(51) {
            for b in (0..=255).step_by(51) {
                papers.push((r << 16) | (g << 8) | b);
            }
        }
    }
    for paper in papers {
        for (primary, secondary) in [
            (paper, 0xffffff ^ paper),
            (0xe83462, 0x0a0a0a),
            (0x00ff00, 0xffffff),
        ] {
            let custom = CustomAppearance {
                paper,
                primary,
                secondary,
            };
            let p = custom.palette();
            assert_eq!(p.paper, paper);
            assert_eq!(p.accent, primary);
            assert_eq!(
                p.future_mark,
                if custom.dark() {
                    DARK.future_mark
                } else {
                    LIGHT.future_mark
                }
            );
            assert!(contrast(p.on_accent, p.accent) >= 4.5);
            assert!(contrast(p.urgent_text, p.urgent_surface) >= 4.5);
            deadline_contrast(p);
        }
    }
}

#[test]
fn logical_typography_and_motion() {
    assert_eq!(
        (SUPPORTING_TEXT_SIZE, BODY_TEXT_SIZE, BODY_SIZE),
        (12, 14, 15)
    );
    assert_eq!((ITEM_TITLE_SIZE, ITEM_TITLE_WEIGHT), (15, 600));
    assert_eq!((DETAIL_TITLE_SIZE, DETAIL_TITLE_WEIGHT), (24, 650));
    assert_eq!((DEADLINE_TIME_SIZE, DEADLINE_TIME_WEIGHT), (22, 650));
    assert_eq!((CARD_RADIUS, BUTTON_RADIUS, CONTROL_RADIUS), (10, 8, 6));
    assert_eq!((MOTION_MILLIS, MIN_TOUCH_TARGET_DP), (180, 48));
    assert_eq!(reveal_progress(-0.1), 0.0);
    assert_eq!(reveal_progress(0.5), 0.875);
    assert_eq!(reveal_progress(2.0), 1.0);
    let scale = |marker| timeline_date_scale(marker, 180, 0, 800);
    assert!(scale(35) < scale(125) && scale(125) < scale(180) && scale(180) > scale(610));
    assert_eq!(timeline_date_scale(120, 200, 60, 0), 1.0);
    assert!(timeline_date_scale(i32::MIN, i32::MAX, i32::MIN, 1).is_finite());
}

#[test]
fn target_geometry_and_light_are_independent() {
    let small = Rect::new(100, 100, 48, 48);
    let large = Rect::new(20, 20, 400, 80);
    assert_eq!((padding(small), padding(large), RADIUS), (6, 10, 10));
    let halo = hole(small, 800, 600);
    assert_eq!(halo, Rect::new(94, 94, 60, 60));
    assert!(halo.contains(95, 95) && !small.contains(95, 95));
    assert_eq!(
        lerp(Rect::new(0, 0, 100, 50), Rect::new(200, 100, 300, 150), 0.5),
        Rect::new(100, 50, 200, 100)
    );
    assert!(opening(840.0, 575.0, 0.0) > opening(840.0, 575.0, 1.0));
    assert_eq!(target(0.0, 0.0), 68.0);
    for dark in [true, false] {
        assert!(neutral(grey(dark)));
        assert_eq!(opacity(dark).len(), STOPS.len());
        assert!(opacity(dark).windows(2).all(|pair| pair[0] <= pair[1]));
    }
}

#[test]
fn hint_avoids_target_and_stays_in_safe_area() {
    let bounds = Rect::new(0, 0, 800, 600);
    assert!(place(Rect::new(300, 520, 200, 48), 800, 600, bounds, 320, 90).above);
    assert!(!place(Rect::new(300, 10, 200, 48), 800, 600, bounds, 320, 90).above);
    for (w, h, safe, anchor, cw, ch) in [
        (800, 600, bounds, Rect::new(300, 300, 200, 48), 320, 90),
        (
            800,
            600,
            Rect::new(20, 24, 760, 520),
            Rect::new(10, 40, 90, 48),
            420,
            120,
        ),
        (
            840,
            575,
            Rect::new(12, 12, 816, 551),
            Rect::new(240, 180, 180, 40),
            340,
            92,
        ),
        (
            320,
            640,
            Rect::new(0, 0, 320, 640),
            Rect::new(16, 140, 288, 48),
            288,
            240,
        ),
        (
            390,
            844,
            Rect::new(0, 24, 390, 796),
            Rect::new(32, 600, 122, 48),
            358,
            240,
        ),
        (800, 600, bounds, Rect::new(300, 12, 60, 576), 240, 120),
    ] {
        let layout = place(anchor, w, h, safe, cw, ch);
        assert_eq!(layout.card, layout.card.clamp(safe));
        assert!(!layout.card.intersects(layout.hole));
    }
    let cramped = Rect::new(0, 0, 60, 40);
    assert_eq!(place(cramped, 60, 40, cramped, 300, 250).card, cramped);
    assert_eq!(
        place(cramped, 0, 0, cramped, 300, 250).card,
        Rect::default()
    );
}
