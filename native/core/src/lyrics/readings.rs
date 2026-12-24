use super::{alignment, cantonese, kana, korean, model::*};

#[derive(Clone, Debug, PartialEq)]
pub struct Reading {
    pub start: usize,
    pub end: usize,
    pub roman: String,
    pub annotate: bool,
}
impl Reading {
    pub fn new(start: usize, end: usize, roman: impl Into<String>) -> Self {
        Self {
            start,
            end,
            roman: roman.into(),
            annotate: true,
        }
    }
    pub fn literal(start: usize, end: usize, text: &str) -> Self {
        Self {
            start,
            end,
            roman: text.to_owned(),
            annotate: false,
        }
    }
    pub fn ruby(&self) -> Annotation {
        Annotation::new(self.start, self.end, &self.roman)
    }
}
pub fn generated(spans: &[Reading]) -> Vec<Annotation> {
    spans
        .iter()
        .filter(|r| r.annotate && !r.roman.trim().is_empty())
        .map(Reading::ruby)
        .collect()
}
pub fn han(c: char) -> bool {
    matches!(c,'〇'|'\u{3400}'..='\u{4dbf}'|'\u{4e00}'..='\u{9fff}'|'\u{f900}'..='\u{faff}'|'\u{20000}'..='\u{323af}')
}
pub fn hangul(c: char) -> bool {
    matches!(c,'가'..='힣'|'\u{1100}'..='\u{11ff}'|'\u{3130}'..='\u{318f}')
}
pub fn kana(c: char) -> bool {
    matches!(c,'ぁ'..='ゖ'|'ァ'..='ヺ'|'ｦ'..='ﾝ')
}

pub fn annotate(
    doc: &mut Document,
    japanese: bool,
    furigana: bool,
    cantonese: bool,
    korean: bool,
    languages: &[String],
) {
    let tags: Vec<_> = doc
        .metadata
        .iter()
        .filter(|m| m.key == "language")
        .flat_map(|m| m.values.clone())
        .collect();
    let yue_match = cantonese::matches(if languages.is_empty() {
        &tags
    } else {
        languages
    });
    let yue = cantonese && yue_match;
    doc.cantonese = yue;
    let ja = (japanese || furigana)
        && !yue
        && (tags.iter().any(|s| {
            matches!(
                s.to_lowercase().split(['-', '_']).next(),
                Some("ja" | "jpn")
            )
        }) || doc
            .lines
            .iter()
            .any(|l| l.words.iter().any(|w| w.text.chars().any(kana))));
    let mut remaining = 32_768;
    for line in &mut doc.lines {
        let text = line.text();
        let ko = text.chars().any(hangul);
        let kanji = text.chars().any(han);
        let has_kana = text.chars().any(kana);
        let jp = ja && !ko && (kanji || has_kana);
        if jp && !line.romanization.trim().is_empty() {
            line.romanization_above = japanese;
        }
        let size = text.encode_utf16().count();
        if size == 0 || size > remaining || size > 512 {
            continue;
        }
        if !(jp && furigana && kanji) && !line.romanization_syllables.is_empty() {
            continue;
        }
        let supplied = &line.romanization;
        let has_supplied = !supplied.trim().is_empty();
        let extra = if ko && (korean || has_supplied) {
            // Preserve Chinese phonetic ("空耳") transliterations instead of replacing them with generated Latin romaja.
            if has_supplied && supplied.chars().any(han) {
                continue;
            }
            let spans = korean::analyze(&text, true);
            match korean::align(&text, &spans, supplied) {
                Some(aligned) => aligned,
                None if korean => generated(&spans),
                None => continue,
            }
        } else if kanji && !ko && !has_kana && (yue || (yue_match && has_supplied)) {
            let spans = cantonese::analyze(&text);
            match cantonese::align(&text, &spans, supplied) {
                Some(aligned) => aligned,
                None if yue => generated(&spans),
                None => continue,
            }
        } else if jp && (japanese || kanji) {
            let roman = japanese && line.romanization_syllables.is_empty();
            let (spans, kana_ruby) = kana::analyze_japanese(&text, roman, furigana);
            if furigana && kanji {
                let authored = line.ruby();
                line.furigana = kana_ruby
                    .into_iter()
                    .filter(|a| {
                        !authored.iter().any(|b| {
                            a.overlaps(b) && b.syllables.iter().any(|s| s.text.chars().any(kana))
                        })
                    })
                    .collect();
            }
            if !roman {
                remaining -= size;
                continue;
            }
            if supplied.trim().is_empty() {
                generated(&spans)
            } else if let Some(result) = alignment::exact(&spans, supplied) {
                result
            } else if doc.origin == "HOST" && alignment::phonetic(&spans, supplied, true) {
                generated(&spans)
            } else {
                alignment::partial(&text, &spans, supplied)
            }
        } else {
            continue;
        };
        remaining -= size;
        let existing = line.ruby();
        for mut annotation in extra {
            if !existing.iter().any(|b| annotation.overlaps(b)) {
                annotation.generated = true;
                line.annotations.push(annotation);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn korean_doc(text: &str, romanization: &str) -> Document {
        Document::host(vec![Line {
            start_ms: 0,
            end_ms: 2000,
            words: vec![Word::new(text, 0, 2000, false)],
            romanization: romanization.into(),
            ..Default::default()
        }])
    }

    #[test]
    fn preserves_chinese_phonetic_romanization_when_korean_auto_ruby_is_enabled() {
        for roman in ["蒙村  西甘  嗖", "giol谷  挠诶  giot亲  勾"] {
            let mut doc = korean_doc("멈춘 시간 속", roman);
            annotate(&mut doc, false, false, false, true, &[]);
            assert_eq!(doc.lines[0].romanization, roman);
            assert!(doc.lines[0].annotations.is_empty());
        }
    }

    #[test]
    fn still_generates_korean_romaja_for_unaligned_latin_romanization() {
        let mut doc = korean_doc("멈춘 시간 속", "not matching latin");
        annotate(&mut doc, false, false, false, true, &[]);
        assert!(!doc.lines[0].annotations.is_empty());
    }
}
