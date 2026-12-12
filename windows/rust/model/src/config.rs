use crate::DesktopModel;
use easyddl_domain::Fields;
use easyddl_store::{atomic_write, read_properties, write_properties};
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
    sync::Mutex,
};
use url::Url;
use zeroize::Zeroizing;

pub const DEFAULT_MODEL: &str = "cn:deepseek-v4.1-flash";
pub(crate) const KEY_ERROR: &str = "无法读取本机保存的 API Key，请在模型配置中重新输入。";
const SAVE_ERROR: &str = "无法保存模型设置，请检查目录权限和可用空间。";
const INVALID: &str = "请输入有效的模型接口地址。";
const POLICY: &str = "本机可用 HTTP，其它地址须使用 HTTPS。地址不要包含凭据或查询参数。";
const COMPLETIONS: &str = "/chat/completions";
const SETTINGS: &str = "model.properties";
static SETTINGS_GUARD: Mutex<()> = Mutex::new(());

/// Credentials are deliberately absent from snapshots used by the UI and harness.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Configuration {
    pub endpoint: String,
    pub model: String,
}

impl Default for Configuration {
    fn default() -> Self {
        Self {
            endpoint: String::new(),
            model: DEFAULT_MODEL.to_owned(),
        }
    }
}

impl Configuration {
    pub fn configured(&self) -> bool {
        !self.endpoint.trim().is_empty() && !self.model.trim().is_empty()
    }

    pub fn matches_address(&self, address: &str) -> bool {
        endpoint(address).is_ok_and(|url| url == self.endpoint)
    }

    pub(crate) fn draft(address: &str, model: &str, key: &str) -> Result<Self, String> {
        let endpoint = endpoint(address)?;
        let model = model.trim();
        if model.is_empty()
            || model.encode_utf16().count() > 160
            || model.chars().any(char::is_control)
        {
            return Err("请输入有效的模型名称。".into());
        }
        validate_key(key)?;
        Ok(Self {
            endpoint,
            model: model.into(),
        })
    }
}

pub(crate) fn validate_key(key: &str) -> Result<(), String> {
    if key.encode_utf16().take(2049).count() > 2048 {
        return Err("API Key 超出可保存长度。".into());
    }
    if key.chars().any(char::is_control) {
        return Err("API Key 格式无效。".into());
    }
    Ok(())
}

pub(crate) fn loopback(host: &str) -> bool {
    host.eq_ignore_ascii_case("localhost") || matches!(host, "127.0.0.1" | "[::1]")
}

/// Keep the exact Java URI spelling for the endpoint fingerprint (including
/// explicit default ports, escaped slashes and host case). Do not let URL
/// canonicalization turn 127.1, numeric hosts or escaped names into loopback.
pub fn endpoint(address: &str) -> Result<String, String> {
    let raw = address.trim();
    let (scheme, rest) = raw.split_once("://").ok_or(INVALID)?;
    let authority = rest.split('/').next().ok_or(INVALID)?;
    if authority.is_empty() || authority.contains(['@', '%']) || raw.contains(['?', '#', '\\']) {
        return Err(POLICY.into());
    }
    if !authority.is_ascii()
        || raw.chars().any(|ch| ch.is_control() || ch.is_whitespace())
        || raw.contains(['<', '>', '"', '^', '`', '{', '}', '|'])
        || raw.split('%').skip(1).any(|part| {
            !part
                .as_bytes()
                .get(..2)
                .is_some_and(|p| p.iter().all(u8::is_ascii_hexdigit))
        })
    {
        return Err(INVALID.into());
    }
    let url = Url::parse(raw).map_err(|_| INVALID)?;
    let host = url.host_str().ok_or(POLICY)?;
    let authority_host = if authority.starts_with('[') {
        let end = authority.find(']').ok_or(INVALID)?;
        &authority[..=end]
    } else {
        authority.split(':').next().ok_or(INVALID)?
    };
    if !url.username().is_empty()
        || url.password().is_some()
        || url.port() == Some(0)
        || authority.ends_with(':')
        || host.contains('_')
        || (!scheme.eq_ignore_ascii_case("https")
            && !(scheme.eq_ignore_ascii_case("http") && loopback(authority_host) && loopback(host)))
    {
        return Err(POLICY.into());
    }
    let base = raw.trim_end_matches('/');
    if base.ends_with(COMPLETIONS) {
        return Ok(base.to_owned());
    }
    let prefix = if rest.trim_end_matches('/') == authority {
        "/v1"
    } else {
        ""
    };
    Ok(format!("{base}{prefix}{COMPLETIONS}"))
}

pub fn models_endpoint(completions: &str) -> Result<String, String> {
    let valid = "请输入有效的 HTTPS 模型地址。";
    if endpoint(completions).as_deref() != Ok(completions) {
        return Err(valid.into());
    }
    Ok(format!(
        "{}/models",
        completions.strip_suffix(COMPLETIONS).ok_or(valid)?
    ))
}

fn remove_optional(path: &Path) -> Result<(), String> {
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(()),
        Err(_) => Err(SAVE_ERROR.into()),
    }
}

impl DesktopModel {
    pub fn configuration(&self) -> Result<Configuration, String> {
        let mut props = read_properties(&self.directory.join(SETTINGS))
            .map_err(|_| "无法读取本机模型配置，请检查模型设置。")?;
        Ok(Configuration {
            endpoint: props.remove("endpoint").unwrap_or_default(),
            model: props
                .remove("model")
                .unwrap_or_else(|| DEFAULT_MODEL.into()),
        })
    }

    pub fn matches_configuration(&self, config: &Configuration) -> bool {
        self.configuration().is_ok_and(|saved| saved == *config)
    }

    pub fn key_file(&self, endpoint: &str) -> PathBuf {
        let digest = Sha256::digest(endpoint.as_bytes());
        self.directory
            .join(format!("model-{}.dpapi", hex::encode(&digest[..16])))
    }

    pub fn has_key(&self, config: &Configuration) -> bool {
        config.configured()
            && endpoint(&config.endpoint).is_ok_and(|target| self.key_file(&target).is_file())
    }

    pub fn configure(
        &self,
        address: &str,
        model: &str,
        key: &str,
        clear_key: bool,
    ) -> Result<(), String> {
        let draft = Configuration::draft(address, model, key)?;
        let _guard = SETTINGS_GUARD.lock().map_err(|_| SAVE_ERROR)?;
        let key_path = self.key_file(&draft.endpoint);
        self.replace_settings(draft, key_path, key, clear_key)
    }

    /// Remove the selected endpoint and its secret as one change. Preserve
    /// usage counters, other endpoints, prompt and tone.
    pub fn clear_configuration(&self) -> Result<(), String> {
        let _guard = SETTINGS_GUARD.lock().map_err(|_| SAVE_ERROR)?;
        let current = self.configuration()?;
        let key_path = self.key_file(&current.endpoint);
        self.replace_settings(Configuration::default(), key_path, "", current.configured())
    }

    fn replace_settings(
        &self,
        draft: Configuration,
        key_path: PathBuf,
        key: &str,
        clear_key: bool,
    ) -> Result<(), String> {
        let change = !key.is_empty() || clear_key;
        // Remember only the encrypted bytes, so a failed settings replacement
        // can restore the prior credential even when it can no longer decrypt.
        let prior = if change {
            match fs::symlink_metadata(&key_path) {
                Ok(meta) if meta.is_file() && meta.len() <= 16_384 => {
                    Some(fs::read(&key_path).map_err(|_| SAVE_ERROR)?)
                }
                Err(e) if e.kind() == ErrorKind::NotFound => None,
                _ => return Err(SAVE_ERROR.into()),
            }
        } else {
            None
        };
        if !key.is_empty() {
            easyddl_osbridge::write_key(&key_path, key)?;
        } else if clear_key {
            remove_optional(&key_path)?;
        }
        let values = Fields::from([
            ("endpoint".into(), draft.endpoint),
            ("model".into(), draft.model),
        ]);
        if write_properties(&self.directory.join(SETTINGS), &values).is_err() {
            if change {
                let restored = match prior {
                    Some(bytes) => atomic_write(&key_path, &bytes),
                    None => remove_optional(&key_path),
                };
                if restored.is_err() {
                    return Err("无法保存模型设置，密钥还原失败。请重新输入 API Key。".into());
                }
            }
            return Err(SAVE_ERROR.into());
        }
        Ok(())
    }

    fn secret(&self, target: &str) -> Result<Zeroizing<String>, String> {
        let secret = Zeroizing::new(
            easyddl_osbridge::read_key(&self.key_file(target)).map_err(|_| KEY_ERROR)?,
        );
        validate_key(&secret).map_err(|_| KEY_ERROR)?;
        Ok(secret)
    }

    pub(crate) fn draft_secret(
        &self,
        target: &str,
        typed: &str,
        clear: bool,
    ) -> Result<Zeroizing<String>, String> {
        if !typed.is_empty() || clear {
            return Ok(Zeroizing::new(typed.to_owned()));
        }
        let _guard = SETTINGS_GUARD.lock().map_err(|_| KEY_ERROR)?;
        let confirmed = self.configuration()?;
        if confirmed.configured() && confirmed.endpoint == target {
            self.secret(target)
        } else {
            Ok(Zeroizing::default())
        }
    }

    pub(crate) fn connection_settings(
        &self,
        config: &Configuration,
    ) -> Result<(String, Zeroizing<String>), String> {
        let target = endpoint(&config.endpoint)?;
        let _guard = SETTINGS_GUARD.lock().map_err(|_| KEY_ERROR)?;
        let saved = self.configuration()?;
        if saved.configured() && saved != *config {
            return Err("模型设置已变化，请重新确认后再试。".into());
        }
        let key = if saved.configured() {
            self.secret(&target)?
        } else {
            Zeroizing::default()
        };
        Ok((target, key))
    }
}
