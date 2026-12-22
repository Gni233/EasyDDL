use super::*;
const NARROW: f32 = 708.;

fn row_columns(tile: Rect, metadata: f32) -> (f32, f32, f32, f32) {
    let left = tile.x + 12.;
    let right = tile.right() - 12.;
    let width = metadata.min((tile.w * 0.43 - 15.).max(0.));
    let text_left = right - width;
    let dot = text_left - 9.;
    let title_width = (dot - 13. - left).max(1.);
    (left, title_width, text_left, dot)
}

fn search_slot(header: Rect, start: f32, boundary: f32, y: f32, consumed: &mut f32) -> Rect {
    let available = boundary - start - 10.;
    if available >= 100. {
        return rect(start, y - 2., available.min(400.), 38.);
    }
    // A native edit must have its own space instead of painting over a button.
    let field = rect(
        header.x,
        header.y + *consumed + 3.,
        header.w.min(400.),
        38.,
    );
    *consumed += 46.;
    field
}
pub(super) fn tile(s: &Ui<'_>, b: Rect) {
    let r = s.rad(16.);
    s.c.fill(b, r, s.p.surface);
    s.c.stroke(b, r, blend(s.p.paper, s.p.edge, 0.58), 1.);
}

impl Agenda {
    pub(crate) fn backdrop(&self, s: &mut Ui<'_>, b: Rect) {
        let pane = rect(b.x + 23., b.y, b.w - 46., 64.);
        self.header(s, pane);
    }
    pub(super) fn draw(&mut self, s: &mut Ui<'_>, b: Rect) {
        self.narrow = b.w < NARROW;
        let pad = if self.narrow {
            12.
        } else {
            (b.w * 0.022).round().clamp(18., 36.)
        };
        let top = if b.h < 570. { 56. } else { 66. };
        let head = rect(b.x + pad, b.y, b.w - pad * 2., top);
        let occupied = self.header(s, head);
        let mut body = rect(
            head.x,
            b.y + occupied,
            head.w,
            (b.h - occupied - 12.).max(1.),
        );
        if !self.ready {
            return;
        }
        if self.order.is_empty() {
            self.empty(s, body);
            return;
        }
        let ceiling = (body.h * 0.43).min((body.h - 218.).max(145.)).min(345.);
        let f = self.compute_axis(s, body.w, ceiling);
        if f.height > 0. {
            let bottom = s.theme.style.timeline == "below";
            let foot = if bottom { 58. } else { 0. };
            if bottom && body.h - f.height - foot < 165. {
                // Do not create a cramped reader just to reserve the bottom row.
                let t = rect(body.x, body.y, body.w, f.height);
                self.axis_view(s, t, &f);
                body.h -= f.height + 12.;
                body.y += f.height + 12.;
            } else {
                let y = if bottom {
                    body.bottom() - f.height - foot
                } else {
                    body.y
                };
                self.axis_view(s, rect(body.x, y, body.w, f.height), &f);
                let separator = if bottom { y - 6. } else { y + f.height + 6. };
                s.divider(rect(body.x, separator, body.w, 1.));
                body.h -= (f.height + 16.) + foot;
                if !bottom {
                    body.y += f.height + 16.;
                }
            }
        }
        if self.narrow {
            if self.showing_list || self.selected.is_none() {
                self.list(s, body);
            } else {
                self.detail(s, body);
            }
            return;
        }
        let style = &s.theme.style;
        let prop = style.list_share as f32 / 100.;
        if style.stacked() && body.h >= 358. {
            let h = (body.h * prop).round().clamp(100., body.h - 226.);
            let row = rect(
                body.x,
                if style.list_first() {
                    body.y
                } else {
                    body.bottom() - h
                },
                body.w,
                h,
            );
            let detail = rect(
                body.x,
                if style.list_first() {
                    row.bottom() + 8.
                } else {
                    body.y
                },
                body.w,
                body.h - h - 8.,
            );
            self.list(s, row);
            self.detail(s, detail);
        } else {
            let gap = s.gap(12).clamp(10., 16.);
            let w = (body.w * prop)
                .round()
                .clamp(233., (body.w - 409.).max(233.));
            let row = rect(
                if style.list_first() {
                    body.x
                } else {
                    body.right() - w
                },
                body.y,
                w,
                body.h,
            );
            let details = rect(
                if style.list_first() {
                    row.right() + gap
                } else {
                    body.x
                },
                body.y,
                body.w - w - gap,
                body.h,
            );
            self.list(s, row);
            self.detail(s, details);
        }
    }
    fn header(&self, s: &mut Ui<'_>, b: Rect) -> f32 {
        let p = s.p;
        let y = b.cy() - 17.;
        let mut x = b.right();
        x -= 34.;
        s.glyph(
            rect(x, y, 34., 34.),
            Act::Settings(Section::General),
            Icon::Settings,
            "设置",
            Tone::Plain,
            20.,
        );
        let check = if self.busy {
            "检查中"
        } else {
            "检查全部"
        };
        let check_w = s.button_width(check, Some(Icon::CheckAll));
        x -= check_w + 9.;
        let tone = if self.busy || self.read_only {
            Tone::Disabled
        } else {
            Tone::Outline
        };
        s.action(
            rect(x, y, check_w, 34.),
            Act::CheckAll,
            check,
            tone,
            Some(Icon::CheckAll),
        );
        x -= 43.;
        let boundary = x;
        let mut consumed = b.h;
        let split_offer = self.recommend && b.w < 818.;
        if self.recommend {
            let area = if split_offer {
                consumed += 51.;
                rect(b.x, b.bottom(), b.w, 42.)
            } else {
                x -= 278.;
                rect(x, y - 4., 269., 42.)
            };
            s.c.fill(area, s.rad(13.), p.surface);
            s.c.stroke(area, s.rad(13.), p.edge, 1.);
            s.label(
                rect(area.x + 13., area.y, area.w - 124., 42.),
                "把最近 DDL 放到桌面",
                13.,
                500,
                p.body,
                Align::Left,
            );
            s.button(
                rect(area.right() - 108., area.y + 5., 55., 32.),
                Act::AcceptCard,
                "添加",
                Tone::Primary,
            );
            s.glyph(
                rect(area.right() - 42., area.y + 5., 32., 32.),
                Act::HideCard,
                Icon::Close,
                "暂不添加",
                Tone::Subtle,
                17.,
            );
        }
        let mut start = b.x;
        if self.narrow && self.selected.is_some() && !self.showing_list {
            s.glyph(
                rect(start, y, 34., 34.),
                Act::SwitchList,
                Icon::ArrowLeft,
                "返回列表",
                Tone::Plain,
                20.,
            );
            start += 40.;
        }
        if let Some(search) = &self.search {
            let box1 = search_slot(b, start, x, y, &mut consumed);
            let mut edit = field(SEARCH, Kind::Line, "搜索事项", search);
            edit.hint = "搜索事项或原文".into();
            s.input_box(box1, edit);
            s.glyph(
                rect(boundary, y, 34., 34.),
                Act::ClearSearch,
                Icon::Close,
                "关闭搜索",
                Tone::Subtle,
                20.,
            );
        } else {
            s.glyph(
                rect(boundary, y, 34., 34.),
                Act::Search,
                Icon::Search,
                "搜索事项",
                Tone::Subtle,
                20.,
            );
            let space = (x - start - 8.).max(1.);
            let area = rect(start, y - 1., space, 36.);
            if self.read_only {
                s.action(
                    area,
                    Act::Pref(Pref::Recovery),
                    "只读模式 · 检查备份",
                    Tone::On,
                    Some(Icon::Alert),
                );
            } else if self.filtered() {
                let text = if let Some((d, closed)) = self.day {
                    format!(
                        "{}{} · {} 项",
                        dates::label(d, self.today),
                        if closed { "已处理" } else { "" },
                        self.ids.len()
                    )
                } else {
                    format!("汇入结果 · {} 项", self.ids.len())
                };
                let tag = Rect {
                    w: (s.text_width(&text, 14., 500) + 50.).min(area.w),
                    ..area
                };
                s.action(tag, Act::ResetFilter, &text, Tone::Soft, Some(Icon::Close));
            } else if let Some((id, caption)) = &self.nearest {
                let hit = Rect {
                    w: space.min(s.text_width(caption, 14., 500) + 1.),
                    ..area
                };
                let v = s.control(hit, Act::Locate(*id), caption, Role::Link, true);
                s.c.text(
                    hit,
                    caption,
                    s.sz(14.),
                    500,
                    if v.hover { p.ink } else { p.body },
                    Align::Left,
                );
                if v.hover {
                    s.c.fill(rect(hit.x, hit.bottom() - 5., hit.w, 1.), 0., p.axis);
                }
                s.focus_ring(hit, v, 7.);
            } else if !self.order.is_empty() {
                let caption = if self.ids.is_empty() {
                    "待办已经清空"
                } else {
                    "暂时没有即将截止的事项"
                };
                s.label(area, caption, 14., 450, p.muted, Align::Left);
            }
        }
        consumed
    }
    fn list(&mut self, s: &mut Ui<'_>, b: Rect) {
        let p = s.p;
        let step = s.sz(38.) + s.gap(24);
        let pad = 8.;
        let full = step * self.ids.len() as f32;
        let bottom = if b.right() > s.root.cx() - 114.
            && b.x < s.root.cx() + 114.
            && b.bottom() > s.root.bottom() - 72.
        {
            70.
        } else {
            0.
        };
        if self.reveal {
            if let Some(idx) = self.ids.iter().position(|id| Some(*id) == self.selected) {
                let slot = s.input.scroll(LIST);
                let top = step * idx as f32;
                if top < slot.offset {
                    slot.set(top);
                } else if top + step > slot.offset + b.h - bottom {
                    slot.set(top + step - b.h + bottom);
                }
            }
            self.reveal = false;
        }
        let start = s.pane(LIST, b);
        if self.ids.is_empty() {
            let h = (b.h - bottom).max(80.);
            let t = if self.filtered() {
                "没有找到匹配事项"
            } else {
                "暂无待处理事项"
            };
            s.label(
                rect(b.x, start + h * 0.40, b.w, 28.),
                t,
                14.,
                500,
                p.muted,
                Align::Center,
            );
            if self.filtered() {
                s.button(
                    rect(b.cx() - 49., start + h * 0.40 + 34., 98., 34.),
                    Act::ResetFilter,
                    "清除条件",
                    Tone::Outline,
                );
            }
        }
        // Keep the metadata lane and marker at a common x across visible rows.
        let metadata = s
            .text_width("约 23:59", 13., 600)
            .max(s.text_width("2026-12-31", 13., 600))
            .max(s.text_width("还剩 23 小时 59 分", 12., 400));
        let begin = ((b.y - start) / step).floor().max(0.) as usize;
        for (index, id) in self.ids.iter().enumerate().skip(begin) {
            let y = start + step * index as f32;
            if y > b.bottom() {
                break;
            }
            let tile = rect(b.x, y, b.w - pad, step - 4.);
            let row = &self.rows[id];
            let selected = self.selected == Some(*id);
            let v = s.control(
                tile,
                Act::Pick(*id),
                &format!("{}，{} {}", row.title, row.note, row.caption),
                Role::ListItem(selected),
                true,
            );
            let r = s.rad(11.);
            if selected || v.hover {
                let bg = if v.down {
                    p.edge
                } else if selected {
                    p.selected
                } else {
                    blend(p.paper, p.selected, 0.58)
                };
                s.c.fill(tile, r, bg);
            }
            let muted = row.archived || row.status == DeadlineStatus::Past;
            let main = if muted {
                p.muted
            } else if selected {
                p.ink
            } else {
                p.body
            };
            let weight = if selected { 650 } else { 550 };
            let (leading, name_width, date_left, dot) = row_columns(tile, metadata);
            let date_width = tile.right() - 12. - date_left;
            let line = s.sz(20.);
            let center = tile.cy();
            let title = rect(leading, center - line - 1., name_width, line + 2.);
            let first = rect(date_left, center - line - 1., date_width, line + 2.);
            let second = rect(date_left, center + 1., date_width, line);
            let size = s.sz(15.);
            if row.subject.is_empty() && s.c.measure(&row.title, size, weight) > name_width {
                s.c.paragraph(
                    rect(leading, center - line, name_width, line * 2.),
                    &row.title,
                    size,
                    weight,
                    line,
                    main,
                    Align::Left,
                );
            } else {
                let shift = if row.subject.is_empty() {
                    line * 0.48
                } else {
                    0.
                };
                s.c.text(
                    title.shift(0., shift),
                    &row.title,
                    size,
                    weight,
                    main,
                    Align::Left,
                );
                if !row.subject.is_empty() {
                    s.c.text(
                        rect(leading, second.y, name_width, line),
                        &row.subject,
                        s.sz(12.),
                        400,
                        p.muted,
                        Align::Left,
                    );
                }
            }
            let urgent = row.status == DeadlineStatus::Urgent && !muted;
            let ink = if urgent { p.urgent_text } else { main };
            let shift = if row.note.is_empty() { line * 0.48 } else { 0. };
            let time_box = first.shift(0., shift);
            s.dot(
                dot,
                time_box.cy(),
                3.6,
                row.status,
                muted,
            );
            s.c.text(
                time_box,
                &row.caption,
                s.sz(13.),
                if urgent { 600 } else { 500 },
                ink,
                Align::Right,
            );
            s.c.text(second, &row.note, s.sz(12.), 400, p.muted, Align::Right);
            s.focus_ring(tile, v, r);
        }
        s.end_pane(full + bottom);
    }
    fn empty(&self, s: &mut Ui<'_>, b: Rect) {
        let p = s.p;
        let cy = b.cy() - 40.;
        crate::guide::timeline_glyph(s, b.cx(), cy - 52., 1.);
        s.label(
            rect(b.x, cy - 6., b.w, 42.),
            "从第一份作业开始",
            23.,
            650,
            p.ink,
            Align::Center,
        );
        s.label(
            rect(b.x, cy + 35., b.w, 32.),
            "连接国科大在线，或把作业通知粘贴到汇入。",
            14.,
            400,
            p.muted,
            Align::Center,
        );
        let x = b.cx() - 133.;
        s.button(
            rect(x, cy + 88., 144., 40.),
            Act::LinkCampus,
            "连接国科大在线",
            Tone::Primary,
        );
        s.button(
            rect(x + 154., cy + 88., 112., 40.),
            Act::Page(Page::Intake),
            "去汇入",
            Tone::Outline,
        );
        s.button(
            rect(b.cx() - 60., cy + 141., 120., 34.),
            Act::Demo(Demo::Load),
            "先看示例",
            Tone::Subtle,
        );
    }
}

#[cfg(test)]
mod proportion_tests {
    use super::*;

    #[test]
    fn date_lane_leaves_title_and_status_dot_separate_at_narrow_widths() {
        for width in [220., 296., 520.] {
            let tile = rect(18., 0., width, 58.);
            let (left, title, metadata, dot) = row_columns(tile, 144.);
            assert!(title >= width * 0.42, "{width}: {title}");
            assert!((dot - (left + title) - 13.).abs() < 0.01);
            assert!((metadata - dot - 9.).abs() < 0.01);
            assert!(metadata < tile.right() - 12.);
        }
    }

    #[test]
    fn search_field_moves_to_its_own_row_before_overlapping_controls() {
        let header = rect(12., 0., 320., 56.);
        let mut consumed = 107.;
        let narrow = search_slot(header, 52., 145., 11., &mut consumed);
        assert_eq!((narrow.x, narrow.y, narrow.w), (12., 110., 320.));
        assert!(narrow.bottom() <= consumed);
        let mut consumed = 56.;
        let wide = search_slot(header, 52., 240., 11., &mut consumed);
        assert_eq!(wide.right(), 230.);
        assert_eq!(consumed, 56.);
    }
}
