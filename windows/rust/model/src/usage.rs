//! Only provider-reported counters belong here. Never persist a prompt,
//! response, provider name, API key or token estimate in this sidecar.
use crate::DesktopModel;
use chrono::Local;
use easyddl_store::{read_properties, write_properties, Fields};
use regex::Regex;
use serde_json::Value;
use std::{
    fs::{self, OpenOptions},
    sync::LazyLock,
};
use unicode_normalization::UnicodeNormalization;

const FILE: &str = "model-usage.properties";
const LATEST: &str = "latest";

pub fn requests_report(question: &str) -> bool {
    if question.encode_utf16().take(161).count() > 160 {
        return false;
    }
    static REPORT: LazyLock<Regex> = LazyLock::new(|| {
        let period = "(?:今天|今日|近[7七]天|最近[7七]天|最近一次(?:请求)?|刚才(?:那次)?|这次)";
        Regex::new(&format!(
            "^(?:(?:请问|我想知道|(?:帮我)?(?:查看一下|查一下|看一下|查看|查询|看看|看下|查))?\
             (?:我的|(?:easyddl|轻松汇)的)?(?:{period}的?)?\
             (?:模型(?:调用)?(?:用量|消耗)|(?:模型)?token(?:用量|消耗))(?:是多少|多少)?\
             |(?:请问|我想知道|帮我查一下)?(?:我|(?:easyddl|轻松汇))?{period}?\
             (?:(?:当前|这个)?模型)?(?:已经)?(?:用掉|花掉|消耗|花|用)了?多少个?token)[?。!]*$"
        ))
        .expect("usage report pattern")
    });
    let text: String = question
        .nfkc()
        .filter(|c| !c.is_whitespace())
        .flat_map(char::to_lowercase)
        .collect();
    REPORT.is_match(&text)
}

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct Tokens {
    pub input: i64,
    pub output: i64,
    pub total: i64,
}

impl Tokens {
    pub fn from_response(response: &Value) -> Option<Self> {
        fn count(value: &Value) -> Option<i64> {
            value.as_i64().filter(|v| (0..=i32::MAX as i64).contains(v))
        }
        let usage = response.get("usage")?;
        let input = count(&usage["prompt_tokens"])?;
        let output = count(&usage["completion_tokens"])?;
        let total = match usage.get("total_tokens") {
            None => input + output,
            Some(value) => count(value)?,
        };
        Some(Self {
            input,
            output,
            total,
        })
    }

    fn encoded(self) -> String {
        format!("{},{},{}", self.input, self.output, self.total)
    }

    fn describe(self) -> String {
        format!(
            "{} Token（输入 {}，输出 {}）",
            grouped(self.total),
            grouped(self.input),
            grouped(self.output)
        )
    }
}

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct Summary {
    pub tokens: Tokens,
    pub measured: i64,
    pub unreported: i64,
}

impl Summary {
    fn add(&mut self, other: Summary) {
        self.tokens.input = self.tokens.input.saturating_add(other.tokens.input);
        self.tokens.output = self.tokens.output.saturating_add(other.tokens.output);
        self.tokens.total = self.tokens.total.saturating_add(other.tokens.total);
        self.measured = self.measured.saturating_add(other.measured);
        self.unreported = self.unreported.saturating_add(other.unreported);
    }

    fn describe(self) -> String {
        match (self.measured, self.unreported) {
            (0, 0) => "暂无模型响应".into(),
            (0, count) => format!("服务未提供用量（{} 次响应）", grouped(count)),
            (_, 0) => self.tokens.describe(),
            (_, count) => format!(
                "已计量 {}，另有 {} 次响应未提供用量",
                self.tokens.describe(),
                grouped(count)
            ),
        }
    }
}

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct Snapshot {
    pub today: Summary,
    pub week: Summary,
    pub latest: Option<Tokens>,
}

impl Snapshot {
    pub fn describe(&self) -> String {
        let mut text = format!(
            "仅统计本机收到的模型响应。\n\n今天 · {}\n近 7 天 · {}",
            self.today.describe(),
            self.week.describe()
        );
        if self.latest.is_some() || self.week.measured != 0 || self.week.unreported != 0 {
            text.push_str("\n最近一次 · ");
            text.push_str(
                &self
                    .latest
                    .map_or_else(|| "服务未提供用量".to_owned(), Tokens::describe),
            );
        }
        text
    }
}

fn grouped(count: i64) -> String {
    let value = count.to_string();
    let mut digits = String::new();
    for (index, digit) in value.chars().enumerate() {
        if index > 0 && (value.len() - index).is_multiple_of(3) {
            digits.push(',');
        }
        digits.push(digit);
    }
    digits
}

fn numbers<const N: usize>(value: Option<&String>) -> Option<[i64; N]> {
    let mut fields = value?.split(',');
    let mut output = [0; N];
    for count in &mut output {
        *count = fields.next()?.parse::<i64>().ok().filter(|n| *n >= 0)?;
    }
    fields.next().is_none().then_some(output)
}

fn summary(values: &Fields, day: i64) -> Summary {
    let [input, output, total, measured, unreported] =
        numbers(values.get(&day.to_string())).unwrap_or_default();
    Summary {
        tokens: Tokens {
            input,
            output,
            total,
        },
        measured,
        unreported,
    }
}

fn today() -> i64 {
    Local::now().date_naive().to_epoch_days().into()
}

impl DesktopModel {
    pub fn usage(&self) -> Snapshot {
        self.usage_at(today())
    }

    pub(crate) fn usage_at(&self, day: i64) -> Snapshot {
        let values = read_properties(&self.directory.join(FILE)).unwrap_or_default();
        let today = summary(&values, day);
        let mut week = today;
        for offset in 1..7 {
            week.add(summary(&values, day - offset));
        }
        let latest = numbers(values.get(LATEST)).map(|[input, output, total]| Tokens {
            input,
            output,
            total,
        });
        Snapshot {
            today,
            week,
            latest,
        }
    }

    pub(crate) fn record(&self, tokens: Option<Tokens>) {
        // Counter storage must never turn a completed model task into an error.
        let _ = self.record_at(tokens, today());
    }

    pub(crate) fn record_at(&self, tokens: Option<Tokens>, day: i64) -> Result<(), String> {
        const ERROR: &str = "无法保存本机模型用量。";
        fs::create_dir_all(&self.directory).map_err(|_| ERROR)?;
        // Same cross-process lock and epoch-day keys as the Java client.
        let lock = OpenOptions::new()
            .create(true)
            .truncate(false)
            .write(true)
            .open(self.directory.join("model-usage.lock"))
            .map_err(|_| ERROR)?;
        lock.lock().map_err(|_| ERROR)?;
        let path = self.directory.join(FILE);
        let mut values = read_properties(&path)?;
        values.retain(|key, _| key == LATEST || key.parse::<i64>().is_ok_and(|n| n >= day - 13));
        let mut total = summary(&values, day);
        total.add(Summary {
            tokens: tokens.unwrap_or_default(),
            measured: tokens.is_some().into(),
            unreported: tokens.is_none().into(),
        });
        values.insert(
            day.to_string(),
            format!(
                "{},{},{}",
                total.tokens.encoded(),
                total.measured,
                total.unreported
            ),
        );
        values.insert(
            LATEST.into(),
            tokens.map_or_else(|| "unknown".to_owned(), Tokens::encoded),
        );
        write_properties(&path, &values)
    }
}
