use super::*;

fn native(calls: Value) -> Value {
    json!({"choices":[{"message":{"content":null,"tool_calls":calls}}]})
}
fn call(id: &str, args: Value) -> Value {
    json!({"id":id,"type":"function","function":{"name":"list_items","arguments":args}})
}

#[test]
fn native_protocol_pairs_results_and_replaces_paused_slots() {
    let mut transcript = Transcript::default();
    transcript.begin("帮我查作业");
    let specs = vec![Spec {
        name: "list_items",
        description: "列出事项",
        parameters: json!({}),
        mode: Mode::Read,
    }];
    let request = transcript.request("test", "短句", &json!({}), &specs);
    assert_eq!(request["messages"][1]["content"], "帮我查作业");
    assert!(request["messages"][0]["content"]
        .as_str()
        .unwrap()
        .contains("由用户确认"));
    assert_eq!(request["tools"][0]["function"]["name"], "list_items");
    assert_eq!(request["max_tokens"], 1200);
    let mut reply = native(json!([
        call("a", json!("{}")),
        call("b", json!({"limit":1}))
    ]));
    reply["choices"][0]["message"]["reasoning_content"] = json!("provider continuation");
    let parsed = transcript.read_reply(&reply).unwrap();
    assert_eq!(parsed.calls.len(), 2);
    transcript.announce(&parsed);
    let slot = transcript.observe(&parsed.calls[0], &json!({"status":"pending_confirmation"}));
    transcript.observe(&parsed.calls[1], &json!({"error":"已有操作"}));
    transcript.resolve(Some(&slot), &json!({"status":"declined"}));
    let messages = &transcript.messages;
    assert_eq!(messages.len(), 4);
    assert_eq!(messages[1]["reasoning_content"], "provider continuation");
    assert_eq!(messages[2]["tool_call_id"], "a");
    assert_eq!(messages[3]["tool_call_id"], "b");
    assert!(messages[2]["content"]
        .as_str()
        .unwrap()
        .contains("declined"));
    transcript.begin("后续问题");
    assert!(transcript.messages[1].get("reasoning_content").is_none());
}

#[test]
fn rejects_ambiguous_batches_before_running_any_call() {
    let mut t = Transcript::default();
    for bad in [
        json!([call("a", json!({})), call("a", json!({}))]),
        json!([call("", json!({}))]),
        json!([call("a\nb", json!({}))]),
        json!([call(&"x".repeat(161), json!({}))]),
        json!([call("a", json!({})), {}]),
        json!([{"type":"custom","id":"1","function":{"name":"tool"}}]),
        json!([{"type":"function","id":"1","function":{"name":"run now"}}]),
        json!((0..9)
            .map(|n| call(&n.to_string(), json!({})))
            .collect::<Vec<_>>()),
        json!({"id":"a"}),
    ] {
        assert!(t.read_reply(&native(bad)).is_err());
        assert!(t.messages.is_empty());
    }
    assert!(t.read_reply(&json!({"choices":[]})).is_err());
    assert!(t
        .read_reply(&json!({"choices":[{"message":{"role":"system"}}]}))
        .is_err());
}

#[test]
fn prompt_mode_only_executes_a_single_whole_object() {
    let mut t = Transcript::default();
    t.begin("旧问题");
    t.switch_to_prompt("当前问题");
    assert_eq!(t.messages.len(), 1);
    let spec = Spec {
        name: "propose_status",
        description: "状态",
        parameters: json!({}),
        mode: Mode::Propose,
    };
    let request = t.request("test", "先给结论", &json!({}), &[spec]);
    assert!(request.get("tools").is_none());
    assert!(request["messages"][0]["content"]
        .as_str()
        .unwrap()
        .contains("propose_status"));
    let content = "```json\n{\"tool\":\"list_items\",\"arguments\":\"{}\"}\n```";
    let parsed = prompt_reply(content).unwrap();
    t.announce(&parsed);
    let slot = t.observe(&parsed.calls[0], &json!({"status":"pending_confirmation"}));
    t.resolve(Some(&slot), &json!({"count":2}));
    let data: Value = serde_json::from_str(t.messages[2]["content"].as_str().unwrap()).unwrap();
    assert_eq!(data["tool"], "list_items");
    assert_eq!(data["result"]["count"], 2);
    assert!(prompt_reply(r#"有示例 {"tool":"delete","arguments":{}}"#)
        .unwrap()
        .calls
        .is_empty());
    assert!(prompt_reply(r#"{"tool":"x","final":"答复"}"#).is_err());
    assert!(prompt_reply(r#"{"tool":"x","unexpected":true}"#).is_err());
    assert_eq!(prompt_reply(r#"{"final":"答复"}"#).unwrap().content, "答复");
    t.begin("下一轮");
    assert!(t.prompt_only);
}

#[test]
fn malformed_arguments_are_not_coerced_to_empty_success() {
    for bad in [
        json!(null),
        json!("not json"),
        json!(""),
        json!(["foo"]),
        json!("[]"),
        json!({"oversize":"😀".repeat(2001)}),
        json!(" ".repeat(4_001)),
    ] {
        assert!(arguments(&bad).is_none());
        let mut t = Transcript::default();
        let parsed = t.read_reply(&native(json!([call("call", bad)]))).unwrap();
        assert!(parsed.calls[0].arguments.is_none());
        t.announce(&parsed);
        assert_eq!(
            t.messages[0]["tool_calls"][0]["function"]["arguments"],
            "{}"
        );
    }
}

#[test]
fn utf16_boundaries_and_truncation_keep_results_valid_json() {
    assert_eq!(clip("🔐文", 1), "");
    assert_eq!(clip("🔐文", 2), "🔐");
    assert_eq!(clip("🔐文", 3), "🔐文");
    assert!(!over("🔐文", 3));
    assert!(over("🔐文", 2));
    let rendered = observation("read", &json!({"text":"🔐".repeat(4000)}), false);
    let result: Value = serde_json::from_str(&rendered).unwrap();
    assert_eq!(result["truncated"], true);
    assert!(!over(result["preview"].as_str().unwrap(), MAX_RESULT));
}

#[test]
fn run_resets_budget_without_losing_protocol_or_exceeding_context_bounds() {
    let mut t = Transcript::default();
    t.switch_to_prompt("a");
    t.turns = MAX_TURNS;
    assert_eq!(t.limit(), Some(OVER_TURNS));
    t.tokens = MAX_TOKENS;
    assert_eq!(t.limit(), Some(OVER_BUDGET));
    t.begin("b");
    assert_eq!(t.limit(), None);
    assert!(t.prompt_only);
    for _ in 0..MAX_HISTORY_MESSAGES {
        t.append("assistant", "b");
    }
    t.begin("c");
    assert_eq!(t.messages.len(), 1);
    t.append("user", &"字".repeat(MAX_HISTORY_CHARS));
    t.begin("d");
    assert_eq!(t.messages.len(), 1);
    t.append("assistant", &"a".repeat(MAX_ACTIVE_CHARS));
    assert_eq!(t.limit(), Some(OVER_TURNS));
}

#[test]
fn budget_uses_reported_totals_and_defends_against_underreporting() {
    assert_eq!(tokens(&json!({})), 0);
    assert_eq!(tokens(&json!({"usage":{"total_tokens":500}})), 500);
    assert_eq!(
        tokens(&json!({"usage":{"total_tokens":10,"prompt_tokens":200,"completion_tokens":100}})),
        300
    );
    assert_eq!(
        tokens(&json!({"usage":{"total_tokens":500,"prompt_tokens":200,"completion_tokens":100}})),
        500
    );
    assert_eq!(
        tokens(&json!({"usage":{"prompt_tokens":u64::MAX,"completion_tokens":500}})),
        u64::MAX
    );
}

#[test]
fn serialized_tool_caps_preserve_whole_rows_and_include_prompt_escape_overhead() {
    let items = (0..50)
        .map(|id| json!({"id":id,"title":"🔐\"\\".repeat(50)}))
        .collect::<Vec<_>>();
    let list = json!({"count":90,"returned":items.len(),"items":items,"truncated":true});
    let single = json!({"text":"🔐\"\\\n".repeat(2100)});
    for prompt in [false, true] {
        for payload in [&list, &single] {
            let result = observation("list_items", payload, prompt);
            assert!(!over(&result, MAX_RESULT));
            let parsed: Value = serde_json::from_str(&result).unwrap();
            let data = if prompt { &parsed["result"] } else { &parsed };
            assert_eq!(data["truncated"], true);
            if payload.get("items").is_some() {
                assert_eq!(data["count"], 90);
                let rows = data["items"].as_array().unwrap();
                assert!(!rows.is_empty() && rows.len() < items.len());
                assert_eq!(data["returned"], rows.len());
                assert_eq!(rows.as_slice(), &items[..rows.len()]);
            } else {
                assert!(data["preview"].is_string());
            }
        }
    }
}
