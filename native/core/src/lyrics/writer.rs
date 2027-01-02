use super::model::*;
use std::collections::HashSet;
use std::fmt::Write;

fn push_escaped(out: &mut String, value: &str) {
    let mut start = 0;
    for (idx, b) in value.bytes().enumerate() {
        let replacement = match b {
            b'&' => "&amp;",
            b'<' => "&lt;",
            b'>' => "&gt;",
            b'"' => "&quot;",
            b'\'' => "&apos;",
            _ => continue,
        };
        out.push_str(&value[start..idx]);
        out.push_str(replacement);
        start = idx + 1;
    }
    out.push_str(&value[start..]);
}
fn write_stamp(out: &mut String, ms: i64) {
    let ms = ms.max(0);
    write!(
        out,
        "{:02}:{:02}:{:02}.{:03}",
        ms / 3600000,
        ms / 60000 % 60,
        ms / 1000 % 60,
        ms % 1000
    )
    .unwrap();
}
fn span(out: &mut String, start: i64, end: i64) {
    out.push_str(r#" begin=""#);
    write_stamp(out, start);
    out.push_str(r#"" end=""#);
    write_stamp(out, end);
    out.push('"');
}
fn secondary(out: &mut String, role: &str, lang: &str, text: &str) {
    if text.is_empty() {
        return;
    }
    write!(out, r#"<span ttm:role="{role}""#).unwrap();
    if !lang.trim().is_empty() {
        out.push_str(r#" xml:lang=""#);
        push_escaped(out, lang);
        out.push('"');
    }
    out.push('>');
    push_escaped(out, text);
    out.push_str("</span>");
}
pub fn write(doc: &Document) -> String {
    if let Some(original) = &doc.original_ttml {
        return original.clone();
    }
    let mut out = String::with_capacity(512 + doc.lines.len() * 192);
    out.push_str(
        r#"<?xml version="1.0" encoding="UTF-8"?><tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" "#,
    );
    if !doc.metadata.is_empty() {
        out.push_str(r#"xmlns:amll="http://www.example.com/ns/amll" "#)
    }
    let timing = if doc
        .lines
        .iter()
        .any(|line| line.words.iter().any(|w| w.timed))
    {
        "Word"
    } else {
        "Line"
    };
    write!(out,r#"xmlns:itunes="http://music.apple.com/lyric-ttml-internal" xmlns:tts="http://www.w3.org/ns/ttml#styling" itunes:timing="{timing}"><head><metadata>"#).unwrap();
    for meta in &doc.metadata {
        for value in &meta.values {
            out.push_str(r#"<amll:meta key=""#);
            push_escaped(&mut out, &meta.key);
            out.push_str(r#"" value=""#);
            push_escaped(&mut out, value);
            out.push_str(r#""/>"#);
        }
    }
    let mut agents = HashSet::new();
    for line in &doc.lines {
        if !line.agent.trim().is_empty() && agents.insert(&line.agent) {
            out.push_str(r#"<ttm:agent type="person" xml:id=""#);
            push_escaped(&mut out, &line.agent);
            out.push_str(r#""/>"#);
        }
    }
    out.push_str("</metadata></head><body><div>");
    for line in &doc.lines {
        out.push_str("<p");
        span(&mut out, line.start_ms, line.end_ms);
        if !line.agent.is_empty() {
            out.push_str(r#" ttm:agent=""#);
            push_escaped(&mut out, &line.agent);
            out.push('"');
        }
        if line.background {
            out.push_str(r#" ttm:role="x-bg""#)
        }
        if !line.section.is_empty() {
            out.push_str(r#" itunes:song-part=""#);
            push_escaped(&mut out, &line.section);
            out.push('"');
        }
        out.push('>');
        for word in &line.words {
            out.push_str("<span");
            if word.timed {
                span(&mut out, word.start_ms, word.end_ms)
            }
            if word.ruby.is_empty() {
                out.push('>');
                push_escaped(&mut out, &word.text);
                out.push_str("</span>");
            } else {
                out.push_str(r#" tts:ruby="container"><span tts:ruby="base">"#);
                push_escaped(&mut out, &word.text);
                out.push_str("</span>");
                if word.ruby_syllables.is_empty() {
                    out.push_str(r#"<span tts:ruby="text">"#);
                    push_escaped(&mut out, &word.ruby);
                    out.push_str("</span>");
                }
                for ruby in &word.ruby_syllables {
                    out.push_str(r#"<span tts:ruby="text""#);
                    if ruby.timed {
                        span(&mut out, ruby.start_ms, ruby.end_ms)
                    }
                    out.push('>');
                    push_escaped(&mut out, &ruby.text);
                    out.push_str("</span>");
                }
                out.push_str("</span>");
            }
        }
        if line.translation_variants.is_empty() {
            secondary(&mut out, "x-translation", "", &line.translation);
        }
        for trans in &line.translation_variants {
            secondary(&mut out, "x-translation", &trans.language, &trans.text)
        }
        secondary(&mut out, "x-roman", "", &line.romanization);
        out.push_str("</p>");
    }
    out.push_str("</div></body></tt>");
    out
}
