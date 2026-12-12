mod structured;
use super::*;
use crate::{
    protocol::{stream_content, CATALOG_BYTES, REPLY_BYTES},
    transport::network,
};
use serde_json::{json, Value};
use std::{
    fs,
    io::{BufRead, BufReader, Read, Write},
    net::TcpListener,
    path::PathBuf,
    sync::atomic::{AtomicU64, Ordering},
    thread,
    time::{Duration, Instant},
};

struct Fixture(PathBuf);

impl Fixture {
    fn new() -> Self {
        static SERIAL: AtomicU64 = AtomicU64::new(0);
        let path = std::env::temp_dir().join(format!(
            "easyddl-model-test-{}-{}",
            std::process::id(),
            SERIAL.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir(&path).unwrap();
        Self(path)
    }

    fn model(&self) -> DesktopModel {
        DesktopModel::new(&self.0)
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        if self.0.parent() == Some(std::env::temp_dir().as_path())
            && self
                .0
                .file_name()
                .is_some_and(|n| n.to_string_lossy().starts_with("easyddl-model-test-"))
        {
            let _ = fs::remove_dir_all(&self.0);
        }
    }
}

/// The only credential ever used by this module is a throwaway test string.
const MOCK_KEY: &str = "synthetic-local-fixture";
struct Observed {
    request: String,
    body: Value,
    bearer: bool,
    accept: String,
}

fn serve(
    status: u16,
    mime: &str,
    extra: &str,
    reply: &str,
) -> (String, thread::JoinHandle<Observed>) {
    let server = TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let url = format!("http://{}", server.local_addr().unwrap());
    let response = format!("HTTP/1.1 {status} fixture\r\nContent-Type: {mime}\r\n{extra}Content-Length: {}\r\nConnection: close\r\n\r\n{reply}", reply.len());
    let observed = thread::spawn(move || {
        server.set_nonblocking(true).unwrap();
        let until = Instant::now() + Duration::from_secs(8);
        let mut stream = loop {
            match server.accept() {
                Ok((stream, _)) => break stream,
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock && Instant::now() < until => {
                    thread::park_timeout(Duration::from_millis(2));
                }
                Err(_) => panic!("local fixture was not reached"),
            }
        };
        stream.set_nonblocking(false).unwrap();
        stream
            .set_read_timeout(Some(Duration::from_secs(6)))
            .unwrap();
        let mut reader = BufReader::new(&mut stream);
        let mut request = String::new();
        reader.read_line(&mut request).unwrap();
        let mut count = 0;
        let mut bearer = false;
        let mut accept = String::new();
        loop {
            let mut line = String::new();
            assert_ne!(reader.read_line(&mut line).unwrap(), 0);
            if line.trim().is_empty() {
                break;
            }
            let (name, value) = line.split_once(':').unwrap();
            match name.to_ascii_lowercase().as_str() {
                "content-length" => count = value.trim().parse::<usize>().unwrap(),
                "authorization" => {
                    assert!(value.trim() == format!("Bearer {MOCK_KEY}"));
                    bearer = true;
                }
                "accept" => accept = value.trim().to_owned(),
                _ => {}
            }
        }
        let mut bytes = vec![0; count];
        reader.read_exact(&mut bytes).unwrap();
        let body = if count == 0 {
            Value::Null
        } else {
            serde_json::from_slice(&bytes).unwrap()
        };
        let _ = stream.write_all(response.as_bytes());
        Observed {
            request: request.trim().into(),
            body,
            bearer,
            accept,
        }
    });
    (url, observed)
}

fn reply(content: &str) -> String {
    json!({"choices":[{"message":{"role":"assistant","content":content}}],
        "usage":{"prompt_tokens":104,"completion_tokens":9,"total_tokens":113}})
    .to_string()
}

fn temporary_config(url: &str) -> Configuration {
    Configuration::draft(url, "fixture", "").unwrap()
}

#[test]
fn endpoint_preserves_java_identity_and_rejects_unsafe_origins() {
    for (base, expected) in [
        (
            " https://example.test/ ",
            "https://example.test/v1/chat/completions",
        ),
        (
            "https://example.test/openai/v2///",
            "https://example.test/openai/v2/chat/completions",
        ),
        ("http://[::1]:9898", "http://[::1]:9898/v1/chat/completions"),
        (
            "http://127.0.0.1/v1/chat/completions/",
            "http://127.0.0.1/v1/chat/completions",
        ),
        (
            "http://LOCALHOST:8787",
            "http://LOCALHOST:8787/v1/chat/completions",
        ),
    ] {
        assert_eq!(endpoint(base).unwrap(), expected);
        assert_eq!(endpoint(expected).unwrap(), expected);
    }
    for invalid in [
        "http://example.test",
        "http://127.0.0.2",
        "http://127.1",
        "http://localhost.",
        "http://%6cocalhost",
        "http://2130706433",
        "http://127.0.0.1@example.test",
        "https://@example.test",
        "https://user@host.test",
        "https://host.test?x",
        "https://host.test/v1#frag",
        "https://host.test/%",
        "https://host.test:0",
        "https://host.test:90000",
        "https://bad name.test",
        "file:///example.test",
        "http:///localhost",
        "http:localhost",
        "https://host.test\\@localhost",
        "http://localhost\n.example.test",
        "",
        "api.example.test",
    ] {
        assert!(endpoint(invalid).is_err(), "invalid address accepted");
    }
    let target = "https://MODEL.test:443/tenant%2Fteam/v1/chat/completions";
    assert_eq!(endpoint(target).unwrap(), target);
    assert_eq!(
        models_endpoint(target).unwrap(),
        "https://MODEL.test:443/tenant%2Fteam/v1/models"
    );
    assert!(models_endpoint("https://model.test/v1").is_err());
    let client = DesktopModel::new("fixture");
    assert!(client
        .key_file(target)
        .ends_with("model-f1205c0348406a9bea1124ceb61d9043.dpapi"));
}

#[test]
fn settings_preserve_java_properties_dpapi_and_rollback_on_write_failure() {
    let dir = Fixture::new();
    let model = dir.model();
    assert_eq!(model.configuration().unwrap(), Configuration::default());
    assert!(!model.configuration().unwrap().configured());
    fs::write(dir.0.join("model.properties"),
        "#EasyDdl model settings\nendpoint=https\\://MODEL.test\\:443/tenant%2Fteam/v1/chat/completions\nmodel=cn\\:deepseek-\\u6d4b\\u8bd5\n").unwrap();
    let legacy = model.configuration().unwrap();
    assert_eq!(legacy.model, "cn:deepseek-测试");
    assert!(legacy.matches_address("https://MODEL.test:443/tenant%2Fteam/v1/"));
    assert!(!legacy.matches_address("https://other.test"));
    assert!(model.configure(&legacy.endpoint, " ", "", false).is_err());
    assert!(model
        .configure(&legacy.endpoint, "test", "x\n", false)
        .is_err());
    assert!(model
        .configure(&legacy.endpoint, "test", &"a".repeat(2049), false)
        .is_err());
    assert!(model
        .configure(&legacy.endpoint, &"🚀".repeat(81), "", false)
        .is_err());
    model
        .configure(&legacy.endpoint, "  fixture  ", MOCK_KEY, false)
        .unwrap();
    let saved = model.configuration().unwrap();
    assert_eq!(saved.model, "fixture");
    assert!(model.has_key(&saved));
    assert!(model.matches_configuration(&saved));
    assert!(!model.matches_configuration(&legacy));
    for entry in fs::read_dir(&dir.0).unwrap() {
        let bytes = fs::read(entry.unwrap().path()).unwrap();
        assert!(!bytes
            .windows(MOCK_KEY.len())
            .any(|part| part == MOCK_KEY.as_bytes()));
    }
    assert!(
        model
            .draft_secret(&saved.endpoint, "", false)
            .unwrap()
            .as_str()
            == MOCK_KEY
    );
    assert!(model
        .draft_secret(&saved.endpoint, "", true)
        .unwrap()
        .is_empty());
    assert!(model
        .draft_secret("https://other.test/v1/chat/completions", "", false)
        .unwrap()
        .is_empty());
    model
        .configure(&saved.endpoint, "changed", "", false)
        .unwrap();
    assert!(model.has_key(&saved));
    assert!(model
        .connection_settings(&saved)
        .is_err_and(|e| e.contains("设置已变化")));
    let file = dir.0.join("model.properties");
    fs::remove_file(&file).unwrap();
    fs::create_dir(&file).unwrap();
    assert!(model
        .configure(&saved.endpoint, "failed", "", true)
        .is_err());
    assert!(easyddl_osbridge::read_key(&model.key_file(&saved.endpoint)).unwrap() == MOCK_KEY);
    fs::remove_dir(file).unwrap();
    model
        .configure(&saved.endpoint, "changed", "", true)
        .unwrap();
    assert!(!model.has_key(&saved));
}

#[test]
fn prompt_edit_restore_tone_and_approved_effort_match_java() {
    let dir = Fixture::new();
    let model = dir.model();
    assert_eq!(model.read_prompt().unwrap(), DEFAULT_PROMPT);
    assert_eq!(model.tone(), Tone::Brisk);
    assert!(model.effective_prompt().contains("65/100"));
    model.save_tone(Tone::Default).unwrap();
    assert_eq!(model.effective_prompt(), DEFAULT_PROMPT);
    model.save_prompt("  回答我。\n默认活泼度为 65/100。用轻快、随和的口语，先说结果或下一步，语气词点到为止。\n保留这行。 ").unwrap();
    assert_eq!(model.effective_prompt(), "回答我。\n保留这行。");
    model.save_tone(Tone::Tool).unwrap();
    assert!(model.effective_prompt().contains("用表格"));
    assert!(model.save_prompt(&"🙂".repeat(4001)).is_err());
    let mut request =
        json!({"messages":[{"role":"system","content":"必须保留的任务格式"}],"temperature":0.1});
    apply_to_structured_request(&mut request, &model.effective_prompt()).unwrap();
    assert!(request["messages"][0]["content"]
        .as_str()
        .unwrap()
        .ends_with("必须保留的任务格式"));
    assert!(
        apply_to_structured_request(&mut json!({"messages":[{"role":"user"}]}), "fixture").is_err()
    );
    model.save_prompt(DEFAULT_PROMPT).unwrap();
    assert!(!dir.0.join("agent-prompt.txt").exists());
    assert_eq!(model.read_prompt().unwrap(), DEFAULT_PROMPT);
    assert!(AgentEffort::depth_requested("请深入排查"));
    assert!(AgentEffort::depth_requested("提高这次思考强度"));
    assert!(!AgentEffort::depth_requested("不要深入排查"));
    assert!(!AgentEffort::depth_requested("请告诉我作业"));
    assert!(AgentEffort::parse("unlimited").is_err());
    for (name, tokens) in [("high", 4096), ("xhigh", 8192), ("max", 8192)] {
        AgentEffort::parse(name).unwrap().apply(&mut request);
        assert_eq!(request["reasoning_effort"], name);
        assert_eq!(request["max_tokens"], tokens);
        assert!(request.get("temperature").is_none());
    }
}

#[test]
fn usage_recognition_is_read_only_and_unicode_aware() {
    for question in [
        "模型用量",
        "看看轻松汇的模型用量",
        "查一下今天的 Token 用量",
        "今天用了多少 Token？",
        "我今天消耗了多少个 ＴＯＫＥＮ？",
        "近七天用了多少token",
        "刚才那次模型用掉了多少 Token",
        "最近一次请求花了多少 token",
    ] {
        assert!(requests_report(question), "{question}");
    }
    for other in [
        "汇入群里的模型用量公告",
        "问班长今天用了多少 Token",
        "把作业标题统一为模型用量",
        "今天用了多少 Token，再汇入微信作业",
        "这个模型如何减少消耗",
    ] {
        assert!(!requests_report(other));
    }
}

#[test]
fn usage_tracks_missing_and_zero_separately_across_calendar_boundaries() {
    let dir = Fixture::new();
    let model = dir.model();
    let day = 20_788;
    let empty = model.usage_at(day).describe();
    assert!(empty.contains("今天 · 暂无模型响应") && empty.contains("近 7 天 · 暂无模型响应"));
    assert!(!empty.contains("Token") && !empty.contains("最近一次"));
    let tokens =
        Tokens::from_response(&json!({"usage":{"prompt_tokens":104,"completion_tokens":9}}))
            .unwrap();
    assert_eq!(tokens.total, 113);
    for usage in [
        Value::Null,
        json!({}),
        json!({"prompt_tokens":1,"completion_tokens":-1}),
        json!({"prompt_tokens":1.2,"completion_tokens":2}),
        json!({"prompt_tokens":1,"completion_tokens":2,"total_tokens":null}),
        json!({"prompt_tokens":2147483648_i64,"completion_tokens":1}),
    ] {
        assert_eq!(Tokens::from_response(&json!({"usage":usage})), None);
    }
    model.record_at(Some(Tokens::default()), day - 14).unwrap();
    assert!(model
        .usage_at(day - 14)
        .describe()
        .contains("今天 · 0 Token（输入 0，输出 0）"));
    for offset in [7, 6, 1, 0] {
        model.record_at(Some(tokens), day - offset).unwrap();
    }
    model.record_at(None, day).unwrap();
    let snapshot = dir.model().usage_at(day);
    assert_eq!(snapshot.today.tokens, tokens);
    assert_eq!(snapshot.week.measured, 3);
    assert_eq!(snapshot.latest, None);
    assert!(snapshot
        .describe()
        .contains("今天 · 已计量 113 Token（输入 104，输出 9），另有 1 次响应未提供用量"));
    assert!(snapshot
        .describe()
        .contains("近 7 天 · 已计量 339 Token（输入 312，输出 27），另有 1 次响应未提供用量"));
    assert_eq!(model.usage_at(day - 14).today, Summary::default());
    for _ in 0..3 {
        model.record_at(None, day + 7).unwrap();
    }
    assert!(model
        .usage_at(day + 7)
        .describe()
        .contains("近 7 天 · 服务未提供用量（3 次响应）"));
    assert!(!model.usage_at(day + 7).describe().contains("Token"));
}

#[test]
fn concurrent_usage_updates_are_not_lost() {
    let dir = Fixture::new();
    thread::scope(|scope| {
        for _ in 0..4 {
            let model = dir.model();
            scope.spawn(move || {
                for _ in 0..4 {
                    model
                        .record_at(
                            Some(Tokens {
                                input: 1000,
                                output: 5,
                                total: 1005,
                            }),
                            10000,
                        )
                        .unwrap();
                }
            });
        }
    });
    assert_eq!(dir.model().usage_at(10000).today.measured, 16);
    assert!(dir
        .model()
        .usage_at(10000)
        .describe()
        .contains("16,080 Token"));
}

#[test]
fn json_request_limits_and_reasoning_blocks() {
    for name in ["cn:deepseek-v4.1-flash", "DEEPSEEK-r1", "Deepseek"] {
        let request = json_request(name, json!([]), 120);
        assert_eq!(request["max_tokens"], 2400);
        assert_eq!(request["thinking"]["type"], "disabled");
        assert_eq!(request["response_format"]["type"], "json_object");
        assert_eq!(test_request(name)["max_tokens"], 96);
        assert_eq!(test_request(name)["stream"], false);
    }
    assert!(json_request("fixture", json!([]), 120)
        .get("thinking")
        .is_none());
    let data = object("<think>{\"fake\":true}</THINK>\n{ \"ok\": {\"text\":\"} and \\\"{\"} } end")
        .unwrap();
    assert_eq!(data["ok"]["text"], "} and \"{");
    assert!(object("nothing").is_err());
    assert!(object(r#"{"minutes":90,"minutes":1}"#).is_err());
    assert!(object(r#"{"nested":[{"name":"a","\u006eame":"b"}]}"#).is_err());
    assert!(object("broken {\"question\":")
        .unwrap_err()
        .contains("未完成"));
}

#[test]
fn discovery_filters_display_ids_and_keeps_order() {
    assert_eq!(model_ids(r#"{"data":[{"id":"local:small"},{"id":9},{"id":"local:small"},null,{"id":"\u202eother"},{"id":"space name"},{"id":"deepseek-flash","name":"Display name"}]}"#).unwrap(), ["local:small", "deepseek-flash"]);
    for invalid in [
        "<html>proxy homepage</html>",
        r#"{"data":[]}"#,
        r#"{"data":{}}"#,
    ] {
        assert!(model_ids(invalid).unwrap_err().contains("手动填写"));
    }
    let many =
        json!({"data":(0..600).map(|i| json!({"id":format!("fixture-{i}")})).collect::<Vec<_>>()});
    assert_eq!(model_ids(&many.to_string()).unwrap().len(), 512);
}

#[test]
fn connection_test_uses_only_fixed_sample_and_draft_key_policy() {
    let dir = Fixture::new();
    let model = dir.model();
    model.save_prompt("synthetic-custom-prompt").unwrap();
    let (url, observed) = serve(200, "application/json", "", &reply("{\"ok\":true}"));
    model.configure(&url, "saved", MOCK_KEY, false).unwrap();
    model.test_connection(&url, "deepseek", "", false).unwrap();
    let sent = observed.join().unwrap();
    assert_eq!(sent.request, "POST /v1/chat/completions HTTP/1.1");
    assert!(sent.bearer);
    assert_eq!(sent.accept, "application/json");
    assert_eq!(sent.body, test_request("deepseek"));
    assert_eq!(model.configuration().unwrap().model, "saved");
    assert_eq!(model.usage().today.measured, 1);
    let (other, observed) = serve(200, "application/json", "", &reply("{\"ok\":\"true\"}"));
    assert!(model
        .test_connection(&other, "test", "", false)
        .unwrap_err()
        .contains("JSON 测试"));
    assert!(!observed.join().unwrap().bearer);
    let (other, observed) = serve(200, "application/json", "", r#"{"data":[{"id":"small"}]}"#);
    assert_eq!(
        model
            .list_models(&(other + "/tenant%2Fraw/v1"), MOCK_KEY, false)
            .unwrap(),
        ["small"]
    );
    let sent = observed.join().unwrap();
    assert!(sent.bearer);
    assert_eq!(sent.request, "GET /tenant%2Fraw/v1/models HTTP/1.1");
    assert_eq!(model.usage().today.measured, 2);
}

#[test]
fn streaming_and_json_transports_count_usage_once() {
    let dir = Fixture::new();
    let client = dir.model();
    let body = concat!(
        ":keep alive\r\n\r\n",
        "data: {\"choices\":[{\"delta\":{\"content\":\"中\"}}]}\r\n\r\n",
        "data:{\"choices\":\ndata:[{\"delta\":{\"content\":\"文\"}}]}\n\n",
        "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":21,\"completion_tokens\":6}}\n\n",
        "data: [DONE]\n\n",
        "data: malformed trailer ignored\n\n"
    );
    let (url, sent) = serve(200, "Text/Event-Stream; charset=utf-8", "", body);
    let text = client
        .complete(&temporary_config(&url), json!({"model":"fixture"}))
        .unwrap();
    assert_eq!(text, "中文");
    let request = sent.join().unwrap();
    assert!(!request.bearer);
    assert_eq!(request.body["stream"], true);
    assert_eq!(request.body["max_tokens"], 800);
    assert!(request.accept.contains("text/event-stream"));
    assert_eq!(client.usage().latest.unwrap().total, 27);
    let (url, sent) = serve(200, "application/json", "", &reply("OK"));
    assert_eq!(
        client.complete(&temporary_config(&url), json!({})).unwrap(),
        "OK"
    );
    sent.join().unwrap();
    assert_eq!(client.usage().today.tokens.total, 140);
    assert_eq!(client.usage().today.measured, 2);
}

#[test]
fn streaming_limits_and_invalid_events_fail_closed() {
    let mut usage = None;
    for bad in [
        "data: broken\n\n",
        "data: {\"error\":\"sensitive\"}\n\n",
        "data: [DONE]\n\n",
        "data: {}\n\n",
    ] {
        let err = stream_content(bad.as_bytes(), &mut usage, |_| "io".into()).unwrap_err();
        assert!(!err.contains("sensitive"));
    }
    let event = format!(
        "data: {}",
        json!({"choices":[{"delta":{"content":"x".repeat(REPLY_BYTES+1)}}]})
    );
    assert_eq!(
        stream_content(event.as_bytes(), &mut usage, |_| "io".into()).unwrap_err(),
        "模型回复过长。"
    );
    assert_eq!(
        stream_content(&vec![b' '; 512_001][..], &mut usage, |_| "io".into()).unwrap_err(),
        "模型回复过长。"
    );
    let event = r#"data: {"choices":[{"delta":{"content":"final without blank line"}}]}"#;
    assert_eq!(
        stream_content(event.as_bytes(), &mut usage, |_| "io".into()).unwrap(),
        "final without blank line"
    );
}

#[test]
fn tool_calls_are_raw_and_only_explicit_tool_rejections_enable_fallback() {
    let dir = Fixture::new();
    let client = dir.model();
    let body = json!({"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"call_1","function":{"name":"fixture","arguments":"{}"}}]}}]});
    let (url, sent) = serve(200, "application/json", "", &body.to_string());
    let raw = client
        .tool_request(&temporary_config(&url), json!({"stream":true,"tools":[]}))
        .unwrap();
    assert_eq!(raw, body);
    let sent = sent.join().unwrap();
    assert_eq!(sent.accept, "application/json");
    assert_eq!(sent.body["stream"], false);
    assert_eq!(sent.body["max_tokens"], 1200);
    for (status, error, tools, fallback) in [
        (400, "tools not supported", true, true),
        (422, "unrecognized parameter: tool_choice", true, true),
        (501, "Unsupported function_call", true, true),
        (422, "unsupported response_format", true, false),
        (400, "tools not supported", false, false),
        (429, "tools not supported", true, false),
        (401, "tools not supported", true, false),
    ] {
        let (url, sent) = serve(status, "application/json", "", error);
        let request = if tools {
            json!({"tools":[]})
        } else {
            json!({})
        };
        let failure = client
            .tool_request(&temporary_config(&url), request)
            .unwrap_err();
        assert_eq!(failure == TransportError::ToolsUnsupported, fallback);
        sent.join().unwrap();
    }
    assert_eq!(client.usage().today.unreported, 1);
}

#[test]
fn transport_diagnostics_redact_provider_errors_and_enforce_size_limits() {
    let dir = Fixture::new();
    let client = dir.model();
    for (status, extra, word) in [
        (307, "Location: http://127.0.0.1:1/ignore\r\n", "跳转"),
        (403, "", "API Key"),
        (404, "", "手动填写"),
        (429, "Retry-After: 37\r\n", "37 秒"),
        (500, "", "稍后重试"),
    ] {
        let (url, sent) = serve(status, "application/json", extra, "private diagnostic");
        let message = client.list_models(&url, "", false).unwrap_err();
        assert!(message.contains(word), "{message}");
        assert!(!message.contains("private diagnostic"));
        sent.join().unwrap();
    }
    let (url, sent) = serve(200, "application/json", "", &"x".repeat(CATALOG_BYTES + 1));
    assert_eq!(
        client.list_models(&url, "", false).unwrap_err(),
        "模型回复过长。"
    );
    sent.join().unwrap();
    let (url, sent) = serve(200, "application/json", "", &"x".repeat(REPLY_BYTES + 1));
    assert_eq!(
        client
            .complete(&temporary_config(&url), json!({}))
            .unwrap_err(),
        "模型回复过长。"
    );
    sent.join().unwrap();
    assert!(network("test.ts.net", ureq::Error::HostNotFound).contains("分流"));
    assert!(network("100.65.0.1", ureq::Error::Tls("fixture")).contains("完整域名和端口"));
    assert!(network("localhost", ureq::Error::ConnectionFailed).contains("本机模型端口"));
}
