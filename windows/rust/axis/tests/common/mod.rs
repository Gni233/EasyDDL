use chrono::Duration;
use easyddl_axis::{Axis, DeadlineStatus, Entry, Focus, Frame, NaiveDate, Node};

pub fn day(n: i64) -> NaiveDate {
    NaiveDate::from_ymd_opt(2026, 12, 10).unwrap() + Duration::days(n)
}

pub fn pending(id: i64, days: i64) -> Entry {
    Entry {
        id,
        day: day(days),
        title: format!("作业 {id}"),
        caption: "20:00 截止".into(),
        status: if days < 0 {
            DeadlineStatus::Past
        } else if days == 0 {
            DeadlineStatus::Urgent
        } else {
            DeadlineStatus::Future
        },
        historical: false,
        completed: false,
    }
}

pub fn done(id: i64, days: i64) -> Entry {
    Entry {
        completed: true,
        historical: true,
        caption: "已处理".into(),
        ..pending(id, days)
    }
}

pub fn setup(entries: impl IntoIterator<Item = Entry>) -> Axis {
    let mut axis = Axis::default();
    axis.set_items(day(0), entries);
    axis
}

pub fn view(axis: &mut Axis, now: i64) -> Frame {
    axis.frame(840.0, 360.0, now, Focus::default())
}

pub fn node(frame: &Frame, offset: i64) -> &Node {
    frame
        .nodes
        .iter()
        .find(|n| n.day == day(offset))
        .unwrap_or_else(|| panic!("day {offset} absent in {:?}", frame.nodes))
}

pub fn close(a: f32, b: f32) {
    assert!((a - b).abs() < 0.002, "expected {b}, got {a}");
}
