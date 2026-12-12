use std::{
    os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle},
    ptr::{null, null_mut},
    sync::Arc,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use windows::{
    core::{Error, RuntimeType},
    UI::Notifications::{
        KnownNotificationBindings,
        Management::{
            UserNotificationListener, UserNotificationListenerAccessStatus as Permission,
        },
        NotificationKinds, UserNotification,
    },
};
use windows_future::{AsyncOperationCompletedHandler, IAsyncOperation};
use windows_sys::Win32::{
    Foundation::{
        GetLastError, ERROR_INVALID_PARAMETER, HANDLE, WAIT_FAILED, WAIT_OBJECT_0, WAIT_TIMEOUT,
    },
    System::Threading::{
        CreateEventW, OpenProcess, SetEvent, WaitForSingleObject, INFINITE, PROCESS_SYNCHRONIZE,
    },
    UI::WindowsAndMessaging::{
        DispatchMessageW, MsgWaitForMultipleObjectsEx, PeekMessageW, TranslateMessage, MSG,
        MWMO_INPUTAVAILABLE, PM_NOREMOVE, PM_REMOVE, QS_ALLINPUT, WM_QUIT,
    },
};

use super::{consent::Consent, Access, Failure, Listener, Result, Scope, Toast};

impl From<Error> for Failure {
    fn from(value: Error) -> Self {
        // Keep the old diagnostic format without emitting OS text, identifiers
        // or notification contents into error lines.
        let code = value.code().0 as u32;
        let kind = match code {
            0x80070005 => "UnauthorizedAccessException",
            0x80070057 => "ArgumentException",
            0x80004003 => "NullReferenceException",
            0x80004001 => "NotImplementedException",
            0x8007000E => "OutOfMemoryException",
            0x80000013 => "ObjectDisposedException",
            0x8000000E => "InvalidOperationException",
            0x800704C7 => "OperationCanceledException",
            _ => "COMException",
        };
        Self::System(kind, code)
    }
}

fn open_parent(pid: i32) -> Result<OwnedHandle> {
    const NO_PROCESS: Failure = Failure::System("ArgumentException", 0x80070057);
    if pid <= 0 {
        return Err(NO_PROCESS);
    }
    // Keeping a process handle also prevents confusing a reused PID with the
    // original caller. No memory or process-modification rights are requested.
    let handle = unsafe { OpenProcess(PROCESS_SYNCHRONIZE, 0, pid as u32) };
    if handle.is_null() {
        let code = unsafe { GetLastError() };
        return Err(if code == ERROR_INVALID_PARAMETER {
            NO_PROCESS
        } else {
            Failure::System("Win32Exception", 0x80004005)
        });
    }
    Ok(unsafe { OwnedHandle::from_raw_handle(handle) })
}

/// Pump the STA while awaiting either WinRT completion or the parent process.
/// A closed permission window or a quitting message ends this bridge session.
fn wait(
    handles: &[HANDLE],
    timeout: Option<Duration>,
    consent: Option<&Consent>,
) -> Result<Option<usize>> {
    let start = Instant::now();
    let count = handles.len() as u32;
    loop {
        if consent.is_some_and(|window| !window.open()) {
            return Err(Failure::Cancelled);
        }
        let remaining = match timeout {
            None => INFINITE,
            Some(limit) => limit.saturating_sub(start.elapsed()).as_millis() as u32,
        };
        let result = unsafe {
            MsgWaitForMultipleObjectsEx(
                count,
                handles.as_ptr(),
                remaining,
                QS_ALLINPUT,
                MWMO_INPUTAVAILABLE,
            )
        };
        match result {
            WAIT_FAILED => return Err(Error::from_thread().into()),
            WAIT_TIMEOUT => return Ok(None),
            value if value < WAIT_OBJECT_0 + count => {
                return Ok(Some((value - WAIT_OBJECT_0) as usize))
            }
            _ => {}
        }
        // Bound each batch so a busy queue cannot starve the process handle.
        for _ in 0..64 {
            let mut message = MSG::default();
            if unsafe { PeekMessageW(&mut message, null_mut(), 0, 0, PM_REMOVE) } == 0 {
                break;
            }
            if message.message == WM_QUIT {
                return Err(Failure::Cancelled);
            }
            unsafe {
                TranslateMessage(&message);
                DispatchMessageW(&message);
            }
        }
    }
}

fn complete<T: RuntimeType + 'static>(
    operation: IAsyncOperation<T>,
    parent: Option<&OwnedHandle>,
    consent: Option<&Consent>,
) -> Result<T> {
    let ready = unsafe { CreateEventW(null(), 1, 0, null()) };
    if ready.is_null() {
        return Err(Error::from_thread().into());
    }
    // A cancellation can race a completion callback. The event stays alive
    // until both the waiting thread and the WinRT delegate have released it.
    let event = Arc::new(unsafe { OwnedHandle::from_raw_handle(ready) });
    let signal = Arc::clone(&event);
    operation.SetCompleted(&AsyncOperationCompletedHandler::new(move |_, _| {
        unsafe { SetEvent(signal.as_raw_handle()) };
        Ok(())
    }))?;
    let mut handles = [ready, ready];
    let count = if let Some(parent) = parent {
        handles[0] = parent.as_raw_handle();
        2
    } else {
        1
    };
    match wait(&handles[..count], None, consent) {
        Ok(Some(index)) if index == count - 1 => Ok(operation.GetResults()?),
        stopped => {
            let _ = operation.Cancel();
            stopped?;
            Err(Failure::Cancelled)
        }
    }
}

pub(super) struct Native {
    listener: windows::core::Result<UserNotificationListener>,
    parent: Option<OwnedHandle>,
    // Drop after the listener and its COM references.
    _apartment: crate::Apartment,
}

impl Native {
    pub(super) fn connect(pid: Option<i32>) -> Result<Option<Self>> {
        if !crate::has_package() {
            return Ok(None);
        }
        let parent = pid.map(open_parent).transpose()?;
        let apartment = crate::Apartment::start()?;
        // Establish a UI message queue before the first listener activation.
        unsafe { PeekMessageW(&mut MSG::default(), null_mut(), 0, 0, PM_NOREMOVE) };
        // Like the old form's Shown handler, report listener activation
        // errors through the receive path. Parent lookup still fails startup.
        let listener = UserNotificationListener::Current();
        Ok(Some(Self {
            listener,
            parent,
            _apartment: apartment,
        }))
    }

    fn listener(&self) -> Result<&UserNotificationListener> {
        self.listener.as_ref().map_err(|error| error.clone().into())
    }
}

impl From<Permission> for Access {
    fn from(permission: Permission) -> Self {
        match permission {
            Permission::Allowed => Self::Allowed,
            Permission::Denied => Self::Denied,
            _ => Self::Unspecified,
        }
    }
}

impl Listener for Native {
    fn access(&mut self) -> Result<Access> {
        Ok(self.listener()?.GetAccessStatus()?.into())
    }

    fn request_access(&mut self) -> Result<Access> {
        let consent = Consent::show()?;
        let request = self.listener()?.RequestAccessAsync()?;
        Ok(complete(request, self.parent.as_ref(), Some(&consent))?.into())
    }

    fn now_millis(&self) -> i64 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_millis() as i64
    }

    fn read(&mut self, scope: &Scope) -> Result<Vec<Toast>> {
        let operation = self
            .listener()?
            .GetNotificationsAsync(NotificationKinds::Toast)?;
        let notifications = complete(operation, self.parent.as_ref(), None)?;
        let mut rows = Vec::new();
        for index in 0..notifications.Size()? {
            let item = notifications.GetAt(index)?;
            if let Some(row) = read_toast(&item, scope)? {
                rows.push(row);
            }
        }
        Ok(rows)
    }

    fn parent_exited(&mut self, wait_ms: u32) -> Result<bool> {
        let Some(parent) = &self.parent else {
            return Ok(true);
        };
        let handle = parent.as_raw_handle();
        if wait_ms == 0 {
            return match unsafe { WaitForSingleObject(handle, 0) } {
                WAIT_OBJECT_0 => Ok(true),
                WAIT_TIMEOUT => Ok(false),
                _ => Err(Error::from_thread().into()),
            };
        }
        Ok(wait(&[handle], Some(Duration::from_millis(wait_ms.into())), None)?.is_some())
    }
}

fn read_toast(item: &UserNotification, scope: &Scope) -> Result<Option<Toast>> {
    // A removed app can leave an unresolvable entry in the notification
    // center. Skip that entry. Only read text for confirmed source identities.
    let Ok(info) = item.AppInfo() else {
        return Ok(None);
    };
    let Ok(id) = info.AppUserModelId() else {
        return Ok(None);
    };
    let app_id = id.to_string_lossy();
    if !scope.accepts_id(&app_id) {
        return Ok(None);
    }
    let Ok(name) = info.DisplayInfo().and_then(|info| info.DisplayName()) else {
        return Ok(None);
    };
    let display = name.to_string_lossy();
    let Some(source) = scope.source(&app_id, &display) else {
        return Ok(None);
    };
    let visual = item.Notification()?.Visual()?;
    let binding = match visual.GetBinding(&KnownNotificationBindings::ToastGeneric()?) {
        Ok(binding) => binding,
        // A null WinRT reference is projected by windows-rs as Error::empty().
        Err(error) if error.code().0 == 0 => return Ok(None),
        Err(error) => return Err(error.into()),
    };
    let elements = binding.GetTextElements()?;
    let mut text = Vec::new();
    for index in 0..elements.Size()? {
        text.push(elements.GetAt(index)?.Text()?.to_string_lossy());
    }
    Ok(Toast::new(
        source,
        app_id,
        display,
        item.Id()?,
        item.CreationTime()?.UniversalTime,
        text,
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn synthetic_winrt_completions_and_failed_operation_are_pumped_without_ui() {
        let _apartment = crate::Apartment::start().unwrap();
        assert_eq!(
            complete(IAsyncOperation::ready(Ok(123i32)), None, None).unwrap(),
            123
        );
        assert_eq!(
            complete(IAsyncOperation::spawn(|| Ok(456i32)), None, None).unwrap(),
            456
        );
        let error = Error::from_hresult(windows::core::HRESULT(0x80070005u32 as i32));
        assert!(matches!(
            complete(IAsyncOperation::<i32>::ready(Err(error)), None, None),
            Err(Failure::System("UnauthorizedAccessException", 0x80070005))
        ));
    }

    #[test]
    fn a_signalled_synthetic_parent_stops_a_pending_session() {
        let _apartment = crate::Apartment::start().unwrap();
        let event = unsafe { CreateEventW(null(), 1, 1, null()) };
        assert!(!event.is_null());
        let parent = unsafe { OwnedHandle::from_raw_handle(event) };
        let value = complete(IAsyncOperation::ready(Ok(123i32)), Some(&parent), None);
        assert!(matches!(value, Err(Failure::Cancelled)));
    }
}
