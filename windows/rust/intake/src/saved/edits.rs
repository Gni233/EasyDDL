use super::*;
use crate::query::{named_period, named_status, Filter};

#[derive(Clone, Copy, PartialEq, Eq)]
enum Edit {
    Add,
    Replace,
    Remove,
}

fn named<'a>(memory: &'a InstructionMemory, text: &str) -> Option<&'a Value> {
    let mut input = text.trim();
    if let Some(query) = memory.saved_query(unquote(input)) {
        return Some(query);
    }
    if let Some(rest) = input.strip_prefix("常用查询") {
        input = rest.trim_start_matches([' ', ':', '：']);
    }
    memory
        .saved_query(unquote(input))
        .or_else(|| memory.saved_query(unquote(input.trim_end_matches(['里', '中']))))
}

fn change<'a>(memory: &'a InstructionMemory, text: &'a str) -> Option<(&'a Value, Edit, &'a str)> {
    for (rx, owner, criterion, edit) in [
        (
            rx!(
                r"^(?:把|将)?\s*(.+?)\s*(?:(?:里|中)(?:面)?的?|的)\s*(.+?)\s*(?:去掉|移除|删掉|删除|剔除)$"
            ),
            1,
            2,
            Edit::Remove,
        ),
        (
            rx!(r"^(?:把|将)?\s*(.+?)\s*从\s*(.+?)\s*(?:里|中)?\s*(?:去掉|移除|删掉|删除|剔除)$"),
            2,
            1,
            Edit::Remove,
        ),
        (
            rx!(r"^(?:去掉|移除|删掉|删除|剔除)\s*(.+?)\s*(?:(?:里|中)(?:面)?的?|的)\s*(.+?)$"),
            1,
            2,
            Edit::Remove,
        ),
        (
            rx!(
                r"^(?:把|将)?\s*(.+?)\s*(?:也|再)?\s*(?:加进|加到|加入|添进|添加到|追加进|并入)\s*(.+)$"
            ),
            2,
            1,
            Edit::Add,
        ),
    ] {
        if let Some(m) = rx.captures(text) {
            if let Some(row) = named(memory, &m[owner]) {
                return Some((row, edit, unquote(m.get(criterion)?.as_str())));
            }
        }
    }
    let m=rx!(r"^(?:把|将|给|在|从)?\s*(.+?)\s*(?:里|中)?\s*(?:[也再]\s*)?(加上|加进|补上|添上|添加|改成|改为|换成|去掉|移除|删掉|删除|剔除)\s*[:：]?\s*(.+)$").captures(text)?;
    let row = named(memory, &m[1])?;
    let edit = match &m[2] {
        "改为" | "改成" | "换成" => Edit::Replace,
        "去掉" | "移除" | "删掉" | "删除" | "剔除" => Edit::Remove,
        _ => Edit::Add,
    };
    Some((row, edit, unquote(m.get(3)?.as_str())))
}

fn universe(scope: &BTreeSet<String>, all: &[&str]) -> BTreeSet<String> {
    if scope.is_empty() {
        all.iter().map(|s| s.to_string()).collect()
    } else {
        scope.clone()
    }
}
fn sources(filter: &Filter) -> BTreeSet<String> {
    if let Some(t) = &filter.target {
        BTreeSet::from([t.platform.clone()])
    } else {
        universe(
            &filter.sources,
            &["QQ", "WECHAT", "CHAOXING", "IMPORT", "WEB", "APP"],
        )
    }
}
fn kinds(filter: &Filter) -> BTreeSet<String> {
    universe(
        &filter.kinds,
        &["HOMEWORK", "EVENT", "SCHEDULE", "REFERENCE", "OTHER"],
    )
}
fn dates(filter: &Filter) -> (Period, Option<&str>, Option<&str>) {
    (
        filter.period,
        filter.from.as_deref(),
        filter.through.as_deref(),
    )
}

fn subtract(
    existing: Filter,
    selector: &Filter,
    unlimited: bool,
    explicit_open: bool,
) -> Result<Vec<Filter>, String> {
    let by_status = if selector.status == Status::Open {
        explicit_open
    } else {
        selector.status != Status::All
    };
    if selector.kinds.is_empty()
        && selector.sources.is_empty()
        && selector.target.is_none()
        && selector.keywords.is_empty()
        && selector.period == Period::Any
        && !unlimited
        && !by_status
        && selector.date_by == Basis::Deadline
    {
        return Err("请写明常用查询里要去掉的来源、类别或条件。".into());
    }
    if (unlimited || selector.period != Period::Any) && dates(&existing) != dates(selector)
        || by_status && selector.status != existing.status
        || (matches!(selector.date_by, Basis::Activity | Basis::Received)
            || selector.period != Period::Any && selector.date_by == Basis::Completed)
            && selector.date_by != existing.date_by
        || !selector.activity_types.is_empty() && selector.activity_types != existing.activity_types
        || !selector.keywords.is_empty()
            && (selector
                .keywords
                .iter()
                .any(|k| !existing.keywords.contains(k))
                || existing
                    .keywords
                    .iter()
                    .any(|k| !selector.keywords.contains(k)))
    {
        return Ok(vec![existing]);
    }
    let previous = kinds(&existing);
    let selected = kinds(selector);
    let origin = sources(&existing);
    let dropped = sources(selector);
    if previous.is_disjoint(&selected) || origin.is_disjoint(&dropped) {
        return Ok(vec![existing]);
    }
    if let Some(target) = &selector.target {
        let Some(current) = &existing.target else {
            return Err(
                "这一组覆盖了该来源所在的整个平台。可先把这一组改成要保留的群或栏目。".into(),
            );
        };
        if current.key != target.key {
            return Ok(vec![existing]);
        }
    }
    let mut next = vec![];
    let remaining = &previous - &selected;
    if !remaining.is_empty() {
        next.push(Filter {
            kinds: remaining.clone(),
            ..existing.clone()
        });
    }
    let other = &origin - &dropped;
    if !other.is_empty() {
        let kinds = if remaining.is_empty() {
            existing.kinds.clone()
        } else {
            &previous & &selected
        };
        next.push(Filter {
            kinds,
            sources: other,
            ..existing
        });
    }
    Ok(next)
}

fn append(
    prior: &AgendaQuery,
    additional: AgendaQuery,
    unlimited: bool,
) -> Result<AgendaQuery, String> {
    let mut all = prior.filters.clone();
    let dates = prior.filters.iter().map(dates).collect::<BTreeSet<_>>();
    for mut added in additional.filters {
        if !unlimited && added.period == Period::Any {
            if dates.len() != 1 {
                return Err("原查询有不同的日期范围，请给新增条件写明日期或「不限日期」。".into());
            }
            if let Some((period, from, through)) = dates.first() {
                added.period = *period;
                added.from = from.map(str::to_string);
                added.through = through.map(str::to_string);
            }
        }
        if !all.contains(&added) {
            all.push(added);
        }
    }
    AgendaQuery::combine(all)
}

fn propose(
    inbox: &Inbox,
    prior: AgendaQuery,
    edit: Edit,
    criteria: &str,
    now: i64,
) -> Result<AgendaQuery, String> {
    let text = normalized(criteria);
    let text = text.trim_end_matches('的');
    let unlimited = rx!(r"^(?:不限日期|不限时间)\s*[，,：:]?\s*|[，,]?\s*(?:不限日期|不限时间)$");
    let no_limit = unlimited.is_match(text);
    let filters = unlimited.replace_all(text, "");
    let status_only=rx!(r"^(?:已提交|日历未显示|从日历消失|已取消|还未完成|未完成|待做|待办|待处理|要交|已完成|已处理)$").is_match(text);
    let shift = if no_limit && filters.is_empty() {
        Some(Period::Any)
    } else {
        named_period(text)
    };
    if let Some(next) = shift.filter(|_| edit != Edit::Remove) {
        let mut changed = prior.clone();
        for filter in &mut changed.filters {
            filter.period = next;
            filter.from = None;
            filter.through = None;
        }
        if edit == Edit::Replace {
            return AgendaQuery::combine(changed.filters);
        }
        return append(&prior, changed, true);
    }
    if status_only && edit == Edit::Replace {
        let mut changed = prior;
        for filter in &mut changed.filters {
            filter.status = named_status(text);
        }
        return AgendaQuery::combine(changed.filters);
    }
    if filters.trim().is_empty() || edit == Edit::Add && status_only {
        return Err("请写明要查询的类别或来源。".into());
    }
    let requested = AgendaQuery::compile(inbox, &filters, now)?;
    if no_limit && requested.filters.iter().any(|f| f.period != Period::Any) {
        return Err("请使用具体日期或「不限日期」。".into());
    }
    match edit {
        Edit::Replace => Ok(requested),
        Edit::Add => append(&prior, requested, no_limit),
        Edit::Remove => {
            let open = rx!(r"还未完成|未完成|待做|待办|待处理|要交").is_match(&filters);
            let mut remaining = prior.filters.clone();
            for selector in &requested.filters {
                let mut next = vec![];
                for filter in remaining {
                    next.extend(subtract(filter, selector, no_limit, open)?);
                }
                remaining = next;
            }
            if remaining.is_empty() {
                return Err("这些是这条常用查询的全部条件。可在常用查询列表中移除整条，或先加一组其他条件。".into());
            }
            let result = AgendaQuery::combine(remaining)?;
            if result == prior {
                return Err("没有找到对应的一组查询条件，请核对要去掉的来源、类别或日期。".into());
            }
            Ok(result)
        }
    }
}

pub(super) fn read(inbox: &Inbox, text: &str, now: i64) -> Result<Option<Draft>, String> {
    if !rx!(r"加|添|补上|并入|改[成为]|换成|去掉|移除|删掉|删除|剔除").is_match(text)
    {
        return Ok(None);
    }
    let memory = InstructionMemory::try_from_inbox(inbox)?;
    let Some((row, edit, criteria)) = change(&memory, text) else {
        return Ok(None);
    };
    let (name, prior) = get_saved(row)?;
    let query = propose(inbox, prior, edit, criteria, now)?;
    save(inbox, name, query).map(Some)
}
