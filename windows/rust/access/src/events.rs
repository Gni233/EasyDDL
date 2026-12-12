//! Coalesce paint and HWND changes until the end of dispatch. Never call UIA
//! while the tree is locked, from a paint callback or during a SendMessage.
use crate::{
    tree::{Key, State, Tree},
    Role,
};
use std::{collections::HashMap, mem::take, ptr::null_mut, sync::Arc};
use windows::Win32::{System::Variant::VARIANT, UI::Accessibility::*};
use windows_sys::Win32::UI::WindowsAndMessaging::{InSendMessageEx, ISMEX_REPLIED, ISMEX_SEND};

struct Record {
    key: Key,
    position: usize,
    name: String,
    role: Role,
    bounds: UiaRect,
    enabled: bool,
    focusable: bool,
}

#[derive(Default)]
pub(crate) struct Events {
    previous: HashMap<u32, Record>,
    focus: Option<Key>,
    detached: bool,
}

enum Change {
    Structure,
    Layout,
    Event(IRawElementProviderSimple, UIA_EVENT_ID),
    Property(IRawElementProviderSimple, UIA_PROPERTY_ID, VARIANT, VARIANT),
}

fn in_send() -> bool {
    unsafe { InSendMessageEx(std::ptr::null()) & (ISMEX_SEND | ISMEX_REPLIED) == ISMEX_SEND }
}

fn listening() -> bool {
    unsafe { UiaClientsAreListening().as_bool() }
}

impl Events {
    pub fn flush(&mut self, tree: &Arc<Tree>) {
        let (dirty, exposed, closing, retired) = {
            let mut state = tree.state();
            if self.detached
                || (state.active && !state.dirty && state.retired.is_empty())
                || in_send()
            {
                return;
            }
            (
                take(&mut state.dirty),
                state.exposed,
                !state.active,
                take(&mut state.retired),
            )
        };

        for child in retired {
            if let Ok(provider) = child.cast::<IRawElementProviderSimple>() {
                unsafe {
                    let _ = UiaDisconnectProvider(&provider);
                }
            }
        }
        if closing {
            self.detached = true;
            self.previous.clear();
            if let Ok(root) = tree.root.cast::<IRawElementProviderSimple>() {
                unsafe {
                    let _ = UiaDisconnectProvider(&root);
                }
            }
            return;
        }
        if !dirty {
            return;
        }
        let emit = listening();
        if !exposed && !emit {
            return;
        }
        let changes = self.capture(tree, &tree.state(), emit);
        if changes.is_empty() {
            return;
        }
        let Ok(root) = tree.root.cast::<IRawElementProviderSimple>() else {
            return;
        };
        for change in changes {
            unsafe {
                let _ = match change {
                    Change::Structure => UiaRaiseStructureChangedEvent(
                        &root,
                        StructureChangeType_ChildrenInvalidated,
                        null_mut(),
                        0,
                    ),
                    Change::Layout => UiaRaiseAutomationEvent(&root, UIA_LayoutInvalidatedEventId),
                    Change::Event(provider, id) => UiaRaiseAutomationEvent(&provider, id),
                    Change::Property(provider, id, old, new) => {
                        UiaRaiseAutomationPropertyChangedEvent(&provider, id, &old, &new)
                    }
                };
            }
        }
    }

    pub fn invoked(&self, tree: &Arc<Tree>, id: u32) {
        if self.detached || in_send() || !listening() {
            return;
        }
        let provider = {
            let state = tree.state();
            state
                .position(id)
                .and_then(|i| state.nodes.get(i))
                .filter(|node| node.spec.role.invoke() && state.focusable(node))
                .and_then(|node| node.provider(tree).cast::<IRawElementProviderSimple>().ok())
        };
        if let Some(provider) = provider {
            unsafe {
                let _ = UiaRaiseAutomationEvent(&provider, UIA_Invoke_InvokedEventId);
            }
        }
    }

    /// Capture the old and new property values on one consistent snapshot.
    /// Only allocate providers for actual notifications, even with a listener.
    fn capture(&mut self, tree: &Arc<Tree>, state: &State, emit: bool) -> Vec<Change> {
        let mut changes = Vec::new();
        let mut structure = state.nodes.len() != self.previous.len();
        let mut layout = false;
        let focused = state.focused();
        let current = focused.map(|n| n.key);
        self.previous.retain(|_, old| state.get(old.key).is_some());

        for (position, node) in state.nodes.iter().enumerate() {
            let key = node.key;
            let name = &node.spec.name;
            let role = node.spec.role;
            let enabled = state.enabled(node);
            let focusable = state.focusable(node);
            let bounds = state.bounds(node);
            let Some(old) = self.previous.get_mut(&key.id) else {
                structure = true;
                self.previous.insert(
                    key.id,
                    Record {
                        key,
                        position,
                        name: name.clone(),
                        role,
                        enabled,
                        focusable,
                        bounds,
                    },
                );
                continue;
            };
            structure |= old.position != position;
            layout |= old.bounds != bounds;
            if node.host != 0 {
                // A repositioned HWND supplies its own property notifications.
                old.position = position;
                old.bounds = bounds;
                continue;
            }
            let provider = || node.provider(tree).cast::<IRawElementProviderSimple>();
            let mut property = |id, before, after| {
                if let Ok(p) = provider() {
                    changes.push(Change::Property(p, id, before, after));
                }
            };
            if old.name != *name {
                if emit {
                    property(
                        UIA_NamePropertyId,
                        old.name.as_str().into(),
                        name.as_str().into(),
                    );
                }
                old.name.clone_from(name);
            }
            if emit && old.enabled != enabled {
                property(UIA_IsEnabledPropertyId, old.enabled.into(), enabled.into());
            }
            if emit && old.focusable != focusable {
                property(
                    UIA_IsKeyboardFocusablePropertyId,
                    old.focusable.into(),
                    focusable.into(),
                );
            }
            if emit && (self.focus == Some(key)) != (current == Some(key)) {
                property(
                    UIA_HasKeyboardFocusPropertyId,
                    (self.focus == Some(key)).into(),
                    (current == Some(key)).into(),
                );
            }
            let offscreen = bounds.width <= 0.;
            if emit && (old.bounds.width <= 0.) != offscreen {
                property(
                    UIA_IsOffscreenPropertyId,
                    (!offscreen).into(),
                    offscreen.into(),
                );
            }
            if emit && old.role != role {
                if let (Some(prev), Some(next)) = (old.role.toggle(), role.toggle()) {
                    property(
                        UIA_ToggleToggleStatePropertyId,
                        prev.0.into(),
                        next.0.into(),
                    );
                }
                if let (Some(prev), Some(next)) = (old.role.selected(), role.selected()) {
                    property(
                        UIA_SelectionItemIsSelectedPropertyId,
                        prev.into(),
                        next.into(),
                    );
                    if let Ok(p) = provider() {
                        changes.push(Change::Event(
                            p,
                            if next {
                                UIA_SelectionItem_ElementSelectedEventId
                            } else {
                                UIA_SelectionItem_ElementRemovedFromSelectionEventId
                            },
                        ));
                    }
                }
            }
            old.position = position;
            old.enabled = enabled;
            old.focusable = focusable;
            old.bounds = bounds;
            old.role = role;
        }

        if emit && structure {
            changes.insert(0, Change::Structure);
        } else if emit && layout {
            changes.push(Change::Layout);
        }
        // Property subscribers and focus-event subscribers are independent.
        // Native EDIT focus events come from the respective HWND.
        if emit
            && self.focus != current
            && state.window.focused
            && state.window.enabled
            && state.window.visible
        {
            let target = match focused {
                Some(n) => n.provider(tree).cast(),
                None => tree.root.cast(),
            };
            if let Ok(p) = target {
                changes.push(Change::Event(p, UIA_AutomationFocusChangedEventId));
            }
        }
        self.focus = current;
        changes
    }
}
