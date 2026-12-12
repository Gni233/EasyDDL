//! Keep local evidence and model-generated advice separate. In particular,
//! only a successful operation in the host can produce an applied reply.

use crate::{
    tools::{COVERAGE, LIST, READ},
    wire::clip,
};
use regex::Regex;
use serde_json::Value;
use std::sync::LazyLock;

#[derive(Clone, Default)]
pub(crate) struct Facts {
    pub ids: Vec<i64>,
    items: Vec<String>,
    count: Option<u64>,
    sources: Vec<String>,
    pub receipt: Option<String>,
    pub refusal: Option<String>,
}

fn row(item: &Value) -> String {
    let title = item["title"]
        .as_str()
        .filter(|s| !s.is_empty())
        .unwrap_or("未命名事项");
    let due = item["due"]
        .as_str()
        .map(|s| s.replace('T', " "))
        .or_else(|| item["day"].as_str().map(|d| format!("{d}（时刻待核对）")))
        .unwrap_or_else(|| "截止时间待核对".into());
    let state = if item["submitted"] == true {
        "已提交"
    } else if item["done"] == true {
        "已处理"
    } else {
        "待办"
    };
    format!("{title} · {due} · {state}")
}

fn source_summary(source: &Value) -> String {
    let raw = source["source"].as_str().unwrap_or_default();
    let label = if raw == "WECHAT" { "微信" } else { raw };
    if let Some(campus) = source["coverage"].as_str() {
        let mut parts = vec![label, campus];
        if source["configured"] != true {
            parts.push("未配置作业汇入");
        }
        if source["needsLogin"] == true {
            parts.push("待登录");
        }
        return parts.join(" · ");
    }
    let description = match source["scopes"].as_array().map(Vec::as_slice) {
        _ if source["configured"] != true => "尚未配置范围".into(),
        None | Some([]) => "没有匹配范围".into(),
        Some(scopes) => {
            let total = scopes.len();
            let checked = scopes.iter().filter(|s| s["checkedAt"].is_string()).count();
            let partial = scopes.iter().filter(|s| s["partial"] == true).count();
            let mut summary = format!("{total} 个范围中有 {checked} 个有检查记录");
            if partial > 0 {
                summary.push_str(&format!("，{partial} 个待核对"));
            }
            summary
        }
    };
    format!("{label} · {description}")
}

impl Facts {
    pub fn observe(&mut self, tool: &str, data: &Value) {
        match tool {
            LIST => {
                self.count = data["count"].as_u64();
                self.ids.clear();
                self.items.clear();
                for item in data["items"].as_array().into_iter().flatten() {
                    if let Some(id) = item["id"].as_i64() {
                        self.ids.push(id);
                        if self.items.len() < 12 {
                            self.items.push(row(item));
                        }
                    }
                }
            }
            READ => {
                if let Some(id) = data["id"].as_i64() {
                    if !self.ids.contains(&id) && self.ids.len() < 50 {
                        self.count = None;
                        self.ids.push(id);
                        if self.items.len() < 12 {
                            self.items.push(row(data));
                        }
                    }
                }
            }
            COVERAGE => {
                for source in data["sources"].as_array().into_iter().flatten() {
                    let result = source_summary(source);
                    if !self.sources.contains(&result) && self.sources.len() < 3 {
                        self.sources.push(result);
                    }
                }
            }
            _ => {}
        }
    }

    pub fn has_coverage(&self) -> bool {
        !self.sources.is_empty()
    }

    pub fn has_items_result(&self) -> bool {
        self.count.is_some() || !self.ids.is_empty()
    }

    pub fn answer(&self, instruction: &str, content: &str) -> String {
        let mut sections = Vec::new();
        if let Some(text) = &self.receipt {
            sections.push(text.clone());
        }
        if !self.sources.is_empty() {
            sections.push(format!("本机汇入记录\n{}", self.sources.join("\n")));
        }
        if self.count == Some(0) {
            sections.push("本机这次查询没有匹配的事项，尚未核对的来源仍可能有新通知。".into());
        } else if !self.items.is_empty() {
            let heading = match self.count {
                Some(n) if n > self.items.len() as u64 => {
                    format!("本机匹配 {n} 项，列出前 {} 项", self.items.len())
                }
                Some(n) => format!("本机匹配 {n} 项"),
                None => "本机事项记录".into(),
            };
            sections.push(format!(
                "{heading}\n{}",
                self.items
                    .iter()
                    .enumerate()
                    .map(|(i, t)| format!("{}. {t}", i + 1))
                    .collect::<Vec<_>>()
                    .join("\n")
            ));
        }

        let content = safe_content(content);
        let no_facts = sections.is_empty();
        if claims_action(&content) {
            // A provider may optimistically say it wrote something, including
            // after a refused/unknown tool. Never promote that to a receipt.
            if no_facts {
                sections.push(self.refusal.clone().unwrap_or_else(|| {
                    "本次没有执行变更。需要操作时，请核对 EasyDDL 显示的预览并确认。".into()
                }));
            }
        } else if no_facts && claims_local_result(&content) {
            sections.push(
                self.refusal.clone().unwrap_or_else(|| {
                    "本次没有读到可核实的本机记录，请缩小查询范围后重试。".into()
                }),
            );
        } else if !content.is_empty() {
            if no_facts {
                sections.push(content);
            } else if asks_for_analysis(instruction) && !claims_local_result(&content) {
                sections.push(format!("模型分析\n{content}"));
            }
        }
        if sections.is_empty() {
            sections.push(
                self.refusal
                    .clone()
                    .unwrap_or_else(|| "模型没有给出回答。".into()),
            );
        }
        sections.join("\n\n")
    }
}

fn safe_content(raw: &str) -> String {
    static UNSAFE_MARKUP: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"(?i)!\[[^\]\r\n]*\]\([^\r\n)]*\)|</?(?:img|iframe|object|embed|script|video|audio|source|link)\b[^>]*>|(?:javascript|file|data|shell|powershell|ms-settings):[^\s]*"
    ).expect("inert reply")
    });
    let filtered: String = raw
        .chars()
        .filter(|ch| !ch.is_control() || matches!(ch, '\n' | '\t'))
        .collect();
    let cleaned = UNSAFE_MARKUP.replace_all(&filtered, "");
    clip(cleaned.trim(), 12_000).to_owned()
}

fn claims_action(raw: &str) -> bool {
    static ASSERTION: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(concat!(
        r"(?i)(?:已经?|刚刚?|为你|替你|帮你|成功|我把|我将)[^。！？\n]{0,35}",
        r"(?:设置|设为|记录|记住|改到|改为|改成|更改|修改|更新|调整|切换|保存|校正|完成|处理|删除|清除|取消|恢复|导入|收录|汇入|写入|创建|添加|开启|关闭|提交|发送|执行|扫描|补查|补收|接入|连接|登录|授权|同步|应用|标记|批准|生效)",
        r"|(?:操作|提交|设置|修改|保存|调整|登录|补查|汇入|删除|标记|规则|提醒)(?:成功|完毕|完成|已生效)",
        r"|\b(?:i(?:'ve| have)?\s+(?:already\s+)?(?:changed|saved|set|submitted|sent|deleted|applied|executed|ran|updated|imported)|(?:successfully\s+)?(?:deleted|submitted|saved|applied|executed|marked as done))\b"
    )).expect("unverified operation")
    });
    ASSERTION.is_match(raw)
}

fn claims_local_result(raw: &str) -> bool {
    static RESULT: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(concat!(
        r"(?i)(?:本机|本地|已查|查到|查出|查询结果|已读|已核实|已核对|已检查|已验证|我看到|你有|你的作业|你的待办|没有漏收|没有遗漏|没有作业|没有待办|暂无作业|暂无待办|所有来源正常)",
        r"|(?:[0-9零一二三四五六七八九十两]+\s*[项份个条门场]|截止(?:日|日期|时间)?[是为在：: ]|(?:作业|日程|报名|资料|事项|任务|待办|讲座).{0,22}(?:截止|已提交|未提交|未完成|已处理|明天|今天))",
        r"|\b(?:i (?:found|checked|verified)|your (?:items?|tasks?|assignments?)|you have \d+|no (?:items?|tasks?|assignments?))\b"
    )).expect("unverified records")
    });
    RESULT.is_match(raw)
}

fn asks_for_analysis(instruction: &str) -> bool {
    static ANALYSIS: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"(?i)怎么|为什么|为何|如何|原因|分析|建议|排查|研究|诊断|解释|安排|优先|计划|推荐|比较|对比|总结|归纳|故障|漏|健康|哪里|区别|分析|why|how|suggest"
    ).expect("analysis")
    });
    ANALYSIS.is_match(instruction)
}
