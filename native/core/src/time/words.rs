//! Shared AMLL word motion. Each active row keeps its parsed layout and reuses
//! one flat buffer laid out as `[progresses..., peak_glows..., transforms...]`.
use super::motion::curve;
use crate::handles::Store;
use jni::objects::{JFloatArray, JLongArray};

const MAX_GLYPHS_PER_WORD: usize = 4_000_000;

fn base_with_duration(
    start: i64,
    duration: f32,
    now: i64,
    timed: bool,
    multiplier: f32,
) -> (f32, f32) {
    if !timed {
        return (1., 0.);
    }
    let elapsed = now.saturating_sub(start) as f32;
    (
        (elapsed / duration).clamp(0., 1.),
        0.05 * multiplier * curve([0., 0., 0.58, 1.], elapsed / duration.max(1000.)),
    )
}

fn base(start: i64, end: i64, now: i64, timed: bool, multiplier: f32) -> (f32, f32) {
    if !timed {
        return (1., 0.);
    }
    let duration = end.saturating_sub(start).max(1) as f32;
    base_with_duration(start, duration, now, true, multiplier)
}

fn strength(v: f32) -> f32 {
    if v > 1. {
        v.sqrt()
    } else {
        v.powi(3)
    }
}

struct WordSpec {
    start: i64,
    duration: f32,
    timed: bool,
    emphasize: bool,
    count: usize,
    amount: f32,
    blur: f32,
    blur_out: f32,
    span: f32,
    char_delay: f32,
    half_count: f32,
}

struct WordRow {
    words: Vec<WordSpec>,
    bg: bool,
    frame_len: usize,
    output: Vec<f32>,
}

impl WordRow {
    fn new(input: &[i64], bg: bool) -> crate::Result<Self> {
        if !input.len().is_multiple_of(6) {
            return Err("invalid word layout".into());
        }
        let word_count = input.len() / 6;
        let mut words = Vec::with_capacity(word_count);
        let mut frame_len = 0usize;
        for (index, w) in input.as_chunks::<6>().0.iter().enumerate() {
            let count = usize::try_from(w[4])?;
            if count > MAX_GLYPHS_PER_WORD {
                return Err("invalid glyph count".into());
            }
            frame_len = frame_len
                .checked_add(2)
                .and_then(|n| n.checked_add(count.checked_mul(5)?))
                .ok_or("word frame layout overflow")?;
            let start = w[0];
            let end = w[1];
            let timed = w[2] != 0;
            let emphasizable = w[3] != 0;
            let anchor = w[5].max(1) as f32;
            let duration = end.saturating_sub(start).max(1) as f32;
            let emphasize = timed && duration >= 1000. && emphasizable;
            let last = index + 1 == word_count;
            let amount = if emphasize {
                (strength(duration / 2000.) * 0.6 * if last { 1.6 } else { 1. }).min(1.2)
            } else {
                0.
            };
            let blur = if emphasize {
                (strength(duration / 3000.) * 0.5 * if last { 1.5 } else { 1. }).min(0.8)
            } else {
                0.
            };
            let span = duration * if last { 1.2 } else { 1. };
            words.push(WordSpec {
                start,
                duration,
                timed,
                emphasize,
                count,
                amount,
                blur,
                blur_out: (blur * 0.3).min(0.3),
                span,
                char_delay: span / 2.5 / anchor,
                half_count: count as f32 / 2.,
            });
        }
        Ok(Self {
            words,
            bg,
            frame_len,
            output: vec![0.; frame_len],
        })
    }

    fn render(&mut self, now: i64, include_transforms: bool) -> &[f32] {
        let word_count = self.words.len();
        if !include_transforms {
            for (index, w) in self.words.iter().enumerate() {
                self.output[index] = if !w.timed {
                    1.
                } else {
                    (now.saturating_sub(w.start) as f32 / w.duration).clamp(0., 1.)
                };
            }
            return &self.output[..word_count];
        }
        let mult = if self.bg { 2. } else { 1. };
        let (progresses, rest) = self.output.split_at_mut(word_count);
        let (glows, transforms) = rest.split_at_mut(word_count);
        let mut cursor = 0;
        for (index, w) in self.words.iter().enumerate() {
            let (progress, lift) = base_with_duration(w.start, w.duration, now, w.timed, mult);
            progresses[index] = progress;
            glows[index] = w.blur;
            if !w.emphasize {
                for _ in 0..w.count {
                    transforms[cursor..cursor + 5].copy_from_slice(&[lift, 1., 0., 0., 0.]);
                    cursor += 5;
                }
                continue;
            }
            let base_elapsed = now.saturating_sub(w.start) as f32;
            let float_span = w.span * 1.4;
            for character in 0..w.count {
                let dst = &mut transforms[cursor..cursor + 5];
                cursor += 5;
                let t = base_elapsed - w.char_delay * character as f32;
                let p = (t / w.span).clamp(0., 1.);
                let pulse = if p <= 0. || p >= 1. {
                    0.
                } else if p < 0.5 {
                    curve([0.2, 0.4, 0.58, 1.], p * 2.)
                } else {
                    1. - curve([0.3, 0., 0.58, 1.], (p - 0.5) * 2.)
                };
                let floating = if t <= -400. || t + 400. >= float_span {
                    0.
                } else {
                    (((t + 400.) / float_span) * std::f32::consts::PI).sin()
                };
                dst.copy_from_slice(&[
                    lift + floating * 0.05 * mult + pulse * 0.025 * w.amount,
                    1. + pulse * 0.1 * w.amount,
                    -pulse * 0.03 * w.amount * (w.half_count - character as f32),
                    pulse * w.blur,
                    w.blur_out,
                ]);
            }
        }
        &self.output
    }
}

static WORD_ROWS: Store<WordRow> = Store::new();

bridge!(createWords, |env, input: JLongArray, bg: u8| -> i64 {
    let mut words = vec![0; env.get_array_length(&input)? as usize];
    if !words.is_empty() {
        env.get_long_array_region(&input, 0, &mut words)?;
    }
    WORD_ROWS.insert(WordRow::new(&words, bg != 0)?)
});
bridge!(dropWords, |_env, id: i64| -> () { WORD_ROWS.remove(id) });
bridge!(words, |env,
                id: i64,
                now: i64,
                include_transforms: u8,
                output: JFloatArray|
 -> () {
    let len = env.get_array_length(&output)? as usize;
    WORD_ROWS.with(id, |row| {
        if len != row.frame_len {
            return Err("word frame layout mismatch".into());
        }
        let values = row.render(now, include_transforms != 0);
        if !values.is_empty() {
            env.set_float_array_region(&output, 0, values)?;
        }
        Ok(())
    })
});
bridge!(annotation, |env,
                     parts: JLongArray,
                     now: i64,
                     bg: u8|
 -> i64 {
    let len = env.get_array_length(&parts)? as usize;
    let mut stack = [0i64; 64];
    let mut heap = Vec::new();
    let data: &mut [i64] = if len <= stack.len() {
        &mut stack[..len]
    } else {
        heap.resize(len, 0);
        &mut heap
    };
    if len > 0 {
        env.get_long_array_region(&parts, 0, data)?;
    }
    let mult = if bg != 0 { 2. } else { 1. };
    let (mut progress, mut lift) = (0f32, 0f32);
    for part in data.as_chunks::<6>().0 {
        let (p, y) = base(part[0], part[1], now, part[2] != 0, mult);
        let [from, to, weight] = [part[3], part[4], part[5]].map(|v| f32::from_bits(v as u32));
        progress += ((p - from) / (to - from).max(0.0001)).clamp(0., 1.) * weight;
        lift += y * weight;
    }
    Ok(((progress.clamp(0., 1.).to_bits() as i64) << 32) | lift.to_bits() as i64)
});

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reuses_output_buffer_and_matches_progress_only_mode() {
        let input = [
            0, 2000, 1, 1, 2, 2, // emphasized long word
            2000, 3000, 1, 0, 3, 3, // short plain word
        ];
        let mut row = WordRow::new(&input, false).unwrap();
        let buffer_ptr = row.output.as_ptr();
        let capacity = row.output.capacity();

        let partial = row.render(1000, false).to_vec();
        assert_eq!(partial, vec![0.5, 0.0]);
        assert_eq!(row.output.as_ptr(), buffer_ptr);
        assert_eq!(row.output.capacity(), capacity);

        let full = row.render(1000, true).to_vec();
        assert_eq!(full.len(), 2 * 2 + (2 + 3) * 5);
        assert_eq!(&full[..2], partial.as_slice());
        assert!(full[2] > 0.);
        assert_eq!(full[3], 0.);
        assert_eq!(row.output.as_ptr(), buffer_ptr);
        assert_eq!(row.output.capacity(), capacity);

        let later = row.render(3500, false).to_vec();
        assert_eq!(later, vec![1.0, 1.0]);
        assert_eq!(row.output.as_ptr(), buffer_ptr);
    }

    #[test]
    fn rejects_invalid_word_layouts() {
        assert!(WordRow::new(&[0, 1, 2], false).is_err());
        assert!(WordRow::new(&[0, 1000, 1, 0, -1, 1], false).is_err());
        assert!(
            WordRow::new(&[0, 1000, 1, 0, (MAX_GLYPHS_PER_WORD + 1) as i64, 1], false).is_err()
        );
    }
}
