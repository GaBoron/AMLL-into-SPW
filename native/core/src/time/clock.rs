use crate::handles::Store;
use jni::objects::{JLongArray, JString};
use std::borrow::Cow;

pub(super) fn ms(now: i64, before: i64) -> f64 {
    now.wrapping_sub(before).max(0) as f64 / 1_000_000.
}

pub(super) struct Speed {
    pub(super) rate: f64,
    reference: Option<(i64, i64)>,
    candidate: Option<f64>,
}
impl Default for Speed {
    fn default() -> Self {
        Self {
            rate: 1.,
            reference: None,
            candidate: None,
        }
    }
}
impl Speed {
    pub(super) fn reset(&mut self, position: i64, time: i64) {
        self.reference = Some((position, time));
        self.candidate = None;
    }
    pub(super) fn observe(&mut self, raw: i64, now: i64) -> bool {
        let Some((position, stamp)) = self.reference.filter(|(p, _)| *p <= raw) else {
            self.reset(raw, now);
            return false;
        };
        let dt = ms(now, stamp);
        if dt < 100. || position == raw {
            return false;
        }
        self.reference = Some((raw, now));
        let rate = (raw - position) as f64 / dt;
        if dt > 2500. || !(0.1..=8.).contains(&rate) {
            self.candidate = None;
            return false;
        }
        // Require a second interval before accepting a large change of tempo.
        if (rate - self.rate).abs() <= (self.rate * 0.2).max(0.05)
            || self
                .candidate
                .is_some_and(|c| (rate - c).abs() <= (c * 0.15).max(0.05))
        {
            self.rate = rate;
            self.candidate = None;
        } else {
            self.candidate = Some(rate)
        }
        true
    }
}

#[derive(Clone, Copy)]
struct Point {
    pos: i64,
    stamp: i64,
}
impl Point {
    fn estimate(self, now: i64, rate: f64) -> f64 {
        self.pos as f64 + ms(now, self.stamp) * rate
    }
    fn distance(self, raw: i64, now: i64, rate: f64) -> f64 {
        (self.estimate(now, rate) - raw as f64).abs()
    }
    fn retime(&mut self, now: i64, rate: f64) {
        self.pos = self.estimate(now, rate) as i64;
        self.stamp = now;
    }
}

struct Request {
    target: Point,
    origin: Point,
    anchor: Point,
    confirmed: bool,
    previous: Vec<i64>,
}
impl Request {
    fn new(pos: i64, origin: i64, stamp: i64) -> Self {
        let target = Point { pos, stamp };
        Self {
            target,
            origin: Point { pos: origin, stamp },
            anchor: target,
            confirmed: false,
            previous: vec![],
        }
    }
    fn confirm(&mut self, pos: i64, stamp: i64) {
        self.confirmed = true;
        self.anchor = Point { pos, stamp };
    }
    fn accepts(&self, raw: i64, now: i64, rate: f64, tolerance: f64) -> bool {
        let old = self.origin.distance(raw, now, rate);
        let mut distance = self.anchor.distance(raw, now, rate);
        if !self.confirmed {
            distance = distance.min(raw.abs_diff(self.target.pos) as f64);
            if distance > tolerance
                || old <= (self.target.pos.abs_diff(self.origin.pos) as f64 * 0.5).min(80.)
            {
                return false;
            }
        }
        if distance <= 80. {
            return true;
        }
        if old <= tolerance && old < distance {
            return false;
        }
        !self.previous.iter().any(|&pos| {
            let d = Point {
                pos,
                stamp: self.target.stamp,
            }
            .distance(raw, now, rate)
            .min(raw.abs_diff(pos) as f64);
            d <= tolerance && d < distance
        })
    }
}

#[derive(Default)]
struct Playback {
    key: String,
    sample: Option<Point>,
    running: Option<bool>,
    speed: Speed,
    generation: i64,
    pending: Option<Request>,
}
impl Playback {
    fn current(&self, now: i64) -> i64 {
        self.sample.map_or(0, |p| {
            let delta = if self.running == Some(true) {
                ms(now, p.stamp).min(1500.) * self.speed.rate
            } else {
                0.
            };
            p.pos.saturating_add(delta as i64)
        })
    }
    fn live_rate(&self) -> f64 {
        if self.running == Some(true) {
            self.speed.rate
        } else {
            0.
        }
    }
    fn select(&mut self, key: &str) {
        if self.key != key {
            *self = Self {
                key: key.to_owned(),
                generation: self.generation.wrapping_add(1),
                ..Self::default()
            };
        }
    }
    fn sync(&mut self, raw: i64, now: i64, seek: bool, rate: f64) {
        let raw = raw.max(0);
        let mut confirmed = false;
        if self
            .pending
            .as_ref()
            .is_some_and(|r| ms(now, r.target.stamp) > 2000.)
        {
            self.pending = None;
            self.speed.reset(raw, now);
        }
        let live = self.live_rate();
        let tolerance = (250. * self.speed.rate).max(80.);
        if seek {
            if let Some(r) = &self.pending {
                if raw.abs_diff(r.target.pos) <= 80 {
                    if r.confirmed {
                        return;
                    }
                } else if r.previous.iter().any(|&p| raw.abs_diff(p) <= 80) {
                    return;
                }
            }
            if self
                .pending
                .as_ref()
                .is_none_or(|r| raw.abs_diff(r.target.pos) > 80)
            {
                self.pending = Some(Request::new(raw, self.current(now), now));
            }
            confirmed = true;
        } else if let Some(r) = &self.pending {
            if r.accepts(raw, now, live, tolerance) {
                confirmed = !r.confirmed;
            } else if r.confirmed || r.origin.distance(raw, now, live) > tolerance {
                return;
            }
        }
        if let Some(r) = self.pending.as_mut().filter(|r| confirmed || r.confirmed) {
            r.confirm(raw, now)
        }
        let jump = confirmed
            || self.sample.is_some_and(|p| {
                raw < p.pos - 80 || (raw - p.pos) as f64 > ms(now, p.stamp) * 8. + 1000.
            });
        if self.sample.is_none() || jump || self.running == Some(false) {
            self.speed.reset(raw, now)
        } else if self.speed.observe(raw, now) && self.running.is_none() {
            self.running = Some(true)
        }
        if (0.1..=8.).contains(&rate) {
            self.speed.rate = rate;
            self.speed.candidate = None;
        }
        self.sample = Some(Point {
            pos: raw,
            stamp: now,
        });
        if jump {
            self.generation = self.generation.wrapping_add(1);
        }
    }
    fn playing(&mut self, value: bool, now: i64) {
        let rate = self.live_rate();
        if let Some(r) = &mut self.pending {
            r.origin.retime(now, rate);
            r.anchor.retime(now, rate)
        }
        let pos = self.current(now);
        self.running = Some(value);
        if self.sample.is_some() {
            self.sample = Some(Point { pos, stamp: now });
        }
        self.speed.reset(pos, now);
    }
}
static PLAYBACK: Store<Playback> = Store::new();
bridge!(createClock, |_env| -> i64 {
    PLAYBACK.insert(Playback::default())
});
bridge!(dropClock, |_env, id: i64| -> () { PLAYBACK.remove(id) });
bridge!(event, |env,
                id: i64,
                key: JString,
                now: i64,
                op: i32,
                pos: i64,
                flag: i32,
                rate: f64|
 -> () {
    let jstr = env.get_string(&key)?;
    let key = Cow::from(&jstr);
    let key = key.as_ref();
    PLAYBACK.with(id, |clock| {
        if op == 3 {
            if key == clock.key
                && clock
                    .pending
                    .as_ref()
                    .is_some_and(|r| !r.confirmed && r.target.pos == pos)
            {
                clock.pending = None;
            }
            return Ok(());
        }
        clock.select(key);
        match op {
            0 => clock.sync(pos, now, flag == 1, rate),
            1 => clock.playing(flag == 1, now),
            2 => {
                let mut pending = Request::new(pos.max(0), clock.current(now), now);
                if let Some(old) = clock.pending.take() {
                    pending.previous = old.previous;
                    pending.previous.push(old.target.pos);
                    if pending.previous.len() > 8 {
                        pending.previous.remove(0);
                    }
                }
                clock.pending = Some(pending);
            }
            4 => {
                if clock.sample.is_none() && pos >= 0 {
                    clock.sync(pos, now, false, 0.)
                }
                if clock.running.is_none() && flag >= 0 {
                    clock.playing(flag == 1, now)
                }
            }
            5 => (),
            _ => return Err("unknown clock operation".into()),
        }
        Ok(())
    })
});
bridge!(sample, |env,
                 id: i64,
                 key: JString,
                 now: i64,
                 out: JLongArray|
 -> () {
    let jstr = env.get_string(&key)?;
    let key = Cow::from(&jstr);
    let key = key.as_ref();
    let data = PLAYBACK.with(id, |c| {
        Ok(if key == c.key && !key.is_empty() {
            [
                c.current(now),
                c.running.map_or(-1, i64::from),
                c.generation,
                (c.speed.rate as f32).to_bits() as i64,
            ]
        } else {
            [0, -1, c.generation, 0]
        })
    })?;
    env.set_long_array_region(&out, 0, &data)?;
    Ok(())
});
