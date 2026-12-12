use crate::{
    provider::{Child, Root},
    Bounds, Element, Event, Role,
};
use std::{
    collections::{HashMap, VecDeque},
    mem::{discriminant, take},
    sync::{Arc, Mutex, MutexGuard, OnceLock},
};
use windows::Win32::UI::Accessibility::UiaRect;
use windows_core::ComObject;

/// All coordinates here use physical pixels. Window queries are made by the UI
/// thread only. Provider calls may arrive on other threads.
#[derive(Clone, Copy, Default, PartialEq)]
pub(crate) struct Window {
    pub bounds: UiaRect,
    pub enabled: bool,
    pub focused: bool,
    pub visible: bool,
}

pub(crate) fn contains(rect: UiaRect, x: f64, y: f64) -> bool {
    x >= rect.left && x < rect.left + rect.width && y >= rect.top && y < rect.top + rect.height
}

fn valid((x, y, w, h): Bounds) -> bool {
    x.is_finite() && y.is_finite() && w.is_finite() && h.is_finite() && w > 0. && h > 0.
}

/// The public ID is stable across repaint and reorder. A new generation keeps a
/// retained COM reference from ever acting on an ID re-used on a later screen.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct Key {
    pub id: u32,
    pub generation: u64,
}

pub(crate) struct Node {
    pub key: Key,
    pub spec: Element,
    /// Nonzero only for a native HWND repositioned in the fragment.
    pub host: isize,
    provider: OnceLock<ComObject<Child>>,
}

impl Node {
    pub fn provider(&self, tree: &Arc<Tree>) -> &ComObject<Child> {
        self.provider
            .get_or_init(|| Child::new(tree, self.key, self.host != 0))
    }

    fn matches(&self, item: &Element, host: isize) -> bool {
        self.key.id == item.id
            && self.host == host
            && discriminant(&self.spec.role) == discriminant(&item.role)
    }

    fn update(&mut self, item: &Element) -> bool {
        if self.spec == *item {
            return false;
        }
        if self.spec.name != item.name {
            self.spec.name.clone_from(&item.name);
        }
        self.spec.rect = item.rect;
        self.spec.role = item.role;
        self.spec.disabled = item.disabled;
        true
    }
}

pub(crate) struct State {
    pub active: bool,
    pub exposed: bool,
    pub window: Window,
    pub nodes: Vec<Node>,
    pub dirty: bool,
    pub retired: Vec<ComObject<Child>>,
    pub pending: VecDeque<(Key, Event)>,
    positions: HashMap<u32, usize>,
    generation: u64,
    scale: f32,
    cursor: Option<u32>,
}

impl State {
    fn new(window: Window) -> Self {
        Self {
            active: true,
            exposed: false,
            window,
            nodes: Vec::new(),
            dirty: false,
            retired: Vec::new(),
            pending: VecDeque::new(),
            positions: HashMap::new(),
            generation: 0,
            scale: 1.,
            cursor: None,
        }
    }

    pub fn position(&self, id: u32) -> Option<usize> {
        self.positions.get(&id).copied()
    }

    pub fn get(&self, key: Key) -> Option<&Node> {
        self.nodes
            .get(self.position(key.id)?)
            .filter(|node| node.key == key)
    }

    pub fn enabled(&self, node: &Node) -> bool {
        self.window.enabled && !node.spec.disabled
    }

    pub fn focusable(&self, node: &Node) -> bool {
        self.enabled(node) && node.spec.role != Role::Text && self.bounds(node).width > 0.
    }

    /// Actual keyboard focus also depends on the HWND. Keep the logical cursor
    /// while focus is on another window or an EDIT child.
    pub fn focused(&self) -> Option<&Node> {
        if !self.window.focused {
            return None;
        }
        self.nodes
            .get(self.position(self.cursor?)?)
            .filter(|node| self.focusable(node))
    }

    pub fn bounds(&self, node: &Node) -> UiaRect {
        if !self.window.visible {
            return UiaRect::default();
        }
        let client = self.window.bounds;
        let (x, y, w, h) = node.spec.rect;
        // Round the edges separately, as in the native field placement.
        let edge =
            |value: f32, limit: f64| f64::from((value * self.scale).round()).clamp(0., limit);
        let left = edge(x, client.width);
        let top = edge(y, client.height);
        let width = edge(x + w, client.width) - left;
        let height = edge(y + h, client.height) - top;
        if width <= 0. || height <= 0. {
            return UiaRect::default();
        }
        UiaRect {
            left: client.left + left,
            top: client.top + top,
            width,
            height,
        }
    }

    /// Labels painted over a row should not prevent assistive hit testing
    /// from reaching the row's action. Respect paint order among peers.
    pub fn at(&self, x: f64, y: f64) -> Option<&Node> {
        let mut text = None;
        let mut action = None;
        for node in self.nodes.iter().rev() {
            if !contains(self.bounds(node), x, y) {
                continue;
            }
            if node.host != 0 {
                return Some(node);
            }
            if node.spec.role == Role::Text {
                text.get_or_insert(node);
            } else {
                action.get_or_insert(node);
            }
        }
        action.or(text)
    }

    pub fn set_window(&mut self, window: Window) {
        if self.active && self.window != window {
            self.window = window;
            self.dirty = true;
            if !window.visible || !window.enabled {
                self.pending.clear();
            }
        }
    }

    pub fn sync(&mut self, scale: f32, items: &[Element], cursor: Option<u32>) {
        self.sync_ordered(
            scale,
            items.iter().map(|item| (item, 0)),
            items.len(),
            cursor,
        );
    }

    pub fn sync_ordered<'a>(
        &mut self,
        scale: f32,
        items: impl Iterator<Item = (&'a Element, isize)> + Clone,
        count: usize,
        cursor: Option<u32>,
    ) {
        if !self.active {
            return;
        }
        let scale = if scale.is_finite() && scale > 0. {
            scale
        } else {
            1.
        };
        self.dirty |= self.scale != scale || self.cursor != cursor;
        self.scale = scale;
        self.cursor = cursor;
        let labelled = |(item, host): &(&Element, isize)| {
            *host != 0 || (valid(item.rect) && !item.name.trim().is_empty())
        };
        // The common path, including scrolling/animation, allocates neither
        // COM objects nor new collections or labels.
        if self.nodes.len() == count
            && self
                .nodes
                .iter()
                .zip(items.clone())
                .all(|(node, entry)| labelled(&entry) && node.matches(entry.0, entry.1))
        {
            for (node, (item, _)) in self.nodes.iter_mut().zip(items) {
                self.dirty |= node.update(item);
            }
        } else {
            self.dirty = true;
            let mut old: HashMap<_, _> = self
                .nodes
                .drain(..)
                .map(|node| (node.key.id, node))
                .collect();
            self.positions.clear();
            for (item, host) in items.filter(labelled) {
                if self.positions.contains_key(&item.id) {
                    continue;
                }
                let reused = match old.entry(item.id) {
                    std::collections::hash_map::Entry::Occupied(entry)
                        if entry.get().matches(item, host) =>
                    {
                        Some(entry.remove())
                    }
                    _ => None,
                };
                let node = if let Some(mut node) = reused {
                    node.update(item);
                    node
                } else {
                    self.generation = self.generation.wrapping_add(1);
                    Node {
                        key: Key {
                            id: item.id,
                            generation: self.generation,
                        },
                        spec: item.clone(),
                        host,
                        provider: OnceLock::new(),
                    }
                };
                self.positions.insert(item.id, self.nodes.len());
                self.nodes.push(node);
            }
            self.retire(old.into_values());
        }
        if self.dirty && !self.pending.is_empty() {
            let mut pending = take(&mut self.pending);
            pending.retain(|(key, _)| self.get(*key).is_some_and(|node| self.focusable(node)));
            self.pending = pending;
        }
    }

    fn retire(&mut self, nodes: impl Iterator<Item = Node>) {
        self.retired
            .extend(nodes.filter_map(|node| node.provider.into_inner()));
    }

    /// A native EDIT can be destroyed before the next layout is published.
    /// Never return its recycled HWND to a client in the meantime.
    pub fn remove_field(&mut self, hwnd: isize) {
        let Some(i) = self
            .nodes
            .iter()
            .position(|n| n.host != 0 && n.host == hwnd)
        else {
            return;
        };
        let node = self.nodes.remove(i);
        self.positions.remove(&node.key.id);
        for position in self.positions.values_mut() {
            if *position > i {
                *position -= 1;
            }
        }
        self.retire(std::iter::once(node));
        self.dirty = true;
    }

    pub fn close(&mut self) {
        self.active = false;
        self.pending.clear();
        self.dirty = false;
        self.positions.clear();
        let nodes = take(&mut self.nodes);
        self.retire(nodes.into_iter());
    }

    pub fn poll(&mut self) -> Option<Event> {
        while let Some((key, event)) = self.pending.pop_front() {
            if self.get(key).is_some_and(|node| self.focusable(node)) {
                return Some(event);
            }
        }
        None
    }
}

pub(crate) struct Tree {
    pub hwnd: isize,
    pub root: ComObject<Root>,
    state: Mutex<State>,
}

impl Tree {
    pub fn new(hwnd: isize, window: Window) -> Arc<Self> {
        Arc::new_cyclic(|tree| Self {
            hwnd,
            root: Root::new(tree.clone()),
            state: Mutex::new(State::new(window)),
        })
    }

    pub fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|error| error.into_inner())
    }
}
