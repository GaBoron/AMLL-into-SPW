use crate::{guard, handles::Store, Result};
use jni::{
    objects::{JDoubleArray, JFloatArray, JObject},
    JNIEnv,
};
use realfft::{num_complex::Complex64, RealFftPlanner, RealToComplex};
use std::{f64::consts::TAU, sync::Arc};

#[derive(Debug, Copy, Clone, PartialEq)]
pub(super) struct Grid {
    pub period: f64,
    pub first: f64,
    pub estimated: bool,
}

impl Grid {
    pub fn frame_at_or_after(&self, frame: i64, rate: i64) -> i64 {
        let index = ((frame as f64 * 1000. / rate as f64 - self.first) / self.period).floor();
        let at = |i: f64| ((self.first + i * self.period) * rate as f64 / 1000.).round() as i64;
        let candidate = at(index);
        if candidate >= frame {
            candidate
        } else {
            at(index + 1.)
        }
    }
}

/// Starts at once on a seek. A later phase correction must not double an accent.
#[derive(Default)]
pub(super) struct Cursor {
    grid: Option<Grid>,
    next: i64,
    last: Option<i64>,
}

impl Cursor {
    fn schedule(&self, frame: i64, previous: i64, rate: i64) -> i64 {
        if let Some(grid) = self.grid {
            let minimum =
                previous.saturating_add((grid.period * rate as f64 * 0.35 / 1000.).round() as i64);
            grid.frame_at_or_after(frame.max(minimum), rate)
        } else {
            previous.saturating_add(rate / 2)
        }
    }

    pub fn due(&mut self, grid: Option<Grid>, frame: i64, rate: i64) -> bool {
        self.sync_grid(grid, frame, rate);
        self.due_synced(frame, rate)
    }

    pub fn sync_grid(&mut self, grid: Option<Grid>, frame: i64, rate: i64) {
        if grid != self.grid {
            self.grid = grid;
            if let Some(last) = self.last {
                self.next = self.schedule(frame, last, rate);
            }
        }
    }

    pub fn due_synced(&mut self, frame: i64, rate: i64) -> bool {
        if frame < self.next {
            return false;
        }
        self.last = Some(frame);
        self.next = self.schedule(frame, frame, rate);
        true
    }

    pub fn next_frame(&self) -> i64 {
        self.next
    }
}

/// A 12 second scan uses a single overlapping window per channel, even at 384 kHz.
/// The decoder may return any integral number of interleaved frames per call.
struct Scan {
    rate: usize,
    start_ms: i64,
    input: Vec<f32>,
    history: Vec<Vec<f32>>,
    head: usize,
    hop: usize,
    window: Vec<f64>,
    fft: Arc<dyn RealToComplex<f64>>,
    real: Vec<f64>,
    spectrum: Vec<Complex64>,
    scratch: Vec<Complex64>,
    weights: Vec<f64>,
    power: Vec<f64>,
    previous: Vec<f64>,
    scale: f64,
    attacks: Vec<f64>,
    limit: usize,
}

impl Scan {
    fn new(rate: usize, channels: usize, start_ms: i64) -> Result<Self> {
        if !(8000..=384000).contains(&rate) || !(1..=8).contains(&channels) {
            return Err("unsupported beat scan format".into());
        }
        let size = 1 << (rate / 30).ilog2();
        let hop = size / 4;
        let limit = rate * 12 / hop;
        let bins = (size / 2 - 1).min(10000 * size / rate);
        let mut weights = vec![0.; bins + 1];
        let mut first = 1;
        for (upper, emphasis) in [(180, 1.8), (650, 1.), (3000, 0.8), (10000, 0.5)] {
            let last = bins.min(upper * size / rate);
            if last >= first {
                weights[first..=last].fill(emphasis / ((last - first + 1) as f64).sqrt());
                first = last + 1;
            }
        }
        let fft = RealFftPlanner::new().plan_fft_forward(size);
        Ok(Self {
            rate,
            start_ms,
            head: 0,
            hop,
            input: vec![],
            history: vec![vec![0.; size]; channels],
            window: (0..size)
                .map(|i| 0.5 - 0.5 * (TAU * i as f64 / size as f64).cos())
                .collect(),
            real: fft.make_input_vec(),
            spectrum: fft.make_output_vec(),
            scratch: fft.make_scratch_vec(),
            fft,
            weights,
            power: vec![0.; bins + 1],
            previous: vec![0.; bins + 1],
            scale: 4. / (size as f64 * (channels as f64).sqrt()),
            attacks: Vec::with_capacity(limit),
            limit,
        })
    }

    fn consume(&mut self) -> Result<bool> {
        let channels = self.history.len();
        if !self.input.len().is_multiple_of(channels) {
            return Err("incomplete decoded frame".into());
        }
        let mask = self.window.len() - 1;
        let hop_mask = self.hop - 1;
        for offset in (0..self.input.len()).step_by(channels) {
            let head = self.head;
            for (index, history) in self.history.iter_mut().enumerate() {
                let value = self.input[offset + index];
                if !value.is_finite() {
                    return Err("nonfinite PCM input".into());
                }
                history[head] = value;
            }
            self.head = (head + 1) & mask;
            if (self.head & hop_mask) == 0 {
                let strength = self.flux()?;
                self.attacks.push(strength);
                if self.attacks.len() == self.limit {
                    return Ok(true);
                }
            }
        }
        Ok(false)
    }

    fn flux(&mut self) -> Result<f64> {
        self.power.fill(0.);
        for history in &self.history {
            let (end, start) = history.split_at(self.head);
            let split = start.len();
            for ((out, &window), &sample) in self.real[..split]
                .iter_mut()
                .zip(&self.window[..split])
                .zip(start)
            {
                *out = f64::from(sample) * window;
            }
            for ((out, &window), &sample) in self.real[split..]
                .iter_mut()
                .zip(&self.window[split..])
                .zip(end)
            {
                *out = f64::from(sample) * window;
            }
            self.fft
                .process_with_scratch(&mut self.real, &mut self.spectrum, &mut self.scratch)?;
            // Sum powers, not waveforms, to preserve out-of-phase stereo.
            for (power, bin) in self.power.iter_mut().zip(&self.spectrum).skip(1) {
                *power += bin.norm_sqr();
            }
        }
        let mut flux = 0.;
        let scale100 = 100. * self.scale;
        let last_idx = self.power.len() - 1;
        for i in 1..self.power.len() {
            let magnitude = (scale100 * self.power[i].sqrt()).ln_1p();
            let baseline = if i <= 4 || i == last_idx {
                self.previous[i]
            } else {
                self.previous[i - 1]
                    .max(self.previous[i])
                    .max(self.previous[i + 1])
            };
            flux += self.weights[i] * (magnitude - baseline).max(0.);
            self.power[i] = magnitude;
        }
        std::mem::swap(&mut self.previous, &mut self.power);
        Ok(flux)
    }

    fn detect(&self) -> Option<Grid> {
        let strengths = &self.attacks;
        if strengths.len() < 4 {
            return None;
        }
        let threshold = (strengths.iter().sum::<f64>() * 1.5 / strengths.len() as f64).max(0.05);
        // Ignore decoder warmup on a mid-song seek. Only time zero follows silence.
        let start = if self.start_ms == 0 {
            0
        } else {
            self.window.len() / self.hop
        };
        let mut peaks: Vec<Peak> = Vec::new();
        for i in start..strengths.len() - 1 {
            let strength = strengths[i];
            if strength <= threshold
                || (i > 0 && strength <= strengths[i - 1])
                || strength < strengths[i + 1]
            {
                continue;
            }
            let ms = (i as f64 - 0.5).max(0.) * self.hop as f64 * 1000. / self.rate as f64;
            let peak = Peak {
                ms,
                weight: strength.sqrt(),
            };
            if let Some(last) = peaks.last_mut().filter(|last| ms - last.ms < 60.) {
                if peak.weight > last.weight {
                    *last = peak;
                }
            } else {
                peaks.push(peak);
            }
        }
        let mut grid = fit(&peaks, estimate_period(&peaks)?)?;
        grid.first += self.start_ms as f64;
        Some(grid)
    }
}

struct Peak {
    ms: f64,
    weight: f64,
}
const TOLERANCE: usize = 25;

/// Sparse autocorrelation, including attacks separated by two or three beats.
fn estimate_period(peaks: &[Peak]) -> Option<f64> {
    if peaks.len() < 2 {
        return None;
    }
    let mut scores = vec![0.; 3000 + TOLERANCE + 1];
    for (index, first) in peaks.iter().enumerate() {
        for second in &peaks[index + 1..] {
            let lag = (second.ms - first.ms).round() as usize;
            if lag >= scores.len() {
                break;
            }
            let weight = first.weight * second.weight;
            let start = lag.saturating_sub(TOLERANCE);
            let end = (lag + TOLERANCE + 1).min(scores.len());
            for (offset, score) in scores[start..end].iter_mut().enumerate() {
                *score += weight * (TOLERANCE - (start + offset).abs_diff(lag)) as f64;
            }
        }
    }
    let mut best = None;
    let mut maximum = 0.;
    for p in 300..=1000 {
        let pulse = scores[p] + 0.6 * scores[2 * p] + 0.4 * scores[3 * p];
        let score = pulse / (1. + 0.12 * (p as f64 / 500.).ln().abs());
        if score > maximum {
            maximum = score;
            best = Some(p as f64);
        }
    }
    best
}

fn fit(peaks: &[Peak], period: f64) -> Option<Grid> {
    let tolerance = TOLERANCE as f64;
    let error = |ms: f64| (ms - (ms / period).round_ties_even() * period).abs();
    let score = |candidate: &Peak| {
        peaks
            .iter()
            .map(|p| p.weight * p.weight * (tolerance - error(p.ms - candidate.ms)).max(0.))
            .sum::<f64>()
    };
    let phase = peaks
        .iter()
        .rev()
        .map(|p| (p.ms, score(p)))
        .max_by(|a, b| a.1.total_cmp(&b.1))?
        .0;
    let aligned: Vec<_> = peaks
        .iter()
        .filter(|p| error(p.ms - phase) <= tolerance)
        .collect();
    let estimate = Some(Grid {
        period,
        first: phase,
        estimated: true,
    });
    let count = aligned.len() as f64;
    if count < 4. || count < 0.35 * (peaks.last()?.ms - peaks.first()?.ms) / period {
        return estimate;
    }

    // Regress time against beat number to remove accumulated fractional tempo error.
    let mut weight = 0.;
    let (mut x, mut y, mut xx, mut xy) = (0., 0., 0., 0.);
    for p in &aligned {
        let beat = ((p.ms - phase) / period).round_ties_even();
        weight += p.weight;
        x += beat * p.weight;
        y += p.ms * p.weight;
        xx += beat * beat * p.weight;
        xy += beat * p.ms * p.weight;
    }
    let expected = peaks.iter().map(|p| p.weight).sum::<f64>() * 2. * tolerance / period;
    let refined = (xy - x * y / weight) / (xx - x * x / weight);
    if weight < 1.65 * expected || !refined.is_finite() || (refined - period).abs() > 10. {
        return estimate;
    }
    let reference = aligned.iter().find(|p| p.weight >= 0.7 * weight / count)?;
    let index = ((reference.ms - phase) / period).round_ties_even();
    let first = (y - refined * x) / weight + index * refined;
    Some(Grid {
        period: refined,
        first: first.max(0.),
        estimated: false,
    })
}

static SCANS: Store<Scan> = Store::new();

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_BeatDetector_create(
    mut env: JNIEnv,
    _: JObject,
    rate: i32,
    channels: i32,
    start: i64,
) -> i64 {
    guard(&mut env, |_| {
        SCANS.insert(Scan::new(rate as usize, channels as usize, start)?)
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_BeatDetector_release(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) {
    guard(&mut env, |_| SCANS.remove(id))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_BeatDetector_consume(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    samples: JFloatArray,
    count: i32,
) -> u8 {
    guard(&mut env, |env| {
        SCANS.with(id, |scan| {
            super::copy_samples(env, &samples, count as usize, &mut scan.input)?;
            Ok(scan.consume()? as u8)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_spectrum_BeatDetector_finish(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    output: JDoubleArray,
) -> u8 {
    guard(&mut env, |env| {
        SCANS.with(id, |scan| {
            let Some(grid) = scan.detect() else {
                return Ok(0);
            };
            env.set_double_array_region(
                &output,
                0,
                &[
                    grid.period,
                    grid.first,
                    if grid.estimated { 1. } else { 0. },
                ],
            )?;
            Ok(1)
        })
    })
}
