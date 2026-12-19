use super::{model::*, writer};
use regex::Regex;
use std::{
    collections::{HashMap, HashSet},
    ops::Range,
    sync::LazyLock,
};
use unicode_normalization::UnicodeNormalization;

fn pairs(s: &str) -> Vec<Range<usize>> {
    let mut out = vec![];
    let mut stack = vec![];
    let mut start = 0;
    for (offset, c) in s.char_indices() {
        match c {
            '(' | '（' => {
                if stack.is_empty() {
                    start = offset
                }
                stack.push(if c == '(' { ')' } else { '）' });
            }
            ')' | '）' => {
                if stack.pop() != Some(c) {
                    return vec![];
                }
                if stack.is_empty() {
                    out.push(start..offset + c.len_utf8())
                }
            }
            _ => (),
        }
    }
    if stack.is_empty() {
        out
    } else {
        vec![]
    }
}

fn outside(text: &str, parts: &[Range<usize>]) -> Vec<Range<usize>> {
    let mut cursor = 0;
    let mut out = vec![];
    for p in parts {
        if cursor < p.start {
            out.push(cursor..p.start)
        }
        cursor = p.end;
    }
    if cursor < text.len() {
        out.push(cursor..text.len())
    }
    out
}

fn inside(text: &str, range: &Range<usize>) -> Range<usize> {
    let offset = if text[range.clone()].starts_with('(') {
        1
    } else {
        3
    };
    range.start + offset..range.end - offset
}

fn unwrap(mut s: &str) -> &str {
    s = s.trim();
    // Avoid repeatedly rescanning extremely deep or malformed nested input.
    for _ in 0..64 {
        let parts = pairs(s);
        if parts.len() != 1 || parts[0] != (0..s.len()) {
            break;
        }
        s = s[inside(s, &parts[0])].trim();
    }
    s
}

fn cut_words(words: &[Word], parts: &[Range<usize>]) -> Option<Vec<Word>> {
    let mut cursor = 0;
    let mut output = vec![];
    for word in words {
        let end = cursor + word.text.len();
        let text = parts
            .iter()
            .filter_map(|r| {
                let from = r.start.max(cursor);
                let to = r.end.min(end);
                (from < to).then(|| &word.text[from - cursor..to - cursor])
            })
            .collect::<String>();
        if !text.is_empty() {
            if text != word.text && (!word.ruby.is_empty() || !word.ruby_syllables.is_empty()) {
                return None;
            }
            output.push(Word {
                text,
                ..word.clone()
            });
        }
        cursor = end;
    }
    Some(output)
}

pub fn unwrap_words(words: Vec<Word>) -> Vec<Word> {
    let text = words.iter().map(|w| w.text.as_str()).collect::<String>();
    let inner = unwrap(&text);
    let start = inner.as_ptr() as usize - text.as_ptr() as usize;
    cut_words(&words, std::slice::from_ref(&(start..start + inner.len()))).unwrap_or(words)
}

fn strip_heading(line: &mut Line, text: &str, offset: usize) {
    let units = text[..offset].encode_utf16().count();
    if line
        .annotations
        .iter()
        .any(|a| a.start < units && a.end > units)
    {
        return;
    }
    if let Some(words) = cut_words(&line.words, std::slice::from_ref(&(offset..text.len()))) {
        line.words = words;
        line.annotations.retain_mut(|a| {
            if a.start < units {
                return false;
            }
            a.start -= units;
            a.end -= units;
            true
        });
    }
}

fn heading(text: &str) -> Option<(String, usize)> {
    static MARKER: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^[\s\uFEFF]*([^:：\r\n]{1,48})[:：]\s*").unwrap());
    const CREDITS:&str="词 曲 作词 作曲 作詞 作編曲 作词作曲 作詞作曲 编曲 編曲 词曲 詞曲 演唱 原唱 歌手 制作 製作 制作人 製作人 混音 录音 錄音 母带 母帶 翻译 翻譯 音译 音譯 歌词 歌詞 歌名 专辑 專輯 发行 發行 出品 监制 監製 lyrics lyricist composer arranger producer artist title album vocal vocals";
    let m = MARKER.captures(text)?;
    let name = m[1].trim().trim_matches(['[', ']', '【', '】']);
    if !name.chars().any(char::is_alphabetic)
        || name.chars().any(|c| {
            !(c.is_alphanumeric() || c.is_whitespace() || ".·・_-&/、+＋()（）'’".contains(c))
        })
        || name.matches(['(', '（']).count() != name.matches([')', '）']).count()
    {
        return None;
    }
    let key = name
        .nfkc()
        .filter(|c| !c.is_whitespace())
        .collect::<String>()
        .to_lowercase();
    if key
        .split(['/', '&', '+', '、'])
        .any(|piece| CREDITS.split_whitespace().any(|x| x == piece))
    {
        return None;
    }
    Some((
        match key.as_str() {
            "男声" | "男聲" => "男".into(),
            "女声" | "女聲" => "女".into(),
            _ => key,
        },
        m[0].len(),
    ))
}

#[derive(Clone, Default)]
struct Voice {
    agent: String,
    duet: bool,
    background: bool,
}
#[derive(Default)]
struct Speakers {
    by_name: HashMap<String, Voice>,
    used: HashSet<String>,
    current: Voice,
    next: usize,
}
impl Speakers {
    fn lookup(&mut self, key: String) -> Voice {
        let joint = key.contains(['/', '&', '+', '、'])
            && key
                .split(['/', '&', '+', '、'])
                .all(|part| matches!(part, "男" | "女") || self.by_name.contains_key(part));
        if joint
            || matches!(
                key.as_str(),
                "合" | "合唱"
                    | "合声"
                    | "全体"
                    | "齐唱"
                    | "众人"
                    | "all"
                    | "together"
                    | "chorus"
                    | "ensemble"
            )
        {
            return Voice::default();
        }
        if matches!(
            key.as_str(),
            "和声" | "伴唱" | "背景" | "背景人声" | "backing" | "background" | "bg"
        ) {
            return Voice {
                background: true,
                ..self.current.clone()
            };
        }
        let duet = self.by_name.len() % 2 == 1;
        self.by_name
            .entry(key)
            .or_insert_with(|| loop {
                self.next += 1;
                let agent = format!("auto-voice-{}", self.next);
                if self.used.insert(agent.clone()) {
                    break Voice {
                        agent,
                        duet,
                        background: false,
                    };
                }
            })
            .clone()
    }

    fn expand(&mut self, mut line: Line, out: &mut Vec<Line>) {
        static FEAT: LazyLock<Regex> =
            LazyLock::new(|| Regex::new(r"(?i)^(?:feat\.?|ft\.?|featuring)(?:\s|\.|$)").unwrap());
        let mut text = line.text();
        if text.encode_utf16().count() > 16384 {
            out.push(line);
            return;
        }
        let marker = heading(&text).map(|(key, end)| {
            self.current = self.lookup(key);
            end
        });
        if !line.agent.trim().is_empty() || line.duet || line.background {
            out.push(line);
            return;
        }
        if let Some(offset) = marker {
            if offset == text.len() {
                return;
            }
            strip_heading(&mut line, &text, offset);
            text = line.text();
        }
        line.agent.clone_from(&self.current.agent);
        line.duet = self.current.duet;
        line.background = self.current.background;
        let brackets: Vec<_> = pairs(&text)
            .into_iter()
            .filter(|part| !text[inside(&text, part)].trim().is_empty())
            .collect();
        if brackets.is_empty()
            || brackets.len() > 32
            || brackets
                .iter()
                .any(|r| FEAT.is_match(text[inside(&text, r)].trim()))
            || !line.annotations.is_empty()
            || !line.romanization_syllables.is_empty()
            || line
                .words
                .iter()
                .any(|w| !w.ruby.is_empty() || !w.ruby_syllables.is_empty())
        {
            out.push(line);
            return;
        }
        let primary = outside(&text, &brackets);
        if brackets.len() == 1 && primary.iter().all(|r| text[r.clone()].trim().is_empty()) {
            line.background = true;
            line.words = unwrap_words(line.words);
            transform(&mut line, |s| unwrap(s).into());
            out.push(line);
            return;
        }
        let mut lead = line.clone();
        lead.words = cut_words(&line.words, &primary).unwrap_or_default();
        if lead.text().trim().is_empty() {
            out.push(line);
            return;
        }
        transform(&mut lead, |s| secondary(s, brackets.len(), None));
        out.push(lead);
        for (i, part) in brackets.iter().enumerate() {
            let range = inside(&text, part);
            let inner = &text[range.clone()];
            let mut bg = line.clone();
            bg.words = cut_words(&line.words, &[range]).unwrap_or_default();
            if let Some((key, offset)) = heading(inner) {
                let own = self.lookup(key);
                bg.agent = own.agent;
                bg.duet = own.duet;
                strip_heading(&mut bg, inner, offset);
            }
            bg.words = unwrap_words(bg.words);
            if bg.words.is_empty() {
                continue;
            }
            bg.background = true;
            let timed = bg
                .words
                .iter()
                .filter(|w| w.timed && !w.text.trim().is_empty());
            if let Some(start) = timed.clone().map(|w| w.start_ms).min() {
                bg.start_ms = start;
                bg.end_ms = timed
                    .map(|w| w.end_ms)
                    .max()
                    .unwrap()
                    .max(start.saturating_add(1));
            }
            transform(&mut bg, |s| secondary(s, brackets.len(), Some(i)));
            out.push(bg);
        }
    }
}

fn transform(line: &mut Line, f: impl Fn(&str) -> String) {
    line.translation = f(&line.translation);
    line.romanization = f(&line.romanization);
    for item in &mut line.translation_variants {
        item.text = f(&item.text)
    }
}
fn secondary(s: &str, count: usize, index: Option<usize>) -> String {
    let parts = pairs(s);
    if parts.len() != count {
        return if index.is_some() {
            String::new()
        } else {
            s.into()
        };
    }
    match index {
        Some(i) => unwrap(&s[inside(s, &parts[i])]).into(),
        None => outside(s, &parts).into_iter().map(|r| &s[r]).collect(),
    }
}

pub fn apply(doc: &mut Document) {
    let mut speakers = Speakers::default();
    speakers
        .used
        .extend(doc.lines.iter().map(|l| l.agent.clone()));
    let mut output = vec![];
    let mut lead = None;
    for line in &doc.lines {
        let pos = output.len();
        speakers.expand(line.clone(), &mut output);
        for voice in &mut output[pos..] {
            if !voice.background {
                lead = Some((voice.start_ms, voice.end_ms, voice.group))
            } else if !line.background {
                if let Some((_, _, group)) =
                    lead.filter(|(start, end, _)| *start < voice.end_ms && voice.start_ms < *end)
                {
                    voice.group = group;
                }
            }
        }
    }
    if output != doc.lines {
        if doc.original_ttml.is_none() {
            doc.original_ttml = Some(writer::write(doc))
        }
        doc.lines = output;
    }
}
