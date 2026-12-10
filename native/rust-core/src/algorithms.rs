#[cfg(test)]
use crate::color::{from_rgb, to_rgb};
use std::collections::HashMap;

pub struct Line {
    pub group: i32,
    pub start: i64,
    pub end: i64,
    pub background: bool,
}
pub struct Group {
    pub id: i32,
    pub lines: Vec<usize>,
    pub start: i64,
    pub end: i64,
}
pub struct Timeline {
    pub groups: Vec<Group>,
    lines: Vec<Line>,
}
type Frame = (Vec<usize>, usize, Option<(i64, i64, usize)>);
impl Timeline {
    pub fn new(lines: Vec<Line>) -> Self {
        let mut groups: Vec<Group> = Vec::new();
        let mut ids = HashMap::new();
        for (i, line) in lines.iter().enumerate() {
            let idx = *ids.entry(line.group).or_insert_with(|| {
                groups.push(Group {
                    id: line.group,
                    lines: Vec::new(),
                    start: line.start,
                    end: line.end,
                });
                groups.len() - 1
            });
            let g = &mut groups[idx];
            g.lines.push(i);
            g.start = g.start.min(line.start);
            g.end = g.end.max(line.end);
        }
        groups.sort_by_key(|g| g.start);
        Self { groups, lines }
    }
    pub fn frame(&self, ms: i64) -> Frame {
        let active: Vec<usize> = self
            .lines
            .iter()
            .enumerate()
            .filter_map(|(i, l)| (ms >= l.start && ms < l.end).then_some(i))
            .collect();
        let singing = |i: usize| active.binary_search(&i).is_ok();
        let first = self
            .groups
            .iter()
            .position(|g| g.lines.iter().any(|&i| singing(i)));
        let primary = self.groups.iter().position(|g| {
            g.lines
                .iter()
                .any(|&i| !self.lines[i].background && singing(i))
        });
        let past = self.groups.partition_point(|g| g.start <= ms);
        let previous_end = self.groups[..past].iter().map(|g| g.end).max().unwrap_or(0);
        let gap = (active.is_empty()
            && past < self.groups.len()
            && self.groups[past].start.saturating_sub(previous_end) >= 7000)
            .then(|| (previous_end, self.groups[past].start, past));
        let focus = primary
            .or_else(|| first.map(|i| i.max(past.saturating_sub(1))))
            .unwrap_or_else(|| {
                if gap.is_some() {
                    past
                } else {
                    past.saturating_sub(1)
                }
            });
        (active, focus, gap)
    }
}

fn language(value: &str) -> (String, String, String) {
    let normalized = value.trim().replace('_', "-").to_lowercase();
    let mut parts = normalized.split('-');
    let primary = match parts.next().unwrap_or("") {
        "zho" | "chi" => "zh",
        "eng" => "en",
        "jpn" => "ja",
        "kor" => "ko",
        p => p,
    };
    let tail: Vec<_> = parts.collect();
    let script = tail
        .iter()
        .copied()
        .find(|p| p.encode_utf16().count() == 4)
        .unwrap_or_else(|| {
            if primary != "zh" {
                ""
            } else if tail.iter().any(|p| matches!(*p, "cn" | "sg" | "my")) {
                "hans"
            } else if tail.iter().any(|p| matches!(*p, "tw" | "hk" | "mo")) {
                "hant"
            } else {
                ""
            }
        });
    let tag = std::iter::once(primary)
        .chain(tail.iter().copied())
        .collect::<Vec<_>>()
        .join("-");
    (tag, primary.to_owned(), script.to_owned())
}
pub fn translation(preferred: &str, rows: &[(&str, bool)]) -> Option<usize> {
    let (tag, primary, script) = language(if preferred.trim().is_empty() {
        "zh-CN"
    } else {
        preferred
    });
    let mut best = None;
    let mut untagged = None;
    for (i, &(name, nonblank)) in rows.iter().enumerate() {
        if !nonblank {
            continue;
        }
        let (candidate, language, alphabet) = crate::algorithms::language(name);
        if candidate == tag {
            return Some(i);
        }
        if name.trim().is_empty() {
            untagged.get_or_insert(i);
        }
        if !language.is_empty() && language == primary {
            let score = if !script.is_empty() && script == alphabet {
                2
            } else if alphabet.is_empty() {
                1
            } else {
                0
            };
            if best.is_none_or(|(rank, _)| score > rank) {
                best = Some((score, i));
            }
        }
    }
    best.map(|(_, i)| i).or(untagged)
}
fn decimal(s: &str) -> Option<f64> {
    let rest = s.strip_prefix(['+', '-']).unwrap_or(s);
    let (whole, frac) = rest.split_once('.').unwrap_or((rest, "0"));
    if whole.is_empty()
        || frac.is_empty()
        || !whole
            .bytes()
            .chain(frac.bytes())
            .all(|x| x.is_ascii_digit())
    {
        return None;
    }
    s.parse().ok()
}
pub fn ttml_time(value: &str, rate: f64, ticks: f64) -> Option<i64> {
    let s = value.trim();
    let parts: Vec<_> = s.split(':').collect();
    let part = |i: usize| parts.get(i)?.trim().parse::<f64>().ok();
    let ms = match parts.len() {
        4 => {
            part(0)? * 3_600_000.0
                + part(1)? * 60_000.0
                + part(2)? * 1_000.0
                + part(3)? * 1_000.0 / rate
        }
        3 => part(0)? * 3_600_000.0 + part(1)? * 60_000.0 + part(2)? * 1_000.0,
        2 => part(0)? * 60_000.0 + part(1)? * 1_000.0,
        1 if s.as_bytes().first()?.is_ascii_digit() && decimal(s).is_some() => {
            decimal(s)? * 1_000.0
        }
        1 => {
            let (num, scale) = [
                ("ms", 1.0),
                ("h", 3_600_000.0),
                ("m", 60_000.0),
                ("s", 1_000.0),
                ("f", 1_000.0 / rate),
                ("t", 1_000.0 / ticks),
            ]
            .into_iter()
            .find_map(|(suffix, scale)| s.strip_suffix(suffix).map(|n| (n, scale)))?;
            decimal(num)? * scale
        }
        _ => return None,
    };
    (ms.is_finite() && (0.0..=604_800_000.0).contains(&ms)).then(|| ms.round() as i64)
}

pub fn bezier(p: f32, x1: f32, y1: f32, x2: f32, y2: f32) -> f32 {
    let x = p.clamp(0.0, 1.0);
    if x == 0.0 || x == 1.0 {
        return x;
    }
    let axis = |t: f32, a: f32, b: f32| {
        let rest = 1.0 - t;
        3.0 * rest * rest * t * a + 3.0 * rest * t * t * b + t * t * t
    };
    let (mut low, mut high) = (0.0, 1.0);
    for _ in 0..15 {
        let t = (low + high) * 0.5;
        if axis(t, x1, x2) < x {
            low = t;
        } else {
            high = t;
        }
    }
    axis((low + high) * 0.5, y1, y2)
}

pub fn spring(
    value: f32,
    speed: f32,
    target: f32,
    stiffness: f32,
    damping: f32,
    seconds: f64,
) -> (f32, f32) {
    if seconds <= 0.0 {
        return (value, speed);
    }
    let displacement = f64::from(value - target);
    let speed = f64::from(speed);
    let stiffness = f64::from(stiffness);
    let decay = f64::from(damping) * 0.5;
    let f2 = stiffness - decay * decay;
    let (x, v) = if f2.abs() < stiffness * 1e-6 {
        let e = (-decay * seconds).exp();
        let slope = speed + decay * displacement;
        (
            e * (displacement + slope * seconds),
            e * (speed - decay * slope * seconds),
        )
    } else if f2 > 0.0 {
        let f = f2.sqrt();
        let e = (-decay * seconds).exp();
        let (s, c) = (f * seconds).sin_cos();
        let s = s / f;
        (
            e * (displacement * c + (speed + decay * displacement) * s),
            e * (speed * c - (decay * speed + stiffness * displacement) * s),
        )
    } else {
        let f = (-f2).sqrt();
        let fast = -decay - f;
        let slow = -stiffness / (decay + f);
        let a = (speed - fast * displacement) / (slow - fast);
        let b = displacement - a;
        let sm = a * (slow * seconds).exp();
        let fm = b * (fast * seconds).exp();
        (sm + fm, slow * sm + fast * fm)
    };
    ((f64::from(target) + x) as f32, v as f32)
}

pub fn word(
    duration: f32,
    elapsed: f32,
    timed: bool,
    background: bool,
    last: bool,
    eligible: bool,
    anchor: i32,
    count: i32,
    ch: i32,
) -> [f32; 6] {
    if !timed {
        return [0.0, 1.0, 0.0, 0.0, 0.0, 0.0];
    }
    let multiplier = if background { 2.0 } else { 1.0 };
    let mut du = duration.max(1000.0);
    let base = 0.05 * multiplier * bezier(elapsed / du, 0.0, 0.0, 0.58, 1.0);
    if !eligible || duration < 1000.0 {
        return [base, 1.0, 0.0, 0.0, 0.0, 0.0];
    }
    let scaled = |n: f32| if n > 1.0 { n.sqrt() } else { n.powi(3) };
    let mut amount = scaled(du / 2000.0) * 0.6;
    let mut blur = scaled(du / 3000.0) * 0.5;
    if last {
        amount *= 1.6;
        blur *= 1.5;
        du *= 1.2;
    }
    let amount = amount.min(1.2);
    let blur = blur.min(0.8);
    let delayed = elapsed - du / 2.5 / anchor.max(1) as f32 * ch as f32;
    let p = (delayed / du).clamp(0.0, 1.0);
    let pulse = if p < 0.5 {
        bezier(p * 2.0, 0.2, 0.4, 0.58, 1.0)
    } else {
        1.0 - bezier((p - 0.5) * 2.0, 0.3, 0.0, 0.58, 1.0)
    };
    let floating = (f64::from(((delayed + 400.0) / (du * 1.4)).clamp(0.0, 1.0))
        * std::f64::consts::PI)
        .sin() as f32;
    [
        base + floating * 0.05 * multiplier + pulse * 0.025 * amount,
        1.0 + pulse * 0.1 * amount,
        -pulse * 0.03 * amount * (count as f32 / 2.0 - ch as f32),
        pulse * blur,
        (blur * 0.3).min(0.3),
        blur,
    ]
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn timing_and_translation() {
        assert_eq!(ttml_time("00:00:01:15", 30.0, 1.0), Some(1500));
        assert_eq!(ttml_time("12t", 30.0, 24.0), Some(500));
        assert_eq!(ttml_time("-1s", 30.0, 1.0), None);
        assert_eq!(
            translation(
                "zh-CN",
                &[("zh-Hant", true), ("zh", true), ("zh-Hans", true)]
            ),
            Some(2)
        );
        assert_eq!(translation("ko", &[("zh", true), ("", true)]), Some(1));
    }
    #[test]
    fn color_and_motion() {
        let rgb = 0xffaa4562u32 as i32;
        let [l, a, b] = from_rgb(rgb);
        assert_eq!(to_rgb(a, b, l, a.hypot(b)), rgb);
        assert!((bezier(0.5, 0.0, 0.0, 1.0, 1.0) - 0.5).abs() < 0.001);
        let (value, velocity) = spring(0.0, 0.0, 10.0, 125.0, 19.0, 0.2);
        assert!(value > 0.0 && value < 10.0 && velocity > 0.0);
    }
    #[test]
    fn backing_vocal_does_not_steal_focus() {
        let t = Timeline::new(vec![
            Line {
                group: 0,
                start: 0,
                end: 5000,
                background: true,
            },
            Line {
                group: 1,
                start: 1000,
                end: 1500,
                background: false,
            },
            Line {
                group: 2,
                start: 12000,
                end: 14000,
                background: false,
            },
        ]);
        assert_eq!(t.frame(1200), (vec![0, 1], 1, None));
        assert_eq!(t.frame(1600), (vec![0], 1, None));
        assert_eq!(t.frame(5000), (vec![], 2, Some((5000, 12000, 2))));
    }
}

/// Upstream AMLL InterludeDotsBase timing, revision ca0f41d67882 (AGPL-3.0-only).
pub fn interlude(remaining: f64, hold: f64, elapsed: f64) -> [f32; 6] {
    let body = remaining - hold - 1000.0;
    if body < 910.0 || elapsed >= remaining {
        return [0.0, 1.0, 0.0, 0.0, 0.0, 0.0];
    }
    if elapsed < hold {
        return [1.0, 1.0, 0.0, 0.0, 0.0, 0.0];
    }
    let time = (elapsed - hold).max(0.0);
    let ease = |[x1, y1, x2, y2]: [f32; 4], t: f64| f64::from(bezier(t as f32, x1, y1, x2, y2));
    let enter = ease([0.59, 0.02, 0.07, 1.0], time / 180.0);
    let exit = elapsed - (remaining - 1000.0);
    let fallback = body < 3000.0;
    let segment = ((body + 750.0) / 3.0).round();
    let third = body - segment * 2.0;
    let third_target = if fallback { 1.0 } else { third / segment };
    let fraction = |delay: f64, duration: f64, target: f64| {
        if time <= delay {
            0.0
        } else {
            ease([0.56, 0.01, 0.45, 1.0], (time - delay) / duration) * target
        }
    };
    let (scale, opacity, levels) = if exit >= 0.0 {
        let opacity = enter * (1.0 - ease([0.43, 0.08, 0.83, 0.31], (exit - 750.0) / 250.0));
        let scale = if exit < 750.0 {
            1.0 + ease([0.14, 0.06, 0.25, 1.0], exit / 750.0) * 0.25
        } else {
            1.25 - ease([0.29, 0.03, 1.0, 0.38], (exit - 750.0) / 250.0) * 0.85
        };
        let final_dot = third_target + (1.0 - third_target) * (exit / 750.0).clamp(0.0, 1.0);
        (scale, opacity, [1.0, 1.0, final_dot])
    } else if fallback {
        (1.0, enter, [1.0; 3])
    } else {
        let period = body / (body / 4000.0).floor().max(1.0);
        let t = (time % period) / period;
        let (s, c) = (4.0 * std::f64::consts::PI * t).sin_cos();
        let breath = t - 0.084 * s + 0.008 * (1.0 - c) + 0.0046 * s * (c - s);
        let scale = if breath <= 0.5 {
            1.0 + breath * 0.5
        } else {
            1.25 - (breath - 0.5) * 0.5
        };
        (
            scale,
            enter,
            [
                fraction(0.0, segment, 1.0),
                fraction(segment, segment, 1.0),
                fraction(2.0 * segment, third, third_target),
            ],
        )
    };
    let dots = std::array::from_fn::<_, 3, _>(|i| {
        let t = ((time - i as f64 * 80.0) / 750.0).clamp(0.0, 1.0);
        ((0.2 + 0.7 * levels[i].clamp(0.0, 1.0)) * t * t) as f32
    });
    [1.0, scale as f32, opacity as f32, dots[0], dots[1], dots[2]]
}

#[test]
fn interlude_holds_then_shrinks() {
    assert_eq!(
        interlude(8000.0, 500.0, 200.0),
        [1.0, 1.0, 0.0, 0.0, 0.0, 0.0]
    );
    let middle = interlude(8000.0, 500.0, 3000.0);
    assert!(middle[2] > 0.99 && middle[3] > middle[5]);
    assert!(interlude(8000.0, 500.0, 7950.0)[2] < 0.99);
    assert_eq!(interlude(8000.0, 500.0, 8000.0)[0], 0.0);
}

/// Treat timed romanization as an ordered vendor form; preserve source-order ties.
pub fn link_syllable(start: i64, end: i64, words: &[(i64, i64)]) -> Option<usize> {
    let mut best: Option<(usize, f64)> = None;
    let mut second: Option<f64> = None;
    for (index, &(a, b)) in words.iter().enumerate() {
        let overlap = b.min(end).saturating_sub(a.max(start)).max(0) as f64;
        let union = b.max(end).saturating_sub(a.min(start)).max(1) as f64;
        let contained = overlap / end.saturating_sub(start).max(1) as f64;
        let score = if a.abs_diff(start) <= 2 && b.abs_diff(end) <= 2 {
            2.0
        } else {
            overlap / union
        };
        let score = score.max(if contained >= 0.9 {
            contained * 0.9
        } else {
            0.0
        });
        if best.is_none_or(|(_, other)| score > other) {
            second = best.map(|(_, other)| other);
            best = Some((index, score));
        } else if second.is_none_or(|other| score > other) {
            second = Some(score);
        }
    }
    best.filter(|(_, score)| {
        *score >= 0.5 && second.is_none_or(|runner_up| score - runner_up > 0.05)
    })
    .map(|(i, _)| i)
}

#[test]
fn ruby_does_not_choose_between_tied_words() {
    assert_eq!(link_syllable(20, 80, &[(10, 90), (20, 80)]), Some(1));
    assert_eq!(link_syllable(20, 80, &[(20, 80), (20, 80)]), None);
}

pub fn cover_demuxer(extension: &str) -> Option<i32> {
    const FORMATS: [&str; 8] = ["mp4", "m4v", "mov", "webm", "mkv", "avi", "ts", "m2ts"];
    FORMATS
        .iter()
        .position(|x| extension.eq_ignore_ascii_case(x))
        .map(|x| x as i32)
}
