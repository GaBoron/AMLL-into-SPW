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

    // Transpose while writing. Both the horizontal and vertical passes can
    // then read contiguous rows, including the fractional edge samples.
    fn pass(&self, src: &[f32], dst: &mut [f32], width: usize, height: usize) {
        for (y, row) in src.chunks_exact(width).enumerate() {
            let mut sum = row.iter().take(self.radius + 1).sum::<f32>();
            for x in 0..width {
                let left = if x > self.radius {
                    row[x - self.radius - 1]
                } else {
                    0.
                };
                let right = row.get(x + self.radius + 1).copied().unwrap_or(0.);
                dst[x * height + y] = (sum + self.tail * (left + right)) * self.normalization;
                sum += right;
                if x >= self.radius {
                    sum -= row[x - self.radius];
                }
            }
        }
    }
}

#[derive(Default)]
struct Buffers {
    input: Vec<i8>,
    first: Vec<f32>,
    second: Vec<f32>,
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
        self.second.resize(w * h, 0.);
        if scale == 1 {
            for (value, &alpha) in self.first.iter_mut().zip(&self.input) {
                *value = f32::from(alpha as u8);
            }
        } else {
            // Average full footprints before decimation. Missing texels are transparent.
            for (y, rows) in self.input.chunks(width * scale).enumerate() {
                for x in 0..w {
                    let start = x * scale;
                    let end = (start + scale).min(width);
                    let sum = rows
                        .chunks_exact(width)
                        .flat_map(|row| &row[start..end])
                        .map(|&v| u32::from(v as u8))
                        .sum::<u32>();
                    self.first[y * w + x] = sum as f32 / (scale * scale) as f32;
                }
            }
        }
        if sigma > 0. {
            let kernel = Kernel::new(sigma, scale);
            for _ in 0..3 {
                kernel.pass(&self.first, &mut self.second, w, h);
                kernel.pass(&self.second, &mut self.first, h, w);
            }
        }
        // Skia consumes premultiplied white RGBA_F16. Preserve weak gradients
        // all the way to the renderer, with one JNI transfer per mask.
        self.output.resize(w * h * 8, 0);
        let (pixels, _) = self.output.as_chunks_mut::<8>();
        for (pixel, &value) in pixels.iter_mut().zip(&self.first) {
            let [a, b] = f16::from_f32((value / 255.).clamp(0., 1.)).to_ne_bytes();
            *pixel = [a, b, a, b, a, b, a, b];
        }
        Ok(&self.output)
    }
}

static BUFFERS: Store<Buffers> = Store::new();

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
