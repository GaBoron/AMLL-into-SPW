use super::{
    model::{Annotation, Syllable},
    readings::Reading,
};
use regex::Regex;
use std::ops::Range;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

// Each normalized byte maps back to the entire original glyph (including a macron).
struct Source {
    letters: String,
    indices: Vec<Range<usize>>,
}
impl Source {
    fn new(text: &str) -> Self {
        let mut letters = String::with_capacity(text.len());
        let mut indices = Vec::with_capacity(text.len());
        let mut utf8_buf = [0u8; 4];
        for (i, c) in text.char_indices() {
            if c.is_ascii() {
                if c.is_ascii_alphanumeric() {
                    letters.push(c.to_ascii_lowercase());
                    indices.push(i..i + 1);
                }
                continue;
            }
            let lower = c.to_lowercase().next().unwrap_or(c);
            let mapped = match lower {
                'ā' => Some("aa"),
                'ī' => Some("ii"),
                'ū' => Some("uu"),
                'ē' => Some("ee"),
                'ō' => Some("ou"),
                _ => None,
            };
            if let Some(exp) = mapped {
                letters.push_str(exp);
                indices.extend(std::iter::repeat_n(i..i + c.len_utf8(), exp.len()));
            } else {
                let s = c.encode_utf8(&mut utf8_buf);
                let start_len = letters.len();
                for nc in s.nfkc().filter(char::is_ascii_alphanumeric) {
                    letters.push(nc.to_ascii_lowercase());
                }
                let added = letters.len() - start_len;
                if added > 0 {
                    indices.extend(std::iter::repeat_n(i..i + c.len_utf8(), added));
                }
            }
        }
        for (from, to) in [
            ("shi", "si"),
            ("chi", "ti"),
            ("tsu", "tu"),
            ("fu", "hu"),
            ("ji", "zi"),
            ("wo", "o"),
        ] {
            let mut pos = 0;
            while let Some(offset) = letters[pos..].find(from) {
                let start = pos + offset;
                let end = start + from.len();
                let original = indices[start].start..indices[end - 1].end;
                letters.replace_range(start..end, to);
                indices.splice(start..end, std::iter::repeat_n(original, to.len()));
                pos = start + to.len();
            }
        }
        Self { letters, indices }
    }
    fn boundary(&self, i: usize) -> bool {
        i == 0 || i == self.letters.len() || self.indices[i - 1].end <= self.indices[i].start
    }
    fn range(&self, i: usize, j: usize) -> Range<usize> {
        self.indices[i].start..self.indices[j - 1].end
    }
}

fn variants(roman: &str) -> Vec<String> {
    let norm = Source::new(roman).letters;
    let mut values = vec![norm.clone()];
    for (from, to) in [
        ("ou", "oo"),
        ("ou", "o"),
        ("uu", "u"),
        ("oo", "ou"),
        ("ei", "ee"),
        ("ee", "ei"),
    ] {
        if norm.contains(from) {
            values.push(norm.replace(from, to))
        }
    }
    match roman {
        "wa" => values.push("ha".into()),
        "e" => values.push("he".into()),
        _ => (),
    }
    values.retain(|s| !s.is_empty());
    values
}

pub fn exact(spans: &[Reading], value: &str) -> Option<Vec<Annotation>> {
    if spans.is_empty()
        || value.contains('\n')
        || value.len() > 16384
        || spans.iter().any(|s| s.roman.is_empty())
    {
        return None;
    }
    let source = Source::new(value);
    exact_with_source(spans, value, &source)
}

fn exact_with_source(spans: &[Reading], value: &str, source: &Source) -> Option<Vec<Annotation>> {
    let mut states = vec![vec![]; spans.len() + 1];
    states[0].push((0usize, Vec::<Annotation>::new()));
    for (i, r) in spans.iter().enumerate() {
        let paths = std::mem::take(&mut states[i]);
        if paths.len() > 64 {
            return None;
        }
        let mut attempts = vec![(1, r.end, variants(&r.roman))];
        if let Some(next) = spans
            .get(i + 1)
            .filter(|n| r.annotate && n.annotate && n.start == r.end)
        {
            let pair = format!("{}{}", r.roman.chars().last()?, next.roman);
            if matches!(
                pair.as_str(),
                "aa" | "ii" | "uu" | "ee" | "oo" | "ou" | "ei"
            ) {
                attempts.push((2, next.end, variants(&format!("{}{}", r.roman, next.roman))));
            }
        }
        for (cursor, history) in paths {
            for (count, end, forms) in &attempts {
                for form in forms {
                    let stop = cursor + form.len();
                    if !source.letters[cursor..].starts_with(form) || !source.boundary(stop) {
                        continue;
                    }
                    let raw = &value[source.range(cursor, stop)];
                    if *count == 2 && !raw.to_lowercase().contains(['ā', 'ī', 'ū', 'ē', 'ō']) {
                        continue;
                    }
                    let mut next = history.clone();
                    if r.annotate {
                        next.push(Annotation::new(r.start, *end, raw));
                    }
                    let entry = (stop, next);
                    if !states[i + count].contains(&entry) {
                        states[i + count].push(entry)
                    }
                }
            }
        }
    }
    let mut done = states
        .pop()?
        .into_iter()
        .filter(|s| s.0 == source.letters.len());
    let (_, result) = done.next()?;
    done.next().is_none().then_some(result)
}

fn distance(a: &str, b: &str, max: usize) -> bool {
    if max == 0 {
        return a == b;
    }
    if a.len().abs_diff(b.len()) > max {
        return false;
    }
    let mut costs: Vec<usize> = (0..=b.len()).collect();
    for (i, x) in a.bytes().enumerate() {
        let mut diagonal = costs[0];
        costs[0] = i + 1;
        for (j, y) in b.bytes().enumerate() {
            let above = costs[j + 1];
            costs[j + 1] = if x == y {
                diagonal
            } else {
                1 + above.min(costs[j]).min(diagonal)
            };
            diagonal = above;
        }
    }
    costs[b.len()] <= max
}

pub fn phonetic(spans: &[Reading], value: &str, column: bool) -> bool {
    static SEPARATOR: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[\p{P}\s\p{Zs}]+").unwrap());
    if spans.is_empty()
        || spans.iter().any(|r| !r.annotate || r.roman.is_empty())
        || value.len() > 4096
        || value.contains('\n')
    {
        return false;
    }
    let parts: Vec<_> = SEPARATOR.split(value).filter(|s| !s.is_empty()).collect();
    if parts.len() < 3
        || parts
            .iter()
            .any(|s| !s.chars().all(|c| c.is_ascii_alphabetic()))
    {
        return false;
    }
    let actual = parts.join("").to_ascii_lowercase();
    let expected = spans.iter().map(|s| s.roman.as_str()).collect::<String>();
    if !(6..=512).contains(&actual.len()) || !(6..=512).contains(&expected.len()) {
        return false;
    }
    let vowels = |s: &str| {
        s.chars()
            .filter(|c| "aeiou".contains(*c))
            .collect::<String>()
    };
    let (a, b) = (vowels(&actual), vowels(&expected));
    let n = a.len().min(b.len());
    n >= 4
        && distance(&a, &b, if column { n / 7 } else { 0 })
        && distance(
            &actual,
            &expected,
            actual.len().max(expected.len()) * if column { 40 } else { 30 } / 100,
        )
}

// Bounded dynamic alignment. Only contiguous runs of at least three letters anchor ruby.
pub fn partial(text: &str, spans: &[Reading], value: &str) -> Vec<Annotation> {
    if value.len() > 16384 {
        return vec![];
    }
    let source = Source::new(value);
    partial_with_source(text, spans, value, &source)
}

fn partial_with_source(
    text: &str,
    spans: &[Reading],
    value: &str,
    source: &Source,
) -> Vec<Annotation> {
    let m = source.letters.len();
    let n = spans.len();
    if m == 0 || n == 0 || (n + 1) * (m + 1) > 300_000 {
        return vec![];
    }
    let mut cells = vec![(i32::MIN / 2, 0i32); (n + 1) * (m + 1)];
    let idx = |i: usize, j: usize| i * (m + 1) + j;
    cells[0] = (0, 0);
    for i in 0..=n {
        let forms = spans.get(i).map_or_else(Vec::new, |r| variants(&r.roman));
        for j in 0..=m {
            let (score, last) = cells[idx(i, j)];
            let mut update = |a, b, s, v| {
                let cell = &mut cells[idx(a, b)];
                if s > cell.0 {
                    *cell = (s, v)
                }
            };
            if i < n {
                update(i + 1, j, score - 2, -1)
            }
            if j < m {
                update(i, j + 1, score - 1, -2)
            }
            if !source.boundary(j) {
                continue;
            }
            for form in &forms {
                let end = j + form.len();
                if source.letters[j..].starts_with(form) && source.boundary(end) {
                    update(
                        i + 1,
                        end,
                        score + form.len() as i32 * 4 + i32::from(last > 0),
                        form.len() as i32,
                    )
                }
            }
        }
    }
    let (mut i, mut j) = (n, m);
    let mut runs: Vec<Vec<(usize, usize, usize)>> = vec![];
    while i > 0 || j > 0 {
        match cells[idx(i, j)].1 {
            -1 => i -= 1,
            -2 => j -= 1,
            0 => return vec![],
            step => {
                if !runs
                    .last()
                    .and_then(|r| r.last())
                    .is_some_and(|entry| entry.0 == i && entry.1 == j)
                {
                    runs.push(vec![]);
                }
                runs.last_mut().unwrap().push((i - 1, j - step as usize, j));
                i -= 1;
                j -= step as usize;
            }
        }
    }
    runs.retain(|r| r.iter().map(|(_, a, b)| b - a).sum::<usize>() >= 3);
    let anchors: Vec<_> = runs.into_iter().flatten().rev().collect();
    let matched = anchors.iter().map(|(_, a, b)| b - a).sum::<usize>();
    if matched < 4 || matched * 10 < m * 4 {
        return vec![];
    }
    let utf16: Vec<_> = text.encode_utf16().collect();
    let mut out = vec![];
    let mut a = 0;
    let mut b = 0;
    for (index, from, to) in anchors {
        let span = &spans[index];
        let range = source.range(from, to);
        if !remainder(&mut out, &utf16, a, span.start, &value[b..range.start]) {
            return vec![];
        }
        if span.annotate {
            out.push(Annotation::new(span.start, span.end, &value[range.clone()]));
        }
        a = span.end;
        b = range.end;
    }
    if !remainder(&mut out, &utf16, a, utf16.len(), &value[b..]) {
        return vec![];
    }
    out
}

fn remainder(out: &mut Vec<Annotation>, base: &[u16], start: usize, end: usize, raw: &str) -> bool {
    let text = raw.trim();
    if Source::new(text).letters.is_empty() {
        return true;
    }
    let raw = String::from_utf16_lossy(&base[start..end]);
    let trimmed = raw.trim_start_matches(|c: char| !c.is_alphanumeric());
    let start = start + raw[..raw.len() - trimmed.len()].encode_utf16().count();
    let end = start
        + trimmed
            .trim_end_matches(|c: char| !c.is_alphanumeric())
            .encode_utf16()
            .count();
    if start >= end {
        return false;
    }
    static PART: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\S+\s*").unwrap());
    let syllables = PART
        .find_iter(text)
        .map(|m| Syllable {
            text: m.as_str().into(),
            ..Default::default()
        })
        .collect();
    out.push(Annotation {
        start,
        end,
        distribute: true,
        generated: true,
        syllables,
    });
    true
}

pub fn matches(text: &str, spans: &[Reading], value: &str) -> bool {
    if value.len() > 16384 {
        return false;
    }
    let source = Source::new(value);
    let can_exact = !spans.is_empty()
        && !value.contains('\n')
        && !spans.iter().any(|s| s.roman.is_empty());
    if (can_exact && exact_with_source(spans, value, &source).is_some())
        || phonetic(spans, value, false)
    {
        return true;
    }
    let partial = partial_with_source(text, spans, value, &source);
    let matched = partial
        .iter()
        .filter(|r| !r.distribute)
        .flat_map(|a| &a.syllables)
        .map(|s| Source::new(&s.text).letters.len())
        .sum::<usize>();
    let mut remaining = source.letters;
    let len = remaining.len();
    for literal in spans.iter().filter(|r| !r.annotate) {
        let word = Source::new(&literal.roman).letters;
        remaining = remaining.replacen(&word, "", 1);
    }
    matched >= 4
        && (matched * 100 >= remaining.len() * 65
            || (matched + len - remaining.len()) * 10 >= len * 7)
}
