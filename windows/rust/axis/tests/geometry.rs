mod common;

use common::*;
use easyddl_axis::{Axis, DeadlineStatus, Entry, Focus, Frame, Hit, NaiveDate, Rect};
use std::collections::HashSet;

fn overlap(a: Rect, b: Rect) -> bool {
    a.x < b.right() && a.right() > b.x && a.y < b.bottom() && a.bottom() > b.y
}

fn check_frame(f: &Frame, width: f32, height: f32) {
    assert!(f.height > 0.0 && f.height <= height);
    assert!(f.clip.w <= width && f.clip.bottom() <= f.height);
    assert!((0.0..=f.clip.w).contains(&f.history_end));
    assert!(f.y >= 0.0 && f.y <= f.clip.bottom());
    for (i, n) in f.nodes.iter().enumerate() {
        assert!(n.x >= 0.0 && n.x < f.clip.w);
        assert!(n.stem_end >= 0.0 && n.stem_end <= f.clip.h);
        let b = n.label_bounds;
        if b.w == 0.0 {
            assert!(n.x + f.step > f.clip.w);
        } else {
            assert!(b.x >= 0.0 && b.right() <= f.clip.w && b.y >= 0.0 && b.bottom() <= f.clip.h);
            assert!(b.bottom() < f.y || b.y > f.y);
            // A date never touches its own stem or the previous visible date.
            assert!(b.right() < n.x || b.x > n.x);
            assert!(!f.nodes[..i].iter().any(|p| overlap(b, p.label_bounds)));
            assert!(!f.nodes[..i].iter().any(|p| overlap(b, p.completed_bounds)));
            assert!(!f.rows.iter().any(|r| overlap(b, r.bounds)));
        }
        if n.count > 0 && n.x + 12.0 < f.clip.w {
            assert_eq!(n.above, n.stem_end < f.y);
        }
        assert!(!f.dots.iter().any(|&x| (x - n.x).abs() < 1.0));
    }
    for (i, r) in f.rows.iter().enumerate() {
        let b = r.bounds;
        assert!(b.y >= 0.0 && b.bottom() <= f.clip.h);
        assert!(b.x < f.clip.w && b.right() > 0.0);
        assert!(b.contains(r.mark_x, r.mark_y));
        assert!(r.title_bounds.w > 0.0 && r.caption_bounds.w > 0.0);
        assert!(!overlap(r.title_bounds, r.caption_bounds));
        assert!(!f.rows[..i].iter().any(|p| overlap(b, p.bounds)));
        if let Some(n) = f.nodes.iter().find(|n| n.day == r.day) {
            assert!(
                (4.0..=10.0).contains(&(b.x - n.x)),
                "stem-to-text gap {}",
                b.x - n.x
            );
            assert!(if n.above {
                b.bottom() < n.label_bounds.y || n.label_bounds.w == 0.0
            } else {
                b.y > f.y
            });
        }
    }
    for &x in &f.dots {
        assert!(x > f.history_end && x < f.clip.w);
    }
    for (track, thumb) in [(f.track, f.thumb), (f.vertical_track, f.vertical_thumb)] {
        if let Some(thumb) = thumb {
            assert!(thumb.x >= track.x && thumb.right() <= track.right() + 0.001);
            assert!(thumb.y >= track.y && thumb.bottom() <= track.bottom() + 0.001);
        }
    }
}

#[test]
fn sample_same_day_items_read_outward_and_empty_days_have_only_dots() {
    let mut a = setup([
        pending(1, 0),
        pending(2, 0),
        pending(3, 0),
        pending(4, 2),
        pending(5, 4),
    ]);
    let f = view(&mut a, 0);
    assert_eq!(f.nodes.len(), 3);
    assert_eq!(f.rows.len(), 5);
    assert_eq!(f.step, 84.0);
    let today = node(&f, 0);
    assert_eq!(today.label, "今天");
    assert_eq!(today.status, Some(DeadlineStatus::Urgent));
    assert_eq!(today.count, 3);
    assert!(today.today && today.above);
    assert!(today.x < 20.0);
    assert!(!node(&f, 2).above && node(&f, 4).above);
    assert_eq!(node(&f, 2).x - today.x, 2.0 * f.step);
    assert_eq!(node(&f, 4).x - today.x, 4.0 * f.step);
    assert_eq!(&f.dots[..2], &[today.x + f.step, today.x + 3.0 * f.step]);
    assert!(f.rows[0].bounds.y > f.rows[1].bounds.y && f.rows[1].bounds.y > f.rows[2].bounds.y);
    assert!(f.rows[0].title_bounds.y < f.rows[0].caption_bounds.y);
    assert!(f.rows[0].title_bounds.y < today.label_bounds.y);
    assert!(f.rows[3].title_bounds.y > f.y);
    close(today.stem_end, f.rows[2].title_bounds.cy());
    assert!(f.thumb.is_none() && f.vertical_thumb.is_none() && !f.animating);
    check_frame(&f, 840.0, 360.0);
}

#[test]
fn every_width_and_style_keeps_dates_whole_and_branches_apart() {
    let mut items: Vec<_> = (0..=32)
        .map(|d| Entry {
            title: "这是一条比两个日期间隔更长的作业名称，应该在下一条同侧分支之前收住".into(),
            ..pending(d + 1, d)
        })
        .collect();
    items.push(done(98, -1));
    items.push(done(99, 0));
    items.push(pending(100, 0));
    items.push(pending(101, 1));
    let mut a = setup(items);
    for (font, gap) in [(90, 75), (100, 100), (120, 130)] {
        a.set_style(font, gap, false);
        for width in 620..=1600 {
            let f = a.frame(width as f32, 240.0, width, Focus::default());
            check_frame(&f, width as f32, 240.0);
            let today = node(&f, 0);
            assert!(today.x < 0.20 * f.clip.w);
            assert!(f
                .nodes
                .iter()
                .filter(|n| !n.today)
                .all(|n| n.label_size < today.label_size));
            for pair in f.nodes.windows(2).filter(|pair| !pair[0].past) {
                assert!(
                    pair[1].label_size < pair[0].label_size,
                    "width {width} font {font}, sizes {} then {}",
                    pair[0].label_size,
                    pair[1].label_size
                );
            }
            assert_eq!(node(&f, 1).label, "明天");
            assert_eq!(node(&f, -1).label, "昨天");
            for n in &f.nodes {
                assert!(n.label_bounds.w > 0.0);
                let action = if n.count > 0 {
                    Hit::Day(n.day)
                } else {
                    Hit::Completed(n.day)
                };
                assert_eq!(
                    a.hit(n.label_bounds.cx(), n.label_bounds.cy()),
                    Some(action)
                );
            }
        }
    }
}

#[test]
fn real_text_measurements_borrow_only_empty_same_side_space() {
    let mut a = setup([
        pending(1, 0),
        pending(2, 1),
        pending(3, 2),
        pending(4, 7),
        pending(5, 9),
    ]);
    a.measure_text(|s, _, _| match s {
        "作业 1" | "作业 2" => 300.0,
        "作业 3" => 195.0,
        _ => 32.0,
    });
    let f = view(&mut a, 0);
    let row = |id| f.rows.iter().find(|r| r.id == id).unwrap();
    assert!(row(1).bounds.right() + 9.0 < node(&f, 2).x);
    close(row(2).bounds.w, 2.75 * f.step);
    close(row(3).bounds.w, 197.0);
    close(row(4).bounds.w, 143.0);
    close(node(&f, 7).x - node(&f, 0).x, 7.0 * f.step);
    check_frame(&f, 840.0, 360.0);
}

#[test]
fn wide_branch_reserves_its_height_until_the_last_pixel_leaves() {
    let mut a = setup((1..=4).map(|id| pending(id, 0)).chain([pending(5, 30)]));
    a.set_motion(false);
    a.measure_text(|s, _, _| if s.starts_with("作业") { 340.0 } else { 35.0 });
    let first = view(&mut a, 0);
    let edge = first.rows[0].bounds.right();
    assert!(a.wheel((edge - 1.0) / first.step, false, 10));
    let clipped = view(&mut a, 10);
    assert!(clipped.nodes.is_empty());
    assert_eq!(clipped.rows.len(), 4);
    close(clipped.height, first.height);
    assert!(a.wheel(2.0 / first.step, false, 20));
    let gone = view(&mut a, 20);
    assert!(gone.rows.is_empty() && gone.height < clipped.height);
    assert!(!gone.dots.is_empty());
}

#[test]
fn history_compresses_missing_dates_and_has_distinct_trace_click_targets() {
    let mut a = setup([
        done(1, -700),
        done(2, -80),
        done(3, -1),
        done(4, 0),
        done(5, 4),
        pending(6, 0),
    ]);
    a.set_motion(false);
    let f = view(&mut a, 0);
    let today = node(&f, 0);
    let yesterday = node(&f, -1);
    assert!(yesterday.historical && yesterday.past);
    assert!(yesterday.completed.contains("作业 3"));
    assert_eq!(today.completed, "已处理 2");
    assert_eq!(a.completed(day(0)), &[4, 5]);
    assert_eq!(a.completed(day(-1)), &[3]);
    assert!(a.completed(day(4)).is_empty());
    close(f.history_end, today.x);
    assert_eq!(a.hit(today.x, f.y), Some(Hit::Day(day(0))));
    assert_eq!(
        a.hit(today.completed_bounds.cx(), today.completed_bounds.cy()),
        Some(Hit::Completed(day(0)))
    );
    assert_eq!(a.hit(yesterday.x, f.y), Some(Hit::Completed(day(-1))));
    a.reveal(1, 1);
    let f = view(&mut a, 1);
    assert_eq!(f.rows.len(), 1);
    close(node(&f, -80).x - node(&f, -700).x, f.step);
    close(node(&f, -1).x - node(&f, -80).x, f.step);
    close(node(&f, 0).x - node(&f, -1).x, f.step);
    assert!(f.dots.iter().all(|&x| x > node(&f, 0).x));
    a.home(2);
    let f = view(&mut a, 2);
    close(node(&f, 0).x, today.x);
}

#[test]
fn far_stack_does_not_consume_local_height_and_height_settles_after_horizontal_motion() {
    let nearby = [pending(1, 0), pending(2, 1), pending(3, 1), pending(4, 1)];
    let mut a = setup(
        nearby
            .clone()
            .into_iter()
            .chain((5..17).map(|id| pending(id, 21))),
    );
    let mut b = setup(nearby);
    let frame = |axis: &mut Axis, t| axis.frame(620.0, 500.0, t, Focus::default());
    let near = frame(&mut a, 0);
    close(near.height, frame(&mut b, 0).height);
    close(near.height, 208.0);
    assert!(a.wheel(21.0, true, 10));
    for t in [10, 20, 45, 95, 110] {
        let f = frame(&mut a, t);
        close(f.height, near.height);
        close(f.y, near.y);
        assert!(f.animating);
        assert!(f.vertical_thumb.is_none());
    }
    let mut previous = near.height;
    for t in 111..=290 {
        let f = frame(&mut a, t);
        let h = f.height;
        assert!(f.vertical_thumb.is_none());
        assert!(h >= previous && h - previous < 3.0);
        previous = h;
    }
    let far = frame(&mut a, 300);
    assert!(far.nodes.iter().all(|n| n.day == day(21)));
    assert_eq!(far.rows.len(), 12);
    assert!(!far.animating && far.vertical_thumb.is_none());
    close(far.height, 496.0);
    a.home(310);
    close(frame(&mut a, 490).height, far.height);
    close(frame(&mut a, 670).height, near.height);
}

#[test]
fn a_new_gesture_interrupts_height_settling_without_a_bounce() {
    let mut a = setup(
        [pending(1, 0)]
            .into_iter()
            .chain((2..12).map(|id| pending(id, 24))),
    );
    let frame = |a: &mut Axis, t| a.frame(620.0, 500.0, t, Focus::default());
    let home = frame(&mut a, 0);
    a.wheel(20.0, true, 10);
    let growing = frame(&mut a, 170);
    assert!(growing.height > home.height && growing.animating);
    a.wheel(-20.0, true, 170);
    for t in [170, 184, 210, 250, 270] {
        let current = frame(&mut a, t);
        close(current.height, growing.height);
        close(current.y, growing.y);
    }
    assert!(frame(&mut a, 320).height < growing.height);
    let end = frame(&mut a, 450);
    close(end.height, home.height);
    close(end.y, home.y);
    assert!(!end.animating);
}

#[test]
fn six_rows_fit_a_small_window_and_all_taller_stack_items_are_reachable() {
    let mut small = setup(
        (1..=4)
            .map(|id| pending(id, 0))
            .chain((5..=6).map(|id| pending(id, 1))),
    );
    let f = small.frame(620.0, 215.0, 0, Focus::default());
    assert_eq!(f.rows.len(), 6);
    assert!(f.vertical_thumb.is_none());
    assert!(f.rows.iter().all(|r| r.caption == "20:00"));
    check_frame(&f, 620.0, 215.0);

    let mut tall = setup(
        (1..=20)
            .map(|id| pending(id, 0))
            .chain((21..=35).map(|id| pending(id, 1))),
    );
    tall.set_style(120, 130, false);
    let frame = |a: &mut Axis| a.frame(620.0, 145.0, 0, Focus::default());
    let initial = frame(&mut tall);
    let bar = initial.vertical_thumb.unwrap();
    let mut seen = HashSet::new();
    tall.wheel_at(bar.cx(), bar.cy(), -100.0, false, 1);
    for time in 0..35 {
        let visible = frame(&mut tall);
        check_frame(&visible, 620.0, 145.0);
        close(visible.y, initial.y);
        assert!(visible.rows.len() >= 2);
        seen.extend(visible.rows.iter().map(|r| r.id));
        tall.wheel_at(bar.cx(), bar.cy(), 1.0, false, time);
    }
    assert_eq!(seen.len(), 35);
    for id in 1..=35 {
        assert!(tall.reveal(id, id));
        assert!(frame(&mut tall).rows.iter().any(|r| r.id == id));
    }
}

#[test]
fn extreme_sparse_span_and_large_dense_stack_materialize_only_the_viewport() {
    let mut a = setup((1..=5_000).map(|id| pending(id, 0)).chain([
        Entry {
            day: NaiveDate::MAX,
            ..pending(5_001, 1)
        },
        Entry {
            day: NaiveDate::MIN,
            ..done(5_002, -1)
        },
    ]));
    a.set_motion(false);
    let f = view(&mut a, 0);
    assert_eq!(node(&f, 0).count, 5_000);
    assert!(f.rows.len() < 20 && f.dots.len() < 11);
    assert_eq!(f.thumb.unwrap().w, 32.0);
    assert!(a.reveal(5_001, 1));
    let far = view(&mut a, 1);
    assert!(far.rows.iter().any(|r| r.id == 5_001));
    assert!(far.rows[0].bounds.right() <= far.clip.w);
    assert_eq!(far.nodes[0].day, NaiveDate::MAX);
    assert!(far.dots.len() < 11);
    assert!(a.reveal(5_002, 2));
    let old = view(&mut a, 2);
    assert_eq!(old.nodes[0].day, NaiveDate::MIN);
}

#[test]
fn every_item_can_be_revealed_and_clicked_across_history_and_future() {
    let mut entries = Vec::new();
    for d in [
        -365, -100, -31, -7, -4, -2, -1, 0, 1, 2, 4, 6, 8, 9, 10, 17, 28, 31, 45, 66, 72, 301,
    ] {
        if d <= 0 {
            entries.push(done(entries.len() as i64 + 1, d));
        }
        for _ in 0..d.unsigned_abs() % 9 + 1 {
            let mut entry = pending(entries.len() as i64 + 1, d);
            if d % 2 == 0 {
                entry.title = "边缘内容要有足够的空间".repeat(6);
            }
            entries.push(entry);
        }
    }
    let mut a = setup(entries.clone());
    for (width, height, text, spacing) in [
        (620.0, 145.0, 120, 130),
        (840.0, 215.0, 100, 100),
        (1600.0, 375.0, 90, 75),
    ] {
        a.set_style(text, spacing, false);
        a.frame(width, height, 0, Focus::default());
        for entry in entries.iter().chain(entries.iter().rev()) {
            assert!(a.reveal(entry.id, 1));
            let f = a.frame(width, height, 1, Focus::default());
            let (target, action) = if entry.completed {
                let target = f
                    .nodes
                    .iter()
                    .find(|n| n.day == entry.day)
                    .unwrap()
                    .completed_bounds;
                (target, Hit::Completed(entry.day))
            } else {
                let target = f.rows.iter().find(|r| r.id == entry.id).unwrap().bounds;
                (target, Hit::Item(entry.id))
            };
            assert!(target.x >= 0.0 && target.right() <= f.clip.right());
            assert!(target.y >= 0.0 && target.bottom() <= f.clip.bottom());
            assert!(a.press(target.cx(), target.cy(), 2));
            assert_eq!(a.release(target.cx(), target.cy(), 3), Some(action));
        }
    }
}
