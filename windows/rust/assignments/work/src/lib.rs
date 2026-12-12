//! Read-only assignment presentation and Android-compatible attachment records.
//! This crate performs no I/O. Course readers and the native detail view share it.

#![forbid(unsafe_code)]

pub mod attachments;
pub mod media;

use easyddl_domain::Work;
use regex::Regex;
use std::{collections::HashSet, sync::LazyLock};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Section {
    Overview,
    Prompts,
    Attachments,
}

impl Section {
    pub fn label(&self) -> &'static str {
        match self {
            Self::Overview => "作业要求",
            Self::Prompts => "作业题目",
            Self::Attachments => "作业附件",
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct WorkBrief {
    pub overview: String,
    pub prompts: String,
    pub attachments: String,
}

impl From<&Work> for WorkBrief {
    fn from(work: &Work) -> Self {
        Self {
            overview: work.overview.clone(),
            prompts: work.prompts.clone(),
            attachments: work.attachments.clone(),
        }
    }
}

impl WorkBrief {
    pub fn display_prompts(&self) -> String {
        display_prompts(&self.prompts)
    }

    pub fn display_overview(&self, title: &str) -> String {
        display_overview(&self.overview, &self.display_prompts(), title)
    }

    /// Clean both sections together when rendering the full detail view.
    pub fn sections(&self, title: &str) -> (String, String) {
        let prompts = self.display_prompts();
        (display_overview(&self.overview, &prompts, title), prompts)
    }

    pub fn files(&self) -> Vec<attachments::File> {
        attachments::read(&self.attachments)
    }

    pub fn images(&self) -> Vec<attachments::Image> {
        attachments::images(&self.attachments)
    }

    pub fn has_assignment_content(&self, title: &str) -> bool {
        has_content(&self.overview, &self.prompts, &self.attachments, title)
    }

    pub fn excerpt(&self, section: Section, title: &str) -> String {
        match section {
            Section::Overview => excerpt(self.display_overview(title).lines(), 2, 110),
            Section::Prompts => excerpt(
                PARAGRAPH.split(&self.display_prompts()).map(str::trim),
                2,
                110,
            ),
            Section::Attachments => {
                let files = self.files();
                excerpt(files.iter().map(|file| file.name.as_str()), 4, 90)
            }
        }
    }
}

/// A preview with only filenames still carries useful information.
pub fn available(work: &Work, title: &str) -> bool {
    !work.prompts.trim().is_empty()
        || !attachments::read(&work.attachments).is_empty()
        || !attachments::images(&work.attachments).is_empty()
        || !display_overview(&work.overview, "", title).is_empty()
}

/// A complete body requires instructions, a question or an illustration.
/// Plain attachment names alone should not inhibit reading the assignment.
pub fn has_assignment_content(work: &Work, title: &str) -> bool {
    has_content(&work.overview, &work.prompts, &work.attachments, title)
}

fn has_content(overview: &str, prompts: &str, attachments: &str, title: &str) -> bool {
    !display_prompts(prompts).is_empty()
        || !attachments::images(attachments).is_empty()
        || !display_overview(overview, "", title).is_empty()
}

pub(crate) static LINE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\r\n|[\n\r\x0b\x0c\u0085\u2028\u2029]").expect("line breaks"));
static PARAGRAPH: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\n[^\S\n]*\n+").expect("paragraph breaks"));
static MULTIPLE_BLANKS: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\n{3,}").expect("consecutive blank lines"));
static QUESTION_LABEL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(concat!(
        r"^(?:([0-9]{1,3}[.．、])\s*)?[（(]\s*",
        r"(?:简答|问答|单选|多选|选择|判断|填空|计算|综合|论述|证明|作文|主观|客观)题",
        r"(?:\s*[,，]\s*[0-9]+(?:[.．][0-9]+)?\s*分)?\s*[）)]\s*"
    ))
    .expect("question labels")
});
static METADATA: LazyLock<Regex> = LazyLock::new(|| {
    let date = concat!(
        r"(?:(?:[0-9]{4}\s*[年./-]\s*)?[0-9]{1,2}\s*[月./-]\s*[0-9]{1,2}\s*[日号]?",
        r"|[上下本这]?(?:周|星期)[一二三四五六日天]|今天|今晚|明天|明晚|后天)",
        r"(?:\s+[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)?"
    );
    let window = format!(r"{date}(?:\s*(?:至|到|[~～–—])\s*{date})?");
    let count =
        r"(?:题量|题数|总题数|满分|总分|得分)\s*[:：]\s*[0-9]+(?:[.．][0-9]+)?\s*(?:题|分)?";
    let status = r"(?:未交|未提交|已提交|待批阅|已批阅)";
    Regex::new(&format!(
        concat!(
            r"^(?:(?:作业名称|作业标题|课程名称|发布者|发布人)\s*[:：]\s*.+",
            r"|(?:发布时间|截止时间|开放时间|作答时间|提交时间)\s*[:：]?\s*{window}",
            r"|作答时长\s*[:：]\s*[0-9]+\s*(?:分钟|小时|秒)",
            r"|(?:提交状态|作业状态)\s*[:：]\s*{status}",
            r"|{count}(?:[\s,，、]+{count})*|作业(?:要求|说明|题目)[:：]?|{status}|{window})$"
        ),
        window = window,
        count = count,
        status = status
    ))
    .expect("whole metadata lines")
});

fn normalize(line: &str) -> String {
    line.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn strip_label(line: &str) -> String {
    let readable = line.trim_start();
    if matches!(readable.trim_end(), "作业题目" | "作业题目:" | "作业题目：") {
        return String::new();
    }
    let Some(label) = QUESTION_LABEL.captures(readable) else {
        return line.into();
    };
    let body = &readable[label[0].len()..];
    match label.get(1) {
        Some(n) if !body.trim().is_empty() => format!("{} {body}", n.as_str()),
        _ => body.into(),
    }
}

fn join_lines(lines: impl Iterator<Item = String>) -> String {
    let joined = lines.collect::<Vec<_>>().join("\n");
    MULTIPLE_BLANKS
        .replace_all(joined.trim(), "\n\n")
        .into_owned()
}

fn display_prompts(prompts: &str) -> String {
    join_lines(LINE.split(prompts).map(strip_label))
}

fn display_overview(overview: &str, prompts: &str, title: &str) -> String {
    let title = normalize(title);
    let duplicate: HashSet<_> = prompts
        .lines()
        .map(normalize)
        .filter(|s| !s.is_empty())
        .collect();
    join_lines(LINE.split(overview).map(strip_label).filter(|line| {
        let text = normalize(line);
        text != title && !METADATA.is_match(&text) && !duplicate.contains(&text)
    }))
}

fn excerpt<'a>(entries: impl Iterator<Item = &'a str>, shown: usize, width: usize) -> String {
    let mut seen = HashSet::new();
    let mut result = Vec::new();
    for entry in entries.filter(|s| !s.trim().is_empty()) {
        if !seen.insert(entry) {
            continue;
        }
        if result.len() == shown {
            result.push("其余内容可在详情查看。".into());
            break;
        }
        let line = normalize(entry);
        let clipped = match line.char_indices().nth(width) {
            Some((at, _)) => format!("{}…", line[..at].trim_end()),
            None => line,
        };
        result.push(clipped);
    }
    result.join("\n")
}
