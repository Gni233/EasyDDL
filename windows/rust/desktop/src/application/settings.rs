use super::*;
use easyddl_appearance::DesktopAppearance;
use easyddl_model::Tone as ReplyTone;

impl App {
    pub(super) fn open_settings(&mut self, section: Section) -> Result {
        if self.settings.section != Some(section) {
            self.input.scroll(PREFERENCES).top();
        }
        if self.settings.section.is_none() {
            self.settings.reading_options = false;
            self.settings.entered = self.clock.now();
            self.window.focus();
            self.input.reset_focus();
            self.settings.card = self.card.enabled();
            self.settings.pinned = self.card.pin();
            self.settings.card_message = self.card.message();
            if !self.offline {
                let auto = shell::LoginLaunch::current();
                match auto.is_enabled() {
                    Ok(enabled) if auto.available() => {
                        self.settings.startup = Some(enabled);
                        self.settings.login_hint.clear();
                    }
                    Ok(_) => {
                        self.settings.login_hint = auto.unavailable_reason().into();
                        self.settings.startup = None;
                    }
                    Err(e) => {
                        self.settings.login_hint = e;
                        self.settings.startup = None;
                    }
                }
            }
            self.settings.tone = self.model.tone();
            self.settings.model = self
                .model
                .configuration()
                .ok()
                .filter(|c| c.configured())
                .map_or(String::new(), |c| c.model);
            self.settings.version = self.updates.screen();
        }
        self.settings.section = Some(section);
        self.dirty = true;
        Ok(())
    }

    pub(super) fn external(&self, address: &str) -> Result {
        if self.offline {
            return Err("离线验证不打开外部网页。".into());
        }
        frame::open_https(self.window.hwnd(), address)
    }

    fn model_dialog(&mut self) -> Result {
        if self.intake.busy() {
            return Err("请先等本次汇入完成。".into());
        }
        let conf = self.model.configuration()?;
        let state = if self.model.has_key(&conf) {
            "已保存，留空沿用此地址的密钥"
        } else {
            "本地服务可留空"
        };
        self.show(
            Dialog::new(
                "配置模型",
                "支持 Chat Completions 接口。密钥只用于对应地址。",
                Intent::Model,
                "保存",
            )
            .edit(
                VALUE,
                Kind::Line,
                "接口地址",
                &conf.endpoint,
                "https://api.deepseek.com",
            )
            .edit(FORM_2, Kind::Line, "模型名称", &conf.model, "模型 ID")
            .edit(PASSWORD, Kind::Password, "API Key", "", state),
        );
        Ok(())
    }

    pub(super) fn clear_model(&mut self) -> Result {
        self.model.clear_configuration()?;
        self.settings.model.clear();
        self.chat(Chat::ModelChanged);
        self.notify("已清除当前模型配置");
        Ok(())
    }

    fn handle_model(&mut self, test: bool) -> Result {
        let d = self
            .dialog
            .as_mut()
            .filter(|d| matches!(d.intent, Intent::Model))
            .ok_or("请先打开模型配置。")?;
        if d.disabled() {
            return Ok(());
        }
        let address = d.value(VALUE).trim();
        let name = d.value(FORM_2).trim();
        let key = d.value(PASSWORD).trim();
        if test {
            if self.offline {
                return Err("离线验证不连接模型。".into());
            }
            let (tx, rx) = mpsc::channel();
            let model = DesktopModel::new(&self.dir);
            let (address, name, key) = (address.to_owned(), name.to_owned(), key.to_owned());
            std::thread::Builder::new()
                .name("model-test".into())
                .spawn(move || {
                    let _ = tx.send(model.test_connection(&address, &name, &key, false));
                })
                .map_err(|_| "无法启动测试。")?;
            self.testing = Some((d.tx, rx));
            d.working = true;
            d.status = "正在测试连接…".into();
        } else {
            self.model.configure(address, name, key, false)?;
            self.settings.model = name.to_owned();
            self.chat(Chat::ModelChanged);
            self.finish_dialog();
            self.notify("已保存模型配置");
        }
        Ok(())
    }

    pub(super) fn pref(&mut self, op: Pref) -> Result {
        use Pref::*;
        match op {
            Card => {
                self.card.set_enabled(!self.card.enabled())?;
                self.card_state()?;
            }
            Pin => {
                if self.offline {
                    return Err("离线验证不挂接系统桌面。".into());
                }
                self.card.set_pin(!self.card.pin())?;
                self.card_state()?;
            }
            FindCard => self.card.focus()?,
            Startup => {
                if !self.offline {
                    let auto = shell::LoginLaunch::current();
                    auto.set_enabled(!auto.is_enabled()?)?;
                    self.settings.startup = Some(auto.is_enabled()?);
                }
            }
            Replay => self.request(Next::Replay)?,
            Theme(i) => {
                if let Some(mode) = DesktopAppearance::CHOICES.get(i) {
                    mode.save(&self.dir)?;
                    self.appearance()?;
                }
            }
            ResetStyle => {
                crate::view::Theme::reset(&self.dir)?;
                self.appearance()?;
            }
            ReadingOptions => {
                self.settings.reading_options = !self.settings.reading_options;
            }
            TextScale(_) | InterfaceMotion => {
                let mut style = easyddl_appearance::InterfaceStyle::try_read(&self.dir)?;
                if change_reading_style(&mut style, op) {
                    style.save(&self.dir)?;
                    self.appearance()?;
                }
            }
            Model => self.model_dialog()?,
            Usage => self.show(Dialog::info("模型用量", self.model.usage().describe())),
            Prompt => {
                let prompt = self.model.read_prompt()?;
                self.show(
                    Dialog::new(
                        "Agent 提示词",
                        "以下指令与所选回复风格共同生效。工具权限和操作确认仍由 EasyDDL 管理。",
                        Intent::Prompt,
                        "保存",
                    )
                    .edit(
                        PROMPT,
                        Kind::Multi,
                        "自定义指令",
                        &prompt,
                        "输入给 Agent 的指令",
                    ),
                );
            }
            Tone(i) => {
                if let Some(t) = ReplyTone::ALL.get(i).copied() {
                    self.model.save_tone(t)?;
                    self.settings.tone = t;
                    self.chat(Chat::ModelChanged);
                }
            }
            ModelTest | ModelSave => self.handle_model(op == ModelTest)?,
            ModelRemove => {
                if self
                    .dialog
                    .as_ref()
                    .is_some_and(|d| matches!(d.intent, Intent::Model) && !d.disabled())
                {
                    self.finish_dialog();
                    self.show(Dialog::new("清除模型配置","删除本机当前模型的接口地址和 API Key。汇入规则、用量统计和记忆不受影响。",Intent::RemoveModel,"清除").caution());
                }
            }
            PromptReset => {
                if let Some(d) = self
                    .dialog
                    .as_mut()
                    .filter(|d| matches!(d.intent, Intent::Prompt))
                {
                    d.values
                        .insert(PROMPT, easyddl_model::DEFAULT_PROMPT.to_owned());
                    d.status = "点击保存后恢复默认提示词。".into();
                }
            }
            PromptSave => {
                if let Some(d) = self
                    .dialog
                    .as_ref()
                    .filter(|d| matches!(d.intent, Intent::Prompt))
                {
                    self.model.save_prompt(d.value(PROMPT))?;
                    self.chat(Chat::ModelChanged);
                    self.finish_dialog();
                    self.notify("已保存提示词");
                }
            }
            Login => self.send(Command::Sync(Sync::Connect)),
            FinishSetup => {
                if self
                    .settings
                    .sync
                    .as_ref()
                    .and_then(|v| v.status)
                    .is_some_and(|s| s.phase == easyddl_sync::Phase::InstallApp)
                {
                    self.external(&easyddl_sync::install_page())?;
                }
                self.send(Command::Sync(Sync::FinishSetup));
            }
            SyncNow => self.send(Command::Sync(Sync::SyncNow)),
            Key => self.send(Command::Sync(Sync::RevealKey)),
            Restore => {
                self.show(
                    Dialog::new(
                        "恢复同步",
                        "输入另一台设备提供的恢复密钥以验证仓库内容。",
                        Intent::RestoreKey,
                        "恢复",
                    )
                    .edit(
                        VALUE,
                        Kind::Password,
                        "恢复密钥",
                        "",
                        "粘贴恢复密钥",
                    ),
                );
            }
            Disconnect => self.show(
                Dialog::new(
                    "断开 GitHub 同步",
                    "停止此设备的同步并清除本机授权。仓库和本机事项都会保留。",
                    Intent::Disconnect,
                    "断开连接",
                )
                .caution(),
            ),
            CancelLogin => self.send(Command::Sync(Sync::Cancel)),
            Feedback => self.show(Dialog::feedback()),
            AddImages => {
                if self.offline {
                    return Err("离线验证不选择图片。".into());
                }
                let selected = frame::ask_files(self.window.hwnd(), true)?;
                if let Some(d) = self.dialog.as_mut().filter(|d| d.feedback.is_some()) {
                    for path in selected {
                        if d.pictures.contains(&path) {
                            continue;
                        }
                        if d.pictures.len() >= updates::MAX_IMAGES {
                            return Err(format!("一次最多添加 {} 张图片。", updates::MAX_IMAGES));
                        }
                        d.pictures.push(path);
                    }
                    self.input.scroll(POPUP).bottom();
                }
            }
            RemoveImage(i) => {
                if let Some(d) = self
                    .dialog
                    .as_mut()
                    .filter(|d| i < d.pictures.len() && !d.disabled())
                {
                    d.pictures.remove(i);
                }
            }
            SendFeedback => {
                if self.offline {
                    return Err("离线验证不发送反馈。".into());
                }
                if let Some(d) = &self.dialog {
                    if let Some(f) = &d.feedback {
                        f.send(d.value(FEEDBACK), &d.pictures)?;
                    }
                }
            }
            Recovery => {
                if let Some((msg, unreadable)) = &self.settings.recovery {
                    let mut d = Dialog::info("已保护原始数据", msg.clone()).option(
                        "重新读取",
                        Act::RetryRecovery,
                        crate::view::Tone::Soft,
                    );
                    if !unreadable {
                        d = d.option(
                            "恢复可读事项",
                            Act::RestoreRecovery,
                            crate::view::Tone::Outline,
                        );
                    }
                    self.show(d);
                }
            }
            AutomaticUpdate | ManualUpdate | DownloadInstall | Download => {
                if self.offline {
                    return Err("离线验证不检查更新。".into());
                }
                self.settings.notice = None;
                match op {
                    ManualUpdate => self.updates.check(false),
                    DownloadInstall => self.updates.download_and_install(),
                    Download => self.updates.download(),
                    _ => self.updates.act(),
                }
                self.settings.version = self.updates.screen();
                if matches!(op, DownloadInstall | Download) {
                    self.open_settings(Section::About)?;
                }
            }
            Notes => {
                if let Some(r) = &self.settings.version.release {
                    self.external(&r.page())?;
                }
            }
            Ignore => {
                self.updates.mute_notice()?;
                self.settings.notice = None;
            }
            HideNotice => self.settings.notice = None,
            Project => self.external("https://github.com/Gni233/EasyDDL")?,
        }
        self.dirty = true;
        Ok(())
    }
}

/// Mutate only the existing persisted field addressed by these manual controls.
fn change_reading_style(style: &mut easyddl_appearance::InterfaceStyle, op: Pref) -> bool {
    match op {
        Pref::TextScale(size)
            if crate::preferences::TEXT_SCALES.contains(&size) && style.text != size =>
        {
            style.text = size;
            true
        }
        Pref::InterfaceMotion => {
            style.motion = !style.motion;
            true
        }
        _ => false,
    }
}

#[cfg(test)]
mod reading_tests {
    use super::*;
    use easyddl_appearance::InterfaceStyle;

    #[test]
    fn manual_reading_options_preserve_custom_nonpreset_values_until_changed() {
        let initial = InterfaceStyle {
            text: 107,
            spacing: 112,
            width: 680,
            panes: "list-top".into(),
            ..InterfaceStyle::default()
        };
        let mut style = initial.clone();
        assert!(!change_reading_style(&mut style, Pref::TextScale(90)));
        assert_eq!(style, initial);
        assert!(change_reading_style(&mut style, Pref::InterfaceMotion));
        assert_eq!(
            style,
            InterfaceStyle { motion: false, ..initial.clone() }
        );
        assert!(change_reading_style(&mut style, Pref::TextScale(120)));
        assert!(!change_reading_style(&mut style, Pref::TextScale(120)));
        assert_eq!(
            style,
            InterfaceStyle { text: 120, motion: false, ..initial }
        );
    }
}
