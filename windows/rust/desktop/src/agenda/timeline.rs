use super::*;
use easyddl_axis::{Focus as AxisFocus, Frame};

fn filter_active(selection: Option<(chrono::NaiveDate, bool)>, action: Act) -> bool {
    match action {
        Act::Day(day, archived) => selection == Some((day, archived)),
        _ => false,
    }
}

impl Agenda {
    pub(super) fn compute_axis(&mut self, s: &Ui<'_>, w: f32, limit: f32) -> Frame {
        let style = &s.theme.style;
        if style.timeline == "hidden" {
            return Frame::default();
        }
        self.axis.set_style(style.text, style.spacing, s.motion);
        let metrics = (style.text, style.spacing);
        if self.measured != Some(metrics) {
            self.axis.measure_text(|s0, size, bold| {
                s.c.measure(s0, size, if bold { 650 } else { 450 }).ceil() + 1.
            });
            self.measured = Some(metrics);
        }
        self.axis.frame(
            w,
            limit,
            s.now,
            AxisFocus {
                selected: self.selected,
                nearest: self.nearest.as_ref().map(|(id, _)| *id),
                filter: self.day.map(|(d, _)| d),
            },
        )
    }
    pub(super) fn axis_view(&mut self, s: &mut Ui<'_>, b: Rect, f: &Frame) {
        if f.height <= 0. {
            return;
        }
        s.map.animate |= f.animating;
        let p = s.p;
        let r = |v: easyddl_axis::Rect| rect(v.x + b.x, v.y + b.y, v.w, v.h);
        let y = b.y + f.y;
        let clip = r(f.clip);
        s.pane(AXIS, b);
        s.push(clip);
        let start = (b.x + f.history_end).clamp(b.x, b.right());
        let ink = blend(p.paper, p.axis, 0.81);
        let retired = blend(p.paper, p.muted, 0.52);
        let mut x = b.x;
        if y >= clip.y && y <= clip.bottom() {
            while x + 2. < start {
                s.c.fill(rect(x, y.floor(), (start - x).min(5.), 1.), 0., retired);
                x += 10.;
            }
            s.c.fill(rect(start, y.floor(), b.right() - start, 1.), 0., ink);
            for &dx in &f.dots {
                s.c.dot(dx + b.x, y, 1.8, ink);
            }
        }
        for node in &f.nodes {
            let x = b.x + node.x;
            let stem = if node.historical {
                retired
            } else {
                blend(p.paper, p.axis, 0.68)
            };
            let end = b.y + node.stem_end;
            if (end - y).abs() > 0.75 {
                s.c.fill(rect(x.floor(), y.min(end), 1., (end - y).abs()), 0., stem);
            }
            let label = r(node.label_bounds);
            let date_controls = Act::Day(node.day, !node.completed.is_empty() && node.count == 0);
            if label.w > 0. {
                let active = filter_active(self.day, date_controls);
                let v = s.control(
                    label.inset(-2., 0.),
                    date_controls,
                    &node.label,
                    Role::Tab(active),
                    node.count > 0 || !node.completed.is_empty(),
                );
                if v.hover || active {
                    s.c.fill(label.inset(-2., 0.), 5., p.selected);
                }
                let c = if node.today || active || v.hover {
                    p.ink
                } else if node.past || node.historical {
                    p.muted
                } else {
                    p.body
                };
                s.c.text(
                    label,
                    &node.label,
                    node.label_size,
                    if node.today { 650 } else { 450 },
                    c,
                    Align::Left,
                );
                s.focus_ring(label, v, 5.);
            }
            let trace = r(node.completed_bounds);
            if !node.completed.is_empty() && trace.w > 0. {
                let action = Act::Day(node.day, true);
                let separate = node.count > 0 || !s.visible(label.inset(-2., 0.));
                let active = filter_active(self.day, action) && separate;
                let v = s.control(
                    trace,
                    action,
                    &node.completed,
                    if separate { Role::Tab(active) } else { Role::Button },
                    true,
                );
                if v.hover || active {
                    s.c.fill(trace, 5., p.selected);
                }
                s.c.text(
                    trace,
                    &node.completed,
                    f.caption_size,
                    400,
                    if v.hover { p.body } else { p.muted },
                    Align::Left,
                );
                s.focus_ring(trace, v, 5.);
            }
            if node.selected || node.nearest {
                let border = if node.selected { p.body } else { p.axis };
                s.c.ring(x, y, node.radius + 3., blend(p.paper, border, 0.57), 1.);
            }
            if node.today {
                s.c.dot(x, y, node.radius, p.ink);
            } else if let Some(st) = node.status {
                s.dot(x, y, node.radius, st, node.historical);
            } else {
                s.c.dot(x, y, node.radius, retired);
            }
        }
        for row in &f.rows {
            let b1 = r(row.bounds);
            let v = s.control(
                b1,
                Act::Pick(row.id),
                &format!("{}，{}", row.title, row.caption),
                Role::ListItem(row.selected),
                true,
            );
            if row.selected || v.hover {
                s.c.fill(
                    b1.inset(0., 0.5),
                    s.rad(5.),
                    if v.down {
                        p.edge
                    } else if row.selected {
                        p.selected
                    } else {
                        p.rail
                    },
                );
            } else {
                s.c.fill(
                    rect(b1.x + 3., b1.bottom() - 0.7, (b1.w - 9.).max(0.), 0.7),
                    0.,
                    blend(p.paper, p.edge, 0.70),
                );
            }
            let main = if row.historical || row.status == DeadlineStatus::Past {
                p.muted
            } else if row.selected {
                p.ink
            } else {
                p.body
            };
            s.c.text(
                r(row.title_bounds),
                &row.title,
                f.title_size,
                if row.selected { 600 } else { 450 },
                main,
                Align::Left,
            );
            s.dot(
                b.x + row.mark_x,
                b.y + row.mark_y,
                3.2,
                row.status,
                row.historical,
            );
            s.c.text(
                r(row.caption_bounds),
                &row.caption,
                f.caption_size,
                400,
                if row.status == DeadlineStatus::Urgent && !row.historical {
                    p.urgent_text
                } else {
                    p.muted
                },
                Align::Left,
            );
            s.focus_ring(b1, v, 5.);
        }
        let fade = 17f32.min(clip.w * 0.06);
        for (left, start, end) in [(clip.x, 1., 0.), (clip.right() - fade, 0., 1.)] {
            s.c.gradient(rect(left, clip.y, fade, clip.h), p.paper, start, end, false);
        }
        if f.vertical_thumb.is_some() {
            s.c.gradient(rect(clip.x, clip.y, clip.w, 12.), p.paper, 1., 0., true);
            s.c.gradient(
                rect(clip.x, clip.bottom() - 12., clip.w, 12.),
                p.paper,
                0.,
                1.,
                true,
            );
        }
        s.pop();
        for thumb in [f.thumb, f.vertical_thumb].into_iter().flatten() {
            let t = r(thumb);
            let over = self.dragging
                || s.input
                    .pointer
                    .is_some_and(|pt| inside(t.inset(-4., -4.), pt));
            s.c.fade(
                t,
                t.h.min(t.w) * 0.5,
                p.muted,
                if over { 0.68 } else { 0.27 },
            );
        }
        s.end_pane(b.h);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::NaiveDate;

    #[test]
    fn timeline_tab_selection_distinguishes_pending_and_completed_on_one_day() {
        let date = NaiveDate::from_ymd_opt(2026, 12, 23).unwrap();
        let open = Act::Day(date, false);
        let done = Act::Day(date, true);
        assert!(filter_active(Some((date, false)), open));
        assert!(!filter_active(Some((date, false)), done));
        assert!(!filter_active(Some((date, true)), open));
        assert!(filter_active(Some((date, true)), done));
        assert!(!filter_active(None, open));
        assert!(!filter_active(None, done));
        assert!(!filter_active(Some((date.succ_opt().unwrap(), true)), done));
    }
}
