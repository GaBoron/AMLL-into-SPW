//! Mouse-driven velocity and wake field for the artwork shader.
//! A fixed one-cell border provides the zero boundary for pressure and diffusion.
use crate::{guard, handles::Store};
use jni::{
    objects::{JByteArray, JFloatArray, JObject},
    JNIEnv,
};
use std::mem::swap;

const SIZE: usize = 48;
const CELLS: usize = SIZE * SIZE;
const MAX_STROKES: usize = 12;
const SETTLE: f32 = 2.45;
const BRUSH: f32 = 3.1;

#[derive(Clone, Copy)]
struct Region {
    left: usize,
    top: usize,
    right: usize,
    bottom: usize,
}

impl Region {
    const EMPTY: Self = Self {
        left: SIZE,
        top: SIZE,
        right: 0,
        bottom: 0,
    };

    fn include(&mut self, x: usize, y: usize) {
        self.left = self.left.min(x);
        self.top = self.top.min(y);
        self.right = self.right.max(x + 1);
        self.bottom = self.bottom.max(y + 1);
    }

    fn working(mut self, input: &[f32]) -> Self {
        for point in input.as_chunks::<2>().0 {
            let cell = |v: f32| ((v + 0.5) * SIZE as f32).clamp(0., SIZE as f32) as usize;
            self.include(cell(point[0]), cell(point[1]));
        }
        // Margin for the brush, backtrace, wake diffusion and pressure gradient.
        Self {
            left: self.left.saturating_sub(5).max(1),
            top: self.top.saturating_sub(5).max(1),
            right: (self.right + 5).min(SIZE - 1),
            bottom: (self.bottom + 5).min(SIZE - 1),
        }
    }

    fn cells(self) -> impl Iterator<Item = usize> {
        (self.top..self.bottom).flat_map(move |y| y * SIZE + self.left..y * SIZE + self.right)
    }

    fn bounds(&self) -> [f32; 4] {
        let scale = |cell: f32| cell / SIZE as f32 - 0.5;
        [
            scale(self.left as f32 - 1.),
            scale(self.top as f32 - 1.),
            scale(self.right as f32 + 1.),
            scale(self.bottom as f32 + 1.),
        ]
    }
}

struct Field {
    x: Vec<f32>,
    y: Vec<f32>,
    wake: Vec<f32>,
}

impl Field {
    fn new() -> Self {
        Self {
            x: vec![0.; CELLS],
            y: vec![0.; CELLS],
            wake: vec![0.; CELLS],
        }
    }

    fn clear(&mut self) {
        self.x.fill(0.);
        self.y.fill(0.);
        self.wake.fill(0.);
    }

    fn advect(&mut self, source: &Self, area: Region, seconds: f32) {
        self.clear();
        let velocity = (-seconds / 0.64).exp();
        let wake = (-seconds / 0.80).exp();
        for at in area.cells() {
            let x = ((at % SIZE) as f32 - source.x[at] * seconds).clamp(0.5, SIZE as f32 - 1.5);
            let y = ((at / SIZE) as f32 - source.y[at] * seconds).clamp(0.5, SIZE as f32 - 1.5);
            let start = y as usize * SIZE + x as usize;
            let sample = |values: &[f32]| {
                let row =
                    |index: usize| values[index] + (values[index + 1] - values[index]) * x.fract();
                let top = row(start);
                top + (row(start + SIZE) - top) * y.fract()
            };
            self.x[at] = sample(&source.x) * velocity;
            self.y[at] = sample(&source.y) * velocity;
            self.wake[at] = sample(&source.wake) * wake;
        }
    }

    fn inject(&mut self, stroke: &[f32]) {
        let side = SIZE as f32;
        let dx = (stroke[2] - stroke[0]) * side;
        let dy = (stroke[3] - stroke[1]) * side;
        let distance = (dx * dx + dy * dy).sqrt();
        let stamps = (distance / 1.25).ceil().clamp(1., 24.);
        let kick = |v: f32| (v * 17. / stamps).clamp(-24., 24.);
        let wake = (distance * 0.19 / stamps).min(0.29);
        for piece in 0..stamps as usize {
            let t = (piece as f32 + 0.5) / stamps;
            let cx = (stroke[0] + 0.5) * side - 0.5 + dx * t;
            let cy = (stroke[1] + 0.5) * side - 0.5 + dy * t;
            let range = |v: f32| {
                ((v - BRUSH) as usize).max(1)..=((v + BRUSH).ceil() as usize).min(SIZE - 2)
            };
            for y in range(cy) {
                for x in range(cx) {
                    let rx = (x as f32 - cx) / BRUSH;
                    let ry = (y as f32 - cy) / BRUSH;
                    let falloff = 1. - rx * rx - ry * ry;
                    if falloff <= 0. {
                        continue;
                    }
                    let weight = falloff * falloff;
                    let at = y * SIZE + x;
                    self.x[at] = (self.x[at] + kick(dx) * weight).clamp(-45., 45.);
                    self.y[at] = (self.y[at] + kick(dy) * weight).clamp(-45., 45.);
                    self.wake[at] += (1. - self.wake[at]) * wake * weight;
                }
            }
        }
    }

    fn project(&mut self, area: Region, pressure: &mut [f32], divergence: &mut [f32]) {
        for i in area.cells() {
            divergence[i] =
                0.5 * (self.x[i + 1] - self.x[i - 1] + self.y[i + SIZE] - self.y[i - SIZE]);
        }
        pressure.fill(0.);
        // Five over-relaxed Gauss-Seidel iterations bend flow around the stroke.
        for _ in 0..5 {
            for i in area.cells() {
                let p = 0.25 * (neighbors(pressure, i) - divergence[i]);
                pressure[i] += 1.45 * (p - pressure[i]);
            }
        }
        for i in area.cells() {
            self.x[i] -= 0.5 * (pressure[i + 1] - pressure[i - 1]);
            self.y[i] -= 0.5 * (pressure[i + SIZE] - pressure[i - SIZE]);
        }
    }

    fn diffuse(&mut self, area: Region, seconds: f32, next: &mut Vec<f32>) {
        next.fill(0.);
        let factor = (seconds * 9.).min(0.24);
        for i in area.cells() {
            next[i] = self.wake[i] * (1. - 4. * factor) + neighbors(&self.wake, i) * factor;
        }
        swap(&mut self.wake, next);
    }
}

fn neighbors(values: &[f32], i: usize) -> f32 {
    values[i - 1] + values[i + 1] + values[i - SIZE] + values[i + SIZE]
}

struct Fluid {
    field: Field,
    staging: Field,
    pressure: Vec<f32>,
    divergence: Vec<f32>,
    pixels: Vec<i8>,
    area: Region,
    idle: f32,
    elapsed: f32,
}

impl Fluid {
    fn new() -> Self {
        Self {
            field: Field::new(),
            staging: Field::new(),
            pressure: vec![0.; CELLS],
            divergence: vec![0.; CELLS],
            pixels: [-128, -128, 0, -1].repeat(CELLS),
            area: Region::EMPTY,
            idle: 0.,
            elapsed: 0.,
        }
    }

    fn advance(&mut self, strokes: &[f32], dt: f32) -> Frame {
        self.idle = if strokes.is_empty() {
            self.idle + dt
        } else {
            0.
        };
        if self.idle >= SETTLE {
            return self.hide();
        }
        self.elapsed += dt;
        if self.elapsed < 1. / 90. {
            return Frame::Pending;
        }
        let step = self.elapsed.min(0.04);
        self.elapsed = 0.;
        let area = self.area.working(strokes);
        self.staging.advect(&self.field, area, step);
        swap(&mut self.staging, &mut self.field);
        for stroke in strokes.as_chunks::<4>().0 {
            self.field.inject(stroke);
        }
        self.field
            .project(area, &mut self.pressure, &mut self.divergence);
        self.field.diffuse(area, step, &mut self.staging.wake);
        self.publish(area)
    }

    fn hide(&mut self) -> Frame {
        self.field.clear();
        self.area = Region::EMPTY;
        self.elapsed = 0.;
        Frame::Hidden
    }

    fn publish(&mut self, area: Region) -> Frame {
        let remaining = ((SETTLE - self.idle) / 0.8).clamp(0., 1.);
        let fade = remaining * remaining * (3. - 2. * remaining);
        let mut active = Region::EMPTY;
        let wake = &self.field.wake;
        // Reinitialize the complete small texture to avoid stale velocities when a stroke moves.
        self.pixels.as_chunks_mut::<4>().0.fill([-128, -128, 0, -1]);
        for i in area.cells() {
            let outward = |d: usize| {
                if wake[i] > 0. {
                    (wake[i - d] - wake[i + d]) * 27.
                } else {
                    0.
                }
            };
            let dx = (self.field.x[i] + outward(1)) * fade;
            let dy = (self.field.y[i] + outward(SIZE)) * fade;
            let coverage = wake[i] * fade;
            if dx.abs() > 0.30 || dy.abs() > 0.30 || coverage > 0.004 {
                active.include(i % SIZE, i / SIZE);
            }
            let byte = |v: f32| (128 + (v * 2.5).clamp(-126., 126.) as i32) as i8;
            self.pixels[i * 4] = byte(dx);
            self.pixels[i * 4 + 1] = byte(dy);
            self.pixels[i * 4 + 2] = (coverage * 255.) as u8 as i8;
        }
        if active.right == 0 {
            return self.hide();
        }
        self.area = active;
        Frame::Published
    }
}

enum Frame {
    Hidden,
    Pending,
    Published,
}

static FIELDS: Store<Fluid> = Store::new();

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeFluid_create(
    mut env: JNIEnv,
    _: JObject,
) -> i64 {
    guard(&mut env, |_| FIELDS.insert(Fluid::new()))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeFluid_release(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) {
    guard(&mut env, |_| FIELDS.remove(id))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeFluid_advance(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    seconds: f32,
    input: JFloatArray,
    count: i32,
    pixels: JByteArray,
    bounds: JFloatArray,
) -> i32 {
    guard(&mut env, |env| {
        if count < 0 || count as usize > MAX_STROKES || !seconds.is_finite() {
            return Err("invalid fluid frame".into());
        }
        let mut buffer = [0.; MAX_STROKES * 4];
        let strokes = &mut buffer[..count as usize * 4];
        if !strokes.is_empty() {
            env.get_float_array_region(&input, 0, strokes)?;
        }
        if strokes.iter().any(|v| !v.is_finite()) {
            return Ok(0);
        }
        FIELDS.with(id, |fluid| match fluid.advance(strokes, seconds.max(0.)) {
            Frame::Hidden => Ok(0),
            Frame::Pending => Ok(1),
            Frame::Published => {
                env.set_byte_array_region(&pixels, 0, &fluid.pixels)?;
                env.set_float_array_region(&bounds, 0, &fluid.area.bounds())?;
                Ok(2)
            }
        })
    })
}
