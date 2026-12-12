//! COM objects retain a weak tree reference and an identity, never the app or
//! pointers into its paint buffers. The provider can outlive the actual HWND.
#![allow(non_upper_case_globals)]

mod abi;
mod patterns;

use crate::{
    tree::{contains, Key, Node, State, Tree},
    Role,
};
use abi::*;
use std::{
    ptr::null_mut,
    sync::{Arc, Weak},
};
use windows::Win32::{
    Foundation::{E_OUTOFMEMORY, HWND},
    System::{
        Com::SAFEARRAY,
        Ole::{SafeArrayCreateVector, SafeArrayDestroy, SafeArrayPutElement},
        Variant::{VARENUM, VARIANT, VT_I4},
    },
    UI::Accessibility::*,
};
use windows_core::{implement, ComObject, Error, Result, HRESULT};

fn uia_error(code: u32) -> Error {
    Error::from_hresult(HRESULT(code as i32))
}

fn unavailable() -> Error {
    uia_error(UIA_E_ELEMENTNOTAVAILABLE)
}

impl Role {
    fn control_type(self) -> UIA_CONTROLTYPE_ID {
        match self {
            Self::Button | Self::Switch(_) => UIA_ButtonControlTypeId,
            Self::Link => UIA_HyperlinkControlTypeId,
            Self::CheckBox(_) => UIA_CheckBoxControlTypeId,
            Self::Tab(_) => UIA_TabItemControlTypeId,
            Self::ListItem(_) => UIA_ListItemControlTypeId,
            Self::MenuItem => UIA_MenuItemControlTypeId,
            Self::Text => UIA_TextControlTypeId,
        }
    }

    pub(crate) fn invoke(self) -> bool {
        matches!(self, Self::Button | Self::Link | Self::MenuItem)
    }

    pub(crate) fn toggle(self) -> Option<ToggleState> {
        match self {
            Self::CheckBox(true) | Self::Switch(true) => Some(ToggleState_On),
            Self::CheckBox(false) | Self::Switch(false) => Some(ToggleState_Off),
            _ => None,
        }
    }

    pub(crate) fn selected(self) -> Option<bool> {
        match self {
            Self::Tab(on) | Self::ListItem(on) => Some(on),
            _ => None,
        }
    }
}

#[derive(Clone)]
struct Provider {
    tree: Weak<Tree>,
    key: Option<Key>,
    native: bool,
}

#[implement(Simple, Fragment, FragmentRoot, HwndOverride)]
pub(crate) struct Root(Provider);

#[implement(Simple, Fragment)]
pub(crate) struct Child(Provider);

impl Root {
    pub fn new(tree: Weak<Tree>) -> ComObject<Self> {
        ComObject::new(Self(Provider {
            tree,
            key: None,
            native: false,
        }))
    }
}

impl Child {
    pub fn new(tree: &Arc<Tree>, key: Key, native: bool) -> ComObject<Self> {
        ComObject::new(Self(Provider {
            tree: Arc::downgrade(tree),
            key: Some(key),
            native,
        }))
    }
}

trait View {
    fn provider(&self) -> &Provider;
}

impl View for Root_Impl {
    fn provider(&self) -> &Provider {
        &self.0
    }
}

impl View for Child_Impl {
    fn provider(&self) -> &Provider {
        &self.0
    }
}

impl Provider {
    /// No calls out to the host, UIA core or an app handler while holding
    /// this guard. All object casts inside the guard are to local providers.
    fn read<R>(&self, f: impl FnOnce(&Arc<Tree>, &State, Option<&Node>) -> Result<R>) -> Result<R> {
        let tree = self.tree.upgrade().ok_or_else(unavailable)?;
        let state = tree.state();
        if !state.active {
            return Err(unavailable());
        }
        let node = self
            .key
            .map(|k| state.get(k).ok_or_else(unavailable))
            .transpose()?;
        f(&tree, &state, node)
    }

    fn property(&self, id: UIA_PROPERTY_ID) -> Result<VARIANT> {
        self.read(|_, state, node| {
            // The override contributes navigation only. An EDIT's label,
            // password flag, value and text patterns come from Windows.
            if node.is_some_and(|n| n.host != 0) {
                return Ok(VARIANT::default());
            }
            let common = match id {
                UIA_FrameworkIdPropertyId => Some(VARIANT::from("Win32")),
                UIA_IsControlElementPropertyId | UIA_IsContentElementPropertyId => {
                    Some(true.into())
                }
                UIA_HasKeyboardFocusPropertyId => Some(
                    (state.window.focused
                        && state.window.visible
                        && state.window.enabled
                        && state.focused().map(|n| n.key) == self.key)
                        .into(),
                ),
                _ => None,
            };
            if let Some(value) = common {
                return Ok(value);
            }
            let Some(node) = node else {
                // The host HWND supplies its actual title, process, class,
                // enabled state, window pattern and non-client controls.
                return Ok(match id {
                    UIA_ControlTypePropertyId => UIA_WindowControlTypeId.0.into(),
                    UIA_AutomationIdPropertyId => "EasyDDL".into(),
                    UIA_IsSelectionPatternAvailablePropertyId => has_selection(state).into(),
                    _ => VARIANT::default(),
                });
            };
            let role = node.spec.role;
            Ok(match id {
                UIA_ControlTypePropertyId => role.control_type().0.into(),
                UIA_LocalizedControlTypePropertyId if matches!(role, Role::Switch(_)) => {
                    "开关".into()
                }
                UIA_NamePropertyId => node.spec.name.as_str().into(),
                UIA_AutomationIdPropertyId => format!("easyddl-{}", node.key.id).as_str().into(),
                UIA_ClassNamePropertyId => "EasyDDL.Control".into(),
                UIA_IsEnabledPropertyId => state.enabled(node).into(),
                UIA_IsKeyboardFocusablePropertyId => state.focusable(node).into(),
                UIA_IsOffscreenPropertyId => (state.bounds(node).width <= 0.).into(),
                UIA_IsPasswordPropertyId => false.into(),
                UIA_IsInvokePatternAvailablePropertyId => role.invoke().into(),
                UIA_IsTogglePatternAvailablePropertyId => role.toggle().is_some().into(),
                UIA_IsSelectionItemPatternAvailablePropertyId => role.selected().is_some().into(),
                UIA_ToggleToggleStatePropertyId => {
                    role.toggle().map(|v| v.0.into()).unwrap_or_default()
                }
                UIA_SelectionItemIsSelectedPropertyId => {
                    role.selected().map(Into::into).unwrap_or_default()
                }
                _ => VARIANT::default(),
            })
        })
    }

    fn navigate(
        &self,
        direction: NavigateDirection,
    ) -> Result<Option<IRawElementProviderFragment>> {
        self.read(|tree, state, node| {
            let target = match (node, direction) {
                (None, NavigateDirection_FirstChild) => state.nodes.first(),
                (None, NavigateDirection_LastChild) => state.nodes.last(),
                (Some(_), NavigateDirection_Parent) => return tree.root.cast().map(Some),
                (Some(node), NavigateDirection_NextSibling) => state
                    .position(node.key.id)
                    .and_then(|i| state.nodes.get(i + 1)),
                (Some(node), NavigateDirection_PreviousSibling) => state
                    .position(node.key.id)
                    .and_then(|i| i.checked_sub(1))
                    .and_then(|i| state.nodes.get(i)),
                _ => None,
            };
            target.map(|n| n.provider(tree).cast()).transpose()
        })
    }
}

fn has_selection(state: &State) -> bool {
    state.nodes.iter().any(|n| n.spec.role.selected().is_some())
}

impl<T: View> Simple_Impl for T {
    unsafe fn ProviderOptions(&self, out: *mut ProviderOptions) -> HRESULT {
        write(out, || {
            Ok(if self.provider().native {
                ProviderOptions_ServerSideProvider | ProviderOptions_OverrideProvider
            } else {
                ProviderOptions_ServerSideProvider
            })
        })
    }

    unsafe fn GetPatternProvider(&self, id: UIA_PATTERN_ID, out: Output) -> HRESULT {
        optional(out, || self.provider().pattern(id))
    }

    unsafe fn GetPropertyValue(&self, id: UIA_PROPERTY_ID, out: *mut VARIANT) -> HRESULT {
        write(out, || self.provider().property(id))
    }

    unsafe fn HostRawElementProvider(&self, out: Output) -> HRESULT {
        optional(out, || {
            let host = self.provider().read(|tree, _, node| {
                Ok(match node {
                    Some(n) if n.host != 0 => Some(n.host),
                    Some(_) => None,
                    None => Some(tree.hwnd),
                })
            })?;
            host.map(|hwnd| UiaHostProviderFromHwnd(HWND(hwnd as _)))
                .transpose()
        })
    }
}

impl<T: View> Fragment_Impl for T {
    unsafe fn Navigate(&self, direction: NavigateDirection, out: Output) -> HRESULT {
        optional(out, || self.provider().navigate(direction))
    }

    unsafe fn GetRuntimeId(&self, out: *mut *mut SAFEARRAY) -> HRESULT {
        write(out, || {
            let key = self
                .provider()
                .read(|_, _, node| Ok(node.filter(|n| n.host == 0).map(|n| n.key)))?;
            let Some(key) = key else {
                // Runtime IDs for HWNDs are supplied by their host windows.
                return Ok(null_mut());
            };
            let values = [
                UiaAppendRuntimeId as i32,
                key.id as i32,
                key.generation as i32,
                (key.generation >> 32) as i32,
            ];
            array(VT_I4, values.len(), |a, i| {
                SafeArrayPutElement(a, &(i as i32), std::ptr::from_ref(&values[i]).cast())
            })
        })
    }

    unsafe fn BoundingRectangle(&self, out: *mut UiaRect) -> HRESULT {
        write(out, || {
            self.provider().read(|_, state, node| {
                Ok(match node {
                    Some(n) => state.bounds(n),
                    None if state.window.visible => state.window.bounds,
                    None => UiaRect::default(),
                })
            })
        })
    }

    unsafe fn GetEmbeddedFragmentRoots(&self, out: *mut *mut SAFEARRAY) -> HRESULT {
        write(out, || self.provider().read(|_, _, _| Ok(null_mut())))
    }

    unsafe fn SetFocus(&self) -> HRESULT {
        self.provider().focus().into()
    }

    unsafe fn FragmentRoot(&self, out: Output) -> HRESULT {
        optional::<IRawElementProviderFragmentRoot>(out, || {
            self.provider()
                .read(|tree, _, _| tree.root.cast().map(Some))
        })
    }
}

impl FragmentRoot_Impl for Root_Impl {
    unsafe fn ElementProviderFromPoint(&self, x: f64, y: f64, out: Output) -> HRESULT {
        optional::<IRawElementProviderFragment>(out, || {
            self.provider().read(|tree, state, _| {
                if !state.window.visible || !contains(state.window.bounds, x, y) {
                    return Ok(None);
                }
                if let Some(node) = state.at(x, y) {
                    return node.provider(tree).cast().map(Some);
                }
                tree.root.cast().map(Some)
            })
        })
    }

    unsafe fn GetFocus(&self, out: Output) -> HRESULT {
        optional::<IRawElementProviderFragment>(out, || {
            self.provider().read(|tree, state, _| {
                if !state.window.focused || !state.window.enabled || !state.window.visible {
                    return Ok(None);
                }
                match state.focused() {
                    Some(node) => node.provider(tree).cast().map(Some),
                    None => tree.root.cast().map(Some),
                }
            })
        })
    }
}

impl HwndOverride_Impl for Root_Impl {
    unsafe fn GetOverrideProviderForHwnd(&self, hwnd: HWND, out: Output) -> HRESULT {
        optional::<IRawElementProviderSimple>(out, || {
            self.provider().read(|tree, state, _| {
                state
                    .nodes
                    .iter()
                    .find(|n| n.host != 0 && n.host == hwnd.0 as isize)
                    .map(|n| n.provider(tree).cast())
                    .transpose()
            })
        })
    }
}

/// Transfer ownership only after every SAFEARRAY element was copied.
fn array(
    vt: VARENUM,
    count: usize,
    put: impl Fn(*mut SAFEARRAY, usize) -> Result<()>,
) -> Result<*mut SAFEARRAY> {
    let count = i32::try_from(count).map_err(|_| Error::from_hresult(E_OUTOFMEMORY))?;
    let array = unsafe { SafeArrayCreateVector(vt, 0, count as u32) };
    if array.is_null() {
        return Err(Error::from_hresult(E_OUTOFMEMORY));
    }
    for i in 0..count as usize {
        if let Err(error) = put(array, i) {
            unsafe {
                let _ = SafeArrayDestroy(array);
            }
            return Err(error);
        }
    }
    Ok(array)
}
