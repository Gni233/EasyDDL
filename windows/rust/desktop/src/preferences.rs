use crate::view::*;
use easyddl_appearance::DesktopAppearance;
use easyddl_engine::SyncView;
use easyddl_model::Tone as ReplyTone;
use easyddl_updates::{self as updates, Phase, Screen};

pub(crate) const TEXT_SCALES: [i32; 3] = [100, 110, 120];

pub(crate) struct Preferences {
    pub(crate) section: Option<Section>,
    pub(crate) card: bool,
    pub(crate) reading_options: bool,
    pub(crate) pinned: bool,
    pub(crate) card_message: String,
    pub(crate) startup: Option<bool>,
    pub(crate) login_hint: String,
    pub(crate) model: String,
    pub(crate) tone: ReplyTone,
    pub(crate) sync: Option<SyncView>,
    pub(crate) version: Screen,
    pub(crate) notice: Option<(String, i64)>,
    pub(crate) recovery: Option<(String, bool)>,
    pub(crate) busy: bool,
    pub(crate) samples: bool,
    pub(crate) entered: i64,
}
impl Default for Preferences {
    fn default() -> Self {
        Self {
            section: None,
            card: false,
            reading_options: false,
            pinned: false,
            card_message: String::new(),
            startup: None,
            login_hint: String::new(),
            model: String::new(),
            tone: ReplyTone::Brisk,
            sync: None,
            version: Screen::default(),
            notice: None,
            recovery: None,
            busy: false,
            samples: false,
            entered: 0,
        }
    }
}
fn panel(s: &mut Ui<'_>, b: Rect, heading: &str) {
    s.label(
        Rect { h: 26., ..b },
        heading,
        16.,
        600,
        s.p.ink,
        Align::Left,
    );
}
fn setting(s: &mut Ui<'_>, b: Rect, action: Act, title: &str, value: &str) {
    let p = s.p;
    let v = s.control(
        b,
        action,
        &if value.is_empty() {
            title.into()
        } else {
            format!("{title}，{value}")
        },
        Role::Button,
        true,
    );
    if v.hover {
        s.c.fill(b, s.rad(9.), p.rail);
    }
    let left = s.text_width(title, 14., 500);
    s.c.text(
        rect(b.x + 2., b.y, left + 1., b.h),
        title,
        s.sz(14.),
        500,
        p.body,
        Align::Left,
    );
    s.c.text(
        rect(b.x + left + 14., b.y, (b.w - left - 46.).max(0.), b.h),
        value,
        s.sz(13.),
        400,
        p.muted,
        Align::Right,
    );
    Icon::Chevron.draw(s.c, rect(b.right() - 21., b.cy() - 8., 16., 16.), p.muted);
    s.focus_ring(b, v, 8.);
}
// A manual reading preference is not a custom color palette and should
// not hide the active System/Light/Dark choice.
pub(super) fn theme_choice_selected(theme: &Theme, mode: DesktopAppearance) -> bool {
    theme.mode == mode && theme.style.colors.is_none()
}

impl Preferences {
    pub(crate) fn rect(s: &Ui<'_>) -> Rect {
        let w = 772f32.min(s.root.w - 30.);
        let h = (s.root.h - 52.).min(568.);
        rect(
            (s.root.cx() - w / 2.).round(),
            (s.root.cy() - h / 2.).round(),
            w,
            h,
        )
    }
    pub(crate) fn draw(&self, s: &mut Ui<'_>, system_motion: bool) {
        let Some(section) = self.section else {
            return;
        };
        let p = s.p;
        s.as_modal(154 + section as u32);
        let f = if s.motion {
            ease_out((s.now - self.entered) as f32 / 136.)
        } else {
            1.
        };
        s.map.animate |= f < 1.;
        let b = Self::rect(s).shift(0., ((1. - f) * 10.).round());
        let radius = s.rad(21.);
        s.c.fade(s.root, 0., 0x090909, if p.dark() { 0.63 } else { 0.23 } * f);
        s.c.shadow(b, radius, 28., 10., 0.25);
        s.c.fill(b, radius, p.surface);
        s.c.stroke(b, radius, p.edge, 1.);
        let narrow = b.w < 630.;
        s.label(
            rect(b.x + 25., b.y + 13., 126., 38.),
            "设置",
            21.,
            650,
            p.ink,
            Align::Left,
        );
        s.glyph(
            rect(b.right() - 53., b.y + 14., 35., 35.),
            Act::Dismiss,
            Icon::Close,
            "关闭设置",
            Tone::Subtle,
            19.,
        );
        let d = if narrow { 0. } else { 174. };
        for (i, (key, icon, label)) in [
            (Section::General, Icon::Laptop, "通用"),
            (Section::Assistant, Icon::Spark, "模型与助手"),
            (Section::Sync, Icon::Cloud, "跨设备同步"),
            (Section::About, Icon::Info, "关于与更新"),
        ]
        .into_iter()
        .enumerate()
        {
            let selected = section == key;
            let slot = if narrow {
                let w = (b.w - 33.) / 4.;
                rect(b.x + 16. + w * i as f32, b.y + 61., w - 3., 36.)
            } else {
                rect(b.x + 15., b.y + 70. + 46. * i as f32, d - 30., 39.)
            };
            let v = s.control(slot, Act::Settings(key), label, Role::Tab(selected), true);
            if selected || v.hover {
                s.c.fill(slot, s.rad(10.), if selected { p.selected } else { p.rail });
            }
            let color = if selected { p.ink } else { p.body };
            if !narrow {
                icon.draw(s.c, rect(slot.x + 12., slot.cy() - 9., 18., 18.), color);
            }
            let text = if narrow {
                slot
            } else {
                rect(slot.x + 40., slot.y, slot.w - 44., slot.h)
            };
            s.c.text(
                text,
                label,
                s.sz(14.),
                if selected { 600 } else { 450 },
                color,
                if narrow { Align::Center } else { Align::Left },
            );
            s.focus_ring(slot, v, 9.);
        }
        if !narrow {
            s.c.fill(rect(b.x + d, b.y + 69., 1., b.h - 94.), 0., p.edge);
            s.label(
                rect(b.x + 25., b.bottom() - 48., d - 39., 24.),
                &format!("EasyDDL  {}", updates::VERSION),
                12.,
                450,
                p.muted,
                Align::Left,
            );
        }
        let y = b.y + if narrow { 110. } else { 65. };
        let content = rect(b.x + d + 2., y, b.w - d - 9., b.bottom() - y - 17.);
        let top = s.pane(PREFERENCES, content);
        let col = rect(content.x + 23., top + 4., content.w - 44., 1.);
        let end = match section {
            Section::General => self.general(s, col, system_motion),
            Section::Assistant => self.assistant(s, col),
            Section::Sync => self.sync_page(s, col),
            Section::About => self.about(s, col),
        };
        s.end_pane(end - top + 12.);
    }
    fn general(&self, s: &mut Ui<'_>, b: Rect, system_motion: bool) -> f32 {
        let p = s.p;
        let (x, w) = (b.x, b.w);
        let mut y = b.y;
        if self.recovery.is_some() {
            setting(
                s,
                rect(x, y, w, 42.),
                Act::Pref(Pref::Recovery),
                "当前只读",
                "查看恢复选项",
            );
            y += 54.;
        }
        panel(s, rect(x, y, w, 26.), "外观");
        let reset = s.theme.customized()
            || s.theme.style != easyddl_appearance::InterfaceStyle::default();
        if reset {
            s.button(
                rect(b.right() - 105., y - 3., 105., 32.),
                Act::Pref(Pref::ResetStyle),
                "还原默认",
                Tone::Subtle,
            );
        }
        let options_right = b.right() - if reset { 111. } else { 0. };
        let options_width = 125f32.min((options_right - b.x - 49.).max(1.));
        s.button(
            rect(options_right - options_width, y - 3., options_width, 32.),
            Act::Pref(Pref::ReadingOptions),
            if self.reading_options { "收起字号与动效" } else { "字号与动效" },
            if self.reading_options { Tone::On } else { Tone::Subtle },
        );
        y += 39.;
        let width = (w - 16.) / 3.;
        for (i, mode) in DesktopAppearance::CHOICES.iter().enumerate() {
            let tile = rect(x + i as f32 * (width + 8.), y, width, 45.);
            let selected = theme_choice_selected(s.theme, *mode);
            let icon = [Icon::Laptop, Icon::Sun, Icon::Moon][i];
            s.action(
                tile,
                Act::Pref(Pref::Theme(i)),
                mode.label(),
                if selected { Tone::On } else { Tone::Outline },
                Some(icon),
            );
        }
        y += 60.;
        if self.reading_options {
            let current = s.theme.style.text;
            s.label(
                rect(x, y, w, 25.),
                &format!("界面与桌面卡片字号 · 当前 {current}%"),
                13.,
                500,
                p.body,
                Align::Left,
            );
            y = button_flow(
                s,
                rect(x, y + 28., w, 0.),
                TEXT_SCALES.map(|size| {
                    (
                        Act::Pref(Pref::TextScale(size)),
                        format!("{size}%"),
                        if size == current { Tone::On } else { Tone::Outline },
                    )
                }),
                8.,
                34.,
            );
            y += 8.;
            s.toggle(
                rect(x, y, w, 36.),
                Act::Pref(Pref::InterfaceMotion),
                "使用界面动画",
                true,
                s.theme.style.motion,
            );
            y += 39.;
            if !system_motion {
                y += s.paragraph(
                    rect(x, y, w, 0.),
                    "Windows 动画已关闭或不可用。此开关不会覆盖系统设置。",
                    12.,
                    400,
                    18.,
                    p.muted,
                );
            }
            y += 12.;
        }
        s.divider(rect(x, y, w, 1.));
        y += 17.;
        panel(s, rect(x, y, w, 26.), "桌面与启动");
        y += 32.;
        s.toggle(
            rect(x, y, w, 38.),
            Act::Pref(Pref::Card),
            "显示「最近截止」桌面卡片",
            true,
            self.card,
        );
        y += 40.;
        if self.card {
            s.toggle(
                rect(x, y, w, 38.),
                Act::Pref(Pref::Pin),
                "固定在桌面背景上",
                true,
                self.pinned,
            );
            y += 39.;
            setting(
                s,
                rect(x, y, w, 35.),
                Act::Pref(Pref::FindCard),
                "定位桌面卡片",
                "",
            );
            y += 41.;
        }
        // A failed close still hides the card for this session. Keep the
        // save warning visible even though the locator is no longer drawn.
        if !self.card_message.is_empty() {
            y += s.paragraph(rect(x, y, w, 0.), &self.card_message, 13., 400, 19., p.body) + 4.;
        }
        s.toggle(
            rect(x, y, w, 38.),
            Act::Pref(Pref::Startup),
            "登录 Windows 时后台启动",
            self.startup.is_some(),
            self.startup == Some(true),
        );
        y += 42.;
        if !self.login_hint.is_empty() {
            y += s.paragraph(rect(x, y, w, 0.), &self.login_hint, 12., 400, 19., p.muted) + 5.;
        }
        y += 10.;
        s.divider(rect(x, y, w, 1.));
        y += 18.;
        panel(s, rect(x, y, w, 26.), "使用入门");
        y += 38.;
        y = button_flow(
            s,
            rect(x, y, w, 0.),
            [
                (Act::Demo(Demo::Load), "体验示例".into(), Tone::Outline),
                (
                    Act::Demo(Demo::Clear),
                    "清除示例".into(),
                    if self.samples {
                        Tone::Outline
                    } else {
                        Tone::Disabled
                    },
                ),
                (Act::Pref(Pref::Replay), "使用引导".into(), Tone::Outline),
            ],
            8.,
            36.,
        );
        y += 14.;
        setting(
            s,
            rect(x, y, w, 37.),
            Act::Pref(Pref::Feedback),
            updates::INVITATION,
            "",
        );
        y + 39.
    }
    fn assistant(&self, s: &mut Ui<'_>, b: Rect) -> f32 {
        let p = s.p;
        let (x, w) = (b.x, b.w);
        let mut y = b.y;
        panel(s, b, "模型");
        y += 34.;
        setting(
            s,
            rect(x, y, w, 42.),
            Act::Pref(Pref::Model),
            "配置模型",
            if self.model.is_empty() {
                "未配置"
            } else {
                &self.model
            },
        );
        y += 43.;
        setting(
            s,
            rect(x, y, w, 42.),
            Act::Pref(Pref::Usage),
            "用量统计",
            "查看 Token 用量",
        );
        y += 55.;
        s.divider(rect(x, y, w, 1.));
        y += 21.;
        panel(s, rect(x, y, w, 26.), "回复风格");
        y += 44.;
        let positions = [x + 42., x + w / 2., b.right() - 42.];
        let active = ReplyTone::ALL
            .iter()
            .position(|v| *v == self.tone)
            .unwrap_or(1);
        s.c.fill(
            rect(positions[0], y + 13., positions[2] - positions[0], 5.),
            2.5,
            p.edge,
        );
        s.c.fill(
            rect(positions[0], y + 13., positions[active] - positions[0], 5.),
            2.5,
            p.accent,
        );
        for (i, tone) in ReplyTone::ALL.iter().enumerate() {
            let cx = positions[i];
            let area = rect(cx - 41., y - 5., 82., 64.);
            let v = s.control(
                area,
                Act::Pref(Pref::Tone(i)),
                tone.label(),
                Role::Tab(i == active),
                !self.busy,
            );
            s.c.dot(
                cx,
                y + 15.5,
                if active == i {
                    10.
                } else if v.hover {
                    6.
                } else {
                    4.
                },
                if i <= active { p.accent } else { p.axis },
            );
            if active == i {
                s.c.dot(cx, y + 15.5, 7., p.surface);
            }
            s.c.text(
                rect(cx - 41., y + 30., 82., 25.),
                tone.label(),
                s.sz(13.),
                if active == i { 600 } else { 400 },
                if active == i { p.ink } else { p.muted },
                Align::Center,
            );
            s.focus_ring(area, v, 9.);
        }
        y += 74.;
        let hint = match self.tone {
            ReplyTone::Tool => "用简短文字、表格和按钮展示结果。",
            ReplyTone::Default => "不额外指定语气，由模型自行表达。",
            ReplyTone::Brisk => "语气轻快、亲切，优先说清结果和下一步。",
        };
        y += s.paragraph(rect(x, y, w, 1.), hint, 13., 400, 21., p.muted) + 20.;
        setting(
            s,
            rect(x, y, w, 42.),
            Act::Pref(Pref::Prompt),
            "注入提示词",
            "预览与编辑",
        );
        y += 54.;
        y + s.paragraph(
            rect(x, y, w, 1.),
            "在汇入中启用 Agent 后，模型会收到与本次请求有关的内容。可以随时切回本机处理。",
            13.,
            400,
            21.,
            p.muted,
        )
    }
    fn sync_page(&self, s: &mut Ui<'_>, b: Rect) -> f32 {
        use easyddl_sync::Phase::*;
        panel(s, b, "GitHub 同步");
        let Some(snapshot) = &self.sync else {
            return b.y + 34.;
        };
        let state = snapshot.status;
        let p = s.p;
        let status = state.map_or_else(|| "尚未连接".to_owned(), |s| s.label());
        let mut y = b.y + 40.;
        let slot = rect(b.x, y, b.w, 46.);
        s.c.fill(slot, s.rad(11.), p.rail);
        s.c.dot(
            slot.x + 17.,
            slot.cy(),
            3.7,
            if state.is_some_and(|s| s.has_synced()) {
                p.green
            } else {
                p.muted
            },
        );
        s.label(slot.inset(28., 0.), &status, 14., 500, p.body, Align::Left);
        y += 63.;
        if !snapshot.message.is_empty() && snapshot.message != status {
            y += s.paragraph(
                rect(b.x, y, b.w, 1.),
                &snapshot.message,
                14.,
                400,
                22.,
                p.body,
            ) + 16.;
        }
        let mut choices = vec![];
        let mut add = |op, label: &str, tone| choices.push((Act::Pref(op), label.to_owned(), tone));
        if snapshot.busy {
            add(Pref::CancelLogin, "取消", Tone::Outline);
        } else {
            let phase = state.map_or(SignIn, |s| s.phase);
            match phase {
                SignIn => add(Pref::Login, "连接 GitHub", Tone::Primary),
                InstallApp => add(Pref::FinishSetup, "继续安装", Tone::Primary),
                FinishSetup => add(Pref::FinishSetup, "完成连接", Tone::Primary),
                RecoveryKey => add(Pref::Restore, "输入恢复密钥", Tone::Primary),
                Connected => add(Pref::SyncNow, "立即同步", Tone::Primary),
            }
            if state.is_some_and(|s| s.has_recovery_key) {
                add(Pref::Key, "查看恢复密钥", Tone::Outline);
            }
            if phase != SignIn {
                if phase != RecoveryKey {
                    add(Pref::Restore, "恢复同步", Tone::Outline);
                }
                add(Pref::Disconnect, "断开连接", Tone::Subtle);
            }
        }
        y = button_flow(s, rect(b.x, y, b.w, 0.), choices, 8., 36.) + 26.;
        s.divider(rect(b.x, y, b.w, 1.));
        y += 19.;
        for text in [
            "在 Windows 和安卓登录同一 GitHub 账号，让两台设备共享事项、截止时间、处理状态和汇入规则。",
            "同步内容在本机加密后保存到你的私有仓库。请单独保管恢复密钥，新设备第一次同步时需要它。"
        ]{y+=s.paragraph(rect(b.x,y,b.w,0.),text,13.,400,22.,p.muted)+13.;}
        y
    }
    fn about(&self, s: &mut Ui<'_>, b: Rect) -> f32 {
        let p = s.p;
        panel(s, b, &format!("EasyDDL   {}", updates::VERSION));
        let mut y = b.y + 37.;
        let message = self.version.message();
        if !message.is_empty() {
            y += s.paragraph(rect(b.x, y, b.w, 1.), &message, 14., 400, 22., p.body) + 14.;
        }
        if self.version.phase == Phase::Downloading {
            let track = rect(b.x, y, b.w - 60., 7.);
            s.c.fill(track, 3.5, p.rail);
            s.c.fill(
                Rect {
                    w: track.w * self.version.percent() as f32 / 100.,
                    ..track
                },
                3.5,
                p.accent,
            );
            s.label(
                rect(b.right() - 54., y - 8., 54., 24.),
                &format!("{}%", self.version.percent()),
                13.,
                500,
                p.body,
                Align::Right,
            );
            y += 32.;
        } else {
            let mut buttons = vec![(
                Act::Pref(Pref::AutomaticUpdate),
                self.version.action().into(),
                if self.version.busy() {
                    Tone::Disabled
                } else {
                    Tone::Primary
                },
            )];
            if self.version.release.is_some() && !self.version.busy() {
                buttons.extend([
                    (
                        Act::Pref(Pref::ManualUpdate),
                        "重新检查".into(),
                        Tone::Outline,
                    ),
                    (Act::Pref(Pref::Notes), "发布说明".into(), Tone::Subtle),
                ]);
            }
            y = button_flow(s, rect(b.x, y, b.w, 0.), buttons, 9., 37.) + 20.;
        }
        s.divider(rect(b.x, y, b.w, 1.));
        y += 15.;
        setting(
            s,
            rect(b.x, y, b.w, 43.),
            Act::Pref(Pref::Feedback),
            updates::INVITATION,
            "文字和图片",
        );
        y += 44.;
        setting(
            s,
            rect(b.x, y, b.w, 43.),
            Act::Pref(Pref::Project),
            "项目主页",
            "GitHub",
        );
        y + 46.
    }
    pub(crate) fn notice(&self, s: &mut Ui<'_>) {
        let Some((version, until)) = &self.notice else {
            return;
        };
        if *until <= s.now || self.version.busy() {
            return;
        }
        let p = s.p;
        let b = rect(s.root.right() - 386., 18., 366., 115.);
        s.c.shadow(b, 16., 18., 6., 0.17);
        s.c.fill(b, 16., p.surface);
        s.c.stroke(b, 16., p.edge, 1.);
        s.label(
            rect(b.x + 17., b.y + 12., b.w - 77., 28.),
            &format!("EasyDDL {version} 可用"),
            16.,
            600,
            p.ink,
            Align::Left,
        );
        s.glyph(
            rect(b.right() - 45., b.y + 11., 32., 32.),
            Act::Pref(Pref::HideNotice),
            Icon::Close,
            "稍后再看",
            Tone::Subtle,
            16.,
        );
        let mut items = Vec::new();
        if self.version.phase == Phase::Ready {
            items.push((
                Act::Pref(Pref::AutomaticUpdate),
                "安装".into(),
                Tone::Primary,
            ));
        } else {
            items.extend([
                (
                    Act::Pref(Pref::DownloadInstall),
                    "下载并安装".into(),
                    Tone::Primary,
                ),
                (Act::Pref(Pref::Download), "下载".into(), Tone::Outline),
            ]);
        }
        items.push((Act::Pref(Pref::Ignore), "忽略".into(), Tone::Subtle));
        button_flow(
            s,
            rect(b.x + 17., b.y + 56., b.w - 34., 35.),
            items,
            8.,
            35.,
        );
        let progress = ((*until - s.now) as f32 / updates::NOTICE_MILLIS as f32).clamp(0., 1.);
        s.c.fade(
            rect(b.x + 20., b.bottom() - 7., (b.w - 40.) * progress, 2.),
            1.,
            p.axis,
            0.53,
        );
    }
}
