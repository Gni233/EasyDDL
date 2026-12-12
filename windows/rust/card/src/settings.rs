use crate::placement::Anchor;
use easyddl_store::{read_properties, write_properties, Fields};
use std::path::Path;

pub(crate) const FILE: &str = "desktop-deadlines.properties";

#[derive(Clone, Debug, Default, PartialEq)]
pub(crate) struct Settings {
    pub enabled: bool,
    pub pin: bool,
    pub recommended: bool,
    pub dismissed: bool,
    pub anchor: Option<Anchor>,
    extra: Fields,
}

impl Settings {
    pub fn read(path: &Path) -> Result<Self, String> {
        let mut fields = read_properties(path).map_err(|_| "无法读取桌面卡片设置")?;
        let mut take = |key: &str| fields.remove(key).unwrap_or_default();
        let enabled = take("enabled").eq_ignore_ascii_case("true");
        let pin = take("pin").eq_ignore_ascii_case("true");
        let recommended = take("recommended").eq_ignore_ascii_case("true");
        let dismissed = take("dismissed").eq_ignore_ascii_case("true");
        let screen = take("screen");
        let device = take("screenDevice");
        let ratio = |value: String| {
            value
                .trim()
                .parse::<f64>()
                .ok()
                .filter(|v| (0.0..=1.0).contains(v))
        };
        let anchor = match (ratio(take("x")), ratio(take("y"))) {
            (Some(x), Some(y)) if !screen.trim().is_empty() => Some(Anchor {
                screen,
                device,
                x,
                y,
            }),
            _ => None,
        };
        Ok(Self {
            enabled,
            pin,
            recommended,
            dismissed,
            anchor,
            extra: fields,
        })
    }

    pub fn save(&self, path: &Path) -> Result<(), String> {
        let mut fields = self.extra.clone();
        for (key, value) in [
            ("enabled", self.enabled),
            ("pin", self.pin),
            ("recommended", self.recommended),
            ("dismissed", self.dismissed),
        ] {
            fields.insert(key.to_owned(), value.to_string());
        }
        if let Some(anchor) = &self.anchor {
            fields.insert("screen".into(), anchor.screen.clone());
            if !anchor.device.is_empty() {
                fields.insert("screenDevice".into(), anchor.device.clone());
            }
            fields.insert("x".into(), anchor.x.to_string());
            fields.insert("y".into(), anchor.y.to_string());
        }
        write_properties(path, &fields).map_err(|_| "无法保存桌面卡片设置".into())
    }

    pub fn recommendation_due(&self) -> bool {
        !self.enabled && !self.recommended && !self.dismissed
    }
}
