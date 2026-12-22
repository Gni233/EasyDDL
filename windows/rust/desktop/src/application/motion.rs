use super::Next;

const DURATION_MS: i64 = 160;
const PEAK_OPACITY: f32 = 0.48;

#[derive(Default)]
pub(super) struct Arrival(Option<(i64, i64)>);

impl Arrival {
    pub(super) fn start(&mut self, item: i64, now: i64) {
        self.0 = Some((item, now));
    }

    pub(super) fn clear(&mut self) {
        self.0 = None;
    }

    pub(super) fn opacity(&self, selected: Option<i64>, now: i64, motion: bool) -> Option<f32> {
        let (item, started) = self.0?;
        let elapsed = now.saturating_sub(started);
        if !motion || selected != Some(item) || !(0..DURATION_MS).contains(&elapsed) {
            return None;
        }
        let remaining = 1. - elapsed as f32 / DURATION_MS as f32;
        Some(PEAK_OPACITY * remaining * remaining)
    }
}

impl Next {
    pub(super) fn picked_item(self) -> Option<i64> {
        match self {
            Self::Pick(id, _) => id,
            _ => None,
        }
    }

    pub(super) fn replace_waiting_pick(&mut self, newest: Self) {
        if self.picked_item().is_some() && newest.picked_item().is_some() {
            *self = newest;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn marker_expires_and_never_applies_to_a_previous_pick() {
        let mut marker = Arrival::default();
        marker.start(1, 20);
        assert_eq!(marker.opacity(Some(1), 19, true), None);
        assert_eq!(marker.opacity(Some(1), 20, true), Some(0.48));
        assert_eq!(marker.opacity(Some(1), 100, true), Some(0.12));
        marker.start(2, 110);
        assert_eq!(marker.opacity(Some(1), 111, true), None);
        assert_eq!(marker.opacity(Some(2), 110, false), None);
        assert!(marker.opacity(Some(2), 269, true).is_some());
        assert_eq!(marker.opacity(Some(2), 270, true), None);
        marker.clear();
        assert_eq!(marker.opacity(Some(2), 111, true), None);
    }

    #[test]
    fn waiting_selection_keeps_last_pick_but_not_a_different_operation() {
        let mut waiting = Next::Pick(Some(9), false);
        for id in [15, 20, 31] {
            waiting.replace_waiting_pick(Next::Pick(Some(id), true));
        }
        assert!(matches!(waiting, Next::Pick(Some(31), true)));
        waiting.replace_waiting_pick(Next::List);
        assert!(matches!(waiting, Next::Pick(Some(31), true)));
        waiting = Next::Quit;
        waiting.replace_waiting_pick(Next::Pick(Some(15), true));
        assert!(matches!(waiting, Next::Quit));
    }
}
