use easyddl_domain::{Evidence, Inbox, Item, Work};
use easyddl_store::{
    atomic_write, load, load_with_recovery, read_properties, save, save_recovered,
    write_properties, Fields, INBOX_FILE,
};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

struct Profile(PathBuf);

impl Profile {
    fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let serial = NEXT.fetch_add(1, Ordering::Relaxed);
        let path =
            std::env::temp_dir().join(format!("EasyDDL 单元测试 {}-{serial}", std::process::id()));
        fs::create_dir(&path).unwrap();
        Self(path)
    }

    fn dir(&self) -> &Path {
        &self.0
    }
    fn path(&self) -> PathBuf {
        self.0.join(INBOX_FILE)
    }
    fn file(&self, name: &str) -> PathBuf {
        self.0.join(name)
    }
    fn write(&self, text: &str) {
        fs::write(self.path(), text).unwrap();
    }
    fn bytes(&self) -> Vec<u8> {
        fs::read(self.path()).unwrap()
    }

    fn names(&self) -> Vec<String> {
        let mut names: Vec<_> = fs::read_dir(&self.0)
            .unwrap()
            .map(|entry| entry.unwrap().file_name().into_string().unwrap())
            .collect();
        names.sort();
        names
    }
}

impl Drop for Profile {
    fn drop(&mut self) {
        if let Ok(files) = fs::read_dir(&self.0) {
            for file in files.flatten() {
                let _ = fs::remove_file(file.path());
            }
        }
        let _ = fs::remove_dir(&self.0);
    }
}

const HEADER: &str = "format=1\nitems=2\nnext=3\n";
const FIRST: &str =
    "i.0.id=1\ni.0.kind=HOMEWORK\ni.0.title=可用事项\ni.0.updated=1700000000000\ni.0.count=0\n";
const SECOND: &str =
    "i.1.id=2\ni.1.kind=EVENT\ni.1.title=第二项\ni.1.updated=1700000000010\ni.1.count=0\n";

fn sample() -> String {
    [HEADER, FIRST, SECOND].concat()
}

#[test]
fn java_defaults_and_legacy_sidecars_load_without_touching_files() {
    let profile = Profile::new();
    assert!(read_properties(&profile.file("missing.properties"))
        .unwrap()
        .is_empty());
    let initial = load(profile.dir()).unwrap();
    assert_eq!(initial.next_id, 1);
    assert_eq!(initial.get("rule.sources"), "QQ,WECHAT,CHAOXING,IMPORT");
    assert_eq!(initial.get("rule.hours"), "24");
    assert!(profile.names().is_empty());
    let legacy = [
        (
            "application-notifications.json",
            "application.bindings",
            "[{\"app\":\"示例\"}]",
        ),
        (
            "application-notice-names.json",
            "application.names",
            "{\"名称\":\"示例\"}",
        ),
        ("item-rules.json", "rule.itemRules", "{ \"rules\" : [] }"),
        (
            "homework-patterns.json",
            "homework.patterns",
            "{\"fingerprint\":\"测试\",\"rules\":[]}",
        ),
    ];
    for (name, _, data) in legacy {
        fs::write(profile.file(name), data).unwrap();
    }
    let mut restored = load(profile.dir()).unwrap();
    for (_, key, data) in legacy {
        assert_eq!(restored.get(key), data);
    }
    assert!(!profile.path().exists());
    restored.set("application.bindings", "");
    restored.set("application.names", "");
    restored.set("rule.itemRules", "");
    save(profile.dir(), &restored).unwrap();
    assert_eq!(load(profile.dir()).unwrap(), restored);
    assert_eq!(profile.names().len(), legacy.len() + 1);
    for (name, _, data) in legacy {
        assert_eq!(fs::read_to_string(profile.file(name)).unwrap(), data);
    }
}

#[test]
fn lossless_first_legacy_backup_excludes_neighboring_profiles_and_keys() {
    let p = Profile::new();
    let input = format!(
        "#EasyDdl inbox\r\n#Fri May 29 10:30:00 CST 2026\r\n{}",
        sample()
    );
    p.write(&input);
    let backup = p.file("inbox.properties.pre-0.6.0");
    fs::write(&backup, b"older backup").unwrap();
    fs::write(p.file("model.properties"), b"fake=example-setting").unwrap();
    fs::write(p.file("test-protected-key"), b"synthetic-only").unwrap();
    let mut inbox = load(p.dir()).unwrap();
    assert!(!p.file("inbox.properties.pre-0.6.0-2").exists());
    inbox.items[0].title.push_str(" 📝");
    save(p.dir(), &inbox).unwrap();
    let migration = p.file("inbox.properties.pre-0.6.0-2");
    assert_eq!(fs::read(&backup).unwrap(), b"older backup");
    assert_eq!(fs::read(&migration).unwrap(), input.as_bytes());
    assert_eq!(load(p.dir()).unwrap(), inbox);
    inbox.items[1].done = true;
    save(p.dir(), &inbox).unwrap();
    assert_eq!(fs::read(&migration).unwrap(), input.as_bytes());
    assert_eq!(
        fs::read(p.file("model.properties")).unwrap(),
        b"fake=example-setting"
    );
    assert_eq!(
        fs::read(p.file("test-protected-key")).unwrap(),
        b"synthetic-only"
    );
    assert_eq!(p.names().len(), 5);
    let old = p.bytes();
    save(p.dir(), &inbox).unwrap();
    assert_eq!(p.bytes(), old);
}

#[test]
fn fields_follow_their_records_across_reordering_and_deletion() {
    let p = Profile::new();
    let mut inbox = load(p.dir()).unwrap();
    for (key, v) in [
        ("sync.journal", "opaque\njournal"),
        ("rule.memory", "{\"topic\":\"课程\"}"),
        ("intakeStatistics.originals", "[[1,2,3]]"),
        ("merged.4", "1"),
        ("movedOriginal.4.abc", "1"),
        ("agenda.opened", "a\tb\tc"),
        ("duplicate.separate", "1:2"),
        ("future.🎓", "选课\n🏆"),
        ("i.sparse.label", "未知字段"),
        ("i.999.future", "sparse"),
        ("feed.0", "https://example.invalid/课程?year=2026"),
        ("feeds", "1"),
    ] {
        inbox.set(key, v);
    }
    for (n, kind) in ["HOMEWORK", "EVENT", "REFERENCE", "OTHER", "SCHEDULE"]
        .into_iter()
        .enumerate()
    {
        let mut item = Item {
            title: format!("第 {n} 题🙂\t\\\n"),
            kind: kind.into(),
            identity: format!("live:{n}"),
            due: Some(1811111000000),
            link: "https://example.invalid/test?a=b#x".into(),
            updated: 1811111000000 + n as i64,
            done: n == 1,
            completed_at: (n == 1).then_some(1811111000123),
            submitted: n == 2,
            attention: true,
            sample: n == 3,
            amended: true,
            reminded: Some(1811110999999),
            reminder_override: Some(-1),
            local_deadline: "~\t\t1811110999999".into(),
            general: "sample\t测试\t1811110999999\tOPEN".into(),
            work: Some(Work {
                overview: "概述".into(),
                prompts: "".into(),
                attachments: "📁1.docx".into(),
                deadline: Some(1811111000001),
            }),
            ..Item::default()
        };
        item.extra
            .insert("activity".into(), "RECEIVED\tIMPORT\t1811111000000".into());
        item.extra.insert(
            "update".into(),
            format!("{}\tRECEIVED:IMPORT:1811111000000", n + 1),
        );
        item.extra.insert("work.v2".into(), format!("题号{n}"));
        item.extra.insert("e.99.sparse".into(), "未来记录".into());
        for channel in ["QQ", "WECHAT", "CHAOXING", "WEB", "IMPORT", "APP"] {
            item.evidence.push(Evidence {
                channel: channel.into(),
                origin: "离散数学".into(),
                body: "来源 #1\n问题：🚀".into(),
                time: 1811110999998,
                link: "https://example.invalid/thread".into(),
                key: format!("{channel}-{n}"),
                approximate: channel == "WECHAT",
                provenance: "opaque\nreceipt".into(),
                extra: Fields::from([("future.字段".into(), format!("{channel}-{n}"))]),
            });
        }
        inbox.insert(item);
    }
    inbox.set("updates.sequence", 5);
    save(p.dir(), &inbox).unwrap();
    let mut round = load(p.dir()).unwrap();
    assert_eq!(round, inbox);
    round.items.remove(1);
    round.items.reverse();
    round.items[0].evidence.reverse();
    save(p.dir(), &round).unwrap();
    assert_eq!(load(p.dir()).unwrap(), round);
    let wire = read_properties(&p.path()).unwrap();
    assert_eq!(wire["i.0.e.0.future.字段"], "APP-4");
    assert_eq!(wire["i.0.work.v2"], "题号4");
    assert_eq!(wire["i.0.reminderOverride"], "-1");
    assert_eq!(wire["i.0.reminded"], "1811110999999");
    assert_eq!(wire["i.0.work.prompts"], "");
    assert_eq!(wire["items"], "4");
    assert_eq!(wire["next"], "6");
    assert_eq!(wire["format"], "1");
    assert!(!wire.contains_key("i.4.id"));
    assert!(!wire.contains_key("i.0.completedAt"));
}

#[test]
fn restores_next_id_update_sequence_and_keeps_invalid_optional_preview_date() {
    let p = Profile::new();
    let mut old = sample()
        .replace("next=3", "next=1")
        .replace("i.1.id=2", "i.1.id=12");
    old.push_str(
        "updates.sequence=1\ni.0.update=24\\tRECEIVED:QQ:123\ni.1.update=51\ni.1.done=true\n",
    );
    old.push_str("i.0.work.prompts=题目\\n内容\ni.0.work.deadline=bad\n");
    p.write(&old);
    let mut inbox = load(p.dir()).unwrap();
    assert_eq!(inbox.next_id, 13);
    assert_eq!(inbox.get("updates.sequence"), "24");
    assert_eq!(inbox.items[0].work.as_ref().unwrap().deadline, None);
    assert_eq!(inbox.items[0].work.as_ref().unwrap().prompts, "题目\n内容");
    save(p.dir(), &inbox).unwrap();
    assert_eq!(
        read_properties(&p.path()).unwrap()["i.0.work.deadline"],
        "bad"
    );
    inbox.items[0].work.as_mut().unwrap().deadline = Some(1811110999998);
    save(p.dir(), &inbox).unwrap();
    assert_eq!(
        read_properties(&p.path()).unwrap()["i.0.work.deadline"],
        "1811110999998"
    );
}

#[test]
fn damaged_sibling_is_quarantined_and_cannot_be_committed_by_normal_save() {
    let p = Profile::new();
    let broken = sample().replace("kind=EVENT", "kind=BOGUS");
    p.write(&broken);
    assert!(load(p.dir()).is_err());
    assert_eq!(p.names().len(), 1);
    let result = load_with_recovery(p.dir()).unwrap();
    let recovery = result.recovery.unwrap();
    assert_eq!(recovery.skipped, 1);
    assert!(!recovery.unreadable && !recovery.settings_reset);
    assert_eq!(result.inbox.items[0].title, "可用事项");
    assert_eq!(fs::read(&recovery.backup).unwrap(), broken.as_bytes());
    assert!(save(p.dir(), &result.inbox).is_err());
    assert_eq!(p.bytes(), broken.as_bytes());
    let repeated = load_with_recovery(p.dir()).unwrap().recovery.unwrap();
    assert_eq!(repeated.backup, recovery.backup);
    assert_eq!(p.names().len(), 2);
    fs::write(&recovery.backup, b"changed backup").unwrap();
    assert!(save_recovered(p.dir(), &result.inbox, &recovery).is_err());
    assert_eq!(p.bytes(), broken.as_bytes());
    fs::write(&recovery.backup, &broken).unwrap();
    save_recovered(p.dir(), &result.inbox, &recovery).unwrap();
    assert_eq!(load(p.dir()).unwrap(), result.inbox);
    assert_eq!(fs::read(&recovery.backup).unwrap(), broken.as_bytes());
    assert!(save_recovered(p.dir(), &result.inbox, &recovery).is_err());
}

#[test]
fn unsupported_versions_and_unreadable_inputs_are_kept_intact() {
    for bytes in [
        b"format=1\nbroken=\\uZZZZ\n".as_slice(),
        b"format=2\nitems=0\nnext=1\n",
        b"\xff\xfe",
        b"",
    ] {
        let p = Profile::new();
        fs::write(p.path(), bytes).unwrap();
        assert!(load(p.dir()).is_err());
        let result = load_with_recovery(p.dir()).unwrap();
        let recovery = result.recovery.as_ref().unwrap();
        assert!(recovery.unreadable);
        assert!(result.inbox.items.is_empty());
        assert!(save(p.dir(), &Inbox::default()).is_err());
        if bytes.starts_with(b"format=2") {
            assert!(save_recovered(p.dir(), &result.inbox, recovery).is_err());
        }
        assert_eq!(fs::read(&recovery.backup).unwrap(), bytes);
        assert_eq!(p.bytes(), bytes);
    }
}

#[test]
fn malformed_counts_ids_and_duplicate_keys_never_erase_records_or_preallocate() {
    let source = sample();
    for original in [
        source.replace("items=2", "items=2147483647"),
        source.replace("items=2", "items=0"),
        source.replace("items=2", "items=-1"),
        source.replace("items=2", "items=not-a-number"),
        source.replace("i.0.count=0", "i.0.count=2147483647"),
        source.replace("i.0.count=0", "i.0.count=0\ni.0.e.0.channel=QQ"),
        source.replace("i.0.id=1", "i.0.id=9223372036854775807"),
        source.replace("i.0.id=1", "i.0.id=2"),
        source.replace("i.0.id=1", "i.0.id=1\ni.0.id=3"),
        source.replace("next=3", "next=9223372036854775807"),
        source.replace("next=3", "next=NaN"),
    ] {
        let p = Profile::new();
        p.write(&original);
        assert!(load(p.dir()).is_err());
        let result = load_with_recovery(p.dir()).unwrap();
        assert!(result.recovery.is_some());
        assert!(!result.inbox.items.is_empty());
        assert!(save(p.dir(), &result.inbox).is_err());
        assert_eq!(p.bytes(), original.as_bytes());
    }
}

#[test]
fn partial_recovery_repairs_only_damaged_settings() {
    let p = Profile::new();
    let data = format!(
        "{}feeds=8\nrule.hours=invalid\nrule.change=false\nfuture.feature=test\n",
        sample()
    );
    p.write(&data);
    let loaded = load_with_recovery(p.dir()).unwrap();
    let recovery = loaded.recovery.unwrap();
    assert!(recovery.settings_reset);
    assert_eq!(loaded.inbox.items.len(), 2);
    assert_eq!(loaded.inbox.get("feeds"), "0");
    assert_eq!(loaded.inbox.get("rule.hours"), "24");
    assert_eq!(loaded.inbox.get("rule.change"), "false");
    assert_eq!(loaded.inbox.get("future.feature"), "test");
    assert!(save(p.dir(), &loaded.inbox).is_err());
    save_recovered(p.dir(), &loaded.inbox, &recovery).unwrap();
    assert_eq!(fs::read(&recovery.backup).unwrap(), data.as_bytes());
    assert_eq!(load(p.dir()).unwrap(), loaded.inbox);
}

#[test]
fn truncation_detected_even_if_properties_remain_parseable() {
    let p = Profile::new();
    let mut inbox = load(p.dir()).unwrap();
    inbox.set("zz.future", "must not disappear");
    save(p.dir(), &inbox).unwrap();
    let data = String::from_utf8(p.bytes()).unwrap();
    let truncated = data.split_once("zz.future=").unwrap().0;
    p.write(truncated);
    assert_eq!(read_properties(&p.path()).unwrap()["format"], "1");
    assert!(load(p.dir()).is_err());
    assert!(save(p.dir(), &inbox).is_err());
    assert_eq!(p.bytes(), truncated.as_bytes());
}

#[test]
fn verified_checksum_does_not_authorize_unknown_schema_or_invalid_records() {
    use sha2::{Digest, Sha256};
    for original in [
        sample().replace("format=1", "format=2"),
        sample().replace("i.0.id=1", "i.0.id=2"),
    ] {
        let p = Profile::new();
        let header = format!(
            "#EasyDdl inbox\n#EasyDDL SHA-256 {:x}\n",
            Sha256::digest(original.as_bytes())
        );
        let bytes = header + &original;
        p.write(&bytes);
        let result = load_with_recovery(p.dir()).unwrap();
        let recovery = result.recovery.unwrap();
        assert_eq!(
            recovery.unsupported_format(),
            original.starts_with("format=2")
        );
        assert!(save(p.dir(), &Inbox::default()).is_err());
        assert_eq!(p.bytes(), bytes.as_bytes());
        assert_eq!(fs::read(&recovery.backup).unwrap(), bytes.as_bytes());
    }
}

#[cfg(windows)]
#[test]
fn unicode_destination_beyond_max_path_supports_first_write_and_replacement() {
    use std::os::windows::ffi::OsStrExt;
    let p = Profile::new();
    let path = p.file(&format!("{}.properties", "长文件".repeat(79)));
    assert!(path.as_os_str().encode_wide().count() > 260);
    atomic_write(&path, b"first").unwrap();
    atomic_write(&path, b"second").unwrap();
    assert_eq!(fs::read(path).unwrap(), b"second");
    assert_eq!(p.names().len(), 1);
}

#[test]
fn invalid_snapshots_cannot_replace_the_primary() {
    let p = Profile::new();
    p.write(&sample());
    let mut inbox = load(p.dir()).unwrap();
    inbox.items[1].id = 1;
    assert!(save(p.dir(), &inbox).is_err());
    inbox.items[1].id = 2;
    inbox.items[0]
        .extra
        .insert("title".into(), "override".into());
    assert!(save(p.dir(), &inbox).is_err());
    inbox.items[0].extra.clear();
    inbox.set("format", "3");
    assert!(save(p.dir(), &inbox).is_err());
    assert_eq!(p.bytes(), sample().as_bytes());
    assert_eq!(p.names().len(), 1);
}

#[test]
fn write_failure_prevents_migration_and_no_settings_backups_are_created() {
    let p = Profile::new();
    p.write(&sample());
    let blocked = p.file("inbox.properties.pre-0.6.0");
    fs::create_dir(&blocked).unwrap();
    let mut inbox = load(p.dir()).unwrap();
    inbox.items[0].done = true;
    assert!(save(p.dir(), &inbox).is_err());
    assert_eq!(p.bytes(), sample().as_bytes());
    fs::remove_dir(&blocked).unwrap();
    assert!(atomic_write(&p.path().join("invalid"), b"bad parent").is_err());
    let settings = p.file("prefs.properties");
    write_properties(&settings, &Fields::from([("a".into(), "设置一".into())])).unwrap();
    write_properties(&settings, &Fields::from([("b".into(), "设置二".into())])).unwrap();
    assert_eq!(read_properties(&settings).unwrap()["b"], "设置二");
    fs::write(&settings, b"not-readable=\\uZZZZ").unwrap();
    assert!(write_properties(&settings, &Fields::new()).is_err());
    assert_eq!(fs::read(&settings).unwrap(), b"not-readable=\\uZZZZ");
    assert_eq!(p.names().len(), 2);
}

#[cfg(windows)]
#[test]
fn windows_sharing_violation_during_publish_leaves_old_contents_and_no_temp() {
    use std::os::windows::fs::OpenOptionsExt;
    use windows_sys::Win32::Storage::FileSystem::{FILE_SHARE_READ, FILE_SHARE_WRITE};
    let p = Profile::new();
    let mut inbox = load(p.dir()).unwrap();
    save(p.dir(), &inbox).unwrap();
    let original = p.bytes();
    let lock = fs::OpenOptions::new()
        .read(true)
        .share_mode(FILE_SHARE_READ | FILE_SHARE_WRITE)
        .open(p.path())
        .unwrap();
    inbox.set("future", "changed");
    assert!(save(p.dir(), &inbox).is_err());
    assert_eq!(p.bytes(), original);
    assert_eq!(p.names(), [INBOX_FILE]);
    drop(lock);
    save(p.dir(), &inbox).unwrap();
    assert_eq!(load(p.dir()).unwrap(), inbox);
}
