//! Shared AMLL word motion. Each active row produces one flat buffer of
//! progress, peak intensity and five transform components per grapheme.
use super::motion::curve;
use jni::objects::{JFloatArray, JLongArray};

fn base(start: i64, end: i64, now: i64, timed: bool, multiplier: f32) -> (f32, f32) {
    if !timed {
        return (1., 0.);
    }
    let duration = end.saturating_sub(start).max(1) as f32;
    let elapsed = now.saturating_sub(start) as f32;
    (
        (elapsed / duration).clamp(0., 1.),
        0.05 * multiplier * curve([0., 0., 0.58, 1.], elapsed / duration.max(1000.)),
    )
}
fn strength(v: f32) -> f32 {
    if v > 1. {
        v.sqrt()
    } else {
        v.powi(3)
    }
}

fn render(words: &[i64], now: i64, bg: bool, output: &mut Vec<f32>) -> crate::Result<()> {
    let mult = if bg { 2. } else { 1. };
    for (index, w) in words.as_chunks::<6>().0.iter().enumerate() {
        let (start, end, timed) = (w[0], w[1], w[2] != 0);
        let (progress, lift) = base(start, end, now, timed, mult);
        let duration = end.saturating_sub(start).max(1) as f32;
        let emphasize = timed && duration >= 1000. && w[3] != 0;
        let last = index + 1 == words.len() / 6;
        let count = usize::try_from(w[4])?;
        if count > 4_000_000 {
            return Err("invalid glyph count".into());
        }
        let anchor = w[5].max(1) as f32;
        let amount = (strength(duration / 2000.) * 0.6 * if last { 1.6 } else { 1. }).min(1.2);
        let blur = if emphasize {
            (strength(duration / 3000.) * 0.5 * if last { 1.5 } else { 1. }).min(0.8)
        } else {
            0.
        };
        let span = duration * if last { 1.2 } else { 1. };
        output.extend([progress, blur]);
        for character in 0..count {
            if !emphasize {
                output.extend([lift, 1., 0., 0., 0.]);
                continue;
            }
            let t = now.saturating_sub(start) as f32 - span / 2.5 / anchor * character as f32;
            let p = (t / span).clamp(0., 1.);
            let pulse = if p < 0.5 {
                curve([0.2, 0.4, 0.58, 1.], p * 2.)
            } else {
                1. - curve([0.3, 0., 0.58, 1.], (p - 0.5) * 2.)
            };
            let floating = (((t + 400.) / (span * 1.4)).clamp(0., 1.) * std::f32::consts::PI).sin();
            output.extend([
                lift + floating * 0.05 * mult + pulse * 0.025 * amount,
                1. + pulse * 0.1 * amount,
                -pulse * 0.03 * amount * (count as f32 / 2. - character as f32),
                pulse * blur,
                (blur * 0.3).min(0.3),
            ]);
        }
    }
    Ok(())
}
bridge!(words, |env,
                input: JLongArray,
                now: i64,
                bg: u8,
                output: JFloatArray|
 -> () {
    let mut words = vec![0; env.get_array_length(&input)? as usize];
    env.get_long_array_region(&input, 0, &mut words)?;
    let len = env.get_array_length(&output)? as usize;
    let mut values = Vec::with_capacity(len);
    let expected = words.as_chunks::<6>().0.iter().try_fold(0usize, |n, w| {
        n.checked_add(2)?
            .checked_add(usize::try_from(w[4]).ok()?.checked_mul(5)?)
    });
    if expected != Some(len) {
        return Err("word frame layout mismatch".into());
    }
    render(&words, now, bg != 0, &mut values)?;
    env.set_float_array_region(&output, 0, &values)?;
    Ok(())
});
bridge!(annotation, |env,
                     parts: JLongArray,
                     now: i64,
                     bg: u8|
 -> i64 {
    let mut data = vec![0; env.get_array_length(&parts)? as usize];
    env.get_long_array_region(&parts, 0, &mut data)?;
    let (mut progress, mut lift) = (0f32, 0f32);
    for part in data.as_chunks::<6>().0 {
        let (p, y) = base(
            part[0],
            part[1],
            now,
            part[2] != 0,
            if bg != 0 { 2. } else { 1. },
        );
        let [from, to, weight] = [part[3], part[4], part[5]].map(|v| f32::from_bits(v as u32));
        progress += ((p - from) / (to - from).max(0.0001)).clamp(0., 1.) * weight;
        lift += y * weight;
    }
    Ok(((progress.clamp(0., 1.).to_bits() as i64) << 32) | lift.to_bits() as i64)
});
