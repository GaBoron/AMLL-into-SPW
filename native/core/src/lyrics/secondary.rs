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
    if evidence.len() >= 3 {
        let column = evidence.iter().next().unwrap().1;
        if evidence.iter().all(|(_, index)| *index == column) {
            for line in lines.iter_mut() {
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
    }
    split_cjk_phonetic(lines, japanese);
}

fn cjk_unit_count(token: &str) -> usize {
    let mut units = 0;
    let mut in_ascii = false;
    for c in token.chars() {
        if han(c) || hangul(c) || is_kana(c) {
            units += 1;
            in_ascii = false;
        } else if c.is_ascii_alphabetic() {
            if !in_ascii {
                units += 1;
                in_ascii = true;
            }
        } else {
            in_ascii = false;
        }
    }
    units
}

fn source_groups(text: &str, korean: bool) -> Vec<usize> {
    if korean {
        text.split_whitespace()
            .map(|word| word.chars().filter(|c| hangul(*c)).count())
            .filter(|count| *count > 0)
            .collect()
    } else {
        let spaced: Vec<_> = text
            .split_whitespace()
            .map(|word| word.chars().filter(|c| han(*c) || is_kana(*c)).count())
            .filter(|count| *count > 0)
            .collect();
        if spaced.is_empty() {
            vec![]
        } else {
            spaced
        }
    }
}

fn cjk_phonetic_score(source: &[usize], candidate: &str) -> i32 {
    if source.is_empty()
        || !candidate.chars().any(han)
        || candidate.chars().any(hangul)
        || candidate.chars().any(is_kana)
    {
        return 0;
    }
    let source_total: usize = source.iter().sum();
    let cand_groups: Vec<usize> = candidate
        .split_whitespace()
        .map(cjk_unit_count)
        .filter(|count| *count > 0)
        .collect();
    if cand_groups.is_empty() {
        return 0;
    }
    let cand_total: usize = cand_groups.iter().sum();
    if cand_total > source_total + (source_total / 2).max(2) {
        return 0;
    }
    let has_mixed_latin_han = candidate.split_whitespace().any(|word| {
        word.chars().any(han) && word.chars().any(|c| c.is_ascii_lowercase())
    });
    let has_multi_space = candidate.contains("  ") || candidate.contains('\t');
    let has_sentence_punct = candidate
        .chars()
        .any(|c| matches!(c, '。' | '！' | '？' | '；' | '，' | '、' | ',' | '.' | '!' | '?'));

    let mut score = 0;
    if source.len() >= 2 && cand_groups == source {
        score += 3;
    } else if source.len() >= 2
        && cand_groups.len() == source.len()
        && cand_total.abs_diff(source_total) <= 1
    {
        score += 2;
    } else if has_mixed_latin_han && cand_total == source_total {
        score += 2;
    }
    if has_mixed_latin_han {
        score += 2;
    }
    if source.len() >= 2 && has_multi_space && cand_groups.len() == source.len() {
        score += 1;
    }
    if has_sentence_punct {
        score -= 2;
    }
    score.max(0)
}

/// Separate paired Chinese phonetic ("空耳") transliterations using song-wide column consistency.
fn split_cjk_phonetic(lines: &mut [Line], track_ja: bool) {
    let mut evidence = HashSet::new();
    for line in lines.iter() {
        if !line.romanization.is_empty() {
            continue;
        }
        let text = line.text();
        if text.encode_utf16().count() > 512 {
            continue;
        }
        let korean = text.chars().any(hangul);
        let japanese = text.chars().any(is_kana) || (track_ja && text.chars().any(han));
        if !korean && !japanese {
            continue;
        }
        let Some(parts) = pair(&line.translation) else {
            continue;
        };
        if latin(parts[0]) || latin(parts[1]) {
            continue;
        }
        let groups = source_groups(&text, korean);
        if groups.is_empty() {
            continue;
        }
        let s0 = cjk_phonetic_score(&groups, parts[0]);
        let s1 = cjk_phonetic_score(&groups, parts[1]);
        if s0 >= 3 && s0 >= s1 + 2 {
            evidence.insert((text, 0usize));
        } else if s1 >= 3 && s1 >= s0 + 2 {
            evidence.insert((text, 1usize));
        }
    }
    // Repeated choruses alone must not establish a column; all evidence must agree.
    if evidence.len() < 3 {
        return;
    }
    let column = evidence.iter().next().unwrap().1;
    if evidence.iter().any(|(_, index)| *index != column) {
        return;
    }
    for line in lines.iter_mut() {
        if !line.romanization.is_empty() {
            continue;
        }
        let text = line.text();
        if text.encode_utf16().count() > 512 {
            continue;
        }
        let korean = text.chars().any(hangul);
        let japanese = text.chars().any(is_kana) || (track_ja && text.chars().any(han));
        if !korean && !japanese {
            continue;
        }
        let Some(parts) = pair(&line.translation) else {
            continue;
        };
        if latin(parts[0]) || latin(parts[1]) {
            continue;
        }
        let candidate = parts[column];
        let groups = source_groups(&text, korean);
        let source_total: usize = groups.iter().sum();
        let cand_total: usize = candidate.split_whitespace().map(cjk_unit_count).sum();
        if candidate.chars().any(han)
            && !candidate.chars().any(hangul)
            && cand_total <= source_total * 2 + 2
        {
            line.romanization = candidate.into();
            line.translation = parts[1 - column].into();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lyrics::model::Word;

    fn ko_line(text: &str, secondary: &str, start_ms: i64) -> Line {
        Line {
            start_ms,
            end_ms: start_ms + 2000,
            words: vec![Word::new(text, start_ms, start_ms + 2000, false)],
            translation: secondary.into(),
            ..Default::default()
        }
    }

    #[test]
    fn separates_chinese_phonetic_romanization_for_korean() {
        let mut lines = vec![
            ko_line("멈춘 시간 속", "寻找在停滞的时间里\n蒙村  西甘  嗖", 629),
            ko_line("잠든 너를 찾아가", "陷入沉睡的你\n赞等  挠了  恰加嘎", 2485),
            ko_line("결국 너의 곁인 걸", "终会去到你的身边\ngiol谷  挠诶  giot亲  勾", 7246),
            ko_line("길고 긴 여행을 끝내", "结束那漫长的旅途\ngil够  gin  哟哼额  哥内", 9521),
            ko_line("그만", "够了\n可满", 72335),
        ];
        split(&mut lines, false);
        assert_eq!(lines[0].translation, "寻找在停滞的时间里");
        assert_eq!(lines[0].romanization, "蒙村  西甘  嗖");
        assert_eq!(lines[2].translation, "终会去到你的身边");
        assert_eq!(lines[2].romanization, "giol谷  挠诶  giot亲  勾");
        assert_eq!(lines[3].translation, "结束那漫长的旅途");
        assert_eq!(lines[3].romanization, "gil够  gin  哟哼额  哥内");
        assert_eq!(lines[4].translation, "够了");
        assert_eq!(lines[4].romanization, "可满");
    }

    #[test]
    fn separates_reversed_romanization_first_order() {
        let mut lines = vec![
            ko_line("멈춘 시간 속", "蒙村  西甘  嗖\n寻找在停滞的时间里", 629),
            ko_line("잠든 너를 찾아가", "赞等  挠了  恰加嘎\n陷入沉睡的你", 2485),
            ko_line("아무리 막아도", "啊木里  吗嘎都\n无论艰难险阻", 5325),
        ];
        split(&mut lines, false);
        assert_eq!(lines[0].romanization, "蒙村  西甘  嗖");
        assert_eq!(lines[0].translation, "寻找在停滞的时间里");
        assert_eq!(lines[2].romanization, "啊木里  吗嘎都");
        assert_eq!(lines[2].translation, "无论艰难险阻");
    }

    #[test]
    fn host_can_skip_secondary_split_when_api_roles_take_precedence() {
        let rows = vec![
            crate::lyrics::sources::HostRow {
                start: 629,
                end: 2485,
                text: "멈춘 시간 속".into(),
                secondary: "寻找在停滞的时间里\n蒙村  西甘  嗖".into(),
                cells: vec![],
            },
            crate::lyrics::sources::HostRow {
                start: 2485,
                end: 5325,
                text: "잠든 너를 찾아가".into(),
                secondary: "陷入沉睡的你\n赞等  挠了  恰加嘎".into(),
                cells: vec![],
            },
            crate::lyrics::sources::HostRow {
                start: 7246,
                end: 9521,
                text: "결국 너의 곁인 걸".into(),
                secondary: "终会去到你的身边\ngiol谷  挠诶  giot亲  勾".into(),
                cells: vec![],
            },
        ];
        let raw = crate::lyrics::sources::host(rows, false, false);
        assert!(raw.lines.iter().all(|l| l.romanization.is_empty()));
        assert!(raw.lines[0].translation.contains('\n'));
    }

    #[test]
    fn ignores_ambiguous_or_insufficient_cjk_pairs() {
        let mut bilingual = vec![
            ko_line("멈춘 시간 속", "在停止的时间里\n在停止的時間裡", 1000),
            ko_line("잠든 너를 찾아가", "寻找沉睡的你\n尋找沉睡的你", 3000),
            ko_line("아무리 막아도", "无论怎么阻挡\n無論怎麼阻擋", 5000),
        ];
        split(&mut bilingual, false);
        assert!(bilingual.iter().all(|l| l.romanization.is_empty()));

        let mut repeated = vec![
            ko_line("멈춘 시간 속", "寻找在停滞的时间里\n蒙村  西甘  嗖", 1000),
            ko_line("멈춘 시간 속", "寻找在停滞的时间里\n蒙村  西甘  嗖", 5000),
            ko_line("멈춘 시간 속", "寻找在停滞的时间里\n蒙村  西甘  嗖", 9000),
        ];
        split(&mut repeated, false);
        assert!(repeated.iter().all(|l| l.romanization.is_empty()));
    }
}
