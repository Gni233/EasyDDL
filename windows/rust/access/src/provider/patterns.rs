use super::*;
use crate::{window::wake, Event};
use windows::Win32::System::Variant::VT_UNKNOWN;
use windows_core::{IUnknown, Interface, BOOL};

// Each pattern object supports only its own pattern. In particular a toggle or
// a selection item must not claim Invoke as a second route to the same action.
#[implement(IInvokeProvider)]
struct Invoke(Provider);

#[implement(IToggleProvider)]
struct Toggle(Provider);

#[implement(ISelectionItemProvider)]
struct Item(Provider);

#[implement(ISelectionProvider)]
struct Selection(Provider);

enum Request {
    Focus,
    Invoke,
    Select,
    Add,
    Remove,
}

impl Provider {
    pub(super) fn pattern(&self, id: UIA_PATTERN_ID) -> Result<Option<IUnknown>> {
        self.read(|_, state, node| {
            Ok(match (node.map(|node| node.spec.role), id) {
                (Some(role), UIA_InvokePatternId) if role.invoke() => {
                    Some(IInvokeProvider::from(Invoke(self.clone())).into())
                }
                (Some(role), UIA_TogglePatternId) if role.toggle().is_some() => {
                    Some(IToggleProvider::from(Toggle(self.clone())).into())
                }
                (Some(role), UIA_SelectionItemPatternId) if role.selected().is_some() => {
                    Some(ISelectionItemProvider::from(Item(self.clone())).into())
                }
                (None, UIA_SelectionPatternId) if has_selection(state) => {
                    Some(ISelectionProvider::from(Selection(self.clone())).into())
                }
                _ => None,
            })
        })
    }

    pub(super) fn focus(&self) -> Result<()> {
        self.request(Request::Focus)
    }

    fn request(&self, request: Request) -> Result<()> {
        let tree = self.tree.upgrade().ok_or_else(unavailable)?;
        let mut state = tree.state();
        if !state.active || !state.window.visible {
            return Err(unavailable());
        }
        if !state.window.enabled {
            return Err(uia_error(UIA_E_ELEMENTNOTENABLED));
        }
        let Some(key) = self.key else {
            // UIA already focused the fragment's host HWND.
            return Ok(());
        };
        let node = state.get(key).ok_or_else(unavailable)?;
        if node.host != 0 {
            // UIA delegates keyboard focus to the native HWND.
            return Ok(());
        }
        if !state.enabled(node) {
            return Err(uia_error(UIA_E_ELEMENTNOTENABLED));
        }
        if node.spec.role == Role::Text {
            return Err(uia_error(UIA_E_INVALIDOPERATION));
        }
        if !state.focusable(node) {
            return Err(unavailable());
        }
        let event = match request {
            Request::Focus => Event::Focus(key.id),
            Request::Invoke => Event::Invoke(key.id),
            Request::Select | Request::Add | Request::Remove => {
                let role = node.spec.role;
                let selected = role.selected().ok_or_else(unavailable)?;
                if matches!(request, Request::Remove) {
                    return if selected {
                        Err(uia_error(UIA_E_INVALIDOPERATION))
                    } else {
                        Ok(())
                    };
                }
                if selected {
                    return Ok(());
                }
                // Add cannot replace another selected member of the same choice.
                if matches!(request, Request::Add)
                    && state.nodes.iter().any(|other| {
                        other.spec.role.control_type() == role.control_type()
                            && other.spec.role.selected() == Some(true)
                    })
                {
                    return Err(uia_error(UIA_E_INVALIDOPERATION));
                }
                Event::Invoke(key.id)
            }
        };
        // Bounded FIFO. WM_NULL contains no action or pointer and cannot be
        // forged into a request. Posting is asynchronous and never invokes a
        // window procedure. The UI thread takes the same lock before draining.
        if state.pending.len() >= 128 || (state.pending.is_empty() && !wake(tree.hwnd)) {
            return Err(uia_error(UIA_E_TIMEOUT));
        }
        state.pending.push_back((key, event));
        Ok(())
    }

    fn role(&self) -> Result<Role> {
        self.read(|_, _, node| node.map(|n| n.spec.role).ok_or_else(unavailable))
    }
}

impl IInvokeProvider_Impl for Invoke_Impl {
    fn Invoke(&self) -> Result<()> {
        self.0.request(Request::Invoke)
    }
}

impl IToggleProvider_Impl for Toggle_Impl {
    fn Toggle(&self) -> Result<()> {
        self.0.request(Request::Invoke)
    }

    fn ToggleState(&self) -> Result<ToggleState> {
        self.0.role()?.toggle().ok_or_else(unavailable)
    }
}

impl ISelectionItemProvider_Impl for Item_Impl {
    fn Select(&self) -> Result<()> {
        self.0.request(Request::Select)
    }

    fn AddToSelection(&self) -> Result<()> {
        self.0.request(Request::Add)
    }

    fn RemoveFromSelection(&self) -> Result<()> {
        self.0.request(Request::Remove)
    }

    fn IsSelected(&self) -> Result<BOOL> {
        self.0
            .role()?
            .selected()
            .map(BOOL::from)
            .ok_or_else(unavailable)
    }

    fn SelectionContainer(&self) -> Result<IRawElementProviderSimple> {
        self.0.read(|tree, _, _| tree.root.cast())
    }
}

impl ISelectionProvider_Impl for Selection_Impl {
    fn GetSelection(&self) -> Result<*mut SAFEARRAY> {
        let selected = self.0.read(|tree, state, _| {
            state
                .nodes
                .iter()
                .filter(|node| node.spec.role.selected() == Some(true))
                .map(|node| node.provider(tree).cast::<IRawElementProviderSimple>())
                .collect::<Result<Vec<_>>>()
        })?;
        array(VT_UNKNOWN, selected.len(), |array, i| unsafe {
            // VT_UNKNOWN takes the interface itself. SafeArrayPutElement retains it.
            SafeArrayPutElement(array, &(i as i32), selected[i].as_raw())
        })
    }

    fn CanSelectMultiple(&self) -> Result<BOOL> {
        self.0.read(|_, state, _| {
            let tabs = state
                .nodes
                .iter()
                .any(|n| matches!(n.spec.role, Role::Tab(_)));
            let list = state
                .nodes
                .iter()
                .any(|n| matches!(n.spec.role, Role::ListItem(_)));
            Ok((tabs && list).into())
        })
    }

    fn IsSelectionRequired(&self) -> Result<BOOL> {
        self.0.read(|_, state, _| {
            Ok(state
                .nodes
                .iter()
                .any(|n| matches!(n.spec.role, Role::Tab(_)))
                .into())
        })
    }
}
