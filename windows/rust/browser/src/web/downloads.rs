//! A controlled download may outlive navigation. Keep it owned by the page
//! until the terminal event or shutdown, and enforce both the advertised size
//! and every observed byte count, even for chunked transfers.
use super::{guarded, string, Page};
use crate::{Browser, Download, DownloadAction, Event};
use std::{os::windows::ffi::OsStrExt, path::Path, rc::Rc};
use webview2_com::{
    BytesReceivedChangedEventHandler, DownloadStartingEventHandler,
    Microsoft::Web::WebView2::Win32::*, StateChangedEventHandler,
};
use windows::core::{Interface, Result as ComResult, PCWSTR};

pub(super) fn install(view: &Browser, page: &Page) -> ComResult<()> {
    let weak = Rc::downgrade(&view.0);
    let mut token = 0;
    unsafe {
        page.web.cast::<ICoreWebView2_4>()?.add_DownloadStarting(
            &DownloadStartingEventHandler::create(Box::new(move |_, args| {
                if let Some(args) = args {
                    let allowed = guarded(&weak, |view| decide(&view, &args));
                    if !allowed {
                        args.SetCancel(true)?;
                        args.SetHandled(true)?;
                    }
                }
                Ok(())
            })),
            &mut token,
        )
    }
}

fn decide(view: &Browser, args: &ICoreWebView2DownloadStartingEventArgs) -> bool {
    let Some(handler) = view.handler() else {
        return false;
    };
    if view.0.secondary {
        return false;
    }
    let Ok(transfer) = (unsafe { args.DownloadOperation() }) else {
        return false;
    };
    let Ok(url) = (unsafe { string(|out| transfer.Uri(out)) }) else {
        return false;
    };
    let mut total = -1;
    if unsafe { transfer.TotalBytesToReceive(&mut total) }.is_err() {
        return false;
    }
    match handler.download(view.clone(), Download { url, total }) {
        DownloadAction::Cancel => false,
        DownloadAction::Default => {
            view.visible() && !view.0.host.options.locked && !view.0.host.options.read_only
        }
        DownloadAction::Save { path, limit } => {
            let Ok(page) = view.page() else {
                return false;
            };
            if page.transfer.borrow().is_some() {
                return false;
            }
            if !valid_destination(&path, total, limit)
                || start(view, args, &transfer, &path, limit).is_err()
            {
                view.event(Event::Downloaded {
                    success: false,
                    bytes: 0,
                });
                return false;
            }
            page.transfer.replace(Some(transfer.clone()));
            observe(view, &transfer, limit);
            true
        }
    }
}

fn valid_destination(path: &Path, total: i64, limit: u64) -> bool {
    path.is_absolute()
        && path.file_name().is_some()
        && !path.as_os_str().as_encoded_bytes().contains(&0)
        && limit > 0
        && (total == -1 || (total >= 0 && total as u64 <= limit))
}

fn start(
    view: &Browser,
    args: &ICoreWebView2DownloadStartingEventArgs,
    transfer: &ICoreWebView2DownloadOperation,
    path: &Path,
    limit: u64,
) -> ComResult<()> {
    let mut token = 0;
    unsafe {
        args.SetHandled(true)?;
        // WebView2 accepts mixed separators at SetResultFilePath, then fails
        // the final move with FILE_FAILED. Normalize without losing UTF-16.
        let destination: Vec<u16> = path
            .as_os_str()
            .encode_wide()
            .map(|ch| if ch == b'/' as u16 { b'\\' as u16 } else { ch })
            .chain([0])
            .collect();
        args.SetResultFilePath(PCWSTR(destination.as_ptr()))?;
        let owner = Rc::downgrade(&view.0);
        transfer.add_BytesReceivedChanged(
            &BytesReceivedChangedEventHandler::create(Box::new(move |sender, _| {
                if let Some(transfer) = sender {
                    guarded(&owner, |view| observe(&view, &transfer, limit));
                }
                Ok(())
            })),
            &mut token,
        )?;
        let owner = Rc::downgrade(&view.0);
        transfer.add_StateChanged(
            &StateChangedEventHandler::create(Box::new(move |sender, _| {
                if let Some(transfer) = sender {
                    guarded(&owner, |view| observe(&view, &transfer, limit));
                }
                Ok(())
            })),
            &mut token,
        )
    }
}

fn observe(view: &Browser, transfer: &ICoreWebView2DownloadOperation, limit: u64) {
    let Ok(page) = view.page() else {
        return;
    };
    if page.transfer.borrow().as_ref() != Some(transfer) {
        return;
    }
    let mut state = COREWEBVIEW2_DOWNLOAD_STATE_IN_PROGRESS;
    let mut bytes = 0;
    let valid =
        unsafe { transfer.BytesReceived(&mut bytes).is_ok() && transfer.State(&mut state).is_ok() }
            && bytes >= 0
            && bytes as u64 <= limit;
    if valid && state == COREWEBVIEW2_DOWNLOAD_STATE_IN_PROGRESS {
        return;
    }
    // Unlink before cancellation, as cancellation may signal state again.
    page.transfer.take();
    if !valid {
        unsafe {
            let _ = transfer.Cancel();
        }
    }
    view.event(Event::Downloaded {
        success: valid && bytes > 0 && state == COREWEBVIEW2_DOWNLOAD_STATE_COMPLETED,
        bytes: bytes.max(0) as u64,
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn initial_limit_also_covers_unknown_length() {
        let file = Path::new(r"D:\fixture\media.bin");
        assert!(valid_destination(file, -1, 100));
        assert!(valid_destination(file, 100, 100));
        assert!(!valid_destination(file, 101, 100));
        assert!(!valid_destination(file, -2, 100));
        assert!(!valid_destination(Path::new("relative"), 40, 100));
        assert!(!valid_destination(file, 0, 0));
    }
}
