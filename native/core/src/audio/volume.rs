use super::{
    beats::{Cursor, Grid},
    pcm::{Output, Poll, Transport},
};
use crate::Result;

/// Uniform choice among permitted integer levels on either side of the current one.
pub(super) fn random_percent(previous: Option<i32>) -> i32 {
    let Some(previous) = previous else {
        return fastrand::i32(0..=100);
    };
    let lower = (previous - 19).max(0);
    let upper = previous + 20;
    let index = fastrand::i32(0..lower + (101 - upper).max(0));
    if index < lower {
        index
    } else {
        upper + index - lower
    }
}

#[derive(Default)]
struct Levels {
    previous: Option<i32>,
    ready: bool,
    muted: bool,
    stored: Option<f32>,
    visible: Option<f32>,
    write: Option<f32>,
}

impl Levels {
    fn next(&mut self, draw: &mut impl FnMut(Option<i32>) -> Result<i32>) -> Result<f32> {
        let percent = draw(self.previous)?;
        if !(0..=100).contains(&percent) {
            return Err("invalid dynamic volume".into());
        }
        self.previous = Some(percent);
        Ok(percent as f32 / 100.)
    }

    fn restore(&mut self, stored: f32) {
        if self.visible.take().is_some() {
            self.write = Some(stored);
        }
        self.muted = false;
        self.stored = Some(stored);
    }

    fn route_device(&mut self, level: f32, stored: f32) {
        if !self.muted || self.stored != Some(stored) {
            self.write = Some(0.);
        }
        self.muted = true;
        self.visible = Some(level);
        self.stored = Some(stored);
    }

    fn device_step(&mut self, draw: &mut impl FnMut(Option<i32>) -> Result<i32>) -> Result<f32> {
        if !self.ready {
            self.ready = true;
            // The device may have spent its first beat opening or warming up.
            if let Some(level) = self.visible {
                return Ok(level);
            }
        }
        self.next(draw)
    }
}

#[derive(Default)]
pub(super) struct Session {
    levels: Levels,
    cursor: Cursor,
    generation: Option<i64>,
    scan: Option<(i64, i64)>,
    grid: Option<Grid>,
    pub output: Option<Output>,
}

impl Session {
    // Negative values represent no host write and no transient display respectively.
    pub fn route(&mut self) -> [f32; 2] {
        [
            self.levels.write.take().unwrap_or(-1.),
            self.levels.visible.unwrap_or(-1.),
        ]
    }

    fn needs_scan(&mut self, clock: Transport, scanning: bool) -> bool {
        if !clock.playing {
            return false;
        }
        if let Some((generation, position)) = self.scan {
            if generation == clock.generation {
                let interval = if self.grid.is_some_and(|g| !g.estimated) {
                    6000
                } else {
                    2000
                };
                if scanning || (-500..interval).contains(&clock.position.saturating_sub(position)) {
                    return false;
                }
            }
        }
        self.scan = Some((clock.generation, clock.position));
        true
    }

    pub fn calibrate(&mut self, generation: i64, position: i64, grid: Grid) -> Result<()> {
        if !grid.period.is_finite() || grid.period <= 0. || !grid.first.is_finite() {
            return Err("invalid beat grid".into());
        }
        if self.scan == Some((generation, position))
            && (!grid.estimated || self.grid.is_none_or(|previous| previous.estimated))
        {
            self.grid = Some(grid);
        }
        Ok(())
    }

    pub fn tick(
        &mut self,
        clock: Transport,
        scanning: bool,
        mut draw: impl FnMut(Option<i32>) -> Result<i32>,
    ) -> Result<bool> {
        let scan = self.needs_scan(clock, scanning);
        if self.levels.ready && self.output.is_some() {
            return Ok(scan);
        }
        if self.generation != Some(clock.generation) || !clock.active() {
            self.cursor = Cursor::default();
            self.generation = Some(clock.generation);
        }
        if !clock.active() {
            self.levels.restore(clock.stored);
        } else {
            if self.cursor.due(self.grid, clock.position, 1000) {
                let level = self.levels.next(&mut draw)?;
                self.levels.visible = Some(level);
                self.levels.write = Some(level);
            } else if self.levels.stored != Some(clock.stored) {
                self.levels.write = self.levels.visible;
            }
            self.levels.stored = Some(clock.stored);
        }
        Ok(scan)
    }

    pub fn poll(&mut self, clock: Transport, queued: i32, ready: bool, now: i64) -> Result<Poll> {
        let result = self
            .output
            .as_mut()
            .ok_or("no output")?
            .poll(clock, queued, ready, now)?;
        if result.restore {
            self.levels.restore(clock.stored);
        } else if let Some(level) = result.level {
            self.levels.route_device(level, clock.stored);
        }
        Ok(result)
    }

    pub fn render(
        &mut self,
        clock: Transport,
        now: i64,
        mut draw: impl FnMut(Option<i32>) -> Result<i32>,
    ) -> Result<Option<&[i8]>> {
        let output = self.output.as_mut().ok_or("no output")?;
        let level = output.render(clock, self.grid, now, || self.levels.device_step(&mut draw))?;
        let Some(level) = level else {
            return Ok(None);
        };
        self.levels.route_device(level, clock.stored);
        Ok(Some(&output.pcm[..output.input.len() * 2]))
    }

    pub fn detach(&mut self, stored: f32, closing: bool) {
        self.output = None;
        if self.levels.ready || closing {
            self.cursor = Cursor::default();
            self.levels.restore(stored);
        }
        self.levels.ready = false;
    }
}
