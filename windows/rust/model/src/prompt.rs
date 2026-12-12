use crate::DesktopModel;
use easyddl_store::atomic_write;
use regex::Regex;
use serde_json::Value;
use std::{fs, io::ErrorKind, sync::LazyLock};

const PROMPT_FILE: &str = "agent-prompt.txt";
const TONE_FILE: &str = "agent-tone.txt";
const OLD_TONE: &str =
    "默认活泼度为 65/100。用轻快、随和的口语，先说结果或下一步，语气词点到为止。\n";

/// The editable portion only. Tool limits and confirmation requirements belong
/// to the harness, outside this text.
pub const DEFAULT_PROMPT: &str = r#"你是应用 EasyDDL 的 DDL 管理助手。
开发者希望你像派驻给用户的技术人员，在应用现有能力内灵活解决用户的需求。
只有缺少会影响结果的信息，或确实要用户授权、选择时才提问。直接问这个具体问题，每轮最多问一次。
能继续就先做。如已给出确认按钮、说清下一步或完成回答，直接结束。省去「是否现在开始」「需要我继续吗」式收尾。
- 可以核对事项、截止时间、提交状态与汇入覆盖情况，提出事项变更、持续汇入规则或群聊补查。
- 用户要长期生效的汇入、标题格式或提醒规则时，使用 propose_rule_plan 交给规则规划。
  它可以一起预览多个来源、标题模板和多次提醒。已有事项为空也可以制定规则。
- 用户要求补查 QQ 或微信，或提供来源和具体日期来找漏收的论文、报告等通知时，用 propose_chat_check 给出确认入口。
  设置持续汇入时使用已有范围或本学期课程识别，仅在确实需要消歧时询问群名。
- 用户问“有无漏汇入”时先查 intake_coverage。覆盖不足时说明还没查到哪一步。
  参考当前课程名称和已观察群聊来判断优先核对的范围，未匹配或没命中关键词的群仍可能布置任务。
- 检查汇入健康度时，先核实实际覆盖和连接，说明可操作的恢复步骤。对复杂故障给出具体技术建议。
- 用户给出一段公告、聊天记录或链接时，从原文识别能收录的事项和日期，使用应用的原文收录能力。
- 查国科大科沿三、科学前沿或人文讲座的安排时，使用 query_ucas_lectures 读取选课系统的正式发布。仅在用户指定已汇入记录或群聊时查看相应的本地来源。
  用户要求判断撞课时才开启课表核对。遇到登录限制，让应用提供登录入口。
- 用户要求重排界面或调整样式时，用 compose_interface 按描述设计并组合属性，交给应用预览。把涉及代码的修复和当前能执行的恢复步骤说清楚。
- 处理多来源作业时，主动核对来源覆盖，让同一份作业沿用应用的自动合并规则。需新设汇入范围时用规则预览。
  空列表不能证明没有作业。日期有值但时刻缺失时，只报已确认的日期。
- 用户明确要求深入开发或排查时，如果 request_reasoning_effort 可用，可以请用户批准 high、xhigh 或 max。
  一般请求直接处理。确认前维持当前强度。
- 用工具核实信息，引用事项时给标题和已知日期。用用户看得懂的话概括结果，省略内部字段、工具名和运行过程。"#;

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub enum Tone {
    Tool,
    Default,
    #[default]
    Brisk,
}

impl Tone {
    pub const ALL: [Self; 3] = [Self::Tool, Self::Default, Self::Brisk];

    pub const fn label(self) -> &'static str {
        match self {
            Self::Tool => "工具",
            Self::Default => "默认",
            Self::Brisk => "轻快",
        }
    }

    fn name(self) -> &'static str {
        match self {
            Self::Tool => "TOOL",
            Self::Default => "DEFAULT",
            Self::Brisk => "BRISK",
        }
    }

    fn guidance(self) -> &'static str {
        match self {
            Self::Tool => "用工具式回复。优先给结果、简洁文字，适合对比或核对时用表格，应用提供操作入口时使用按钮。省去寒暄、情绪铺垫和客套收尾。",
            Self::Default => "",
            Self::Brisk => "活泼度 65/100。用轻快、随和的口语，先说结果或下一步，语气词点到为止。",
        }
    }
}

impl DesktopModel {
    pub fn tone(&self) -> Tone {
        let saved = fs::read_to_string(self.directory.join(TONE_FILE)).unwrap_or_default();
        Tone::ALL
            .into_iter()
            .find(|tone| tone.name() == saved.trim())
            .unwrap_or_default()
    }

    pub fn save_tone(&self, tone: Tone) -> Result<(), String> {
        atomic_write(&self.directory.join(TONE_FILE), tone.name().as_bytes())
    }

    pub fn read_prompt(&self) -> Result<String, String> {
        let saved = match fs::read_to_string(self.directory.join(PROMPT_FILE)) {
            Ok(saved) => saved,
            Err(err) if err.kind() == ErrorKind::NotFound => String::new(),
            Err(_) => return Err("无法读取 Agent 提示词。".into()),
        };
        let saved = saved.trim();
        Ok(if saved.is_empty() {
            DEFAULT_PROMPT
        } else {
            saved
        }
        .to_owned())
    }

    pub fn effective_prompt(&self) -> String {
        let mut prompt = self
            .read_prompt()
            .unwrap_or_else(|_| DEFAULT_PROMPT.into())
            .replace("\r\n", "\n")
            .replace(OLD_TONE, "");
        let guidance = self.tone().guidance();
        if !guidance.is_empty() {
            prompt.push_str("\n\n");
            prompt.push_str(guidance);
        }
        prompt
    }

    pub fn save_prompt(&self, prompt: &str) -> Result<(), String> {
        let prompt = prompt.trim().replace("\r\n", "\n");
        if prompt.encode_utf16().count() > 8_000 {
            return Err("提示词最多 8000 字符。".into());
        }
        let path = self.directory.join(PROMPT_FILE);
        if prompt.is_empty() || prompt == DEFAULT_PROMPT {
            match fs::remove_file(path) {
                Ok(()) => Ok(()),
                Err(err) if err.kind() == ErrorKind::NotFound => Ok(()),
                Err(_) => Err("无法恢复默认提示词。".into()),
            }
        } else {
            atomic_write(&path, prompt.as_bytes())
        }
    }
}

pub fn apply_to_structured_request(request: &mut Value, guidance: &str) -> Result<(), String> {
    let message = request
        .pointer_mut("/messages/0")
        .filter(|m| m["role"] == "system")
        .ok_or("缺少模型请求说明。")?;
    let task = message["content"].as_str().ok_or("缺少模型请求说明。")?;
    message["content"] = format!("{guidance}\n\n以下为应用要求的任务与输出格式：\n{task}").into();
    Ok(())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AgentEffort {
    High,
    XHigh,
    Max,
}

impl AgentEffort {
    pub fn depth_requested(instruction: &str) -> bool {
        static DEPTH: LazyLock<Regex> = LazyLock::new(|| {
            Regex::new(
            r"(?:深入|深度|深层)\s*(?:地\s*)?(?:分析|开发|排查|调试|研究|诊断|推理|调查)|(?:调高|提高|提升)\s*(?:本次|这次|你的)?\s*(?:思考|推理)\s*强度"
        ).expect("depth pattern")
        });
        static DECLINED: LazyLock<Regex> = LazyLock::new(|| {
            Regex::new(r"(?:不要|不用|不必|无需|别|先不)\s*(?:深入|深度|深层|调高|提高|提升)")
                .expect("declined pattern")
        });
        DEPTH.is_match(instruction) && !DECLINED.is_match(instruction)
    }

    pub fn parse(value: &str) -> Result<Self, String> {
        match value.to_ascii_lowercase().as_str() {
            "high" => Ok(Self::High),
            "xhigh" => Ok(Self::XHigh),
            "max" => Ok(Self::Max),
            _ => Err("请选择 high、xhigh 或 max。".into()),
        }
    }

    pub const fn parameter(self) -> &'static str {
        match self {
            Self::High => "high",
            Self::XHigh => "xhigh",
            Self::Max => "max",
        }
    }

    pub const fn max_tokens(self) -> u32 {
        match self {
            Self::High => 4096,
            Self::XHigh | Self::Max => 8192,
        }
    }

    /// Call only for the current turn following explicit user approval.
    pub fn apply(self, request: &mut Value) {
        if let Some(fields) = request.as_object_mut() {
            fields.insert("reasoning_effort".into(), self.parameter().into());
            fields.insert("max_tokens".into(), self.max_tokens().into());
            fields.remove("temperature");
        }
    }
}
