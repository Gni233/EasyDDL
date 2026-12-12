use easyddl_course_links::*;
use std::collections::BTreeSet;

const BASE: &str = "https://mooc.mooc.ucas.edu.cn/work/";
fn work(tail: &str) -> String {
    format!("{BASE}task?courseId=543&clazzId=7&workId=102{tail}")
}
fn key(tail: &str) -> String {
    assignment_key(&work(tail)).unwrap()
}

#[test]
fn launches_strip_private_fields_and_keep_android_identity() {
    let source = work("&cpi=99&enc=123&hint=abc#part");
    assert_eq!(
        assignment_key(&source).unwrap(),
        "mooc.mooc.ucas.edu.cn|clazzid=7&courseid=543&workid=102"
    );
    assert_eq!(
        assignment_address(&source).unwrap(),
        format!("{BASE}task?courseId=543&clazzId=7&cpi=99&workId=102")
    );
    let alias = source.replace("clazzId", "classId").replace("task", "view");
    assert_eq!(
        assignment_match(
            &assignment_key(&source).unwrap(),
            &assignment_key(&alias).unwrap()
        ),
        2
    );
    assert_eq!(
        assignment_fingerprint(&source),
        assignment_fingerprint(&alias)
    );
    assert!(requires_assignment_launch(&source));
    assert!(!requires_assignment_launch(&alias));
    assert_eq!(Provider::for_assignment(&alias), Some(Provider::Ucas));
    assert!(assignment_key(&work("&classId=8")).is_none());
    assert!(assignment_key(&work("&workId=102%2f")).is_none());
    assert!(assignment_key(&work("&workId=102"))
        .unwrap()
        .ends_with("workid=102&workid=102"));
}

#[test]
fn strict_https_and_scoped_navigation() {
    for value in [
        "http://i.chaoxing.com/",
        "https://i.chaoxing.com:8000/",
        "https://i.chaoxing.com.not.invalid/",
        "https://@i.chaoxing.com/",
        "https://abc@mooc.ucas.edu.cn/",
        "https://i.chaoxing.com\\@abc.invalid/",
        "https://i.chaoxing.com/\n",
        "https://i.chaoxing.com/%zz",
        "https://.chaoxing.com/",
        "https://Ⓘ.chaoxing.com/",
    ] {
        assert!(!course_page(value), "{value}");
    }
    assert!(authentication_page("https://passport2.chaoxing.com/"));
    assert!(!study_page("https://i.chaoxing.com/%6cogin"));
    assert!(Provider::Ucas.accepts(UCAS) && Provider::Ucas.accepts(UCAS_CATALOG));
    assert!(!Provider::Chaoxing.accepts(UCAS_CATALOG));
    assert_eq!(
        campus_handoff(UCAS, "http://ecourse.ucas.ac.cn/courselist/mycourse").as_deref(),
        Some(UCAS_CATALOG)
    );
    assert!(campus_handoff(UCAS, CHAOXING).is_none());
    assert!(catalog_page(UCAS_CATALOG));
    assert!(ucas_course_home("https://mooc.ucas.edu.cn/portal"));
}

#[test]
fn distinct_assigned_answers_survive_a_common_placeholder() {
    let before = key("&answerId=0");
    let left = key("&answerId=101");
    let right = key("&answerId=102");
    assert!(issued_answer_of(&before, &left));
    assert!(!issued_answer_of(&left, &before));
    assert!(!issued_answer_of(&left, &right));
    assert_eq!(assignment_match(&before, &left), 1);
    assert_eq!(assignment_match(&left, &right), 0);
    assert_eq!(
        assignment_match(&before, &left.replace("clazzid=7", "clazzid=8")),
        0
    );
    assert_eq!(
        assignment_match(&before, &left.replace("mooc.mooc", "mooc")),
        0
    );
    assert!(assigned_work_identity(&left));
    assert_eq!(
        distinct_assignments(&[before.clone(), left.clone(), right.clone()]),
        vec![left.clone(), right.clone()]
    );
    let known = BTreeSet::from([left.clone(), right.clone()]);
    assert!(ambiguous_assignment(&before, &known, None));
    assert!(!ambiguous_assignment(&left, &known, None));
    assert!(!matches_unambiguous_assignment(&before, &known, &known));
    let list = format!("{BASE}worklist?courseId=543&classId=7");
    assert!(assignment_list_for(&left, &list));
    assert!(!assignment_list_for(
        &left,
        &list.replace("classId=7", "classId=8")
    ));
    assert!(!assignment_list_for(
        &left,
        &list.replace("mooc.mooc", "mooc")
    ));
    assert!(same_assignment_list(&list, &format!("{list}&page=2")));
    assert!(matches_class("543/7", "543"));
    assert!(!matches_class("@543/7", "543"));
    assert!(matches_class("@543/7", "543/7"));
}

#[test]
fn named_class_requires_unambiguous_catalog_for_its_term() {
    let now = 1_800_000_000_000;
    let term = "2026—2027 秋季学期";
    let card = Card {
        title: "程序设计基础与实验（C语言）".into(),
        target: "882/49".into(),
    };
    let roster = Roster::from_catalog(term, std::slice::from_ref(&card), now).unwrap();
    assert_eq!(roster.course_for_group("26秋 Ｃ语言1班"), Some("C语言"));
    assert_eq!(
        roster.course_for_group("C语言（2026年秋季）"),
        Some("C语言")
    );
    assert_eq!(roster.course_for_group("25秋 C语言1班"), None);
    assert_eq!(roster.course_for_group("C语言1班"), None);
    assert_eq!(roster.targets["C语言"], "882/49");
    let ambiguous = Roster::from_catalog(
        term,
        &[
            card,
            Card {
                title: "C语言程序设计".into(),
                target: "882/50".into(),
            },
        ],
        now,
    )
    .unwrap();
    assert!(ambiguous.targets.is_empty());
    assert!(ambiguous.course_for_group("26秋 C语言1班").is_none());
    let dir = std::path::Path::new(env!("CARGO_TARGET_TMPDIR"))
        .join(format!("roster-{}", std::process::id()));
    std::fs::create_dir(&dir).unwrap();
    roster.save(&dir).unwrap();
    assert_eq!(Roster::read(&dir, now), Some(roster));
    assert_eq!(Roster::read(&dir, now - 1), None);
    assert_eq!(Roster::read(&dir, now + 7 * 86_400_000 + 1), None);
    std::fs::remove_file(dir.join("current-course-roster.properties")).unwrap();
    std::fs::remove_dir(dir).unwrap();
}

#[test]
fn chat_keys_are_normalized_per_channel() {
    assert_eq!(group_key("QQ", "Ｃ语言 1班"), group_key("QQ", "c语言1班"));
    assert_ne!(group_key("QQ", "课程群"), group_key("WECHAT", "课程群"));
    assert!(group_key("APP", "课程群").is_empty());
    assert!(valid_hash(&group_key("WECHAT", "课程群")));
}
