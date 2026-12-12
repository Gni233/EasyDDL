use crate::calendar::Range;

const GESTURE_MS: i64 = 220;
const RAPID_MS: i64 = 120;
const SINGLE_MS: i64 = 168;
const CONTINUOUS_MS: i64 = 100;
const EPS: f64 = 1.0e-6;

#[derive(Debug, Default)]
struct Gesture {
    last: Option<(i64, bool)>,
    armed: bool,
    allow_history: bool,
}

impl Gesture {
    /// The stop is defined in target space, so a queue of wheel events cannot
    /// run through today while the displayed position is still catching up.
    fn limit(&mut self, from: f64, requested: f64, delta: f64, now: i64) -> (f64, bool) {
        let forward = delta > 0.0;
        let interval = self
            .last
            .filter(|&(last, direction)| direction == forward && now >= last)
            .map_or(i64::MAX, |(last, _)| now.saturating_sub(last));
        if interval > GESTURE_MS {
            self.allow_history = from < 0.0 || (from == 0.0 && self.armed);
        }
        self.last = Some((now, forward));
        let rapid = interval < RAPID_MS || delta.abs() > 1.0 + EPS;
        if requested > 0.0 {
            self.armed = false;
            self.allow_history = false;
        } else if !forward && from >= 0.0 && !self.allow_history {
            // Arm even on an exact landing, not just on an overshoot.
            self.armed = true;
            return (0.0, rapid);
        }
        (requested, rapid)
    }
}

#[derive(Debug, Default)]
pub(super) struct Travel {
    from: f64,
    pub target: f64,
    start: i64,
    duration: i64,
    slope: f64,
    gesture: Gesture,
    pub arrival: Option<i64>,
}

impl Travel {
    pub fn at(position: f64) -> Self {
        Self {
            from: position,
            target: position,
            ..Self::default()
        }
    }

    pub fn running(&self, now: i64) -> bool {
        self.duration > 0 && now.saturating_sub(self.start) < self.duration
    }

    pub fn position(&self, now: i64) -> f64 {
        self.sample(now).0
    }

    /// Cubic Hermite interpolation with a zero terminal velocity. Limiting
    /// the normalized starting slope to [0, 3] prevents overshoot at stops.
    fn sample(&self, now: i64) -> (f64, f64) {
        if !self.running(now) {
            return (self.target, 0.0);
        }
        let t = now.saturating_sub(self.start).max(0) as f64 / self.duration as f64;
        let u = 1.0 - t;
        let progress = t * t * (3.0 - 2.0 * t) + self.slope * t * u * u;
        let velocity = 6.0 * t * u + self.slope * u * (1.0 - 3.0 * t);
        let distance = self.target - self.from;
        (
            self.from + distance * progress,
            distance * velocity / self.duration as f64,
        )
    }

    pub fn finish(&mut self) {
        self.from = self.target;
        self.duration = 0;
        self.arrival = None;
    }

    pub fn remap(&mut self, map: impl Fn(f64) -> f64) {
        self.from = map(self.from);
        self.target = map(self.target);
        self.gesture = Gesture::default();
    }

    pub fn restrict(&mut self, range: Range) {
        self.from = range.clamp(self.from);
        self.target = range.clamp(self.target);
        if self.from == self.target {
            self.duration = 0;
        }
    }

    fn animate(&mut self, to: f64, now: i64, duration: i64) -> bool {
        if (self.target - to).abs() < EPS && duration > 0 {
            return false;
        }
        let (from, speed) = self.sample(now);
        let distance = to - from;
        self.slope = if self.running(now) && distance.abs() >= EPS {
            (speed * duration as f64 / distance).clamp(0.0, 3.0)
        } else {
            2.0
        };
        self.start = now;
        self.target = to;
        self.from = from;
        self.duration = if distance.abs() < EPS { 0 } else { duration };
        self.arrival = Some(now.saturating_add(self.duration));
        if self.duration == 0 {
            self.from = to;
        }
        distance.abs() >= EPS
    }

    pub fn go(&mut self, position: f64, now: i64, motion: bool) -> bool {
        self.gesture = Gesture::default();
        self.animate(position, now, if motion { 180 } else { 0 })
    }

    pub fn wheel(
        &mut self,
        delta: f32,
        continuous: bool,
        now: i64,
        range: Range,
        motion: bool,
    ) -> bool {
        if !delta.is_finite() || delta == 0.0 || range.span() <= 0.0 {
            return false;
        }
        // Keep sub-detent precision and accumulate against the destination.
        // A burst always travels exactly one day for each complete notch.
        let mut request = self.target + f64::from(delta);
        if (request.round() - request).abs() < EPS {
            request = request.round();
        }
        let (limited, rapid) = self.gesture.limit(self.target, request, delta.into(), now);
        let duration = if !motion {
            0
        } else if continuous || rapid {
            CONTINUOUS_MS
        } else {
            SINGLE_MS
        };
        self.animate(range.clamp(limited), now, duration) || limited != request
    }
}
