// SPDX-License-Identifier: MIT
// https://bottosson.github.io/posts/oklab/ (2021-01-25 matrices).
// Oklab conversion matrices: Copyright (c) 2020 Björn Ottosson (MIT).
pub fn from_rgb(rgb: i32) -> [f64; 3] {
    let linear = |shift: u32| {
        let x = f64::from((rgb >> shift) & 255) / 255.0;
        if x <= 0.04045 {
            x / 12.92
        } else {
            ((x + 0.055) / 1.055).powf(2.4)
        }
    };
    let (r, g, b) = (linear(16), linear(8), linear(0));
    let l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).cbrt();
    let m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).cbrt();
    let s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).cbrt();
    [
        0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
        1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
        0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
    ]
}
pub fn to_rgb(a: f64, b: f64, l: f64, c: f64) -> i32 {
    let l = l.clamp(0.0, 1.0);
    let c = c.max(0.0);
    let original = a.hypot(b);
    let (da, db) = if original > 1e-7 {
        (a / original, b / original)
    } else {
        (0.0, 0.0)
    };
    let rgb = |amount: f64| {
        let a = da * amount;
        let b = db * amount;
        let x = (l + 0.3963377774 * a + 0.2158037573 * b).powi(3);
        let y = (l - 0.1055613458 * a - 0.0638541728 * b).powi(3);
        let z = (l - 0.0894841775 * a - 1.2914855480 * b).powi(3);
        [
            4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z,
            -1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z,
            -0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z,
        ]
    };
    let in_gamut = |v: [f64; 3]| v.iter().all(|x| (-1e-7..=1.0000001).contains(x));
    let mut value = rgb(c);
    if !in_gamut(value) {
        let (mut low, mut high) = (0.0, c);
        for _ in 0..18 {
            let middle = (low + high) / 2.0;
            if in_gamut(rgb(middle)) {
                low = middle;
            } else {
                high = middle;
            }
        }
        value = rgb(low);
    }
    let [r, g, b] = value.map(|x| {
        let x = x.clamp(0.0, 1.0);
        let y = if x <= 0.0031308 {
            x * 12.92
        } else {
            1.055 * x.powf(1.0 / 2.4) - 0.055
        };
        (y * 255.0).round().clamp(0.0, 255.0) as i32
    });
    (255 << 24) | (r << 16) | (g << 8) | b
}
