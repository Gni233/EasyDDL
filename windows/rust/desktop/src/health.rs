//! Source health and updates share the same immutable dashboard.
use crate::view::*;
use chrono::{DateTime, Datelike, Local};
use easyddl_actions::{self as actions, Connection, Health, Snapshot};
use easyddl_domain::Inbox;
use easyddl_sources::{Action, Control, Dashboard, Row};

#[derive(Default)]
pub(crate) struct Sources {
    pub(crate) view: Option<Box<Dashboard>>,
    pub(crate) active: u32,
    pub(crate) updates: Vec<actions::Update>,
    pub(crate) history: bool,
    pub(crate) managing: bool,
    pub(crate) detail_open: bool,
    pub(crate) narrow: bool,
}
fn key(row: &Row) -> u32 {
    id_of(&row.connection.key)
}
fn source_row_columns(slot: Rect, status_width: f32) -> (Rect, Rect) {
    let status_width = status_width.min(slot.w * 0.42);
    let status = rect(
        slot.right() - status_width - 12.,
        slot.cy() - 13.,
        status_width,
        26.,
    );
    let leading = slot.x + 65.;
    let name = rect(
        leading,
        // Keep the centered title baseline, but leave room for descenders
        // in mixed Latin/CJK names at the maximum text-size preference.
        slot.cy() - 25.,
        (status.x - leading - 12.).max(1.),
        28.,
    );
    (name, status)
}
fn color(p: Palette, state: Health) -> u32 {
    match state {
        Health::Healthy => p.green,
        Health::Attention => p.urgent_text,
        Health::Checking => p.accent_text,
        _ => p.muted,
    }
}
fn can_check_all(d: &Dashboard) -> bool {
    !d.checking && d.controls.iter().any(|c| c.enabled && c.action == Action::CheckAll)
}
fn needs_course_login(row: &Row) -> bool {
    let c = &row.connection;
    c.key == "course:UCAS"
        && c.configured
        && c.recent_health == Health::Attention
        && row
            .controls
            .iter()
            .any(|a| a.enabled && a.action == Action::LoginUcas)
        && !row
            .controls
            .iter()
            .any(|a| matches!(&a.action, Action::Recheck(source) if source == "UCAS"))
}
fn status_label(row: &Row) -> &'static str {
    let c = &row.connection;
    if !c.configured {
        "未接入"
    } else if needs_course_login(row) {
        "需要登录"
    } else {
        c.recent_health.label()
    }
}
fn primary_source_action(row: &Row) -> Option<usize> {
    let login = needs_course_login(row);
    row.controls.iter().position(|a| {
        a.enabled
            && (login && a.action == Action::LoginUcas
                || row.connection.recent_health == Health::Attention
                    && matches!(&a.action, Action::Recheck(_)))
    })
}
fn short_when(ms: i64) -> String {
    let Some(time) = DateTime::from_timestamp_millis(ms) else {
        return String::new();
    };
    let t = time.with_timezone(&Local);
    if t.date_naive() == Local::now().date_naive() {
        format!("今天 {}", t.format("%H:%M"))
    } else {
        t.format("%-m月%-d日 %H:%M").to_string()
    }
}
fn control_key(c: &Control) -> u32 {
    id_of((c.label.as_str(), format!("{:?}", c.action)))
}
impl Sources {
    pub(crate) fn refresh(&mut self, view: Box<Dashboard>) {
        if !view.rows.iter().any(|r| key(r) == self.active) {
            self.active = view.rows.first().map_or(0, key);
        }
        self.view = Some(view)
    }
    pub(crate) fn show(&mut self, source: &str) {
        self.history = false;
        self.managing = false;
        self.detail_open = !source.is_empty();
        if let Some(row) = self.view.as_ref().and_then(|d| {
            d.rows.iter().find(|r| {
                r.connection.key == source
                    || r.connection.key.ends_with(&format!(":{source}"))
                    || r.connection.label == source
            })
        }) {
            self.active = key(row);
        }
    }
    pub(crate) fn control(&self, id: u32, index: usize, cap: u32) -> Option<Action> {
        let d = self.view.as_ref()?;
        let controls = if id == 0 {
            &d.controls
        } else {
            &d.rows.iter().find(|r| key(r) == id)?.controls
        };
        let ctrl = controls
            .get(index)
            .filter(|c| c.enabled && control_key(c) == cap)?;
        Some(ctrl.action.clone())
    }
    pub(crate) fn draw(&mut self, s: &mut Ui<'_>, b: Rect, book: &Inbox) {
        let p = s.p;
        let pad = (b.w * 0.035).clamp(15., 48.);
        let width = (b.w - pad * 2.).min(1380.);
        let x = (b.cx() - width * 0.5).round();
        self.narrow = width < 704.;
        let mut y = b.y + if b.h < 555. { 12. } else { 23. };
        let Some(d) = &self.view else {
            let message = rect(x, y, width, 36.);
            s.label(message, "正在读取来源状态…", 15., 500, p.muted, Align::Left);
            s.accessible(message, "正在读取来源状态");
            return;
        };
        let back = self.history || self.managing || self.narrow && self.detail_open;
        let title = if self.history {
            "更新"
        } else if self.managing {
            "接入来源"
        } else {
            "来源"
        };
        let mut left = x;
        if back {
            s.glyph(
                rect(x - 6., y + 1., 34., 34.),
                Act::Sources,
                Icon::ArrowLeft,
                "返回来源",
                Tone::Plain,
                21.,
            );
            left += 37.;
        }
        s.label(
            rect(left, y - 3., 145., 41.),
            title,
            23.,
            650,
            p.ink,
            Align::Left,
        );
        let end = x + width;
        if self.history {
            if let Some(last) = self.updates.iter().map(|u| u.sequence).max() {
                s.action(
                    rect(end - 136., y, 136., 36.),
                    Act::MarkUpdates(last),
                    "全部标为已读",
                    Tone::Outline,
                    Some(Icon::Check),
                );
            }
        } else {
            let mut right = end;
            if !self.managing {
                let w = s.button_width("接入来源", Some(Icon::Plus));
                right -= w;
                s.action(
                    rect(right, y, w, 36.),
                    Act::Manage,
                    "接入来源",
                    Tone::Primary,
                    Some(Icon::Plus),
                );
                right -= 10.;
            }
            let text = if d.checking {
                "检查中"
            } else {
                "检查全部"
            };
            let check = s.button_width("检查全部", Some(Icon::CheckAll));
            right -= check;
            s.action(
                rect(right, y, check, 36.),
                Act::CheckAll,
                text,
                if can_check_all(d) {
                    Tone::Outline
                } else {
                    Tone::Disabled
                },
                Some(Icon::CheckAll),
            );
            if !self.managing {
                let label = if self.updates.is_empty() {
                    "更新".into()
                } else {
                    format!("更新 {}", self.updates.len())
                };
                let w = s.button_width(&label, None);
                if right - w - 9. > left + 64. {
                    s.button(
                        rect(right - w - 9., y, w, 36.),
                        Act::UpdateList,
                        &label,
                        Tone::Soft,
                    );
                }
            }
        }
        y += if b.h < 555. { 51. } else { 58. };
        let end_y = b.bottom() - 17.;
        if self.history {
            return self.show_history(s, rect(x, y, width, end_y - y), book);
        }
        if !self.managing && !back {
            if let Some(stat) = &d.statistics {
                let h = if b.h < 555. { 61. } else { 78. };
                summary(s, rect(x, y, width, h), stat);
                y += h + 15.;
            }
        }
        let body = rect(x, y, width, end_y - y);
        if self.managing {
            setup(s, body, d);
        } else {
            let details = d.rows.iter().find(|r| key(r) == self.active);
            let side = (width * 0.36).clamp(300., 438.);
            if !self.narrow || !self.detail_open {
                let list = if self.narrow {
                    body
                } else {
                    Rect {
                        w: body.w - side - 16.,
                        ..body
                    }
                };
                self.rows(s, list, d);
            }
            if !self.narrow || self.detail_open {
                let right = if self.narrow {
                    body
                } else {
                    rect(end - side, y, side, body.h)
                };
                if let Some(row) = details {
                    connection(s, right, row, d.statistics.as_ref());
                } else {
                    setup(s, right, d);
                }
            }
        }
    }
    fn rows(&self, s: &mut Ui<'_>, b: Rect, d: &Dashboard) {
        let p = s.p;
        panel(s, b);
        let start = s.pane(SOURCES, b.inset(2., 4.));
        let mut y = start + 6.;
        for row in &d.rows {
            let c = &row.connection;
            let slot = rect(b.x + 9., y, b.w - 20., s.sz(49.) + s.gap(23));
            if s.visible(slot) {
                let selected = !self.narrow && key(row) == self.active;
                let v = s.control(
                    slot,
                    Act::Source(key(row)),
                    &format!("{} · {} · {}", c.label, status_label(row), row.detail),
                    Role::ListItem(selected),
                    true,
                );
                if selected || v.hover {
                    s.c.fill(slot, s.rad(12.), if selected { p.selected } else { p.rail });
                }
                let icon = rect(slot.x + 13., slot.cy() - 19., 38., 38.);
                s.c.fill(icon, s.rad(11.), if selected { p.surface } else { p.rail });
                source_icon(s, c, icon);
                let state = status_label(row);
                let status_width = s.text_width(state, 12., 550) + 18.;
                let (name, status) = source_row_columns(slot, status_width);
                s.c.text(name, &c.label, s.sz(16.), 650, p.ink, Align::Left);
                s.c.text(
                    rect(name.x, name.bottom(), name.w, 24.),
                    &if c.last_success_at > 0 {
                        format!("{}  ·  {}", row.category, short_when(c.last_success_at))
                    } else {
                        row.category.clone()
                    },
                    s.sz(12.),
                    450,
                    p.muted,
                    Align::Left,
                );
                let fg = color(p, c.recent_health);
                s.c.fade(status, 10., fg, 0.09);
                s.c.text(status, state, s.sz(12.), 550, fg, Align::Center);
                s.focus_ring(slot, v, 11.);
            }
            y += slot.h + 4.;
        }
        if !d.summary.trim().is_empty() {
            y += 9.;
            y += s.paragraph(
                rect(b.x + 23., y, b.w - 44., 1.),
                &d.summary,
                12.,
                400,
                19.,
                p.muted,
            );
        }
        s.end_pane(y - start + tail(s, b));
    }
    fn show_history(&self, s: &mut Ui<'_>, b: Rect, book: &Inbox) {
        let p = s.p;
        panel(s, b);
        if self.updates.is_empty() {
            s.label(b, "已经看完所有更新", 14., 500, p.muted, Align::Center);
            return;
        }
        let start = s.pane(HISTORY, b.inset(1., 6.));
        let mut y = start + 4.;
        for u in &self.updates {
            let Some(item) = book.item(u.item_id) else {
                continue;
            };
            let row = rect(b.x + 10., y, b.w - 22., 67.);
            if s.visible(row) {
                let title = easyddl_rules::formatted_title(book, item);
                let caption = u.caption(item, false);
                let v = s.control(
                    row,
                    Act::Locate(item.id),
                    &format!("{title}，{caption}"),
                    Role::Button,
                    true,
                );
                if v.hover {
                    s.c.fill(row, s.rad(10.), p.rail);
                }
                s.c.dot(row.x + 16., row.cy() - 10., 3.1, p.undated_mark);
                let name = rect(row.x + 32., row.y + 9., row.w - 76., 24.);
                s.c.text(name, &title, s.sz(15.), 600, p.ink, Align::Left);
                s.c.text(
                    name.shift(0., 24.),
                    &caption,
                    s.sz(13.),
                    400,
                    p.muted,
                    Align::Left,
                );
                Icon::Chevron.draw(
                    s.c,
                    rect(row.right() - 29., row.cy() - 8., 16., 16.),
                    p.muted,
                );
                s.focus_ring(row, v, 10.);
            }
            y += 69.;
        }
        s.end_pane(y - start + tail(s, b));
    }
}
fn tail(s: &Ui<'_>, b: Rect) -> f32 {
    let dock = crate::dock::resting(s);
    if b.right() > dock.x && b.x < dock.right() {
        62.
    } else {
        18.
    }
}
fn source_icon(s: &Ui<'_>, c: &Connection, b: Rect) {
    let p = s.p;
    match c.key.as_str() {
        "notification:QQ" => s.c.text(b, "Q", 18., 650, p.body, Align::Center),
        "notification:WECHAT" => Icon::Chat.draw(s.c, b.inset(9., 9.), p.body),
        key if key.starts_with("course:") => Icon::Book.draw(s.c, b.inset(9., 9.), p.body),
        _ => Icon::Link.draw(s.c, b.inset(9., 9.), p.body),
    }
}
fn panel(s: &Ui<'_>, b: Rect) {
    let r = s.rad(16.);
    s.c.fill(b, r, s.p.surface);
    s.c.stroke(b, r, blend(s.p.paper, s.p.edge, 0.78), 1.);
}
fn summary(s: &mut Ui<'_>, b: Rect, data: &Snapshot) {
    panel(s, b);
    let p = s.p;
    let weekly = |count: usize| {
        if data.week_coverage_complete || data.connected_count == 0 {
            count.to_string()
        } else if count == 0 {
            "—".to_owned()
        } else {
            format!("{count}+")
        }
    };
    let mut slots = [
        (data.connected_count.to_string(), "已接入来源"),
        (data.automatic_healthy_count.to_string(), "正常自动汇入"),
        (weekly(data.week_originals), "本周收录原文"),
        (weekly(data.week_new_items), "本周新增事项"),
    ];
    let w = b.w * 0.25;
    for (i, (value, label)) in slots.iter_mut().enumerate() {
        let x = b.x + w * i as f32;
        let left = x + (w * 0.11).min(26.);
        if i > 0 {
            s.c.fill(rect(x, b.y + 15., 1., b.h - 30.), 0., p.edge);
        }
        s.label(
            rect(left, b.cy() - 25., w - 15., 29.),
            value,
            21.,
            650,
            p.ink,
            Align::Left,
        );
        s.label(
            rect(left, b.cy() + 4., w - 15., 22.),
            label,
            12.,
            400,
            p.muted,
            Align::Left,
        );
    }
}
fn controls(
    s: &mut Ui<'_>,
    b: Rect,
    id: u32,
    entries: &[Control],
    primary: Option<usize>,
) -> f32 {
    button_flow(
        s,
        b,
        entries
            .iter()
            .enumerate()
            .filter(|(_, c)| id != 0 || c.action != Action::CheckAll)
            .map(|(i, c)| {
                // This index still addresses the original Dashboard control.
                let action = Act::SourceAction(id, i, control_key(c));
                (
                    action,
                    c.label.clone(),
                    if !c.enabled {
                        Tone::Disabled
                    } else if primary == Some(i) {
                        Tone::Primary
                    } else {
                        Tone::Outline
                    },
                )
            }),
        8.,
        35.,
    )
}
fn setup(s: &mut Ui<'_>, b: Rect, d: &Dashboard) {
    let p = s.p;
    panel(s, b);
    let start = s.pane(CONNECTION, b.inset(2., 6.));
    let x = b.x + 22.;
    let w = b.w - 44.;
    let mut y = start + 19.;
    if !d.notifications.is_empty() {
        s.label(rect(x, y, w, 24.), "系统通知", 16., 650, p.ink, Align::Left);
        y += 32.;
        y += s.paragraph(rect(x, y, w, 1.), &d.notifications, 14., 400, 23., p.muted) + 16.;
    }
    y = controls(s, rect(x, y, w, 1.), 0, &d.controls, None) + 18.;
    for row in &d.rows {
        s.divider(rect(x, y, w, 1.));
        y += 13.;
        s.label(
            rect(x, y, w, 24.),
            &row.connection.label,
            15.,
            600,
            p.ink,
            Align::Left,
        );
        y += 32.;
        y += s.paragraph(rect(x, y, w, 0.), &row.detail, 13., 400, 21., p.muted) + 13.;
        y = controls(s, rect(x, y, w, 1.), key(row), &row.controls, primary_source_action(row)) + 17.;
    }
    s.end_pane(y - start + tail(s, b));
}
fn connection(s: &mut Ui<'_>, b: Rect, row: &Row, stats: Option<&Snapshot>) {
    let p = s.p;
    panel(s, b);
    let c = &row.connection;
    let start = s.pane(CONNECTION, b.inset(2., 5.));
    let x = b.x + 20.;
    let w = b.w - 40.;
    let mut y = start + 13.;
    let icon = rect(x, y, 43., 43.);
    s.c.fill(icon, s.rad(12.), p.rail);
    source_icon(s, c, icon);
    s.label(
        rect(x + 55., y, w - 55., 23.),
        &c.label,
        17.,
        650,
        p.ink,
        Align::Left,
    );
    s.label(
        rect(x + 55., y + 25., w - 55., 18.),
        &row.category,
        12.,
        400,
        p.muted,
        Align::Left,
    );
    y += 61.;
    let state = c.recent_health;
    let color = color(p, state);
    let label = status_label(row);
    let success = if c.last_success_at > 0 {
        format!("上次成功：{}", short_when(c.last_success_at))
    } else {
        "尚无成功记录".into()
    };
    let label_width = s.text_width(label, 13., 600);
    let inline = label_width + s.text_width(&success, 12., 450) + 50. <= w;
    let height = if inline { 35. } else { 55. };
    s.c.fade(rect(x, y, w, height), s.rad(9.), color, 0.08);
    s.c.dot(x + 13., y + 17.5, 3.5, color);
    let status = rect(x + 24., y, (w - 35.).min(label_width + 2.), 35.);
    // Paint both parts, but expose one text node so the status isn't read twice.
    s.c.text(status, label, s.sz(13.), 600, color, Align::Left);
    let timestamp = if inline {
        rect(status.right() + 10., y, (x + w - status.right() - 21.).max(1.), 35.)
    } else {
        rect(x + 24., y + 28., (w - 35.).max(1.), 22.)
    };
    s.c.text(
        timestamp,
        &success,
        s.sz(12.),
        450,
        p.muted,
        if inline { Align::Right } else { Align::Left },
    );
    s.accessible(rect(x, y, w, height), &format!("{label}，{success}"));
    y += height + 11.;
    if !row.detail.is_empty() {
        y += s.paragraph(rect(x, y, w, 1.), &row.detail, 13., 400, 21., p.body) + 12.;
    }
    y = controls(s, rect(x, y, w, 1.), key(row), &row.controls, primary_source_action(row)) + 17.;
    if let Some(source) = stats.and_then(|data| data.sources.get(&c.key)) {
        s.divider(rect(x, y, w, 1.));
        y += 18.;
        s.label(
            rect(x, y, w * 0.54, 24.),
            "最近 7 天",
            14.,
            600,
            p.ink,
            Align::Left,
        );
        s.label(
            rect(x + w * 0.45, y, w * 0.55, 24.),
            &format!("收录 {} 条", source.total_originals),
            12.,
            450,
            p.muted,
            Align::Right,
        );
        y += 37.;
        let largest = source
            .days
            .iter()
            .map(|d| d.originals)
            .max()
            .unwrap_or_default()
            .max(1);
        let pitch = w / (source.days.len().max(1) as f32);
        let mut description = Vec::new();
        for (i, d) in source.days.iter().enumerate() {
            let x = x + i as f32 * pitch;
            let height = (47. * d.originals as f32 / largest as f32).max(2.);
            let today = i + 1 == source.days.len();
            let color = if today {
                p.body
            } else if d.coverage_complete {
                p.axis
            } else {
                p.edge
            };
            s.c.fill(
                rect(x + pitch * 0.25, y + 48. - height, pitch * 0.5, height),
                4f32.min(height * 0.5),
                color,
            );
            let caption = if today {
                "今"
            } else {
                ["一", "二", "三", "四", "五", "六", "日"]
                    [d.date.weekday().num_days_from_monday() as usize]
            };
            s.c.text(
                rect(x, y + 55., pitch, 20.),
                caption,
                s.sz(11.),
                450,
                p.muted,
                Align::Center,
            );
            description.push(format!("{} 收录 {} 条", d.date, d.originals));
        }
        s.accessible(rect(x, y, w, 75.), &description.join("，"));
        y += 84.;
    }
    if row.next_check > 0 {
        y += s.paragraph(
            rect(x, y, w, 0.),
            &format!("下次检查　{}", short_when(row.next_check)),
            12.,
            400,
            20.,
            p.muted,
        ) + 12.;
    }
    s.end_pane(y - start + tail(s, b));
}

#[cfg(test)]
mod tests {
    use super::*;

    fn control(action: Action, enabled: bool) -> Control {
        Control { label: String::new(), enabled, action }
    }

    #[test]
    fn source_title_uses_the_available_width_without_hitting_status() {
        let slot = rect(10., 0., 300., 72.);
        let (normal, normal_badge) = source_row_columns(slot, 42.);
        let (attention, attention_badge) = source_row_columns(slot, 62.);
        assert_eq!(normal.w, 169.);
        assert_eq!(attention.w, 149.);
        assert_eq!(normal.right() + 12., normal_badge.x);
        assert_eq!(attention.right() + 12., attention_badge.x);
        assert_eq!(normal_badge.right(), attention_badge.right());
        // Lowest spacing (75%) with both ends of the supported text scale.
        for text_scale in [0.90, 1.20] {
            let h = 49. * text_scale + (23_f32 * 0.75).round();
            let slot = rect(10., 0., 350., h);
            let (title, badge) = source_row_columns(slot, 76.);
            assert_eq!(title.h, 28.);
            assert!((title.cy() - slot.cy() + 11.).abs() < 0.01);
            assert!(title.y >= slot.y);
            assert!(title.bottom() + 24. <= slot.bottom());
            assert!(title.w >= 185. && badge.w == 76.);
        }
    }

    #[test]
    fn header_respects_check_capability_even_when_not_busy() {
        let mut view = Dashboard {
            rows: vec![],
            statistics: None,
            summary: String::new(),
            notifications: String::new(),
            notification_ready: false,
            checking: false,
            controls: vec![control(Action::CheckAll, false)],
        };
        assert!(!can_check_all(&view));
        view.controls[0].enabled = true;
        assert!(can_check_all(&view));
        view.checking = true;
        assert!(!can_check_all(&view));
    }

    #[test]
    fn source_status_distinguishes_setup_login_and_retry_with_cached_success() {
        let mut row = Row {
            connection: Connection { key: "course:UCAS".into(), ..Default::default() },
            category: String::new(),
            detail: String::new(),
            next_check: 0,
            controls: vec![control(Action::LoginUcas, true)],
        };
        assert_eq!(status_label(&row), "未接入");
        row.connection.configured = true;
        row.connection.recent_health = Health::Attention;
        row.connection.last_success_at = 123;
        assert_eq!(status_label(&row), "需要登录");
        assert_eq!(primary_source_action(&row), Some(0));

        row.controls.push(control(Action::Recheck("UCAS".into()), true));
        assert_eq!(status_label(&row), "需处理");
        assert_eq!(primary_source_action(&row), Some(1));

        row.connection.recent_health = Health::Healthy;
        assert_eq!(status_label(&row), "正常");
        assert_eq!(primary_source_action(&row), None);

        row.connection.recent_health = Health::Paused;
        row.controls.truncate(1);
        assert_eq!(status_label(&row), "已暂停");
    }
}
