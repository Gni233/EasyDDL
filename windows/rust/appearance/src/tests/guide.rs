use super::Scratch;
use crate::{Evidence, Onboarding, Step, Summary};
use easyddl_domain::Item;
use std::fs;
use Step::*;

const FIRST: Evidence = Evidence {
    homework_added: true,
    desktop_card: false,
    reminder: false,
};
const SECOND: Evidence = Evidence {
    desktop_card: true,
    ..FIRST
};
const ALL: Evidence = Evidence {
    reminder: true,
    ..SECOND
};

#[test]
fn first_run_and_upgrade_detection_do_not_write_at_startup() {
    let scratch = Scratch::new();
    let dir = scratch.path();
    assert!(Onboarding::read(dir, false).active());
    assert!(!Onboarding::read(dir, true).active());
    assert_eq!(fs::read_dir(dir).unwrap().count(), 0);
    fs::write(dir.join("inbox.properties"), "items=0\n").unwrap();
    assert!(!Onboarding::read(dir, false).active());
    assert!(!Onboarding::read(dir, true).active());
    let mut upgraded = Onboarding::read(dir, true);
    upgraded.enter(ALL).unwrap();
    upgraded.finish().unwrap();
    assert_eq!(fs::read_dir(dir).unwrap().count(), 1);
}

#[test]
fn first_run_requires_real_results_and_resumes_after_creating_an_inbox() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    let mut guide = Onboarding::read(dir, false);
    let none = Evidence::from_items(
        &[Item {
            sample: true,
            ..Item::default()
        }],
        false,
        false,
    );
    guide.enter(none)?;
    assert_eq!(
        fs::read(dir.join("onboarding.inprogress")).unwrap(),
        b"true\n"
    );
    assert!(!guide.can_continue(none) && !guide.advance(none)?);
    assert_eq!(guide.step(), AddHomework);
    fs::write(dir.join("inbox.properties"), "items=1\n").unwrap();
    assert!(guide.advance(FIRST)?);
    assert_eq!(guide.step(), DesktopCard);
    assert_eq!(
        fs::read(dir.join("onboarding.step")).unwrap(),
        b"desktop_card\n"
    );
    let mut guide = Onboarding::read(dir, true);
    assert!(guide.active());
    guide.enter(FIRST)?;
    assert!(!guide.advance(FIRST)?);
    assert!(guide.advance(SECOND)?);
    assert_eq!(guide.step(), Reminder);
    assert!(!guide.advance(SECOND)?);
    assert!(guide.advance(ALL)?);
    assert_eq!(guide.step(), Done);
    assert!(!guide.advance(ALL)? && !guide.completed());
    guide.finish()?;
    assert!(guide.completed() && !guide.active());
    assert_eq!(
        fs::read(dir.join("onboarding.completed")).unwrap(),
        b"true\n"
    );
    assert!(!dir.join("onboarding.inprogress").exists());
    fs::write(dir.join("onboarding.inprogress"), "true\n").unwrap();
    assert!(!Onboarding::read(dir, false).active());
    assert_eq!(
        fs::read(dir.join("inbox.properties")).unwrap(),
        b"items=1\n"
    );
    Ok(())
}

#[test]
fn back_survives_refresh_and_skips_survive_restart() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    let mut guide = Onboarding::read(dir, false);
    guide.enter(SECOND)?;
    assert_eq!(guide.step(), Reminder);
    guide.back(SECOND)?;
    assert_eq!(guide.step(), DesktopCard);
    assert!(!guide.refresh(SECOND)?);
    assert!(!guide.refresh(ALL)?);
    assert_eq!(guide.step(), DesktopCard);
    assert!(guide.advance(ALL)?);
    assert!(guide.refresh(ALL)?);
    assert_eq!(guide.step(), Done);
    guide.back(ALL)?;
    guide.back(ALL)?;
    guide.back(ALL)?;
    assert!(!guide.back(ALL)?);
    assert!(guide.skip_step()? && guide.skip_step()?);
    let mut resumed = Onboarding::read(dir, false);
    resumed.enter(Evidence::default())?;
    assert_eq!(resumed.step(), Reminder);
    assert!(resumed.skip_to_done()?);
    assert_eq!(resumed.step(), Done);
    assert!(!resumed.completed());
    resumed.finish()?;
    assert!(resumed.completed());
    Ok(())
}

#[test]
fn walkthrough_of_an_existing_install_never_changes_user_files() -> Result<(), String> {
    let scratch = Scratch::new();
    let dir = scratch.path();
    fs::write(dir.join("inbox.properties"), "items=10\n").unwrap();
    fs::write(dir.join("onboarding.step"), "reminder\n").unwrap();
    let mut guide = Onboarding::read(dir, true);
    guide.replay();
    assert!(guide.replaying() && guide.active());
    guide.enter(ALL)?;
    assert!(!guide.refresh(ALL)?);
    assert_eq!(guide.step(), AddHomework);
    assert!(guide.advance(Evidence::default())?);
    assert_eq!(guide.step(), DesktopCard);
    guide.back(ALL)?;
    guide.finish()?;
    assert!(!guide.active() && !guide.replaying());
    assert_eq!(fs::read_dir(dir).unwrap().count(), 2);
    assert_eq!(
        fs::read(dir.join("onboarding.step")).unwrap(),
        b"reminder\n"
    );
    assert_eq!(
        fs::read(dir.join("inbox.properties")).unwrap(),
        b"items=10\n"
    );
    Ok(())
}

#[test]
fn failure_to_persist_does_not_dismiss_the_guide() {
    let scratch = Scratch::new();
    let dir = scratch.path();
    let blocked = dir.join("blocked");
    fs::write(&blocked, "file").unwrap();
    let mut guide = Onboarding::read(&blocked, false);
    assert!(guide.enter(FIRST).is_err() && guide.finish().is_err());
    assert!(guide.active() && !guide.completed());
    let mut guide = Onboarding::read(dir, false);
    guide.enter(Evidence::default()).unwrap();
    fs::create_dir(dir.join("onboarding.step")).unwrap();
    assert!(guide.advance(FIRST).is_err());
    assert_eq!(guide.step(), AddHomework);
    fs::create_dir(dir.join("onboarding.completed")).unwrap();
    assert!(guide.finish().is_err());
    assert!(guide.active() && !guide.completed());
    assert!(dir.join("onboarding.inprogress").exists());
}

#[test]
fn summary_and_step_names_are_compatible_with_existing_installs() {
    for step in [AddHomework, DesktopCard, Reminder, Done] {
        assert_eq!(Step::parse(step.write(), AddHomework), step);
    }
    assert_eq!(Step::parse(" DESKTOP-CARD\r\n", Done), DesktopCard);
    assert_eq!(Step::parse("unknown", Reminder), Reminder);
    let empty = Summary::default();
    assert!(empty.homework_text().contains("作业 0 项"));
    assert!(empty.nearest_text().contains("暂无"));
    assert_eq!(empty.status_line(), "桌面卡片未设置 · 系统提醒未设置");
    assert_eq!(empty.completion_text("提醒").lines().count(), 2);
    let items = [
        Item {
            sample: true,
            due: Some(0),
            ..Item::default()
        },
        Item {
            done: true,
            due: Some(1),
            ..Item::default()
        },
        Item {
            submitted: true,
            due: Some(2),
            ..Item::default()
        },
        Item {
            due: Some(4),
            ..Item::default()
        },
        Item {
            due: Some(3),
            ..Item::default()
        },
        Item::default(),
    ];
    let summary = Summary::from_items(&items, true, false, |ms| {
        assert_eq!(ms, 3);
        "12-20 23:59".into()
    });
    assert_eq!(summary.homework_count, 5);
    assert_eq!(
        Done.description(&summary),
        "作业5项 · 最近12-20 23:59\n卡片已开启 · 通知读取未设置"
    );
    assert_eq!(Evidence::from_items(&items, true, false), SECOND);
}
