use super::*;
use std::{
    ptr::null,
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};
use windows::Win32::System::Variant::VARIANT;
use windows::Win32::{Foundation::HWND as ComHwnd, System::Com::*};
use windows_core::{implement, Ref};
use windows_sys::{
    core::w,
    Win32::{
        System::{
            LibraryLoader::GetModuleHandleW, StationsAndDesktops::*, Threading::GetCurrentThreadId,
        },
        UI::{HiDpi::*, Input::KeyboardAndMouse::*, WindowsAndMessaging::*},
    },
};

struct Apartment;
impl Drop for Apartment {
    fn drop(&mut self) {
        unsafe {
            CoUninitialize();
        }
    }
}

fn enter_private_desktop(handle: usize, model: COINIT) -> Apartment {
    let private = handle as HDESK;
    unsafe {
        assert_ne!(SetThreadDesktop(private), 0);
        assert_eq!(GetThreadDesktop(GetCurrentThreadId()), private);
        let mut input = 1i32;
        assert_ne!(
            GetUserObjectInformationW(
                private,
                UOI_IO,
                std::ptr::from_mut(&mut input).cast(),
                4,
                null_mut()
            ),
            0
        );
        assert_eq!(input, 0, "fixture must not be an input desktop");
        SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
        CoInitializeEx(None, model).ok().unwrap();
        Apartment
    }
}

#[test]
fn private_desktop_uia_client_native_edit_and_queued_actions() {
    let name: Vec<u16> = format!("EasyDDL-Access-{}", std::process::id())
        .encode_utf16()
        .chain([0])
        .collect();
    let flags = DESKTOP_CREATEWINDOW
        | DESKTOP_CREATEMENU
        | DESKTOP_READOBJECTS
        | DESKTOP_WRITEOBJECTS
        | DESKTOP_ENUMERATE;
    let desk = unsafe { CreateDesktopW(name.as_ptr(), null(), null(), 0, flags, null()) };
    assert!(!desk.is_null(), "{}", std::io::Error::last_os_error());
    let handle = desk as usize;
    let result = thread::spawn(move || {
        let _com = enter_private_desktop(handle, COINIT_APARTMENTTHREADED);
        unsafe {
            fixture(handle);
        }
    })
    .join();
    assert_ne!(unsafe { CloseDesktop(desk) }, 0);
    if let Err(error) = result {
        std::panic::resume_unwind(error);
    }
}

unsafe fn fixture(desktop: usize) {
    let instance = GetModuleHandleW(null());
    let class = w!("EasyDDL.Accessibility.Fixture");
    assert_ne!(
        RegisterClassW(&WNDCLASSW {
            lpfnWndProc: Some(DefWindowProcW),
            hInstance: instance,
            lpszClassName: class,
            ..Default::default()
        }),
        0
    );
    let hwnd = CreateWindowExW(
        0,
        class,
        w!("无障碍测试"),
        WS_POPUP | WS_CLIPCHILDREN | WS_VISIBLE,
        80,
        70,
        540,
        360,
        null_mut(),
        null_mut(),
        instance,
        null(),
    );
    assert!(!hwnd.is_null());
    // STARTF_USESHOWWINDOW can suppress WS_VISIBLE in service-hosted tests.
    if IsWindowVisible(hwnd) == 0 {
        ShowWindow(hwnd, SW_SHOW);
    }
    assert_ne!(IsWindowVisible(hwnd), 0);
    SetActiveWindow(hwnd);
    assert_eq!(GetActiveWindow(), hwnd);
    let raw = hwnd as isize;
    assert!(Access::new(0).is_err());
    let mut access = Access::new(raw).unwrap();
    assert!(Access::new(raw).is_err());
    let edit = CreateWindowExW(
        0,
        w!("EDIT"),
        w!("合成测试"),
        WS_CHILD | WS_VISIBLE | WS_TABSTOP,
        20,
        240,
        250,
        32,
        hwnd,
        911 as _,
        instance,
        null(),
    );
    assert!(!edit.is_null());
    assert_ne!(IsWindowVisible(edit), 0);
    let mut spec = items();
    let tabs = [
        (5, 0),
        (22, 0),
        (8, 0),
        (911, edit as isize),
        (90, 0),
        (73, 0),
        (42, 0),
        (4, 0),
    ];
    access.sync_with_fields(1.5, &spec, Some(5), tabs);
    SetFocus(hwnd);
    assert_eq!(GetFocus(), hwnd);
    let first = child(&access.tree, 0);
    let focus = first.cast::<IRawElementProviderFragment>().unwrap();
    assert!(property_bool(&first, UIA_HasKeyboardFocusPropertyId));
    SetFocus(edit);
    assert_eq!(GetFocus(), edit);
    assert!(!property_bool(&first, UIA_HasKeyboardFocusPropertyId));
    SetFocus(hwnd);
    assert_eq!(
        focus.BoundingRectangle().unwrap(),
        UiaRect {
            left: 98.,
            top: 94.,
            width: 120.,
            height: 48.
        }
    );

    // Cross the real UIA core and WM_GETOBJECT boundary on an MTA client.
    // Its only starting point is this fixture's own synthetic window.
    // Some Windows service sessions acknowledge SetFocus on *every* stock EDIT
    // but never transfer the keyboard focus. Keep an unmodified control for
    // comparison on this same private desktop. No process-wide focus hooks.
    let reference = CreateWindowExW(
        0,
        w!("STATIC"),
        null(),
        WS_POPUP | WS_VISIBLE | WS_CLIPCHILDREN,
        640,
        70,
        300,
        70,
        null_mut(),
        null_mut(),
        instance,
        null(),
    );
    let plain = CreateWindowExW(
        0,
        w!("EDIT"),
        w!("对照"),
        WS_CHILD | WS_VISIBLE | WS_TABSTOP,
        20,
        10,
        250,
        32,
        reference,
        912 as _,
        instance,
        null(),
    );
    assert!(!reference.is_null() && !plain.is_null());
    assert_ne!(IsWindowVisible(plain), 0);
    SetActiveWindow(hwnd);
    SetFocus(hwnd);
    assert_eq!(GetFocus(), hwnd);
    let plain_handle = plain as isize;
    let (tx, native_focus) = mpsc::sync_channel(1);
    let (compare, reference_focus) = mpsc::sync_channel(1);
    let (request, transfer) = mpsc::channel();
    let client = thread::spawn(move || {
        let _com = enter_private_desktop(desktop, COINIT_MULTITHREADED);
        assert!(Access::new(raw).is_err());
        exercise_client(raw, native_focus, plain_handle, reference_focus, request);
    });
    let deadline = Instant::now() + Duration::from_secs(20);
    let mut events = vec![];
    let mut current = Some(5);
    let mut drain = |access: &mut Access| {
        while let Some(event) = access.poll() {
            events.push(event);
            match event {
                Event::Focus(id) => {
                    // Same transition as keyboard Tab from a native EDIT.
                    SetFocus(hwnd);
                    current = Some(id);
                    if id == 22 {
                        spec[2].name = "开启提醒".into();
                    }
                }
                Event::Invoke(22) => spec[2].role = Role::CheckBox(true),
                Event::Invoke(73) => {
                    spec[4].role = Role::Tab(false);
                    spec[5].role = Role::Tab(true);
                }
                _ => {}
            }
            access.sync_with_fields(1.5, &spec, current, tabs);
        }
    };
    loop {
        let mut msg = MSG::default();
        while PeekMessageW(&mut msg, null_mut(), 0, 0, PM_REMOVE) != 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
            drain(&mut access);
        }
        drain(&mut access);
        if GetFocus() == plain {
            let _ = compare.try_send(());
        }
        if let Ok(target) = transfer.try_recv() {
            assert_eq!(target, edit as isize);
            SetFocus(edit);
        }
        if GetFocus() == edit {
            let _ = tx.try_send(());
        }
        if client.is_finished() {
            break;
        }
        assert!(Instant::now() < deadline, "fixture client timed out");
        MsgWaitForMultipleObjectsEx(0, null(), 25, QS_ALLINPUT, MWMO_INPUTAVAILABLE);
    }
    assert_ne!(DestroyWindow(reference), 0);
    if let Err(error) = client.join() {
        std::panic::resume_unwind(error);
    }
    // UIA may request focus before each pattern action as well.
    assert_eq!(events.first(), Some(&Event::Focus(22)));
    events.retain(|e| matches!(e, Event::Invoke(_)));
    assert_eq!(
        events,
        [Event::Invoke(5), Event::Invoke(22), Event::Invoke(73)]
    );

    let overrides = access
        .tree
        .root
        .cast::<IRawElementProviderHwndOverride>()
        .unwrap();
    let native = overrides.GetOverrideProviderForHwnd(ComHwnd(edit)).unwrap();
    assert!(native
        .ProviderOptions()
        .unwrap()
        .contains(ProviderOptions_OverrideProvider));
    assert_ne!(DestroyWindow(edit), 0);
    assert!(overrides.GetOverrideProviderForHwnd(ComHwnd(edit)).is_err());
    assert_eq!(
        native.HostRawElementProvider().unwrap_err().code().0 as u32,
        UIA_E_ELEMENTNOTAVAILABLE
    );
    assert_eq!(label(&child(&access.tree, 4)), "近期");

    // Validate deferred focus. Until the host accepts the request and syncs,
    // the old focus remains authoritative.
    access.sync(1.5, &spec, Some(5));
    let toggle = child(&access.tree, 2)
        .cast::<IRawElementProviderFragment>()
        .unwrap();
    toggle.SetFocus().unwrap();
    assert!(property_bool(&first, UIA_HasKeyboardFocusPropertyId));
    assert_eq!(access.poll(), Some(Event::Focus(22)));
    access.sync(1.5, &spec, Some(22));
    assert_eq!(
        access
            .tree
            .root
            .cast::<IRawElementProviderFragmentRoot>()
            .unwrap()
            .GetFocus()
            .unwrap(),
        toggle
    );
    assert_eq!(access.poll(), None);

    // A move without a paint still updates physical coordinates.
    assert_ne!(
        SetWindowPos(
            hwnd,
            null_mut(),
            200,
            122,
            0,
            0,
            SWP_NOZORDER | SWP_NOSIZE | SWP_NOACTIVATE
        ),
        0
    );
    assert_eq!(focus.BoundingRectangle().unwrap().left, 218.);
    let invoke = first
        .GetPatternProvider(UIA_InvokePatternId)
        .unwrap()
        .cast::<IInvokeProvider>()
        .unwrap();
    for _ in 0..128 {
        invoke.Invoke().unwrap();
    }
    assert_eq!(invoke.Invoke().unwrap_err().code().0 as u32, UIA_E_TIMEOUT);
    spec[0].disabled = true;
    access.sync(1.5, &spec, None);
    assert_eq!(access.poll(), None);
    spec[0].disabled = false;
    access.sync(1.5, &spec, None);
    EnableWindow(hwnd, 0);
    assert_eq!(
        invoke.Invoke().unwrap_err().code().0 as u32,
        UIA_E_ELEMENTNOTENABLED
    );
    EnableWindow(hwnd, 1);
    invoke.Invoke().unwrap();
    ShowWindow(hwnd, SW_HIDE);
    assert_eq!(access.poll(), None);
    assert!(property_bool(&first, UIA_IsOffscreenPropertyId));
    assert_eq!(
        invoke.Invoke().unwrap_err().code().0 as u32,
        UIA_E_ELEMENTNOTAVAILABLE
    );
    ShowWindow(hwnd, SW_SHOWNOACTIVATE);
    invoke.Invoke().unwrap();
    access.sync(1.5, &[], None);
    access.sync(1.5, &spec, None);
    assert_eq!(access.poll(), None);
    assert_eq!(
        invoke.Invoke().unwrap_err().code().0 as u32,
        UIA_E_ELEMENTNOTAVAILABLE
    );

    drop(access);
    let mut again = Access::new(raw).unwrap();
    again.sync(1., &spec, None);
    let retained = child(&again.tree, 0)
        .cast::<IRawElementProviderFragment>()
        .unwrap();
    assert_ne!(DestroyWindow(hwnd), 0);
    assert_eq!(again.poll(), None);
    assert_eq!(
        retained.SetFocus().unwrap_err().code().0 as u32,
        UIA_E_ELEMENTNOTAVAILABLE
    );
    drop(again);
    assert_ne!(UnregisterClassW(class, instance), 0);
}

#[implement(IUIAutomationPropertyChangedEventHandler)]
struct Changed(mpsc::Sender<UIA_PROPERTY_ID>);

impl IUIAutomationPropertyChangedEventHandler_Impl for Changed_Impl {
    fn HandlePropertyChangedEvent(
        &self,
        _: Ref<IUIAutomationElement>,
        id: UIA_PROPERTY_ID,
        _: &VARIANT,
    ) -> windows_core::Result<()> {
        let _ = self.0.send(id);
        Ok(())
    }
}

unsafe fn exercise_client(
    raw: isize,
    native_focus: mpsc::Receiver<()>,
    plain: isize,
    reference_focus: mpsc::Receiver<()>,
    request: mpsc::Sender<isize>,
) {
    let uia: IUIAutomation2 =
        CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER).unwrap();
    uia.SetConnectionTimeout(4000).unwrap();
    uia.SetTransactionTimeout(4000).unwrap();
    let host = uia.ElementFromHandle(ComHwnd(raw as _)).unwrap();
    assert_eq!(host.CurrentName().unwrap().to_string(), "无障碍测试");
    let all = host
        .FindAll(TreeScope_Children, &uia.CreateTrueCondition().unwrap())
        .unwrap();
    let mut painted = vec![];
    let mut native = None;
    let mut native_position = None;
    for i in 0..all.Length().unwrap() {
        let item = all.GetElement(i).unwrap();
        let id = item.CurrentAutomationId().unwrap().to_string();
        if id.starts_with("easyddl-") {
            painted.push(item);
        } else if item.CurrentControlType().unwrap() == UIA_EditControlTypeId {
            assert_eq!(id, "911");
            assert!(native.is_none(), "duplicated native EDIT");
            native = Some(item);
            native_position = Some(painted.len());
        }
    }
    let native = native.unwrap();
    assert_eq!(native_position, Some(4));
    assert_eq!(painted.len(), items().len());
    for (control, spec) in painted.iter().zip(items()) {
        assert_eq!(
            control.CurrentAutomationId().unwrap().to_string(),
            format!("easyddl-{}", spec.id)
        );
        assert_eq!(control.CurrentName().unwrap().to_string(), spec.name);
        assert_eq!(
            control.CurrentIsEnabled().unwrap().as_bool(),
            !spec.disabled
        );
        assert_eq!(
            control.CurrentIsKeyboardFocusable().unwrap().as_bool(),
            !spec.disabled && spec.role != Role::Text
        );
    }
    assert_eq!(
        painted[0].CurrentControlType().unwrap(),
        UIA_ButtonControlTypeId
    );
    assert!(painted[0].CurrentHasKeyboardFocus().unwrap().as_bool());
    let value: IUIAutomationValuePattern = native.GetCurrentPatternAs(UIA_ValuePatternId).unwrap();
    assert_eq!(value.CurrentValue().unwrap().to_string(), "合成测试");
    assert!(native.CurrentIsKeyboardFocusable().unwrap().as_bool());
    assert!(!native.CurrentIsPassword().unwrap().as_bool());
    let walker = uia.ControlViewWalker().unwrap();
    assert!(uia
        .CompareElements(
            &walker.GetPreviousSiblingElement(&native).unwrap(),
            &painted[3]
        )
        .unwrap()
        .as_bool());
    assert!(uia
        .CompareElements(&walker.GetNextSiblingElement(&native).unwrap(), &painted[4])
        .unwrap()
        .as_bool());
    // On a non-input desktop the stock EDIT proxy's HasKeyboardFocus uses
    // foreground status. Verify actual Win32 focus on the owning UI thread.
    native.SetFocus().unwrap();
    if let Err(reason) = native_focus.recv_timeout(Duration::from_secs(3)) {
        assert_eq!(reason, mpsc::RecvTimeoutError::Timeout);
        // A failure specific to the EasyDDL tree is a regression. If even the
        // plain Win32 EDIT can't receive UIA focus, test the real HWND exposed
        // by the UIA peer and verify focus transfer on the owner thread.
        let reference = uia.ElementFromHandle(ComHwnd(plain as _)).unwrap();
        assert!(reference.CurrentIsKeyboardFocusable().unwrap().as_bool());
        reference.SetFocus().unwrap();
        assert_eq!(
            reference_focus.recv_timeout(Duration::from_secs(3)),
            Err(mpsc::RecvTimeoutError::Timeout),
            "stock EDIT accepted focus but the EasyDDL EDIT did not"
        );
        eprintln!("UIA could not focus either EDIT. Checking native focus by the UIA handle.");
        request
            .send(native.CurrentNativeWindowHandle().unwrap().0 as isize)
            .unwrap();
        native_focus.recv_timeout(Duration::from_secs(3)).unwrap();
    }
    assert!(!painted[0].CurrentHasKeyboardFocus().unwrap().as_bool());
    let bounds = painted[0].CurrentBoundingRectangle().unwrap();
    assert_eq!(
        (bounds.left, bounds.top, bounds.right, bounds.bottom),
        (98, 94, 218, 142)
    );
    let selection: IUIAutomationSelectionPattern =
        host.GetCurrentPatternAs(UIA_SelectionPatternId).unwrap();
    let selected = selection.GetCurrentSelection().unwrap();
    assert_eq!(selected.Length().unwrap(), 1);
    assert!(uia
        .CompareElements(&selected.GetElement(0).unwrap(), &painted[4])
        .unwrap()
        .as_bool());
    // Observe this one fixture element only, including the first change
    // immediately after subscribing. No desktop-wide event or focus hooks.
    let (tx, rx) = mpsc::channel();
    let changed: IUIAutomationPropertyChangedEventHandler = Changed(tx).into();
    uia.AddPropertyChangedEventHandlerNativeArray(
        &painted[2],
        TreeScope_Element,
        None,
        &changed,
        &[
            UIA_HasKeyboardFocusPropertyId,
            UIA_NamePropertyId,
            UIA_ToggleToggleStatePropertyId,
        ],
    )
    .unwrap();
    painted[2].SetFocus().unwrap();
    let mut focus = false;
    let mut renamed = false;
    for _ in 0..8 {
        let Ok(id) = rx.recv_timeout(Duration::from_secs(3)) else {
            break;
        };
        focus |= id == UIA_HasKeyboardFocusPropertyId;
        renamed |= id == UIA_NamePropertyId;
        if focus && renamed {
            break;
        }
    }
    assert!(focus && renamed, "focus={focus} renamed={renamed}");
    assert!(painted[2].CurrentHasKeyboardFocus().unwrap().as_bool());
    let invoke: IUIAutomationInvokePattern =
        painted[0].GetCurrentPatternAs(UIA_InvokePatternId).unwrap();
    invoke.Invoke().unwrap();
    let toggle: IUIAutomationTogglePattern =
        painted[2].GetCurrentPatternAs(UIA_TogglePatternId).unwrap();
    assert_eq!(toggle.CurrentToggleState().unwrap(), ToggleState_Off);
    toggle.Toggle().unwrap();
    let mut toggled = false;
    for _ in 0..32 {
        match rx.recv_timeout(Duration::from_secs(3)) {
            Ok(id) if id == UIA_ToggleToggleStatePropertyId => {
                toggled = true;
                break;
            }
            Ok(_) => {}
            Err(_) => break,
        }
    }
    uia.RemovePropertyChangedEventHandler(&painted[2], &changed)
        .unwrap();
    assert!(toggled);
    assert_eq!(toggle.CurrentToggleState().unwrap(), ToggleState_On);
    let tab: IUIAutomationSelectionItemPattern = painted[5]
        .GetCurrentPatternAs(UIA_SelectionItemPatternId)
        .unwrap();
    assert!(!tab.CurrentIsSelected().unwrap().as_bool());
    assert!(uia
        .CompareElements(&tab.CurrentSelectionContainer().unwrap(), &host)
        .unwrap()
        .as_bool());
    tab.Select().unwrap();
}
