//! These UIA interfaces have *nullable* COM outputs. The generated
//! windows-rs 0.62 implementation traits require a non-null interface on
//! success. Returning Error::empty() would report S_OK but leave the caller's
//! uninitialized output untouched. Keep the SDK vtable signatures and always
//! write the output, including a null pointer for a missing sibling/pattern.
#![allow(non_snake_case)]

use std::ffi::c_void;
use windows::Win32::{
    Foundation::{E_POINTER, HWND, S_OK},
    System::{Com::SAFEARRAY, Variant::VARIANT},
    UI::Accessibility::*,
};
use windows_core::{interface, IUnknown, IUnknown_Vtbl, Interface, Result, HRESULT};

pub(super) type Output = *mut *mut c_void;

#[interface("d6dd68d1-86fd-4332-8666-9abedea2d24c")]
pub(super) unsafe trait Simple: IUnknown {
    fn ProviderOptions(&self, out: *mut ProviderOptions) -> HRESULT;
    fn GetPatternProvider(&self, id: UIA_PATTERN_ID, out: Output) -> HRESULT;
    fn GetPropertyValue(&self, id: UIA_PROPERTY_ID, out: *mut VARIANT) -> HRESULT;
    fn HostRawElementProvider(&self, out: Output) -> HRESULT;
}

#[interface("f7063da8-8359-439c-9297-bbc5299a7d87")]
pub(super) unsafe trait Fragment: IUnknown {
    fn Navigate(&self, direction: NavigateDirection, out: Output) -> HRESULT;
    fn GetRuntimeId(&self, out: *mut *mut SAFEARRAY) -> HRESULT;
    fn BoundingRectangle(&self, out: *mut UiaRect) -> HRESULT;
    fn GetEmbeddedFragmentRoots(&self, out: *mut *mut SAFEARRAY) -> HRESULT;
    fn SetFocus(&self) -> HRESULT;
    fn FragmentRoot(&self, out: Output) -> HRESULT;
}

#[interface("620ce2a5-ab8f-40a9-86cb-de3c75599b58")]
pub(super) unsafe trait FragmentRoot: IUnknown {
    fn ElementProviderFromPoint(&self, x: f64, y: f64, out: Output) -> HRESULT;
    fn GetFocus(&self, out: Output) -> HRESULT;
}

#[interface("1d5df27c-8947-4425-b8d9-79787bb460b8")]
pub(super) unsafe trait HwndOverride: IUnknown {
    fn GetOverrideProviderForHwnd(&self, hwnd: HWND, out: Output) -> HRESULT;
}

// COM out parameters point at uninitialized caller-owned storage. Never drop
// its prior contents. Check the pointer before allocating SAFEARRAYs.
pub(super) unsafe fn write<T: Default>(out: *mut T, build: impl FnOnce() -> Result<T>) -> HRESULT {
    if out.is_null() {
        return E_POINTER;
    }
    match build() {
        Ok(value) => {
            out.write(value);
            S_OK
        }
        Err(error) => {
            out.write(T::default());
            error.code()
        }
    }
}

pub(super) unsafe fn optional<I: Interface>(
    out: Output,
    build: impl FnOnce() -> Result<Option<I>>,
) -> HRESULT {
    write(out, || {
        Ok(build()?.map_or(std::ptr::null_mut(), Interface::into_raw))
    })
}

#[cfg(test)]
#[test]
fn bindings_match_windows_sdk() {
    macro_rules! check {
        ($our:ty, $sdk:ty) => {
            assert_eq!(<$our>::IID, <$sdk>::IID);
            assert_eq!(
                std::mem::size_of::<<$our as Interface>::Vtable>(),
                std::mem::size_of::<<$sdk as Interface>::Vtable>()
            );
        };
    }
    check!(Simple, IRawElementProviderSimple);
    check!(Fragment, IRawElementProviderFragment);
    check!(FragmentRoot, IRawElementProviderFragmentRoot);
    check!(HwndOverride, IRawElementProviderHwndOverride);
}
