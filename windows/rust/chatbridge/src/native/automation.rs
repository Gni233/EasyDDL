//! UI Automation client. Lookups are rooted in the previously verified HWND,
//! except the narrowly filtered same-process popup menu fallback.
use chrono::NaiveDate;
use std::collections::HashSet;
use windows::{
    core::{Interface, BSTR},
    Win32::{
        System::{
            Com::{CoCreateInstance, CLSCTX_INPROC_SERVER},
            Variant::VARIANT,
        },
        UI::Accessibility::*,
    },
};

use super::Session;
use crate::{
    dates,
    protocol::{utf16_len, Client, Scan, State},
    qq::{Control, GroupRow, Message, Pane, QqUi, RosterRow},
    screen::{Desktop, Point, Rect, Window},
};

type Element = IUIAutomationElement;
type Condition = IUIAutomationCondition;

pub(super) struct Automation {
    client: IUIAutomation,
    truth: Condition,
    text: Condition,
    buttons: Condition,
    edits: Condition,
    cache: IUIAutomationCacheRequest,
}

fn elements(
    array: windows::core::Result<IUIAutomationElementArray>,
) -> impl Iterator<Item = Element> {
    // SAFETY: Each item index is bounded by the returned array length.
    let array = array.ok();
    let length = array
        .as_ref()
        .and_then(|array| unsafe { array.Length().ok() })
        .unwrap_or(0);
    (0..length).filter_map(move |index| unsafe { array.as_ref()?.GetElement(index).ok() })
}

fn name(item: &Element) -> Option<String> {
    // SAFETY: The BSTR is owned by windows-rs and copied before release.
    unsafe { item.CurrentName().ok().map(|text| text.to_string()) }
}

fn area(item: &Element) -> Option<Rect> {
    // SAFETY: A missing or stale element has no usable rectangle.
    let rect = Rect::from(unsafe { item.CurrentBoundingRectangle().ok()? });
    (!rect.empty()).then_some(rect)
}

fn visible(item: &Element) -> bool {
    // SAFETY: A stale or disabled element is never clickable.
    unsafe {
        item.CurrentIsOffscreen()
            .is_ok_and(|value| !value.as_bool())
            && item.CurrentIsEnabled().is_ok_and(|value| value.as_bool())
    }
}

fn kind(item: &Element) -> Option<UIA_CONTROLTYPE_ID> {
    // SAFETY: The client checks HRESULT before using the property.
    unsafe { item.CurrentControlType().ok() }
}

impl Automation {
    pub fn new() -> Scan<Self> {
        // SAFETY: The caller created this thread's COM apartment. All UIA
        // interfaces stay on this thread and are dropped before RoUninitialize.
        unsafe {
            let client: IUIAutomation =
                CoCreateInstance(&CUIAutomation8, None, CLSCTX_INPROC_SERVER)
                    .or_else(|_| CoCreateInstance(&CUIAutomation, None, CLSCTX_INPROC_SERVER))
                    .map_err(|_| State::Error)?;
            if let Ok(options) = client.cast::<IUIAutomation2>() {
                let _ = options.SetConnectionTimeout(1500);
                let _ = options.SetTransactionTimeout(2200);
            }
            let truth = client.CreateTrueCondition().map_err(|_| State::Error)?;
            let control = |kind: UIA_CONTROLTYPE_ID| {
                client
                    .CreatePropertyCondition(UIA_ControlTypePropertyId, &VARIANT::from(kind.0))
                    .map_err(|_| State::Error)
            };
            let text = control(UIA_TextControlTypeId)?;
            let buttons = control(UIA_ButtonControlTypeId)?;
            let edits = control(UIA_EditControlTypeId)?;
            let cache = client.CreateCacheRequest().map_err(|_| State::Error)?;
            for property in [
                UIA_NamePropertyId,
                UIA_BoundingRectanglePropertyId,
                UIA_IsOffscreenPropertyId,
            ] {
                cache.AddProperty(property).map_err(|_| State::Error)?;
            }
            Ok(Self {
                client,
                truth,
                text,
                buttons,
                edits,
                cache,
            })
        }
    }

    fn root(&self, window: Window) -> Option<Element> {
        // SAFETY: Require that the provider corresponds to this HWND's PID.
        unsafe {
            let root = self.client.ElementFromHandle(window.hwnd()).ok()?;
            (root.CurrentProcessId().ok()? as u32 == window.pid).then_some(root)
        }
    }

    fn property(&self, id: UIA_PROPERTY_ID, value: impl Into<VARIANT>) -> Option<Condition> {
        // SAFETY: The variant lives for the entire condition creation call.
        unsafe { self.client.CreatePropertyCondition(id, &value.into()).ok() }
    }

    fn and(&self, first: &Condition, second: &Condition) -> Option<Condition> {
        // SAFETY: Both conditions are valid interfaces in this apartment.
        unsafe { self.client.CreateAndCondition(first, second).ok() }
    }

    fn named_visible(&self, labels: &[&str]) -> Option<Condition> {
        let conditions: Vec<_> = labels
            .iter()
            .map(|label| self.property(UIA_NamePropertyId, *label).map(Some))
            .collect::<Option<_>>()?;
        // SAFETY: The native array contains only non-null, live conditions.
        let any = unsafe {
            self.client
                .CreateOrConditionFromNativeArray(&conditions)
                .ok()?
        };
        self.and(&any, &self.property(UIA_IsOffscreenPropertyId, false)?)
    }

    fn find(
        &self,
        window: Window,
        label: &str,
        control: Option<UIA_CONTROLTYPE_ID>,
    ) -> Option<Element> {
        let mut filter = self.property(UIA_NamePropertyId, label)?;
        if let Some(control) = control {
            filter = self.and(
                &filter,
                &self.property(UIA_ControlTypePropertyId, control.0)?,
            )?;
        }
        // SAFETY: Restrict FindFirst to descendants of the approved window.
        unsafe {
            self.root(window)?
                .FindFirst(TreeScope_Descendants, &filter)
                .ok()
        }
    }

    fn sibling(&self, window: Window, label: &str, control: UIA_CONTROLTYPE_ID) -> Option<Element> {
        let anchor = self.find(window, label, Some(UIA_TextControlTypeId))?;
        // SAFETY: ControlViewWalker follows the provider's own control view.
        let item = unsafe {
            self.client
                .ControlViewWalker()
                .ok()?
                .GetNextSiblingElement(&anchor)
                .ok()?
        };
        (kind(&item)? == control).then_some(item)
    }

    pub fn sign_in(&self, window: Window, client: Client) -> bool {
        let Some(root) = self.root(window) else {
            return false;
        };
        let has = |labels| {
            self.named_visible(labels).is_some_and(|filter| {
                // SAFETY: A sign-in check queries only known visible labels.
                unsafe { root.FindFirst(TreeScope_Descendants, &filter).is_ok() }
            })
        };
        !has(&["会话列表", "聊天列表", "联系人列表", "聊天记录列表"]) && has(client.login_labels())
    }

    fn children(&self, parent: &Element) -> impl Iterator<Item = Element> {
        // SAFETY: Whole-tree searches are never used for message extraction.
        elements(unsafe { parent.FindAll(TreeScope_Children, &self.truth) })
    }

    fn texts(&self, parent: &Element) -> impl Iterator<Item = String> {
        // SAFETY: Each returned row has UIA_NamePropertyId cached.
        elements(unsafe {
            parent.FindAllBuildCache(TreeScope_Descendants, &self.text, &self.cache)
        })
        .filter_map(|item| unsafe { item.CachedName().ok().map(|text| text.to_string()) })
    }

    fn edit_in(&self, window: Window, search: Rect) -> Option<Element> {
        // SAFETY: Pick a visible edit control inside the verified search area.
        let edits = unsafe {
            self.root(window)?
                .FindAll(TreeScope_Descendants, &self.edits)
        };
        elements(edits).find(|item| {
            visible(item) && area(item).is_some_and(|rect| search.contains(rect.center()))
        })
    }

    pub fn search_focus_safe(&self, window: Window, frame: Rect) -> bool {
        // WeChat's custom widgets do not always expose an edit. If they do,
        // reject a password or conversation-composer focus before Ctrl+A.
        let Some(root) = self.root(window) else {
            return true;
        };
        let Some(focus) = self.property(UIA_HasKeyboardFocusPropertyId, true) else {
            return false;
        };
        let Some(filter) = self.and(&self.edits, &focus) else {
            return false;
        };
        // SAFETY: Query only the focused edit inside this verified client.
        unsafe {
            let Ok(edit) = root.FindFirst(TreeScope_Descendants, &filter) else {
                return true;
            };
            if !visible(&edit) || edit.CurrentIsPassword().is_ok_and(|value| value.as_bool()) {
                return false;
            }
            let header = Rect::new(
                frame.left,
                frame.top,
                frame.right,
                frame.top + (frame.height() / 3).min(180),
            );
            area(&edit).is_some_and(|rect| header.contains(rect.center()))
        }
    }

    pub fn text_at(&self, window: Window, point: Point, viewport: Rect) -> Option<String> {
        if !viewport.contains(point) {
            return None;
        }
        // SAFETY: Limit the returned label to a visible text control of the
        // same process in the current message panel.
        unsafe {
            let item = self.client.ElementFromPoint(point.into()).ok()?;
            if item.CurrentProcessId().ok()? as u32 != window.pid
                || item.CurrentIsOffscreen().ok()?.as_bool()
                || kind(&item)? != UIA_TextControlTypeId
                || !viewport.contains(area(&item)?.center())
            {
                return None;
            }
            name(&item).filter(|value| utf16_len(value) <= 12_000)
        }
    }

    fn labels(
        &self,
        window: Window,
        region: Rect,
        names: &[&str],
        menu: bool,
    ) -> Option<HashSet<(String, Point)>> {
        let root = self.root(window)?;
        let process = self.property(UIA_ProcessIdPropertyId, window.pid as i32)?;
        let filter = self.and(&process, &self.named_visible(names)?)?;
        let mut labels = HashSet::new();
        let mut read = |parent: &Element| {
            // SAFETY: Queries are process-filtered and limited to visible labels.
            for item in elements(unsafe { parent.FindAll(TreeScope_Descendants, &filter) }).take(32)
            {
                if menu && (!visible(&item) || kind(&item) != Some(UIA_MenuItemControlTypeId)) {
                    continue;
                }
                let Some(center) = area(&item).map(Rect::center) else {
                    continue;
                };
                if !region.contains(center) {
                    continue;
                }
                if let Some(text) = name(&item) {
                    labels.insert((text, center));
                }
            }
            labels.is_empty()
        };
        if read(&root) && menu {
            // SAFETY: Popup menus may be separate top-level windows. Only
            // enumerate this process's own children of the desktop root.
            unsafe {
                let desktop = self.client.GetRootElement().ok()?;
                for candidate in elements(desktop.FindAll(TreeScope_Children, &process)).take(12) {
                    if self
                        .client
                        .CompareElements(&root, &candidate)
                        .is_ok_and(|same| same.as_bool())
                        || !area(&candidate).is_some_and(|rect| region.contains(rect.center()))
                    {
                        continue;
                    }
                    read(&candidate);
                }
            }
        }
        Some(labels)
    }

    pub fn copy_menu(&self, window: Window, area: Rect) -> Option<Point> {
        let labels = self.labels(
            window,
            area,
            &["复制", "放大阅读", "搜一搜", "定位到聊天位置"],
            true,
        )?;
        copy_label(&labels)
    }

    pub fn group_header(&self, window: Window, heading: Rect, title: &str) -> bool {
        let labels = ["群聊信息", "群聊成员", "群成员", "群聊人数", title];
        self.labels(window, heading, &labels, false)
            .is_some_and(|visible| {
                visible.iter().any(|(label, _)| label == title)
                    && visible
                        .iter()
                        .any(|(label, _)| labels[..4].contains(&label.as_str()) && label != title)
            })
    }
}

fn copy_label(labels: &HashSet<(String, Point)>) -> Option<Point> {
    let mut candidates = labels.iter().filter(|(name, point)| {
        name == "复制"
            && labels.iter().any(|(other, pos)| {
                other != name && pos.x.abs_diff(point.x) < 90 && pos.y.abs_diff(point.y) < 125
            })
    });
    let target = candidates.next()?.1;
    candidates.next().is_none().then_some(target)
}

impl QqUi for Session {
    fn control(&self, window: Window, which: Control) -> Option<Rect> {
        self.check(window).ok()?;
        let item = match which {
            Control::Conversations => self.ui.find(window, "会话列表", None)?,
            Control::Contacts => self
                .ui
                .find(window, "联系人", Some(UIA_ButtonControlTypeId))?,
            Control::GroupsTab => self
                .ui
                .find(window, "群聊", Some(UIA_TabItemControlTypeId))?,
            Control::ContactsList => self.ui.find(window, "联系人列表", None)?,
            Control::Messages => self
                .ui
                .find(window, "消息", Some(UIA_ButtonControlTypeId))?,
            Control::MoreHistory => {
                let button = self
                    .ui
                    .sibling(window, "聊天记录", UIA_ButtonControlTypeId)?;
                if name(&button)? != "更多" {
                    return None;
                }
                button
            }
        };
        if !visible(&item) {
            return None;
        }
        area(&item)
    }

    fn roster(&self, window: Window) -> Vec<RosterRow> {
        let Some(pane) = self.ui.find(window, "联系人列表", None) else {
            return vec![];
        };
        // SAFETY: Read name, location and visibility from a single UIA cache
        // snapshot so a virtualized row cannot change between properties.
        unsafe {
            elements(pane.FindAllBuildCache(TreeScope_Children, &self.ui.buttons, &self.ui.cache))
                .filter_map(|row| {
                    Some(RosterRow {
                        name: row.CachedName().ok()?.to_string().trim().to_owned(),
                        position: Rect::from(row.CachedBoundingRectangle().ok()?),
                        visible: !row.CachedIsOffscreen().ok()?.as_bool(),
                    })
                })
                .collect()
        }
    }

    fn search_field(&self, window: Window) -> Option<Rect> {
        let edit = self
            .ui
            .find(window, "搜索", Some(UIA_EditControlTypeId))
            .filter(visible)
            .or_else(|| {
                let bounds = self.bounds(window);
                let header = Rect::new(
                    bounds.left + 35,
                    bounds.top + 24,
                    bounds.left + bounds.width() / 3,
                    bounds.top + 105,
                );
                self.ui.edit_in(window, header)
            })?;
        area(&edit)
    }

    fn set_query(&self, window: Window, field: Option<Rect>, text: &str) -> Scan<bool> {
        self.check(window)?;
        if text.is_empty() || text.chars().any(char::is_control) {
            return Ok(false);
        }
        let edit = match field {
            Some(area) => self.ui.edit_in(window, area),
            None => self.ui.find(window, "搜索", Some(UIA_EditControlTypeId)),
        };
        let Some(edit) = edit.filter(visible) else {
            return Ok(false);
        };
        if !area(&edit).is_some_and(|rect| self.bounds(window).contains(rect.center())) {
            return Ok(false);
        }
        // SAFETY: Use ValuePattern only on a verified visible, writable,
        // non-password search edit. Never simulate Enter or a send action.
        unsafe {
            if edit
                .CurrentIsPassword()
                .is_ok_and(|password| password.as_bool())
            {
                return Ok(false);
            }
            let Ok(value) =
                edit.GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId)
            else {
                return Ok(false);
            };
            if !value
                .CurrentIsReadOnly()
                .is_ok_and(|value| !value.as_bool())
            {
                return Ok(false);
            }
            self.check(window)?;
            Ok(value.SetValue(&BSTR::from(text)).is_ok())
        }
    }

    fn group_items(&self, window: Window) -> Vec<String> {
        let Some(list) = self.ui.sibling(window, "群聊", UIA_GroupControlTypeId) else {
            return vec![];
        };
        let Some(items) = self
            .ui
            .property(UIA_ControlTypePropertyId, UIA_ListItemControlTypeId.0)
        else {
            return vec![];
        };
        // SAFETY: Search only the list directly following the group heading.
        unsafe {
            elements(list.FindAllBuildCache(TreeScope_Descendants, &items, &self.ui.cache))
                .filter_map(|item| item.CachedName().ok().map(|text| text.to_string()))
                .collect()
        }
    }

    fn results(&self, window: Window) -> Option<Pane<GroupRow>> {
        let root = self.ui.root(window)?;
        let filter = self.ui.property(UIA_NamePropertyId, "聊天记录列表")?;
        // SAFETY: Never confuse the right-side message panel with the left
        // list of matching groups; both can share the same visible name.
        let pane = unsafe {
            elements(root.FindAll(TreeScope_Descendants, &filter)).find(|item| {
                item.CurrentAutomationId()
                    .is_ok_and(|id| id != "record-panel-root")
            })?
        };
        let viewport = area(&pane)?.intersect(self.bounds(window));
        let mut rows = Vec::new();
        for row in self.ui.children(&pane) {
            self.check(window).ok()?;
            let Some(position) = area(&row).map(|rect| rect.intersect(viewport)) else {
                continue;
            };
            if position.empty() || position.height() < 18 {
                continue;
            }
            let mut texts = self.ui.texts(&row);
            let Some(title) = texts.next() else {
                continue;
            };
            let count = texts.next().unwrap_or_default();
            rows.push(GroupRow {
                title,
                count,
                position,
            });
        }
        Some(Pane {
            area: viewport,
            rows,
        })
    }

    fn empty_results(&self, window: Window) -> bool {
        ["未找到相关聊天记录", "暂无搜索结果"].iter().any(|label| {
            self.ui
                .find(window, label, Some(UIA_TextControlTypeId))
                .is_some()
        })
    }

    fn messages(&self, window: Window, today: NaiveDate) -> Option<Pane<Message>> {
        let filter = self
            .ui
            .property(UIA_AutomationIdPropertyId, "record-panel-root")?;
        // SAFETY: Only the active history window's record panel is traversed.
        let panel = unsafe {
            self.ui
                .root(window)?
                .FindFirst(TreeScope_Descendants, &filter)
                .ok()?
        };
        let viewport = area(&panel)?.intersect(self.bounds(window));
        if viewport.empty() {
            return None;
        }
        let mut rows = Vec::new();
        for row in self.ui.children(&panel) {
            self.check(window).ok()?;
            let Some(inner) = self.ui.children(&row).next() else {
                continue;
            };
            let fields = self.ui.children(&inner).collect::<Vec<_>>();
            for pair in fields.windows(2).skip(2) {
                if kind(&pair[0]) != Some(UIA_TextControlTypeId) {
                    continue;
                }
                let Some(label) = name(&pair[0]) else {
                    continue;
                };
                let Some((when, 0)) = dates::timestamp(label.trim(), today) else {
                    continue;
                };
                let body = if kind(&pair[1]) == Some(UIA_TextControlTypeId) {
                    name(&pair[1]).unwrap_or_default()
                } else {
                    self.ui.texts(&pair[1]).collect()
                };
                rows.push(Message { when, body });
                break;
            }
        }
        Some(Pane {
            area: viewport,
            rows,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn copy_menu_requires_one_control_and_a_nearby_anchor() {
        let copy = Point::new(50, 100);
        let mut labels = HashSet::from([("复制".to_owned(), copy)]);
        assert_eq!(copy_label(&labels), None);
        labels.insert(("搜一搜".into(), Point::new(50, 400)));
        assert_eq!(copy_label(&labels), None);
        labels.insert(("定位到聊天位置".into(), Point::new(50, 140)));
        assert_eq!(copy_label(&labels), Some(copy));
        labels.insert(("复制".into(), Point::new(55, 200)));
        assert_eq!(copy_label(&labels), None);
    }

    #[test]
    fn uia_constructs_local_conditions_without_querying_any_window() {
        let _runtime = super::super::Runtime::enter(false).unwrap();
        let ui = Automation::new().unwrap();
        let names = ui.named_visible(&["测试群", "模拟群"]).unwrap();
        let pid = ui.property(UIA_ProcessIdPropertyId, 1234_i32).unwrap();
        assert!(ui.and(&names, &pid).is_some());
    }
}
