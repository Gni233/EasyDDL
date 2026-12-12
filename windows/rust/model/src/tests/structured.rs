use super::*;
use crate::agenda::{duplicate_reply, submission_terms};
use easyddl_domain::Inbox;
use easyddl_rules::{InstructionMemory, InstructionPlan, Rule, Scope, INTAKE_EXAMPLE};

const NOW: i64 = 1_799_000_000_000;

fn stub(response: Value) -> (Configuration, thread::JoinHandle<Observed>) {
    let (url, observed) = serve(200, "application/json", "", &reply(&response.to_string()));
    (temporary_config(&url), observed)
}

fn user_input(observed: thread::JoinHandle<Observed>) -> Value {
    let request = observed.join().unwrap();
    assert_eq!(request.body["messages"].as_array().unwrap().len(), 2);
    serde_json::from_str(request.body["messages"][1]["content"].as_str().unwrap()).unwrap()
}

#[test]
fn chat_search_and_learning_send_only_the_intended_inputs() {
    let dir = Fixture::new();
    let model = dir.model();
    let (config, observed) = stub(json!({
        "homework":[" 作业 ","实验报告","截止","第四词"],
        "general":["名额","签到",false]
    }));
    let mut rule = Rule {
        keywords: vec!["研习".into()],
        topic_keywords: vec!["交通".into()],
        excluded_keywords: vec!["测试".into()],
        ..Rule::default()
    };
    rule.chat_groups
        .insert("QQ".into(), vec!["仅限本机的班级".into()]);
    rule.configured_feeds
        .insert("https://fixture.example.org/private".into());
    let terms = model
        .chat_search_terms(&config, "QQ", &rule, "高数")
        .unwrap();
    assert_eq!(terms.homework, ["作业", "实验报告", "截止"]);
    assert_eq!(terms.general, ["名额", "签到"]);
    let data = user_input(observed);
    assert_eq!(data["指定词"], json!(["研习"]));
    assert_eq!(data["其他主题"], json!(["交通"]));
    assert_eq!(data["排除词"], json!(["测试"]));
    assert_eq!(data["用户指定的当前学期作业课程"], "高数");
    assert!(!data.to_string().contains("仅限本机"));
    assert!(!data.to_string().contains("private"));
    let response = json!({"rules":[{"notice":"作业{n}发布","assignment":"作业{n}"}]});
    let messages = crate::tasks::messages("匿名样式", r#"{"群聊通知样式":["作业{n}发布"]}"#);
    let (config, observed) = stub(response.clone());
    assert_eq!(
        model.learn_homework(&config, messages.clone()).unwrap(),
        response
    );
    let body = observed.join().unwrap().body;
    assert_eq!(body["messages"], messages);
    assert_eq!(body["max_tokens"], 1400);
    assert!(model
        .learn_homework(
            &Configuration::default(),
            json!([{"role":"assistant","content":"随机正文"}])
        )
        .is_err());
}

#[test]
fn app_intake_matches_only_typed_names_and_requires_original_fragments() {
    let dir = Fixture::new();
    let model = dir.model();
    let names = ["钉钉", "飞书", "其他本机程序"].map(str::to_owned);
    let raw = "汇入钉钉和飞书的审批通知";
    let (config, observed) = stub(json!({"routes":[{"sources":[1,2],"text":raw}]}));
    let parsed = model.application_intake(&config, raw, &names).unwrap();
    let data = user_input(observed);
    assert!(!data.to_string().contains("其他本机程序"));
    assert_eq!(data["candidates"][0]["start"], 2);
    assert_eq!(data["candidates"][1]["mention"], "飞书");
    assert_eq!(parsed.len(), 2);
    assert!(parsed.iter().all(|r| r.explicit && r.filters == "审批通知"));
    for routes in [
        json!([{"sources":[2,1],"text":raw}]),
        json!([{"sources":[1,1],"text":raw}]),
        json!([{"source":1,"text":raw}]),
        json!([{"sources":[1,2],"text":"汇入钉钉和飞书的所有通知"}]),
        json!([{"sources":[1,2],"text":raw,"all":true}]),
    ] {
        let (config, observed) = stub(json!({"routes":routes}));
        assert!(model.application_intake(&config, raw, &names).is_err());
        observed.join().unwrap();
    }
    let (config, observed) = stub(json!({"routes":[{"source":1,"text":"汇入钉钉的审批通知"}]}));
    assert!(model
        .application_intake(&config, "汇入钉钉的审批通知，排除广告", &names)
        .is_err());
    observed.join().unwrap();
    for query in [
        "有没有汇入钉钉的通知",
        "停止汇入飞书的通知",
        "汇入不存在的程序通知",
    ] {
        assert!(model
            .application_intake(&Configuration::default(), query, &names)
            .unwrap()
            .is_empty());
    }
}

#[test]
fn app_routing_hides_addresses_and_restores_only_the_explicit_connector() {
    let dir = Fixture::new();
    let model = dir.model();
    let raw = "汇入钉钉的审批通知，网页 https://calendar.example.org/meetings?key=local-only";
    let (config, observed) = stub(json!({"routes":[
        {"source":1,"text":"汇入钉钉的审批通知"},
        {"source":2,"text":"网页 【链接1】"}
    ]}));
    let requests = model
        .application_intake(&config, raw, &["钉钉".to_owned()])
        .unwrap();
    let input = user_input(observed);
    assert!(!input.to_string().contains("local-only"));
    assert!(input["instruction"].as_str().unwrap().contains("【链接1】"));
    assert!(requests[0].explicit && !requests[0].clause.contains("local-only"));
    assert!(!requests[1].explicit && requests[1].clause.contains("local-only"));
}

#[test]
fn shared_named_connectors_retain_filters_and_keyword_literals() {
    let dir = Fixture::new();
    let model = dir.model();
    let names = ["钉钉", "飞书", "企业微信"].map(str::to_owned);
    let text="钉钉、QQ 群『校内活动组』和微信群「校内活动组」的报名、资料都收，排除「转发」和广告，同时包含校内和竞赛";
    let (config, observed) = stub(json!({"routes":[{"sources":[1,2,3],"text":text}]}));
    let requests = model.application_intake(&config, text, &names).unwrap();
    let input = user_input(observed);
    assert_eq!(input["candidates"].as_array().unwrap().len(), 3);
    assert_eq!(requests.len(), 3);
    assert!(!requests[1].explicit && !requests[2].explicit);
    assert!(requests[1].clause.starts_with("QQ 群『校内活动组』"));
    assert!(requests[2].clause.starts_with("微信群「校内活动组」"));
    assert!(requests
        .iter()
        .all(|p| p.clause.ends_with("排除「转发」和广告，同时包含校内和竞赛")));

    let text = "帮我留意「钉钉」、飞书以及「企业微信」的采购审批，关键词为「校内和竞赛」或QQ";
    let (config, observed) = stub(json!({"routes":[{"sources":[1,2,3],"text":text}]}));
    let requests = model.application_intake(&config, text, &names).unwrap();
    assert!(requests
        .iter()
        .all(|r| r.explicit && r.filters == "采购审批，关键词为「校内和竞赛」或QQ"));
    assert_eq!(
        user_input(observed)["candidates"].as_array().unwrap().len(),
        3
    );
    let text = "帮我留意钉钉和飞书的需要负责人确认的采购审批，排除转发";
    let (config, observed) = stub(json!({"routes":[{"sources":[1,2],"text":text}]}));
    let requests = model.application_intake(&config, text, &names).unwrap();
    assert!(requests
        .iter()
        .all(|r| r.filters == "的需要负责人确认的采购审批，排除转发"));
    observed.join().unwrap();
    for text in [
        "汇入 QQ 群「甲班」和 QQ 群『甲班』的作业",
        "汇入 QQ 和微信的审批通知",
        "汇入 学习通和微信的报名通知",
        "汇入 日历和微信的作业",
        "汇入 QQ 和微信的报名，排除广告",
    ] {
        let (config, observed) = stub(json!({"routes":[{"sources":[1,2],"text":text}]}));
        assert!(
            model.application_intake(&config, text, &names).is_err(),
            "{text}"
        );
        observed.join().unwrap();
    }
}

#[test]
fn scope_preserves_local_mode_and_old_exclusions() {
    let current = Scope {
        keywords: vec!["考试".into(), "成绩".into()],
        topic_keywords: vec!["教学".into()],
        excluded_keywords: vec!["演练".into()],
        require_all_keywords: true,
        ..Scope::new(&["OTHER"])
    };
    let input = "排除广告";
    let memory = InstructionMemory::default();
    let row = json!({"kinds":["OTHER"],"keywords":["考试","成绩"],"excludedKeywords":["广告"]});
    let next = scope_with("fixture", input, &current, &memory, |request| {
        assert_eq!(request["stream"], false);
        assert_eq!(request["temperature"], 0);
        Ok(row.to_string())
    })
    .unwrap();
    assert!(next.require_all_keywords);
    assert_eq!(next.topic_keywords, ["教学"]);
    assert_eq!(next.excluded_keywords, ["演练", "广告"]);
    for (key, value) in [
        ("requireAllKeywords", json!(false)),
        ("excludedKeywords", json!(["无关"])),
        ("calendar", json!(true)),
        ("groups", json!(["禁止绑定"])),
    ] {
        let mut data = row.clone();
        data[key] = value;
        assert!(scope_with(
            "fixture",
            input,
            &current,
            &memory,
            |_| Ok(data.to_string())
        )
        .is_err());
    }
    let dir = Fixture::new();
    let (config, observed) = stub(json!({"kinds":["OTHER"],"keywords":[]}));
    assert!(dir
        .model()
        .app_notice_scope(&config, "审批通知", None, &memory)
        .is_err());
    observed.join().unwrap();
    let (config, observed) = stub(json!({"kinds":["OTHER"],"keywords":[]}));
    assert!(dir
        .model()
        .app_notice_scope(&config, "所有通知", None, &memory)
        .is_ok());
    observed.join().unwrap();
}

fn filter() -> Value {
    json!({"kinds":["HOMEWORK"],"sources":[],"keywords":[],"status":"OPEN","period":"THIS_WEEK","dateBy":"DEADLINE"})
}

#[test]
fn agenda_filters_do_not_send_or_accept_a_local_identity() {
    let dir = Fixture::new();
    let model = dir.model();
    let memory = InstructionMemory::default();
    let mut previous = filter();
    previous["target"] = json!({"platform":"APP","key":"device-only"});
    let expected = filter();
    let (config, observed) = stub(expected.clone());
    let result = model
        .agenda_query(&config, "这周还有呢", NOW, &memory, Some(&previous))
        .unwrap();
    assert_eq!(result, expected);
    let data = user_input(observed);
    assert_eq!(data["previousQuery"], expected);
    assert!(!data.to_string().contains("device-only"));
    let (config, observed) = stub(previous);
    assert!(model
        .agenda_query(&config, "还有呢", NOW, &memory, None)
        .is_err());
    observed.join().unwrap();
    for (key, value) in [
        ("sources", json!(["APP"])),
        ("dateBy", json!("UNKNOWN")),
        ("period", json!("RANGE")),
        ("activityTypes", json!(["SUBMITTED"])),
    ] {
        let mut invalid = filter();
        invalid[key] = value;
        let (config, observed) = stub(invalid);
        assert!(model
            .application_query(&config, "这周还有什么", NOW, &memory)
            .is_err());
        observed.join().unwrap();
    }
    let (config, observed) = stub(json!({"fields":["SUBMISSION","TIME_BASIS"]}));
    let answer = model
        .item_question(&config, "哪天交，交了吗", &["TIME".into()])
        .unwrap();
    assert_eq!(answer["fields"][0], "SUBMISSION");
    assert_eq!(user_input(observed)["lastAnswered"], json!(["TIME"]));
    let (config, observed) = stub(json!({"fields":["TIME"],"id":4}));
    assert!(model.item_question(&config, "哪天交", &[]).is_err());
    observed.join().unwrap();
}

#[test]
fn duplicate_questions_are_read_only_and_keep_the_referenced_ordinals() {
    for (text, canonical) in [
        ("第一条和第三条是不是一样的", "第一条和第三条是否重复"),
        ("这两条报名是不是同一场？", "这两条是同一个报名吗"),
        ("刚才那条还有兄弟记录吗", "刚才那条还有重复吗"),
    ] {
        assert_eq!(
            duplicate_reply(text, false, &json!({"question":canonical})).unwrap(),
            canonical
        );
    }
    for reply in [
        "第一条和第二条是否重复",
        "第一条和第三条是否重复，合并它们",
        "这两条是否重复",
        "第一条和第三条是同一份作业吗",
    ] {
        assert!(
            duplicate_reply("第一条和第三条一样吗", false, &json!({"question":reply})).is_err()
        );
    }
    assert!(duplicate_reply(
        "还有疑似重复吗",
        true,
        &json!({"question":"这条还有重复吗"})
    )
    .is_ok());
    assert!(duplicate_reply(
        "还有疑似重复吗",
        false,
        &json!({"question":"这条还有重复吗"})
    )
    .is_err());
}

#[test]
fn submission_questions_only_extract_literal_specific_terms() {
    let text = "我交的高数和高等数学作业，软件里能看到提交状态吗";
    assert_eq!(
        submission_terms(text, &json!({"terms":["高数","高等数学作业"]})).unwrap(),
        ["高数"]
    );
    for fields in [
        json!({"terms":["临时编造"]}),
        json!({"terms":["作业"]}),
        json!({"terms":["高数"],"submitted":true}),
        json!({"terms":[]}),
    ] {
        assert!(submission_terms(text, &fields).is_none());
    }
    let dir = Fixture::new();
    let model = dir.model();
    let (config, observed) = stub(json!({"terms":["高数"]}));
    assert_eq!(
        model.submission_question(&config, text).unwrap().unwrap(),
        ["高数"]
    );
    observed.join().unwrap();
    assert!(model
        .submission_question(&Configuration::default(), "提醒我提交高数作业")
        .unwrap()
        .is_none());
}

#[test]
fn one_item_actions_keep_targets_local_and_validate_operations() {
    let dir = Fixture::new();
    let model = dir.model();
    let empty = Configuration::default();
    assert!(model.deadline(&empty, "明天", NOW).unwrap().day.is_some());
    assert_eq!(
        model
            .item_reminder(&empty, "提前半小时提醒我", Some("HOMEWORK"))
            .unwrap()
            .minutes,
        Some(30)
    );
    assert!(model.item_status(&empty, "不要替我提交", None).is_err());
    let (config, observed) = stub(json!({"operation":"COMPLETE"}));
    let edit = model
        .item_status(&config, "归到已处理那边吧", Some("EVENT"))
        .unwrap();
    assert!(edit.done);
    assert_eq!(edit.kind.as_deref(), Some("EVENT"));
    observed.join().unwrap();
    let (config, observed) = stub(json!({"minutes":90,"id":4}));
    assert!(model
        .item_reminder(&config, "提前一小时半跟我说", Some("HOMEWORK"))
        .is_err());
    observed.join().unwrap();
}

fn plan(inbox: &Inbox, text: &str, answers: Vec<Value>) -> Result<InstructionPlan, String> {
    let mut answers = answers.into_iter();
    let result = instruction_plan_with("fixture", inbox, text, None, |request| {
        assert!(!request.to_string().contains("local-only"));
        assert_eq!(request["stream"], false);
        assert_eq!(request["model"], "fixture");
        Ok(answers
            .next()
            .expect("unexpected structured turn")
            .to_string())
    });
    assert_eq!(answers.len(), 0, "unused structured response");
    result
}

fn intake(source: &str, kind: &str) -> Value {
    json!({"sources":[source],"kinds":[kind],"keywords":[],"reminderHours":24,"notifyChanges":true})
}

#[test]
fn local_shortcuts_require_no_model_and_remote_plans_only_preview() {
    let mut inbox = Inbox::default();
    let untouched = inbox.clone();
    let local = instruction_plan_or_local_with("fixture", &inbox, INTAKE_EXAMPLE, None, |_| {
        panic!("sample should resolve locally")
    })
    .unwrap();
    assert!(!local.items.rules.is_empty());
    assert_eq!(inbox, untouched);

    let text = "只收微信的报名通知，并把它们排在前面";
    let expected = plan(
        &inbox,
        text,
        vec![
            json!({"routes":["INTAKE","ITEMS"]}),
            json!({"rules":[{"source":"WECHAT","kind":"EVENT","priority":"HIGH"}]}),
            intake("WECHAT", "EVENT"),
        ],
    )
    .unwrap();
    assert_eq!(inbox, untouched);
    assert!(!expected.preview.is_empty());
    assert_eq!(expected.items.rules[0].priority, "HIGH");
    assert_eq!(expected.intake.sources.len(), 1);
    let mut stale = inbox.clone();
    let modified = Rule {
        reminder_hours: 12,
        ..Rule::default()
    };
    modified.write(&mut stale).unwrap();
    assert!(expected.apply(&mut stale).is_err());
    expected.apply(&mut inbox).unwrap();
    assert_eq!(Rule::from_inbox(&inbox).sources, expected.intake.sources);
    assert!(expected.apply(&mut inbox).is_err());
}

#[test]
fn compound_rule_rejects_unsupported_or_missing_parts() {
    let inbox = Inbox::default();
    let instruction = "只收微信作业，再把它们排在前面";
    for routes in [
        json!(["INTAKE"]),
        json!(["INTAKE", "UNKNOWN"]),
        json!(["INTAKE", "QUERY"]),
        json!(["UNSUPPORTED", "ITEMS"]),
    ] {
        assert!(plan(&inbox, instruction, vec![json!({"routes":routes})]).is_err());
    }
    assert!(plan(&inbox, "只收微信作业，顺便发送给同学", vec![]).is_err());
    assert!(plan(&inbox, "记住 password=local-only", vec![]).is_err());
    assert!(plan(&inbox, "查看已有作业", vec![json!({"routes":["ITEMS"]})]).is_err());
    let mut malicious = intake("WECHAT", "HOMEWORK");
    malicious["applicationBindings"] = json!({"APP":"provider"});
    assert!(plan(
        &inbox,
        "只收微信作业",
        vec![json!({"routes":["INTAKE"]}), malicious]
    )
    .is_err());
}

#[test]
fn remembered_preferences_are_previewed_and_credential_free() {
    let inbox = Inbox::default();
    let rule = json!({"routes":["MEMORY"]});
    let first = plan(
        &inbox,
        "记住我偏好简洁标题",
        vec![rule.clone(), json!({"op":"ADD","note":"偏好简洁标题"})],
    )
    .unwrap();
    assert_eq!(first.memory.notes, ["偏好简洁标题"]);
    let mut after = inbox.clone();
    first.apply(&mut after).unwrap();
    assert!(plan(
        &after,
        "记住我的偏好",
        vec![rule.clone(), json!({"op":"REMOVE","index":1})]
    )
    .is_err());
    assert!(plan(
        &after,
        "忘记简洁标题的偏好",
        vec![rule.clone(), json!({"op":"REMOVE","index":2})]
    )
    .is_err());
    assert!(plan(
        &after,
        "记住兴趣",
        vec![
            rule,
            json!({"op":"ADD","note":"https://example.org/private"})
        ]
    )
    .is_err());
}

#[test]
fn group_additions_bind_only_named_groups_and_stop_one_scope() {
    let mut inbox = Inbox::default();
    let text = "再收 QQ 群「机房协作」的设备维护通知";
    let route = json!({"routes":["INTAKE"]});
    let row = json!({"source":"QQ","groups":["机房协作"],"kinds":["OTHER"],"keywords":[],"topicKeywords":["设备维护"]});
    for (key, value) in [
        ("groups", json!(["别的群"])),
        ("source", json!("WECHAT")),
        ("exclusive", json!(true)),
        ("requiresCourseMatch", json!(true)),
    ] {
        let mut invalid = row.clone();
        invalid[key] = value;
        assert!(plan(
            &inbox,
            text,
            vec![route.clone(), json!({"additions":[invalid]})]
        )
        .is_err());
    }
    let added = plan(
        &inbox,
        text,
        vec![route.clone(), json!({"additions":[row]})],
    )
    .unwrap();
    assert_eq!(added.intake.chat_additions.len(), 1);
    assert!(added.intake.sources.is_empty());
    assert!(added
        .intake
        .chat_routes_for_group("QQ", "其他群")
        .is_empty());
    assert_eq!(added.intake.chat_additions[0].groups, ["机房协作"]);
    added.apply(&mut inbox).unwrap();
    let stopped = plan(&inbox, "停止汇入 QQ 群「机房协作」", vec![route]).unwrap();
    assert!(stopped.intake.chat_additions.is_empty());
}

#[test]
fn unambiguous_bare_groups_are_grounded_before_any_model_use() {
    let inbox = Inbox::default();
    let mut turns = 0;
    let preview=instruction_plan_with("fixture",&inbox,"再收 QQ 群 C 语言的作业",None,|request|{
        assert!(request["messages"][1]["content"].as_str().unwrap().contains("「C 语言」"));
        turns+=1;
        Ok(if turns==1 {json!({"routes":["INTAKE"]})}
            else {json!({"additions":[{"source":"QQ","groups":["C 语言"],"kinds":["HOMEWORK"],"keywords":[]}]})}
            .to_string())
    }).unwrap();
    assert_eq!(turns, 2);
    assert_eq!(
        preview.intake.chat_routes_for_group("QQ", "C 语言").len(),
        1
    );
    assert!(preview
        .intake
        .chat_routes_for_group("QQ", "C 语言旁听")
        .is_empty());
    for text in [
        "只汇入指定 QQ 群的作业",
        "只汇入指定 QQ 群 C 语言或者软件测试的作业",
        "汇入 QQ 群 C 语言作业",
        "汇入 QQ 群「C 语言的作业",
    ] {
        assert!(plan(&inbox, text, vec![]).unwrap_err().contains("完整群名"));
    }
}

#[test]
fn current_courses_and_provider_exclusions_are_bound_locally() {
    let inbox = Inbox::default();
    let mut qq = intake("QQ", "HOMEWORK");
    qq["chatGroups"] = json!({"QQ":["本学期课程群"]});
    let plan_qq = plan(
        &inbox,
        "只收 QQ 本学期课程群作业",
        vec![json!({"routes":["INTAKE"]}), qq],
    )
    .unwrap();
    assert!(plan_qq.intake.current_qq_courses);
    assert!(plan_qq.intake.groups("QQ").is_empty());

    let mut course = intake("CHAOXING", "HOMEWORK");
    course["excludedKeywords"] = json!(["广告"]);
    let result = plan(
        &inbox,
        "只汇入国科大在线发布的作业，排除正文包含「广告」的作业",
        vec![json!({"routes":["INTAKE","ITEMS"]}), course],
    )
    .unwrap();
    assert!(result.intake.excluded_keywords.is_empty());
    assert_eq!(result.intake.scopes["CHAOXING"].excluded_keywords, ["广告"]);
    assert!(result.intake.course_providers.contains("UCAS"));
}

#[test]
fn web_targets_are_indexed_and_suggestions_remain_pending() {
    let inbox = Inbox::default();
    let address = "https://fixture.example.org/feed.xml?token=local-only";
    let text = format!("只汇入网页报名通知 {address}");
    let mut draft = intake("IMPORT", "EVENT");
    draft["webScopes"] = json!({"1":{"kinds":["EVENT"],"keywords":[]}});
    let route = json!({"routes":["INTAKE"]});
    let enabled = plan(&inbox, &text, vec![route.clone(), draft.clone()]).unwrap();
    assert_eq!(enabled.feeds, [address]);
    assert!(enabled.intake.web_scopes.contains_key(address));
    draft["webScopes"] = json!({"01":{"kinds":["EVENT"],"keywords":[]}});
    assert!(plan(&inbox, &text, vec![route.clone(), draft]).is_err());

    let mut draft = intake("IMPORT", "EVENT");
    let publisher = "示例大学商学院";
    let text = "跟进示例大学商学院官网通知公告里的研讨会报名";
    let suggested = "https://faculty.example.org/";
    draft["webSuggestions"] =
        json!([{"publisher":publisher,"address":suggested,"kinds":["EVENT"],"keywords":[]}]);
    let pending = plan(&inbox, text, vec![route.clone(), draft.clone()]).unwrap();
    assert!(pending.feeds.is_empty());
    assert_eq!(pending.pending_websites[0]["address"], suggested);
    assert!(pending.intake.verified_websites.is_empty());
    draft["webSuggestions"][0]["address"] = "https://127.0.0.1/".into();
    assert!(plan(&inbox, text, vec![route, draft]).is_err());
}
