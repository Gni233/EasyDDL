use super::*;
use easyddl_actions::{self as actions, Connection, CoverageQuery, NamedSource};
use std::collections::BTreeSet;

fn includes(query: &CoverageQuery, source: &str) -> bool {
    query.targets.is_empty()
        || query.shows(source)
        || match source {
            "QQ" | "WECHAT" | "APP" => query.shows("NOTIFICATIONS"),
            "UCAS" | "CHAOXING" => query.shows("COURSES"),
            _ => false,
        }
}

fn group_text(route: &Rule, source: &str) -> String {
    let groups = route.groups(source);
    if route.current_qq_courses {
        "本学期课程群".into()
    } else if groups.is_empty() {
        "规则覆盖的群聊".into()
    } else {
        one_line(&groups.join("、"), 24)
    }
}

fn history_button(draft: Draft, source: &str, index: usize, route: &Rule, full: bool) -> Draft {
    let platform = source_name(source);
    let scope = group_text(route, source);
    let verb = if full { "完整补查" } else { "补查" };
    draft.with(
        format!("{verb}{platform} · {scope}"),
        ActionKind::Inspect,
        Op::History {
            source: source.to_string(),
            index,
            full,
            route: Arc::new(route.clone()),
        },
    )
}

pub(super) fn range(now: i64) -> String {
    let Some(today) = day(now) else {
        return "近 4 个月".into();
    };
    let start = easyddl_channels::homework_start(today, None);
    format!("{start} 至 {today}")
}

impl Conversation {
    fn connected(&self, key: &str) -> bool {
        self.connections.iter().any(|c| c.key == key && c.connected)
    }
    fn course_control(&self, draft: Draft) -> Draft {
        if self.connected("course:UCAS") {
            draft.host("核对国科大在线", Effect::Recheck("UCAS".into()))
        } else {
            draft.host("登录国科大在线", Effect::LoginUcas)
        }
    }
    fn notifications_ready(&self) -> bool {
        self.connections
            .iter()
            .any(|c| c.connected && c.automatic && c.key.starts_with("notification:"))
    }
    fn offer_notifications(&self, mut draft: Draft) -> Draft {
        if self.history_only {
            draft.reply.text.push('\n');
            draft.reply.text.push_str(easyddl_channels::MANUAL_CHAT);
            draft
        } else {
            draft.host("授权通知访问", Effect::Notifications)
        }
    }
    fn addresses(&self, draft: Draft, inbox: &Inbox) -> Draft {
        let mut result = draft;
        if !rules::pending_addresses(inbox).is_empty() {
            result = result.host("填写网页地址", Effect::SourceAddress { calendar: false });
        }
        if rules::calendar_pending(inbox) {
            result = result.host("填写日历地址", Effect::SourceAddress { calendar: true });
        }
        result
    }
    fn connection_rows(&self, inbox: &Inbox, query: &CoverageQuery) -> Vec<Connection> {
        let rule = Rule::from_inbox(inbox);
        let mut rows = vec![];
        let mut add = |source: &str, key: String, label: String, active: bool| {
            if !includes(query, source) {
                return;
            }
            if let Some(row) = self.connections.iter().find(|row| row.key == key) {
                if row.configured || !query.targets.is_empty() {
                    rows.push(row.clone());
                }
            } else if active && !rules::implicit_inbox_defaults(inbox) {
                rows.push(Connection {
                    key,
                    label,
                    configured: true,
                    automatic: true,
                    ..Default::default()
                });
            }
        };
        add(
            "UCAS",
            "course:UCAS".into(),
            "国科大在线".into(),
            rule.course_homework("UCAS") || rule.uses_automatic_qq_courses(),
        );
        for source in ["WECHAT", "QQ"] {
            add(
                source,
                format!("notification:{source}"),
                source_name(source).into(),
                !rule.chat_routes(source).is_empty(),
            );
        }
        for (identity, binding) in &rule.applications {
            add(
                "APP",
                rules::application_key(identity),
                binding.label.clone(),
                true,
            );
        }
        for address in target::feeds(inbox) {
            add(
                if rule.calendar_feed(address) {
                    "CALENDAR"
                } else {
                    "WEB"
                },
                rules::website_key(address),
                target::website_label(&rule, address),
                rule.uses_web(address),
            );
        }
        if query.targets.is_empty() {
            for connection in self.connections.iter().filter(|r| r.configured) {
                if !rows.iter().any(|r| r.key == connection.key) {
                    rows.push(connection.clone());
                }
            }
        }
        rows
    }

    pub(super) fn coverage(&self, inbox: &Inbox, query: &CoverageQuery, now: i64) -> Response {
        let rows = self.connection_rows(inbox, query);
        let active = rows.iter().any(|c| c.configured);
        let rule = Rule::from_inbox(inbox);
        let mut text = if !active && !query.targets.is_empty() {
            "还没有设置所询问的汇入来源。".into()
        } else {
            actions::brief(now, &rows)
        };
        if query.targets.is_empty() && active {
            if let Ok(stats) = actions::statistics(inbox, now, &rows) {
                text.push_str(&format!(
                    "\n本周新增 {} 项，收录 {} 条原文。",
                    stats.week_new_items, stats.week_originals
                ));
                if !stats.week_coverage_complete {
                    text.push_str("仅统计已有记录的时段。");
                }
            }
        }
        if query.diagnosing {
            text.push('\n');
            text.push_str(actions::COVERAGE_LIMIT);
        }
        if query.targets.is_empty() || query.shows("WEB") {
            let pending = easyddl_feeds::pending(inbox);
            for source in pending.iter().take(4) {
                text.push('\n');
                text.push_str(&source.summary(rule.uses_source("IMPORT")));
            }
        }
        let mut draft = Draft::answer(text);
        if !active {
            draft = draft.host(
                "填入示例",
                Effect::Compose {
                    context: Context::General,
                    text: INTAKE_EXAMPLE.into(),
                },
            );
        }
        if includes(query, "UCAS")
            && rows.iter().any(|c| {
                c.key == "course:UCAS"
                    && c.configured
                    && (!c.connected || !query.targets.is_empty())
            })
        {
            draft = self.course_control(draft);
        }
        let notify = rows
            .iter()
            .any(|r| r.configured && r.key.starts_with("notification:") && r.automatic)
            || !rule.applications.is_empty() && includes(query, "APP");
        if notify && !self.notifications_ready() {
            draft = self.offer_notifications(draft);
        }
        if active && query.targets.is_empty() {
            draft = draft.host("检查全部", Effect::Recheck("ALL".into()));
        }
        for source in ["WECHAT", "QQ"] {
            if !includes(query, source) || query.targets.is_empty() && !query.diagnosing {
                continue;
            }
            for (index, route) in rule.chat_routes(source).iter().enumerate() {
                if rules::implicit_inbox_defaults(inbox) {
                    continue;
                }
                draft = history_button(draft, source, index, route, query.diagnosing);
            }
            if rule.uses_source(source) && !rules::implicit_inbox_defaults(inbox) {
                draft = draft.host(
                    format!("打开{}", source_name(source)),
                    Effect::OpenChat(source.into()),
                );
            }
        }
        draft = self.addresses(draft, inbox);
        let source = if query.targets.len() == 1 {
            query.targets.first().map_or("", |s| source_name(s))
        } else {
            ""
        };
        Ok(draft
            .host("查看来源", Effect::Sources)
            .host(
                "核对一条原文",
                Effect::Compose {
                    context: Context::General,
                    text: format!("核对{source}原文："),
                },
            )
            .page(0))
    }

    pub(super) fn named(&self, inbox: &Inbox, named: &NamedSource, now: i64) -> Response {
        let rule = Rule::from_inbox(inbox);
        let name = named.heading();
        let at = actions::recent_source_original(inbox, named);
        let mut text = format!(
            "{name}\n{}",
            if at <= 0 {
                "暂无可核对的原文。".into()
            } else {
                format!("最近收录 · {}", when(at))
            }
        );
        let key = if named.chat() {
            format!("notification:{}", named.source)
        } else {
            named.key()
        };
        if let Some(row) = self.connections.iter().find(|r| r.key == key) {
            text.push_str(&format!("\n汇入状态 · {}", row.health(now).label()));
            if row.last_success_at > 0 {
                text.push_str(&format!("\n最近成功核对 · {}", when(row.last_success_at)));
            }
        }
        let mut draft = Draft::answer(text);
        if named.chat() {
            let routes = rule.chat_routes(&named.source);
            let for_group = rule.chat_routes_for_group(&named.source, &named.identity);
            let mut found = false;
            for (index, route) in routes.iter().enumerate() {
                if !named.chat_platform() && !for_group.contains(route) {
                    continue;
                }
                if named
                    .kind
                    .as_ref()
                    .is_some_and(|k| !route.kinds.contains(k))
                {
                    continue;
                }
                draft
                    .reply
                    .text
                    .push_str(&format!("\n汇入范围 · {}", route.filter_scope().summary()));
                draft = history_button(draft, &named.source, index, route, true);
                found = true;
            }
            if !found {
                draft.reply.text.push_str("\n当前没有匹配的群聊汇入范围。");
            }
            if found && !self.notifications_ready() {
                draft = self.offer_notifications(draft);
            }
            if found && named.chat_platform() && !self.history_only {
                draft = draft.host("重新核对系统通知", Effect::Recheck(named.source.clone()));
            }
            draft = draft.host(
                format!("打开{}", source_name(&named.source)),
                Effect::OpenChat(named.source.clone()),
            );
        } else if named.source == "APP" {
            if let Some(binding) = rule.applications.get(&named.identity) {
                draft
                    .reply
                    .text
                    .push_str(&format!("\n汇入范围 · {}", binding.scope.summary()));
                if !self.connected(&key) {
                    draft = self.offer_notifications(draft);
                }
                if !self.history_only {
                    draft = draft.host("重新核对应用通知", Effect::Recheck(named.identity.clone()));
                }
            } else {
                draft.reply.text.push_str("\n该应用当前未接入。");
            }
        } else if rule.uses_web(&named.identity) {
            draft.reply.text.push_str(&format!(
                "\n汇入范围 · {}",
                rule.for_web(&named.identity).filter_scope().summary()
            ));
            draft = draft.host("重新核对网页", Effect::Recheck(named.identity.clone()));
        } else {
            draft.reply.text.push_str("\n该网页当前未接入或已暂停。");
        }
        Ok(draft.host("查看来源", Effect::Sources).page(0))
    }

    /// A direct history request still stops at the native confirmation sheet.
    pub(super) fn history_request(
        &self,
        inbox: &Inbox,
        text: &str,
        now: i64,
    ) -> Result<Option<Draft>, String> {
        let text = normalized(text);
        if !rx!(r"^(?:请|帮我|我想)?(?:补查|检查|核对|重新检查|重新核对|完整补查|补收|查一下|查看|扫描|搜索)").is_match(&text)
            ||!rx!(r"历史|群消息|群聊记录|补查|补收|聊天记录|近[4四]个月").is_match(&text){return Ok(None);}
        let mut platforms = Vec::new();
        if text.contains("微信") {
            platforms.push("WECHAT");
        }
        if text.contains("qq") {
            platforms.push("QQ");
        }
        if platforms.is_empty() {
            return Ok(None);
        }
        let full = rx!(r"完整|全部|近[4四]个月|重新|全量").is_match(&text);
        let rule = Rule::from_inbox(inbox);
        let mut draft = Draft::new(
            ReplyKind::Choice,
            format!(
                "请选择要核对的群聊范围。首次完整检查覆盖 {}，开始前还会请你确认。",
                range(now)
            ),
        );
        for source in platforms {
            for (index, route) in rule.chat_routes(source).iter().enumerate() {
                if rules::implicit_inbox_defaults(inbox) {
                    continue;
                }
                draft = history_button(draft, source, index, route, full);
            }
        }
        if draft.options.is_empty() {
            draft = Draft::answer("请先设置要汇入的群聊范围。").host(
                "填入示例",
                Effect::Compose {
                    context: Context::General,
                    text: INTAKE_EXAMPLE.into(),
                },
            );
        }
        Ok(Some(draft.host("查看来源", Effect::Sources).page(0)))
    }

    pub(super) fn after_rules(
        &self,
        inbox: &Inbox,
        mut draft: Draft,
        changed: &BTreeSet<String>,
        semester: bool,
        now: i64,
    ) -> Draft {
        let rule = Rule::from_inbox(inbox);
        if (changed.contains("CHAOXING")
            || semester
            || changed.contains("QQ") && rule.uses_automatic_qq_courses())
            && (rule.course_homework("UCAS") || rule.uses_automatic_qq_courses())
        {
            if !self.connected("course:UCAS") && rule.course_homework("UCAS") {
                draft
                    .reply
                    .text
                    .push_str(" 登录国科大在线后，我会自动核对本学期的作业。");
            }
            draft = self.course_control(draft);
        }
        let chats = ["WECHAT", "QQ"]
            .into_iter()
            .filter(|source| {
                (changed.contains(*source) || semester) && !rule.chat_routes(source).is_empty()
            })
            .collect::<Vec<_>>();
        if (!chats.is_empty() || changed.contains("APP") && !rule.applications.is_empty())
            && !self.notifications_ready()
        {
            draft = self.offer_notifications(draft);
        }
        if !chats.is_empty() {
            let names = chats
                .iter()
                .map(|s| source_name(s))
                .collect::<Vec<_>>()
                .join("和");
            draft.reply.text.push_str(&format!(
                "\n{names}的群消息还没补查。建议先查 {}，确认范围后再开始。",
                range(now)
            ));
            for &source in &chats {
                for (index, route) in rule.chat_routes(source).iter().enumerate() {
                    draft = history_button(draft, source, index, route, true);
                }
            }
            // Opening a chat client is already available in its source details.
            // Keep this first reply focused on the checks that actually import work.
        }
        if changed.contains("IMPORT") {
            draft = self.addresses(draft, inbox);
            if let [address] = target::feeds(inbox).as_slice() {
                if rule.uses_web(address) {
                    draft = draft.host("核对网页", Effect::Recheck((*address).into()));
                }
            }
        }
        draft
    }
}
