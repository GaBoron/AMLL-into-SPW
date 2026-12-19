//! InterludeDotsBase (AMLL ca0f41d). A natural transition keeps the old
//! layout slot until the fade ends. A seek drops it immediately.
use super::motion::curve;
use crate::handles::Store;
use jni::objects::{JFloatArray, JLongArray};

fn ease(c: [f32; 4], t: f64) -> f64 {
    curve(c, t as f32) as f64
}
const FADE: [f32; 4] = [0.43, 0.08, 0.83, 0.31];

#[derive(Clone, Copy, PartialEq)]
struct Gap {
    start: i64,
    end: i64,
    before: i32,
}
#[derive(Default)]
struct Dots {
    initialized: bool,
    current: Option<Gap>,
    slot: Option<Gap>,
    anchor: i64,
    hold: f64,
    fade: Option<(f64, f32)>,
    values: [f32; 5],
}
impl Dots {
    fn hide(&mut self) {
        self.slot = None;
        self.fade = None;
        self.values = [1., 0., 0., 0., 0.];
    }
    fn update(&mut self, interval: Option<Gap>, now: i64, dt: f64, playing: i32, reset: bool) {
        let reset = reset || !self.initialized;
        self.initialized = true;
        if reset {
            self.hide()
        }
        if reset || self.current != interval {
            self.current = interval;
            if let Some(gap) = interval {
                self.slot = interval;
                self.anchor = if reset { now } else { gap.start };
                self.hold = if reset || gap.before > 0 { 500. } else { 0. };
                self.fade = None;
            } else if self.values[1] > 0. {
                self.fade = Some((0., self.values[1]))
            } else {
                self.hide()
            }
        }
        let Some(slot) = self.slot else { return };
        if let Some((elapsed, initial)) = self.fade {
            let elapsed = elapsed + dt.max(0.);
            if playing == 0 || elapsed >= 150. {
                self.hide();
                return;
            }
            self.fade = Some((elapsed, initial));
            self.values[1] = initial * (1. - ease(FADE, elapsed / 150.)) as f32;
            return;
        }
        let body_end = slot.end.saturating_sub(self.anchor) as f64 - 1000.;
        let elapsed = now.saturating_sub(self.anchor).max(0) as f64;
        let body = body_end - self.hold;
        if body < 910. || elapsed >= body_end + 1000. {
            self.hide();
            return;
        }
        if elapsed < self.hold {
            self.values = [1., 0., 0., 0., 0.];
            return;
        }
        let time = elapsed - self.hold;
        let enter = ease([0.59, 0.02, 0.07, 1.], time / 180.);
        let segment = ((body + 750.) / 3.).round();
        let third = body - 2. * segment;
        let target = if body < 3000. { 1. } else { third / segment };
        let mut level = [1.; 3];
        let mut opacity = enter;
        let mut scale = 1.;
        if elapsed >= body_end {
            let exit = elapsed - body_end;
            opacity *= 1. - ease(FADE, (exit - 750.) / 250.);
            scale = if exit < 750. {
                1. + ease([0.14, 0.06, 0.25, 1.], exit / 750.) * 0.25
            } else {
                1.25 - ease([0.29, 0.03, 1., 0.38], (exit - 750.) / 250.) * 0.85
            };
            level[2] = target + (1. - target) * (exit / 750.).clamp(0., 1.);
        } else if body >= 3000. {
            let period = body / (body / 4000.).floor().max(1.);
            let t = (time % period) / period;
            let (s, c) = (4. * std::f64::consts::PI * t).sin_cos();
            let breath = t - 0.084 * s + 0.008 * (1. - c) + 0.0046 * s * (c - s);
            scale = if breath <= 0.5 {
                1. + breath * 0.5
            } else {
                1.25 - (breath - 0.5) * 0.5
            };
            for (i, v) in level.iter_mut().enumerate() {
                let delay = segment * i as f64;
                let span = if i == 2 { third } else { segment };
                *v = ease([0.56, 0.01, 0.45, 1.], (time - delay) / span)
                    * if i == 2 { target } else { 1. };
            }
        }
        self.values[0] = scale as f32;
        self.values[1] = opacity as f32;
        for (i, v) in level.iter().enumerate() {
            let enter = ((time - i as f64 * 80.) / 750.).clamp(0., 1.);
            self.values[i + 2] = ((0.2 + 0.7 * v.clamp(0., 1.)) * enter * enter) as f32;
        }
    }
}
static DOTS: Store<Dots> = Store::new();
bridge!(dots, |_env| -> i64 { DOTS.insert(Dots::default()) });
bridge!(dropDots, |_env, id: i64| -> () { DOTS.remove(id) });
bridge!(interval, |env,
                   id: i64,
                   start: i64,
                   end: i64,
                   before: i32,
                   now: i64,
                   dt: f64,
                   playing: i32,
                   reset: u8,
                   layout: JLongArray,
                   values: JFloatArray|
 -> () {
    let (slot, dots) = DOTS.with(id, |s| {
        s.update(
            (before >= 0).then_some(Gap { start, end, before }),
            now,
            dt,
            playing,
            reset != 0,
        );
        Ok((s.slot, s.values))
    })?;
    env.set_long_array_region(
        &layout,
        0,
        &slot.map_or([0, 0, -1], |g| [g.start, g.end, g.before.into()]),
    )?;
    env.set_float_array_region(&values, 0, &dots)?;
    Ok(())
});
