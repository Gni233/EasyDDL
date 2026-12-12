//! All data below is synthetic. The only tests which create windows or use a
//! UIA client run on a private, non-input desktop and query their own HWND.
mod desktop;

use super::*;
use crate::tree::{Tree, Window};
use std::{ptr::null_mut, sync::Arc};
use windows::Win32::{
    Foundation::{E_POINTER, S_OK},
    System::{
        Ole::{SafeArrayDestroy, SafeArrayGetElement, SafeArrayGetUBound, SafeArrayGetVartype},
        Variant::{VT_I4, VT_UNKNOWN},
    },
    UI::Accessibility::*,
};
use windows_core::{Interface, BSTR};

fn items() -> Vec<Element> {
    [
        (5, "添加事项", Role::Button),
        (17, "查看来源", Role::Link),
        (22, "启用提醒", Role::CheckBox(false)),
        (8, "深色模式", Role::Switch(true)),
        (90, "近期", Role::Tab(true)),
        (73, "全部", Role::Tab(false)),
        (42, "练习 甲", Role::ListItem(false)),
        (4, "操作", Role::MenuItem),
        (31, "共三项", Role::Text),
    ]
    .into_iter()
    .enumerate()
    .map(|(i, (id, name, role))| Element {
        id,
        name: name.into(),
        role,
        disabled: id == 17,
        rect: (
            12. + (i % 3) as f32 * 100.,
            16. + (i / 3) as f32 * 48.,
            80.,
            32.,
        ),
    })
    .collect()
}

fn tree(spec: &[Element]) -> Arc<Tree> {
    let tree = Tree::new(
        0,
        Window {
            bounds: UiaRect {
                left: -420.,
                top: 10.,
                width: 510.,
                height: 330.,
            },
            enabled: true,
            visible: true,
            focused: true,
        },
    );
    tree.state().sync(1.5, spec, Some(5));
    tree
}

fn child(tree: &Arc<Tree>, i: usize) -> IRawElementProviderSimple {
    tree.state().nodes[i].provider(tree).cast().unwrap()
}

fn property_bool(child: &IRawElementProviderSimple, id: UIA_PROPERTY_ID) -> bool {
    bool::try_from(&unsafe { child.GetPropertyValue(id).unwrap() }).unwrap()
}

fn label(child: &IRawElementProviderSimple) -> String {
    BSTR::try_from(&unsafe { child.GetPropertyValue(UIA_NamePropertyId).unwrap() })
        .unwrap()
        .to_string()
}

fn runtime_id(child: &IRawElementProviderFragment) -> Vec<i32> {
    unsafe {
        let array = child.GetRuntimeId().unwrap();
        assert!(!array.is_null());
        assert_eq!(SafeArrayGetVartype(array).unwrap(), VT_I4);
        let values = (0..=SafeArrayGetUBound(array, 1).unwrap())
            .map(|i| {
                let mut value = 0i32;
                SafeArrayGetElement(array, &i, std::ptr::from_mut(&mut value).cast()).unwrap();
                value
            })
            .collect();
        SafeArrayDestroy(array).unwrap();
        values
    }
}

#[test]
fn logical_tab_sequence_host_identity_and_nullable_com_outputs() {
    let items = items();
    let tree = tree(&items);
    let root = tree.root.cast::<IRawElementProviderFragment>().unwrap();
    let simple = tree.root.cast::<IRawElementProviderSimple>().unwrap();
    let lookup = tree.root.cast::<IRawElementProviderFragmentRoot>().unwrap();
    unsafe {
        assert_eq!(
            simple.ProviderOptions().unwrap(),
            ProviderOptions_ServerSideProvider
        );
        assert!(root.GetRuntimeId().unwrap().is_null());
        assert!(root.GetEmbeddedFragmentRoots().unwrap().is_null());
        assert_eq!(root.FragmentRoot().unwrap(), lookup);
        let mut current = root.Navigate(NavigateDirection_FirstChild).unwrap();
        for (i, item) in items.iter().enumerate() {
            let control = current.cast::<IRawElementProviderSimple>().unwrap();
            assert_eq!(control, child(&tree, i));
            assert_eq!(label(&control), item.name);
            assert_eq!(current.FragmentRoot().unwrap(), lookup);
            assert_eq!(current.Navigate(NavigateDirection_Parent).unwrap(), root);
            assert_eq!(
                property_bool(&control, UIA_IsEnabledPropertyId),
                !item.disabled
            );
            assert_eq!(
                property_bool(&control, UIA_IsKeyboardFocusablePropertyId),
                !item.disabled && item.role != Role::Text
            );
            assert_eq!(
                property_bool(&control, UIA_HasKeyboardFocusPropertyId),
                i == 0
            );
            assert_eq!(
                runtime_id(&current)[..2],
                [UiaAppendRuntimeId as i32, item.id as i32]
            );
            if i + 1 < items.len() {
                let next = current.Navigate(NavigateDirection_NextSibling).unwrap();
                assert_eq!(
                    next.Navigate(NavigateDirection_PreviousSibling).unwrap(),
                    current
                );
                current = next;
            }
        }
        assert_eq!(root.Navigate(NavigateDirection_LastChild).unwrap(), current);
        let text = current.cast::<IRawElementProviderSimple>().unwrap();
        assert!(text
            .GetPropertyValue(UIA_PROPERTY_ID(-1))
            .unwrap()
            .is_empty());
        assert_eq!(
            current.SetFocus().unwrap_err().code().0 as u32,
            UIA_E_INVALIDOPERATION
        );

        // Poison out pointers. S_OK without initializing them is not valid COM.
        let mut out = current.as_raw();
        assert_eq!(
            (current.vtable().Navigate)(current.as_raw(), NavigateDirection_NextSibling, &mut out),
            S_OK
        );
        assert!(out.is_null());
        out = current.as_raw();
        assert_eq!(
            (text.vtable().HostRawElementProvider)(text.as_raw(), &mut out),
            S_OK
        );
        assert!(out.is_null());
        out = current.as_raw();
        assert_eq!(
            (text.vtable().GetPatternProvider)(text.as_raw(), UIA_InvokePatternId, &mut out),
            S_OK
        );
        assert!(out.is_null());
        assert_eq!(
            (current.vtable().GetRuntimeId)(current.as_raw(), null_mut()),
            E_POINTER
        );
        assert_eq!(
            (text.vtable().GetPropertyValue)(text.as_raw(), UIA_NamePropertyId, null_mut()),
            E_POINTER
        );
    }
}

#[test]
fn physical_dpi_clip_hit_test_and_focus() {
    let mut items = items();
    items[0].rect = (-5., 4., 45., 10.);
    items[1].rect = (32., 4., 30., 20.);
    items[2].rect = (320., 200., 120., 50.);
    items[3].rect = (360., 10., 40., 20.);
    // Decorative text is drawn last inside an action.
    items[8].rect = (0., 4., 45., 10.);
    let tree = tree(&items);
    let root = tree.root.cast::<IRawElementProviderFragmentRoot>().unwrap();
    let first = child(&tree, 0)
        .cast::<IRawElementProviderFragment>()
        .unwrap();
    unsafe {
        assert_eq!(
            first.BoundingRectangle().unwrap(),
            UiaRect {
                left: -420.,
                top: 16.,
                width: 60.,
                height: 15.
            }
        );
        assert_eq!(
            child(&tree, 2)
                .cast::<IRawElementProviderFragment>()
                .unwrap()
                .BoundingRectangle()
                .unwrap(),
            UiaRect {
                left: 60.,
                top: 310.,
                width: 30.,
                height: 30.
            }
        );
        assert!(property_bool(&child(&tree, 3), UIA_IsOffscreenPropertyId));
        assert_eq!(root.ElementProviderFromPoint(-420., 16.).unwrap(), first);
        assert_eq!(
            root.ElementProviderFromPoint(-370., 18.)
                .unwrap()
                .cast::<IRawElementProviderSimple>()
                .unwrap(),
            child(&tree, 1)
        );
        assert_eq!(
            root.ElementProviderFromPoint(-365., 18.)
                .unwrap()
                .cast::<IRawElementProviderSimple>()
                .unwrap(),
            child(&tree, 1)
        );
        assert_eq!(
            root.ElementProviderFromPoint(-420., 31.)
                .unwrap()
                .cast::<IRawElementProviderFragmentRoot>()
                .unwrap(),
            root
        );
        let mut out = root.as_raw();
        assert_eq!(
            (root.vtable().ElementProviderFromPoint)(root.as_raw(), 90., 16., &mut out),
            S_OK
        );
        assert!(out.is_null());
        assert_eq!(root.GetFocus().unwrap(), first);

        let mut window = tree.state().window;
        window.focused = false;
        tree.state().set_window(window);
        out = root.as_raw();
        assert_eq!((root.vtable().GetFocus)(root.as_raw(), &mut out), S_OK);
        assert!(out.is_null());
        assert!(!property_bool(
            &child(&tree, 0),
            UIA_HasKeyboardFocusPropertyId
        ));
        window.visible = false;
        tree.state().set_window(window);
        assert_eq!(first.BoundingRectangle().unwrap(), UiaRect::default());
        assert_eq!(
            first.SetFocus().unwrap_err().code().0 as u32,
            UIA_E_ELEMENTNOTAVAILABLE
        );
    }
}

#[test]
fn redraw_reorder_remove_reuse_and_detach() {
    let mut items = items();
    let tree = tree(&items);
    let old = child(&tree, 0);
    let first = old.cast::<IRawElementProviderFragment>().unwrap();
    let id = runtime_id(&first);
    unsafe {
        let invocation = old
            .GetPatternProvider(UIA_InvokePatternId)
            .unwrap()
            .cast::<IInvokeProvider>()
            .unwrap();
        items.swap(0, 1);
        items[1].name = "新建".into();
        items[1].rect.0 = 40.;
        tree.state().sync(1.25, &items, Some(5));
        assert_eq!(old, child(&tree, 1));
        assert_eq!(label(&old), "新建");
        assert_eq!(runtime_id(&first), id);
        assert_eq!(first.BoundingRectangle().unwrap().left, -370.);
        assert_eq!(
            first
                .Navigate(NavigateDirection_PreviousSibling)
                .unwrap()
                .cast::<IRawElementProviderSimple>()
                .unwrap(),
            child(&tree, 0)
        );
        items[1].disabled = true;
        tree.state().sync(1.25, &items, Some(5));
        assert_eq!(
            invocation.Invoke().unwrap_err().code().0 as u32,
            UIA_E_ELEMENTNOTENABLED
        );
        assert_eq!(
            first.SetFocus().unwrap_err().code().0 as u32,
            UIA_E_ELEMENTNOTENABLED
        );
        tree.state().sync(1., &[], None);
        tree.state().sync(1., &items, None);
        assert_eq!(
            invocation.Invoke().unwrap_err().code().0 as u32,
            UIA_E_ELEMENTNOTAVAILABLE
        );
        let new = child(&tree, 1);
        assert_ne!(new, old);
        assert_ne!(runtime_id(&new.cast().unwrap()), id);
        items[1].role = Role::Switch(false);
        tree.state().sync(1., &items, None);
        assert!(new.GetPropertyValue(UIA_NamePropertyId).is_err());
        let live = child(&tree, 1);
        drop(tree);
        assert_eq!(
            live.GetPropertyValue(UIA_NamePropertyId)
                .err()
                .unwrap()
                .code()
                .0 as u32,
            UIA_E_ELEMENTNOTAVAILABLE
        );
    }
}

#[test]
fn invalid_items_and_duplicate_ids_are_not_tab_stops() {
    let mut spec = items();
    spec[1].id = spec[0].id;
    spec[2].name = "   ".into();
    spec[3].rect.0 = f32::NAN;
    spec[4].rect.1 = f32::INFINITY;
    spec[5].rect.2 = -1.;
    spec[6].rect.3 = 0.;
    let tree = tree(&spec);
    tree.state().sync(f32::NAN, &spec, None);
    assert_eq!(tree.state().nodes.len(), 3);
    assert_eq!(label(&child(&tree, 0)), "添加事项");
    assert_eq!(label(&child(&tree, 1)), "操作");
}

#[test]
fn toggle_selection_and_checked_state_stay_live() {
    let mut spec = items();
    let tree = tree(&spec);
    unsafe {
        let root = tree.root.cast::<IRawElementProviderSimple>().unwrap();
        let selection = root
            .GetPatternProvider(UIA_SelectionPatternId)
            .unwrap()
            .cast::<ISelectionProvider>()
            .unwrap();
        let selected = selection.GetSelection().unwrap();
        assert_eq!(SafeArrayGetVartype(selected).unwrap(), VT_UNKNOWN);
        assert_eq!(SafeArrayGetUBound(selected, 1).unwrap(), 0);
        let mut item: Option<IRawElementProviderSimple> = None;
        SafeArrayGetElement(selected, &0, std::ptr::from_mut(&mut item).cast()).unwrap();
        SafeArrayDestroy(selected).unwrap();
        assert_eq!(item.unwrap(), child(&tree, 4));
        let first = child(&tree, 4)
            .GetPatternProvider(UIA_SelectionItemPatternId)
            .unwrap()
            .cast::<ISelectionItemProvider>()
            .unwrap();
        let next = child(&tree, 5)
            .GetPatternProvider(UIA_SelectionItemPatternId)
            .unwrap()
            .cast::<ISelectionItemProvider>()
            .unwrap();
        assert!(first.IsSelected().unwrap().as_bool());
        assert!(!next.IsSelected().unwrap().as_bool());
        assert_eq!(first.SelectionContainer().unwrap(), root);
        assert!(first.Select().is_ok());
        assert_eq!(
            next.AddToSelection().unwrap_err().code().0 as u32,
            UIA_E_INVALIDOPERATION
        );
        assert_eq!(
            first.RemoveFromSelection().unwrap_err().code().0 as u32,
            UIA_E_INVALIDOPERATION
        );
        let toggle = child(&tree, 2)
            .GetPatternProvider(UIA_TogglePatternId)
            .unwrap()
            .cast::<IToggleProvider>()
            .unwrap();
        assert_eq!(toggle.ToggleState().unwrap(), ToggleState_Off);
        spec[2].role = Role::CheckBox(true);
        spec[4].role = Role::Tab(false);
        spec[5].role = Role::Tab(true);
        tree.state().sync(1., &spec, None);
        assert_eq!(toggle.ToggleState().unwrap(), ToggleState_On);
        assert!(!first.IsSelected().unwrap().as_bool());
        assert!(next.IsSelected().unwrap().as_bool());
    }
}
