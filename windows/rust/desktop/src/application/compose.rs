use super::*;
use easyddl_conversation::{INTAKE_EXAMPLE, PASTE_PLACEHOLDER};

impl App {
    pub(super) fn switch_chat(&mut self, context: Context, draft: String) {
        if self.intake.edited {
            self.chat(Chat::Draft(self.intake.text.clone()));
        }
        self.intake.edited = false;
        self.intake.follow = true;
        self.chat(Chat::Switch(context, draft));
        self.focus_next = Some((COMPOSER, false));
    }

    pub(super) fn compose(&mut self, action: Compose) -> Result {
        use Compose::*;
        let ready = self.intake.thread.as_ref().is_some_and(|t| t.configured);
        match action {
            Reset => {
                self.intake.update_text(String::new());
                self.intake.edited = false;
                self.intake.follow = true;
                self.intake.awaiting = false;
                self.input.scroll(THREAD).top();
                self.chat(Chat::Reset);
                self.focus_next = Some((COMPOSER, false));
            }
            More => {
                let mut menu = Menu::new(self.anchor(Act::Compose(More)));
                menu.entry(Act::Compose(Fill), "填入示例", Icon::Pen);
                menu.entry(Act::Compose(Manual), "导入文字或链接", Icon::File);
                menu.entry(Act::Compose(Rules), "查看汇入规则", Icon::Filter);
                menu.entry(Act::Compose(Memory), "查看记忆", Icon::Book);
                menu.entry(Act::Pref(Pref::Model), "配置模型", Icon::Settings);
                self.popup(menu);
            }
            Mode => {
                if self.intake.busy() {
                    return Ok(());
                }
                if !self.intake.agent() && !ready {
                    return self.pref(Pref::Model);
                }
                self.chat(Chat::Mode(!self.intake.agent()));
            }
            Send => {
                if self.intake.busy() {
                    return Ok(());
                }
                if self.intake.text.trim().is_empty() {
                    return Ok(());
                }
                if self.intake.text.contains(PASTE_PLACEHOLDER) {
                    self.paste_selected = true;
                    self.focus_next = Some((COMPOSER, false));
                    return Err("先把要汇入的内容粘贴在选中位置。".into());
                }
                let text = self.intake.text.clone();
                self.intake.edited = false;
                self.intake.awaiting = true;
                self.intake.follow = true;
                self.chat(Chat::Submit(self.intake.context(), text));
            }
            Option(i) => {
                let text = self
                    .intake
                    .thread
                    .as_ref()
                    .and_then(|t| t.examples.get(i))
                    .ok_or("示例已更新。")?
                    .1;
                self.fill(text);
            }
            Fill => self.fill(INTAKE_EXAMPLE),
            Reply(button) => {
                self.intake.follow = true;
                self.chat(Chat::Button(button));
            }
            Copy(id) => {
                let msg = self
                    .intake
                    .thread
                    .as_ref()
                    .and_then(|t| t.messages.iter().find(|m| m.id == id))
                    .ok_or("找不到这条回复。")?
                    .text
                    .clone();
                self.copy(&msg)?;
            }
            Link(id, n) => {
                let url = self
                    .intake
                    .links
                    .get(&(id, n))
                    .ok_or("这条链接已经失效。")?
                    .clone();
                self.open_link(url)?;
            }
            Memory => self.chat(Chat::Memory),
            Rules => self.chat(Chat::Rules),
            Manual => {
                self.show(
                    Dialog::new(
                        "导入文字或链接",
                        "只在本机识别这段内容。",
                        Intent::Manual,
                        "导入",
                    )
                    .edit(VALUE, Kind::Multi, "内容", "", "在这里粘贴通知或链接")
                    .edit(FORM_2, Kind::Line, "来源（可选）", "", "例如课程群"),
                );
            }
            ContextOff => self.switch_chat(Context::General, String::new()),
            JumpEnd => {
                self.intake.follow = true;
                self.input.scroll(THREAD).bottom();
            }
        }
        Ok(())
    }
    fn fill(&mut self, text: &str) {
        self.paste_selected = text.starts_with(PASTE_PLACEHOLDER);
        self.intake.update_text(text.to_owned());
        self.focus_next = Some((COMPOSER, false));
    }
    pub(super) fn open_link(&mut self, url: String) -> Result {
        let parsed = url::Url::parse(&url).map_err(|_| "链接格式无效。")?;
        if parsed.scheme() != "https"
            || !parsed.username().is_empty()
            || parsed.password().is_some()
            || parsed.host_str().is_none()
        {
            return Err("只支持不含登录信息的 HTTPS 链接。".into());
        }
        self.show(Dialog::new(
            "在浏览器中打开链接",
            parsed.as_str(),
            Intent::Link(url),
            "打开",
        ));
        Ok(())
    }
}
