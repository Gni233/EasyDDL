//! Read-only answers are computed from live local facts. Discussion memory
//! retains requested fields and an evidence reference, never the answer.
use crate::{
    memory::{self, Entry},
    syntax::*,
    ActionKind, Draft, Effect, Inbox, Op, ReplyKind, Response,
};
use easyddl_actions as actions;
use easyddl_dates::{self as dates, AgendaReference, DeadlineBasis, ProofKind};
use easyddl_domain::Item;
use easyddl_work::{Section, WorkBrief};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashSet;
mod submission;
pub(crate) use submission::submission_question;

pub(crate) const HELP: &str = "可以继续问事项详情，或提出提醒、处理状态和截止时间的改动。";
const NO_DISCUSSION: &str = "请先在「汇入」问一条事项，再继续追问。";

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Field {
    Time,
    TimeBasis,
    Origin,
    Status,
    Submission,
    Entry,
    Requirements,
    Prompts,
    Attachments,
    Change,
    Reminder,
}

impl Field {
    pub fn label(&self) -> &'static str {
        match self {
            Field::Time => "时间",
            Field::TimeBasis => "时间依据",
            Field::Origin => "来源",
            Field::Status => "处理状态",
            Field::Submission => "提交状态",
            Field::Entry => "入口",
            Field::Requirements => "要求",
            Field::Prompts => "题目",
            Field::Attachments => "附件",
            Field::Change => "变化",
            Field::Reminder => "提醒",
        }
    }

    fn parse(text: &str) -> Option<Field> {
        let text = text.trim().replace([' ', '\t'], "");
        let text = text.trim_end_matches('呢');
        if rx!(concat!(
            r"^(?:(?:最晚)?(?:什么(?:时候|时间)|何时|哪天|几[点号])(?:截止|到期|开始|开场|前交|前提交|交)?",
            r"|(?:作业|报名|活动)?(?:截止(?:时间|日期|时刻)?|开始时间|到期时间|时间|日期|ddl)(?:是几[点号]|是哪天|是什么时候|是什么)?",
            r"|(?:截止|到期|开始)(?:到|在)?(?:什么时候|哪天|几[点号]))$"
        )).is_match(text){return Some(Self::Time);}
        if rx!(concat!(
            r"^(?:(?:报名)?(?:截止|到期|开始|时间|日期)(?:日期|时间|时刻)?的?(?:依据|根据|来源)(?:是什么|是哪里|在哪[儿里]?|从哪[儿里]?来的?)?",
            r"|(?:这个|当前)?(?:报名)?(?:截止|到期|开始|时间|日期)(?:时间|日期|时刻)?是?(?:(?:怎么|如何)(?:定|来|算|确认|确定|取|得出)(?:的|出来的)?|从哪(?:儿|里|条通知|个来源)?来的?|出自哪里)",
            r"|(?:为什么|为何)(?:是|按|以|用|显示|写的|定在|定成)?(?:这个|当前的)(?:截止(?:时间|日期|时刻)?|时间)(?:为准)?",
            r"|(?:为什么|为何)(?:截止|到期|开始|报名截止)(?:日期|时间|时刻)?(?:是|显示成?|定在)[^，。!？?]{1,28}",
            r"|(?:为什么|为何)(?:是|按|以|用)?[^，。!？?]{1,25}(?:截止|到期|交|开始)(?:为准)?)$"
        )).is_match(text){return Some(Self::TimeBasis);}
        if rx!(r"^(?:来源(?:是哪里|是哪个群|在哪[儿里]?|是什么)?|是?(?:从哪(?:儿|里|个群|个平台|个应用)?(?:来|发)的?|来自哪[儿里]?|哪[儿里]来的|哪个群发的))$").is_match(text){
            return Some(Self::Origin);
        }
        if rx!(r"^(?:(?:当前)?(?:处理)?状态(?:是什么|怎么样)?|(?:现在)?(?:是待办吗|处理了吗|完成了吗|(?:已经|已)处理了吗|是否(?:已|已经)?处理|是否待办|取消了吗))$").is_match(text){
            return Some(Self::Status);
        }
        if rx!(concat!(
            r"^(?:(?:作业)?提交状态(?:是什么|怎么样)?|(?:已经|已)?(?:提交|交)(?:了吗|过了吗|没有|了没|没|成功了吗)",
            r"|是否(?:已经|已)?(?:提交|交了)|(?:提交状态|(?:已经?)?(?:提交|交)(?:了|后|完(?:了|后)?)?)(?:软件|应用|easyddl|轻松汇)?(?:自动)?(?:更新|同步)了?(?:吗|没|没有)",
            r"|有?核对到(?:已)?提交(?:吗|没有)|(?:最近|上次)?什么时候核对的?提交(?:状态)?|有?提交记录吗?)$"
        )).is_match(text){return Some(Self::Submission);}
        if rx!(concat!(
            r"^(?:(?:作业|活动)?(?:提交|报名|作答)(?:入口|链接|处)(?:在哪[儿里]?)?|(?:事项|资料|办理)?(?:入口|链接)(?:在哪[儿里]?)?",
            r"|(?:从哪[儿里]?|在哪[儿里]?|去哪[儿里]?|怎么|如何)(?:提交|交作业|交|报名|作答)|(?:有|有没有)(?:提交|报名|作答)(?:链接|入口)吗?)$"
        )).is_match(text){return Some(Self::Entry);}
        if rx!(r"^(?:(?:具体|作业|任务)?要求(?:是什么|有哪些|是啥)?|(?:需要|要|得)做(?:些什么|什么|哪些|啥)|(?:要|需要)交(?:什么|哪些|啥)(?:材料)?|(?:作业说明|作业内容|提交格式|提交材料)(?:是什么|有哪些)?)$").is_match(text){
            return Some(Self::Requirements);
        }
        if rx!(r"^(?:(?:作业)?(?:题目|题干|题目内容)(?:有哪些|是什么|是啥)?|[有做]哪些题目?|(?:要做|做)哪几道题)$").is_match(text){return Some(Self::Prompts);}
        if rx!(r"^(?:作业)?(?:附件(?:名称|文件)?(?:有哪些|是什么|是什么文件)?|(?:有|有没有)附件吗?|还?有哪些附件|附了什么文件)$").is_match(text){return Some(Self::Attachments);}
        if rx!(r"^(?:最近|刚才)?(?:改了(?:些什么|什么|哪儿|哪里|哪些)|怎么改的|有?(?:什么|哪些)(?:变化|变更)|(?:改期|变更|变化)(?:记录|详情)?|(?:改期|取消|恢复)(?:了吗|了没)|(?:原来|之前)是什么时候|(?:改到|延期到)什么时候|为什么(?:有变化|改期|取消|恢复))$").is_match(text){
            return Some(Self::Change);
        }
        if rx!(r"^(?:提醒(?:时间|设置|计划)?(?:是什么|有哪些|是几点)?|什么时候(?:会)?提醒我?|提前多久提醒|有提醒吗)$").is_match(text){return Some(Self::Reminder);}
        None
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AgendaItemQuery {
    pub reference: Option<AgendaReference>,
    pub fields: Vec<Field>,
}

impl AgendaItemQuery {
    pub fn fields(value: &Value) -> Result<Vec<Field>, String> {
        let object = value.as_object().filter(|o| o.len() == 1).ok_or(HELP)?;
        let array = object
            .get("fields")
            .and_then(Value::as_array)
            .filter(|a| !a.is_empty() && a.len() <= 10)
            .ok_or(HELP)?;
        let mut fields = Vec::new();
        for field in array {
            let field = serde_json::from_value::<Field>(field.clone()).map_err(|_| HELP)?;
            if field == Field::Reminder || fields.contains(&field) {
                return Err(HELP.into());
            }
            fields.push(field);
        }
        Ok(fields)
    }

    fn parse_fields(text: &str) -> Result<Vec<Field>, String> {
        let mut fields = Vec::new();
        for part in rx!(r"[,，、。！？!?；;\r\n]+|以及|和")
            .split(text)
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            if let Some(field) = Field::parse(part) {
                if !fields.contains(&field) {
                    fields.push(field);
                }
            } else if fields.is_empty() {
                return Ok(Vec::new());
            } else {
                return Err("请把这条事项的查询和其他要求分开说。".into());
            }
        }
        Ok(fields)
    }

    pub fn read(raw: &str) -> Result<Option<Self>, String> {
        let input = normalized(raw);
        let text=rx!(r"^(?:请问|请)?\s*(?:问一下|我想知道|帮我(?:查|看)(?:一下)?|查一下|看一下|看看|查看|告诉我)?\s*").replace(&input,"");
        let opener = rx!(r"^(?:帮我\s*)?(?:打开|进入|带我去)\s*").is_match(&text);
        let why = rx!(r"^(?:为什么|为何)\s*").is_match(&text);
        let pointer = rx!(r"^(?:帮我\s*)?(?:打开|进入|带我去|为什么|为何)\s*").replace(&text, "");
        let Some((reference, tail)) = split_pointer(&pointer, false)? else {
            return Ok(None);
        };
        let phrase = if why {
            format!("为什么{tail}")
        } else {
            tail.to_string()
        };
        let fields = Self::parse_fields(&phrase)?;
        if fields.is_empty() || opener && fields != [Field::Entry] {
            return Ok(None);
        }
        Ok(Some(Self {
            reference: Some(reference),
            fields,
        }))
    }

    pub fn follow_up(raw: &str, previous: &[Field]) -> Result<Option<Self>, String> {
        let input = normalized(raw);
        if repeated(&input) {
            if previous.is_empty() {
                return Err("请先问一个具体问题，再复述上次的回答。".into());
            }
            return Ok(Some(Self {
                reference: None,
                fields: previous.to_vec(),
            }));
        }
        let text=rx!(r"^(?:(?:那么|另外|再问一下)\s*)?(?:(?:它|[这那]一?[条项]|刚才那一?[条项])(?:事项|作业|报名|资料|日程)?的?\s*)?").replace(&input,"");
        let text = text
            .strip_prefix('那')
            .filter(|s| !s.starts_with(['些', '条', '项', '一']))
            .unwrap_or(&text);
        let fields = Self::parse_fields(text)?;
        Ok((!fields.is_empty()).then_some(Self {
            reference: None,
            fields,
        }))
    }
}

fn repeated(text: &str) -> bool {
    rx!(r"^(?:(?:请|能不能|可以)\s*)?(?:(?:把\s*)?(?:刚才|上次)的?(?:回答|答案)\s*)?(?:再说(?:一遍|一次|一下)|重复(?:一遍|一次|一下)|重新回答(?:一遍|一次)?)(?:吗|呢)?[。？?!！]?$").is_match(text)
}

pub(crate) fn question(
    inbox: &mut Inbox,
    raw: &str,
    scope: Option<i64>,
    now: i64,
) -> Result<Option<Draft>, String> {
    let text = normalized(raw);
    let prior = rx!(
        r"^(?:(?:接着|继续)(?:刚才|上次)的?(?:问答|话题)|(?:刚才|刚刚|上次)(?:我们)?(?:问|聊|谈)(?:过|到)?的[那这]?一?[条项](?:事项|作业|报名|资料|日程)?)\s*(?:[,，：:]\s*|的\s*)?"
    );
    let implicit = text.starts_with("它的")
        || text.starts_with("它还")
        || text
            .strip_prefix('那')
            .is_some_and(|rest| !rest.starts_with(['些', '一', '条', '项']));
    let resume = scope.is_none()
        && (prior.is_match(&text)
            || repeated(&text)
            || implicit && AgendaItemQuery::follow_up(&text, &[])?.is_some());
    if resume || scope.is_some() {
        let (entry, previous) = if let Some(id) = scope {
            let remembered = memory::discussed(inbox, now)
                .filter(|(r, _)| memory::resolve(inbox, &r.reference).is_ok_and(|i| i.id == id));
            if let Some(value) = remembered {
                value
            } else {
                (Entry::from(memory::checked_ref(inbox, id)?), Vec::new())
            }
        } else {
            memory::discussed(inbox, now).ok_or(NO_DISCUSSION)?
        };
        let tail = if resume {
            prior.replace(&text, "").to_string()
        } else {
            text.clone()
        };
        if let Some(q) = AgendaItemQuery::follow_up(&tail, &previous)? {
            return answer(inbox, &entry, q.fields, now).map(Some);
        }
        if resume {
            return Err(HELP.into());
        }
    }
    if let Some(q) = AgendaItemQuery::read(&text)? {
        let reference = q.reference.as_ref().ok_or(HELP)?;
        let resolved = memory::choice(inbox, reference, scope, now)?;
        if let [(_, entry)] = resolved.as_slice() {
            return answer(inbox, entry, q.fields, now).map(Some);
        }
        let mut draft = Draft::new(ReplyKind::Choice, "选择要查询的事项");
        for (position, entry) in resolved {
            let item = memory::resolve(inbox, &entry.reference)?;
            draft.reply.ids.push(item.id);
            draft = draft.with(
                format!("{}. {}", position, one_line(&item.title, 26)),
                ActionKind::Select,
                Op::Discussion(entry, q.fields.clone()),
            );
        }
        return Ok(Some(draft.page(0)));
    }
    Ok(None)
}

fn status(item: &Item) -> String {
    let source = actions::state(item);
    if actions::source_closed(item) || item.submitted {
        return source;
    }
    let text = if item.done { "已处理" } else { "待办" };
    if source.is_empty() || source == text {
        text.into()
    } else {
        format!("{text} · {source}")
    }
}

fn submission(item: &Item) -> String {
    if item.kind != "HOMEWORK" {
        return format!("事项类型 · {}", kind_name(&item.kind));
    }
    if item.submitted {
        return "提交状态 · 已由课程平台确认".into();
    }
    let mut answer = "提交状态 · 暂未核对到已提交记录".to_string();
    if item.done {
        answer.push_str(" · 本机已处理");
    }
    if easyddl_course_links::assignment_key(&item.link).is_none() {
        answer.push_str("\n正式作业入口待关联。");
    }
    answer
}

fn entry(item: &Item) -> String {
    if actions::source_closed(item) {
        return format!("入口 · {}", actions::state(item));
    }
    if item.kind == "HOMEWORK" && item.submitted {
        return "入口 · 作业已提交，可在详情查看。".into();
    }
    if item.link.trim().is_empty() {
        return "入口 · 暂无可用链接".into();
    }
    match item.kind.as_str() {
        "HOMEWORK" if easyddl_course_links::assignment_key(&item.link).is_some() => {
            "入口 · 详情中选择「去作答」核对题目和提交方式。"
        }
        "HOMEWORK" => "入口 · 可在详情打开作业相关链接，提交入口待核对。",
        "EVENT" => "入口 · 可在详情打开报名相关链接并核对入口。",
        _ => "入口 · 可从事项详情打开相关链接。",
    }
    .into()
}

fn origins(item: &Item) -> String {
    let mut known = HashSet::new();
    let labels = item
        .evidence
        .iter()
        .rev()
        .filter(|e| !e.approximate)
        .map(|e| {
            let platform = source_name(&e.channel);
            if e.origin.trim().is_empty() || e.origin == platform {
                platform.to_string()
            } else {
                format!("{platform} · {}", one_line(&e.origin, 110))
            }
        })
        .filter(|s| known.insert(s.clone()))
        .take(6)
        .collect::<Vec<_>>();
    if labels.is_empty() {
        return "来源 · 暂无可核对的来源记录".into();
    }
    let more = if labels.len() > 5 {
        "\n详情还有其他来源。"
    } else {
        ""
    };
    format!(
        "来源 · {}{more}",
        labels[..labels.len().min(5)].join("\n        ")
    )
}

fn time(item: &Item, basis: &DeadlineBasis, why: bool) -> String {
    let heading = match item.kind.as_str() {
        "SCHEDULE" => "开始时间",
        "EVENT" => "报名截止",
        "HOMEWORK" => "截止时间",
        _ => "事项时间",
    };
    let corrected = dates::corrected(item).is_some();
    if actions::source_closed(item) || actions::status(item) == "DEADLINE_PENDING" && !corrected {
        return format!("{heading} · {}", actions::state(item));
    }
    if let Some(day) = dates::all_day(item) {
        return format!("{heading} · {day} · 全天");
    }
    let Some(date) = basis.date else {
        let detail = if item.attention || basis.conflict() {
            "来源待核对"
        } else {
            "暂无明确时间"
        };
        return format!("{heading} · {detail}");
    };
    let annotation = if why {
        ""
    } else if corrected {
        " · 本机校正"
    } else if item.attention {
        " · 来源待核对"
    } else if date.approximate {
        " · 根据倒计时估算"
    } else if item.due.is_none() {
        " · 根据已收录原文提取"
    } else {
        ""
    };
    format!("{heading} · {}{annotation}", dates::display(Some(date)))
}

fn change(item: &Item, entry: &Entry) -> String {
    let history = actions::activity(item);
    let current = if let Some(key) = entry
        .activity
        .as_deref()
        .and_then(actions::ActivityKey::stored)
    {
        if key.kind == "RECEIVED" {
            Some(actions::Activity::new("RECEIVED", &key.source, key.at))
        } else {
            history.into_iter().find(|event| event.key() == key)
        }
    } else {
        history.into_iter().max_by_key(|event| event.at)
    };
    let Some(event) = current else {
        return if entry.activity.is_some() {
            "这次变化的记录已无法核对。"
        } else {
            "暂无已确认的来源变化。"
        }
        .into();
    };
    let mut description = event.description();
    if event.kind == "RESCHEDULED" && event.after.is_none() {
        description.push_str("\n当时未保存改期前后的时间。");
    }
    if event.after.is_some() && dates::corrected(item).is_some() {
        description.push_str(&format!(
            "\n当前使用本机校正时间 {}",
            dates::display(dates::corrected(item))
        ));
    }
    description
}

fn work(item: &Item, field: Field) -> Vec<String> {
    let sections: &[Section] = match field {
        Field::Requirements => &[Section::Overview, Section::Prompts],
        Field::Prompts => &[Section::Prompts],
        _ => &[Section::Attachments],
    };
    if item.kind != "HOMEWORK" {
        return vec![format!(
            "{} · 这条事项属于{}",
            sections[0].label(),
            kind_name(&item.kind)
        )];
    }
    let brief = item.work.as_ref().map(WorkBrief::from).unwrap_or_default();
    let mut answers = Vec::new();
    for &section in sections {
        let excerpt = brief.excerpt(section, &item.title);
        if excerpt.is_empty() {
            continue;
        }
        let label = if section == Section::Attachments {
            "附件名称".into()
        } else {
            format!("{}摘录", section.label())
        };
        answers.push(format!("{label}\n{excerpt}"));
    }
    if answers.is_empty() {
        answers.push(format!("暂未收录{}，可从详情核对。", sections[0].label()));
    }
    answers
}

fn basis_note(proof: &dates::Proof, part: &str) -> String {
    let platform = source_name(&proof.source);
    match proof.kind {
        ProofKind::Manual => "使用你校正的时间。".into(),
        ProofKind::CourseList => format!("{part}取自国科大在线的作业列表。"),
        ProofKind::CourseDetail => format!("{part}取自国科大在线的作业说明。"),
        ProofKind::Countdown => format!("{part}根据课程平台当时显示的剩余时间估算。"),
        ProofKind::Notice => format!("{part}取自{platform}通知。"),
        ProofKind::LearnedNotice => format!("{part}按已学会的通知写法从{platform}原文中提取。"),
        ProofKind::Revision => format!("采用{platform}通知中明确调整后的时间。"),
        ProofKind::Rule => format!("{part}按你设置的截止提示语从{platform}原文中提取。"),
        ProofKind::Stored => "本机保留了这个时间，原文暂无法核对。".into(),
        ProofKind::Synced => "这个时间随事项同步而来，本机尚无可核对的原文。".into(),
        ProofKind::Conflict => "现有来源的时间有冲突，暂时无法确认。".into(),
    }
}

pub(crate) fn proof(
    inbox: &Inbox,
    reference: Entry,
    shown: DeadlineBasis,
    key: &str,
    fields: Vec<Field>,
) -> Response {
    let item = memory::resolve(inbox, &reference.reference)?;
    let current = dates::explain_in(inbox, item);
    if current != shown || !current.proofs.iter().any(|p| p.evidence_key == key) {
        return Err("时间依据已更新，请核对当前回答。".into());
    }
    let e = item
        .evidence
        .iter()
        .find(|e| !e.approximate && e.key == key)
        .ok_or("这条时间依据的原文暂时无法打开。")?;
    let text = format!(
        "{} · {} · {}\n{}",
        source_name(&e.channel),
        one_line(&e.origin, 92),
        when(e.time),
        short(&e.body, 3000)
    );
    Ok(Draft::answer(text).ids(vec![item.id]).with(
        "返回问答",
        ActionKind::Inspect,
        Op::Discussion(reference, fields),
    ))
}

pub(crate) fn answer(
    inbox: &mut Inbox,
    reference: &Entry,
    fields: Vec<Field>,
    now: i64,
) -> Response {
    let item = memory::resolve(inbox, &reference.reference)?;
    let title = easyddl_rules::formatted_title(inbox, item);
    let mut result = Draft::answer(one_line(&title, 140)).ids(vec![item.id]);
    let mut lines = Vec::new();
    let why = fields.contains(&Field::TimeBasis);
    let basis = if why || fields.contains(&Field::Time) {
        dates::explain_in(inbox, item)
    } else {
        DeadlineBasis::default()
    };
    let mut seen = HashSet::new();
    for field in &fields {
        match field {
            Field::Time => lines.push(time(item, &basis, why)),
            Field::TimeBasis => {
                lines.push(time(item, &basis, true));
                if actions::source_closed(item) || dates::all_day(item).is_some() {
                    continue;
                }
                for (i, p) in basis.proofs.iter().enumerate() {
                    let part = if basis.proofs.len() == 1 {
                        "时间"
                    } else if i == 0 {
                        "日期"
                    } else {
                        "时刻"
                    };
                    lines.push(basis_note(p, part));
                    if !p.evidence_key.is_empty() && seen.insert(p.evidence_key.clone()) {
                        let label = if basis.conflict() {
                            format!("查看冲突原文 {}", i + 1)
                        } else {
                            format!("查看{part}原文")
                        };
                        result = result.with(
                            label,
                            ActionKind::Inspect,
                            Op::Proof(
                                reference.clone(),
                                basis.clone(),
                                p.evidence_key.clone(),
                                fields.clone(),
                            ),
                        );
                    }
                }
            }
            Field::Origin => lines.push(origins(item)),
            Field::Status => lines.push(format!("状态 · {}", status(item))),
            Field::Submission => lines.push(submission(item)),
            Field::Entry => lines.push(entry(item)),
            Field::Requirements | Field::Prompts | Field::Attachments => {
                lines.extend(work(item, *field))
            }
            Field::Change => lines.push(change(item, reference)),
            Field::Reminder => lines.push(easyddl_reminders::detail(inbox, item, now)),
        }
    }
    let mut distinct = HashSet::new();
    for line in lines
        .into_iter()
        .filter(|s| !s.is_empty() && distinct.insert(s.clone()))
    {
        result.reply.text.push('\n');
        result.reply.text.push_str(&line);
    }
    result = result
        .with(
            "查看详情",
            ActionKind::Navigate,
            Op::Open(reference.reference.clone()),
        )
        .with(
            "继续问",
            ActionKind::Navigate,
            Op::Compose(reference.reference.clone(), false),
        );
    if dates::editable(item) && (why || fields.contains(&Field::Time)) {
        result = result.with(
            "校正截止时间",
            ActionKind::Navigate,
            Op::Compose(reference.reference.clone(), true),
        );
    }
    if fields.contains(&Field::Submission) && item.kind == "HOMEWORK" && !item.submitted {
        result = result.host("重新核对课程作业", Effect::Recheck("UCAS".into()));
    }
    if memory::recent_query(inbox).is_some() {
        result = result.with("返回查询", ActionKind::Navigate, Op::Return);
    }
    let changed = memory::remember_discussion(inbox, reference.clone(), &fields, now);
    Ok(result.changed(changed))
}
