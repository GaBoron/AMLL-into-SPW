use super::*;
use jni::objects::{JBooleanArray, JFloatArray};
use jni::sys::jfloatArray;

const CELL: usize = 8;
const GRID: usize = SIZE * 3 / CELL;
const FIRST: usize = GRID / 3;
const END: usize = 2 * FIRST;
const SURROUND: usize = 96;
type Triple = [f32; 3];
pub(super) struct Field(Vec<Triple>);

pub(super) fn background(env: &JNIEnv, mask: &JBooleanArray) -> Result<Vec<u8>> {
    if env.get_array_length(mask)? as usize != SIZE * SIZE {
        return Err("invalid cover mask".into());
    }
    let mut values = vec![0; SIZE * SIZE];
    env.get_boolean_array_region(mask, 0, &mut values)?;
    Ok(values)
}

fn inside(x: usize, y: usize) -> bool {
    (FIRST..END).contains(&x) && (FIRST..END).contains(&y)
}
fn boundary(x: usize, y: usize) -> bool {
    x == FIRST || y == FIRST || x == END - 1 || y == END - 1
}
fn clamp(i: usize) -> usize {
    i.clamp(FIRST, END - 1)
}
fn coordinate(p: usize, size: usize) -> f32 {
    3. * ((p as f32 + 0.5) / size as f32 - 0.5)
}
fn typical(values: &mut [i32]) -> f32 {
    values.sort_unstable();
    let n = values.len();
    let kept = &values[n / 4..n - n / 4];
    kept.iter().sum::<i32>() as f32 / kept.len() as f32
}

fn tile(pixels: &[i32], mask: &[u8], x: usize, y: usize) -> Triple {
    let mut all = [[0; CELL * CELL]; 3];
    let mut filtered = all;
    let mut n = 0;
    for (i, (row, column)) in (0..CELL)
        .flat_map(|r| (0..CELL).map(move |c| (r, c)))
        .enumerate()
    {
        let at = ((y - FIRST) * CELL + row) * SIZE + (x - FIRST) * CELL + column;
        let c = rgb(pixels[at]);
        let keep = boundary(x, y) && mask.get(at) == Some(&1);
        for k in 0..3 {
            all[k][i] = c[k];
            if keep {
                filtered[k][n] = c[k];
            }
        }
        n += keep as usize;
    }
    let weight = ((n as f32 - 9.) / 17.).clamp(0., 1.);
    std::array::from_fn(|k| {
        let value = typical(&mut all[k]);
        if weight > 0. {
            value + (typical(&mut filtered[k][..n]) - value) * weight
        } else {
            value
        }
    })
}

struct Sample {
    x: f32,
    y: f32,
    color: Triple,
    support: f32,
    evidence_delta: f32,
}

impl Field {
    fn new(pixels: &[i32], mask: &[u8]) -> Self {
        let mut cells = vec![[0.; 3]; GRID * GRID];
        for y in FIRST..END {
            for x in FIRST..END {
                cells[y * GRID + x] = tile(pixels, mask, x, y);
            }
        }
        // Filter along the perimeter only, so strong interior ink stays out of the plate.
        if !mask.is_empty() {
            let base = cells.clone();
            for y in FIRST..END {
                for x in FIRST..END {
                    if !boundary(x, y) {
                        continue;
                    }
                    let mut total = [0.; 3];
                    let mut weight = 0.;
                    for row in y - 1..=y + 1 {
                        for column in x - 1..=x + 1 {
                            let (i, j) = (clamp(column), clamp(row));
                            if !boundary(i, j) {
                                continue;
                            }
                            let tap = if column == x && row == y { 4. } else { 1. };
                            for (k, c) in total.iter_mut().enumerate() {
                                *c += base[j * GRID + i][k] * tap;
                            }
                            weight += tap;
                        }
                    }
                    cells[y * GRID + x] = total.map(|c| c / weight);
                }
            }
        }
        // Gauss-Seidel on the outer domain using a reflecting boundary.
        let mut outer = Vec::new();
        for y in 0..GRID {
            for x in 0..GRID {
                if inside(x, y) {
                    continue;
                }
                let i = y * GRID + x;
                cells[i] = cells[clamp(y) * GRID + clamp(x)];
                outer.push([
                    i,
                    i - usize::from(x > 0),
                    i + usize::from(x + 1 < GRID),
                    i - GRID * usize::from(y > 0),
                    i + GRID * usize::from(y + 1 < GRID),
                ]);
            }
        }
        for _ in 0..160 {
            for &[at, left, right, up, down] in &outer {
                for k in 0..3 {
                    let mean =
                        (cells[left][k] + cells[right][k] + cells[up][k] + cells[down][k]) * 0.25;
                    cells[at][k] += (mean - cells[at][k]) * 1.65;
                }
            }
        }
        Self(cells)
    }

    pub fn read(env: &JNIEnv, data: &JFloatArray) -> Result<Self> {
        let mut cells = vec![[0.; 3]; GRID * GRID];
        if env.get_array_length(data)? as usize != cells.len() * 3 {
            return Err("invalid color field".into());
        }
        env.get_float_array_region(data, 0, cells.as_flattened_mut())?;
        Ok(Self(cells))
    }
    pub fn color(&self, x: i32, y: i32) -> i32 {
        let axis = |v: i32| ((v as f32 + 0.5) / CELL as f32 - 0.5).clamp(0., (GRID - 1) as f32);
        let (fx, fy) = (axis(x), axis(y));
        let (ix, iy) = (fx as usize, fy as usize);
        let row = |y: usize, k: usize| {
            let c = self.0[y * GRID + ix][k];
            c + (self.0[y * GRID + (ix + 1).min(GRID - 1)][k] - c) * (fx - ix as f32)
        };
        pack(std::array::from_fn(|k| {
            let a = row(iy, k);
            (a + (row((iy + 1).min(GRID - 1), k) - a) * (fy - iy as f32))
                .round()
                .clamp(0., 255.) as i32
        }))
    }

    fn perimeter(&self) -> Vec<Sample> {
        let mut samples = Vec::new();
        for y in FIRST..END {
            for x in FIRST..END {
                if !boundary(x, y) {
                    continue;
                }
                let color = self.0[y * GRID + x];
                let (mut support, mut count) = (0., 0.);
                for row in clamp(y - 2)..=clamp(y + 2) {
                    for col in clamp(x - 2)..=clamp(x + 2) {
                        let neighbor = self.0[row * GRID + col];
                        let diff = (0..3)
                            .map(|k| (color[k] - neighbor[k]).abs())
                            .fold(0., f32::max);
                        support += 1. - ramp(12., 50., diff);
                        count += 1.;
                    }
                }
                let support = support / count;
                samples.push(Sample {
                    x: coordinate(x, GRID),
                    y: coordinate(y, GRID),
                    color,
                    support,
                    evidence_delta: 0.42 + 1.26 * support - 1.,
                });
            }
        }
        samples
    }

    fn surround(&self) -> Vec<i32> {
        let samples = self.perimeter();
        let mut pixels = Vec::with_capacity(SURROUND * SURROUND);
        for y in 0..SURROUND {
            for x in 0..SURROUND {
                let (px, py) = (coordinate(x, SURROUND), coordinate(y, SURROUND));
                let d = (px.abs() - 0.5).max(0.).hypot((py.abs() - 0.5).max(0.));
                let blend = ramp(0.06, 0.34, d);
                let near = if blend < 1. {
                    self.color((x * 4 + 2) as i32, (y * 4 + 2) as i32)
                } else {
                    0
                };
                if blend == 0. {
                    pixels.push(near);
                    continue;
                }
                let radius = 0.108 + 0.21 * ramp(0.12, 1.02, d);
                let preference = ramp(0.10, 0.65, d);
                let scale = -0.5 / (radius * radius);
                let d2 = d * d;
                let mut sum = 0f32;
                let mut acc = [0f32; 3];
                for point in &samples {
                    let dx = point.x - px;
                    let dy = point.y - py;
                    let w = ((dx * dx + dy * dy - d2) * scale).exp()
                        * (1. + point.evidence_delta * preference);
                    acc[0] += point.color[0] * w;
                    acc[1] += point.color[1] * w;
                    acc[2] += point.color[2] * w;
                    sum += w;
                }
                let inv_sum = 1. / sum;
                let color = [acc[0] * inv_sum, acc[1] * inv_sum, acc[2] * inv_sum];
                let local = rgb(near).map(|c| c as f32);
                pixels.push(pack(std::array::from_fn(|k| {
                    (local[k] + (color[k] - local[k]) * blend)
                        .round()
                        .clamp(0., 255.) as i32
                })));
            }
        }
        pixels
    }

    fn corners(&self, profile: &super::matte::Profile) -> [i32; 4] {
        let p = self.perimeter();
        [(-0.5, -0.4), (0.5, -0.4), (-0.5, 0.4), (0.5, 0.4)].map(|(x, y)| {
            let c = weighted(&p, x, y, |d, s| (-5. * d).exp() * (0.15 + s));
            profile.blend(pack(c.map(|v| v.round() as i32)))
        })
    }
}

fn weighted(samples: &[Sample], x: f32, y: f32, weight: impl Fn(f32, f32) -> f32) -> Triple {
    let mut sum = 0.;
    let mut color = [0.; 3];
    for point in samples {
        let (dx, dy) = (point.x - x, point.y - y);
        let w = weight(dx * dx + dy * dy, point.support);
        for (k, c) in color.iter_mut().enumerate() {
            *c += point.color[k] * w;
        }
        sum += w;
    }
    color.map(|c| c / sum)
}

bridge!(field, |env,
                pixels: JIntArray,
                mask: JBooleanArray|
 -> jfloatArray {
    let bg = if mask.is_null() {
        Vec::new()
    } else {
        background(env, &mask)?
    };
    let f = Field::new(&source(env, &pixels)?, &bg);
    let array = env.new_float_array((GRID * GRID * 3) as i32)?;
    env.set_float_array_region(&array, 0, f.0.as_flattened())?;
    Ok(array.into_raw())
});

bridge!(fieldPixels, |env, f: JFloatArray| -> jintArray {
    let values: Vec<_> = Field::read(env, &f)?
        .0
        .into_iter()
        .map(|c| pack(c.map(|v| v as i32)))
        .collect();
    output(env, &values)
});

bridge!(fieldColor, |env, f: JFloatArray, x: i32, y: i32| -> i32 {
    if env.get_array_length(&f)? as usize != GRID * GRID * 3 {
        return Err("invalid color field".into());
    }
    let axis = |v: i32| ((v as f32 + 0.5) / CELL as f32 - 0.5).clamp(0., (GRID - 1) as f32);
    let (fx, fy) = (axis(x), axis(y));
    let (ix, iy) = (fx as usize, fy as usize);
    let ix1 = (ix + 1).min(GRID - 1);
    let iy1 = (iy + 1).min(GRID - 1);
    let mut c00 = [0f32; 3];
    let mut c10 = [0f32; 3];
    let mut c01 = [0f32; 3];
    let mut c11 = [0f32; 3];
    env.get_float_array_region(&f, ((iy * GRID + ix) * 3) as i32, &mut c00)?;
    if ix1 == ix {
        c10 = c00;
    } else {
        env.get_float_array_region(&f, ((iy * GRID + ix1) * 3) as i32, &mut c10)?;
    }
    if iy1 == iy {
        c01 = c00;
        c11 = c10;
    } else {
        env.get_float_array_region(&f, ((iy1 * GRID + ix) * 3) as i32, &mut c01)?;
        if ix1 == ix {
            c11 = c01;
        } else {
            env.get_float_array_region(&f, ((iy1 * GRID + ix1) * 3) as i32, &mut c11)?;
        }
    }
    let tx = fx - ix as f32;
    let ty = fy - iy as f32;
    Ok(pack(std::array::from_fn(|k| {
        let a = c00[k] + (c10[k] - c00[k]) * tx;
        let b = c01[k] + (c11[k] - c01[k]) * tx;
        (a + (b - a) * ty).round().clamp(0., 255.) as i32
    })))
});

bridge!(surround, |env, f: JFloatArray| -> jintArray {
    output(env, &Field::read(env, &f)?.surround())
});

bridge!(corners, |env,
                  f: JFloatArray,
                  ground: i32,
                  weight: f32|
 -> jintArray {
    output(
        env,
        &Field::read(env, &f)?.corners(&super::matte::Profile { ground, weight }),
    )
});
