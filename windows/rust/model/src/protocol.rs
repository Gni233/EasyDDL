use crate::{wire::Checked, Tokens};
use regex::Regex;
use serde_json::{json, Value};
use std::{
    collections::HashSet,
    io::{BufRead, BufReader, Read},
    sync::LazyLock,
};

pub(crate) const FORMAT: &str =
    "服务已响应，但未返回可读取的模型内容。请核对 Chat Completions 接口。";
pub(crate) const TOO_LONG: &str = "模型回复过长。";
pub(crate) const CATALOG_FORMAT: &str = "未读到模型列表。可以手动填写模型名称并测试连接。";
pub(crate) const TEST_FORMAT: &str =
    "模型已响应，但回复无法通过 JSON 测试。请检查模型标识和 JSON 输出支持。";
pub(crate) const CATALOG_BYTES: usize = 1_048_576;
pub(crate) const REPLY_BYTES: usize = 128_000;
const STREAM_BYTES: usize = 512_000;

/// Preserve provider defaults except for the DeepSeek JSON modes used by the
/// existing structured tasks. Tool requests use their own harness contract.
pub fn json_request(model: &str, messages: Value, max_tokens: u32) -> Value {
    let mut request = json!({"model":model,"messages":messages,"max_tokens":max_tokens});
    let name = model.to_ascii_lowercase();
    if name.starts_with("cn:deepseek") || name.starts_with("deepseek-") || name == "deepseek" {
        request["thinking"] = json!({"type":"disabled"});
        request["response_format"] = json!({"type":"json_object"});
        request["max_tokens"] = max_tokens.max(2400).into();
    }
    request
}

pub fn test_request(model: &str) -> Value {
    let messages = json!([
        {"role":"system","content":"This is a connection test. Return only this JSON object: {\"ok\":true}."},
        {"role":"user","content":"Test the JSON reply."}
    ]);
    let mut request = json_request(model, messages, 96);
    request["stream"] = false.into();
    request["max_tokens"] = 96.into();
    request
}

/// Decode just the first complete JSON object, even in a Markdown fence or
/// after a reasoning block. Quoted braces, escapes and nesting follow JSON.
pub fn object(reply: &str) -> Result<Value, String> {
    let reply = reply.trim();
    let content = if reply.starts_with('{') {
        reply
    } else if let Some(end) = reply.to_ascii_lowercase().find("</think>") {
        &reply[end + "</think>".len()..]
    } else {
        reply
    };
    let start = content.find('{').ok_or("模型没有返回 JSON 汇入规则。")?;
    let mut values = serde_json::Deserializer::from_str(&content[start..]).into_iter::<Checked>();
    match values.next() {
        Some(Ok(Checked(value))) if value.is_object() => Ok(value),
        Some(Err(e)) if e.is_eof() => Err("模型返回了未完成的汇入规则。".into()),
        _ => Err(FORMAT.into()),
    }
}

pub fn model_ids(reply: &str) -> Result<Vec<String>, String> {
    static INVALID: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"[\s\p{Cc}\p{Cf}]").expect("model identifier"));
    let Checked(response) = serde_json::from_str(reply).map_err(|_| CATALOG_FORMAT)?;
    let rows = response["data"].as_array().ok_or(CATALOG_FORMAT)?;
    let mut seen = HashSet::new();
    let mut ids = Vec::new();
    for id in rows.iter().filter_map(|row| row["id"].as_str()) {
        if !id.is_empty()
            && id.encode_utf16().take(161).count() <= 160
            && !INVALID.is_match(id)
            && seen.insert(id)
        {
            ids.push(id.to_owned());
            if ids.len() == 512 {
                break;
            }
        }
    }
    if ids.is_empty() {
        return Err("服务未列出可选模型。可以手动填写模型名称并测试连接。".into());
    }
    Ok(ids)
}

pub(crate) fn rejects_tools(body: &[u8]) -> bool {
    static PARAM: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?is)\btools?\b|tool_choice|tool.call|function.call").expect("tool parameter")
    });
    static REJECTED: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)unsupported|not supported|does not support|unrecognized|unknown parameter|not allowed").expect("tool rejection")
    });
    let detail = String::from_utf8_lossy(body);
    PARAM.is_match(&detail) && REJECTED.is_match(&detail)
}

pub(crate) fn completion_text(response: &Value) -> Result<String, String> {
    response
        .pointer("/choices/0/message/content")
        .and_then(Value::as_str)
        .filter(|text| !text.trim().is_empty())
        .map(str::to_owned)
        .ok_or_else(|| FORMAT.into())
}

#[derive(Default)]
struct Stream {
    text: String,
    units: usize,
    event: String,
}

impl Stream {
    fn flush(&mut self, usage: &mut Option<Tokens>) -> Result<bool, String> {
        if self.event.is_empty() {
            return Ok(false);
        }
        if self.event.trim() == "[DONE]" {
            return Ok(true);
        }
        let Checked(update) = serde_json::from_str(&self.event).map_err(|_| FORMAT)?;
        self.event.clear();
        if let Some(tokens) = Tokens::from_response(&update) {
            *usage = Some(tokens);
        }
        if !update.is_object() || update.get("error").is_some() {
            return Err(FORMAT.into());
        }
        if let Some(token) = update
            .pointer("/choices/0/delta/content")
            .and_then(Value::as_str)
        {
            self.units += token.encode_utf16().count();
            if self.units > REPLY_BYTES {
                return Err(TOO_LONG.into());
            }
            self.text.push_str(token);
        }
        Ok(false)
    }

    fn line(&mut self, line: &str, usage: &mut Option<Tokens>) -> Result<bool, String> {
        if line.is_empty() {
            return self.flush(usage);
        }
        if let Some(data) = line.strip_prefix("data:") {
            if !self.event.is_empty() {
                self.event.push('\n');
            }
            self.event.push_str(data.strip_prefix(' ').unwrap_or(data));
        }
        Ok(false)
    }
}

/// Bound raw input independently of decoded UTF-16 length, including comments,
/// reasoning chunks and a provider's optional final usage-only event.
pub(crate) fn stream_content(
    input: impl Read,
    usage: &mut Option<Tokens>,
    network: impl Fn(std::io::Error) -> String,
) -> Result<String, String> {
    let mut reader = BufReader::new(input.take((STREAM_BYTES + 1) as u64));
    let mut state = Stream::default();
    let mut line = Vec::new();
    let mut bytes = 0;
    'events: loop {
        line.clear();
        let count = reader.read_until(b'\n', &mut line).map_err(&network)?;
        if count == 0 {
            state.flush(usage)?;
            break;
        }
        bytes += count;
        if bytes > STREAM_BYTES {
            return Err(TOO_LONG.into());
        }
        let text = std::str::from_utf8(&line).map_err(|_| FORMAT)?;
        let text = text
            .strip_suffix("\r\n")
            .or_else(|| text.strip_suffix('\n'))
            .unwrap_or(text);
        for part in text.split('\r') {
            if state.line(part, usage)? {
                break 'events;
            }
        }
    }
    if state.text.trim().is_empty() {
        return Err(FORMAT.into());
    }
    Ok(state.text)
}
