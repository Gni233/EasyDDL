use super::*;
use std::collections::BTreeMap;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Focus {
    Field(u32),
    Control(u32),
}
#[derive(Clone)]
pub struct Target<A> {
    pub id: u32,
    pub zone: u32,
    pub rect: Rect,
    pub action: A,
    pub enabled: bool,
}
pub struct Layout<A> {
    pub targets: Vec<Target<A>>,
    pub areas: Vec<Area>,
    pub elements: Vec<Element>,
    pub edits: Vec<Edit>,
    pub tab: Vec<Focus>,
    pub animate: bool,
    pub child: Option<Rect>,
}
impl<A> Default for Layout<A> {
    fn default() -> Self {
        Self {
            targets: vec![],
            areas: vec![],
            elements: vec![],
            edits: vec![],
            tab: vec![],
            animate: false,
            child: None,
        }
    }
}
impl<A> Layout<A> {
    pub fn area(&self, id: u32) -> Option<&Area> {
        self.areas.iter().rev().find(|a| a.id == id)
    }
    pub fn at(&self, p: Point) -> Option<&Target<A>> {
        self.targets.iter().rev().find(|t| inside(t.rect, p))
    }
    pub fn action(&self, id: u32) -> Option<&A> {
        self.targets
            .iter()
            .find(|t| t.id == id && t.enabled)
            .map(|t| &t.action)
    }
    pub fn zone(&self, at: Point) -> Option<u32> {
        self.areas
            .iter()
            .rev()
            .find(|a| inside(a.rect, at))
            .map(|a| a.id)
    }
    pub fn move_focus(&self, old: Option<Focus>, reverse: bool) -> Option<Focus> {
        let count = self.tab.len();
        if count == 0 {
            return None;
        }
        let index = old.and_then(|id| self.tab.iter().position(|p| *p == id));
        let next = if reverse {
            (index.unwrap_or(0) + count - 1) % count
        } else {
            index.map_or(0, |n| (n + 1) % count)
        };
        Some(self.tab[next])
    }
    pub fn clear_layer(&mut self) {
        self.targets.clear();
        self.areas.clear();
        self.elements.clear();
        // Retain native EDIT handles (selection, undo and scroll state) while
        // a modal owns pointer, keyboard and accessibility navigation.
        for edit in &mut self.edits {
            edit.clip = (0., 0., 0., 0.);
            edit.disabled = true;
        }
        self.tab.clear();
        self.child = None;
    }
}
#[derive(Default)]
pub struct Interaction {
    pub scrolls: BTreeMap<u32, Scroll>,
    pub hover: Option<u32>,
    pub over_since: i64,
    pub pressed: Option<u32>,
    pub focus: Option<Focus>,
    pub keyboard: bool,
    pub pointer: Option<Point>,
    pub drag: Option<(u32, f32)>,
    wheel: Option<(Point, u32)>,
}
impl Interaction {
    pub fn scroll(&mut self, zone: u32) -> &mut Scroll {
        self.scrolls.entry(zone).or_default()
    }
    pub fn offset(&self, zone: u32) -> f32 {
        self.scrolls.get(&zone).map_or(0., |s| s.offset)
    }
    pub fn reset_focus(&mut self) {
        self.release();
        self.hover = None;
        self.focus = None;
        self.keyboard = false;
        // Escape or a layout change may reset focus while the button is held.
        self.cancel_press();
    }
    pub fn release(&mut self) {
        self.wheel = None;
    }
    pub fn leave(&mut self) {
        self.hover = None;
        self.pointer = None;
    }
    pub fn update_hover<A>(&mut self, layout: &Layout<A>, point: Point, now: i64) -> bool {
        if self
            .wheel
            .is_some_and(|(prior, _)| prior.distance(point) > 1.5)
        {
            self.release();
        }
        let previous = self.hover;
        self.pointer = Some(point);
        self.hover = layout.at(point).filter(|t| t.enabled).map(|t| t.id);
        if self.hover != previous {
            self.over_since = now;
        }
        if let Some((zone, bias)) = self.drag {
            if let Some(area) = layout.area(zone) {
                let s = self.scroll(zone);
                s.set(area.from_pointer(point, bias));
                s.last_interaction = Some(now);
                return true;
            }
        }
        self.hover != previous
    }
    pub fn focus_id(&self) -> Option<u32> {
        if let Some(Focus::Control(id)) = self.focus {
            Some(id)
        } else {
            None
        }
    }
    pub fn wheel_zone<A>(&mut self, layout: &Layout<A>, point: Point) -> Option<u32> {
        // A wheel message carries fresher coordinates than the last
        // WM_MOUSEMOVE (which might have been sent to a child edit).
        // The next layout pass must not replay a stale hover location and
        // release the wheel owner while the pointer is stationary.
        self.pointer = Some(point);
        if let Some((last, zone)) = self.wheel {
            if last.distance(point) <= 1.5 && layout.area(zone).is_some() {
                return Some(zone);
            }
        }
        let zone = layout.zone(point);
        self.wheel = zone.map(|id| (point, id));
        zone
    }
    pub fn scroll_by<A>(
        &mut self,
        layout: &Layout<A>,
        zone: u32,
        pixels: f32,
        now: i64,
        motion: bool,
    ) -> bool {
        if let Some(area) = layout.area(zone) {
            self.scroll(zone).move_by(pixels, area.max(), now, motion)
        } else {
            false
        }
    }
    pub fn press<A>(&mut self, layout: &Layout<A>, point: Point, now: i64) {
        self.release();
        self.update_hover(layout, point, now);
        self.keyboard = false;
        self.focus = None;
        self.pressed = None;
        let over = layout.at(point);
        if let Some(area) = layout.areas.iter().rev().find(|a| inside(a.rail, point)) {
            if let Some(thumb) = area
                .thumb
                .filter(|_| over.is_none_or(|o| o.zone == area.id))
            {
                let on_thumb = point.y >= thumb.y && point.y <= thumb.bottom();
                let bias = if on_thumb {
                    point.y - thumb.y
                } else {
                    thumb.h * 0.5
                };
                self.drag = Some((area.id, bias));
                let s = self.scroll(area.id);
                s.set(area.from_pointer(point, bias));
                s.last_interaction = Some(now);
                return;
            }
        }
        self.pressed = over.filter(|t| t.enabled).map(|t| t.id);
        self.focus = self.pressed.map(Focus::Control);
    }
    pub fn up<A: Clone>(&mut self, layout: &Layout<A>, point: Point) -> Option<A> {
        self.drag = None;
        let id = self.pressed.take()?;
        layout
            .at(point)
            .filter(|t| t.id == id && t.enabled)
            .map(|t| t.action.clone())
    }
    pub fn cancel_press(&mut self) {
        self.drag = None;
        self.pressed = None;
    }
    pub fn animate(&mut self, now: i64) -> bool {
        let mut active = false;
        // Every panel must advance, even if another one is still moving.
        for scroll in self.scrolls.values_mut() {
            active |= scroll.advance(now);
        }
        active
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    const POINT: Point = Point { x: 40., y: 150. };
    fn layout(axis_height: f32) -> Layout<u32> {
        Layout {
            areas: vec![
                Area::new(1, rect(0., 0., 580., axis_height), axis_height),
                Area::new(2, rect(0., axis_height, 580., 420.), 980.),
            ],
            ..Default::default()
        }
    }
    #[test]
    fn wheel_without_preceding_move_survives_layout_and_hover_refresh() {
        let mut i = Interaction::default();
        let expanded = layout(230.);
        let collapsed = layout(75.);
        i.update_hover(&expanded, Point { x: 420., y: 50. }, 1);
        assert_eq!(i.wheel_zone(&expanded, POINT), Some(1));
        i.update_hover(&collapsed, i.pointer.unwrap(), 450);
        assert_eq!(i.wheel_zone(&collapsed, POINT), Some(1));
        i.update_hover(&collapsed, Point { x: 87., y: 151. }, 451);
        assert_eq!(i.wheel_zone(&collapsed, POINT), Some(2));
    }
    #[test]
    fn a_collapsing_timeline_does_not_steal_wheel_events() {
        let mut input = Interaction::default();
        let expanded = layout(220.);
        let collapsed = layout(85.);
        assert_eq!(input.wheel_zone(&expanded, POINT), Some(1));
        assert_eq!(collapsed.zone(POINT), Some(2));
        // Windows may synthesize pointer messages after a reflow.
        input.update_hover(&collapsed, POINT, 99999);
        assert_eq!(input.wheel_zone(&collapsed, POINT), Some(1));
        assert_eq!(
            input.wheel_zone(&collapsed, Point { x: 45., y: 150. }),
            Some(2)
        );
        input.release();
        assert_eq!(input.wheel_zone(&expanded, POINT), Some(1));
    }
    #[test]
    fn escape_style_focus_reset_cancels_press_on_same_target() {
        let mut map = layout(110.);
        let mut input = Interaction::default();
        map.targets.push(Target {
            id: 1,
            rect: rect(1., 120., 80., 80.),
            action: 17,
            enabled: true,
            zone: 2,
        });

        input.press(&map, POINT, 10);
        input.reset_focus();
        assert!(input.up(&map, POINT).is_none());

        // A deliberate new press can still activate the same control.
        input.press(&map, POINT, 20);
        assert_eq!(input.up(&map, POINT), Some(17));
    }
    #[test]
    fn mouse_release_cannot_invoke_replacement() {
        let mut map = layout(110.);
        let mut i = Interaction::default();
        map.targets.push(Target {
            id: 1,
            rect: rect(1., 120., 80., 80.),
            action: 17,
            enabled: true,
            zone: 2,
        });
        i.press(&map, POINT, 10);
        assert_eq!(i.up(&map, POINT), Some(17));
        i.press(&map, POINT, 20);
        map.targets[0].id = 2;
        assert!(i.up(&map, POINT).is_none());
        map.targets[0].enabled = false;
        i.press(&map, POINT, 30);
        assert!(i.up(&map, POINT).is_none());
    }
}
