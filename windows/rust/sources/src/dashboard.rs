//! Shared projection for the native source page and local conversation.
//! Never use a message timestamp or a calendar's event date as a check time.
use super::{
    api::Operation, capture::notice_key, Action, Control, Dashboard, Row, Sources, NOT_STARTED,
    OFFLINE,
};
use easyddl_actions::{self as actions, Connection, Health};
use easyddl_channels::{self as channels, HistoryStatus, NotificationStatus, SourceStatus};
use easyddl_courses::{self as courses, Provider};
use easyddl_domain::Inbox;
use easyddl_feeds as feeds;
use easyddl_rules::{self as rules, application_key, website_key, Rule};

fn order(row: &Row) -> u8 {
    if !row.connection.configured {
        return 6;
    }
    match row.connection.recent_health {
        Health::Attention => 0,
        Health::Checking => 1,
        Health::Unknown if row.connection.automatic => 2,
        Health::Paused => 3,
        Health::Unknown => 4,
        Health::Healthy => 5,
    }
}

fn row(key: impl Into<String>, label: impl Into<String>, category: &str) -> Row {
    Row {
        connection: Connection {
            key: key.into(),
            label: label.into(),
            ..Connection::default()
        },
        category: category.into(),
        detail: String::new(),
        next_check: 0,
        controls: vec![],
    }
}

fn onward(value: i64, now: i64) -> i64 {
    if value > now && value < i64::MAX {
        value
    } else {
        0
    }
}

fn draft(label: &str, content: impl Into<String>) -> Control {
    Control::new(label, true, Operation::Compose(content.into()))
}

impl Row {
    fn line(&mut self, text: &str) {
        let text = text.trim();
        if text.is_empty() {
            return;
        }
        if !self.detail.is_empty() {
            self.detail.push('\n');
        }
        self.detail.push_str(text);
    }

    fn offline(&mut self, reason: &str) {
        if self.connection.configured {
            self.connection.recent_health = Health::Paused;
            self.connection.automatic = false;
            self.connection.connected = false;
            self.connection.current_coverage = false;
            self.next_check = 0;
            self.line(reason);
        }
    }

    fn notice(&mut self, notices: &NotificationStatus, source: &SourceStatus) {
        let c = &mut self.connection;
        c.automatic = true;
        c.connected = notices.allowed && notices.running;
        c.last_success_at = source.last_body.max(0);
        c.last_attempt_at = source.checked_at.max(c.last_success_at);
        c.recent_health = match source.health.as_str() {
            "CHECKING" => Health::Checking,
            "ACTION" | "PARTIAL" | "ATTENTION" => Health::Attention,
            "HEALTHY" if source.last_body > 0 && source.last_body >= source.checked_at => {
                Health::Healthy
            }
            _ => Health::Unknown,
        };
        c.current_coverage = c.connected && c.recent_health == Health::Healthy;
        let replay = if c.connected {
            "补查留存通知"
        } else {
            "接入通知并补查"
        };
        self.line(notices.text.lines().next().unwrap_or_default());
        self.line(&source.detail);
        self.controls.push(Control::new(
            replay,
            !source.replaying && notices.code != "CONNECTING",
            Operation::Replay(notice_key(&source.target)),
        ));
    }

    fn history(&mut self, history: &[HistoryStatus], busy: bool) {
        let mut attention = false;
        let mut running = false;
        for h in history {
            let c = &mut self.connection;
            c.connected |= h.checked_at > 0 && !h.needs_client;
            c.last_success_at = c.last_success_at.max(h.checked_at);
            c.last_attempt_at = c.last_attempt_at.max(h.checked_at);
            running |= h.running;
            attention |= !h.running
                && (h.needs_client
                    || h.partial
                    || h.learned_more
                    || !h.missing.is_empty()
                    || !h.ambiguous.is_empty()
                    || !matches!(h.state.as_str(), "" | "DONE" | "CHECKING" | "IDLE"));
            let number = if history.len() > 1 {
                format!("范围 {} · ", h.index + 1)
            } else {
                String::new()
            };
            self.line(&format!("{number}{}", h.range));
            self.line(&h.detail);
            let action = |full| Operation::InspectHistory {
                source: h.source.clone(),
                index: h.index,
                token: h.token.clone(),
                full,
            };
            self.controls.push(Control::new(
                format!("{number}补收聊天历史"),
                !busy,
                action(false),
            ));
            if h.prompt != h.full_prompt {
                self.controls.push(Control::new(
                    format!("{number}重查近 4 个月"),
                    !busy,
                    action(true),
                ));
            }
        }
        let c = &mut self.connection;
        if attention || c.recent_health == Health::Attention {
            c.recent_health = Health::Attention;
            c.current_coverage = false;
        } else if running {
            c.recent_health = Health::Checking;
            c.current_coverage = false;
        }
    }
}

impl Sources {
    pub(super) fn configured(&self, inbox: &Inbox) -> bool {
        // Old profiles may have enabled a source before creating inbox.properties.
        !rules::implicit_inbox_defaults(inbox)
            || inbox.fields.contains_key("rule.sources")
            || self.live()
                && [
                    "inbox.properties",
                    "notifications.enabled",
                    "qq-history.preference",
                    "wechat-history.preference",
                ]
                .iter()
                .any(|f| self.root.join(f).is_file())
    }

    pub fn dashboard(&self, inbox: &Inbox, now: i64) -> Dashboard {
        let (mut rows, notices) = self.projection(inbox, now, true);
        rows.sort_by_key(order);
        let connections = rows
            .iter()
            .map(|r| r.connection.clone())
            .collect::<Vec<_>>();
        let mut summary = actions::brief(now, &connections);
        let statistics = match actions::statistics(inbox, now, &connections) {
            Ok(data) => Some(data),
            Err(problem) => {
                summary.push('\n');
                summary.push_str(&problem);
                None
            }
        };
        let checking = self.requests.all();
        let mut controls = vec![
            Control::new(
                if checking {
                    "检查中…"
                } else {
                    "检查全部"
                },
                self.live() && !checking,
                Action::CheckAll,
            ),
            draft("设置汇入", ""),
        ];
        if notices.running || notices.enabled {
            controls.push(Control::new(
                "暂停系统通知",
                self.live(),
                Action::DisableNotifications,
            ));
        }
        if !notices.running && notices.code != "NO_PACKAGE" {
            controls.push(Control::new(
                "接入系统通知",
                self.live(),
                Action::EnableNotifications,
            ));
        }
        if matches!(notices.code.as_str(), "NEEDS_PERMISSION" | "DENIED") {
            controls.push(Control::new(
                "打开系统设置",
                self.live(),
                Operation::NotificationSettings,
            ));
        }
        if notices.replaying {
            controls.push(Control::new("取消通知补查", true, Action::CancelReplay));
        }
        controls.push(Control::new(
            "添加网页",
            !self.stopped,
            Operation::AddFeed(false),
        ));
        controls.push(Control::new(
            "添加日历",
            !self.stopped,
            Operation::AddFeed(true),
        ));
        Dashboard {
            rows,
            statistics,
            summary,
            notifications: notices.text,
            notification_ready: notices.allowed && notices.running,
            checking,
            controls,
        }
    }

    pub fn connections(&self, inbox: &Inbox, now: i64) -> Vec<Connection> {
        self.projection(inbox, now, false)
            .0
            .into_iter()
            .map(|r| r.connection)
            .collect()
    }

    fn projection(&self, inbox: &Inbox, now: i64, details: bool) -> (Vec<Row>, NotificationStatus) {
        let rule = Rule::from_inbox(inbox);
        let configured = self.configured(inbox);
        let notices = self
            .channels()
            .map(|c| c.notifications(inbox))
            .unwrap_or_else(|_| NotificationStatus {
                text: if self.offline { OFFLINE } else { NOT_STARTED }.into(),
                ..NotificationStatus::default()
            });
        let mut rows = vec![self.course_row(inbox, now, &rule, configured, details)];
        for (source, label) in [("QQ", "QQ"), ("WECHAT", "微信")] {
            let mut r = row(format!("notification:{source}"), label, "群聊");
            r.connection.configured = configured && !rule.chat_routes(source).is_empty();
            if r.connection.configured {
                if let Some(notice) = notices.sources.iter().find(|s| s.target == source) {
                    r.notice(&notices, notice);
                } else if notices.code == "NO_PACKAGE" {
                    r.line("通过聊天历史补收。");
                }
                if let Ok(channels) = self.channels() {
                    let history = channels.history(inbox, source);
                    r.history(&history, channels.history_running());
                    if history.iter().any(|h| h.running) {
                        r.controls
                            .push(Control::new("取消补收", true, Action::CancelHistory));
                    }
                    if source == "QQ"
                        && history.iter().any(|h| h.groups.is_empty())
                        && !rule.current_qq_courses
                    {
                        r.controls.push(Control::new(
                            "QQ 作业课程",
                            !channels.history_running(),
                            Operation::QqCourse,
                        ));
                    }
                    r.controls.push(Control::new(
                        format!("打开{label}"),
                        !channels.opening(),
                        Action::OpenChat(source.into()),
                    ));
                }
                r.controls
                    .push(draft("调整范围", format!("调整{label}的汇入范围，")));
            } else {
                r.line("尚未设置群聊汇入。");
                r.controls
                    .push(draft("设置汇入", format!("从{label}群聊汇入")));
            }
            rows.push(r);
        }
        let mut apps = channels::bindings(inbox)
            .unwrap_or_default()
            .into_values()
            .collect::<Vec<_>>();
        apps.sort_by(|a, b| a.label.cmp(&b.label));
        for app in apps {
            let key = application_key(&app.identity);
            let mut r = row(&key, &app.label, "应用通知");
            r.connection.configured = true;
            if let Some(source) = notices.sources.iter().find(|s| s.target == app.identity) {
                r.notice(&notices, source);
            } else if notices.code == "NO_PACKAGE" {
                r.offline("需要 Windows 11 通知版。");
            } else {
                r.connection.recent_health = Health::Attention;
                r.line("请核对应用通知的汇入范围。");
            }
            r.line(&app.scope.summary());
            r.controls
                .push(draft("调整范围", format!("从「{}」的通知汇入", app.label)));
            r.controls
                .push(Control::new("停止汇入", true, Operation::Unbind(key)));
            rows.push(r);
        }
        self.web_rows(inbox, &rule, now, &mut rows);
        if !self.live() {
            for r in &mut rows {
                r.offline(&notices.text);
            }
        } else if details {
            if let Some(suggestion) = channels::suggestion(&self.root, inbox, now) {
                let key = if suggestion.source == "APP" {
                    application_key(&suggestion.identity)
                } else {
                    format!("notification:{}", suggestion.source)
                };
                if let Some(r) = rows.iter_mut().find(|r| r.connection.key == key) {
                    let (text, controls) = super::controls::suggested(suggestion);
                    r.line(&text);
                    r.controls.extend(controls);
                }
            }
        }
        (rows, notices)
    }

    fn course_row(
        &self,
        inbox: &Inbox,
        now: i64,
        rule: &Rule,
        configured: bool,
        details: bool,
    ) -> Row {
        let provider = Provider::Ucas;
        let mut r = row("course:UCAS", provider.label(), "课程平台");
        let homework = configured && rule.course_homework(provider.name());
        let catalog = rule.course_catalog_only(provider.name());
        let mut running = false;
        let mut can_resume = false;
        r.connection.configured = homework || catalog;
        if self.live() {
            let status = courses::coverage(&self.root, inbox, provider, now);
            running = self.courses.active_provider() == Some(provider);
            can_resume = status.can_resume;
            let c = &mut r.connection;
            c.configured |= status.configured
                && (status.last_attempt > 0
                    || status.last_checked > 0
                    || status.can_resume
                    || running);
            if c.configured {
                c.connected = status.connected;
                c.automatic = status.remember_login && status.configured;
                c.last_success_at = status.last_complete.max(0);
                c.last_attempt_at = status.last_attempt.max(0);
                c.current_coverage = status.complete_current_scope;
                c.recent_health = if running {
                    Health::Checking
                } else if !status.remember_login {
                    Health::Paused
                } else if !c.connected
                    || status.needs_login
                    || status.current_scope && status.partial
                    || status.problem.is_some()
                {
                    Health::Attention
                } else if status.complete_current_scope && status.last_complete > 0 {
                    Health::Healthy
                } else {
                    Health::Unknown
                };
                r.next_check = onward(status.next_check, now);
                if running {
                    r.line(&self.courses.status(inbox, provider, now));
                } else {
                    r.line(&status.coverage);
                }
            }
        }
        if !r.connection.configured {
            r.line("尚未设置课程汇入。");
        }
        if running {
            r.controls
                .push(Control::new("取消课程检查", true, Action::CancelCourse));
        } else {
            r.controls.push(Control::new(
                if can_resume {
                    "打开课程平台"
                } else {
                    "登录国科大在线"
                },
                self.live(),
                Action::LoginUcas,
            ));
            if r.connection.configured && can_resume {
                r.controls.push(Control::new(
                    "立即同步课程",
                    self.live(),
                    Action::Recheck("UCAS".into()),
                ));
            }
        }
        if !homework {
            r.controls
                .push(draft("加入课程作业", "从国科大在线汇入课程作业"));
        }
        if details && self.live() {
            let gaps = courses::deadline_gaps(inbox, provider, now);
            if !gaps.is_empty() {
                r.line(&format!("{} 条作业的截止时间待核对", gaps.len()));
            }
            for gap in gaps {
                r.controls.push(Control::new(
                    format!("核对「{}」 · {}", gap.title, gap.reason),
                    !running,
                    Operation::Review {
                        id: gap.id,
                        key: gap.key,
                    },
                ));
            }
        }
        r
    }

    fn web_rows(&self, inbox: &Inbox, rule: &Rule, now: i64, rows: &mut Vec<Row>) {
        for status in self.web.display(inbox) {
            let key = website_key(&status.address);
            let category = if status.calendar { "日历" } else { "网页" };
            let mut r = row(&key, &status.label, category);
            let running = self.web.running(&status.address, false);
            let c = &mut r.connection;
            c.configured = true;
            c.connected = status.last_success > 0;
            c.automatic = status.active;
            c.last_attempt_at = status.last_attempt.max(0);
            c.last_success_at = status.last_success.max(0);
            c.current_coverage = status.coverage == "CURRENT";
            c.recent_health = if !status.active {
                Health::Paused
            } else if running {
                Health::Checking
            } else {
                match status.health.as_str() {
                    "HEALTHY" if c.current_coverage => Health::Healthy,
                    "PAUSED" => Health::Paused,
                    "ATTENTION" | "CHECKING" => Health::Attention,
                    _ => Health::Unknown,
                }
            };
            r.next_check = if status.active {
                onward(status.next_check, now)
            } else {
                0
            };
            if running {
                r.line("正在检查来源…");
            }
            r.line(&status.text);
            if status.active {
                match status.coverage.as_str() {
                    "PREVIOUS" => r.line("上次成功检查的是先前范围。"),
                    "PARTIAL" => r.line("仍有部分内容待检查。"),
                    _ => {}
                }
            }
            if status.active {
                r.controls.push(Control::new(
                    format!("检查{category}"),
                    self.live() && !running,
                    Operation::RecheckWeb(key.clone()),
                ));
            } else {
                r.controls
                    .push(draft("设置汇入", format!("恢复{category}汇入")));
            }
            r.controls
                .push(Control::new("移除来源", true, Operation::RemoveFeed(key)));
            rows.push(r);
        }
        let enabled = rule.sources.contains("IMPORT");
        for site in feeds::pending(inbox) {
            let mut r = row(
                format!("website:pending:{}", site.id),
                &site.publisher,
                "待接入网页",
            );
            let running = self.web.running(&site.address, true);
            r.connection.configured = true;
            r.connection.recent_health = if !enabled {
                Health::Paused
            } else if running {
                Health::Checking
            } else if !site.problem.is_empty() {
                Health::Attention
            } else {
                Health::Unknown
            };
            r.next_check = if enabled { onward(site.next, now) } else { 0 };
            if running {
                r.line("正在核对网页…");
            }
            r.line(&site.summary(enabled));
            r.line(&site.scope.summary());
            if enabled {
                r.controls.push(Control::new(
                    "重试",
                    self.live() && !running,
                    Operation::Retry(site.id.clone()),
                ));
            }
            r.controls.push(Control::new(
                "更正地址",
                true,
                Operation::Correct(site.id.clone()),
            ));
            r.controls
                .push(Control::new("移除", true, Operation::Forget(site.id)));
            rows.push(r);
        }

        let waiting = rules::pending_addresses(inbox);
        if !waiting.is_empty() {
            let mut r = pending_address(false);
            for entry in waiting {
                r.line(&entry.scope.summary());
            }
            rows.push(r);
        }
        if rules::calendar_pending(inbox) {
            rows.push(pending_address(true));
        }
    }
}

fn pending_address(calendar: bool) -> Row {
    let (key, name) = if calendar {
        ("calendar:pending", "日历")
    } else {
        ("web:pending", "网页")
    };
    let mut r = row(key, format!("待接入{name}"), name);
    r.connection.configured = true;
    r.connection.recent_health = Health::Attention;
    r.line("填写来源地址后才能检查。");
    r.controls.push(Control::new(
        format!("填写{name}地址"),
        true,
        Operation::Address(calendar),
    ));
    r
}
