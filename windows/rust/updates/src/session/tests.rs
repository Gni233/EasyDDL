use super::*;
use crate::{
    install::Artifact,
    test_support::{record, release as asset, wait_until, Offline},
};
use serde_json::json;
use std::fs::{self, File};

const FIXTURE: &[u8] = b"synthetic executable";
struct TestSignature;
impl Authenticator for TestSignature {
    fn verify(
        &self,
        path: &Path,
        _: &File,
        version: &str,
        artifact: Artifact<'_>,
    ) -> Result<(), String> {
        if matches!(artifact, Artifact::Setup)
            && newer(version, VERSION)
            && fs::read(path).unwrap() == FIXTURE
        {
            Ok(())
        } else {
            Err("invalid test signature".into())
        }
    }
}

fn session(path: &Path, client: &Arc<Offline>) -> UpdateSession {
    UpdateSession::with_services(path, Kind::Setup, client.clone(), Arc::new(TestSignature))
}

fn phase(session: &UpdateSession, expected: Phase) -> Screen {
    wait_until(|| !session.busy());
    let screen = session.screen();
    assert_eq!(screen.phase, expected, "{screen:?}");
    screen
}

fn version_after_current(offset: u32) -> String {
    // Use the update feed's three-component version domain, not a release-specific literal.
    let [major, minor, patch] = release::parse_version(VERSION).expect("package version");
    let patch = patch + offset;
    let minor = minor + patch / 100_000;
    let candidate = format!(
        "{}.{}.{}",
        major + minor / 100_000,
        minor % 100_000,
        patch % 100_000
    );
    assert!(newer(&candidate, VERSION));
    candidate
}

fn catalog(version: &str) -> String {
    json!([record(&asset(Kind::Setup, version, FIXTURE))]).to_string()
}

#[test]
fn delayed_timer_announces_without_automatically_downloading() {
    let home = tempfile::tempdir().unwrap();
    let client = Arc::new(Offline::default());
    let session = session(home.path(), &client);
    assert_eq!(session.screen().phase, Phase::Idle);
    assert!(client.requests().is_empty());
    client.respond(200, catalog(&version_after_current(1)));
    session.start();
    session.start();
    wait_until(|| session.screen().phase == Phase::Available);
    assert_eq!(
        session.take_notice().unwrap().version,
        version_after_current(1)
    );
    assert!(session.take_notice().is_none());
    assert!(session.take_install().is_none());
    assert_eq!(client.requests().len(), 1);
    session.close();
    session.check(false);
    session.download_and_install();
    assert_eq!(client.requests().len(), 1);
}

#[test]
fn notices_repeat_per_reopen_and_version_specific_mute_survives_restart() {
    let home = tempfile::tempdir().unwrap();
    let client = Arc::new(Offline::default());
    let path = home.path();
    let next = version_after_current(1);
    let following = version_after_current(2);
    fs::write(path.join("update-notice-windows_setup.txt"), &next).unwrap();
    fs::write(path.join("update-muted-windows_portable.txt"), &next).unwrap();
    client.respond(200, catalog(&next));
    {
        let session = session(path, &client);
        session.check(true);
        phase(&session, Phase::Available);
        assert_eq!(session.take_notice().unwrap().version, next);
        assert!(session.take_notice().is_none());
        session.check(true);
        phase(&session, Phase::Available);
        assert!(session.take_notice().is_none());
        session.reopen();
        phase(&session, Phase::Available);
        assert!(session.take_notice().is_some());
        let mute = path.join("update-muted-windows_setup.txt");
        assert!(!mute.exists());
        session.mute_notice().unwrap();
        assert_eq!(fs::read_to_string(mute).unwrap(), next);
        session.reopen();
        phase(&session, Phase::Available);
        assert!(session.take_notice().is_none());
    }
    let session = session(path, &client);
    session.check(true);
    let screen = phase(&session, Phase::Available);
    assert_eq!(screen.message(), format!("发现新版 {}", next));
    assert!(session.take_notice().is_none());
    fs::write(path.join("updates/release-list.json"), catalog(&following)).unwrap();
    session.reopen();
    phase(&session, Phase::Available);
    assert_eq!(session.take_notice().unwrap().version, following);
    assert_eq!(client.requests().len(), 1);
}

#[test]
fn manual_check_is_visible_but_never_a_notice_and_preserves_last_good_screen_on_error() {
    let home = tempfile::tempdir().unwrap();
    let client = Arc::new(Offline::default());
    let session = session(home.path(), &client);
    session.check(true);
    assert_eq!(phase(&session, Phase::Idle), Screen::default());
    client.respond(200, catalog(&version_after_current(1)));
    session.act();
    let available = phase(&session, Phase::Available);
    assert!(session.take_notice().is_none());
    assert_eq!(available.action(), "下载更新");
    session.check(false);
    let failed = phase(&session, Phase::Available);
    assert_eq!(failed.message(), FAILED_CHECK);
    assert_eq!(available.release, failed.release);
    client.respond(200, catalog(VERSION));
    session.check(false);
    assert_eq!(
        phase(&session, Phase::Current).message(),
        "当前已是最新版本。"
    );
    assert!(session.take_notice().is_none());
}

#[test]
fn primary_download_and_verify_before_single_handoff() {
    let home = tempfile::tempdir().unwrap();
    let path = home.path();
    let client = Arc::new(Offline::default());
    client.respond(200, catalog(&version_after_current(1)));
    client.respond(200, FIXTURE);
    {
        let session = session(path, &client);
        session.act();
        phase(&session, Phase::Available);
        session.act();
        let ready = phase(&session, Phase::Ready);
        assert_eq!(ready.percent(), 100);
        assert_eq!(ready.action(), "安装更新");
        assert!(session.take_install().is_none());
    }
    let session = session(path, &client);
    session.check(true);
    let ready = phase(&session, Phase::Ready);
    let target = path
        .join("updates")
        .join(ready.release.unwrap().file_name());
    session.act();
    phase(&session, Phase::Ready);
    let action = session.take_install().unwrap();
    assert!(session.take_install().is_none());
    assert!(fs::write(&target, b"locked").is_err());
    drop(action);
    fs::write(&target, b"changed since download").unwrap();
    session.act();
    assert_eq!(phase(&session, Phase::Available).message(), EXPIRED);
    assert!(session.take_install().is_none());
    assert_eq!(client.requests().len(), 2);
}

#[test]
fn combined_action_skips_handoff_on_bad_bytes_or_untrusted_signer() {
    let home = tempfile::tempdir().unwrap();
    let client = Arc::new(Offline::default());
    let session = session(home.path(), &client);
    client.respond(200, catalog(&version_after_current(1)));
    client.respond(200, b"wrong");
    client.respond(200, FIXTURE);
    session.check(true);
    phase(&session, Phase::Available);
    session.download_and_install();
    assert_eq!(phase(&session, Phase::Available).message(), FAILED_DOWNLOAD);
    assert!(session.take_install().is_none());
    session.download_and_install();
    phase(&session, Phase::Ready);
    assert!(session.take_install().is_some());
    let bad = asset(Kind::Setup, &version_after_current(2), b"untrusted");
    client.respond(200, json!([record(&bad)]).to_string());
    client.respond(200, b"untrusted");
    session.check(false);
    phase(&session, Phase::Available);
    session.download_and_install();
    assert_eq!(
        phase(&session, Phase::Ready).message(),
        "invalid test signature"
    );
    assert!(session.take_install().is_none());
}

#[test]
fn progress_display_and_busy_actions_do_not_overlap() {
    let mut state = State::default();
    state.screen.release = Some(asset(Kind::Portable, "0.6.9", b"1234"));
    state.screen.phase = Phase::Available;
    assert!(state.begin_download(false).is_some());
    assert!(state.begin_download(true).is_none());
    assert!(state.check(false).is_none());
    state.screen.received = 3;
    assert_eq!(state.screen.percent(), 75);
    assert_eq!(state.screen.message(), "正在下载 0.6.9 · 75%");
    assert!(state.screen.busy());
}

#[test]
fn close_during_download_cleans_partial_bytes_and_cancels_handoff() {
    use crate::net::{Request, Response};
    use std::io::{self, Cursor, Read};
    struct Paused {
        client: Offline,
        download: Mutex<Option<Waiting>>,
    }
    struct Waiting {
        entered: Sender<()>,
        resume: Receiver<()>,
        bytes: Cursor<&'static [u8]>,
    }
    impl Read for Waiting {
        fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
            if self.bytes.position() == 0 {
                self.entered.send(()).unwrap();
                self.resume
                    .recv_timeout(Duration::from_secs(5))
                    .map_err(|_| io::ErrorKind::TimedOut)?;
            }
            self.bytes.read(buffer)
        }
    }
    impl Transport for Paused {
        fn request(&self, request: Request<'_>) -> Result<Response, String> {
            if matches!(request, Request::Download(_)) {
                let body = lock(&self.download).take().ok_or("duplicate download")?;
                return Ok(Response {
                    status: 200,
                    location: None,
                    body: Box::new(body),
                });
            }
            self.client.request(request)
        }
    }
    let home = tempfile::tempdir().unwrap();
    let (entered, rx) = mpsc::channel();
    let (release, resume) = mpsc::channel();
    let client = Arc::new(Paused {
        client: Offline::default(),
        download: Mutex::new(Some(Waiting {
            entered,
            resume,
            bytes: Cursor::new(FIXTURE),
        })),
    });
    client.client.respond(200, catalog(&version_after_current(1)));
    let session =
        UpdateSession::with_services(home.path(), Kind::Setup, client, Arc::new(TestSignature));
    session.check(true);
    phase(&session, Phase::Available);
    session.download_and_install();
    rx.recv_timeout(Duration::from_secs(5)).unwrap();
    assert!(session.busy());
    session.close();
    release.send(()).unwrap();
    wait_until(|| Arc::strong_count(&session.worker) == 1);
    assert!(session.take_install().is_none());
    assert_eq!(
        fs::read_dir(home.path().join("updates")).unwrap().count(),
        1
    );
    assert!(home.path().join("updates/release-list.json").is_file());
}
