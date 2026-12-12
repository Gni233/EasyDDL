use crate::DeadlineStatus;

/// All roles are opaque sRGB in 0xRRGGBB order. The Windows host converts
/// to COLORREF, D2D or the corresponding native brush at the drawing boundary.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Palette {
    pub paper: u32,
    pub surface: u32,
    pub rail: u32,
    pub panel: u32,
    pub selected: u32,
    pub edge: u32,
    pub axis: u32,
    pub past: u32,
    pub past_text: u32,
    pub ink: u32,
    pub body: u32,
    pub muted: u32,
    pub accent: u32,
    pub accent_text: u32,
    pub on_accent: u32,
    pub ochre: u32,
    pub green: u32,
    pub teal: u32,
    pub mauve: u32,
    pub urgent_surface: u32,
    pub urgent_text: u32,
    pub urgent_mark: u32,
    pub future_mark: u32,
    pub future_outline: u32,
    pub completed_mark: u32,
    pub undated_mark: u32,
}

pub const LIGHT: Palette = Palette {
    paper: 0xf7f7f7,
    surface: 0xffffff,
    rail: 0xf1f1f1,
    panel: 0xededed,
    selected: 0xeaeaea,
    edge: 0xdedede,
    axis: 0x858585,
    past: 0xa3a3a3,
    past_text: 0x626262,
    ink: 0x181818,
    body: 0x383838,
    muted: 0x626262,
    accent: 0x222222,
    accent_text: 0x1e4fd3,
    on_accent: 0xffffff,
    ochre: 0x86580f,
    green: 0x1f6949,
    teal: 0x216879,
    mauve: 0x6f4e94,
    urgent_surface: 0xfbedea,
    urgent_text: 0xae2925,
    urgent_mark: 0xdf3c36,
    future_mark: 0xffc32b,
    future_outline: 0x806500,
    completed_mark: 0x158052,
    undated_mark: 0x3f6df4,
};

pub const DARK: Palette = Palette {
    paper: 0x111111,
    surface: 0x1c1c1c,
    rail: 0x242424,
    panel: 0x2b2b2b,
    selected: 0x333333,
    edge: 0x3d3d3d,
    axis: 0x757575,
    past: 0x707070,
    past_text: 0xaaaaaa,
    ink: 0xf2f2f2,
    body: 0xcccccc,
    muted: 0xa3a3a3,
    accent: 0xededed,
    accent_text: 0xaac4ff,
    on_accent: 0x171717,
    ochre: 0xf2c75c,
    green: 0x79d6a2,
    teal: 0x81cddc,
    mauve: 0xd0adee,
    urgent_surface: 0x392523,
    urgent_text: 0xffaaa4,
    urgent_mark: 0xff6b62,
    future_mark: 0xffd253,
    future_outline: 0,
    completed_mark: 0x3ee298,
    undated_mark: 0x70a5fe,
};

// Old installations may still have "lime" in appearance.preference.
pub(crate) const LEGACY_LIME: Palette = Palette {
    paper: 0xf7f8ef,
    surface: 0xfffffa,
    rail: 0xeff2de,
    panel: 0xe8edcf,
    selected: 0xe3e9c7,
    edge: 0xd6ddb5,
    axis: 0x778151,
    past: 0x9a9f8e,
    past_text: 0x5e6254,
    ink: 0x242c16,
    body: 0x424b2d,
    muted: 0x5a633f,
    accent: 0x3e5523,
    accent_text: 0x213e0c,
    on_accent: 0xfcfff5,
    ..LIGHT
};

impl Default for Palette {
    fn default() -> Self {
        LIGHT
    }
}

impl Palette {
    pub fn dark(&self) -> bool {
        foreground(self.paper) == 0xffffff
    }

    pub fn card_divider(&self) -> u32 {
        blend(self.surface, self.edge, 0.5)
    }

    pub fn kind_text(&self, kind: &str) -> u32 {
        match kind {
            "HOMEWORK" => self.accent_text,
            "EVENT" => self.ochre,
            "REFERENCE" => self.teal,
            _ => self.mauve,
        }
    }

    /// Historical includes completed work and closed source items. Only open
    /// overdue items should get the urgent color after their deadline.
    pub fn deadline_mark(&self, status: DeadlineStatus, historical: bool) -> u32 {
        use DeadlineStatus::*;
        match status {
            Past if historical => self.past_text,
            Past | Urgent => self.urgent_mark,
            Future => self.future_mark,
            Completed => self.completed_mark,
            Undated => self.undated_mark,
        }
    }

    pub fn deadline_text(&self, status: DeadlineStatus, historical: bool) -> u32 {
        use DeadlineStatus::*;
        match status {
            Past if historical => self.past_text,
            Past | Urgent => self.urgent_text,
            Future => self.ochre,
            Completed => self.green,
            Undated => self.muted,
        }
    }

    pub fn deadline_mark_outline(&self, status: DeadlineStatus) -> Option<u32> {
        (status == DeadlineStatus::Future && self.future_outline != 0)
            .then_some(self.future_outline)
    }

    fn surfaces(&self) -> [u32; 5] {
        [
            self.paper,
            self.surface,
            self.rail,
            self.panel,
            self.selected,
        ]
    }
}

/// The only colors exposed to custom settings and agent proposals.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct CustomAppearance {
    pub paper: u32,
    pub primary: u32,
    pub secondary: u32,
}

impl From<Palette> for CustomAppearance {
    fn from(p: Palette) -> Self {
        Self {
            paper: p.paper,
            primary: p.accent,
            secondary: p.selected,
        }
    }
}

impl CustomAppearance {
    pub const LABELS: [&'static str; 3] = ["底色", "主色", "辅色"];

    pub fn parse(paper: &str, primary: &str, secondary: &str) -> Result<Self, String> {
        Ok(Self {
            paper: parse_color(paper)?,
            primary: parse_color(primary)?,
            secondary: parse_color(secondary)?,
        })
    }

    pub fn values(self) -> [String; 3] {
        [hex(self.paper), hex(self.primary), hex(self.secondary)]
    }

    pub fn dark(self) -> bool {
        foreground(self.paper) == 0xffffff
    }

    pub fn palette(self) -> Palette {
        let dark = self.dark();
        let base = if dark { DARK } else { LIGHT };
        let ink = foreground(self.paper);
        let paper = self.paper;
        // Keep all reading surfaces on the same side of the contrast threshold.
        let surface = |color, mix| {
            let start = blend(paper, color, mix);
            tune(start, paper, |candidate| contrast(candidate, ink) >= 4.5)
        };
        let surface_white = surface(0xffffff, if dark { 0.055 } else { 0.34 });
        let rail = surface(self.secondary, 0.10);
        let panel = surface(self.secondary, 0.16);
        let selected = surface(self.secondary, 0.24);
        let surfaces = [paper, surface_white, rail, panel, selected];
        let text = |color| text_on(color, ink, &surfaces, 4.5);
        let mark = |color| text_on(color, ink, &surfaces, 3.0);
        let muted = text(blend(ink, paper, 0.34));
        let deadline_surfaces = [
            paper,
            surface_white,
            rail,
            panel,
            selected,
            base.urgent_surface,
        ];
        Palette {
            paper,
            surface: surface_white,
            rail,
            panel,
            selected,
            edge: blend(paper, ink, 0.18),
            axis: blend(paper, ink, 0.46),
            past: base.past,
            past_text: muted,
            ink,
            body: text(blend(ink, paper, 0.13)),
            muted,
            accent: self.primary,
            accent_text: text(self.primary),
            on_accent: foreground(self.primary),
            ochre: text(base.ochre),
            green: text(base.green),
            teal: text(base.teal),
            mauve: text(base.mauve),
            urgent_surface: base.urgent_surface,
            urgent_text: text_on(base.urgent_text, ink, &deadline_surfaces, 4.5),
            urgent_mark: text_on(base.urgent_mark, ink, &deadline_surfaces, 3.0),
            future_mark: base.future_mark,
            future_outline: if surfaces
                .iter()
                .all(|&bg| contrast(base.future_mark, bg) >= 3.0)
            {
                0
            } else {
                mark(LIGHT.future_outline)
            },
            completed_mark: mark(base.completed_mark),
            undated_mark: mark(base.undated_mark),
        }
    }
}

pub fn hex(color: u32) -> String {
    format!("#{:06X}", color & 0xffffff)
}

fn parse_color(input: &str) -> Result<u32, String> {
    const INVALID: &str = "颜色请填写 #RRGGBB 或 #RGB。";
    let digits = input.trim().strip_prefix('#').ok_or(INVALID)?;
    if !matches!(digits.len(), 3 | 6) || !digits.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(INVALID.into());
    }
    let value = u32::from_str_radix(digits, 16).map_err(|_| INVALID)?;
    Ok(if digits.len() == 3 {
        (((value & 0xf00) << 8) | ((value & 0x0f0) << 4) | (value & 0x00f)) * 17
    } else {
        value
    })
}

fn tune(start: u32, anchor: u32, passes: impl Fn(u32) -> bool) -> u32 {
    (0..10)
        .map(|step| blend(start, anchor, f64::from(step) / 10.0))
        .find(|&candidate| passes(candidate))
        .unwrap_or(anchor)
}

fn text_on(start: u32, ink: u32, surfaces: &[u32], ratio: f64) -> u32 {
    tune(start, ink, |c| {
        surfaces.iter().all(|&bg| contrast(c, bg) >= ratio)
    })
}

fn foreground(color: u32) -> u32 {
    if contrast(color, 0) >= contrast(color, 0xffffff) {
        0
    } else {
        0xffffff
    }
}

pub fn blend(first: u32, second: u32, mix: f64) -> u32 {
    let mix = mix.clamp(0.0, 1.0);
    let channel = |shift: u32| {
        let a = f64::from((first >> shift) & 255);
        let b = f64::from((second >> shift) & 255);
        (a + (b - a) * mix).round() as u32
    };
    (channel(16) << 16) | (channel(8) << 8) | channel(0)
}

pub fn contrast(first: u32, second: u32) -> f64 {
    let a = luminance(first) + 0.05;
    let b = luminance(second) + 0.05;
    a.max(b) / a.min(b)
}

fn luminance(color: u32) -> f64 {
    let linear = |channel: u32| {
        let c = f64::from(channel & 255) / 255.0;
        if c <= 0.04045 {
            c / 12.92
        } else {
            ((c + 0.055) / 1.055).powf(2.4)
        }
    };
    0.2126 * linear(color >> 16) + 0.7152 * linear(color >> 8) + 0.0722 * linear(color)
}

/// A second check at the preview and persistence boundaries, independent of
/// custom color generation. Text needs 4.5:1, focus and visible marks 3:1.
pub fn ensure_readable(palette: Palette) -> Result<(), String> {
    let p = palette;
    if greenish(p.urgent_text) || greenish(p.urgent_mark) {
        return Err("紧急截止不能使用完成状态的绿色语义。".into());
    }
    for surface in p.surfaces() {
        for (fg, role) in [
            (p.ink, "标题"),
            (p.body, "正文"),
            (p.muted, "辅助文字"),
            (p.urgent_text, "紧急截止"),
            (p.ochre, "未来截止"),
            (p.green, "已完成"),
            (p.past_text, "历史事项"),
            (p.teal, "参考资料"),
            (p.mauve, "其他事项"),
        ] {
            readable(fg, surface, 4.5, role)?;
        }
        readable(p.accent_text, surface, 3.0, "焦点提示")?;
        let future = p
            .deadline_mark_outline(DeadlineStatus::Future)
            .unwrap_or(p.future_mark);
        for mark in [p.urgent_mark, future, p.completed_mark, p.undated_mark] {
            readable(mark, surface, 3.0, "截止标记")?;
        }
    }
    readable(p.urgent_text, p.urgent_surface, 4.5, "紧急截止")?;
    readable(p.on_accent, p.accent, 4.5, "主操作")
}

fn greenish(color: u32) -> bool {
    let (r, g, b) = (color >> 16 & 255, color >> 8 & 255, color & 255);
    g > r + 16 && g > b + 8
}

fn readable(fg: u32, bg: u32, ratio: f64, role: &str) -> Result<(), String> {
    if contrast(fg, bg) < ratio {
        return Err(format!("{role}对比度不足，无法生成可读的外观。"));
    }
    Ok(())
}
