use crate::{
    detail, edit, imports, memory, query::AgendaQuery, saved, sources, syntax::*, Context,
    Conversation, Draft, Effect, Inbox, Response, INTAKE_EXAMPLE,
};

fn usage(raw: &str) -> bool {
    if raw.encode_utf16().count() > 160 {
        return false;
    }
    let text = raw.split_whitespace().collect::<String>();
    rx!(concat!(
        r"^(?:(?:请问|我想知道|(?:帮我)?(?:查看一下|查一下|看一下|查看|查询|看看|看下|查))?(?:我的|(?:easyddl|轻松汇)的)?",
        r"(?:(?:今天|今日|近[7七]天|最近[7七]天|最近一次(?:请求)?|刚才(?:那次)?|这次)的?)?",
        r"(?:模型(?:调用)?(?:用量|消耗)|(?:模型)?token(?:用量|消耗))(?:是多少|多少)?",
        r"|(?:请问|我想知道|帮我查一下)?(?:我|easyddl|轻松汇)?(?:今天|今日|近[7七]天|最近[7七]天|最近一次(?:请求)?|刚才(?:那次)?|这次)?",
        r"(?:(?:当前|这个)?模型)?(?:已经)?(?:用掉|花掉|消耗|花|用)了?多少个?token)$"
    )).is_match(trim_end(&text))
}

fn appearance(raw: &str) -> bool {
    rx!(r"^(?:(?:请|帮我|把|将|给|我想|希望|让|easyddl|轻松汇|的|整个)\s*)*(?:界面|主题|外观|配色|背景(?:色)?|字体|色系|主题色).*?(?:改|变|换|设|调整|调成|用|颜色|色系|风格)").is_match(raw)
}

impl Conversation {
    pub(crate) fn route(
        &self,
        inbox: &mut Inbox,
        raw: &str,
        context: Context,
        now: i64,
    ) -> Response {
        let limit = if matches!(context, Context::Deadline(_)) {
            200
        } else {
            1000
        };
        if context == Context::General {
            if let Some(body) = imports::pasted_body(raw) {
                return imports::manual(inbox, "IMPORT", "", body, "", now);
            }
            if raw.encode_utf16().count() <= 13_020 {
                if let Some(draft) = sources::probe_request(inbox, raw, now)? {
                    return Ok(draft);
                }
            }
        }
        if raw.is_empty() || raw.encode_utf16().count() > limit {
            return Err(format!("请输入 1 至 {limit} 字的要求。"));
        }
        if now <= 0 || day(now).is_none() {
            return Err("无法读取当前日期，请核对系统时间。".into());
        }
        let scope = match context {
            Context::General => None,
            Context::Item(id) => {
                memory::checked_ref(inbox, id)?;
                Some(id)
            }
            Context::Deadline(id) => return edit::direct_deadline(inbox, id, raw, now),
        };
        let text = normalized(raw);
        if scope.is_none() {
            // A supported school portal question precedes any agenda or group
            // interpretation. Looking for *already imported* lectures stays local.
            if let Some(request) = easyddl_lectures::local_at(raw, now) {
                return Ok(imports::start(request, false));
            }
            if easyddl_lectures::campus_lecture_request(raw) {
                return Err("请核对讲座系列与查询的日期范围。".into());
            }
            if appearance(&text) {
                return Err("开启 Agent 后，可以在这里调整外观。".into());
            }
        }
        if usage(&text) {
            return Ok(Draft::answer("模型用量").effect(Effect::ModelUsage));
        }
        if rx!(
            r"^(?:请|帮我)?\s*(?:回到|返回|继续)(?:刚才的?|上次的?)?查询(?:结果|清单)?[。?？!！]?$"
        )
        .is_match(&text)
        {
            return crate::query::return_to_query(inbox, now);
        }
        if let Some(draft) = edit::duplicates(inbox, raw, scope, now)? {
            return Ok(draft);
        }
        if scope.is_none() {
            if text == normalized(INTAKE_EXAMPLE) {
                return sources::rule_preview(self, inbox, raw, now);
            }
            if let Some(draft) = saved::command(inbox, raw, now)? {
                return Ok(draft);
            }
            if saved::memory_request(raw) {
                return sources::rule_preview(self, inbox, raw, now);
            }
            if let Some(draft) = self.source_command(inbox, raw, now)? {
                return Ok(draft);
            }
        }
        if let Some(draft) = detail::question(inbox, raw, scope, now)? {
            return Ok(draft);
        }
        if scope.is_none() {
            if let Some(draft) = detail::submission_question(inbox, raw, now)? {
                return Ok(draft);
            }
        }
        if let Some(draft) = edit::item_action(inbox, scope, raw, now)? {
            return Ok(draft);
        }
        if let Some(draft) = edit::follow_deadline(inbox, scope, raw, now)? {
            return Ok(draft);
        }
        if scope.is_some() {
            return Err(detail::HELP.into());
        }
        if let Some(draft) = edit::bulk(inbox, raw, now)? {
            return Ok(draft);
        }
        if let Some(query) = AgendaQuery::read(inbox, raw, now)? {
            let observe = !rx!(r"^(?:那|换成|改查|只看|再看|接着|继续)|上次|刚才").is_match(&text);
            return query.present(inbox, now, observe);
        }
        if rx!(r"^(?:帮助|怎么用|你能做什么|你会做什么|可以做什么|有哪些功能|help)[?。!]*$")
            .is_match(&text)
        {
            return Ok(Draft::answer("可以查询本机事项，核对来源与截止时间，或先预览再修改规则。粘贴原文时，请在末尾另起一行写「自动处理」。")
                .host("填入示例",Effect::Compose{context:Context::General,text:INTAKE_EXAMPLE.into()})
                .host("查询本周作业",Effect::Compose{context:Context::General,text:"这周还有哪些作业".into()})
                .host("查看来源",Effect::Sources));
        }
        sources::rule_preview(self, inbox, raw, now)
    }
}
