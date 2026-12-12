use crate::{
    ensure_readable, palette::LEGACY_LIME, CustomAppearance, InterfaceStyle, Palette, DARK, LIGHT,
};
use easyddl_store::atomic_write;
use std::{
    fs::{self, File},
    io::{ErrorKind, Read},
    path::Path,
};

const MODE: &str = "appearance.preference";
const STYLE: &str = "interface-style.json";
const LEGACY: &str = "appearance-colors.txt";

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum DesktopAppearance {
    #[default]
    System,
    Light,
    Dark,
    /// A previous version saved a fourth value. Keep the user's preference on
    /// upgrade without adding it to the three selectable modes.
    LegacyLime,
}

impl DesktopAppearance {
    pub const CHOICES: [Self; 3] = [Self::System, Self::Light, Self::Dark];

    pub fn label(self) -> &'static str {
        match self {
            Self::System => "跟随系统",
            Self::Light => "浅色",
            Self::Dark => "深色",
            Self::LegacyLime => "自定义配色",
        }
    }

    pub fn palette(self, system_dark: bool) -> Palette {
        match self {
            Self::System if system_dark => DARK,
            Self::Dark => DARK,
            Self::System | Self::Light => LIGHT,
            Self::LegacyLime => LEGACY_LIME,
        }
    }

    pub fn read(dir: &Path) -> Self {
        Self::try_read(dir).unwrap_or_default()
    }

    fn try_read(dir: &Path) -> Result<Self, String> {
        let Some(mode) = optional_text(&dir.join(MODE))? else {
            return Ok(Self::System);
        };
        match mode.trim().to_ascii_lowercase().as_str() {
            "system" => Ok(Self::System),
            "light" => Ok(Self::Light),
            "dark" => Ok(Self::Dark),
            "lime" => Ok(Self::LegacyLime),
            _ => Err("无法识别已保存的外观模式。".into()),
        }
    }

    /// Changing mode replaces the palette while keeping the user's layout.
    pub fn save(self, dir: &Path) -> Result<(), String> {
        self.save_with(dir, InterfaceStyle::try_read(dir)?.with_colors(None))
    }

    fn save_with(self, dir: &Path, style: InterfaceStyle) -> Result<(), String> {
        let value = match self {
            Self::System => "system",
            Self::Light => "light",
            Self::Dark => "dark",
            Self::LegacyLime => return Err("请使用自定义配色保存此方案。".into()),
        };
        let path = dir.join(MODE);
        // Keep the original bytes for rollback. An explicit reset must also
        // work when the old mode was not valid UTF-8.
        let previous = optional_bytes(&path)?;
        if previous.as_deref() == Some(value.as_bytes()) {
            return style.save(dir);
        }
        // Both Java-compatible files must be updated together. If saving the
        // style fails, restore the old mode before reporting the failure.
        atomic_write(&path, value.as_bytes())?;
        if let Err(error) = style.save(dir) {
            let restored = match previous {
                Some(original) => atomic_write(&path, &original).is_ok(),
                None => fs::remove_file(&path).is_ok(),
            };
            if !restored {
                return Err("未能保存外观，也未能恢复配色模式。请检查外观设置。".into());
            }
            return Err(error);
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Theme {
    pub mode: DesktopAppearance,
    pub style: InterfaceStyle,
    pub palette: Palette,
}

impl Theme {
    /// Startup tolerates a damaged optional preference without changing it.
    pub fn read(dir: &Path, system_dark: bool) -> Self {
        Self::new(
            DesktopAppearance::read(dir),
            InterfaceStyle::read(dir),
            system_dark,
        )
    }

    /// Strict reads before a mutation prevent a temporarily unreadable file
    /// from being silently replaced with defaults.
    pub fn try_read(dir: &Path, system_dark: bool) -> Result<Self, String> {
        Ok(Self::new(
            DesktopAppearance::try_read(dir)?,
            InterfaceStyle::try_read(dir)?,
            system_dark,
        ))
    }

    fn new(mode: DesktopAppearance, style: InterfaceStyle, system_dark: bool) -> Self {
        let palette = style.palette(mode.palette(system_dark));
        Self {
            mode,
            style,
            palette,
        }
    }

    pub fn colors(&self) -> CustomAppearance {
        // Preserve the actual secondary input, not the derived selected surface.
        self.style.colors.unwrap_or_else(|| self.palette.into())
    }

    pub fn customized(&self) -> bool {
        self.mode == DesktopAppearance::LegacyLime || self.style != InterfaceStyle::default()
    }

    pub fn reset(dir: &Path) -> Result<(), String> {
        DesktopAppearance::System.save_with(dir, InterfaceStyle::default())
    }
}

impl InterfaceStyle {
    pub fn read(dir: &Path) -> Self {
        Self::try_read(dir)
            .unwrap_or_else(|_| Self::default().with_colors(legacy_colors(dir).ok().flatten()))
    }

    pub fn try_read(dir: &Path) -> Result<Self, String> {
        let Some(text) = optional_text(&dir.join(STYLE))? else {
            return Ok(Self::default().with_colors(legacy_colors(dir)?));
        };
        let doc = serde_json::from_str(&text).map_err(|_| "无法读取已保存的界面样式。")?;
        Self::default().overlay(&doc, LIGHT, true)
    }

    pub fn save(&self, dir: &Path) -> Result<(), String> {
        let doc = self.document(true);
        if Self::default().overlay(&doc, LIGHT, true)? != *self {
            return Err("请检查外观方案中的颜色值。".into());
        }
        ensure_readable(self.palette(LIGHT))?;
        atomic_write(&dir.join(STYLE), doc.to_string().as_bytes())
    }
}

impl CustomAppearance {
    pub fn save(self, dir: &Path) -> Result<(), String> {
        InterfaceStyle::try_read(dir)?
            .with_colors(Some(self))
            .save(dir)
    }
}

fn legacy_colors(dir: &Path) -> Result<Option<CustomAppearance>, String> {
    let Some(text) = optional_text(&dir.join(LEGACY))? else {
        return Ok(None);
    };
    let mut lines = text.lines();
    match (lines.next(), lines.next(), lines.next(), lines.next()) {
        (Some(paper), Some(primary), Some(secondary), None) => {
            CustomAppearance::parse(paper, primary, secondary).map(Some)
        }
        _ => Err("无法读取旧版配色设置。".into()),
    }
}

/// Small, local UTF-8 preferences. Their wire formats are plain text or JSON,
/// separate from the Java Properties files used for inbox and account state.
pub(crate) fn optional_text(path: &Path) -> Result<Option<String>, String> {
    optional_bytes(path)?
        .map(String::from_utf8)
        .transpose()
        .map_err(|_| "本机偏好设置的文字编码无效。".into())
}

fn optional_bytes(path: &Path) -> Result<Option<Vec<u8>>, String> {
    const MAX: u64 = 64 * 1024;
    const UNAVAILABLE: &str = "无法读取本机偏好设置。";
    match fs::symlink_metadata(path) {
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(None),
        Ok(metadata) if metadata.is_file() && metadata.len() <= MAX => {}
        _ => return Err(UNAVAILABLE.into()),
    }
    let mut value = Vec::new();
    File::open(path)
        .and_then(|file| file.take(MAX + 1).read_to_end(&mut value))
        .map_err(|_| UNAVAILABLE)?;
    if value.len() as u64 > MAX {
        return Err(UNAVAILABLE.into());
    }
    Ok(Some(value))
}
