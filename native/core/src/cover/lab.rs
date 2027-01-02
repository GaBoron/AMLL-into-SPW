// SPDX-License-Identifier: MIT
// Oklab conversion matrices: Copyright (c) 2020 Björn Ottosson.
// https://bottosson.github.io/posts/oklab/ (2021-01-25 matrices).
use super::*;
use std::sync::LazyLock;

#[derive(Clone, Copy, Default)]
pub(super) struct Lab(pub f64, pub f64, pub f64);

pub(super) static LINEAR_F64: LazyLock<[f64; 256]> = LazyLock::new(|| {
    std::array::from_fn(|i| {
        let v = i as f64 / 255.;
        if v <= 0.04045 {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).powf(2.4)
        }
    })
});

#[inline]
pub(super) fn linear(c: i32) -> f64 {
    if (0..256).contains(&c) {
        LINEAR_F64[c as usize]
    } else {
        let v = c as f64 / 255.;
        if v <= 0.04045 {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).powf(2.4)
        }
    }
}
pub(super) fn encode(v: f64) -> i32 {
    let x = v.clamp(0., 1.);
    let c = if x <= 0.0031308 {
        x * 12.92
    } else {
        1.055 * x.powf(1. / 2.4) - 0.055
    };
    (c * 255.).round() as i32
}
impl Lab {
    pub fn from(c: i32) -> Self {
        let [r, g, b] = rgb(c).map(linear);
        let l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).cbrt();
        let m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).cbrt();
        let s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).cbrt();
        Lab(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    pub fn chroma(self) -> f64 {
        self.1.hypot(self.2)
    }

    /// When out of gamut, reduce chroma on the same hue ray.
    pub fn color(self, lightness: f64, chroma: f64) -> i32 {
        let level = lightness.clamp(0., 1.);
        let original = self.chroma();
        let convert = |v: f64| {
            let t = if original > 1e-7 { v / original } else { 0. };
            let (a, b) = (self.1 * t, self.2 * t);
            let l = (level + 0.3963377774 * a + 0.2158037573 * b).powi(3);
            let m = (level - 0.1055613458 * a - 0.0638541728 * b).powi(3);
            let s = (level - 0.0894841775 * a - 1.2914855480 * b).powi(3);
            [
                4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
                -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
                -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
            ]
        };
        let in_gamut = |v: [f64; 3]| v.iter().all(|c| (-1e-7..=1.0000001).contains(c));
        let mut hi = chroma.max(0.);
        let mut result = convert(hi);
        if !in_gamut(result) {
            let mut lo = 0.;
            for _ in 0..18 {
                let mid = (lo + hi) * 0.5;
                if in_gamut(convert(mid)) {
                    lo = mid
                } else {
                    hi = mid
                }
            }
            result = convert(lo);
        }
        pack(result.map(encode))
    }
}
