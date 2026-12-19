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
    let chars: Vec<_> = text.chars().collect();
    let mut out = vec![];
    let mut i = 0;
    let mut pos = 0;
    while i < chars.len() {
        if !han(chars[i]) {
            let c = chars[i];
            let end = pos + c.len_utf16();
            if c.is_alphanumeric() {
                out.push(Reading::literal(pos, end, &c.to_string()));
            }
            i += 1;
            pos = end;
            continue;
        }
        let limit = chars[i..].iter().take(6).take_while(|c| han(**c)).count();
        let (count, chosen) = (1..=limit)
            .rev()
            .find_map(|n| {
                let word = chars[i..i + n].iter().collect::<String>();
                Some((n, *DICTIONARY.get(word.as_str())?.first()?))
            })
            .unwrap_or((1, ""));
        let mut values = chosen.split(' ');
        for c in &chars[i..i + count] {
            let end = pos + c.len_utf16();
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
    for span in spans {
        let mut candidates = vec![span.roman.as_str()];
        if span.annotate {
            if let Some(values) = DICTIONARY.get(chars[&span.start].to_string().as_str()) {
                candidates.extend(values);
            }
        }
        let mut next = std::collections::BTreeMap::new();
        for (cursor, history) in &states {
            for variant in &candidates {
                let form = variant
                    .to_ascii_lowercase()
                    .chars()
                    .filter(|c| *c != ' ' && (numbered || !c.is_ascii_digit()))
                    .collect::<String>();
                if form.is_empty() || !source[*cursor..].starts_with(&form) {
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
