//! Worker-owned Gaussian approximation for static lyric masks.
use crate::{guard, handles::Store, Result};
use half::f16;
use jni::{
    objects::{JByteArray, JObject},
    sys::jbyteArray,
    JNIEnv,
};

struct Kernel {
    radius: usize,
    tail: f32,
    normalization: f32,
}

impl Kernel {
    fn new(sigma: f32, scale: usize) -> Self {
        // Subtract the variance of the anti-aliasing footprint, then distribute
        // the remainder over three box filters with fractional end taps.
        let area = (scale * scale) as f32;
        let variance = ((sigma * sigma - (area - 1.) / 12.) / (area * 3.)).max(0.);
        let radius = ((1. + 12. * variance).sqrt() - 1.) * 0.5;
        let radius = radius.floor();
        let span = radius * 2. + 1.;
        let square_sum = radius * (radius + 1.) * span / 3.;
        let tail = ((variance * span - square_sum) / (2. * ((radius + 1.).powi(2) - variance)))
            .clamp(0., 1.);
        Self {
            radius: radius as usize,
            tail,
            normalization: 1. / (span + tail * 2.),
        }
    }

    fn horizontal(&self, src: &[f32], dst: &mut [f32], width: usize) {
        let r = self.radius;
        let tail = self.tail;
        let norm = self.normalization;
        for (row, out) in src.chunks_exact(width).zip(dst.chunks_exact_mut(width)) {
            let mut sum = row.iter().take(r + 1).sum::<f32>();
            let left_end = (r + 1).min(width);
            let right_start = width.saturating_sub(r + 1);
            if left_end <= right_start {
                // Left ramp: x <= r, so left tap is 0 and right tap is in-bounds.
                for x in 0..left_end {
                    let right = row[x + r + 1];
                    out[x] = (sum + tail * right) * norm;
                    sum += right;
                    if x >= r {
                        sum -= row[x - r];
                    }
                }
                // Interior: both left and right taps are guaranteed in-bounds.
                for x in left_end..right_start {
                    let left = row[x - r - 1];
                    let right = row[x + r + 1];
                    out[x] = (sum + tail * (left + right)) * norm;
                    sum += right;
                    sum -= row[x - r];
                }
                // Right ramp: right tap is 0, left tap is in-bounds.
                for x in right_start..width {
                    let left = row[x - r - 1];
                    out[x] = (sum + tail * left) * norm;
                    sum -= row[x - r];
                }
            } else {
                for (x, pixel) in out.iter_mut().enumerate() {
                    let left = if x > r { row[x - r - 1] } else { 0. };
                    let right = row.get(x + r + 1).copied().unwrap_or(0.);
                    *pixel = (sum + tail * (left + right)) * norm;
                    sum += right;
                    if x >= r {
                        sum -= row[x - r];
                    }
                }
            }
        }
    }

    // Advance all columns together so both passes write contiguous rows.
    // Keep each column's add/subtract order identical to the horizontal pass.
    fn vertical(&self, src: &[f32], dst: &mut [f32], width: usize, scratch: &mut [f32]) {
        scratch.fill(0.);
        let (sums, zero) = scratch.split_at_mut(width);
        let sums = &mut sums[..width];
        let zero = &zero[..width];
        let height = src.len() / width;
        for y in 0..(self.radius + 1).min(height) {
            let row = &src[y * width..(y + 1) * width];
            for (sum, &value) in sums.iter_mut().zip(row) {
                *sum += value;
            }
        }
        let tail = self.tail;
        let norm = self.normalization;
        for (y, out) in dst.chunks_exact_mut(width).enumerate() {
            let top = y
                .checked_sub(self.radius + 1)
                .map_or(zero, |i| &src[i * width..(i + 1) * width]);
            let bottom = if y + self.radius + 1 < height {
                let i = y + self.radius + 1;
                &src[i * width..(i + 1) * width]
            } else {
                zero
            };
            let leaving = y
                .checked_sub(self.radius)
                .map_or(zero, |i| &src[i * width..(i + 1) * width]);
            let out = &mut out[..width];
            for x in 0..width {
                out[x] = (sums[x] + tail * (top[x] + bottom[x])) * norm;
                sums[x] += bottom[x];
                sums[x] -= leaving[x];
            }
        }
    }
}

#[derive(Default)]
struct Buffers {
    input: Vec<i8>,
    first: Vec<f32>,
    second: Vec<f32>,
    columns: Vec<f32>,
    output: Vec<u8>,
}

impl Buffers {
    fn apply(&mut self, width: usize, height: usize, scale: usize, sigma: f32) -> Result<&[u8]> {
        if !matches!(scale, 1 | 2 | 4)
            || !(0.0..=32.0).contains(&sigma)
            || width == 0
            || height == 0
            || width.checked_mul(height) != Some(self.input.len())
        {
            return Err("invalid lyric mask dimensions".into());
        }
        let w = width.div_ceil(scale);
        let h = height.div_ceil(scale);
        self.first.resize(w * h, 0.);
        if scale == 1 {
            for (value, &alpha) in self.first.iter_mut().zip(&self.input) {
                *value = f32::from(alpha as u8);
            }
        } else if scale == 2 {
            downsample::<2>(&self.input, &mut self.first, width);
        } else {
            downsample::<4>(&self.input, &mut self.first, width);
        }
        if sigma > 0. {
            let kernel = Kernel::new(sigma, scale);
            self.second.resize(w * h, 0.);
            self.columns.resize(w * 2, 0.);
            for _ in 0..3 {
                kernel.horizontal(&self.first, &mut self.second, w);
                kernel.vertical(&self.second, &mut self.first, w, &mut self.columns);
            }
        }
        // Skia consumes premultiplied white RGBA_F16. Preserve weak gradients
        // all the way to the renderer, with one JNI transfer per mask.
        self.output.resize(w * h * 8, 0);
        let (pixels, _) = self.output.as_chunks_mut::<8>();
        for (pixel, &value) in pixels.iter_mut().zip(&self.first) {
            let bits = u64::from(f16::from_f32((value / 255.).clamp(0., 1.)).to_bits());
            *pixel = (bits * 0x0001_0001_0001_0001u64).to_ne_bytes();
        }
        Ok(&self.output)
    }
}

// Each footprint sums at most 16 bytes, exactly representable in f32.
// Partial footprints retain the full divisor for transparent padding.
fn downsample<const SCALE: usize>(input: &[i8], dst: &mut [f32], width: usize) {
    let inv_area = 1. / (SCALE * SCALE) as f32;
    for (rows, out) in input
        .chunks(width * SCALE)
        .zip(dst.chunks_mut(width.div_ceil(SCALE)))
    {
        out.fill(0.);
        for row in rows.chunks_exact(width) {
            let (blocks, tail) = row.as_chunks::<SCALE>();
            for (pixel, block) in out.iter_mut().zip(blocks) {
                *pixel += block.iter().map(|&v| u32::from(v as u8)).sum::<u32>() as f32;
            }
            if !tail.is_empty() {
                out[blocks.len()] += tail.iter().map(|&v| u32::from(v as u8)).sum::<u32>() as f32;
            }
        }
        for pixel in out {
            *pixel *= inv_area;
        }
    }
}

static BUFFERS: Store<Buffers> = Store::new();

#[cfg(test)]
#[path = "../../../test/blur.rs"]
mod tests;

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeBlur_create(
    mut env: JNIEnv,
    _: JObject,
) -> i64 {
    guard(&mut env, |_| BUFFERS.insert(Buffers::default()))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeBlur_release(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) {
    guard(&mut env, |_| BUFFERS.remove(id))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeBlur_apply(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    alpha: JByteArray,
    width: i32,
    height: i32,
    scale: i32,
    sigma: f32,
) -> jbyteArray {
    guard(&mut env, |env| {
        let len = env.get_array_length(&alpha)? as usize;
        if len > 4 * 1024 * 1024 {
            return Err("lyric mask exceeds worker budget".into());
        }
        BUFFERS.with(id, |buffers| {
            buffers.input.resize(len, 0);
            env.get_byte_array_region(&alpha, 0, &mut buffers.input)?;
            let rgba = buffers.apply(width as usize, height as usize, scale as usize, sigma)?;
            Ok(env.byte_array_from_slice(rgba)?.into_raw())
        })
    })
}
