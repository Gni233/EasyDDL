use super::*;
use easyddl_actions as actions;
use easyddl_dates as dates;
use easyddl_engine::EditItem;

impl App {
    pub(super) fn item_menu(&mut self, id: i64, b: Rect) -> Result {
        let item = self.agenda.book.item(id).ok_or("这条事项已更新。")?;
        let mut menu = Menu::new(b);
        let op = |kind| Act::Item(id, kind);
        let can_answer = self.agenda.work.as_ref().is_some_and(|w| {
            w.view.id == id && (w.view.editor.is_some() || !w.view.open_label.is_empty())
        });
        if !self.agenda.read_only {
            if dates::deadline_target(&self.agenda.book, item).is_some() {
                menu.entry(op(EditKind::Correct), "校正截止时间", Icon::Time);
            }
            if !item.closed()
                && easyddl_reminders::reminder_target(&self.agenda.book, item, wall()).is_some()
            {
                menu.entry(op(EditKind::Remind), "设置提醒", Icon::Bell);
            }
            if can_answer {
                menu.entry(
                    Act::Work(id, WorkAct::Platform),
                    "在独立作答窗口打开",
                    Icon::Open,
                );
            }
            if !item.sample {
                menu.entry(op(EditKind::Ask), "向 Agent 询问此事项", Icon::Chat);
                if !easyddl_ingest::duplicates_at(&self.agenda.book, id, wall()).is_empty() {
                    menu.entry(op(EditKind::Combine), "核对相似事项", Icon::Link);
                }
            }
        }
        menu.entry(op(EditKind::Activity), "查看变动记录", Icon::Book);
        if !self.agenda.read_only {
            menu.entry(op(EditKind::Delete), "删除事项", Icon::Trash);
        }
        self.popup(menu);
        Ok(())
    }

    pub(super) fn edit(&mut self, id: i64, kind: EditKind) -> Result {
        let observed = self.agenda.book.clone();
        let item = observed.item(id).ok_or("找不到这条事项。")?;
        let edit = |action| EditItem {
            id,
            observed: observed.clone(),
            action,
        };
        match kind {
            EditKind::Done(flag) => self.send(Command::Edit(edit(Change::Done(flag)))),
            EditKind::Delete => {
                self.show(Dialog::new("删除事项",format!("将从事项中删除「{}」。已开启跨设备同步时，其他设备也会收到此更改。课程平台上的作业不会受影响。",item.title),
                    Intent::Edit(edit(Change::Delete)),"删除").caution());
            }
            EditKind::Correct => {
                let d =
                    dates::deadline_target(&observed, item).ok_or("不能校正这条事项的时间。")?;
                let label = format!("当前时间  {}", dates::display(d.current()));
                let mut dialog = Dialog::new(
                    "校正截止时间",
                    label,
                    Intent::Edit(edit(Change::Correct(String::new()))),
                    "保存",
                )
                .edit(
                    VALUE,
                    Kind::Line,
                    "新的截止时间",
                    "",
                    "例如 12 月 18 日 20:00 或明晚十点",
                );
                if dates::corrected(item).is_some() {
                    dialog = dialog.option(
                        "恢复来源时间",
                        Act::Item(id, EditKind::ClearTime),
                        Tone::Soft,
                    );
                }
                self.show(dialog);
            }
            EditKind::ClearTime => {
                if let Some(d) = &mut self.dialog {
                    if matches!(&d.intent,Intent::Edit(e) if e.id==id&&matches!(e.action,Change::Correct(_)))
                    {
                        d.values.insert(VALUE, "恢复来源时间".into());
                        d.status.clear();
                        self.submit_dialog()?;
                    }
                }
            }
            EditKind::Remind => {
                let r = easyddl_reminders::reminder_target(&observed, item, wall())
                    .ok_or("请先确认完整的截止时间。")?;
                let value = r
                    .previous
                    .map_or_else(String::new, |minutes| minutes.to_string());
                self.show(
                    Dialog::new(
                        "设置提醒",
                        "只调整这一项。留空恢复汇入规则，填 0 关闭这条提醒。",
                        Intent::Edit(edit(Change::Remind(None))),
                        "保存",
                    )
                    .edit(VALUE, Kind::Line, "提前多少分钟", &value, "按汇入规则")
                    .option("提前 2 小时", Act::Choice(120), Tone::Soft)
                    .option("提前一天", Act::Choice(1440), Tone::Soft)
                    .option("跟随规则", Act::Choice(0), Tone::Plain),
                );
            }
            EditKind::Activity => {
                let list = actions::activity(item);
                let body = if list.is_empty() {
                    "还没有变动记录。".into()
                } else {
                    list.iter()
                        .map(|a| a.description())
                        .collect::<Vec<_>>()
                        .join("\n\n")
                };
                self.show(Dialog::info("变动记录", body));
            }
            EditKind::OpenLink => {
                let link = actions::action_entry(item).ok_or("没有可用的直达链接。")?;
                if item.kind == "HOMEWORK" {
                    self.work(id, Assignment::Inline);
                } else {
                    self.open_link(link.address)?;
                }
            }
            EditKind::Combine => {
                let mut d = Dialog::info("核对相似事项", "选择一项，先对比时间和来源。");
                for pair in easyddl_ingest::duplicates_at(&observed, id, wall()) {
                    if let Some(o) = observed.item(pair.other) {
                        d = d.option(&o.title, Act::Combine(id, pair.other), Tone::Soft);
                    }
                }
                if d.choices.is_empty() {
                    d.body = "暂时没有相似事项。".into();
                }
                self.show(d);
            }
            EditKind::Ask => self.request(Next::Context(id))?,
        }
        Ok(())
    }

    pub(super) fn combine(&mut self, id: i64, other: i64) -> Result {
        let observed = self.agenda.book.clone();
        let p = easyddl_ingest::preview(&observed, id, other)?;
        let names = |id| observed.item(id).map_or("", |i| i.title.as_str());
        let body = [
            vec![format!("① {}\n② {}", names(id), names(other)), p.summary],
            p.agreements,
            p.differences,
            p.conflicts,
        ]
        .concat()
        .join("\n");
        let mut d = Dialog::new(
            "对比事项",
            body,
            Intent::Pair(EditItem {
                id,
                observed,
                action: Change::Combine(other, 0),
            }),
            "关闭",
        );
        if p.can_merge {
            if p.choose {
                d = d.option("沿用 ① 合并", Act::Choice(1), Tone::Soft).option(
                    "沿用 ② 合并",
                    Act::Choice(2),
                    Tone::Soft,
                );
            } else {
                d = d.option("合并为一项", Act::Choice(0), Tone::Soft);
            }
        }
        if p.separate {
            d = d.option("分开保留", Act::Choice(3), Tone::Outline);
        }
        self.finish_dialog();
        self.show(d);
        Ok(())
    }

    pub(super) fn choice(&mut self, which: usize) -> Result {
        if let Some(d) = &mut self.dialog {
            match &mut d.intent {
                Intent::Edit(e) if matches!(e.action, Change::Remind(_)) => {
                    d.values.insert(
                        VALUE,
                        if which == 0 {
                            String::new()
                        } else {
                            which.to_string()
                        },
                    );
                    self.focus_next = Some((VALUE, true));
                }
                Intent::Pair(edit) if which <= 3 => {
                    let Change::Combine(other, _) = edit.action else {
                        return Ok(());
                    };
                    // Both decisions must compare the two records the user saw.
                    edit.action = if which == 3 {
                        Change::Separate(other)
                    } else {
                        Change::Combine(other, which as i32)
                    };
                    if let Some(Dialog {
                        intent: Intent::Pair(edit),
                        ..
                    }) = self.dialog.take()
                    {
                        self.send(Command::Edit(edit));
                        self.finish_dialog();
                    }
                }
                _ => {}
            }
        }
        Ok(())
    }
}
