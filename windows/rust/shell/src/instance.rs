use crate::{
    receiver,
    standby::{Lease, Request, MAX_MARKER, MAX_REQUEST},
    wide, Event, SavedView,
};
use std::{
    fs::{self, File, OpenOptions},
    io::{self, Read, Write},
    os::windows::{
        fs::{MetadataExt, OpenOptionsExt},
        io::AsRawHandle,
    },
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
    time::{Duration, Instant},
};
use windows_sys::Win32::{
    Foundation::ERROR_LOCK_VIOLATION, Storage::FileSystem::*, System::IO::OVERLAPPED,
};

const SIGNAL: &str = "activate.request";
const MARKER: &str = "standby.view";
const LEASE_TTL: Duration = Duration::from_secs(30);

/// FileChannel.tryLock() in both previous versions uses [0, Long.MAX_VALUE).
/// Holding this range on the original file also excludes an older executable
/// starting while a Rust writer is active. Deny delete sharing for the lifetime
/// of the lock so another launcher cannot replace its path under us.
struct Lock(File);

impl Lock {
    fn acquire(path: &Path) -> io::Result<(Option<Self>, String)> {
        let file = OpenOptions::new()
            .create(true)
            .truncate(false)
            .write(true)
            .share_mode(FILE_SHARE_READ | FILE_SHARE_WRITE)
            .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT)
            .open(path)?;
        if !regular(&file.metadata()?) {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "实例锁文件无效。",
            ));
        }
        let mut info = BY_HANDLE_FILE_INFORMATION::default();
        let identity = if unsafe { GetFileInformationByHandle(file.as_raw_handle(), &mut info) }
            != 0
            && (info.nFileIndexHigh != 0 || info.nFileIndexLow != 0)
        {
            format!(
                "EasyDDL.{:08x}.{:08x}{:08x}",
                info.dwVolumeSerialNumber, info.nFileIndexHigh, info.nFileIndexLow
            )
        } else {
            // Some remote filesystems have no stable file ID. Never include a
            // directory path in the hidden window title. The file signal works
            // independently of the foreground grant.
            String::new()
        };
        let locked = unsafe {
            LockFileEx(
                file.as_raw_handle(),
                LOCKFILE_EXCLUSIVE_LOCK | LOCKFILE_FAIL_IMMEDIATELY,
                0,
                u32::MAX,
                i32::MAX as u32,
                &mut OVERLAPPED::default(),
            )
        };
        if locked != 0 {
            return Ok((Some(Self(file)), identity));
        }
        let error = io::Error::last_os_error();
        if error.raw_os_error() == Some(ERROR_LOCK_VIOLATION as i32) {
            Ok((None, identity))
        } else {
            Err(error)
        }
    }
}

impl Drop for Lock {
    fn drop(&mut self) {
        unsafe {
            UnlockFileEx(
                self.0.as_raw_handle(),
                0,
                u32::MAX,
                i32::MAX as u32,
                &mut OVERLAPPED::default(),
            );
        }
    }
}

/// A process-local owner of the original EasyDDL lock. Drop only after the last
/// data write. Competing foreground launches signal the owner and return None.
#[must_use = "请在应用退出并完成保存后再释放实例锁"]
pub struct Instance {
    _lock: Lock,
    pub(crate) directory: PathBuf,
    pub(crate) identity: String,
    startup: Option<Request>,
    started: Option<Instant>,
    lease: Option<Lease>,
}

impl Instance {
    pub fn acquire(directory: &Path, args: &[String]) -> Result<Option<Self>, String> {
        fs::create_dir_all(directory).map_err(|e| format!("无法创建本机数据目录。{e}"))?;
        let directory =
            fs::canonicalize(directory).map_err(|e| format!("无法访问本机数据目录。{e}"))?;
        let (lock, identity) = Lock::acquire(&directory.join("instance.lock"))
            .map_err(|e| format!("无法锁定本机数据目录。{e}"))?;
        let startup = Request::from_args(args);
        let Some(lock) = lock else {
            if !matches!(args, [flag] if flag == "--background") {
                // A legacy resident may launch us while a background wake is
                // already loading. Forward the validated action, including a
                // background move/close. A login rerun never steals focus.
                let foreground = !startup.as_ref().is_some_and(Request::background);
                let receiver = receiver::existing(&identity, foreground);
                let payload = startup.map(|_| args.join(" "));
                let queued = signal(&directory, payload.as_deref()).is_ok();
                receiver::wake(receiver, queued, foreground);
            }
            return Ok(None);
        };
        Ok(Some(Self {
            _lock: lock,
            directory,
            identity,
            startup,
            started: None,
            lease: None,
        }))
    }

    /// Consume a Java standby handoff only after startup has succeeded.
    /// Removing the marker retires the old resident without starting a helper.
    /// A normal cold start has no explicit action.
    pub fn take_startup(&mut self) -> Result<Option<Event>, String> {
        if self.started.is_some() {
            return Ok(None);
        }
        let path = self.directory.join(MARKER);
        if ordinary_file(&path).map_err(marker_error)? {
            let text = read_limited(&path, MAX_MARKER).map_err(marker_error)?;
            fs::remove_file(path).map_err(marker_error)?;
            self.lease = text.as_deref().and_then(Lease::parse);
        }
        self.started = Some(Instant::now());
        Ok(self
            .startup
            .take()
            .and_then(|request| self.lease.as_ref()?.resolve(request)))
    }

    /// Available after take_startup. The one-time lease token stays private.
    pub fn saved_view(&self) -> Option<&SavedView> {
        self.lease.as_ref().map(|lease| &lease.view)
    }

    pub(crate) fn take_request(&self) -> io::Result<Option<Event>> {
        let path = self.directory.join(SIGNAL);
        if !ordinary_file(&path)? {
            return Ok(None);
        }
        // Claim before reading. A new click during processing gets its own
        // signal. Never replace an existing temporary path or follow a link.
        let claimed = match claim(&path) {
            Ok(temp) => temp,
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
            Err(e) => return Err(e),
        };
        let action = self
            .started
            .filter(|at| at.elapsed() < LEASE_TTL)
            .and(self.lease.as_ref())
            .and_then(|lease| {
                let text = read_limited(&claimed.0, MAX_REQUEST).ok()??;
                lease.resolve(Request::parse(&text)?)
            });
        Ok(Some(action.unwrap_or(Event::Activate)))
    }
}

fn marker_error(error: io::Error) -> String {
    format!("无法接管旧版 EasyDDL 的后台会话。{error}")
}

fn regular(metadata: &fs::Metadata) -> bool {
    metadata.is_file() && metadata.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT == 0
}

fn ordinary_file(path: &Path) -> io::Result<bool> {
    match fs::symlink_metadata(path) {
        Ok(metadata) => Ok(regular(&metadata)),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(e),
    }
}

fn read_limited(path: &Path, max: usize) -> io::Result<Option<String>> {
    let file = OpenOptions::new()
        .read(true)
        .custom_flags(FILE_FLAG_OPEN_REPARSE_POINT)
        .open(path)?;
    if !regular(&file.metadata()?) {
        return Ok(None);
    }
    let mut bytes = Vec::new();
    file.take(max as u64 + 1).read_to_end(&mut bytes)?;
    Ok(if bytes.len() <= max {
        String::from_utf8(bytes).ok()
    } else {
        None
    })
}

struct SignalFile(PathBuf);

impl Drop for SignalFile {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

fn temp_path(path: &Path) -> PathBuf {
    static NEXT: AtomicU64 = AtomicU64::new(0);
    path.with_file_name(format!(
        "activate-{}-{}.tmp",
        std::process::id(),
        NEXT.fetch_add(1, Ordering::Relaxed)
    ))
}

// MoveFileW atomically renames within the directory and never overwrites an
// existing path. Both paths are based on the canonicalized directory above.
fn move_new(source: &Path, target: &Path) -> io::Result<()> {
    if unsafe { MoveFileW(wide(source).as_ptr(), wide(target).as_ptr()) } == 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(())
    }
}

fn claim(path: &Path) -> io::Result<SignalFile> {
    for _ in 0..16 {
        let temp = temp_path(path);
        match move_new(path, &temp) {
            Ok(()) => return Ok(SignalFile(temp)),
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e),
        }
    }
    Err(io::ErrorKind::AlreadyExists.into())
}

fn signal(directory: &Path, payload: Option<&str>) -> io::Result<()> {
    let path = directory.join(SIGNAL);
    if let Some(payload) = payload {
        // As in the .173 resident, a typed action supersedes a queued generic
        // focus. Publish a complete file in a single same-directory rename.
        let temp = temp_path(&path);
        let mut file = File::create_new(&temp)?;
        let written = file.write_all(payload.as_bytes());
        drop(file);
        let result = written.and_then(|_| match move_new(&temp, &path) {
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists && ordinary_file(&path)? => {
                fs::rename(&temp, &path)
            }
            other => other,
        });
        if result.is_err() {
            let _ = fs::remove_file(temp);
        }
        return result;
    }
    match File::create_new(&path).map(drop) {
        Err(e) if e.kind() == io::ErrorKind::AlreadyExists && ordinary_file(&path)? => Ok(()),
        other => other,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{background_requested, fixture::*};

    #[test]
    fn launch_before_frame_coalesces_and_release_keeps_pending_click() {
        desktop(|| {
            let dir = Temp::new();
            let data = &dir.0;
            let lock = data.join("instance.lock");
            let owner = Instance::acquire(data, &[]).unwrap().unwrap();
            assert!(!owner.identity.is_empty());
            assert!(fs::rename(&lock, data.join("replace")).is_err());
            assert!(Instance::acquire(data, &["--background".into()])
                .unwrap()
                .is_none());
            assert_eq!(owner.take_request().unwrap(), None);
            for _ in 0..4 {
                assert!(Instance::acquire(data, &[]).unwrap().is_none());
            }
            assert_eq!(owner.take_request().unwrap(), Some(Event::Activate));
            assert_eq!(owner.take_request().unwrap(), None);
            assert!(Instance::acquire(data, &[]).unwrap().is_none());
            drop(owner);
            let next = Instance::acquire(data, &[]).unwrap().unwrap();
            assert_eq!(next.take_request().unwrap(), Some(Event::Activate));
            assert_eq!(fs::read_dir(data).unwrap().count(), 1);
            assert!(lock.is_file());
        });
    }

    #[test]
    fn legacy_actions_are_bound_to_one_owner_and_a_short_lived_token() {
        desktop(|| {
            let dir = Temp::new();
            let data = &dir.0;
            let view = data.join(MARKER);
            fs::write(&view, marker()).unwrap();
            let args = ["--resident-answer".into(), TOKEN.into(), "2".into()];
            let mut owner = Instance::acquire(data, &args).unwrap().unwrap();
            assert!(view.exists());
            let move_args = [
                "--resident-move".into(),
                TOKEN.into(),
                "-1040".into(),
                "88".into(),
            ];
            assert!(background_requested(&move_args));
            assert!(Instance::acquire(data, &[]).unwrap().is_none());
            assert!(Instance::acquire(data, &move_args).unwrap().is_none());
            assert!(view.exists());
            assert_eq!(
                owner.take_startup().unwrap(),
                Some(Event::Answer {
                    id: 9,
                    evidence_key: "c".repeat(64)
                })
            );
            assert!(!view.exists());
            assert_eq!(owner.take_startup().unwrap(), None);
            let saved = owner.saved_view().unwrap();
            assert_eq!(saved.bounds, (-1250, 80, 1040, 750));
            assert!(saved.maximized && saved.opened_from_axis && saved.show_originals);
            assert_eq!(saved.list, (0, 16));
            assert_eq!(saved.selected_item, Some((7, "a".repeat(64))));
            assert_eq!(
                owner.take_request().unwrap(),
                Some(Event::MoveCard { x: -1040, y: 88 })
            );
            let request = data.join(SIGNAL);
            fs::write(&request, format!("--resident-row {TOKEN} 0")).unwrap();
            assert_eq!(
                owner.take_request().unwrap(),
                Some(Event::Open {
                    id: 15,
                    evidence_key: "b".repeat(64)
                })
            );
            fs::write(&request, format!("--resident-close {TOKEN}")).unwrap();
            assert_eq!(owner.take_request().unwrap(), Some(Event::CloseCard));
            for invalid in [
                format!("--resident-close {}", "a".repeat(32)),
                format!("--resident-move {TOKEN} -1000001 3"),
                format!("--resident-answer {TOKEN} 3"),
                format!("--resident-answer {TOKEN} 00"),
                format!("--resident-row {TOKEN} 1\n"),
                format!("--resident-close {TOKEN} extra"),
                "x".repeat(10_000),
            ] {
                fs::write(&request, invalid).unwrap();
                assert_eq!(owner.take_request().unwrap(), Some(Event::Activate));
            }
            owner.started = Some(Instant::now() - LEASE_TTL);
            fs::write(&request, format!("--resident-close {TOKEN}")).unwrap();
            assert_eq!(owner.take_request().unwrap(), Some(Event::Activate));
            drop(owner);
            let mut successor = Instance::acquire(data, &args).unwrap().unwrap();
            assert_eq!(successor.take_startup().unwrap(), None);
            assert!(successor.saved_view().is_none());
        });
    }

    #[test]
    fn takeover_rejects_malformed_and_oversized_legacy_views() {
        let dir = Temp::new();
        let args = ["--resident-close".into(), TOKEN.into()];
        assert!(background_requested(&args));
        assert!(!background_requested(&[
            "--resident-close".into(),
            "wrong".into()
        ]));
        let marker = marker();
        for invalid in [
            marker.replace(TOKEN, &TOKEN.to_uppercase()),
            marker.replace("2024-02-29", "2025-02-29"),
            marker.replace("1040 750", "200 500"),
            marker.replace("2024-03-01", "2024-13-01"),
            marker.replace("15 ", "0 "),
            marker.replace("1 1\n", "1 3\n"),
            marker.replace(&"c".repeat(64), &"c".repeat(63)),
            format!("{marker}9 {}\n", "d".repeat(64)),
            "x".repeat(MAX_MARKER + 1),
            format!("{TOKEN}\n2024-02-29\n"),
        ] {
            fs::write(dir.0.join(MARKER), invalid).unwrap();
            let mut owner = Instance::acquire(&dir.0, &args).unwrap().unwrap();
            assert_eq!(owner.take_startup().unwrap(), None);
            assert!(owner.saved_view().is_none());
            assert!(!dir.0.join(MARKER).exists());
        }
    }

    #[test]
    fn lock_contention_never_writes_through_existing_request() {
        desktop(|| {
            let dir = Temp::new();
            let data = &dir.0;
            let sentinel = data.join("keep");
            fs::write(&sentinel, "unchanged").unwrap();
            fs::hard_link(&sentinel, data.join(SIGNAL)).unwrap();
            let owner = Instance::acquire(data, &[]).unwrap().unwrap();
            assert!(Instance::acquire(data, &[]).unwrap().is_none());
            assert_eq!(owner.take_request().unwrap(), Some(Event::Activate));
            assert_eq!(fs::read_to_string(sentinel).unwrap(), "unchanged");
        });
    }
}
