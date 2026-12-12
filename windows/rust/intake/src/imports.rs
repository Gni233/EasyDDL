//! Explicit pasted input and the asynchronous UCAS lookup hand-off.
use crate::{
    syntax::*, ActionKind, Context, Conversation, Draft, Effect, Inbox, Op, Reply, ReplyKind,
    Request, Response, Waiting,
};
use easyddl_ingest::{capture, pasted};
use easyddl_lectures::{Outcome, Preview};
use std::sync::Arc;

pub const PASTE_PLACEHOLDER: &str = "【粘贴一段内容】";
pub const PASTE_EXAMPLE: &str = "【粘贴一段内容】\n自动处理";

/// The ordinary composer only imports raw text when explicitly tagged, or
/// when the first line is a recognized timestamped chat export header.
pub fn pasted_body(input: &str) -> Option<&str> {
    let input = input.trim();
    if let Some(text) = input.strip_suffix("\n自动处理") {
        return Some(text.trim());
    }
    if input == "【粘贴一段内容】自动处理" || input == PASTE_PLACEHOLDER {
        return Some(PASTE_PLACEHOLDER);
    }
    let (line, _) = input.split_once('\n')?;
    let line = normalized(line);
    let banner = rx!(r"^(?:(?:qq|微信)\s*)?聊天记录(?:\s*:\s*.{1,240})?$").is_match(&line);
    let header=rx!(r"^(?:[^\d:,\[\]\r\n][^:,\[\]\r\n]{0,48}\s+)?\[?\d{4}[-/.年]\d{1,2}[-/.月]\d{1,2}[日号]?[ t]+\d{1,2}:\d{2}(?::\d{2})?\]?:?$").is_match(&line);
    (banner || header).then_some(input)
}

pub(crate) enum Operation {
    Retry(Request, bool),
    Select {
        preview: Arc<Preview>,
        selected: Vec<usize>,
        page: usize,
    },
    Confirm {
        preview: Arc<Preview>,
        selected: Vec<usize>,
    },
}
fn op(value: Operation) -> Op {
    Op::Import(Arc::new(value))
}

impl Conversation {
    /// A dedicated pasted-content form, where the user's submit action already
    /// authorizes saving the supplied text.
    pub fn manual(
        &mut self,
        inbox: &mut Inbox,
        channel: &str,
        origin: &str,
        body: &str,
        kind: &str,
        now: i64,
    ) -> Reply {
        let result = manual(inbox, channel, origin, body, kind, now);
        self.publish(result, Some(body))
    }

    /// Accepts an already validated UCAS request from an agent proposal. The
    /// calling side still owns the worker and all access to login state.
    pub fn start_lectures(&mut self, request: Request) -> Reply {
        let label = request.label();
        self.publish(Ok(start(request, false)), Some(label))
    }

    pub fn lectures(&mut self, turn: u64, outcome: Result<Outcome, String>) -> Option<Reply> {
        if turn != self.turn {
            return None;
        }
        let Some(Waiting::Lectures(request)) = &self.waiting else {
            return None;
        };
        let next = match outcome {
            Ok(Outcome::Preview(preview)) => {
                let selected = if request.import_items
                    && request.check_schedule
                    && preview.timetable_available
                    && preview.listings_available
                {
                    preview.selectable_indices()
                } else {
                    Vec::new()
                };
                if selected.is_empty() {
                    Draft::answer(preview.answer).with(
                        "重新查询",
                        ActionKind::Retry,
                        op(Operation::Retry(request.clone(), false)),
                    )
                } else {
                    review(Arc::new(preview), selected, None)
                }
            }
            Ok(Outcome::LoginRequired) => {
                Draft::answer(format!("登录国科大选课系统后继续查询{}。", request.label())).with(
                    "登录国科大选课系统",
                    ActionKind::Navigate,
                    op(Operation::Retry(request.clone(), true)),
                )
            }
            Err(error) => {
                let message = if error.is_empty()
                    || error.contains("://")
                    || error.to_ascii_lowercase().contains("cookie")
                {
                    "暂时没能读到国科大选课系统的讲座页面。".to_string()
                } else {
                    one_line(&error, 200)
                };
                Draft::new(ReplyKind::Error, message)
                    .with(
                        "重试",
                        ActionKind::Retry,
                        op(Operation::Retry(request.clone(), false)),
                    )
                    .with(
                        "登录国科大选课系统",
                        ActionKind::Navigate,
                        op(Operation::Retry(request.clone(), true)),
                    )
            }
        };
        Some(self.publish(Ok(next), None))
    }
}

pub(crate) fn manual(
    inbox: &mut Inbox,
    channel: &str,
    origin: &str,
    body: &str,
    kind: &str,
    now: i64,
) -> Response {
    let body = body.trim();
    if body == PASTE_PLACEHOLDER {
        return Ok(Draft::answer(
            "把原文粘贴到输入框，末尾另起一行写「自动处理」，再发送就能收录。",
        )
        .host(
            "填入粘贴示例",
            Effect::Compose {
                context: Context::General,
                text: PASTE_EXAMPLE.into(),
            },
        ));
    }
    if body.is_empty() {
        return Err("先填写一段文字或链接。".into());
    }
    if body.encode_utf16().count() > 12_000 {
        return Err("内容超过 12,000 字，请分段导入。".into());
    }
    if !matches!(
        channel,
        "IMPORT" | "QQ" | "WECHAT" | "CHAOXING" | "WEB" | "APP"
    ) {
        return Err("请选择可用的导入来源。".into());
    }
    if !matches!(
        kind,
        "" | "HOMEWORK" | "EVENT" | "SCHEDULE" | "REFERENCE" | "OTHER"
    ) {
        return Err("请选择可用的事项类别。".into());
    }
    let prepared = pasted(inbox, channel, origin.trim(), body, kind, now)?;
    let batch = capture(inbox, prepared.inputs, now)?;
    let accepted = batch
        .deliveries
        .iter()
        .filter(|change| change.added || change.changed || change.evidence_changed)
        .count()
        .max(batch.added + batch.changed);
    let repeats = batch.deliveries.len().saturating_sub(accepted);
    let skipped = prepared.ignored + batch.skipped;
    let mut summary = Vec::new();
    if accepted > 0 {
        summary.push(format!("已收录 {accepted} 条原文"));
    }
    if repeats > 0 {
        summary.push(format!("已去重 {repeats} 条"));
    }
    if skipped > 0 {
        summary.push(format!("略过 {skipped} 条"));
    }
    if prepared.too_old > 0 {
        summary.push(format!("略过 {} 条四个月前的作业", prepared.too_old));
    }
    if summary.is_empty() {
        summary.push("没有可收录的事项".into());
    }
    let text = summary.join(" · ");
    let mut result = if accepted > 0 {
        Draft::applied(text)
    } else {
        Draft::answer(text)
    };
    if !batch.ids.is_empty() {
        result = result
            .ids(batch.ids.clone())
            .host("查看事项", Effect::Items(batch.ids));
    }
    Ok(result)
}

pub(crate) fn start(request: Request, interactive: bool) -> Draft {
    let text = if interactive {
        format!("登录国科大选课系统后继续查询{}。", request.label())
    } else if request.check_schedule {
        format!("正在查询{}并核对课表…", request.label())
    } else {
        format!("正在查询{}…", request.label())
    };
    let mut draft = Draft::new(ReplyKind::Working, text)
        .effect(Effect::Lectures {
            turn: 0,
            request: request.clone(),
            interactive,
        })
        .cancel("取消查询", "已取消本次查询，不会汇入讲座。");
    draft.waiting = Some(Waiting::Lectures(request));
    draft
}

fn review(preview: Arc<Preview>, selected: Vec<usize>, page: Option<usize>) -> Draft {
    const SIZE: usize = 5;
    let eligible = preview.selectable_indices();
    let count = selected.len();
    let mut draft = if let Some(first) = page {
        let mut text = format!(
            "可汇入 {} 场，已选 {count} 场。点击场次调整选择。",
            eligible.len()
        );
        for index in eligible.iter().skip(first).take(SIZE) {
            if let Some(row) = preview.rows.get(*index) {
                let mark = if selected.contains(index) {
                    "已选"
                } else {
                    "未选"
                };
                text.push_str(&format!(
                    "\n{} · {} · {} · {}",
                    index + 1,
                    mark,
                    one_line(&row.title, 80),
                    row.timing
                ));
            }
        }
        let mut draft = Draft::new(ReplyKind::Choice, text);
        for &index in eligible.iter().skip(first).take(SIZE) {
            let mut next = selected.clone();
            let label = if let Some(position) = next.iter().position(|i| *i == index) {
                next.remove(position);
                format!("取消第 {} 场", index + 1)
            } else {
                next.push(index);
                next.sort_unstable();
                format!("选择第 {} 场", index + 1)
            };
            draft = draft.with(
                label,
                ActionKind::Select,
                op(Operation::Select {
                    preview: preview.clone(),
                    selected: next,
                    page: first,
                }),
            );
        }
        if first > 0 {
            draft = draft.with(
                "上一页",
                ActionKind::Inspect,
                op(Operation::Select {
                    preview: preview.clone(),
                    selected: selected.clone(),
                    page: first.saturating_sub(SIZE),
                }),
            );
        }
        if first + SIZE < eligible.len() {
            draft = draft.with(
                "下一页",
                ActionKind::Inspect,
                op(Operation::Select {
                    preview: preview.clone(),
                    selected: selected.clone(),
                    page: first + SIZE,
                }),
            );
        }
        draft
    } else {
        Draft::new(
            ReplyKind::Preview,
            format!("{}\n将汇入 {count} 场已核对不撞课的讲座。", preview.answer),
        )
        .with(
            "选择场次",
            ActionKind::Inspect,
            op(Operation::Select {
                preview: preview.clone(),
                selected: selected.clone(),
                page: 0,
            }),
        )
    };
    if count > 0 {
        draft = draft.with(
            format!("确认汇入 {count} 场"),
            ActionKind::Confirm,
            op(Operation::Confirm { preview, selected }),
        );
    }
    draft.cancel("暂不汇入", "已保留查询结果，没有汇入事项。")
}

impl Operation {
    pub fn execute(&self, inbox: &mut Inbox, now: i64) -> Response {
        match self {
            Operation::Retry(request, interactive) => Ok(start(request.clone(), *interactive)),
            Operation::Select {
                preview,
                selected,
                page,
            } => Ok(review(preview.clone(), selected.clone(), Some(*page))),
            Operation::Confirm { preview, selected } => {
                if selected.is_empty()
                    || selected.iter().any(|index| {
                        preview
                            .rows
                            .get(*index)
                            .and_then(|row| row.start)
                            .is_none_or(|time| time <= now)
                    })
                {
                    return Err("场次时间已变化或讲座已开始，请重新查询并核对课表。".into());
                }
                let inputs = preview.inputs(selected)?;
                if inputs.is_empty() {
                    return Err("没有可汇入的讲座。".into());
                }
                let batch = capture(inbox, inputs, now)?;
                let count = batch.added + batch.changed;
                let changed = count > 0 || batch.deliveries.iter().any(|d| d.evidence_changed);
                let receipt = format!(
                    "已汇入 {} 场，更新 {} 场，略过或去重 {} 场。待核对 {} 场。",
                    batch.added,
                    batch.changed,
                    selected.len().saturating_sub(count),
                    preview.unverified
                );
                Ok(Draft::applied(receipt)
                    .changed(changed)
                    .ids(batch.ids.clone())
                    .host("查看事项", Effect::Items(batch.ids)))
            }
        }
    }
}
