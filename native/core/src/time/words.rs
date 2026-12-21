//! Shared AMLL word motion. Each active row keeps its parsed layout and reuses
//! one flat buffer laid out as `[progresses..., peak_glows..., transforms...]`.
use super::motion::curve;
use crate::handles::Store;
use jni::objects::{JFloatArray, JLongArray};

const MAX_GLYPHS_PER_WORD: usize = 4_000_000;

fn progress(start: i64, end: i64, now: i64, timed: bool) -> f32 {
    if !timed {
        return 1.;
    }
    let duration = end.saturating_sub(start).max(1) as f32;
    let elapsed = now.saturating_sub(start) as f32;
    (elapsed / duration).clamp(0., 1.)
}

fn base(start: i64, end: i64, now: i64, timed: bool, multiplier: f32) -> (f32, f32) {
    if !timed {
        return (1., 0.);
    }
    let duration = end.saturating_sub(start).max(1) as f32;
    let elapsed = now.saturating_sub(start) as f32;
    (
        progress(start, end, now, true),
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

struct WordSpec {
    start: i64,
    end: i64,
    timed: bool,
    emphasizable: bool,
    count: usize,
    anchor: f32,
}

struct WordRow {
    words: Vec<WordSpec>,
    bg: bool,
    frame_len: usize,
    output: Vec<f32>,
}

impl WordRow {
    fn new(input: &[i64], bg: bool) -> crate::Result<Self> {
        if input.len() % 6 != 0 {
            return Err("invalid word layout".into());
        }
        let mut words = Vec::with_capacity(input.len() / 6);
        let mut frame_len = 0usize;
        for w in input.as_chunks::<6>().0 {
            let count = usize::try_from(w[4])?;
            if count > MAX_GLYPHS_PER_WORD {
                return Err("invalid glyph count".into());
            }
            frame_len = frame_len
                .checked_add(2)
                .and_then(|n| n.checked_add(count.checked_mul(5)?))
                .ok_or("word frame layout overflow")?;
            words.push(WordSpec {
                start: w[0],
                end: w[1],
                timed: w[2] != 0,
                emphasizable: w[3] != 0,
                count,
                anchor: w[5].max(1) as f32,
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
                self.output[index] = progress(w.start, w.end, now, w.timed);
            }
            return &self.output[..word_count];
        }
        let mult = if self.bg { 2. } else { 1. };
        let (progresses, rest) = self.output.split_at_mut(word_count);
        let (glows, transforms) = rest.split_at_mut(word_count);
        let mut cursor = 0;
        for (index, w) in self.words.iter().enumerate() {
            let (progress, lift) = base(w.start, w.end, now, w.timed, mult);
            let duration = w.end.saturating_sub(w.start).max(1) as f32;
            let emphasize = w.timed && duration >= 1000. && w.emphasizable;
            let last = index + 1 == word_count;
            let amount = (strength(duration / 2000.) * 0.6 * if last { 1.6 } else { 1. }).min(1.2);
            let blur = if emphasize {
                (strength(duration / 3000.) * 0.5 * if last { 1.5 } else { 1. }).min(0.8)
            } else {
                0.
            };
            let span = duration * if last { 1.2 } else { 1. };
            progresses[index] = progress;
            glows[index] = blur;
            for character in 0..w.count {
                let dst = &mut transforms[cursor..cursor + 5];
                cursor += 5;
                if !emphasize {
                    dst.copy_from_slice(&[lift, 1., 0., 0., 0.]);
                    continue;
                }
                let t =
                    now.saturating_sub(w.start) as f32 - span / 2.5 / w.anchor * character as f32;
                let p = (t / span).clamp(0., 1.);
                let pulse = if p < 0.5 {
                    curve([0.2, 0.4, 0.58, 1.], p * 2.)
                } else {
                    1. - curve([0.3, 0., 0.58, 1.], (p - 0.5) * 2.)
                };
                let floating =
                    (((t + 400.) / (span * 1.4)).clamp(0., 1.) * std::f32::consts::PI).sin();
                dst.copy_from_slice(&[
                    lift + floating * 0.05 * mult + pulse * 0.025 * amount,
                    1. + pulse * 0.1 * amount,
                    -pulse * 0.03 * amount * (w.count as f32 / 2. - character as f32),
                    pulse * blur,
                    (blur * 0.3).min(0.3),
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
