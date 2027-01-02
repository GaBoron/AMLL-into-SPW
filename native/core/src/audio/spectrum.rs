use super::copy_samples;
use crate::{guard, handles::Store, Result};
use jni::{
    objects::{JFloatArray, JObject},
    JNIEnv,
};

/// A log-frequency triangular band. The full and short FFT may have different resolutions.
#[derive(Default)]
struct Filter {
    first: usize,
    weights: Vec<f64>,
}

impl Filter {
    fn build(&mut self, points: usize, rate: f64, center: f64, step: f64) {
        let bins_per_hz = (2 * points) as f64 / rate;
        self.first = ((center * (-step).exp() * bins_per_hz).ceil() as usize).clamp(1, points);
        let end = ((center * step.exp() * bins_per_hz).floor() as usize + 1).min(points);
        self.weights.clear();
        self.weights.extend((self.first..end).map(|index| {
            let ratio = index as f64 / bins_per_hz / center;
            (1. - (ratio.ln() / step).abs()).max(0.)
        }));
    }

    fn energy(&self, input: &[f32]) -> f64 {
        self.weights
            .iter()
            .zip(&input[self.first..])
            .map(|(weight, &input)| {
                let value = f64::from(input);
                if value.is_finite() && value > 0. {
                    value * value * weight
                } else {
                    0.
                }
            })
            .sum::<f64>()
            .sqrt()
    }
}

/// Suppress small jitter with one sample of lookahead without clipping an attack.
#[derive(Default)]
pub(super) struct Target {
    history: [f32; 2],
    value: f32,
    peak: f32,
    remaining: f32,
}

impl Target {
    pub(super) fn accept(&mut self, c: f32) -> f32 {
        let [a, b] = self.history;
        self.history = [b, c];
        let range = a.max(b).max(c) - a.min(b).min(c);
        let weight = 1. - smooth((range - 0.04) / 0.12);
        self.value = b + ((a + 2. * b + c) * 0.25 - b) * weight;
        if self.value > 0.0001 && self.value >= self.peak {
            self.peak = self.value;
            self.remaining = 0.02;
        }
        self.value
    }
}

fn smooth(t: f32) -> f32 {
    let t = t.clamp(0., 1.);
    t * t * (3. - 2. * t)
}

#[derive(Default)]
struct Band {
    frequency: f64,
    gain: f64,
    release: f32,
    filter: Filter,
    magnitude: f64,
    background: f64,
    target: Target,
    value: f32,
}

impl Band {
    fn accept(&mut self, exposure: f64, decay: f64) {
        let attack = (self.magnitude - self.background * 1.15).max(0.);
        self.background += (self.magnitude - self.background) * decay;
        let amplitude = (self.magnitude + attack * 0.8 - 0.0004).max(0.) / exposure;
        let contrast = amplitude * amplitude.sqrt().sqrt();
        self.target.accept(if contrast <= 0.8 {
            contrast
        } else {
            0.8 - 0.2 * (-(contrast - 0.8) / 0.2).exp_m1()
        } as f32);
    }

    fn moving(&self) -> bool {
        let target = &self.target;
        (self.value - target.value).abs() > 0.0001
            || (target.remaining > 0. && target.peak - self.value > 0.0001)
    }

    fn advance(&mut self, dt: f32, present: bool, idle_alpha: f32) {
        let held = dt.min(self.target.remaining);
        if held > 0. {
            self.follow(self.target.peak.max(self.target.value), held, present, None);
            self.target.remaining -= held;
        }
        if dt > held {
            let fixed = if held == 0. && !present {
                Some(idle_alpha)
            } else {
                None
            };
            self.follow(self.target.value, dt - held, present, fixed);
        }
        if self.target.remaining == 0. {
            self.target.peak = self.target.value;
        }
    }

    fn follow(&mut self, target: f32, seconds: f32, present: bool, fixed_alpha: Option<f32>) {
        let change = target - self.value;
        let alpha = if let Some(a) = fixed_alpha {
            a
        } else {
            let response = if present {
                let urgency = smooth((change.abs() - 0.015) / 0.105);
                let quick = if change > 0. { 0.012 } else { self.release };
                0.14 + (quick - 0.14) * urgency
            } else {
                0.32
            };
            -(-seconds / response).exp_m1()
        };
        self.value += change * alpha;
    }
}

#[derive(Default)]
struct Pulse {
    baseline: f64,
    recent: f64,
    gain: f64,
    strong: bool,
    peak: f32,
    target: f32,
    value: f32,
}

impl Pulse {
    fn accept(&mut self, energy: f64, dt: f64) {
        let rise = energy - self.baseline * 1.25 - 0.0015;
        let onset = (rise / (0.032 + self.baseline * 0.65)).clamp(0., 1.);
        let impact = onset * energy / (energy + 0.034);
        self.recent *= (-dt / 0.24).exp();
        if !self.strong && impact >= 0.34 {
            self.gain = 1. / (1. + 1.7 * self.recent);
            self.recent += impact;
            self.strong = true;
        } else if impact < 0.16 {
            self.strong = false;
            self.gain = 1.;
        }
        self.target = (impact * if self.strong { self.gain } else { 1. }) as f32;
        self.peak = self.peak.max(self.target);
        self.baseline += (energy - self.baseline) * -(-dt / 0.20).exp_m1();
    }

    fn advance(&mut self, dt: f32) {
        let drive = self.target.max(self.peak);
        self.peak = 0.;
        let response = if drive > self.value { 0.025 } else { 0.16 };
        self.value += (drive - self.value) * -(-dt / response).exp_m1();
        if drive == 0. && self.value < 0.001 {
            self.value = 0.;
        }
    }
}

struct Analyzer {
    bands: Vec<Band>,
    bins: [Vec<f32>; 2],
    shape: Option<(i32, usize, usize)>,
    exposure: f64,
    pulse: Pulse,
    output: Vec<f32>,
    present: bool,
}

impl Analyzer {
    fn new(count: usize) -> Self {
        let bands = (0..count)
            .map(|index| {
                let fraction = index as f64 / (count - 1) as f64;
                let frequency = 40. * 400_f64.powf(fraction);
                Band {
                    frequency,
                    gain: (frequency / 220.).powf(0.32).clamp(0.6, 4.),
                    release: 0.11 - 0.055 * fraction as f32,
                    ..Band::default()
                }
            })
            .collect();
        Self {
            bands,
            bins: Default::default(),
            shape: None,
            exposure: 0.06,
            pulse: Pulse::default(),
            output: vec![0.; count + 1],
            present: false,
        }
    }

    fn moving(&self) -> bool {
        (self.pulse.target - self.pulse.value).abs() >= 0.001
            || self.pulse.peak - self.pulse.value >= 0.001
            || self.bands.iter().any(Band::moving)
    }

    fn accept(&mut self, rate: i32, dt: f64, bass: bool) {
        let [full, short] = &self.bins;
        let detail = if short.len() >= 16 { short } else { full };
        let decay = -(-dt / 0.22).exp_m1();
        self.present = (rate == 0 || rate >= 8000) && full.len() >= 16;
        if !bass {
            self.pulse = Pulse::default();
        }
        if !self.present {
            self.pulse = Pulse {
                value: self.pulse.value,
                ..Default::default()
            };
            for band in &mut self.bands {
                band.background *= 1. - decay;
                band.target = Target::default();
            }
            return;
        }
        let rate = if rate == 0 { 48000 } else { rate };
        let shape = (rate, full.len(), detail.len());
        if self.shape != Some(shape) {
            let step = 400_f64.ln() / (self.bands.len() - 1) as f64;
            let rate_f64 = f64::from(rate);
            for band in &mut self.bands {
                let bins = if band.frequency < 250. { full } else { detail };
                band.filter.build(bins.len(), rate_f64, band.frequency, step);
            }
            self.shape = Some(shape);
        }
        let mut peak: f64 = 0.;
        // Exposure ignores the two strongest bands. Keep ties as separate bands.
        let mut strongest = [0.; 3];
        for band in &mut self.bands {
            let bins = if band.frequency < 250. { full } else { detail };
            band.magnitude = band.filter.energy(bins) * band.gain;
            if band.frequency <= 125. {
                peak = peak.max(band.magnitude);
            }
            let mut value = band.magnitude;
            if value > strongest[2] {
                for slot in &mut strongest {
                    if value > *slot {
                        std::mem::swap(slot, &mut value);
                    }
                }
            }
        }
        if bass {
            self.pulse.accept(peak, dt);
        }
        let reference = if self.bands.len() == 2 {
            strongest[1]
        } else {
            strongest[2]
        };
        let desired = (reference * 1.8).max(0.018);
        let response = if desired > self.exposure { 0.35 } else { 2.8 };
        self.exposure += (desired - self.exposure) * -(-dt / response).exp_m1();
        for band in &mut self.bands {
            band.accept(self.exposure, decay);
        }
    }

    fn advance(&mut self, dt: f32) {
        let idle_alpha = if self.present {
            0.
        } else {
            -(-dt / 0.32).exp_m1()
        };
        for (band, output) in self.bands.iter_mut().zip(&mut self.output) {
            band.advance(dt, self.present, idle_alpha);
            *output = band.value.clamp(0., 1.);
        }
        self.pulse.advance(dt);
        self.output[self.bands.len()] = self.pulse.value;
    }
}

static ANALYZERS: Store<Analyzer> = Store::new();

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeSpectrum_create(
    mut env: JNIEnv,
    _: JObject,
    bands: i32,
) -> i64 {
    guard(&mut env, |_| {
        if !(2..=1024).contains(&bands) {
            return Err("invalid spectrum size".into());
        }
        ANALYZERS.insert(Analyzer::new(bands as usize))
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeSpectrum_release(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) {
    guard(&mut env, |_| ANALYZERS.remove(id))
}

fn read_bins(env: &JNIEnv, source: &JFloatArray, target: &mut Vec<f32>) -> Result<()> {
    let count = if source.is_null() {
        0
    } else {
        env.get_array_length(source)? as usize
    };
    copy_samples(env, source, if count <= 65536 { count } else { 0 }, target)
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeSpectrum_accept(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    rate: i32,
    full: JFloatArray,
    short: JFloatArray,
    seconds: f32,
    bass: u8,
) -> u8 {
    guard(&mut env, |env| {
        ANALYZERS.with(id, |state| {
            read_bins(env, &full, &mut state.bins[0])?;
            read_bins(env, &short, &mut state.bins[1])?;
            state.accept(rate, f64::from(seconds.clamp(0.001, 0.1)), bass != 0);
            // Disabling the pulse must publish a final zero even on a settled spectrum.
            Ok((state.moving() || state.output[state.bands.len()] != state.pulse.value) as u8)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_NativeSpectrum_advance(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    seconds: f32,
    output: JFloatArray,
) -> u8 {
    guard(&mut env, |env| {
        ANALYZERS.with(id, |state| {
            state.advance(seconds.clamp(0., 0.064));
            env.set_float_array_region(&output, 0, &state.output)?;
            Ok(state.moving() as u8)
        })
    })
}
