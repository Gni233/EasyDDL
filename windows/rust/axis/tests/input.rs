mod common;

use common::*;
use easyddl_axis::{Axis, Focus, Hit};

fn scrolling() -> Axis {
    setup(
        (0..=32)
            .map(|n| pending(100 + n, n))
            .chain([done(1, -300), done(2, -80), done(3, -1)]),
    )
}

#[test]
fn detents_and_continuous_input_are_frame_rate_independent_and_have_no_arrival_pulse() {
    let mut a = scrolling();
    let mut b = scrolling();
    let first = view(&mut a, 0);
    view(&mut b, 0);
    assert!(a.wheel(1.0, false, 10));
    assert!(b.wheel(1.0, false, 10));
    let initial = node(&first, 3);
    let goal = initial.x - first.step;
    let mut last = initial.x;
    for t in 10..=178 {
        let f = view(&mut a, t);
        let x = node(&f, 3).x;
        assert!(x <= last && x >= goal);
        assert_eq!(node(&f, 3).radius, initial.radius);
        if t % 29 == 0 {
            close(x, node(&view(&mut b, t), 3).x);
        }
        last = x;
    }
    close(last, goal);
    let end = view(&mut b, 178);
    close(node(&end, 3).x, goal);
    assert!(!end.animating);
    assert_eq!(end.nodes.iter().find(|n| n.today).unwrap().radius, 5.0);

    a.wheel(1.0, true, 500);
    b.wheel(1.0, false, 500);
    let rapid = view(&mut a, 600);
    let regular = view(&mut b, 600);
    assert!(!rapid.animating && regular.animating);
    assert!(node(&rapid, 3).x < node(&regular, 3).x);
    close(node(&rapid, 3).x, node(&view(&mut b, 668), 3).x);
}

#[test]
fn repeated_events_preserve_partial_pixels_and_accumulate_destinations() {
    let mut a = scrolling();
    let f = view(&mut a, 0);
    let initial = node(&f, 7).x;
    let mut last = initial;
    for t in 1..=20 {
        let before = node(&view(&mut a, t * 4), 7).x;
        assert!(a.wheel(0.25, false, t * 4));
        let after = node(&view(&mut a, t * 4), 7).x;
        close(after, before);
        assert!(after <= last && after >= initial - 5.0 * f.step);
        last = after;
    }
    let end = view(&mut a, 180);
    close(node(&end, 7).x, initial - 5.0 * f.step);
    assert!(!end.animating);
    assert!(!a.wheel(f32::NAN, false, 200));
    assert!(!a.wheel(f32::INFINITY, false, 200));
    assert!(!a.wheel(0.0, false, 200));
    close(node(&view(&mut a, 220), 7).x, node(&end, 7).x);
}

#[test]
fn returning_from_future_stops_at_today_until_a_distinct_gesture() {
    let mut a = scrolling();
    let start = view(&mut a, 0);
    let home = node(&start, 0).x;
    a.wheel(4.0, false, 1);
    a.wheel(-9.0, false, 25);
    for t in [30, 80, 120, 240, 400] {
        a.wheel(-1.0, false, t);
        let f = view(&mut a, t);
        // At the start of the reversal today's marker can be off-screen.
        assert!(f.history_end <= home);
    }
    close(node(&view(&mut a, 600), 0).x, home);
    assert!(a.wheel(-1.0, false, 621));
    close(node(&view(&mut a, 800), 0).x, home + start.step);
    // Re-entering the future disarms history again, including exact landings.
    a.wheel(2.0, false, 900);
    a.wheel(-1.0, false, 920);
    a.wheel(-1.0, false, 960);
    close(node(&view(&mut a, 1150), 0).x, home);
    a.wheel(-1.0, false, 1200);
    close(node(&view(&mut a, 1400), 0).x, home + start.step);
    a.home(1500);
    close(node(&view(&mut a, 1690), 0).x, home);
    a.wheel(-1.0, false, 1700);
    close(node(&view(&mut a, 1900), 0).x, home);
    a.wheel(-1.0, false, 1930);
    close(node(&view(&mut a, 2100), 0).x, home + start.step);
}

#[test]
fn keyboard_skips_decorative_dots_and_clamps_at_the_edges() {
    let mut a = setup([done(1, -70), pending(2, 2), pending(3, 12)]);
    a.set_motion(false);
    let f = view(&mut a, 0);
    assert_eq!(a.hit(node(&f, 0).x, f.y), None);
    assert_eq!(a.hit(f.dots[0], f.y), None);
    assert_eq!(a.step_day(None, 1, 1), Some(day(-70)));
    assert_eq!(a.step_day(Some(day(-70)), -1, 2), Some(day(-70)));
    assert_eq!(a.step_day(Some(day(-70)), 1, 3), Some(day(2)));
    assert_eq!(a.step_day(Some(day(2)), 1, 4), Some(day(12)));
    assert_eq!(a.step_day(Some(day(12)), 1, 5), Some(day(12)));
    assert_eq!(a.step_day(None, -1, 6), Some(day(12)));
    let f = view(&mut a, 6);
    assert!(f.rows.iter().any(|r| r.id == 3));
    assert_eq!(a.step_day(Some(day(12)), -1, 7), Some(day(2)));
    let mut empty = Axis::default();
    assert_eq!(empty.step_day(None, 1, 0), None);
}

#[test]
fn selection_uses_ids_and_missing_references_do_not_move_or_mark_anything() {
    let mut a = setup([pending(8, 0), pending(12, 0), pending(27, 20), done(3, 0)]);
    let focus = Focus {
        selected: Some(12),
        nearest: Some(8),
        filter: Some(day(0)),
    };
    let first = a.frame(840.0, 360.0, 1, focus);
    let today = node(&first, 0);
    assert!(today.selected && !today.nearest && today.filtered);
    assert_eq!(first.rows.iter().find(|r| r.selected).unwrap().id, 12);
    assert_eq!(a.day_for(3), Some(day(0)));
    a.set_items(
        day(0),
        [pending(12, 2), pending(8, 0), done(3, 0), pending(27, 20)],
    );
    let next = a.frame(840.0, 360.0, 2, focus);
    assert!(node(&next, 2).selected && node(&next, 0).nearest);
    assert!(node(&next, 0).filtered && !node(&next, 2).filtered);
    assert!(!a.reveal(500, 10));
    assert!(!a.reveal_day(day(11), 10));
    let f = a.frame(
        840.0,
        360.0,
        1000,
        Focus {
            selected: Some(500),
            nearest: Some(-1),
            filter: None,
        },
    );
    assert!(f
        .nodes
        .iter()
        .all(|n| !n.nearest && !n.selected && !n.filtered));
    close(node(&f, 0).x, today.x);
}

#[test]
fn clicks_open_exactly_the_pressed_item_and_drags_do_not_activate_a_row() {
    let mut a = scrolling();
    let f = view(&mut a, 0);
    let r = &f.rows.iter().find(|r| r.id == 103).unwrap().title_bounds;
    let (x, y) = (r.cx(), r.cy());
    assert_eq!(a.hit(x, y), Some(Hit::Item(103)));
    assert!(a.press(x, y, 10));
    assert!(!a.drag(x - 1.0, y - 1.0, 11));
    assert_eq!(a.release(x - 1.0, y - 1.0, 12), Some(Hit::Item(103)));
    let label = node(&f, 3).label_bounds;
    assert!(a.press(label.cx(), label.cy(), 20));
    assert_eq!(
        a.release(label.cx(), label.cy(), 21),
        Some(Hit::Day(day(3)))
    );

    assert!(a.press(x, y, 30));
    assert!(a.drag(x - 0.72 * f.step, y, 32));
    let dragged = view(&mut a, 32);
    close(node(&dragged, 3).x, node(&f, 3).x - 0.72 * f.step);
    assert_eq!(a.release(x - 0.72 * f.step, y, 35), None);
    let end = view(&mut a, 250);
    close(node(&end, 3).x, node(&f, 3).x - f.step);
    assert!(a.press(x, y, 270));
    a.cancel_drag();
    assert_eq!(a.release(x, y, 271), None);
    assert!(!a.press(f32::NAN, y, 280));
    assert!(!a.press(-1.0, -1.0, 290));

    let r = end.rows[1].title_bounds;
    assert!(a.press(r.cx(), r.cy(), 300));
    a.set_items(day(0), [pending(500, 0)]);
    assert_eq!(a.release(r.cx(), r.cy(), 301), None);
}

#[test]
fn thumb_drag_reaches_both_extremes_and_the_final_row_fits_the_clip() {
    let mut a = scrolling();
    let f = view(&mut a, 0);
    let bar = f.thumb.unwrap();
    assert!(bar.x > 0.0 && bar.right() < f.track.w);
    assert!(a.press(bar.cx(), bar.cy(), 1));
    assert!(a.drag(f.track.right() + 100.0, bar.cy(), 2));
    assert_eq!(a.release(f.track.right() + 100.0, bar.cy(), 3), None);
    let end = view(&mut a, 400);
    close(end.thumb.unwrap().right(), end.track.right());
    assert!(end
        .rows
        .iter()
        .any(|r| r.id == 132 && r.bounds.right() < end.clip.right()));
    assert!(!a.wheel(1.0, false, 450));
    let bar = end.thumb.unwrap();
    assert!(a.press(bar.cx(), bar.cy(), 500));
    assert!(a.drag(-100.0, bar.cy(), 501));
    assert_eq!(a.release(-100.0, bar.cy(), 505), None);
    let first = view(&mut a, 900);
    close(first.thumb.unwrap().x, first.track.x);
    assert_eq!(first.nodes.first().unwrap().day, day(-300));
    assert!(a.press(first.track.right() - 0.5, first.track.cy(), 910));
    assert_eq!(
        a.release(first.track.right() - 0.5, first.track.cy(), 911),
        None
    );
    let end = view(&mut a, 1200);
    close(end.thumb.unwrap().right(), end.track.right());
}

#[test]
fn vertical_thumb_drag_preserves_dates_and_reaches_both_large_stacks() {
    let mut a = setup((1..=30).map(|id| pending(id, i64::from(id > 15))));
    let frame = |a: &mut Axis| a.frame(620.0, 170.0, 1, Focus::default());
    let f = frame(&mut a);
    let bar = f.vertical_thumb.unwrap();
    let x = bar.cx();
    assert!(a.press(x, bar.cy(), 2));
    assert!(a.drag(x, -200.0, 3));
    assert!(frame(&mut a).rows.iter().any(|r| r.id == 15));
    assert!(a.drag(x, 500.0, 4));
    assert_eq!(a.release(x, 500.0, 5), None);
    let end = frame(&mut a);
    assert!(end.rows.iter().any(|r| r.id == 30));
    close(end.y, f.y);
    close(node(&end, 0).x, node(&f, 0).x);
    close(
        end.vertical_thumb.unwrap().bottom(),
        end.vertical_track.bottom(),
    );
}

#[test]
fn reveals_before_first_layout_and_position_survives_history_refresh_and_midnight() {
    let mut a = scrolling();
    a.set_motion(false);
    assert!(a.reveal(124, 0));
    let f = view(&mut a, 1);
    let x = node(&f, 24).x;
    let mut entries: Vec<_> = (0..=32).map(|n| pending(100 + n, n)).collect();
    entries.extend([done(1, -300), done(2, -80), done(3, -1), done(4, -250)]);
    a.set_items(day(0), entries.clone());
    close(node(&view(&mut a, 2), 24).x, x);
    a.set_items(day(1), entries.clone());
    close(node(&view(&mut a, 3), 24).x, x);
    a.reveal(1, 4);
    let history = view(&mut a, 4);
    let old_x = node(&history, -250).x;
    entries.push(done(5, -900));
    a.set_items(day(1), entries);
    close(node(&view(&mut a, 5), -250).x, old_x);
}

#[test]
fn turning_motion_off_stops_without_losing_an_unfinished_scroll() {
    let mut a = scrolling();
    let f = view(&mut a, 0);
    let start = node(&f, 6).x;
    a.wheel(3.0, false, 10);
    assert!(view(&mut a, 30).animating);
    a.set_motion(false);
    let end = view(&mut a, 31);
    assert!(!end.animating);
    close(node(&end, 6).x, start - 3.0 * f.step);
    a.home(32);
    close(node(&view(&mut a, 32), 6).x, start);
    a.set_items(day(0), []);
    assert_eq!(view(&mut a, 33).height, 0.0);
    assert!(a.hit(20.0, 20.0).is_none());
    assert!(!a.wheel(1.0, false, 34));
}

#[test]
fn position_restores_after_an_empty_search_and_a_new_recent_history_cell() {
    let mut entries: Vec<_> = (0..=40).map(|d| pending(d + 1, d)).collect();
    entries.extend((100..=120).map(|id| pending(id, 18)));
    let mut a = setup(entries.clone());
    a.set_motion(false);
    let home = view(&mut a, 0);
    assert!(home.today_visible());
    a.wheel(14.25, false, 10);
    let before = view(&mut a, 10);
    assert!(!before.today_visible());
    let x = node(&before, 18).x;
    a.wheel_vertical(-5.0);
    let rows = view(&mut a, 11)
        .rows
        .into_iter()
        .map(|r| r.id)
        .collect::<Vec<_>>();
    let saved = a.position();

    entries.push(done(200, -1));
    a.set_items(day(0), entries.clone());
    close(node(&view(&mut a, 20), 18).x, x);
    a.set_items(day(0), []);
    assert_eq!(view(&mut a, 30).height, 0.0);
    a.set_items(day(0), entries);
    a.restore(saved);
    let restored = view(&mut a, 40);
    close(node(&restored, 18).x, x);
    assert_eq!(
        restored.rows.into_iter().map(|r| r.id).collect::<Vec<_>>(),
        rows
    );
    a.restore(Default::default());
    assert!(view(&mut a, 50).today_visible());
}

#[test]
fn when_only_vertical_scrolling_is_possible_a_wheel_over_the_stack_works() {
    let mut a = setup((1..=25).map(|id| pending(id, 0)));
    let f = view(&mut a, 0);
    assert!(f.thumb.is_none() && f.vertical_thumb.is_some());
    let row = f.rows[0].bounds;
    assert!(a.wheel_at(row.cx(), row.cy(), -20.0, true, 1));
    assert!(view(&mut a, 1).rows.iter().any(|r| r.id == 25));
}
