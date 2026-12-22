use super::*;
use easyddl_assignments::{ImageState, View};

impl Agenda {
    pub(super) fn detail(&self, s: &mut Ui<'_>, outer: Rect) {
        let p = s.p;
        board::tile(s, outer);
        let Some(id) = self.selected else {
            let t = if self.ids.is_empty() {
                "暂时没有待处理事项"
            } else {
                "选择一项查看详情"
            };
            s.label(outer, t, 14., 400, p.muted, Align::Center);
            return;
        };
        let Some(row) = self.rows.get(&id) else {
            return;
        };
        let item = &self.book.items[row.position];
        let view = self.work.as_ref().map(|w| &w.view);
        if let Some(title) = view.and_then(|v| v.inline_title.as_ref()) {
            return embedded(s, outer, id, title);
        }
        let is_editor = view.is_some_and(|v| v.editor.is_some());
        let split = is_editor && outer.w >= 685. && outer.h >= 226.;
        let padding = s.gap(24).clamp(16., 30.).min(outer.w * 0.045);
        let mut reader = outer.inset(1., 2.);
        let dock = crate::dock::resting(s);
        let source_width = s.text_width(
            &format!("展开来源原文 · {} 条", item.evidence.len()),
            13.,
            450,
        ) + 23.;
        if split {
            // Leave enough room for the final source link beside the dock,
            // without taking a permanent footer out of the reading pane.
            let fit = reader.right() - padding - dock.right() - source_width - 10.;
            let ideal = (outer.w * 0.403).round();
            let side = if dock.x < reader.cx() && !item.evidence.is_empty() {
                ideal.min(fit.floor())
            } else {
                ideal
            }
            .clamp(302., 482.);
            reader.w -= side;
            let answer = rect(reader.right(), reader.y, side, reader.h);
            s.c.fill(
                rect(answer.x, answer.y + 20., 1., answer.h - 40.),
                0.,
                blend(p.surface, p.edge, 0.7),
            );
            self.writing(s, answer.inset(12., 4.), true);
        }
        let top = s.pane(READER, reader);
        let col = (reader.w - 2. * padding).min(s.theme.style.reading_width(900) as f32);
        let x = reader.cx() - col * 0.5;
        let mut y = top + s.gap(16);
        let is_demo = item.sample;
        if is_demo {
            s.label(
                rect(x, y, col, 20.),
                "示例事项",
                12.,
                500,
                p.muted,
                Align::Left,
            );
            y += 23.;
        }
        let size = if col > 500. { 25. } else { 22. };
        y += s.paragraph(
            rect(x, y, col, 1.),
            &row.title,
            size,
            650,
            size * 1.42,
            p.ink,
        ) + 5.;
        if !row.subject.is_empty() {
            s.label(
                rect(x, y, col, s.sz(21.)),
                &row.subject,
                13.,
                450,
                p.muted,
                Align::Left,
            );
            y += s.sz(24.);
        }
        y += 8.;
        y += self.deadline(s, rect(x, y, col, 0.), row, item);
        if !self.reminder.is_empty() {
            y += 7.;
            let t = if row.date.is_some_and(|d| d.approximate) {
                "估算时间暂不提醒，可在「更多」中校正。"
            } else {
                &self.reminder
            };
            y += s.paragraph(rect(x, y, col, 0.), t, 12., 400, 19., p.muted);
        }
        y += 18.;
        if let Some(v) = view {
            if !v.open_label.is_empty() {
                s.action(
                    rect(x, y, s.button_width(&v.open_label, Some(Icon::Open)), 34.),
                    Act::Work(id, WorkAct::Inline),
                    &v.open_label,
                    Tone::Outline,
                    Some(Icon::Open),
                );
                y += 47.;
            } else if !v.embedded && !item.link.is_empty() && !is_demo {
                let label = actions::action_label(item);
                s.action(
                    rect(x, y, s.button_width(label, Some(Icon::Open)), 34.),
                    Act::Item(id, EditKind::OpenLink),
                    label,
                    Tone::Outline,
                    Some(Icon::Open),
                );
                y += 47.;
            }
            let assigned = if v.prompts.is_empty() {
                v.overview.trim()
            } else {
                v.prompts.trim()
            };
            if !v.overview.trim().is_empty()
                && !v.prompts.trim().is_empty()
                && v.overview.trim() != v.prompts.trim()
            {
                y += s.paragraph(
                    rect(x, y, col, 0.),
                    v.overview.trim(),
                    14.,
                    400,
                    23.,
                    p.body,
                ) + 13.;
            }
            if !assigned.is_empty() {
                y += s.paragraph(rect(x, y, col, 0.), assigned, 15., 400, 25., p.body) + 12.;
            } else if !self.sample.trim().is_empty() {
                y += s.paragraph(rect(x, y, col, 0.), &self.sample, 15., 400, 25., p.body) + 12.;
            } else if v.missing_content && v.files.is_empty() && v.images.is_empty() {
                if self.work.as_ref().is_some_and(|w| w.loading) {
                    s.label(
                        rect(x, y, col, 25.),
                        "正在读取作业正文…",
                        13.,
                        400,
                        p.muted,
                        Align::Left,
                    );
                    y += 33.;
                } else {
                    y += s.paragraph(
                        rect(x, y, col, 0.),
                        "尚未收到作业正文。",
                        14.,
                        400,
                        22.,
                        p.muted,
                    ) + 8.;
                    s.action(
                        rect(x, y, 96., 34.),
                        Act::Work(id, WorkAct::Refresh),
                        "重新读取",
                        Tone::Soft,
                        Some(Icon::Rotate),
                    );
                    y += 44.;
                }
            }
            y = media(s, rect(x, y, col, 1.), v);
            y = self.archive(s, rect(x, y, col, 1.), v);
        }
        if is_editor && !split {
            // The narrow layout has one document scroll. Avoid nested wheels.
            let h = self.editor_height(s, col);
            self.writing(s, rect(x, y, col, h), false);
            y += h + 13.;
        }
        if is_demo && actions::sample_can_change(item) {
            let label = "模拟截止时间变更";
            s.button(
                rect(x, y, s.button_width(label, None), 35.),
                Act::Demo(Demo::Change),
                label,
                Tone::Soft,
            );
            y += 45.;
        }
        if !self.read_only {
            if let Some(info) = self.work.as_ref().and_then(|w| w.course.as_ref()) {
                if !info.description.is_empty()
                    && (info.unconfirmed_at > 0 || info.pending_link || item.submitted)
                {
                    y += s.paragraph(
                        rect(x, y, col, 0.),
                        &info.description,
                        13.,
                        400,
                        21.,
                        p.muted,
                    ) + 8.;
                    if info.action.is_some() && !info.action_label.is_empty() {
                        s.button(
                            rect(x, y, s.button_width(&info.action_label, None).min(col), 34.),
                            Act::Work(id, WorkAct::Review),
                            &info.action_label,
                            Tone::Soft,
                        );
                        y += 43.;
                    }
                }
            }
            y += 6.;
            let right = x + col;
            let more = rect(right - 36., y, 36., 34.);
            s.glyph(
                more,
                Act::More(id),
                Icon::Ellipsis,
                "更多操作",
                Tone::Outline,
                18.,
            );
            if !item.submitted && !dates::source_closed(item) {
                let label = if item.done {
                    "恢复待办"
                } else {
                    "标记已处理"
                };
                let w = s.button_width(label, None);
                s.button(
                    rect(more.x - 8. - w, y, w, 34.),
                    Act::Item(id, EditKind::Done(!item.done)),
                    label,
                    Tone::Outline,
                );
            }
            y += 48.;
        }
        let (end, clear) = self.evidence(s, rect(x, y, col, 1.), item);
        // Allow the last line of an expanded message to scroll past the dock.
        let obscured = reader.bottom() > dock.y
            && (self.original || !clear)
            && x < dock.right()
            && x + col > dock.x;
        let inset = if obscured {
            reader.bottom() - dock.y + 5.
        } else {
            9.
        };
        s.end_pane(end - top + inset);
    }
    fn deadline(&self, s: &mut Ui<'_>, b: Rect, row: &Row, item: &Item) -> f32 {
        let p = s.p;
        let id = item.id;
        let urgent = row.status == DeadlineStatus::Urgent && !row.archived;
        let content = row.date.map(|d| dates::card(d, self.last_update, urgent));
        let h = s.sz(62.) + s.gap(7);
        let b = Rect { h, ..b };
        let r = s.rad(13.);
        let bg = if urgent { p.urgent_surface } else { p.rail };
        s.c.fill(b, r, bg);
        let label = if item.submitted {
            "已提交"
        } else if item.done {
            "已处理"
        } else if item.kind == "SCHEDULE" {
            "开始时间"
        } else if row.date.is_some_and(|d| d.approximate) {
            "预计截止时间"
        } else {
            "截止时间"
        };
        s.dot(
            b.x + 18.,
            b.y + h * 0.31,
            3.7,
            row.status,
            row.archived && row.status != DeadlineStatus::Completed,
        );
        s.label(
            rect(b.x + 29., b.y + h * 0.31 - s.sz(10.), b.w - 44., s.sz(20.)),
            label,
            12.,
            450,
            p.muted,
            Align::Left,
        );
        let t = content.as_ref().map_or_else(
            || {
                if item.attention {
                    "截止时间待核对".to_owned()
                } else {
                    "时间待确认".to_owned()
                }
            },
            |d| d.time.replace("约 ", " ").replace("（估算）", ""),
        );
        let mut end = b.right() - 14.;
        if let Some(card) = content.filter(|card| !card.remaining.is_empty() && b.w >= 283.) {
            let slot = rect(end - 106., b.y + 4., 106., h - 8.);
            s.label(
                rect(slot.x, slot.cy() - s.sz(22.), slot.w, s.sz(23.)),
                &card.remaining,
                13.,
                650,
                p.urgent_text,
                Align::Right,
            );
            s.label(
                rect(slot.x, slot.cy() + 1., slot.w, s.sz(20.)),
                "24 小时内截止",
                12.,
                500,
                p.urgent_text,
                Align::Right,
            );
            end = slot.x - 3.;
        }
        let correction = if !self.read_only
            && row.date.is_none()
            && !row.archived
            && dates::editable(item)
        {
            let w = s.button_width("校正", None).max(70.);
            let button = rect(b.right() - w - 10., b.cy() - 16., w, 32.);
            end = end.min(button.x - 10.);
            Some(button)
        } else {
            None
        };
        let time = rect(b.x + 14., b.y + h * 0.43, (end - b.x - 14.).max(1.), h * 0.46);
        let size = if s.text_width(&t, 20., 650) > time.w { 17. } else { 20. };
        s.label(time, &t, size, 650, p.ink, Align::Left);
        if let Some(button) = correction {
            s.button(
                button,
                Act::Item(id, EditKind::Correct),
                "校正",
                Tone::Outline,
            );
        }
        h
    }
    fn evidence(&self, s: &mut Ui<'_>, b: Rect, item: &Item) -> (f32, bool) {
        if item.evidence.is_empty() {
            return (b.y, false);
        }
        s.divider(b);
        let p = s.p;
        let verb = if self.original { "收起" } else { "展开" };
        let label = format!("{verb}来源原文 · {} 条", item.evidence.len());
        // Choose from the available spans beside the fully expanded dock. Keep
        // the caption stable as the page scrolls and the full accessible name.
        let dock = crate::dock::resting(s);
        let right = (b.right() - dock.right() - 8.).clamp(0., b.w);
        let left = (dock.x - b.x - 8.).clamp(0., b.w);
        let count = item.evidence.len();
        let compact = format!("来源原文 · {count}");
        let short = format!("原文 · {count}");
        let widths =
            [&label, &compact, &short].map(|text| (text, s.text_width(text, 13., 450) + 27.));
        let (caption, w, x, clear) = widths
            .iter()
            .find(|(_, w)| *w <= right)
            .map(|&(text, w)| (text, w, b.right() - w, true))
            .or_else(|| {
                widths
                    .iter()
                    .find(|(_, w)| *w <= left)
                    .map(|&(text, w)| (text, w, b.x, true))
            })
            .unwrap_or_else(|| {
                let w = widths[0].1.min(b.w);
                (&label, w, b.right() - w, false)
            });
        let button = rect(x, b.y + 5., w, 36.);
        let v = s.control(
            button,
            Act::ToggleEvidence(item.id),
            &label,
            Role::Button,
            true,
        );
        let c = if v.hover { p.ink } else { p.muted };
        s.c.text(
            rect(button.x, button.y, button.w - 23., 36.),
            caption,
            s.sz(13.),
            450,
            c,
            Align::Right,
        );
        let icon = if self.original {
            Icon::Down
        } else {
            Icon::Chevron
        };
        icon.draw(
            s.c,
            rect(button.right() - 17., button.cy() - 8., 16., 16.),
            c,
        );
        s.focus_ring(button, v, 8.);
        let mut y = button.bottom();
        if self.original {
            for (n, e) in item.evidence.iter().enumerate() {
                let channel = match e.channel.as_str() {
                    "QQ" => "QQ",
                    "WECHAT" => "微信",
                    "CHAOXING" => "课程平台",
                    "IMPORT" => "手动汇入",
                    "WEB" => "网页",
                    "APP" => "应用通知",
                    _ => "来源",
                };
                let origin = if e.origin.is_empty() {
                    channel.to_owned()
                } else {
                    format!("{channel} · {}", e.origin)
                };
                let when = easyddl_reminders::stamp(e.time);
                s.label(
                    rect(b.x, y, b.w - 38., 25.),
                    &origin,
                    14.,
                    600,
                    p.body,
                    Align::Left,
                );
                s.glyph(
                    rect(b.right() - 32., y, 32., 30.),
                    Act::CopyText(item.id, n),
                    Icon::Copy,
                    "复制原文",
                    Tone::Subtle,
                    16.,
                );
                s.label(
                    rect(b.x, y + 24., b.w, 21.),
                    &when,
                    12.,
                    400,
                    p.muted,
                    Align::Left,
                );
                y += 51.;
                y += s.paragraph(rect(b.x, y, b.w, 0.), &e.body, 14., 400, 23., p.body) + 15.;
                if n + 1 < item.evidence.len() {
                    s.divider(rect(b.x, y, b.w, 1.));
                    y += 14.;
                }
            }
        }
        (y, clear)
    }
}
fn embedded(s: &mut Ui<'_>, b: Rect, id: i64, title: &str) {
    let p = s.p;
    s.label(
        rect(b.x + 17., b.y + 6., b.w - 172., 38.),
        title,
        15.,
        600,
        p.ink,
        Align::Left,
    );
    s.action(
        rect(b.right() - 133., b.y + 8., 120., 34.),
        Act::Work(id, WorkAct::Summary),
        "事项摘要",
        Tone::Soft,
        Some(Icon::ArrowLeft),
    );
    let mut available = b.h - 54.;
    let dock = crate::dock::resting(s);
    if b.right() > dock.x && b.x < dock.right() && b.bottom() > dock.y {
        available -= b.bottom() - dock.y + 7.;
    }
    s.map.child = Some(rect(b.x + 1., b.y + 52., b.w - 2., available.max(32.)));
}

fn media(s: &mut Ui<'_>, b: Rect, v: &View) -> f32 {
    let p = s.p;
    let mut y = b.y;
    let id = v.id;
    for (i, image) in v.images.iter().enumerate() {
        if let ImageState::Ready(thumbnail) = &image.state {
            let (w, h) = easyddl_assignments::fit_image(
                thumbnail.width,
                thumbnail.height,
                b.w.max(1.) as u32,
            );
            let area = rect(b.x, y, w as f32, h as f32);
            let visual = s.control(
                area,
                Act::Work(id, WorkAct::Image(i)),
                image.label(),
                Role::Button,
                true,
            );
            if s.visible(area) {
                let key = ((id_of((v.id, i, Arc::as_ptr(thumbnail) as usize)) as u64) << 32)
                    | thumbnail.bgra.len() as u64;
                s.c.image(
                    key,
                    area,
                    thumbnail.width,
                    thumbnail.height,
                    &thumbnail.bgra,
                );
                if visual.hover || visual.focus {
                    s.c.stroke(area, 0., p.axis, 1.);
                }
            }
            y = area.bottom() + 12.;
        } else {
            let area = rect(b.x, y, b.w, 38.);
            s.action(
                Rect {
                    w: (b.w - 56.).min(254.),
                    ..area
                },
                Act::Work(id, WorkAct::Image(i)),
                image.label(),
                Tone::Soft,
                Some(Icon::Eye),
            );
            if matches!(image.state, ImageState::Unavailable) {
                s.glyph(
                    rect(area.right() - 38., y, 38., 38.),
                    Act::Work(id, WorkAct::RetryImage(i)),
                    Icon::Rotate,
                    "重新读取缩略图",
                    Tone::Outline,
                    17.,
                );
            }
            y = area.bottom() + 12.;
        }
    }
    if v.files.is_empty() {
        return y;
    }
    s.label(
        rect(b.x, y, b.w * 0.55, 25.),
        "附件",
        15.,
        600,
        p.ink,
        Align::Left,
    );
    s.label(
        rect(b.cx(), y, b.w * 0.5, 25.),
        &format!("{} 个文件", v.files.len()),
        12.,
        400,
        p.muted,
        Align::Right,
    );
    y += 34.;
    let n = if b.w >= 660. { 2 } else { 1 };
    let w = (b.w - (n - 1) as f32 * 10.) / n as f32;
    let h = s.sz(42.) + 18.;
    for (i, file) in v.files.iter().enumerate() {
        let slot = rect(
            b.x + (i % n) as f32 * (w + 10.),
            y + (i / n) as f32 * (h + 9.),
            w,
            h,
        );
        if !s.visible(slot) {
            continue;
        }
        let r = s.rad(12.);
        s.c.fill(slot, r, p.surface);
        s.c.stroke(slot, r, p.edge, 1.);
        let mut right = slot.right() - 8.;
        if file.downloadable {
            right -= 34.;
            s.glyph(
                rect(right, slot.cy() - 17., 34., 34.),
                Act::Work(id, WorkAct::Download(i)),
                if file.downloading {
                    Icon::Time
                } else {
                    Icon::Download
                },
                &format!("下载 {}", file.name),
                if file.downloading {
                    Tone::Disabled
                } else {
                    Tone::Subtle
                },
                18.,
            );
        }
        if file.previewable {
            right -= 34.;
            s.glyph(
                rect(right, slot.cy() - 17., 34., 34.),
                Act::Work(id, WorkAct::File(i)),
                Icon::Eye,
                &format!("预览 {}", file.name),
                Tone::Subtle,
                18.,
            );
        }
        s.c.fill(
            rect(slot.x + 9., slot.cy() - 18., 34., 36.),
            s.rad(9.),
            p.rail,
        );
        Icon::File.draw(s.c, rect(slot.x + 17., slot.cy() - 9., 18., 18.), p.muted);
        let text = rect(slot.x + 53., slot.cy() - 22., right - slot.x - 57., 22.);
        s.label(text, &file.name, 13., 600, p.ink, Align::Left);
        s.label(
            text.shift(0., 22.),
            &file.metadata,
            12.,
            400,
            p.muted,
            Align::Left,
        );
    }
    y + v.files.len().div_ceil(n) as f32 * (h + 9.) + 6.
}
