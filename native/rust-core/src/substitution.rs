use crate::{color, video::Frame};

pub const PALETTE_ROWS: usize = 16;
pub type Palette = [[f64; 3]; PALETTE_ROWS];

pub fn artwork(frame: Option<&Frame>) -> Palette {
    let mut result = [[0.26, 0.045, -0.08]; PALETTE_ROWS];
    let Some(frame) = frame else { return result };
    let (Ok(w), Ok(h)) = (usize::try_from(frame.width), usize::try_from(frame.height)) else {
        return result;
    };
    if w == 0 || h == 0 || w.checked_mul(h).and_then(|n| n.checked_mul(4)) != Some(frame.bgra.len())
    {
        return result;
    }

    for (i, row) in result.iter_mut().enumerate() {
        let mut sum = [0.0; 3];
        let mut total = 0.0;
        for (offset, weight) in [(-2, 1.0), (-1, 2.0), (0, 3.0), (1, 2.0), (2, 1.0)] {
            let y = (i as isize + offset).clamp(0, PALETTE_ROWS as isize - 1) as usize;
            for x in [0, 1, 3, 6, 8, 9] {
                let at = (y * (h - 1) / (PALETTE_ROWS - 1) * w + x * (w - 1) / 9) * 4;
                let p = &frame.bgra[at..at + 4];
                let l = color::from_rgb(i32::from_be_bytes([0, p[2], p[1], p[0]]));
                for (component, sample) in sum.iter_mut().zip(l) {
                    *component += weight * sample;
                }
                total += weight;
            }
        }
        *row = sum.map(|v| v / total);
    }
    result
}

pub fn mix(a: [f64; 3], b: [f64; 3], t: f64) -> [f64; 3] {
    let t = t.clamp(0.0, 1.0);
    std::array::from_fn(|i| a[i] + (b[i] - a[i]) * t)
}

pub fn sample(palette: &Palette, height: f64) -> [f64; 3] {
    let row = height.clamp(0.0, 1.0) * (PALETTE_ROWS - 1) as f64;
    let i = row as usize;
    mix(
        palette[i],
        palette[(i + 1).min(PALETTE_ROWS - 1)],
        row.fract(),
    )
}

pub fn lyric_meter(playing: bool, ms: i64, word_start: i64, timed: bool) -> [f32; 24] {
    if !playing {
        return [0.0; 24];
    }
    let beat = if timed {
        (-(ms.saturating_sub(word_start).max(0) as f32) / 220.0).exp()
    } else {
        0.0
    };
    let now = ms.max(0) as f32 * 0.001;
    std::array::from_fn(|i| {
        let i = i as f32;
        let drift = 0.5 + (now * (2.0 + i * 0.16) + i * 1.9).sin() * 0.5;
        (0.04 + drift * 0.20 + beat * (1.0 - i / 28.0) * 0.56).clamp(0.0, 1.0)
    })
}

const KANA: [&str; 86] = [
    "a", "a", "i", "i", "u", "u", "e", "e", "o", "o", "ka", "ga", "ki", "gi", "ku", "gu", "ke",
    "ge", "ko", "go", "sa", "za", "shi", "ji", "su", "zu", "se", "ze", "so", "zo", "ta", "da",
    "chi", "ji", "", "tsu", "zu", "te", "de", "to", "do", "na", "ni", "nu", "ne", "no", "ha", "ba",
    "pa", "hi", "bi", "pi", "fu", "bu", "pu", "he", "be", "pe", "ho", "bo", "po", "ma", "mi", "mu",
    "me", "mo", "ya", "ya", "yu", "yu", "yo", "yo", "ra", "ri", "ru", "re", "ro", "wa", "wa", "wi",
    "we", "o", "n", "vu", "ka", "ke",
];

pub fn kana(s: &str) -> String {
    let norm = |c: char| {
        if ('ァ'..='ヶ').contains(&c) {
            (c as u32 - 0x30a1) as u8
        } else {
            (c as u32 - 0x3041) as u8
        }
    };
    let is_kana = |c: char| ('ぁ'..='ゖ').contains(&c) || ('ァ'..='ヶ').contains(&c);
    if !s.chars().any(is_kana) {
        return String::new();
    }

    let mut out = String::new();
    let mut chars = s.chars().peekable();
    let mut geminate = false;
    while let Some(c) = chars.next() {
        if c == 'ー' {
            if let Some(vowel @ ('a' | 'e' | 'i' | 'o' | 'u')) = out.chars().last() {
                out.push(vowel);
            }
            continue;
        }
        if !is_kana(c) {
            out.push(c);
            geminate = false;
            continue;
        }
        let base = KANA[norm(c) as usize];
        if base.is_empty() {
            geminate = true;
            continue;
        }

        let small = chars.peek().copied().and_then(|x| match x {
            'ゃ' | 'ャ' => Some('a'),
            'ゅ' | 'ュ' => Some('u'),
            'ょ' | 'ョ' => Some('o'),
            _ => None,
        });
        if geminate {
            if base == "chi" {
                out.push('t');
            } else if let Some(c) = base.chars().next().filter(|c| !"aiueo".contains(*c)) {
                out.push(c);
            }
            geminate = false;
        }
        if let Some(vowel) = small
            && let Some(root) = base.strip_suffix('i')
            && !root.is_empty()
        {
            out.push_str(root);
            if !matches!(base, "shi" | "chi" | "ji") {
                out.push('y');
            }
            out.push(vowel);
            chars.next();
        } else {
            out.push_str(base);
            if base == "n"
                && chars.peek().copied().is_some_and(|n| {
                    is_kana(n) && KANA[norm(n) as usize].starts_with(['a', 'i', 'u', 'e', 'o', 'y'])
                })
            {
                out.push('\'');
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kana_handles_both_scripts_and_keeps_kanji() {
        assert_eq!(
            kana("東京 キョー きょう まっちゃ しんよう"),
            "東京 kyoo kyou matcha shin'you"
        );
        assert_eq!(kana("歌词 English"), "");
        for c in ('ぁ'..='ゖ').chain('ァ'..='ヶ') {
            let _ = kana(&c.to_string());
        }
    }

    #[test]
    fn lyric_meter_only_moves_during_playback() {
        assert_eq!(lyric_meter(false, 1, 0, true), [0.0; 24]);
        assert!(lyric_meter(true, 17, 17, true)[0] > lyric_meter(true, 17, 0, false)[0]);
    }

    #[test]
    fn palette_uses_top_and_bottom_and_handles_invalid_input() {
        let image = Frame {
            width: 1,
            height: 2,
            bgra: vec![0, 0, 255, 255, 255, 0, 0, 255],
        };
        let p = artwork(Some(&image));
        assert!(sample(&p, 0.0)[2] > sample(&p, 1.0)[2]);
        assert_eq!(mix(p[0], p[15], 0.0), p[0]);
        assert_eq!(artwork(Some(&Frame { width: 0, ..image })), artwork(None));
    }
}
