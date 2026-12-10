pub struct Rate {
    pub rate: f64,
    position: i64,
    stamp: i64,
    candidate: Option<f64>,
}

impl Default for Rate {
    fn default() -> Self {
        Self {
            rate: 1.0,
            position: 0,
            stamp: -1,
            candidate: None,
        }
    }
}
impl Rate {
    pub fn use_rate(&mut self, rate: f64) {
        if (0.1..=8.0).contains(&rate) {
            self.rate = rate;
            self.candidate = None;
        }
    }
    pub fn reset(&mut self, position: i64, nanos: i64, clear: bool) {
        self.position = position;
        self.stamp = nanos;
        self.candidate = None;
        if clear {
            self.rate = 1.0;
        }
    }
    pub fn observe(&mut self, position: i64, nanos: i64) -> bool {
        if self.stamp < 0 || position < self.position {
            self.reset(position, nanos, false);
            return false;
        }
        let elapsed = nanos.saturating_sub(self.stamp) as f64 / 1_000_000.0;
        if elapsed < 100.0 || position == self.position {
            return false;
        }
        let observed = position.saturating_sub(self.position) as f64 / elapsed;
        self.position = position;
        self.stamp = nanos;
        if elapsed > 2500.0 || !(0.1..=8.0).contains(&observed) {
            self.candidate = None;
            return false;
        }
        if (observed - self.rate).abs() <= 0.05_f64.max(self.rate * 0.2)
            || self
                .candidate
                .is_some_and(|p| (observed - p).abs() <= 0.05_f64.max(p * 0.15))
        {
            self.rate = observed;
            self.candidate = None;
        } else {
            self.candidate = Some(observed);
        }
        true
    }
}

pub struct Display {
    last_frame: i64,
    last_sample: i64,
    sample_stamp: i64,
    speed: Rate,
    generation: i64,
    running: bool,
    value: f64,
    rate: f64,
    correction: f64,
    discontinuity: bool,
}
impl Default for Display {
    fn default() -> Self {
        Self {
            last_frame: -1,
            last_sample: 0,
            sample_stamp: 0,
            speed: Rate::default(),
            generation: 0,
            running: false,
            value: 0.0,
            rate: 1.0,
            correction: 0.0,
            discontinuity: false,
        }
    }
}
impl Display {
    pub fn sample(
        &mut self,
        raw: i64,
        nanos: i64,
        playing: u8,
        generation: i64,
        source: f32,
    ) -> (i64, f32, bool) {
        let raw = raw.max(0);
        if nanos == 0 {
            return (raw, self.rate as f32, self.discontinuity);
        }
        let known = (0.1..=8.0).contains(&source).then_some(f64::from(source));
        self.discontinuity = self.last_frame >= 0
            && (generation != self.generation
                || (known.is_none() && raw < self.last_sample.saturating_sub(80)));
        if self.last_frame < 0 || self.discontinuity || playing == 0 {
            self.value = raw as f64;
            self.sample_stamp = nanos;
            self.speed.reset(raw, nanos, false);
            self.rate = known.unwrap_or(self.speed.rate);
            self.correction = 0.0;
            self.running = playing == 1;
        } else {
            if known.is_none() {
                self.speed.observe(raw, nanos);
            }
            self.rate = known.unwrap_or(self.speed.rate);
            let dt = (nanos.saturating_sub(self.last_frame) as f64 / 1_000_000.0).clamp(0.0, 100.0);
            if raw > self.last_sample {
                self.running = true;
            }
            if self.running && nanos.saturating_sub(self.sample_stamp) <= 1_500_000_000 {
                self.value += dt * (self.rate + self.correction).max(0.0);
            }
            if raw != self.last_sample {
                self.sample_stamp = nanos;
                let error = raw as f64 - self.value;
                if error.abs() > 180.0_f64.max(self.rate * 120.0) {
                    self.value = raw as f64;
                    self.correction = 0.0;
                } else {
                    self.correction = (error / 240.0).clamp(-self.rate * 0.2, self.rate * 0.2);
                }
            }
        }
        self.last_frame = nanos;
        self.last_sample = raw;
        self.generation = generation;
        (
            self.value.max(0.0) as i64,
            self.rate as f32,
            self.discontinuity,
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn display_tracks_speed_then_resets_for_seek() {
        let mut c = Display::default();
        assert_eq!(c.sample(1000, 1_000_000_000, 1, 0, 2.0), (1000, 2.0, false));
        assert_eq!(c.sample(1000, 1_016_000_000, 1, 0, 2.0), (1032, 2.0, false));
        assert_eq!(c.sample(80, 1_032_000_000, 1, 1, 2.0), (80, 2.0, true));
        assert_eq!(c.sample(83, 1_048_000_000, 0, 1, 2.0), (83, 2.0, false));
    }
    #[test]
    fn estimator_favors_two_consistent_intervals() {
        let mut r = Rate::default();
        r.reset(0, 1_000_000_000, false);
        assert!(r.observe(400, 1_200_000_000));
        assert_eq!(r.rate, 1.0);
        assert!(r.observe(800, 1_400_000_000));
        assert_eq!(r.rate, 2.0);
    }
}
