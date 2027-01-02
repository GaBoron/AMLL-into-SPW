use regex::Regex;
use serde::{Deserialize, Serialize};
use std::sync::LazyLock;
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Debug, Default, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct Word {
    pub text: String,
    pub start_ms: i64,
    pub end_ms: i64,
    pub timed: bool,
    pub ruby: String,
    pub ruby_syllables: Vec<Syllable>,
}

impl Word {
    pub fn new(text: impl Into<String>, start_ms: i64, end_ms: i64, timed: bool) -> Self {
        Self {
            text: text.into(),
            start_ms,
            end_ms,
            timed,
            ..Self::default()
        }
    }
}

#[derive(Clone, Debug, Default, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct Syllable {
    pub text: String,
    pub start_ms: i64,
    pub end_ms: i64,
    pub timed: bool,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize, PartialEq)]
pub struct Annotation {
    // Positions belong to the JVM's UTF-16 layout, not UTF-8 byte indices.
    pub start: usize,
    pub end: usize,
    pub syllables: Vec<Syllable>,
    pub distribute: bool,
    pub generated: bool,
}
impl Annotation {
    pub fn new(start: usize, end: usize, text: impl Into<String>) -> Self {
        Self {
            start,
            end,
            syllables: vec![Syllable {
                text: text.into(),
                ..Default::default()
            }],
            distribute: false,
            generated: false,
        }
    }
    pub fn overlaps(&self, other: &Self) -> bool {
        self.start < other.end && other.start < self.end
    }
}

#[derive(Clone, Debug, Deserialize, Serialize, PartialEq, Eq, Hash)]
pub struct Translation {
    pub language: String,
    pub text: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize, PartialEq)]
#[serde(rename_all = "camelCase", default)]
pub struct Line {
    pub start_ms: i64,
    pub end_ms: i64,
    pub words: Vec<Word>,
    pub translation: String,
    pub romanization: String,
    pub agent: String,
    pub background: bool,
    pub duet: bool,
    pub group: i32,
    pub section: String,
    pub romanization_syllables: Vec<Syllable>,
    pub annotations: Vec<Annotation>,
    pub furigana: Vec<Annotation>,
    pub romanization_above: bool,
    pub translation_variants: Vec<Translation>,
}

impl Line {
    pub fn text(&self) -> String {
        self.words.iter().map(|w| w.text.as_str()).collect()
    }
    pub fn translation(&self, lang: &str) -> &str {
        if self.translation_variants.is_empty() {
            &self.translation
        } else {
            select(&self.translation_variants, lang)
        }
    }
    pub fn ruby(&self) -> Vec<Annotation> {
        let mut out = Vec::with_capacity(self.words.len() + self.annotations.len());
        let mut pos = 0;
        for word in &self.words {
            let end = pos + word.text.encode_utf16().count();
            if !word.ruby.trim().is_empty() && pos < end {
                let a = if word.ruby_syllables.is_empty() {
                    Annotation::new(pos, end, &word.ruby)
                } else {
                    Annotation {
                        start: pos,
                        end,
                        distribute: false,
                        generated: false,
                        syllables: word.ruby_syllables.clone(),
                    }
                };
                out.push(a);
            }
            pos = end;
        }
        let authored_len = out.len();
        for a in &self.annotations {
            if a.start < a.end
                && a.end <= pos
                && a.syllables.iter().any(|s| !s.text.trim().is_empty())
                && !out[..authored_len]
                    .get(out[..authored_len].partition_point(|b| b.end <= a.start))
                    .is_some_and(|b| b.overlaps(a))
            {
                out.push(a.clone());
            }
        }
        out.sort_by_key(|a| a.start);
        out
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Metadata {
    pub key: String,
    pub values: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Document {
    pub lines: Vec<Line>,
    pub origin: String,
    pub source: String,
    pub metadata: Vec<Metadata>,
    pub original_ttml: Option<String>,
    #[serde(default)]
    pub cantonese: bool,
}

impl Document {
    pub fn host(lines: Vec<Line>) -> Self {
        Self {
            lines,
            origin: "HOST".into(),
            source: "HOST".into(),
            metadata: vec![],
            original_ttml: None,
            cantonese: false,
        }
    }
    pub fn plain(&self, language: &str, translated: bool) -> String {
        let mut result = vec![];
        for line in &self.lines {
            let text = line.text();
            if text.trim().is_empty() {
                continue;
            }
            result.push(text);
            if translated {
                let translation = line.translation(language);
                if !translation.trim().is_empty() {
                    result.push(translation.to_owned());
                }
            }
        }
        result.join("\n")
    }
}

pub fn instrumental(texts: &[String]) -> bool {
    static NOTICE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
        r"^(?:(?:(?:此|本)(?:歌曲?|[乐樂]曲)[为為](?:[没沒]有填[词詞]的)?)?[纯純]音[乐樂](?:[请請]您?欣[赏賞])?|instrumental(?:pleaseenjoy)?)?$"
    ).unwrap()
    });
    static SEPARATORS: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"[\s\p{P}\p{Z}\uFEFF]+").unwrap());
    texts.iter().all(|text| {
        let key = text.nfkc().collect::<String>().to_lowercase();
        NOTICE.is_match(&SEPARATORS.replace_all(&key, ""))
    })
}

struct Language {
    tag: String,
    primary: String,
    script: String,
}
fn language(value: &str) -> Language {
    let normalized = value.trim().to_lowercase().replace('_', "-");
    let mut parts: Vec<_> = normalized.split('-').collect();
    parts[0] = match parts[0] {
        "zho" | "chi" => "zh",
        "eng" => "en",
        "jpn" => "ja",
        "kor" => "ko",
        v => v,
    };
    let script = parts
        .iter()
        .skip(1)
        .copied()
        .find(|s| s.len() == 4)
        .unwrap_or_else(|| {
            if parts[0] != "zh" {
                ""
            } else if parts.iter().any(|s| matches!(*s, "cn" | "sg" | "my")) {
                "hans"
            } else if parts.iter().any(|s| matches!(*s, "tw" | "hk" | "mo")) {
                "hant"
            } else {
                ""
            }
        });
    Language {
        tag: parts.join("-"),
        primary: parts[0].into(),
        script: script.into(),
    }
}

pub fn select<'a>(variants: &'a [Translation], requested: &str) -> &'a str {
    let lang = language(if requested.trim().is_empty() {
        "zh-CN"
    } else {
        requested
    });
    let mut best = "";
    let mut score = 0;
    for item in variants.iter().filter(|v| !v.text.trim().is_empty()) {
        let candidate = language(&item.language);
        let rank = if candidate.tag == lang.tag {
            5
        } else if candidate.primary.is_empty() {
            1
        } else if candidate.primary != lang.primary {
            0
        } else if !lang.script.is_empty() && lang.script == candidate.script {
            4
        } else if candidate.script.is_empty() {
            3
        } else {
            2
        };
        if rank > score {
            best = &item.text;
            score = rank;
        }
    }
    best
}
