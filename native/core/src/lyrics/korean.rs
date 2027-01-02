use super::{model::Annotation, readings::Reading};
use regex::Regex;
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

const INITIALS: [char; 19] = [
    'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ', 'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ',
    'ㅌ', 'ㅍ', 'ㅎ',
];
const FINALS: [char; 28] = [
    ' ', 'ㄱ', 'ㄲ', 'ㄳ', 'ㄴ', 'ㄵ', 'ㄶ', 'ㄷ', 'ㄹ', 'ㄺ', 'ㄻ', 'ㄼ', 'ㄽ', 'ㄾ', 'ㄿ', 'ㅀ',
    'ㅁ', 'ㅂ', 'ㅄ', 'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ',
];
const VOWELS: [&str; 21] = [
    "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we",
    "wi", "yu", "eu", "ui", "i",
];
const ONSETS: [&str; 19] = [
    "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p",
    "h",
];
const SPELLED: [&str; 28] = [
    "", "k", "k", "ks", "n", "nj", "nh", "t", "l", "lk", "lm", "lp", "ls", "lt", "lp", "lh", "m",
    "p", "ps", "t", "t", "ng", "t", "t", "k", "t", "p", "h",
];
const LINKED: [&str; 28] = [
    "", "g", "kk", "ks", "n", "nj", "n", "d", "r", "lg", "lm", "lb", "ls", "lt", "lp", "r", "m",
    "b", "bs", "s", "ss", "ng", "j", "ch", "k", "t", "p", "",
];

struct Syllable {
    start: usize,
    end: usize,
    head: char,
    vowel: usize,
    tail: char,
}
fn reduce(c: char) -> char {
    match c {
        'ㄲ' | 'ㄳ' | 'ㄺ' | 'ㅋ' => 'ㄱ',
        'ㄵ' | 'ㄶ' => 'ㄴ',
        'ㄼ' | 'ㄽ' | 'ㄾ' | 'ㅀ' => 'ㄹ',
        'ㄻ' => 'ㅁ',
        'ㅄ' | 'ㄿ' | 'ㅍ' => 'ㅂ',
        'ㅅ' | 'ㅆ' | 'ㅈ' | 'ㅊ' | 'ㅌ' | 'ㅎ' => 'ㄷ',
        _ => c,
    }
}
fn spell(c: char) -> &'static str {
    match reduce(c) {
        'ㄱ' => "k",
        'ㄴ' => "n",
        'ㄷ' => "t",
        'ㄹ' => "l",
        'ㅁ' => "m",
        'ㅂ' => "p",
        'ㅇ' => "ng",
        _ => "",
    }
}
fn aspirated(c: char) -> Option<char> {
    match c {
        'ㄱ' | 'ㅋ' => Some('ㅋ'),
        'ㄷ' | 'ㅌ' => Some('ㅌ'),
        'ㅂ' | 'ㅍ' => Some('ㅍ'),
        'ㅈ' | 'ㅊ' => Some('ㅊ'),
        _ => None,
    }
}
fn palatal(c: char, vowel: usize) -> char {
    match (c, vowel) {
        ('ㄷ', 20) => 'ㅈ',
        ('ㅌ', 20) => 'ㅊ',
        _ => c,
    }
}
fn split(c: char) -> (char, char) {
    match c {
        'ㄳ' => ('ㄱ', 'ㅅ'),
        'ㄵ' => ('ㄴ', 'ㅈ'),
        'ㄺ' => ('ㄹ', 'ㄱ'),
        'ㄻ' => ('ㄹ', 'ㅁ'),
        'ㄼ' => ('ㄹ', 'ㅂ'),
        'ㄽ' => ('ㄹ', 'ㅅ'),
        'ㄾ' => ('ㄹ', 'ㅌ'),
        'ㄿ' => ('ㄹ', 'ㅍ'),
        'ㅄ' => ('ㅂ', 'ㅅ'),
        _ => (' ', c),
    }
}

fn connect(a: &mut Syllable, b: &mut Syllable) {
    if a.end != b.start || a.tail == ' ' {
        return;
    }
    if "ㅎㄶㅀ".contains(a.tail) {
        let rest = match a.tail {
            'ㄶ' => 'ㄴ',
            'ㅀ' => 'ㄹ',
            _ => ' ',
        };
        if b.head == 'ㅇ' {
            a.tail = rest
        } else if let Some(c) = aspirated(b.head) {
            a.tail = rest;
            b.head = c
        }
    }
    let (rest, moved) = split(a.tail);
    if b.head == 'ㅇ' {
        if !matches!(moved, 'ㅇ' | ' ') {
            a.tail = rest;
            b.head = palatal(moved, b.vowel)
        }
        return;
    }
    if b.head == 'ㅎ' {
        if let Some(c) = aspirated(moved).or_else(|| aspirated(reduce(moved))) {
            a.tail = rest;
            b.head = palatal(c, b.vowel);
        }
    }
    a.tail = reduce(a.tail);
    if b.head == 'ㄹ' && "ㄱㄷㅂㅁㅇ".contains(a.tail) {
        b.head = 'ㄴ'
    }
    if "ㄴㅁ".contains(b.head) {
        a.tail = match a.tail {
            'ㄱ' => 'ㅇ',
            'ㄷ' => 'ㄴ',
            'ㅂ' => 'ㅁ',
            c => c,
        }
    }
    if matches!((a.tail, b.head), ('ㄴ', 'ㄹ') | ('ㄹ', 'ㄴ')) {
        a.tail = 'ㄹ';
        b.head = 'ㄹ'
    }
}

pub fn analyze(text: &str, contextual: bool) -> Vec<Reading> {
    static CLUSTERS: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"[\u1100-\u1112][\u1161-\u1175][\u11a8-\u11c2]?|[가-힣][\u11a8-\u11c2]?")
            .unwrap()
    });
    let mut units = vec![];
    let mut byte_cursor = 0usize;
    let mut utf16_cursor = 0usize;
    for c in CLUSTERS.find_iter(text) {
        let mut normalized = c.as_str().nfc();
        let Some(point) = normalized.next().filter(|p| ('가'..='힣').contains(p)) else {
            continue;
        };
        if normalized.next().is_some() {
            continue;
        }
        let value = point as usize - 0xac00;
        utf16_cursor += text[byte_cursor..c.start()].encode_utf16().count();
        let start = utf16_cursor;
        let len_utf16 = c.as_str().encode_utf16().count();
        byte_cursor = c.end();
        utf16_cursor += len_utf16;
        units.push(Syllable {
            start,
            end: start + len_utf16,
            head: INITIALS[value / 588],
            vowel: value / 28 % 21,
            tail: FINALS[value % 28],
        });
    }
    if contextual {
        for i in 1..units.len() {
            let (a, b) = units.split_at_mut(i);
            connect(&mut a[i - 1], &mut b[0]);
        }
    }
    let mut output = vec![];
    let mut pos = 0;
    let utf16: Vec<_> = text.encode_utf16().collect();
    let literal = |a, b| {
        let s = String::from_utf16_lossy(&utf16[a..b]);
        s.chars()
            .any(char::is_alphanumeric)
            .then(|| Reading::literal(a, b, &s))
    };
    for (i, s) in units.iter().enumerate() {
        output.extend(literal(pos, s.start));
        pos = s.end;
        let head = if contextual
            && s.head == 'ㄹ'
            && i > 0
            && units[i - 1].end == s.start
            && units[i - 1].tail == 'ㄹ'
        {
            "l"
        } else {
            ONSETS[INITIALS.iter().position(|&c| c == s.head).unwrap_or(11)]
        };
        let tail = if contextual {
            spell(s.tail)
        } else {
            let idx = FINALS.iter().position(|&c| c == s.tail).unwrap_or(0);
            match units
                .get(i + 1)
                .filter(|n| n.start == s.end && n.head == 'ㅇ')
            {
                Some(n) if n.vowel == 20 && "ㄷㅌ".contains(s.tail) => {
                    if s.tail == 'ㄷ' {
                        "j"
                    } else {
                        "ch"
                    }
                }
                Some(_) => LINKED[idx],
                None => SPELLED[idx],
            }
        };
        output.push(Reading::new(
            s.start,
            s.end,
            format!("{}{}{}", head, VOWELS[s.vowel], tail),
        ));
    }
    output.extend(literal(pos, utf16.len()));
    output
}

fn normalize(s: &str) -> String {
    s.nfkc()
        .filter(|c| c.is_alphanumeric())
        .collect::<String>()
        .to_lowercase()
}
static TOKEN: LazyLock<Regex> = LazyLock::new(|| Regex::new("[A-Za-z0-9]+").unwrap());
static SYLLABLE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
    r"^(g|kk|gg|k|n|d|tt|dd|t|r|l|m|b|pp|bb|p|s|ss|x|j|jj|z|ch|q|c|h)?([wy]?(?:ae|eo|eu|oe|ue|ui|ei|a|e|i|o|u))(ng|ks|nj|nh|lk|lg|lm|lp|lb|ls|lt|lh|ps|bs|kk|ss|ch|[gkndtrlmbpsjh])?$"
).unwrap()
});
fn compatible(given: &str, expected: &str) -> bool {
    let (Some(a), Some(b)) = (SYLLABLE.captures(given), SYLLABLE.captures(expected)) else {
        return false;
    };
    let eq = |i: usize, groups: &[&str]| {
        let (a, b) = (
            a.get(i).map_or("", |v| v.as_str()),
            b.get(i).map_or("", |v| v.as_str()),
        );
        a == b
            || groups
                .iter()
                .any(|g| g.split(' ').any(|s| s == a) && g.split(' ').any(|s| s == b))
    };
    eq(
        1,
        &[
            "g k kk gg",
            "d t tt dd",
            "r l",
            "b p pp bb",
            "s ss x",
            "j jj z",
            "ch q c",
        ],
    ) && eq(3, &["k g kk", "t d s ss j ch h", "l r", "p b ps bs"])
        && (a[2] == b[2]
            || matches!(
                (&b[2], &a[2]),
                ("ae", "e" | "ei")
                    | ("e", "ae" | "ei")
                    | ("eo", "o" | "e")
                    | ("eu", "e" | "u")
                    | ("oe", "we" | "e")
                    | ("ui", "i" | "e")
                    | ("yae", "ye" | "yei")
                    | ("yeo", "yo" | "ye")
                    | ("wo", "weo")
                    | ("we", "oe" | "ei")
            ))
}

pub fn align(text: &str, spans: &[Reading], value: &str) -> Option<Vec<Annotation>> {
    if value.is_empty()
        || value.len() > 16384
        || value.contains(['\n', '\r'])
        || !spans.iter().any(|s| s.annotate)
    {
        return None;
    }
    let source = normalize(value);
    if source.is_empty() || !source.is_ascii() {
        return None;
    }
    let spelled = analyze(text, false);
    for options in [spans, spelled.as_slice()] {
        let mut combined = String::with_capacity(source.len());
        let mut span_lens = Vec::with_capacity(options.len());
        for r in options {
            let norm = normalize(&r.roman);
            span_lens.push(norm.len());
            combined.push_str(&norm);
        }
        if combined != source {
            continue;
        }
        let mut offsets = Vec::with_capacity(source.len());
        let mut buf = [0u8; 4];
        for (i, c) in value.char_indices() {
            let range = i..i + c.len_utf8();
            let count = if c.is_ascii() {
                usize::from(c.is_ascii_alphanumeric())
            } else {
                normalize(c.encode_utf8(&mut buf)).len()
            };
            for _ in 0..count {
                offsets.push(range.clone());
            }
        }
        let mut cursor = 0;
        let mut result = vec![];
        for (span, norm_len) in options.iter().zip(span_lens) {
            let end = cursor + norm_len;
            if end == cursor || (end < offsets.len() && offsets[end - 1] == offsets[end]) {
                return None;
            }
            if span.annotate {
                result.push(Annotation::new(
                    span.start,
                    span.end,
                    &value[offsets.get(cursor)?.start..offsets.get(end - 1)?.end],
                ));
            }
            cursor = end;
        }
        return Some(result);
    }

    let tokens: Vec<_> = TOKEN.find_iter(value).map(|m| m.as_str()).collect();
    if tokens.join("").to_lowercase() != source {
        return None;
    }
    let mut words = tokens.into_iter();
    let mut matched = 0;
    let mut result = vec![];
    for (index, span) in spans.iter().enumerate() {
        if !span.annotate {
            for literal in TOKEN.find_iter(&span.roman) {
                if !literal.as_str().eq_ignore_ascii_case(words.next()?) {
                    return None;
                }
            }
            continue;
        }
        let token = words.next()?;
        let lower = token.to_ascii_lowercase();
        if !SYLLABLE.is_match(&lower) {
            return None;
        }
        if compatible(&lower, &span.roman) || compatible(&lower, &spelled.get(index)?.roman) {
            matched += 1
        }
        result.push(Annotation::new(span.start, span.end, token));
    }
    (words.next().is_none() && result.len() >= 3 && matched * 5 >= result.len() * 4)
        .then_some(result)
}
