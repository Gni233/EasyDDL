use crate::{CustomAppearance, Palette};
use serde_json::{json, Map, Value};

pub const MIN_TEXT: i32 = 100;
pub(crate) const TIMELINES: [&str; 3] = ["above", "below", "hidden"];
pub(crate) const PANES: [&str; 4] = ["list-left", "list-right", "list-top", "list-bottom"];
pub(crate) const DOCKS: [&str; 3] = ["left", "center", "right"];

/// This document intentionally has no arbitrary CSS, commands, data references
/// or action labels. Desktop-only fields are omitted from mobile contexts.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct InterfaceStyle {
    pub colors: Option<CustomAppearance>,
    pub text: i32,
    pub spacing: i32,
    pub corners: i32,
    pub width: i32,
    pub motion: bool,
    pub timeline: String,
    pub panes: String,
    pub list_share: i32,
    pub dock: String,
}

impl Default for InterfaceStyle {
    fn default() -> Self {
        Self {
            colors: None,
            text: 100,
            spacing: 100,
            corners: 100,
            width: 0,
            motion: true,
            timeline: "above".into(),
            panes: "list-left".into(),
            list_share: 25,
            dock: "center".into(),
        }
    }
}

/// Normalized bounds in the proposed interface thumbnail.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Block {
    pub role: &'static str,
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
}

impl InterfaceStyle {
    pub fn font(&self, size: f32) -> f32 {
        size * self.text as f32 / 100.0
    }

    pub fn gap(&self, size: i32) -> i32 {
        (f64::from(size) * f64::from(self.spacing) / 100.0).round() as i32
    }

    pub fn radius(&self, size: f32) -> f32 {
        size * self.corners as f32 / 100.0
    }

    pub fn reading_width(&self, fallback: i32) -> i32 {
        if self.width == 0 {
            fallback
        } else {
            self.width
        }
    }

    pub fn stacked(&self) -> bool {
        matches!(self.panes.as_str(), "list-top" | "list-bottom")
    }

    pub fn list_first(&self) -> bool {
        matches!(self.panes.as_str(), "list-top" | "list-left")
    }

    pub fn palette(&self, fallback: Palette) -> Palette {
        self.colors.map_or(fallback, CustomAppearance::palette)
    }

    pub fn with_colors(mut self, colors: Option<CustomAppearance>) -> Self {
        self.colors = colors;
        self
    }

    pub fn sample(&self, desktop: bool) -> Vec<Block> {
        let mut blocks = Vec::with_capacity(4);
        let above = self.timeline == "above";
        let hidden = self.timeline == "hidden";
        let y = if above { 0.25 } else { 0.07 };
        let height = if hidden { 0.72 } else { 0.54 };
        if !hidden {
            blocks.push(Block {
                role: "时间轴",
                x: 0.04,
                y: if above { 0.07 } else { 0.65 },
                width: 0.92,
                height: 0.14,
            });
        }
        if desktop {
            let stacked = self.stacked();
            let available = if stacked { height } else { 0.92 } - 0.03;
            let list = available * self.list_share as f32 / 100.0;
            let detail = available - list;
            let (list_offset, detail_offset) = if self.list_first() {
                (0.0, list + 0.03)
            } else {
                (detail + 0.03, 0.0)
            };
            let pane = |role, offset, size| {
                if stacked {
                    Block {
                        role,
                        x: 0.04,
                        y: y + offset,
                        width: 0.92,
                        height: size,
                    }
                } else {
                    Block {
                        role,
                        x: 0.04 + offset,
                        y,
                        width: size,
                        height,
                    }
                }
            };
            blocks.push(pane("事项列表", list_offset, list));
            blocks.push(pane("事项详情", detail_offset, detail));
        } else {
            blocks.push(Block {
                role: "事项",
                x: 0.04,
                y,
                width: 0.92,
                height,
            });
        }
        let x = match (desktop, self.dock.as_str()) {
            (true, "left") => 0.04,
            (true, "right") => 0.64,
            _ => 0.34,
        };
        blocks.push(Block {
            role: "导航",
            x,
            y: 0.83,
            width: 0.32,
            height: 0.12,
        });
        blocks
    }

    pub fn context(&self, base: Palette, desktop: bool) -> Value {
        let mut document = self.document(desktop);
        if self.colors.is_none() {
            document["colors"] = color_values(base.into());
        }
        document
    }

    pub(crate) fn document(&self, desktop: bool) -> Value {
        let mut doc = json!({
            "text": self.text, "spacing": self.spacing, "corners": self.corners,
            "width": self.width, "motion": self.motion, "timeline": self.timeline,
        });
        if desktop {
            doc["panes"] = json!(self.panes);
            doc["listShare"] = json!(self.list_share);
            doc["dock"] = json!(self.dock);
        }
        if let Some(colors) = self.colors {
            doc["colors"] = color_values(colors);
        }
        doc
    }

    /// Decode a complete document or overlay a partial change. Old files can
    /// retain a 90–99% font. New proposals apply the stricter lower bound.
    pub(crate) fn overlay(
        &self,
        args: &Value,
        base: Palette,
        desktop: bool,
    ) -> Result<Self, String> {
        let args = args.as_object().ok_or("外观方案需要属性对象。")?;
        check_fields(args, |key| {
            matches!(
                key,
                "colors" | "text" | "spacing" | "corners" | "width" | "motion" | "timeline"
            ) || desktop && matches!(key, "panes" | "listShare" | "dock")
        })?;
        let colors = if let Some(change) = args.get("colors") {
            let change = change.as_object().ok_or("配色需要属性对象。")?;
            check_fields(change, |key| {
                matches!(key, "paper" | "primary" | "secondary")
            })?;
            if change.is_empty() {
                return Err("请提供至少一个配色值。".into());
            }
            let [paper, primary, secondary] = self.colors.unwrap_or_else(|| base.into()).values();
            Some(CustomAppearance::parse(
                string(change, "paper", &paper)?,
                string(change, "primary", &primary)?,
                string(change, "secondary", &secondary)?,
            )?)
        } else {
            self.colors
        };
        let width = integer(args, "width", self.width, 0, 1200)?;
        if width != 0 && width < 420 {
            return Err("阅读列宽应为自动或 420–1200。".into());
        }
        let motion = match args.get("motion") {
            Some(Value::Bool(value)) => *value,
            Some(_) => return Err("motion 需要布尔值。".into()),
            None => self.motion,
        };
        Ok(Self {
            colors,
            text: integer(args, "text", self.text, 90, 120)?,
            spacing: integer(args, "spacing", self.spacing, 75, 130)?,
            corners: integer(args, "corners", self.corners, 0, 150)?,
            width,
            motion,
            timeline: choice(args, "timeline", &self.timeline, &TIMELINES)?,
            panes: choice(args, "panes", &self.panes, &PANES)?,
            list_share: integer(args, "listShare", self.list_share, 18, 50)?,
            dock: choice(args, "dock", &self.dock, &DOCKS)?,
        })
    }
}

fn color_values(colors: CustomAppearance) -> Value {
    let [paper, primary, secondary] = colors.values();
    json!({ "paper": paper, "primary": primary, "secondary": secondary })
}

type Fields = Map<String, Value>;

fn string<'a>(args: &'a Fields, name: &str, fallback: &'a str) -> Result<&'a str, String> {
    match args.get(name) {
        Some(Value::String(value)) => Ok(value),
        Some(_) => Err(format!("{name} 需要文字值。")),
        None => Ok(fallback),
    }
}

fn choice(args: &Fields, name: &str, fallback: &str, choices: &[&str]) -> Result<String, String> {
    let value = string(args, name, fallback)?;
    if choices.contains(&value) {
        Ok(value.to_owned())
    } else {
        Err(format!("{name} 值不受支持。"))
    }
}

fn integer(args: &Fields, name: &str, fallback: i32, min: i32, max: i32) -> Result<i32, String> {
    let Some(value) = args.get(name) else {
        return Ok(fallback);
    };
    value
        .as_f64()
        .filter(|&v| v.fract() == 0.0 && v >= f64::from(min) && v <= f64::from(max))
        .map(|v| v as i32)
        .ok_or_else(|| format!("{name} 需要 {min}–{max} 内的整数。"))
}

fn check_fields(args: &Fields, allowed: impl Fn(&str) -> bool) -> Result<(), String> {
    for key in args.keys() {
        if allowed(key) {
            continue;
        }
        let canonical = key.replace(['_', '-'], "").to_ascii_lowercase();
        let refusal = match canonical.as_str() {
            "source" | "sources" | "hidesource" | "hidesources" | "provenance" | "origin" => {
                "外观提案不能隐藏或改写来源。"
            }
            "primaryaction" | "action" | "actions" => "外观提案不能改写主操作。",
            "status" | "statuslabel" | "labels" | "copy" | "wording" | "texts" => {
                "外观提案不能改写主操作或状态文案。"
            }
            "priority" | "nearest" | "nearestpriority" | "hidenearest" | "deadlinepriority" => {
                "外观提案不能降低最近截止的优先级。"
            }
            "remove" | "delete" | "features" | "hiddenfeatures" => "外观调整不能删除功能。",
            "urgent" | "urgenttext" | "urgentcolor" | "statuscolors" | "semanticcolors" => {
                "外观提案不能改写紧急或完成等状态语义色。"
            }
            "touch" | "touchtarget" | "touchtargets" | "mintouch" | "minimumtouch"
            | "touchsize" | "controlsize" => "外观提案不能低于 48dp 触控底线。",
            _ => return Err("无法识别外观属性，请检查外观方案。".into()),
        };
        return Err(refusal.into());
    }
    Ok(())
}
