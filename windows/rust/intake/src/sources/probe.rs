//! Inspect supplied or previously admitted originals without importing them.
use super::*;
use chrono::{Local, NaiveDate};
use easyddl_domain::{Evidence, Input};
use easyddl_ingest::{probe, split_chat};
use std::collections::BTreeSet;

#[derive(Clone)]
pub(crate) struct Sample {
    channel: &'static str,
    origin: String,
    body: String,
    sent: Option<NaiveDate>,
}

fn same_body(left: &str, right: &str) -> bool {
    left.trim() == right.trim() || rules::compact(left) == rules::compact(right)
}

impl Sample {
    fn stored(&self, inbox: &Inbox) -> Vec<i64> {
        inbox
            .items
            .iter()
            .filter(|item| {
                !item.sample
                    && easyddl_actions::visible(item)
                    && item.evidence.iter().any(|e| {
                        e.channel == self.channel
                            && self.sent.is_none_or(|d| day(e.time) == Some(d))
                            && (self.origin.is_empty()
                                || rules::compact(&self.origin) == rules::compact(&e.origin)
                                || e.extra.get("group").is_some_and(|group| {
                                    rules::compact(group) == rules::compact(&self.origin)
                                })
                                || e.extra.get("webAddress") == Some(&self.origin))
                            && same_body(&e.body, &self.body)
                    })
            })
            .map(|item| item.id)
            .collect()
    }

    pub(super) fn inspect(&self, inbox: &Inbox, now: i64) -> Response {
        if self.body.is_empty() || self.body.encode_utf16().count() > 12_000 {
            return Err("请填写 1 至 12000 字的原文。".into());
        }
        if self.origin.encode_utf16().count() > 2048 {
            return Err("来源名称或地址过长。".into());
        }
        let today = day(now).ok_or("无法读取今天的日期。")?;
        let time = if let Some(sent) = self.sent {
            if sent > today {
                return Err("发送或发布日期应在今天或之前。".into());
            }
            sent.and_hms_opt(12, 0, 0)
                .and_then(|v| v.and_local_timezone(Local).single())
                .map(|v| v.timestamp_millis())
                .ok_or("发送或发布日期无效。")?
        } else {
            now
        };
        let ids = self.stored(inbox);
        let mut text = "原文核对结果".to_string();
        if !ids.is_empty() {
            text.push_str(if ids.len() == 1 {
                "\n已在一个事项的来源原文中找到，可能已与其他来源归并。"
            } else {
                "\n多个事项保留了这段原文。可补充准确的来源名称或发送日期再核对。"
            });
        } else {
            let mut input = Input {
                evidence: Evidence {
                    channel: self.channel.into(),
                    origin: self.origin.clone(),
                    time,
                    body: self.body.clone(),
                    ..Default::default()
                },
                ..Default::default()
            };
            let mut notes = Vec::new();
            let mut calendar = false;
            match self.channel {
                "QQ" | "WECHAT" => {
                    input.evidence.key = if self.channel == "QQ" {
                        "qq-history:check"
                    } else {
                        "wechat-copy:check"
                    }
                    .into();
                    if !self.origin.is_empty() {
                        input.extra.insert("group".into(), self.origin.clone());
                    }
                    notes.push("仅按提供的原文核对，未读取聊天记录。");
                }
                "CHAOXING" => {
                    input.kind = "HOMEWORK".into();
                    input.extra.insert("provider".into(), "UCAS".into());
                    notes.push("课程同步还要核对课程目录、作业状态和正式入口。");
                }
                "WEB" => {
                    let feeds = target::feeds(inbox);
                    let address = if self.origin.starts_with("https://") {
                        input.evidence.origin.clear();
                        Some(self.origin.as_str())
                    } else if let [feed] = feeds.as_slice() {
                        Some(*feed)
                    } else {
                        None
                    };
                    if let Some(address) = address {
                        input.extra.insert("webAddress".into(), address.into());
                        calendar = Rule::from_inbox(inbox).calendar_feed(address);
                        if calendar {
                            notes.push("此地址按日历接入，实际日程取决于日历文件中的事件。");
                        }
                    } else {
                        if feeds.is_empty() {
                            notes.push("尚未添加网页源。");
                        } else {
                            notes.push(
                                "按网页默认范围核对。填写已接入的地址可核对该来源的专属规则。",
                            );
                        }
                        input.evidence.channel = "IMPORT".into();
                    }
                    notes.push("实际汇入还取决于能否读到正文、发布日期和分页。");
                }
                _ => return Err("请选择原文来源。".into()),
            }
            let mut parts = split_chat(&input);
            let multiple = !parts.is_empty();
            if !multiple {
                parts.push(input);
            }
            for part in parts {
                let result = probe(inbox, &part, now);
                let section = Sample {
                    body: part.evidence.body,
                    ..self.clone()
                };
                if multiple && !section.stored(inbox).is_empty() {
                    text.push_str(&format!("\n{} · 已收录", one_line(&section.body, 52)));
                    continue;
                }
                let too_old = self.channel == "WEB"
                    && result.included
                    && result
                        .candidate
                        .as_ref()
                        .is_some_and(|c| c.kind == "HOMEWORK")
                    && self
                        .sent
                        .is_some_and(|sent| sent < easyddl_channels::homework_start(today, None));
                let outcome = if too_old {
                    "发送日期早于作业的四个月范围".to_string()
                } else if calendar {
                    "原文尚未识别为可汇入事项".to_string()
                } else {
                    result.explanation()
                };
                text.push('\n');
                if let Some(candidate) = result.candidate {
                    text.push_str(&format!(
                        "{} · {} · ",
                        kind_name(&candidate.kind),
                        one_line(&candidate.title, 70)
                    ));
                }
                text.push_str(&outcome);
            }
            for note in notes {
                text.push('\n');
                text.push_str(note);
            }
        }
        let mut draft = Draft::answer(text).ids(ids.clone());
        if let [id] = ids.as_slice() {
            if let Ok(reference) = crate::memory::checked_ref(inbox, *id) {
                draft = draft.with("查看事项", ActionKind::Navigate, Op::Open(reference));
            }
        } else if !ids.is_empty() {
            draft = draft.host("查看匹配事项", Effect::Items(ids));
        }
        Ok(draft.with(
            "查看汇入规则",
            ActionKind::Inspect,
            source(Operation::Manage),
        ))
    }
}

pub(crate) fn probe_request(inbox: &Inbox, raw: &str, now: i64) -> Result<Option<Draft>, String> {
    let command = rx!(
        r"^(?:请|帮我|我想)?\s*(?:核对|检查|试一下|测试).{0,45}(?:原文|正文|这(?:一)?条|这段|一条|能否汇入|能不能收)"
    );
    let marker = rx!(r"(?:^|\r?\n)\s*(?:原文|正文)\s*[:：]\s*")
        .find(raw)
        .or_else(|| {
            rx!(r"(?:原文|正文)\s*[:：]\s*")
                .find(raw)
                .filter(|m| command.is_match(&raw[..m.end()]))
        });
    let (head, body) = marker.map_or((raw, ""), |m| (&raw[..m.start()], raw[m.end()..].trim()));
    let intent = if !head.trim().is_empty() && marker.is_some() {
        format!("{head}原文")
    } else {
        head.to_string()
    };
    if !command.is_match(&normalized(&intent))
        && !(marker.is_some()
            && easyddl_actions::coverage_query(head).is_some_and(|q| q.diagnosing))
    {
        return Ok(None);
    }
    if head.encode_utf16().count() > 1000 {
        return Err("核对要求过长，请简要说明来源。".into());
    }
    let group = rx!(r#"(?:群(?:聊)?|网站|网页|课程)\s*[「『“"]([^」』”"\r\n]{1,120})[」』”"]"#);
    let origin = group
        .captures(head)
        .map(|c| c[1].to_string())
        .or_else(|| {
            rx!(r"https://[^\s，。；！]+")
                .find(head)
                .map(|m| m.as_str().to_string())
        })
        .unwrap_or_default();
    let plain = normalized(&group.replace_all(head, " "));
    let mut sources = BTreeSet::new();
    if rx!(r"(?:^|[^a-z])qq(?:[^a-z]|$)").is_match(&plain) {
        sources.insert("QQ");
    }
    if plain.contains("微信") {
        sources.insert("WECHAT");
    }
    if rx!(r"学习通|国科大在线|课程平台").is_match(&plain) {
        sources.insert("CHAOXING");
    }
    if rx!(r"网页|网站").is_match(&plain) {
        sources.insert("WEB");
    }
    let sent = rx!(r"(?:发送|发布)(?:日期|时间|于)?\s*[:：]?\s*(\d{4}-\d{2}-\d{2})")
        .captures(head)
        .map(|c| {
            NaiveDate::parse_from_str(&c[1], "%Y-%m-%d")
                .map_err(|_| "请按 YYYY-MM-DD 填写发送或发布日期。")
        })
        .transpose()?;
    if body.is_empty() {
        let name = if sources.len() == 1 {
            sources.first().map_or("", |s| source_name(s))
        } else {
            ""
        };
        let group = if origin.is_empty() {
            String::new()
        } else {
            format!("群「{origin}」")
        };
        return Ok(Some(
            Draft::answer("请在「原文」后粘贴内容。核对不会保存为事项。").host(
                "填写原文",
                Effect::Compose {
                    context: Context::General,
                    text: format!("核对{name}{group}原文："),
                },
            ),
        ));
    }
    let sample = |channel| Sample {
        channel,
        origin: origin.clone(),
        body: body.into(),
        sent,
    };
    if sources.len() == 1 {
        if let Some(&channel) = sources.first() {
            return sample(channel).inspect(inbox, now).map(Some);
        }
    }
    let mut draft = Draft::new(ReplyKind::Choice, "这段原文来自哪里？");
    for channel in ["QQ", "WECHAT", "CHAOXING", "WEB"] {
        draft = draft.with(
            source_name(channel),
            ActionKind::Select,
            source(Operation::Inspect(sample(channel))),
        );
    }
    Ok(Some(draft.cancel("取消", "已取消核对。")))
}

pub(super) fn samples(inbox: &Inbox, plan: &InstructionPlan, now: i64) -> Result<String, String> {
    let mut proposed = settings(inbox);
    rules::apply(&mut proposed, plan)?;
    let originals = easyddl_actions::intake_originals(inbox, now.saturating_sub(30 * 86_400_000));
    let mut changes = Vec::new();
    let mut covered = 0usize;
    let mut gain = 0usize;
    let mut loss = 0usize;
    for original in originals {
        let source = match original.channel.as_str() {
            "WEB" => "IMPORT",
            value => value,
        };
        if !plan.changed_sources.contains(source) || original.time > now {
            continue;
        }
        let input = Input {
            evidence: original.clone(),
            ..Default::default()
        };
        let before = probe(inbox, &input, now);
        let after = probe(&proposed, &input, now);
        covered += 1;
        if before.included == after.included {
            continue;
        }
        let verb = if after.included {
            gain += 1;
            "将收录"
        } else {
            loss += 1;
            "将跳过"
        };
        if changes.len() < 6 {
            let title = after
                .candidate
                .as_ref()
                .or(before.candidate.as_ref())
                .map(|c| c.title.as_str())
                .unwrap_or(&original.body);
            changes.push(format!(
                "{verb} · {} · {} · {}",
                source_name(&original.channel),
                one_line(title, 45),
                after.explanation()
            ));
        }
    }
    if covered == 0 {
        return Ok("近 30 天没有可核对的来源原文。".into());
    }
    let mut text=format!("用已收录的 {covered} 条原文试算，新增匹配 {gain} 条，不再匹配 {loss} 条。已收录事项将保留。");
    if !changes.is_empty() {
        text.push('\n');
        text.push_str(&changes.join("\n"));
    }
    Ok(text)
}
