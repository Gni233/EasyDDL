//! The agent can only prepare a preview. The UI retains the pending Change
//! and calls approve on the user's explicit confirmation.
use crate::{
    ensure_readable,
    interface::{DOCKS, PANES, TIMELINES},
    DesktopAppearance, InterfaceStyle, Palette, Theme, MIN_TEXT,
};
use serde_json::{json, Value};
use std::path::Path;

pub const TOOL: &str = "compose_interface";
pub const DESCRIPTION: &str = concat!(
    "根据用户描述组合 EasyDDL 的界面结构和样式，生成需要用户确认的预览。",
    "只能调整外观、布局与可读性。不能隐藏来源、改写主操作或状态文案、降低最近截止的优先级、",
    "删除功能，也不能低于最小字号、对比度或 48dp 触控底线。",
    "只有用户明确要求时才能隐藏时间轴。可以一次修改多个字段，只提交需要变化的字段，颜色可自行设计。"
);

pub fn parameters(desktop: bool) -> Value {
    let object = |properties: Value| {
        json!({
            "type":"object", "additionalProperties":false, "properties":properties
        })
    };
    let color = |role: &str| {
        json!({
            "type":"string","description":format!("{role}，任意 #RRGGBB 或 #RGB")
        })
    };
    let integer = |description: &str, min: i32, max: i32| {
        json!({
            "type":"integer", "minimum":min, "maximum":max, "description":description
        })
    };
    let choice = |description: &str, values: &[&str]| {
        json!({
            "type":"string", "enum":values, "description":description
        })
    };
    let mut fields = json!({
        "colors": object(json!({
            "paper":color("页面底色"),
            "primary":color("主色与强调色"),
            "secondary":color("辅色与层级底色")
        })),
        "text": integer("整体字号百分比，默认 100。为保持辅助文字可读，最低 100", MIN_TEXT, 120),
        "spacing": integer("模块内外间距百分比，默认 100", 75, 130),
        "corners": integer("组件圆角百分比，0 为直角，默认 100", 0, 150),
        "width": integer("详情与对话阅读列的最大宽度，0 表示自动，其余只接受 420 到 1200", 0, 1200),
        "motion": { "type":"boolean", "description":"保留过渡动效，仍尊重系统偏好" },
        "timeline": choice("事项页面时间轴相对列表的位置，或隐藏", &TIMELINES),
    });
    if desktop {
        fields["panes"] = choice("列表与详情的相对方向，可上下分栏或交换左右", &PANES);
        fields["listShare"] = integer("事项列表占分栏总空间的初始百分比，默认 25", 18, 50);
        fields["dock"] = choice("悬浮底栏的水平对齐", &DOCKS);
    }
    object(fields)
}

pub fn context(dir: &Path, system_dark: bool) -> Value {
    let theme = Theme::read(dir, system_dark);
    theme.style.context(theme.mode.palette(system_dark), true)
}

fn contains_any(text: &str, terms: &[&str]) -> bool {
    terms.iter().any(|term| text.contains(term))
}

const BREAKS: [char; 9] = ['。', '！', '？', '\n', '\r', '，', ',', '；', ';'];
const HIDE: [&str; 6] = ["隐藏", "收起", "去掉", "移除", "关掉", "关闭"];

fn negated(clause: &str) -> bool {
    // A polite "能不能" asks for an action, while "不能" alone prohibits it.
    contains_any(
        clause,
        &[
            "不要", "不用", "不想", "不需", "别把", "别改", "别换", "别调", "别再", "无需", "禁止",
            "请勿", "不许", "暂不", "不必", "先不",
        ],
    ) || clause.split("能不能").any(|part| part.contains("不能"))
        || HIDE.iter().any(|verb| {
            clause
                .match_indices(verb)
                .any(|(at, _)| clause[..at].trim_end().ends_with(['不', '别']))
        })
}

/// Inspect only the single user-authored instruction. A pasted conversation,
/// a read-only question and an ordinary intake request grant no permission.
pub fn requested(text: &str) -> bool {
    const SUBJECTS: &[&str] = &[
        "界面",
        "外观",
        "配色",
        "主题",
        "色系",
        "底色",
        "背景色",
        "主色",
        "辅色",
        "布局",
        "时间轴",
        "字号",
        "圆角",
        "底栏",
        "间距",
        "动效",
        "阅读列宽",
        "列表占比",
        "分栏",
    ];
    const COMMANDS: &[&str] = &[
        "把",
        "将",
        "请",
        "帮我",
        "能不能",
        "能否",
        "我想",
        "我希望",
        "试试",
        "改",
        "换",
        "调",
        "设为",
        "使用",
        "切换",
        "放到",
        "挪到",
        "移到",
        "靠左",
        "靠右",
        "放大",
        "增大",
        "关闭动效",
        "减少动效",
        "开启动效",
    ];
    const READ_ONLY: &[&str] = &[
        "不要操作",
        "只查看",
        "请查",
        "请解释",
        "我想知道",
        "我想了解",
        "怎么",
        "如何",
        "是什么",
    ];
    text.encode_utf16().take(251).count() <= 250
        && !text.contains(['\n', '\r', '\u{2028}', '\u{2029}'])
        && contains_any(text, SUBJECTS)
        && !contains_any(text, READ_ONLY)
        && !text.split(BREAKS).any(|clause| {
            negated(clause)
                && (contains_any(clause, &["改", "换", "调", "设为", "使用"])
                    || contains_any(clause, &HIDE))
        })
        && !(text.contains("时间轴")
            && contains_any(text, &["作业", "事项", "课程", "讲座"])
            && contains_any(text, &["放上", "添加到", "放进", "汇入", "加到", "录入"]))
        && (contains_any(text, COMMANDS) || requests_hidden_timeline(text))
}

pub fn requests_hidden_timeline(text: &str) -> bool {
    text.split(BREAKS).any(|clause| {
        if negated(clause) {
            return false;
        }
        clause.match_indices("时间轴").any(|(at, noun)| {
            let (prefix, suffix) = (&clause[..at], &clause[at + noun.len()..]);
            HIDE.iter().any(|verb| {
                prefix
                    .rsplit_once(verb)
                    .is_some_and(|(_, gap)| gap.chars().count() <= 6)
                    || suffix
                        .split_once(verb)
                        .is_some_and(|(gap, _)| gap.chars().count() <= 6)
            })
        })
    })
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Change {
    before: InterfaceStyle,
    pub after: InterfaceStyle,
    pub notes: Vec<String>,
    base: Palette,
    mode: DesktopAppearance,
    // Recheck the same validated inputs on approval, without retaining the
    // user's message or trusting a mutable display copy of the preview.
    args: Value,
}

pub fn propose(
    dir: &Path,
    system_dark: bool,
    args: &Value,
    instruction: &str,
) -> Result<Change, String> {
    if !requested(instruction) {
        return Err("请由用户明确要求调整界面或外观。".into());
    }
    if args.as_object().is_some_and(|fields| fields.is_empty()) {
        return Err("外观方案没有包含调整。".into());
    }
    if args
        .get("text")
        .and_then(Value::as_f64)
        .is_some_and(|size| size < f64::from(MIN_TEXT))
    {
        return Err("字号不能低于 100%，辅助文字需要保持至少 12 号。".into());
    }
    let Theme {
        style: before,
        mode,
        ..
    } = Theme::try_read(dir, system_dark)?;
    let base = mode.palette(system_dark);
    let after = before.overlay(args, base, true)?;
    let mut notes = Vec::new();
    if after.timeline == "hidden"
        && before.timeline != "hidden"
        && !requests_hidden_timeline(instruction)
    {
        return Err("隐藏时间轴会隐藏最近截止的提示。如确需隐藏，请在要求中明确说明。".into());
    }
    if before == after {
        return Err("外观和当前设置相同。".into());
    }
    ensure_readable(after.palette(base))?;
    if args.get("colors").is_some() {
        notes.push("文字颜色会按对比度自动校正，保持正文和辅助文字可读。".into());
    }
    if args.get("text").is_none() && before.text < MIN_TEXT {
        notes.push("保留现有字号设置，不会自动改写。".into());
    }
    Ok(Change {
        before,
        after,
        notes,
        base,
        mode,
        args: args.clone(),
    })
}

impl Change {
    pub fn before(&self) -> &InterfaceStyle {
        &self.before
    }

    pub fn palette(&self) -> Palette {
        self.after.palette(self.base)
    }

    pub fn preview(&self) -> String {
        let (old, new) = (&self.before, &self.after);
        let mut lines = Vec::new();
        if old.colors != new.colors {
            lines.push(match new.colors {
                Some(colors) => format!("底色、主色、辅色 · {}", colors.values().join(" / ")),
                None => "配色 · 跟随设置".into(),
            });
        }
        for (role, before, after) in [
            ("字号", old.text, new.text),
            ("间距", old.spacing, new.spacing),
            ("圆角", old.corners, new.corners),
        ] {
            if before != after {
                lines.push(format!("{role} · {after}%"));
            }
        }
        if old.width != new.width {
            let width = if new.width == 0 {
                "自动".into()
            } else {
                new.width.to_string()
            };
            lines.push(format!("阅读列宽 · {width}"));
        }
        if old.motion != new.motion {
            lines.push(format!(
                "过渡动效 · {}",
                if new.motion { "跟随系统" } else { "减少" }
            ));
        }
        if old.timeline != new.timeline {
            let label = match new.timeline.as_str() {
                "below" => "列表下方",
                "hidden" => "隐藏",
                _ => "列表上方",
            };
            lines.push(format!("时间轴 · {label}"));
        }
        if old.panes != new.panes {
            let label = match new.panes.as_str() {
                "list-right" => "详情在左，列表在右",
                "list-top" => "列表在上，详情在下",
                "list-bottom" => "详情在上，列表在下",
                _ => "列表在左，详情在右",
            };
            lines.push(format!("事项布局 · {label}"));
        }
        if old.list_share != new.list_share {
            lines.push(format!("列表初始占比 · {}%", new.list_share));
        }
        if old.dock != new.dock {
            let label = match new.dock.as_str() {
                "left" => "靠左",
                "right" => "靠右",
                _ => "居中",
            };
            lines.push(format!("悬浮底栏 · {label}"));
        }
        lines.extend(self.notes.iter().map(|n| format!("说明 · {n}")));
        lines.join("\n")
    }

    /// Call only after the user explicitly approves this pending preview.
    pub fn approve(&self, dir: &Path, system_dark: bool) -> Result<(), String> {
        let current = Theme::try_read(dir, system_dark)?;
        if current.style != self.before
            || current.mode != self.mode
            || current.mode.palette(system_dark) != self.base
            || self.before.overlay(&self.args, self.base, true)? != self.after
        {
            return Err("外观设置已变化，未覆盖现有设置。请重新发送要求以生成新预览。".into());
        }
        ensure_readable(self.palette())?;
        self.after.save(dir)
    }
}
