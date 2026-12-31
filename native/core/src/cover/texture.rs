use super::field::{background, Field};
use super::*;
use jni::objects::{JBooleanArray, JFloatArray};
use std::sync::LazyLock;

const PLATE: usize = 160;
const STEPS: usize = 8192;
type Signal = [f32; 4];
static LINEAR: LazyLock<[f32; 256]> =
    LazyLock::new(|| std::array::from_fn(|i| lab::linear(i as i32) as f32));
static ENCODE: LazyLock<Vec<i32>> = LazyLock::new(|| {
    (0..=STEPS)
        .map(|i| lab::encode(i as f64 / STEPS as f64))
        .collect()
});

fn blur(input: &[Signal], output: &mut [Signal], radius: usize, pitch: usize) {
    let normalizer = 1. / (2 * radius + 1) as f32;
    for line in 0..PLATE {
        let origin = line * (PLATE / pitch);
        let mut sum = [0.; 4];
        for i in 0..=radius {
            for (k, c) in sum.iter_mut().enumerate() {
                *c += input[origin + i * pitch][k];
            }
        }
        for i in 0..PLATE {
            let at = origin + i * pitch;
            output[at] = sum.map(|c| c * normalizer);
            if i >= radius {
                for (k, c) in sum.iter_mut().enumerate() {
                    *c -= input[at - radius * pitch][k];
                }
            }
            if i + radius + 1 < PLATE {
                for (k, c) in sum.iter_mut().enumerate() {
                    *c += input[at + (radius + 1) * pitch][k];
                }
            }
        }
    }
}

/// Cumulative normalized convolution in linear light. The outer pad has zero
/// initial weight, keeping the edge color stable across the blur pyramid.
fn ambient(p: &[i32], bg: &[u8], field: &Field) -> Vec<i32> {
    let mut plane = vec![[0.; 4]; PLATE * PLATE];
    for i in 0..p.len() {
        let at = (48 + (i / SIZE) / 2) * PLATE + 48 + (i % SIZE) / 2;
        let w = if bg[i] != 0 { 0.25 } else { 0.065 };
        for (k, c) in rgb(p[i]).iter().enumerate() {
            plane[at][k] += LINEAR[*c as usize] * w;
        }
        plane[at][3] += w;
    }
    let mut temp = vec![[0.; 4]; plane.len()];
    // Every level samples the same field coordinates. Keep the rounded colors
    // packed so the four passes share a single interpolation per texel.
    let backdrop: Vec<_> = (0..plane.len())
        .map(|i| field.color(32 + 2 * (i % PLATE) as i32, 32 + 2 * (i / PLATE) as i32))
        .collect();
    let mut out = Vec::with_capacity(plane.len() * 4);
    for (level, radius) in [4, 7, 13, 20].into_iter().enumerate() {
        for _ in 0..3 {
            blur(&plane, &mut temp, radius, 1);
            blur(&temp, &mut plane, radius, PLATE);
        }
        let prior = 0.011 + 0.014 * level as f32;
        for (c, &color) in plane.iter().zip(&backdrop) {
            let background = rgb(color);
            let scale = 1. / (c[3] + prior);
            out.push(pack(std::array::from_fn(|k| {
                let linear = (c[k] + LINEAR[background[k] as usize] * prior) * scale;
                ENCODE[((linear * STEPS as f32).round() as usize).min(STEPS)]
            })));
        }
    }
    out
}

bridge!(ambientAtlas, |env,
                       pixels: JIntArray,
                       mask: JBooleanArray,
                       f: JFloatArray|
 -> jintArray {
    output(
        env,
        &ambient(
            &source(env, &pixels)?,
            &background(env, &mask)?,
            &Field::read(env, &f)?,
        ),
    )
});

/// Estimate fine grain independently for each screen-space edge. A sharp
/// one-directional discontinuity is a contour, not reusable texture.
fn adaptive(p: &[i32], bg: &[u8]) -> Vec<i32> {
    let luminance: Vec<_> = p
        .iter()
        .map(|&v| {
            let [r, g, b] = rgb(v).map(|c| c as f32);
            0.2126 * r + 0.7152 * g + 0.0722 * b
        })
        .collect();
    let mut out = Vec::new();
    for s in 0..4 {
        let at = |d, i: i32| side(s, d, i.clamp(0, (SIZE - 1) as i32) as usize);
        for i in 0..SIZE as i32 {
            let (mut energy, mut count) = (0., 0usize);
            for d in 2..=9 {
                for offset in i - 7..=i + 7 {
                    let center = at(d, offset);
                    if bg[center] == 0 {
                        continue;
                    }
                    let cross = luminance[at(d + 1, offset)] + luminance[at(d - 1, offset)]
                        - 2. * luminance[center];
                    let along = luminance[at(d, offset + 1)] + luminance[at(d, offset - 1)]
                        - 2. * luminance[center];
                    let variation = cross.abs().min(along.abs());
                    if variation < 34. {
                        energy += variation;
                        count += 1;
                    }
                }
            }
            let grain = ramp(1., 10., energy / count.max(1) as f32);
            let confidence = ramp(18., 88., count as f32);
            out.push(pack([
                (grain * 255.).round() as i32,
                (confidence * 255.).round() as i32,
                0,
            ]));
        }
    }
    out
}

bridge!(edgeAtlas, |env,
                    pixels: JIntArray,
                    mask: JBooleanArray|
 -> jintArray {
    output(
        env,
        &adaptive(&source(env, &pixels)?, &background(env, &mask)?),
    )
});

const TILE: usize = 24;
type Point = (usize, usize);
fn candidates(direction: usize) -> Vec<Point> {
    let edge = SIZE - TILE;
    let mut result = Vec::new();
    if direction.is_multiple_of(2) {
        for inset in [1, 7] {
            for i in (26..=edge - 26).step_by(7) {
                result.push(match direction {
                    0 => (edge - inset, i),
                    2 => (i, edge - inset),
                    4 => (inset, i),
                    _ => (i, inset),
                });
            }
        }
    } else {
        for x in (1..=19).step_by(6) {
            for y in (1..=19).step_by(6) {
                if x.min(y) > 7 {
                    continue;
                }
                result.push(match direction {
                    1 => (edge - x, edge - y),
                    3 => (x, edge - y),
                    5 => (x, y),
                    _ => (edge - x, y),
                });
            }
        }
    }
    result
}
fn cost(p: &[i32], (cx, cy): Point) -> f32 {
    let (mut changes, mut heavy, mut texture) = (0, 0, 0);
    for y in (2..TILE - 2).step_by(3) {
        for x in (2..TILE - 2).step_by(3) {
            let i = (cy + y) * SIZE + cx + x;
            let [a, b, c] = [p[i], p[i + 2], p[i + 2 * SIZE]].map(rgb);
            for k in 0..3 {
                let v = (a[k] - b[k]).abs() + (a[k] - c[k]).abs();
                changes += v;
                heavy += (v > 70) as i32;
                texture += (3..=24).contains(&v) as i32;
            }
        }
    }
    changes as f32 * 0.018 + heavy as f32 * 1.7 - texture as f32 * 0.25
}
fn detail(p: &[i32], x: usize, y: usize) -> i32 {
    let center = p[y * SIZE + x];
    let mut sum = [0; 3];
    let mut weight = 0;
    let offsets = |v: usize| [v.saturating_sub(3), v, (v + 3).min(SIZE - 1)];
    for i in offsets(y) {
        for j in offsets(x) {
            let neighbor = p[i * SIZE + j];
            let w = (42 - delta(neighbor, center)).max(0);
            for (k, c) in rgb(neighbor).iter().enumerate() {
                sum[k] += w * c;
            }
            weight += w;
        }
    }
    let c = rgb(center);
    pack(std::array::from_fn(|k| {
        let v = c[k] - (sum[k] + weight / 2) / weight;
        128 + v * 24 / (24 + v.abs())
    }))
}
fn material(p: &[i32]) -> Vec<i32> {
    let stride = TILE * 8;
    let mut result = vec![0; stride * TILE * 3];
    for direction in 0..8 {
        let mut patches: Vec<_> = candidates(direction)
            .into_iter()
            .map(|pt| (pt, cost(p, pt)))
            .collect();
        patches.sort_by(|a, b| a.1.total_cmp(&b.1));
        let mut selected = Vec::<Point>::new();
        for ((x, y), _) in patches {
            if selected
                .iter()
                .all(|&(i, j)| i.abs_diff(x) + j.abs_diff(y) >= TILE / 2)
            {
                selected.push((x, y));
            }
            if selected.len() == 3 {
                break;
            }
        }
        for row in 0..3 {
            let (x, y) = selected[row % selected.len()];
            for i in 0..TILE {
                for j in 0..TILE {
                    result[(row * TILE + i) * stride + direction * TILE + j] =
                        detail(p, x + j, y + i);
                }
            }
        }
    }
    result
}

bridge!(swatches, |env, pixels: JIntArray| -> jintArray {
    output(env, &material(&source(env, &pixels)?))
});
