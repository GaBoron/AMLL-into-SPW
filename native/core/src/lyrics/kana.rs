use super::model::Annotation;
use super::readings::{han, kana, Reading};
use crate::japanese::tokenize;
use std::{collections::HashMap, sync::LazyLock};
use unicode_normalization::UnicodeNormalization;

static MAP: LazyLock<HashMap<&str, &str>> = LazyLock::new(|| {
    "
あ:a い:i う:u え:e お:o か:ka き:ki く:ku け:ke こ:ko さ:sa し:shi す:su せ:se そ:so
た:ta ち:chi つ:tsu て:te と:to な:na に:ni ぬ:nu ね:ne の:no は:ha ひ:hi ふ:fu へ:he ほ:ho
ま:ma み:mi む:mu め:me も:mo や:ya ゆ:yu よ:yo ら:ra り:ri る:ru れ:re ろ:ro わ:wa ゐ:wi ゑ:we を:wo ん:n
が:ga ぎ:gi ぐ:gu げ:ge ご:go ざ:za じ:ji ず:zu ぜ:ze ぞ:zo だ:da ぢ:ji づ:zu で:de ど:do
ば:ba び:bi ぶ:bu べ:be ぼ:bo ぱ:pa ぴ:pi ぷ:pu ぺ:pe ぽ:po ゔ:vu ぁ:a ぃ:i ぅ:u ぇ:e ぉ:o ゃ:ya ゅ:yu ょ:yo ゎ:wa ゕ:ka ゖ:ke
しぇ:she ちぇ:che じぇ:je てぃ:ti でぃ:di とぅ:tu どぅ:du てゅ:tyu でゅ:dyu つぁ:tsa つぃ:tsi つぇ:tse つぉ:tso
ふぁ:fa ふぃ:fi ふぇ:fe ふぉ:fo ふゅ:fyu うぃ:wi うぇ:we うぉ:wo ゔぁ:va ゔぃ:vi ゔぇ:ve ゔぉ:vo ゔゅ:vyu くぁ:kwa くぃ:kwi くぇ:kwe くぉ:kwo"
.split_whitespace().filter_map(|s|s.split_once(':')).collect()
});

fn hiragana(text: &str) -> String {
    text.nfkc()
        .map(|c| {
            if ('ァ'..='ヶ').contains(&c) {
                char::from_u32(c as u32 - 0x60).unwrap()
            } else {
                c
            }
        })
        .collect()
}
fn syllable(chars: &[char]) -> Option<(String, usize)> {
    let mut first_buf = [0u8; 4];
    let first = chars.first()?.encode_utf8(&mut first_buf);
    let base = MAP.get(first)?;
    if let Some(&second) = chars.get(1) {
        let mut pair_buf = [0u8; 8];
        let first_len = first.len();
        pair_buf[..first_len].copy_from_slice(first.as_bytes());
        let second_len = second.encode_utf8(&mut pair_buf[first_len..]).len();
        let pair = std::str::from_utf8(&pair_buf[..first_len + second_len]).ok()?;
        if let Some(roman) = MAP.get(pair) {
            return Some(((*roman).to_owned(), 2));
        }
        if base.ends_with('i') && matches!(second, 'ゃ' | 'ゅ' | 'ょ') {
            let onset = match *base {
                "shi" => "sh".into(),
                "chi" => "ch".into(),
                "ji" => "j".into(),
                other => format!("{}y", &other[..other.len() - 1]),
            };
            let vowel = match second {
                'ゃ' => "a",
                'ゅ' => "u",
                _ => "o",
            };
            return Some((onset + vowel, 2));
        }
    }
    Some(((*base).to_owned(), 1))
}

fn units(start: usize, text: &str, following: &str) -> Option<Vec<Reading>> {
    let mut chars: Vec<_> = hiragana(text).chars().collect();
    let n = chars.len();
    chars.extend(hiragana(following).chars());
    let mut result: Vec<Reading> = vec![];
    let mut i = 0;
    while i < n {
        let (roman, count) = match chars[i] {
            'っ' => {
                let next = syllable(&chars[i + 1..])?.0;
                if next.starts_with(['a', 'e', 'i', 'o', 'u', 'n']) {
                    return None;
                }
                (
                    if next.starts_with("ch") {
                        "t".into()
                    } else {
                        next[..1].to_owned()
                    },
                    1,
                )
            }
            'ー' => (
                result
                    .last()?
                    .roman
                    .chars()
                    .rev()
                    .find(|c| "aeiou".contains(*c))?
                    .to_string(),
                1,
            ),
            'ん' => {
                let next = syllable(&chars[i + 1..]);
                (
                    if next.is_some_and(|v| v.0.starts_with(['a', 'e', 'i', 'o', 'u', 'y'])) {
                        "n'".into()
                    } else {
                        "n".into()
                    },
                    1,
                )
            }
            _ => syllable(&chars[i..n])?,
        };
        result.push(Reading::new(start + i, start + i + count, roman));
        i += count;
    }
    let len = text.encode_utf16().count();
    if n != len {
        return Some(vec![Reading::new(start, start + len, join(result))]);
    }
    Some(result)
}
fn join(spans: Vec<Reading>) -> String {
    spans.into_iter().map(|r| r.roman).collect()
}

struct Segment {
    start: usize,
    end: usize,
    is_han: bool,
    kana: String,
}

fn split_reading(start: usize, surface: &str, reading: &str) -> Option<Vec<Segment>> {
    // Kana between kanji can anchor okurigana. Ambiguous anchors keep the compound intact.
    let mut parts: Vec<(bool, String)> = vec![];
    for c in surface.chars() {
        let ideograph = han(c);
        if !ideograph && !kana(c) && c != 'ー' {
            return None;
        }
        if parts.last().is_none_or(|p| p.0 != ideograph) {
            parts.push((ideograph, String::new()))
        }
        parts.last_mut()?.1.push(c);
    }
    let normalized = hiragana(reading);
    let mut rest = normalized.as_str();
    let mut result = vec![];
    let mut pos = start;
    for (i, (is_han, part)) in parts.iter().enumerate() {
        let next = pos + part.encode_utf16().count();
        let value = if *is_han {
            let n = if let Some((_, anchor)) = parts.get(i + 1) {
                let marker = hiragana(anchor);
                if i + 2 == parts.len() {
                    rest.strip_suffix(&marker)?.len()
                } else {
                    let mut matches = rest.match_indices(&marker).filter(|(at, _)| *at > 0);
                    let first = matches.next()?.0;
                    if matches.next().is_some() {
                        return None;
                    }
                    first
                }
            } else {
                rest.len()
            };
            if n == 0 {
                return None;
            }
            let value = rest[..n].to_owned();
            rest = &rest[n..];
            value
        } else {
            rest = rest.strip_prefix(&hiragana(part))?;
            part.clone()
        };
        result.push(Segment {
            start: pos,
            end: next,
            is_han: *is_han,
            kana: value,
        });
        pos = next;
    }
    rest.is_empty().then_some(result)
}

fn romanize_segments(segments: &[Segment], following: &str) -> Option<Vec<Reading>> {
    let mut result = vec![];
    for (i, part) in segments.iter().enumerate() {
        let mut tail: String = segments[i + 1..].iter().map(|s| s.kana.as_str()).collect();
        tail.push_str(following);
        let spans = units(part.start, &part.kana, &tail)?;
        if part.is_han {
            result.push(Reading::new(part.start, part.end, join(spans)));
        } else {
            result.extend(spans);
        }
    }
    Some(result)
}

pub fn analyze(text: &str) -> Vec<Reading> {
    analyze_japanese(text, true, false).0
}

pub fn analyze_japanese(
    text: &str,
    roman: bool,
    furigana: bool,
) -> (Vec<Reading>, Vec<Annotation>) {
    let tokens = tokenize(text);
    let mut kana_ruby = vec![];
    let mut cursor = 0;
    let mut cursor_utf16 = 0;
    let mut consumed = 0;
    let mut out = vec![];
    for (i, (surface, reading, particle)) in tokens.iter().enumerate() {
        if surface.is_empty() {
            continue;
        }
        let Some(rel_offset) = text[cursor..].find(surface) else {
            continue;
        };
        let offset = cursor + rel_offset;
        let start = cursor_utf16 + text[cursor..offset].encode_utf16().count();
        let surface_utf16 = surface.encode_utf16().count();
        let end = start + surface_utf16;
        cursor = offset + surface.len();
        cursor_utf16 = end;
        if offset < consumed {
            continue;
        }
        let following = tokens[i + 1..]
            .iter()
            .find(|v| !v.0.trim().is_empty())
            .filter(|v| {
                text[cursor..]
                    .trim_start_matches([' ', '\t', '　'])
                    .starts_with(&v.0)
            })
            .map_or("", |v| {
                if v.1.is_empty() {
                    v.0.as_str()
                } else {
                    v.1.as_str()
                }
            });
        let person = if text[offset..].starts_with("一人") {
            Some(("hitori", "ひとり"))
        } else if text[offset..].starts_with("二人") {
            Some(("futari", "ふたり"))
        } else {
            None
        };
        if let Some((name, kana_name)) =
            person.filter(|_| end - start <= 2 && !text[offset + 6..].starts_with(han))
        {
            if roman {
                out.push(Reading::new(start, start + 2, name));
            }
            if furigana {
                kana_ruby.push(Annotation::new(start, start + 2, kana_name));
            }
            consumed = offset + 6;
            continue;
        }
        let is_kanji = surface.chars().any(han);
        let segments = if is_kanji {
            split_reading(start, surface, reading)
        } else {
            None
        };
        // Only romanization can fall back to the whole token if kana anchors are ambiguous.
        if furigana {
            for part in segments.iter().flatten().filter(|p| p.is_han) {
                kana_ruby.push(Annotation::new(part.start, part.end, &part.kana));
            }
        }
        if !roman {
            continue;
        }
        let function = match (particle, surface.as_str()) {
            (true, "は") => Some("wa"),
            (true, "へ") => Some("e"),
            (true, "を") => Some("o"),
            _ => None,
        };
        if let Some(roman) = function {
            out.push(Reading::new(start, end, roman));
        } else if !is_kanji
            && surface.nfkc().all(|c| {
                let h = if ('ァ'..='ヶ').contains(&c) {
                    char::from_u32(c as u32 - 0x60).unwrap()
                } else {
                    c
                };
                kana(h) || h == 'ー'
            })
        {
            if let Some(spans) = units(start, surface, following) {
                out.extend(spans)
            }
        } else if is_kanji {
            if let Some(spans) = segments.and_then(|parts| romanize_segments(&parts, following)) {
                out.extend(spans)
            } else {
                out.push(Reading::new(
                    start,
                    end,
                    units(0, reading, following).map(join).unwrap_or_default(),
                ));
            }
        } else if surface.chars().any(char::is_alphanumeric) {
            out.push(Reading::literal(start, end, surface))
        }
    }
    (out, kana_ruby)
}
