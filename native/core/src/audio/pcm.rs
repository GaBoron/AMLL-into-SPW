use super::beats::{Cursor, Grid};
use crate::Result;

/// Gain follows the audio frame clock. A half-millisecond linear ramp avoids
/// a discontinuity at an accent, with identical gain for all channels.
pub(super) struct Gain {
    rate: i64,
    channels: usize,
    origin: i64,
    cursor: Cursor,
    ramp_frames: i64,
    left: i64,
    gain: f32,
    increment: f32,
    target: f32,
    change_frame: i64,
    frame: i64,
}

impl Gain {
    pub fn new(rate: i64, channels: usize) -> Self {
        Self {
            rate,
            channels,
            origin: 0,
            cursor: Cursor::default(),
            ramp_frames: (rate / 2000).max(1),
            left: 0,
            gain: 0.,
            increment: 0.,
            target: 0.,
            change_frame: 0,
            frame: 0,
        }
    }

    pub fn reset(&mut self, position: i64, restart: bool) {
        self.origin = (position as f64 * self.rate as f64 / 1000.).round() as i64;
        self.frame = 0;
        self.change_frame = 0;
        if restart {
            self.cursor = Cursor::default();
        }
        self.gain = 0.;
        self.ramp_to(self.target);
    }

    fn ramp_to(&mut self, level: f32) {
        self.target = level;
        self.left = self.ramp_frames;
        self.increment = (level - self.gain) / self.ramp_frames as f32;
    }

    pub fn render(
        &mut self,
        samples: &[f32],
        pcm: &mut [i8],
        grid: Option<Grid>,
        mut next: impl FnMut() -> Result<f32>,
    ) -> Result<f32> {
        if samples.is_empty()
            || !samples.len().is_multiple_of(self.channels)
            || pcm.len() < samples.len() * 2
        {
            return Err("invalid PCM packet length".into());
        }
        let total_frames = samples.len() / self.channels;
        self.cursor
            .sync_grid(grid, self.origin.saturating_add(self.frame), self.rate);
        let mut processed = 0usize;
        while processed < total_frames {
            let abs_frame = self.origin.saturating_add(self.frame);
            if self.cursor.due_synced(abs_frame, self.rate) {
                self.change_frame = self.frame;
                self.ramp_to(next()?);
            }
            if self.left == 0 {
                let until_due = self
                    .cursor
                    .next_frame()
                    .saturating_sub(abs_frame)
                    .max(1) as usize;
                let run = (total_frames - processed).min(until_due);
                let sample_start = processed * self.channels;
                let sample_end = (processed + run) * self.channels;
                let gain = self.gain;
                let (pairs, _) = pcm[sample_start * 2..sample_end * 2].as_chunks_mut::<2>();
                for (&sample, pair) in samples[sample_start..sample_end].iter().zip(pairs) {
                    if !sample.is_finite() {
                        return Err("nonfinite audio sample".into());
                    }
                    let value = ((sample * gain * 32767.) + 0.5).floor() as i16;
                    let [lo, hi] = value.to_le_bytes();
                    *pair = [lo as i8, hi as i8];
                }
                processed += run;
                self.frame += run as i64;
                continue;
            }
            self.left -= 1;
            self.gain = if self.left == 0 {
                self.target
            } else {
                self.gain + self.increment
            };
            let sample_start = processed * self.channels;
            let sample_end = sample_start + self.channels;
            let gain = self.gain;
            let (pairs, _) = pcm[sample_start * 2..sample_end * 2].as_chunks_mut::<2>();
            for (&sample, pair) in samples[sample_start..sample_end].iter().zip(pairs) {
                if !sample.is_finite() {
                    return Err("nonfinite audio sample".into());
                }
                let value = ((sample * gain * 32767.) + 0.5).floor() as i16;
                let [lo, hi] = value.to_le_bytes();
                *pair = [lo as i8, hi as i8];
            }
            processed += 1;
            self.frame += 1;
        }
        Ok(self.target)
    }
}

#[derive(Clone, Copy)]
pub(super) struct Transport {
    pub playing: bool,
    pub position: i64,
    pub generation: i64,
    pub stored: f32,
}

impl Transport {
    pub fn active(&self) -> bool {
        self.playing && self.stored > 0.
    }
}

pub(super) enum Command {
    Seek(i64),
    Discard,
    Read,
    Wait(i64),
}

pub(super) struct Poll {
    pub command: Command,
    pub level: Option<f32>,
    pub restore: bool,
}

/// The host remains authoritative for time. The independent output line
/// reports queued frames so visible volume follows what was actually heard.
pub(super) struct Output {
    gain: Gain,
    generation: Option<i64>,
    origin: i64,
    heard: i64,
    last_write: i64,
    exhausted: bool,
    displayed: f32,
    pending: Option<f32>,
    pub input: Vec<f32>,
    pub pcm: Vec<i8>,
}

impl Output {
    pub fn new(rate: i32, channels: i32) -> Result<Self> {
        if !(8000..=384000).contains(&rate) || !(1..=2).contains(&channels) {
            return Err("unsupported output format".into());
        }
        let size = (rate / 2000 * 8 * channels) as usize;
        Ok(Self {
            gain: Gain::new(i64::from(rate), channels as usize),
            generation: None,
            origin: 0,
            heard: 0,
            last_write: 0,
            exhausted: false,
            displayed: 0.,
            pending: None,
            input: Vec::with_capacity(size),
            pcm: vec![0; size * 2],
        })
    }

    pub fn poll(&mut self, clock: Transport, queued: i32, ready: bool, now: i64) -> Result<Poll> {
        let mut result = Poll {
            command: Command::Wait(10),
            level: None,
            restore: false,
        };
        if !clock.active() {
            if self.generation.take().is_some() {
                result.command = Command::Discard;
                result.restore = true;
            }
            return Ok(result);
        }
        self.heard = self.gain.frame - i64::from(queued);
        let position = self
            .origin
            .saturating_add(self.heard * 1000 / self.gain.rate);
        let seek = self.generation != Some(clock.generation);
        let drift =
            !self.exhausted && self.gain.frame > 0 && position.abs_diff(clock.position) > 100;
        if seek || drift {
            self.origin = clock.position.max(0);
            self.generation = Some(clock.generation);
            self.heard = 0;
            self.last_write = now;
            self.exhausted = false;
            self.pending = None;
            self.gain.reset(self.origin, seek);
            result.command = Command::Seek(self.origin);
            return Ok(result);
        }
        if self.heard >= self.gain.change_frame {
            if let Some(level) = self.pending.take() {
                self.displayed = level;
                result.level = Some(level);
            }
        }
        let idle = now.saturating_sub(self.last_write);
        result.command = if self.exhausted {
            let end = self
                .origin
                .saturating_add(self.gain.frame * 1000 / self.gain.rate);
            if clock.position > end.saturating_add(250) {
                return Err("插件音频提前结束".into());
            }
            result.restore = queued == 0 || idle > 100_000_000;
            Command::Wait(8)
        } else if !ready {
            if idle >= 500_000_000 {
                return Err("音频输出设备无响应".into());
            }
            Command::Wait(1)
        } else {
            Command::Read
        };
        Ok(result)
    }

    pub fn render(
        &mut self,
        clock: Transport,
        grid: Option<Grid>,
        now: i64,
        draw: impl FnMut() -> Result<f32>,
    ) -> Result<Option<f32>> {
        // A blocking decoder read may outlive the trajectory that requested it.
        if !clock.active() || self.generation != Some(clock.generation) {
            return Ok(None);
        }
        if self.input.is_empty() {
            if self.gain.frame == 0 {
                return Err("无法读取本地音频".into());
            }
            self.exhausted = true;
            return Ok(None);
        }
        let level = self.gain.render(&self.input, &mut self.pcm, grid, draw)?;
        if self.heard >= self.gain.change_frame {
            self.displayed = level;
        } else {
            self.pending = Some(level);
        }
        self.last_write = now;
        Ok(Some(self.displayed))
    }
}
