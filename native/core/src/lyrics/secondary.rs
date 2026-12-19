use super::{
    alignment, cantonese, kana, korean,
    model::Line,
    readings::{han, hangul, kana as is_kana},
};
use regex::Regex;
use std::{collections::HashSet, sync::LazyLock};
use unicode_normalization::{char::is_combining_mark, UnicodeNormalization};

static SEPARATOR: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"[\p{Zs}\t]+[·•・⋅][\p{Zs}\t]+").unwrap());
fn latin(value: &str) -> bool {
    static LATIN: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\p{Latin}").unwrap());
    static OTHER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[\p{L}&&\P{Latin}]").unwrap());
    LATIN.is_match(value) && !OTHER.is_match(value)
}

fn pinyin(text: &str, value: &str, count: usize) -> bool {
    static TONE: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"[A-Za-züÜ][1-5](?:\b|$)").unwrap());
    static SYLLABLE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        "^(?:zh|ch|sh|[bpmfdtnlgkhjqxrzcswy])?(?:a|o|e|ai|ei|ao|ou|an|en|ang|eng|ong|i|ia|ie|iao|iu|ian|in|iang|ing|iong|u|ua|uo|uai|ui|uan|un|uang|ueng|ue|er|v|ve)[1-5]?$"
    ).unwrap()
    });
    if text.chars().any(|c| c.is_alphabetic() && !han(c)) {
        return false;
    }
    let normalized = value.to_lowercase().nfd().collect::<String>();
    if !normalized.contains(['\u{300}', '\u{301}', '\u{304}', '\u{30c}']) && !TONE.is_match(value) {
        return false;
    }
    let stripped = normalized
        .chars()
        .filter(|c| !is_combining_mark(*c))
        .collect::<String>();
    let syllables: Vec<_> = stripped
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter(|s| !s.is_empty())
        .collect();
    syllables.len() == count && syllables.iter().all(|s| SYLLABLE.is_match(s))
}

fn pair(s: &str) -> Option<[&str; 2]> {
    if s.len() > 16_384 {
        return None;
    }
    let mut values = s
        .lines()
        .flat_map(|row| SEPARATOR.split(row))
        .map(str::trim);
    let a = values.next()?;
    let b = values.next()?;
    (!a.is_empty() && !b.is_empty() && values.next().is_none()).then_some([a, b])
}

fn separate(line: &mut Line, text: &str, track_ja: bool, yue: bool) {
    if line.translation.trim().is_empty()
        || line.translation.len() > 16384
        || text.encode_utf16().count() > 512
        || !latin_candidate(&line.translation)
    {
        return;
    }
    let normal = text.nfkc().collect::<String>();
    let ko = normal.chars().any(hangul);
    let ja = normal.chars().any(is_kana);
    let count = normal.chars().filter(|c| han(*c)).count();
    if !ko && !ja && count == 0 {
        return;
    }
    let readings = if ko {
        korean::analyze(text, true)
    } else if yue && !ja {
        cantonese::analyze(text)
    } else if ja || track_ja {
        kana::analyze(text)
    } else {
        vec![]
    };
    let recognized = |value: &str| {
        latin(value)
            && if ko {
                !ja && count == 0 && korean::align(text, &readings, value).is_some()
            } else if yue && !ja {
                cantonese::align(text, &readings, value).is_some()
            } else if ja || track_ja {
                alignment::matches(text, &readings, value)
            } else {
                pinyin(&normal, value, count)
            }
    };
    let mut notes = vec![];
    let mut translation = vec![];
    for row in line.translation.lines() {
        let mut separators = SEPARATOR.find_iter(row);
        let mut kept = String::new();
        let mut changed = false;
        for (index, part) in SEPARATOR.split(row).enumerate() {
            let separator = if index > 0 {
                separators.next().map_or("", |m| m.as_str())
            } else {
                ""
            };
            if recognized(part) {
                changed = true;
                if !notes.contains(&part.trim()) {
                    notes.push(part.trim())
                }
            } else {
                if !kept.is_empty() {
                    kept.push_str(separator)
                }
                kept.push_str(part);
            }
        }
        if !changed || !kept.trim().is_empty() {
            translation.push(kept)
        }
    }
    if !notes.is_empty() {
        if line.romanization.trim().is_empty() {
            line.romanization = notes.join("\n")
        }
        line.translation = translation.join("\n");
    }
}

fn latin_candidate(s: &str) -> bool {
    static LATIN: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\p{Latin}").unwrap());
    LATIN.is_match(s)
}

pub fn split(lines: &mut [Line], cantonese: bool) {
    let japanese = lines
        .iter()
        .any(|l| l.words.iter().any(|w| w.text.chars().any(is_kana)));
    let mut evidence = HashSet::new();
    for line in lines.iter_mut() {
        let text = line.text();
        let candidates = if japanese && line.romanization.is_empty() && text.chars().any(is_kana) {
            pair(&line.translation).map(|p| p.map(str::to_owned))
        } else {
            None
        };
        separate(line, &text, japanese, cantonese);
        if let Some(column) =
            candidates.and_then(|p| p.iter().position(|s| *s == line.romanization))
        {
            evidence.insert((text, column));
        }
    }
    // Repeated choruses must not establish a column by themselves.
    if evidence.len() < 3 {
        return;
    }
    let column = evidence.iter().next().unwrap().1;
    if evidence.iter().any(|(_, index)| *index != column) {
        return;
    }
    for line in lines {
        if !line.romanization.is_empty() {
            continue;
        }
        let text = line.text();
        if !text.chars().any(is_kana) || text.encode_utf16().count() > 512 {
            continue;
        }
        let Some(parts) = pair(&line.translation) else {
            continue;
        };
        if latin(parts[column])
            && !latin(parts[1 - column])
            && alignment::phonetic(&kana::analyze(&text), parts[column], true)
        {
            line.romanization = parts[column].into();
            line.translation = parts[1 - column].into();
        }
    }
}
