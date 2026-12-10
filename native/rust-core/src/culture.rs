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
    const L: &str = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";
    const T: &str = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ";
    const ONSET: [&str; 19] = [
        "g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t",
        "p", "h",
    ];
    const VOWEL: [&str; 21] = [
        "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo",
        "we", "wi", "yu", "eu", "ui", "i",
    ];
    struct Syllable {
        start: usize,
        end: usize,
        initial: char,
        vowel: usize,
        tail: char,
    }
    fn reduced(x: char) -> char {
        match x {
            'ㄲ' | 'ㄳ' | 'ㄺ' | 'ㅋ' => 'ㄱ',
            'ㄵ' | 'ㄶ' => 'ㄴ',
            'ㄼ' | 'ㄽ' | 'ㄾ' | 'ㅀ' => 'ㄹ',
            'ㄻ' => 'ㅁ',
            'ㅄ' | 'ㄿ' | 'ㅍ' => 'ㅂ',
            'ㅅ' | 'ㅆ' | 'ㅈ' | 'ㅊ' | 'ㅌ' | 'ㅎ' => 'ㄷ',
            _ => x,
        }
    }
    fn aspirate(x: char) -> Option<char> {
        match x {
            'ㄱ' | 'ㅋ' => Some('ㅋ'),
            'ㄷ' | 'ㅌ' => Some('ㅌ'),
            'ㅂ' | 'ㅍ' => Some('ㅍ'),
            'ㅈ' | 'ㅊ' => Some('ㅊ'),
            _ => None,
        }
    }
    fn palatal(x: char, v: usize) -> char {
        if v == 20 {
            match x {
                'ㄷ' => 'ㅈ',
                'ㅌ' => 'ㅊ',
                _ => x,
            }
        } else {
            x
        }
    }
    fn split(x: char) -> (char, char) {
        match x {
            'ㄳ' => ('ㄱ', 'ㅅ'),
            'ㄵ' => ('ㄴ', 'ㅈ'),
            'ㄺ' => ('ㄹ', 'ㄱ'),
            'ㄻ' => ('ㄹ', 'ㅁ'),
            'ㄼ' => ('ㄹ', 'ㅂ'),
            'ㄽ' => ('ㄹ', 'ㅅ'),
            'ㄾ' => ('ㄹ', 'ㅌ'),
            'ㄿ' => ('ㄹ', 'ㅍ'),
            'ㅄ' => ('ㅂ', 'ㅅ'),
            _ => (' ', x),
        }
    }
    let mut chars = input.char_indices().peekable();
    let mut syllables = Vec::new();
    while let Some((start, c)) = chars.next() {
        let cp = c as usize;
        let mut end = start + c.len_utf8();
        let n = if (0xac00..=0xd7a3).contains(&cp) {
            cp - 0xac00
        } else if (0x1100..=0x1112).contains(&cp)
            && chars
                .peek()
                .is_some_and(|(_, v)| ('\u{1161}'..='\u{1175}').contains(v))
        {
            let (j, v) = chars.next().unwrap();
            end = j + v.len_utf8();
            let t = if chars
                .peek()
                .is_some_and(|(_, t)| ('\u{11a8}'..='\u{11c2}').contains(t))
            {
                let (j, t) = chars.next().unwrap();
                end = j + t.len_utf8();
                t as usize - 0x11a7
            } else {
                0
            };
            (cp - 0x1100) * 588 + (v as usize - 0x1161) * 28 + t
        } else {
            continue;
        };
        syllables.push(Syllable {
            start,
            end,
            initial: L.chars().nth(n / 588).unwrap(),
            vowel: n % 588 / 28,
            tail: T.chars().nth(n % 28).unwrap(),
        });
    }
    for j in 1..syllables.len() {
        let (left, right) = syllables.split_at_mut(j);
        let (a, b) = (&mut left[j - 1], &mut right[0]);
        if a.end != b.start || a.tail == ' ' {
            continue;
        }
        if matches!(a.tail, 'ㅎ' | 'ㄶ' | 'ㅀ') {
            let residual = match a.tail {
                'ㄶ' => 'ㄴ',
                'ㅀ' => 'ㄹ',
                _ => ' ',
            };
            if b.initial == 'ㅇ' {
                a.tail = residual;
            } else if let Some(x) = aspirate(b.initial) {
                a.tail = residual;
                b.initial = x;
            }
        }
        if b.initial == 'ㅇ' {
            if a.tail == 'ㅇ' {
                continue;
            }
            let (residual, moved) = split(a.tail);
            if moved != ' ' {
                a.tail = residual;
                b.initial = palatal(moved, b.vowel);
            }
            continue;
        }
        if b.initial == 'ㅎ' {
            let (residual, moved) = split(a.tail);
            if let Some(x) = aspirate(moved).or_else(|| aspirate(reduced(moved))) {
                a.tail = residual;
                b.initial = palatal(x, b.vowel);
            }
        }
        a.tail = reduced(a.tail);
        if b.initial == 'ㄹ' && "ㄱㄷㅂㅁㅇ".contains(a.tail) {
            b.initial = 'ㄴ';
        }
        if "ㄴㅁ".contains(b.initial) {
            a.tail = match a.tail {
                'ㄱ' => 'ㅇ',
                'ㄷ' => 'ㄴ',
                'ㅂ' => 'ㅁ',
                x => x,
            };
        }
        if (a.tail == 'ㄴ' && b.initial == 'ㄹ') || (a.tail == 'ㄹ' && b.initial == 'ㄴ') {
            a.tail = 'ㄹ';
            b.initial = 'ㄹ';
        }
    }
    syllables
        .iter()
        .enumerate()
        .map(|(i, s)| {
            let previous_l =
                i > 0 && syllables[i - 1].end == s.start && syllables[i - 1].tail == 'ㄹ';
            let initial = if s.initial == 'ㄹ' && previous_l {
                "l"
            } else {
                ONSET[L.chars().position(|x| x == s.initial).unwrap()]
            };
            let tail = match reduced(s.tail) {
                'ㄱ' => "k",
                'ㄴ' => "n",
                'ㄷ' => "t",
                'ㄹ' => "l",
                'ㅁ' => "m",
                'ㅂ' => "p",
                'ㅇ' => "ng",
                _ => "",
            };
            format!("{initial}{}{tail}", VOWEL[s.vowel])
        })
        .collect::<Vec<_>>()
        .join(" ")
}
#[test]
fn hangul_changes_only_across_adjacent_syllables() {
    assert_eq!(hangul("같이"), "ga chi");
    assert_eq!(hangul("같 이"), "gat i");
    assert_eq!(hangul("같이"), "ga chi");
    assert_eq!(hangul("국물"), "gung mul");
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
