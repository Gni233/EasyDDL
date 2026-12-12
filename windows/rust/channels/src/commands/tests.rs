use super::*;

fn pairs(text: &str) -> Vec<(String, String)> {
    app_requests(text)
        .into_iter()
        .map(|r| (r.name, r.filters))
        .collect()
}

#[test]
fn shared_group_and_app_scope_keeps_the_full_filter() {
    let shared = app_requests(
        "钉钉、QQ 群『校内活动组』和微信群「校内活动组」的报名、资料都收，排除「转发」和广告",
    );
    assert_eq!(shared.len(), 3);
    assert_eq!(shared[0].name, "钉钉");
    assert!(!shared[0].dedicated());
    assert!(shared[1].dedicated() && shared[2].dedicated());
    assert!(shared
        .iter()
        .all(|r| r.filters == "报名、资料都收，排除「转发」和广告"));
    let plain = local_scope(&shared[0].filters, None).unwrap();
    assert_eq!(plain.kinds, Scope::new(&["EVENT", "REFERENCE"]).kinds);
    assert_eq!(plain.excluded_keywords, ["转发", "广告"]);
    let connector = dedicated_instruction(&shared);
    assert!(
        connector.contains("QQ 群『校内活动组』") && connector.contains("微信群「校内活动组」")
    );
    assert_eq!(connector.matches("排除「转发」和广告").count(), 2);
}

#[test]
fn preserve_quoted_names_filters_and_keyword_connectors() {
    let requests = app_requests(
        "汇入钉钉的审批通知，飞书的会议提醒；再接入应用「设计、研发和评审」的资料通知",
    );
    assert_eq!(requests.len(), 3);
    assert_eq!(
        requests.iter().map(|r| r.name.as_str()).collect::<Vec<_>>(),
        ["钉钉", "飞书", "设计、研发和评审"]
    );
    assert_eq!(
        requests
            .iter()
            .map(|r| r.filters.as_str())
            .collect::<Vec<_>>(),
        ["审批通知", "会议提醒", "资料通知"]
    );
    assert!(requests[2].explicit);
    assert_eq!(
        pairs("汇入钉钉的审批通知，排除转发的审批和飞书的会议提醒"),
        [
            ("钉钉".into(), "审批通知，排除转发的审批".into()),
            ("飞书".into(), "会议提醒".into())
        ]
    );
    assert_eq!(pairs("汇入钉钉的审批通知，排除来自广告的消息").len(), 1);
    assert_eq!(
        pairs("汇入钉钉的审批通知，排除转发的审批\n再接入飞书的会议提醒").len(),
        2
    );
    let shared = app_requests("帮我留意钉钉和飞书的采购审批，同时包含研发和评审，排除转发");
    assert_eq!(shared.len(), 2);
    assert_eq!(shared[0].filters, shared[1].filters);
    assert_eq!(shared[1].name, "飞书");
    let scope = local_scope(&shared[1].filters, None).unwrap();
    assert_eq!(scope.topic_keywords, ["采购审批"]);
    assert_eq!(scope.keywords, ["研发", "评审"]);
    assert_eq!(scope.excluded_keywords, ["转发"]);
    assert!(scope.require_all_keywords);
}

#[test]
fn keep_dedicated_source_instructions_separate() {
    let mixed = app_requests("汇入QQ作业，钉钉的审批通知，并且汇入微信的报名");
    assert_eq!(mixed.len(), 3);
    assert!(mixed[0].dedicated());
    assert!(!mixed[1].dedicated());
    assert!(mixed[2].dedicated());
    let dedicated = dedicated_instruction(&mixed);
    assert!(
        dedicated.contains("QQ作业")
            && dedicated.contains("微信的报名")
            && !dedicated.contains("审批")
    );
    let named = app_requests("汇入钉钉的审批通知和 QQ 群「算法和实验」的作业，以及学习通作业");
    assert_eq!(named.len(), 3);
    assert!(dedicated_instruction(&named).contains("QQ 群「算法和实验」的作业"));
    let feeds=app_requests("汇入日历 https://calendar.example.org/team.ics, 钉钉的审批通知，网页资料 https://feed.example.org/releases.atom");
    assert_eq!(feeds.len(), 3);
    let feeds = dedicated_instruction(&feeds);
    assert!(
        feeds.contains("calendar.example.org/team.ics")
            && feeds.contains("feed.example.org/releases.atom")
    );
    let apps = app_requests("汇入企业微信的会议提醒和微信读书的资料");
    assert_eq!(apps.len(), 2);
    assert!(apps.iter().all(|r| !r.dedicated()));
    let shared = app_requests("帮我留意钉钉和 QQ 群「活动组」的报名");
    assert_eq!(shared.len(), 2);
    assert!(shared[1].dedicated() && shared[0].filters == "报名");
}

#[test]
fn queries_stops_and_external_actions_are_not_auto_bindings() {
    for text in [
        "今天钉钉有哪些审批？",
        "帮我停止汇入钉钉的审批",
        "查看钉钉以前汇入的审批还有哪些",
        "打开飞书",
        "查一下历史消息",
    ] {
        assert!(app_requests(text).is_empty(), "{text}");
    }
    for text in [
        "帮我提交审批",
        "收到后自动转发给同事",
        "有新通知就发给我的邮箱",
        "审批通知，转发给所有人",
        "审批通知，同时包含校内或竞赛",
        "报名，关键词是校内且竞赛",
        "报名，关键词是",
        "报名，关键词是甲或",
        "报名，关键词是甲，关键词是乙",
        "报名，关键词是甲、乙、丙、丁、戊、己、庚、辛、壬",
        "项目例会，关键词是研发",
    ] {
        assert!(local_scope(text, None).is_none(), "{text}");
    }
}

#[test]
fn literal_topics_meetings_and_incremental_filter_edits() {
    let scope = local_scope("项目例会，同时包含研发和评审", None).unwrap();
    assert_eq!(scope.keywords, ["项目例会", "研发", "评审"]);
    assert!(scope.require_all_keywords && scope.kinds.contains("SCHEDULE"));
    let scope = local_scope(
        "关键词改为校内或竞赛；添加排除词「面试和讲座」以及Ad、ad",
        Some(&scope),
    )
    .unwrap();
    assert_eq!(scope.excluded_keywords, ["面试和讲座", "ad"]);
    assert_eq!(scope.keywords, ["校内", "竞赛"]);
    assert!(!scope.require_all_keywords);
    let scope = local_scope(
        "不限关键词；也收报名；去掉排除词「面试和讲座」",
        Some(&scope),
    )
    .unwrap();
    assert_eq!(scope.excluded_keywords, ["ad"]);
    assert!(
        scope.kinds.contains("EVENT")
            && scope.kinds.contains("SCHEDULE")
            && scope.keywords.is_empty()
    );
    let scope = local_scope("所有通知", Some(&scope)).unwrap();
    assert_eq!(scope.kinds.len(), 5);
    assert_eq!(scope.excluded_keywords, ["ad"]);
    let scope = local_scope("只收报名、资料；关键词是「研发和评审」或校内", Some(&scope)).unwrap();
    assert_eq!(scope.keywords, ["研发和评审", "校内"]);
    assert_eq!(scope.kinds.len(), 2);
}
