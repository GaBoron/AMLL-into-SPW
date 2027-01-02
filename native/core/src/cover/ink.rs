//! Choose a common foreground for multiple regions and preserve hues when
//! local tone compression is required to keep controls readable.
use super::lab::{encode, Lab, LINEAR_F64};
use super::*;
use jni::{
    objects::{JDoubleArray, JFloatArray, JObjectArray},
    sys::jdoubleArray,
};

const WHITE: i32 = -1;
const READABLE: f64 = 4.5;
const SAFE: f64 = 4.58;
const DISTINCT: f64 = 0.024;
const SOFT: f64 = 0.012;

#[inline]
fn luminance(c: i32) -> f64 {
    let [r, g, b] = rgb(c).map(|v| LINEAR_F64[v as usize]);
    0.2126 * r + 0.7152 * g + 0.0722 * b
}
fn contrast(a: f64, b: f64) -> f64 {
    (a.max(b) + 0.05) / (a.min(b) + 0.05)
}
fn average(samples: &[i32]) -> i32 {
    let mut sums = [0i64; 3];
    for &c in samples {
        for (k, v) in rgb(c).into_iter().enumerate() {
            sums[k] += i64::from(v);
        }
    }
    pack(sums.map(|v| (v / samples.len().max(1) as i64) as i32))
}
fn mix(a: i32, b: i32, t: f64) -> i32 {
    let (u, v) = (rgb(a), rgb(b));
    pack(std::array::from_fn(|k| {
        (u[k] as f64 + (v[k] - u[k]) as f64 * t).round() as i32
    }))
}

#[derive(Clone, Copy)]
struct Tone {
    darken: bool,
    knee: f64,
    compression: f64,
}
impl Tone {
    fn level(self, x: f64) -> f64 {
        let v = if self.darken { x } else { 1. - x };
        let d = (v - self.knee).max(0.);
        let y = v - d + d / (1. + self.compression * d);
        if self.darken {
            y
        } else {
            1. - y
        }
    }
    fn color(self, c: i32) -> i32 {
        let value = luminance(c);
        let mapped = self.level(value);
        if (mapped - value).abs() < 1e-8 {
            return c;
        }
        let channels = rgb(c).map(|c| LINEAR_F64[c as usize]);
        let peak = channels.into_iter().fold(0., f64::max);
        let scale = if self.darken {
            mapped / value
        } else {
            ((mapped + 0.025) / (value + 0.025)).min((1. - mapped) / (peak - value).max(1e-5))
        };
        pack(channels.map(|x| encode(mapped + (x - value) * scale)))
    }
    fn cost(self, regions: &[Vec<(f64, f64)>], guide: &[(f64, f64)]) -> f64 {
        let difference = |(v, cbrt_v): (f64, f64)| (self.level(v).cbrt() - cbrt_v).abs();
        let reading = regions
            .iter()
            .map(|region| region.iter().copied().map(difference).sum::<f64>() / region.len() as f64)
            .sum::<f64>()
            / regions.len() as f64;
        let surround =
            guide.iter().copied().map(difference).sum::<f64>() / guide.len().max(1) as f64;
        reading + surround * 0.85
    }
}

#[derive(Clone, Copy)]
struct Range(f64, f64);
impl Range {
    fn against(self, c: i32) -> f64 {
        let x = luminance(c);
        if x <= self.0 {
            contrast(x, self.0)
        } else if x >= self.1 {
            contrast(x, self.1)
        } else {
            1.
        }
    }
    fn accent(self, hues: &[Lab], dark: bool, ratio: f64, min: f64) -> Option<i32> {
        if self.against(if dark { BLACK } else { WHITE }) < ratio {
            return None;
        }
        for &lab in hues {
            let c = lab.chroma();
            for step in 0..=36 {
                let level = if dark {
                    0.42 - step as f64 * 0.012
                } else {
                    0.82 + step as f64 * 0.005
                };
                for chroma in [c, c * 0.65, (c * 0.35).max(min)] {
                    let color = lab.color(level, chroma);
                    if self.against(color) >= ratio && Lab::from(color).chroma() >= min {
                        return Some(color);
                    }
                }
            }
        }
        None
    }
    fn foreground(self, hues: &[Lab]) -> i32 {
        let dark = contrast(0., self.0) >= contrast(1., self.1);
        for &hue in hues {
            for ratio in [5.5, 4.55] {
                for polarity in [dark, !dark] {
                    if let Some(c) = self.accent(&[hue], polarity, ratio, DISTINCT) {
                        return c;
                    }
                }
            }
        }
        for min in [DISTINCT, SOFT] {
            for polarity in [dark, !dark] {
                if let Some(c) = self.accent(hues, polarity, READABLE, min) {
                    return c;
                }
            }
        }
        if dark {
            BLACK
        } else {
            WHITE
        }
    }
    fn correction(self, darken: bool, hues: &[Lab]) -> Tone {
        let neutral = if darken {
            1.05 / SAFE - 0.05
        } else {
            SAFE * 0.05 - 0.05
        };
        let extra = if darken {
            neutral - 0.018
        } else {
            neutral + 0.024
        };
        let boundary = Range(extra, extra)
            .accent(hues, !darken, SAFE, DISTINCT)
            .map_or(neutral, |c| {
                if darken {
                    (luminance(c) + 0.05) / SAFE - 0.05
                } else {
                    (luminance(c) + 0.05) * SAFE - 0.05
                }
            });
        let limit = if darken { boundary } else { 1. - boundary };
        let peak = if darken { self.1 } else { 1. - self.0 };
        let knee = limit - 0.045;
        let compression = if peak > limit {
            1. / (limit - knee) - 1. / (peak - knee)
        } else {
            0.
        };
        Tone {
            darken,
            knee,
            compression,
        }
    }
}

fn rails(primary: i32, backdrop: &[i32], tone: Option<Tone>) -> [i32; 2] {
    let level = luminance(primary);
    let mut colors = backdrop.to_vec();
    colors.sort_by(|&a, &b| luminance(a).total_cmp(&luminance(b)));
    let last = colors.len() - 1;
    let trim = last / 25;
    let base = colors[if level < 0.5 { trim } else { last - trim }];
    let surface = tone.map_or(base, |t| t.color(base));
    let value = luminance(surface);
    [1.45, 1.65].map(|min| {
        let mut best = surface;
        let mut score = 0.;
        for i in 1..=64 {
            let color = mix(surface, primary, i as f64 / 64.);
            let l = luminance(color);
            let current = (contrast(l, value) / min).min(contrast(l, level) / 2.7);
            if current >= 1. {
                return color;
            }
            if current > score {
                best = color;
                score = current;
            }
        }
        best
    })
}
fn palette(
    regions: &[Vec<i32>],
    hues: &[Lab],
    adjust: bool,
    rail: &[i32],
    guide: &[i32],
) -> Result<([i32; 6], Option<Tone>)> {
    if regions.is_empty() || regions.iter().any(Vec::is_empty) {
        return Err("missing backdrop region".into());
    }
    let mut raw = Range(1., 0.);
    let mut levels = Vec::new();
    for region in regions {
        let mut samples: Vec<_> = region.iter().copied().map(luminance).collect();
        samples.sort_unstable_by(f64::total_cmp);
        let last = samples.len() - 1;
        let trim = last / 40;
        raw.0 = raw.0.min(samples[trim]);
        raw.1 = raw.1.max(samples[last - trim]);
        levels.push(samples);
    }
    let tone = if adjust && raw.against(raw.foreground(&[])) < READABLE {
        let shade = raw.correction(true, hues);
        let lift = raw.correction(false, hues);
        let region_cbrts: Vec<Vec<(f64, f64)>> = levels
            .iter()
            .map(|r| r.iter().map(|&v| (v, v.cbrt())).collect())
            .collect();
        let guide_cbrts: Vec<(f64, f64)> = guide
            .iter()
            .map(|&c| {
                let l = luminance(c);
                (l, l.cbrt())
            })
            .collect();
        Some(
            if shade.cost(&region_cbrts, &guide_cbrts) <= lift.cost(&region_cbrts, &guide_cbrts) {
                shade
            } else {
                lift
            },
        )
    } else {
        None
    };
    let range = tone.map_or(raw, |t| Range(t.level(raw.0), t.level(raw.1)));
    let primary = range.foreground(hues);
    let dark = luminance(primary) < 0.5;
    let colors: Vec<_> = regions.iter().flatten().copied().collect();
    let mean = average(&colors);
    let background = tone.map_or(mean, |t| t.color(mean));
    let secondary = (1..=7)
        .rev()
        .map(|i| mix(primary, background, i as f64 * 0.04))
        .find(|&c| range.against(c) >= READABLE)
        .unwrap_or(primary);
    let family = Lab::from(primary);
    let family = if family.chroma() >= SOFT {
        Some(family)
    } else {
        hues.first().copied()
    };
    let bubble = family.map_or_else(
        || pack([if dark { 37 } else { 237 }; 3]),
        |lab| lab.color(if dark { 0.24 } else { 0.94 }, lab.chroma().min(0.045)),
    );
    let text = if contrast(0., luminance(bubble)) >= contrast(1., luminance(bubble)) {
        BLACK
    } else {
        WHITE
    };
    let [track, spectrum] = rails(primary, if rail.is_empty() { &colors } else { rail }, tone);
    Ok(([primary, secondary, track, spectrum, bubble, text], tone))
}

fn add_hue(palette: &mut Vec<Lab>, lab: Lab) {
    let c = lab.chroma();
    if c < 0.018
        || palette
            .iter()
            .any(|x| x.1 * lab.1 + x.2 * lab.2 > 0.99 * x.chroma() * c)
    {
        return;
    }
    let scale = c.clamp(0.06, 0.125) / c;
    palette.push(Lab(lab.0, lab.1 * scale, lab.2 * scale));
}
fn families(accent: i32, bg: &[i32]) -> Vec<Lab> {
    let a = Lab::from(accent);
    let b = Lab::from(average(bg));
    let mut out = Vec::new();
    if a.1 * b.1 + a.2 * b.2 > 0.5 * a.chroma() * b.chroma() {
        add_hue(
            &mut out,
            Lab(0.5, 0.45 * a.1 + 0.55 * b.1, 0.45 * a.2 + 0.55 * b.2),
        );
    }
    add_hue(&mut out, a);
    add_hue(&mut out, b);
    if let Some((c, _)) = bg
        .iter()
        .rev()
        .copied()
        .map(|px| {
            let lab = Lab::from(px);
            (lab, lab.chroma())
        })
        .max_by(|a, b| a.1.total_cmp(&b.1))
    {
        add_hue(&mut out, c);
    }
    let base = out
        .first()
        .copied()
        .unwrap_or_else(|| Lab::from(BLACK | 0x496b83));
    add_hue(&mut out, base);
    let scale = base.chroma().min(0.075) / base.chroma();
    for angle in [-30f64, 30., 150., -150.] {
        let (s, c) = angle.to_radians().sin_cos();
        add_hue(
            &mut out,
            Lab(
                base.0,
                (base.1 * c - base.2 * s) * scale,
                (base.1 * s + base.2 * c) * scale,
            ),
        );
    }
    out
}

fn doubles(env: &JNIEnv, values: &[f64]) -> Result<jdoubleArray> {
    let result = env.new_double_array(values.len().try_into()?)?;
    env.set_double_array_region(&result, 0, values)?;
    Ok(result.into_raw())
}
fn layers(env: &mut JNIEnv, input: &JObjectArray) -> Result<Vec<Vec<i32>>> {
    let mut output = Vec::new();
    for i in 0..env.get_array_length(input)? {
        let item = env.get_object_array_element(input, i)?;
        let data = env.auto_local(JIntArray::from(item));
        output.push(ints(env, &data)?);
    }
    Ok(output)
}

bridge!(inkLevel, |_env, color: i32| -> f64 { Ok(luminance(color)) });

bridge!(inkContrast, |_env, a: f64, b: f64| -> f64 {
    Ok(contrast(a, b))
});

bridge!(toneLevel, |_env,
                    dark: u8,
                    knee: f64,
                    compression: f64,
                    value: f64|
 -> f64 {
    Ok(Tone {
        darken: dark != 0,
        knee,
        compression,
    }
    .level(value))
});

bridge!(toneColor, |_env,
                    dark: u8,
                    knee: f64,
                    compression: f64,
                    value: i32|
 -> i32 {
    Ok(Tone {
        darken: dark != 0,
        knee,
        compression,
    }
    .color(value))
});

bridge!(oklab, |env, color: i32| -> jdoubleArray {
    let Lab(l, a, b) = Lab::from(color);
    doubles(env, &[l, a, b])
});

bridge!(inkHues, |env, accent: i32, bg: JIntArray| -> jdoubleArray {
    let data: Vec<_> = families(accent, &ints(env, &bg)?)
        .into_iter()
        .flat_map(|Lab(l, a, b)| [l, a, b])
        .collect();
    doubles(env, &data)
});

bridge!(inkPalette, |env,
                     regions: JObjectArray,
                     hues: JDoubleArray,
                     adjust: u8,
                     rail: JIntArray,
                     guide: JIntArray|
 -> jdoubleArray {
    let regions = layers(env, &regions)?;
    let mut colors = vec![0.; env.get_array_length(&hues)? as usize];
    env.get_double_array_region(hues, 0, &mut colors)?;
    let families: Vec<_> = colors
        .as_chunks::<3>()
        .0
        .iter()
        .map(|c| Lab(c[0], c[1], c[2]))
        .collect();
    let (ink, tone) = palette(
        &regions,
        &families,
        adjust != 0,
        &ints(env, &rail)?,
        &ints(env, &guide)?,
    )?;
    let mut result = ink.map(f64::from).to_vec();
    if let Some(t) = tone {
        result.extend([if t.darken { 1. } else { 0. }, t.knee, t.compression]);
    }
    doubles(env, &result)
});

bridge!(blend, |env,
                samples: JObjectArray,
                weights: JFloatArray|
 -> jintArray {
    let stack = layers(env, &samples)?;
    let mut values = vec![0.; env.get_array_length(&weights)? as usize];
    env.get_float_array_region(weights, 0, &mut values)?;
    if stack.len() != values.len()
        || stack.is_empty()
        || stack.iter().any(|v| v.len() != stack[0].len())
    {
        return Err("unmatched artwork layers".into());
    }
    let mut result = Vec::with_capacity(stack[0].len());
    for i in 0..stack[0].len() {
        let mut sum = [0f32; 3];
        for (v, w) in stack.iter().zip(&values) {
            for (k, c) in rgb(v[i]).into_iter().enumerate() {
                sum[k] += c as f32 * w;
            }
        }
        result.push(pack(sum.map(|c| c.round().clamp(0., 255.) as i32)));
    }
    output(env, &result)
});
