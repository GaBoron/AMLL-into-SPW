use super::model::*;
use std::collections::HashSet;
use std::fmt::Write;

fn escape(value: &str) -> String {
    value
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}
fn stamp(ms: i64) -> String {
    let ms = ms.max(0);
    format!(
        "{:02}:{:02}:{:02}.{:03}",
        ms / 3600000,
        ms / 60000 % 60,
        ms / 1000 % 60,
        ms % 1000
    )
}
fn span(out: &mut String, start: i64, end: i64) {
    write!(out, r#" begin="{}" end="{}""#, stamp(start), stamp(end)).unwrap();
}
fn secondary(out: &mut String, role: &str, lang: &str, text: &str) {
    if text.is_empty() {
        return;
    }
    write!(out, r#"<span ttm:role="{role}""#).unwrap();
    if !lang.trim().is_empty() {
        write!(out, r#" xml:lang="{}""#, escape(lang)).unwrap();
    }
    write!(out, ">{}</span>", escape(text)).unwrap();
}
pub fn write(doc: &Document) -> String {
    if let Some(original) = &doc.original_ttml {
        return original.clone();
    }
    let mut out = String::from(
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
            write!(
                out,
                r#"<amll:meta key="{}" value="{}"/>"#,
                escape(&meta.key),
                escape(value)
            )
            .unwrap();
        }
    }
    let mut agents = HashSet::new();
    for line in &doc.lines {
        if !line.agent.trim().is_empty() && agents.insert(&line.agent) {
            write!(
                out,
                r#"<ttm:agent type="person" xml:id="{}"/>"#,
                escape(&line.agent)
            )
            .unwrap();
        }
    }
    out.push_str("</metadata></head><body><div>");
    for line in &doc.lines {
        out.push_str("<p");
        span(&mut out, line.start_ms, line.end_ms);
        if !line.agent.is_empty() {
            write!(out, r#" ttm:agent="{}""#, escape(&line.agent)).unwrap();
        }
        if line.background {
            out.push_str(r#" ttm:role="x-bg""#)
        }
        if !line.section.is_empty() {
            write!(out, r#" itunes:song-part="{}""#, escape(&line.section)).unwrap();
        }
        out.push('>');
        for word in &line.words {
            out.push_str("<span");
            if word.timed {
                span(&mut out, word.start_ms, word.end_ms)
            }
            if word.ruby.is_empty() {
                write!(out, ">{}</span>", escape(&word.text)).unwrap();
            } else {
                write!(
                    out,
                    r#" tts:ruby="container"><span tts:ruby="base">{}</span>"#,
                    escape(&word.text)
                )
                .unwrap();
                if word.ruby_syllables.is_empty() {
                    write!(
                        out,
                        r#"<span tts:ruby="text">{}</span>"#,
                        escape(&word.ruby)
                    )
                    .unwrap();
                }
                for ruby in &word.ruby_syllables {
                    out.push_str(r#"<span tts:ruby="text""#);
                    if ruby.timed {
                        span(&mut out, ruby.start_ms, ruby.end_ms)
                    }
                    write!(out, ">{}</span>", escape(&ruby.text)).unwrap();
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
