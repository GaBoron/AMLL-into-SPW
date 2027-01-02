use super::{
    model::Annotation,
    readings::{han, Reading},
};
use std::{collections::HashMap, sync::LazyLock};

static DICTIONARY: LazyLock<HashMap<&str, Vec<&str>>> = LazyLock::new(|| {
    include_str!("../../../../src/main/resources/romanization/jyutping.tsv")
        .lines()
        .filter(|row| !row.starts_with('#'))
        .filter_map(|row| row.split_once('\t'))
        .map(|(key, values)| (key, values.split('|').collect()))
        .collect()
});

pub fn matches(values: &[String]) -> bool {
    values
        .iter()
        .flat_map(|s| {
            s.split([
                ',', '，', ';', '；', '/', '|', '、', '\r', '\n', '(', ')', '（', '）',
            ])
        })
        .any(|part| {
            let part = part.trim().to_lowercase().replace('_', "-");
            matches!(
                part.as_str(),
                "粤语"
                    | "粵語"
                    | "广东话"
                    | "廣東話"
                    | "广州话"
                    | "廣州話"
                    | "广府话"
                    | "廣府話"
                    | "cantonese"
                    | "yue"
                    | "zh-yue"
            ) || part.starts_with("yue-")
                || part.starts_with("zh-yue-")
        })
}

pub fn analyze(text: &str) -> Vec<Reading> {
    let chars: Vec<(usize, char)> = text.char_indices().collect();
    let mut out = vec![];
    let mut i = 0;
    let mut pos = 0;
    while i < chars.len() {
        let (byte_start, c) = chars[i];
        if !han(c) {
            let end = pos + c.len_utf16();
            if c.is_alphanumeric() {
                out.push(Reading::literal(pos, end, &text[byte_start..byte_start + c.len_utf8()]));
            }
            i += 1;
            pos = end;
            continue;
        }
        let limit = chars[i..]
            .iter()
            .take(6)
            .take_while(|(_, ch)| han(*ch))
            .count();
        let (count, chosen) = (1..=limit)
            .rev()
            .find_map(|n| {
                let (last_b, last_c) = chars[i + n - 1];
                let word = &text[byte_start..last_b + last_c.len_utf8()];
                Some((n, *DICTIONARY.get(word)?.first()?))
            })
            .unwrap_or((1, ""));
        let mut values = chosen.split(' ');
        for &(_, ch) in &chars[i..i + count] {
            let end = pos + ch.len_utf16();
            out.push(Reading::new(pos, end, values.next().unwrap_or("")));
            pos = end;
        }
        i += count;
    }
    out
}

// Try the contextual reading first, then each dictionary alternative for that character.
pub fn align(text: &str, spans: &[Reading], value: &str) -> Option<Vec<Annotation>> {
    if value.trim().is_empty()
        || value.len() > 4096
        || value.contains(['\n', '\r'])
        || spans.is_empty()
    {
        return None;
    }
    let letters: Vec<_> = value
        .char_indices()
        .filter(|(_, c)| c.is_alphanumeric())
        .collect();
    if letters
        .iter()
        .any(|(_, c)| !c.is_ascii_alphabetic() && !('1'..='6').contains(c))
    {
        return None;
    }
    let source = letters
        .iter()
        .map(|(_, c)| c.to_ascii_lowercase())
        .collect::<String>();
    let numbered = source.chars().any(|c| c.is_ascii_digit());
    let mut pos = 0;
    let chars = text
        .chars()
        .map(|c| {
            let start = pos;
            pos += c.len_utf16();
            (start, c)
        })
        .collect::<HashMap<_, _>>();
    let mut states = std::collections::BTreeMap::from([(0usize, vec![])]);
    let mut char_buf = [0u8; 4];
    for span in spans {
        let mut raw_candidates = vec![span.roman.as_str()];
        if span.annotate {
            let key = chars[&span.start].encode_utf8(&mut char_buf);
            if let Some(values) = DICTIONARY.get(key) {
                raw_candidates.extend(values);
            }
        }
        let forms: Vec<String> = raw_candidates
            .into_iter()
            .map(|variant| {
                variant
                    .chars()
                    .filter(|c| *c != ' ' && (numbered || !c.is_ascii_digit()))
                    .map(|c| c.to_ascii_lowercase())
                    .collect::<String>()
            })
            .filter(|form| !form.is_empty())
            .collect();
        let mut next = std::collections::BTreeMap::new();
        for (cursor, history) in &states {
            for form in &forms {
                if !source[*cursor..].starts_with(form.as_str()) {
                    continue;
                }
                let end = cursor + form.len();
                next.entry(end).or_insert_with(|| {
                    let mut path: Vec<Annotation> = history.clone();
                    if span.annotate {
                        path.push(Annotation::new(
                            span.start,
                            span.end,
                            &value[letters[*cursor].0..letters[end - 1].0 + 1],
                        ))
                    }
                    path
                });
            }
        }
        if next.is_empty() || next.len() > 64 {
            return None;
        }
        states = next;
    }
    states.remove(&source.len())
}
