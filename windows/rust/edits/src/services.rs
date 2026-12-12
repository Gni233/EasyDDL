//! The UI may already be an STA. Balance our own OLE initialization only.
//! The system accessibility proxy still handles value, role, selection and
//! password protection. Annotation supplies the label painted by the parent.

use windows::Win32::{
    Foundation::HWND,
    System::{
        Com::{CoCreateInstance, CLSCTX_INPROC_SERVER},
        Ole::{OleInitialize, OleUninitialize},
    },
    UI::Accessibility::{
        CLSID_AccPropServices, IAccPropServices, PROPID_ACC_DESCRIPTION, PROPID_ACC_NAME,
    },
};
use windows_core::PCWSTR;
use windows_sys::Win32::{
    Foundation::HWND as RawWindow,
    UI::WindowsAndMessaging::{CHILDID_SELF, OBJID_CLIENT},
};

pub(super) struct Services {
    pub(super) initialized: bool,
    labels: Option<IAccPropServices>,
}

impl Services {
    pub(super) fn new(attached: bool) -> Self {
        let initialized = attached && unsafe { OleInitialize(None).is_ok() };
        let labels = if initialized {
            unsafe { CoCreateInstance(&CLSID_AccPropServices, None, CLSCTX_INPROC_SERVER).ok() }
        } else {
            None
        };
        Self {
            initialized,
            labels,
        }
    }

    pub(super) fn annotate(&self, hwnd: RawWindow, label: &str, hint: &str) {
        let Some(labels) = self.labels.as_ref() else {
            return;
        };
        let name = if label.is_empty() { hint } else { label };
        let description = if name == hint { "" } else { hint };
        for (id, text) in [
            (PROPID_ACC_NAME, name),
            (PROPID_ACC_DESCRIPTION, description),
        ] {
            unsafe {
                if text.is_empty() {
                    let _ =
                        labels.ClearHwndProps(HWND(hwnd), OBJID_CLIENT as u32, CHILDID_SELF, &[id]);
                } else {
                    let wide = super::native::native_text(text, false);
                    let _ = labels.SetHwndPropStr(
                        HWND(hwnd),
                        OBJID_CLIENT as u32,
                        CHILDID_SELF,
                        id,
                        PCWSTR(wide.as_ptr()),
                    );
                }
            }
        }
    }
}

impl Drop for Services {
    fn drop(&mut self) {
        self.labels.take();
        if self.initialized {
            unsafe {
                OleUninitialize();
            }
        }
    }
}
