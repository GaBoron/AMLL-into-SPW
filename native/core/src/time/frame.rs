use super::clock::Speed;
use crate::handles::Store;
use jni::objects::JLongArray;

#[derive(Default)]
struct Display {
    time: Option<i64>,
    raw: i64,
    changed: i64,
    generation: i64,
    speed: Speed,
    running: bool,
    value: f64,
    correction: f64,
}
impl Display {
    fn sample(
        &mut self,
        raw: i64,
        now: i64,
        playing: i32,
        generation: i64,
        source: f32,
    ) -> [i64; 3] {
        let raw = raw.max(0);
        let known = (0.1..=8.).contains(&source).then_some(source as f64);
        let jump = self.time.is_some()
            && (generation != self.generation || (known.is_none() && raw < self.raw - 80));
        if let Some(last) = self.time.filter(|_| !jump && playing != 0) {
            if known.is_none() {
                self.speed.observe(raw, now);
            }
            let rate = known.unwrap_or(self.speed.rate);
            let elapsed = super::clock::ms(now, last).min(100.);
            self.running |= raw > self.raw;
            if self.running && super::clock::ms(now, self.changed) <= 1500. {
                self.value += elapsed * (rate + self.correction).max(0.);
            }
            if raw != self.raw {
                self.changed = now;
                let error = raw as f64 - self.value;
                if error.abs() > (rate * 120.).max(180.) {
                    self.value = raw as f64;
                    self.correction = 0.;
                } else {
                    self.correction = (error / 240.).clamp(-rate * 0.2, rate * 0.2);
                }
            }
        } else {
            self.value = raw as f64;
            self.changed = now;
            self.speed.reset(raw, now);
            self.correction = 0.;
            self.running = playing == 1;
        }
        self.time = Some(now);
        self.raw = raw;
        self.generation = generation;
        [
            self.value.max(0.) as i64,
            jump as i64,
            (known.unwrap_or(self.speed.rate) as f32).to_bits() as i64,
        ]
    }
}

static DISPLAYS: Store<Display> = Store::new();
bridge!(createDisplay, |_env| -> i64 {
    DISPLAYS.insert(Display::default())
});
bridge!(dropDisplay, |_env, id: i64| -> () { DISPLAYS.remove(id) });
bridge!(display, |env,
                  id: i64,
                  raw: i64,
                  now: i64,
                  playing: i32,
                  generation: i64,
                  rate: f32,
                  out: JLongArray|
 -> () {
    let sample = DISPLAYS.with(id, |d| Ok(d.sample(raw, now, playing, generation, rate)))?;
    env.set_long_array_region(&out, 0, &sample)?;
    Ok(())
});
