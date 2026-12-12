//! Cooperate with the launching process without changing the line protocol.
//! A cancelled worker must leave the UI alone and unwind clipboard ownership.
use std::time::{Duration, Instant};
use windows::{
    core::{h, HSTRING},
    Win32::{
        Foundation::{
            CloseHandle, ERROR_BROKEN_PIPE, ERROR_NO_DATA, ERROR_PIPE_NOT_CONNECTED, HANDLE,
            WAIT_ABANDONED, WAIT_OBJECT_0, WAIT_TIMEOUT,
        },
        Storage::FileSystem::{GetFileType, WriteFile, FILE_TYPE_PIPE},
        System::{
            Console::{GetStdHandle, STD_OUTPUT_HANDLE},
            Pipes::{
                GetNamedPipeInfo, GetNamedPipeServerProcessId, NAMED_PIPE_MODE, PIPE_TYPE_MESSAGE,
            },
            Threading::{
                CreateEventW, CreateMutexW, GetCurrentProcessId, OpenEventW, OpenProcess,
                ReleaseMutex, SetEvent, WaitForSingleObject, EVENT_MODIFY_STATE,
                PROCESS_SYNCHRONIZE,
            },
        },
    },
};

use crate::protocol::{Mode, Scan, State};

struct Owned(HANDLE);
impl Drop for Owned {
    fn drop(&mut self) {
        // SAFETY: Owned is constructed only from successful Create/Open calls.
        unsafe {
            let _ = CloseHandle(self.0);
        }
    }
}

fn stop_name(pid: u32) -> HSTRING {
    HSTRING::from(format!(r"Local\EasyDDL.ChatHistory.Stop.{pid}"))
}

/// Signal an EasyDDL history child to stop, so clipboard restoration and hook
/// cleanup can finish before its supervisor considers forced termination.
/// Returns false if no event was open yet, or the child has already exited.
pub fn cancel_scan(pid: u32) -> bool {
    if pid == 0 {
        return false;
    }
    // SAFETY: Requests only signal permission for this child's named event.
    unsafe {
        let Ok(event) = OpenEventW(EVENT_MODIFY_STATE, false, &stop_name(pid)) else {
            return false;
        };
        let event = Owned(event);
        SetEvent(event.0).is_ok()
    }
}

pub(crate) struct Exclusive(Owned);

impl Exclusive {
    pub fn acquire() -> Scan<Self> {
        Self::named(h!("Local\\EasyDDL.ChatHistory.Desktop"))
    }

    fn named(name: &HSTRING) -> Scan<Self> {
        // SAFETY: A successful wait grants ownership to the current thread.
        unsafe {
            let mutex = Owned(CreateMutexW(None, false, name).map_err(|_| State::Busy)?);
            match WaitForSingleObject(mutex.0, 0) {
                WAIT_OBJECT_0 | WAIT_ABANDONED => Ok(Self(mutex)),
                _ => Err(State::Busy),
            }
        }
    }
}

impl Drop for Exclusive {
    fn drop(&mut self) {
        // SAFETY: This non-Send guard is dropped by its owning thread.
        unsafe {
            let _ = ReleaseMutex(self.0 .0);
        }
    }
}

struct OutputPipe {
    stdout: HANDLE, // Borrowed, never close the process's standard handle.
    owner: Option<Owned>,
    byte_stream: bool,
}

impl OutputPipe {
    fn detect() -> Option<Self> {
        // SAFETY: Only query the handle that the parent configured for stdout.
        unsafe {
            let stdout = GetStdHandle(STD_OUTPUT_HANDLE).ok()?;
            if GetFileType(stdout) != FILE_TYPE_PIPE {
                return None;
            }
            let mut flags = NAMED_PIPE_MODE::default();
            let byte_stream = GetNamedPipeInfo(stdout, Some(&mut flags), None, None, None).is_ok()
                && flags.0 & PIPE_TYPE_MESSAGE.0 == 0;
            let mut pid = 0;
            let owner = if GetNamedPipeServerProcessId(stdout, &mut pid).is_ok()
                && pid != 0
                && pid != GetCurrentProcessId()
            {
                OpenProcess(PROCESS_SYNCHRONIZE, false, pid).ok().map(Owned)
            } else {
                None
            };
            Some(Self {
                stdout,
                owner,
                byte_stream,
            })
        }
    }

    fn disconnected(&self) -> bool {
        // SAFETY: Metadata queries alone succeed even after a reader closes
        // its end. A zero-length write on a byte-stream pipe tests the live
        // connection without emitting bytes or extra protocol records. Never
        // issue it for a message pipe, where an empty message has meaning.
        unsafe {
            if self
                .owner
                .as_ref()
                .is_some_and(|p| WaitForSingleObject(p.0, 0) == WAIT_OBJECT_0)
            {
                return true;
            }
            let mut written = 0;
            self.byte_stream
                && WriteFile(self.stdout, Some(&[]), Some(&mut written), None).is_err_and(|err| {
                    [ERROR_BROKEN_PIPE, ERROR_NO_DATA, ERROR_PIPE_NOT_CONNECTED]
                        .iter()
                        .any(|code| err.code() == code.to_hresult())
                })
        }
    }
}

pub(crate) struct Cancellation {
    stop: Owned,
    deadline: Instant,
    output: Option<OutputPipe>,
}

impl Cancellation {
    pub fn new(mode: Mode) -> Scan<Self> {
        // SAFETY: A manual-reset event stays signalled for every subsequent
        // check, even while a UI Automation call is in progress.
        let stop = unsafe {
            Owned(
                CreateEventW(None, true, false, &stop_name(GetCurrentProcessId()))
                    .map_err(|_| State::Error)?,
            )
        };
        let seconds = if mode.automatic() { 295 } else { 1195 };
        Ok(Self {
            stop,
            deadline: Instant::now() + Duration::from_secs(seconds),
            output: OutputPipe::detect(),
        })
    }

    pub fn check(&self) -> Scan {
        self.wait(0)
    }

    pub fn wait(&self, milliseconds: u32) -> Scan {
        // SAFETY: The event is owned for the lifetime of self.
        if Instant::now() >= self.deadline
            || unsafe { WaitForSingleObject(self.stop.0, milliseconds) } != WAIT_TIMEOUT
            || self.output.as_ref().is_some_and(OutputPipe::disconnected)
            || Instant::now() >= self.deadline
        {
            return Err(State::Interrupted);
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn concurrent_fixture_readers_are_exclusive_until_the_owner_leaves() {
        let acquire = || {
            let name = HSTRING::from(format!(
                r"Local\EasyDDL.Test.Exclusive.{}",
                std::process::id()
            ));
            Exclusive::named(&name)
        };
        let guard = acquire().unwrap();
        let competing = std::thread::spawn(move || acquire().map(drop))
            .join()
            .unwrap();
        assert_eq!(competing, Err(State::Busy));
        drop(guard);
        assert_eq!(
            std::thread::spawn(move || acquire().map(drop))
                .join()
                .unwrap(),
            Ok(())
        );
    }

    #[test]
    fn disconnected_synthetic_output_pipe_stops_scanning() {
        use windows::Win32::System::Pipes::CreatePipe;
        let (mut read, mut write) = (HANDLE::default(), HANDLE::default());
        // SAFETY: Both ends of this test-only pipe are owned here.
        unsafe {
            CreatePipe(&mut read, &mut write, None, 0).unwrap();
        }
        let (read, write) = (Owned(read), Owned(write));
        let pipe = OutputPipe {
            stdout: write.0,
            owner: None,
            byte_stream: true,
        };
        assert!(!pipe.disconnected());
        drop(read);
        assert!(pipe.disconnected());
    }

    #[test]
    fn byte_pipe_probe_neither_forwards_an_empty_record_nor_signals_eof() {
        use std::{io::Read, os::windows::io::FromRawHandle};
        use windows::Win32::System::Pipes::CreatePipe;
        let (mut read, mut write) = (HANDLE::default(), HANDLE::default());
        // SAFETY: The new handles are owned by File and Owned respectively.
        unsafe {
            CreatePipe(&mut read, &mut write, None, 0).unwrap();
        }
        let mut read = unsafe { std::fs::File::from_raw_handle(read.0) };
        let write = Owned(write);
        let pipe = OutputPipe {
            stdout: write.0,
            owner: None,
            byte_stream: true,
        };
        let (ready, waiting) = std::sync::mpsc::channel();
        let reader = std::thread::spawn(move || {
            let mut buffer = [0; 64];
            ready.send(()).unwrap();
            let count = read.read(&mut buffer).unwrap();
            buffer[..count].to_vec()
        });
        waiting.recv().unwrap();
        for _ in 0..100 {
            assert!(!pipe.disconnected());
        }
        let line = b"QQ_STATE\tBUSY\r\n";
        let mut written = 0;
        unsafe {
            WriteFile(write.0, Some(line), Some(&mut written), None).unwrap();
        }
        drop(write);
        assert_eq!(reader.join().unwrap(), line);
    }

    #[test]
    fn synthetic_child_can_be_cancelled_without_stdin_or_real_clients() {
        assert!(!cancel_scan(0));
        let mut child = Cancellation::new(Mode::Manual).unwrap();
        child.output = None;
        assert_eq!(child.check(), Ok(()));
        assert!(cancel_scan(std::process::id()));
        assert_eq!(child.wait(1000), Err(State::Interrupted));
        assert_eq!(child.check(), Err(State::Interrupted));
        drop(child);
        assert!(!cancel_scan(std::process::id()));
        let mut expired = Cancellation::new(Mode::Auto).unwrap();
        expired.deadline = Instant::now();
        assert_eq!(expired.check(), Err(State::Interrupted));
    }
}
