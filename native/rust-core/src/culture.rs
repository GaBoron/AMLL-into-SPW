use std::collections::HashMap;
use std::sync::OnceLock;
static POEMS: OnceLock<Vec<[&'static str; 4]>> = OnceLock::new();
const RAW_POEMS: &str = include_str!("../../../src/main/resources/poetry/poems.tsv");
static CANTONESE: OnceLock<HashMap<&'static str, &'static str>> = OnceLock::new();
const RAW_JYUTPING: &str = include_str!("../../../src/main/resources/romanization/jyutping.tsv");

pub fn poem(index: usize) -> [&'static str; 4] {
    let all = POEMS.get_or_init(|| {
        RAW_POEMS
            .lines()
            .filter(|s| !s.starts_with('#'))
            .filter_map(|s| {
                let mut p = s.splitn(4, '\t');
                Some([p.next()?, p.next()?, p.next()?, p.next()?])
            })
            .collect()
    });
    all.get(index % all.len().max(1))
        .copied()
        .unwrap_or(["", "", "", ""])
}
pub fn hangul(input: &str) -> String {
    let onset = [
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t",
        "p", "h",
    ];
    let vowel = [
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo",
        "we", "wi", "yu", "eu", "ui", "i",
    ];
    let tail = [
        "", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l", "l", "l", "p", "l", "m", "p",
        "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t",
    ];
    input
        .chars()
        .filter_map(|c| {
            let n = (c as usize).checked_sub(0xac00)?;
            if n >= 11172 {
                return None;
            }
            Some(format!(
                "{}{}{}",
                onset[n / 588],
                vowel[n % 588 / 28],
                tail[n % 28]
            ))
        })
        .collect::<Vec<_>>()
        .join(" ")
}
pub fn jyutping(input: &str) -> String {
    let map = CANTONESE.get_or_init(|| {
        RAW_JYUTPING
            .lines()
            .filter(|s| !s.starts_with('#'))
            .filter_map(|line| {
                let (key, values) = line.split_once('\t')?;
                Some((key, values.split('|').next()?))
            })
            .collect()
    });
    let boundary: Vec<_> = input
        .char_indices()
        .map(|(i, _)| i)
        .chain([input.len()])
        .collect();
    let mut result = Vec::new();
    let mut i = 0;
    while i + 1 < boundary.len() {
        let mut found = None;
        for end in ((i + 1)..=(i + 6).min(boundary.len() - 1)).rev() {
            if let Some(&read) = map.get(&input[boundary[i]..boundary[end]]) {
                found = Some((end, read));
                break;
            }
        }
        if let Some((end, read)) = found {
            result.push(read);
            i = end;
        } else {
            i += 1;
        }
    }
    result.join(" ")
}
#[test]
fn keeps_poetry_punctuation_and_basic_romanization() {
    let p = poem(0);
    assert!(!p[0].is_empty() && p[3].contains('。'));
    assert_eq!(hangul("Start 한글!"), "han geul");
    assert!(!jyutping("廣東").is_empty());
}
