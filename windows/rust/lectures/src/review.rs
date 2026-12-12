use crate::Request;
use easyddl_domain::Input;
use std::collections::BTreeSet;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Availability {
    Unchecked,
    Free,
    /// A dated calendar interval actually intersects a class.
    Conflict,
    /// A weekly section may intersect, but its campus or week is not known.
    PossibleConflict,
    Unverified,
    Closed,
}

impl Availability {
    pub fn label(self) -> &'static str {
        match self {
            Self::Unchecked => "未核对课表",
            Self::Free => "不撞课",
            Self::Conflict => "撞课",
            Self::PossibleConflict => "可能撞课，待核对",
            Self::Unverified => "待核对",
            Self::Closed => "已开始、取消或改期",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Row {
    pub title: String,
    pub timing: String,
    pub location: String,
    pub detail: String,
    pub start: Option<i64>,
    pub end: Option<i64>,
    pub availability: Availability,
}

fn plain(value: &str) -> String {
    let mut result = String::with_capacity(value.len());
    for ch in value.chars() {
        if matches!(ch, '\\' | '*' | '_' | '\u{60}' | '[') {
            result.push('\\');
        }
        result.push(ch);
    }
    result
}

impl Row {
    pub fn line(&self) -> String {
        let mut line = format!("{} · {}", plain(&self.title), plain(&self.timing));
        if !self.location.is_empty() {
            line.push_str(" · ");
            line.push_str(&plain(&self.location));
        }
        line
    }
}

fn filters(request: &Request) -> String {
    let mut scope = Vec::new();
    if request.check_schedule {
        scope.push(request.label().to_owned());
    }
    match (request.from, request.through) {
        (Some(from), Some(through)) if from == through => scope.push(from.to_string()),
        (Some(from), Some(through)) => scope.push(format!("{from} 至 {through}")),
        (Some(from), None) => scope.push(format!("从 {from} 起")),
        (None, Some(through)) => scope.push(format!("截至 {through}")),
        _ => {}
    }
    if !request.keyword.is_empty() {
        scope.push(format!("关键词「{}」", plain(&request.keyword)));
    }
    scope.join(" · ")
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Preview {
    pub status: String,
    pub answer: String,
    pub rows: Vec<Row>,
    pub timetable_available: bool,
    pub listings_available: bool,
    pub overlaps: usize,
    pub unverified: usize,
    pub possible_conflicts: usize,
    pub closed: usize,
    pub free: usize,
    pub coverage: String,
    // Keep the checked originals separate from mutable display rows. A UI
    // filter or reordered presentation must not manufacture a new candidate.
    eligible: Vec<(usize, Input)>,
}

impl Preview {
    pub(crate) fn build(
        request: &Request,
        timetable_available: bool,
        listings_available: bool,
        rows: Vec<Row>,
        eligible: Vec<(usize, Input)>,
    ) -> Self {
        let count = |state| rows.iter().filter(|row| row.availability == state).count();
        let overlaps = count(Availability::Conflict);
        let possible_conflicts = count(Availability::PossibleConflict);
        let closed = count(Availability::Closed);
        let unverified = possible_conflicts + count(Availability::Unverified);
        let free = count(Availability::Free);
        let label = request.label();
        let total = rows.len();
        let status = if request.check_schedule {
            if !listings_available {
                "学校讲座页面暂时没有返回可核实的内容。".to_owned()
            } else if !timetable_available {
                if unverified == 0 {
                    "已读取讲座页面，暂时没有读到可核对的场次。个人课表也还没读到。".to_owned()
                } else {
                    format!("找到了 {unverified} 场讲座。个人课表尚未读到，场次先保留待核对。")
                }
            } else {
                format!(
                    "已核对课表。可汇入 {free} 场，撞课 {overlaps} 场，待核对 {unverified} 场。"
                )
            }
        } else if !listings_available {
            format!("暂时无法读取国科大选课系统的{label}列表。")
        } else if rows.is_empty() {
            format!("国科大选课系统目前没有列出符合条件的{label}。")
        } else {
            format!("国科大选课系统列出 {total} 场{label}。")
        };
        let mut coverage = if !request.check_schedule {
            "只读取选课系统的讲座列表，未读取个人课表。"
        } else if !timetable_available {
            "未能核实完整的个人周课表，暂不判断空闲时段。"
        } else {
            "按个人周课表和两个校区的上课时段核对。"
        }
        .to_owned();
        if possible_conflicts > 0 {
            coverage.push_str(&format!("{possible_conflicts} 场可能撞课，列为待核对。"));
        }
        if timetable_available && unverified > possible_conflicts {
            coverage.push_str(&format!(
                "{} 场时间不完整或不明确。",
                unverified - possible_conflicts
            ));
        }
        if request.check_schedule && closed > 0 {
            coverage.push_str(&format!("{closed} 场已开始、取消或改期，未参与核对。"));
        }
        let mut answer = status.clone();
        let scope = filters(request);
        if listings_available && !scope.is_empty() {
            answer.push('\n');
            answer.push_str(&scope);
        }
        if request.check_schedule {
            if listings_available {
                answer.push('\n');
                answer.push_str(&coverage);
            }
            for row in rows
                .iter()
                .filter(|r| r.availability == Availability::Free)
                .take(8)
            {
                answer.push_str("\n- ");
                answer.push_str(&row.line());
            }
            if free > 8 {
                answer.push_str("\n\n已显示前 8 场不撞课的讲座。");
            }
        } else {
            if !rows.is_empty() {
                answer.push('\n');
            }
            for row in rows.iter().take(12) {
                answer.push_str("\n- ");
                answer.push_str(&row.line());
                if row.availability == Availability::Closed {
                    answer.push_str(" · ");
                    answer.push_str(row.availability.label());
                }
            }
            if total > 12 {
                answer.push_str("\n\n已显示前 12 场。");
            }
        }
        Self {
            status,
            answer,
            rows,
            timetable_available,
            listings_available,
            overlaps,
            unverified,
            possible_conflicts,
            closed,
            free,
            coverage,
            eligible,
        }
    }

    /// Zero-based indices into the original rows. A query without explicit
    /// import intent offers no selection, even if free lectures are shown.
    pub fn selectable_indices(&self) -> Vec<usize> {
        self.eligible.iter().map(|(index, _)| *index).collect()
    }

    /// Call only after confirmation. Reject the entire selection if any
    /// requested row was not checked. Repeated indices never duplicate items.
    pub fn inputs(&self, indices: &[usize]) -> Result<Vec<Input>, String> {
        if indices.is_empty() {
            return Err("请先选择要汇入的讲座。".into());
        }
        if self.eligible.is_empty() {
            return Err("这次查询没有可确认汇入的讲座。".into());
        }
        let selection: BTreeSet<_> = indices.iter().copied().collect();
        let inputs: Vec<_> = self
            .eligible
            .iter()
            .filter(|(index, _)| selection.contains(index))
            .map(|(_, input)| input.clone())
            .collect();
        if inputs.len() != selection.len() {
            return Err("选择中有未核实为空闲的场次，请重新选择。".into());
        }
        Ok(inputs)
    }
}
