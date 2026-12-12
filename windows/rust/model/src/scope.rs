//! Local binding and validation for a single preselected scope.
use crate::{
    guidance, object,
    tasks::{context_guide, structured},
    Configuration, DesktopModel,
};
use easyddl_rules::{normalize, redact, InstructionMemory, Scope};
use serde_json::Value;

pub(crate) fn replacement_requested(instruction: &str) -> bool {
    pattern!(r"(?:取消|清除|清空|去掉|删除|移除|解除|不再)[^，。；;]{0,18}(?:排除|屏蔽|过滤词)|(?:只|仅)\s*(?:排除|屏蔽)|(?:排除词|过滤词)[^，。；;]{0,12}(?:改为|改成|清空|取消)").is_match(instruction)
}

pub(crate) fn exclusions(
    proposed: &[String],
    previous: &[String],
    instruction: &str,
    replace: bool,
) -> Result<Vec<String>, String> {
    let text = normalize(instruction);
    let mut kept = if replace {
        Vec::new()
    } else {
        previous.to_owned()
    };
    for word in proposed {
        let normalized = normalize(word);
        if !previous.iter().any(|known| normalize(known) == normalized)
            && !text.contains(&normalized)
        {
            return Err("排除词需要来自汇入要求或之前的规则。".into());
        }
        if !kept.iter().any(|known| normalize(known) == normalized) {
            kept.push(word.clone());
        }
    }
    if kept.len() > 8 {
        return Err("每个范围最多可保存 8 个排除词。".into());
    }
    Ok(kept)
}

pub(crate) fn scope_reply(
    value: &Value,
    current: Option<&Scope>,
    text: &str,
    replace: bool,
) -> Result<Scope, String> {
    let fields = value.as_object().ok_or("模型未返回可用的来源范围。")?;
    if fields.contains_key("unsupported") {
        return Err("请说明要修改的类别、关键词或排除词。".into());
    }
    if fields.keys().any(|name| {
        !matches!(
            name.as_str(),
            "kinds" | "keywords" | "excludedKeywords" | "topicKeywords"
        )
    }) {
        return Err("模型返回了该来源范围之外的设置。".into());
    }
    let mut scope = Scope::from_json(value)?;
    let previous = current.map_or(&[][..], |c| c.excluded_keywords.as_slice());
    scope.excluded_keywords = exclusions(
        &scope.excluded_keywords,
        previous,
        text,
        fields.contains_key("excludedKeywords") && replace,
    )?;
    if let Some(current) = current {
        if scope.kinds.contains("OTHER") && !fields.contains_key("topicKeywords") {
            scope.topic_keywords.clone_from(&current.topic_keywords);
        }
        scope.require_all_keywords = current.require_all_keywords && !scope.keywords.is_empty();
    }
    scope.validate()?;
    Ok(scope)
}

pub fn scope_with(
    name: &str,
    text: &str,
    current: &Scope,
    memory: &InstructionMemory,
    mut complete: impl FnMut(Value) -> Result<String, String>,
) -> Result<Scope, String> {
    if text.trim().is_empty() || text.encode_utf16().count() > 1000 {
        return Err("请输入 1 至 1000 字的规则要求。".into());
    }
    if current.calendar {
        return Err("这个来源按日历汇入，请从网页与日历管理对应来源。".into());
    }
    let mut data = memory.model_context();
    data["instruction"] = redact(text).into();
    data["current"] = crate::wire::public(current.json());
    let guide = context_guide(
        &format!(
            "{}\nUse confirmedHistory only to resolve references in the current instruction.",
            guidance::SCOPE
        ),
        memory,
    );
    let reply = object(&complete(structured(name, &guide, &data.to_string(), 700))?)?;
    scope_reply(&reply, Some(current), text, replacement_requested(text))
}

impl DesktopModel {
    /// The caller binds this preview only to the already selected source.
    pub fn adjust_scope(
        &self,
        config: &Configuration,
        text: &str,
        current: &Scope,
        memory: &InstructionMemory,
    ) -> Result<Scope, String> {
        scope_with(&config.model, text, current, memory, |request| {
            self.complete(config, request)
        })
    }
}
