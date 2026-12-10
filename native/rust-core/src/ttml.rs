//! TTML sidecars and raw submissions share the same XML decoder. Nothing resolves external entities.
use crate::algorithms::{self, ttml_time};
use crate::mod_state::{Row, Span};
use roxmltree::{Document, Node, ParsingOptions};
const MAX: i64 = 604_800_000;

type Elem<'a, 'x> = Node<'a, 'x>;
fn attr<'a>(n: Elem<'a, '_>, key: &str) -> Option<&'a str> {
    n.attributes().find(|a| a.name() == key).map(|a| a.value())
}
fn role<'a>(n: Elem<'a, '_>) -> &'a str {
    attr(n, "role").unwrap_or("")
}
fn translated(n: Elem<'_, '_>) -> bool {
    matches!(role(n), "x-translation" | "translation")
}
fn roman(n: Elem<'_, '_>) -> bool {
    matches!(role(n), "x-roman" | "x-romanization" | "x-transliteration")
}
fn bg(n: Elem<'_, '_>) -> bool {
    role(n) == "x-bg"
}
fn inherited<'a>(n: Elem<'a, '_>, name: &str) -> Option<&'a str> {
    n.ancestors()
        .filter(|p| p.is_element())
        .find_map(|p| attr(p, name))
}
fn text_branch(n: Elem<'_, '_>) -> String {
    n.descendants()
        .filter(|p| {
            p.is_text()
                && !p
                    .ancestors()
                    .take_while(|x| *x != n)
                    .any(|k| k.is_element() && bg(k))
        })
        .filter_map(|p| p.text())
        .collect::<String>()
        .trim()
        .to_owned()
}
fn separate(n: Elem<'_, '_>, root: Elem<'_, '_>) -> bool {
    n.ancestors()
        .skip(1)
        .take_while(|x| *x != root)
        .any(|a| a.is_element() && (bg(a) || translated(a) || roman(a)))
}
#[derive(Clone, Copy)]
struct Clock {
    rate: f64,
    ticks: f64,
    apple: bool,
}
impl Clock {
    fn bounds(self, n: Elem<'_, '_>, parent: (i64, i64)) -> Option<(i64, i64)> {
        let resolve = |key: &str| -> Option<Option<i64>> {
            match attr(n, key).filter(|s| !s.trim().is_empty()) {
                None => Some(None),
                Some(s) => ttml_time(s, self.rate, self.ticks).map(|t| {
                    Some(
                        if self.apple || s.contains(':') || s.parse::<f64>().is_ok() {
                            t
                        } else {
                            parent.0.saturating_add(t)
                        },
                    )
                }),
            }
        };
        let start = resolve("begin")?.unwrap_or(parent.0);
        let end = match resolve("end")? {
            Some(end) => end,
            None => match attr(n, "dur") {
                Some(d) => start.saturating_add(ttml_time(d, self.rate, self.ticks)?),
                None => parent.1,
            },
        };
        Some((start, if self.apple { end } else { end.min(parent.1) }))
    }
    fn collect(
        self,
        n: Elem<'_, '_>,
        root: Elem<'_, '_>,
        range: (i64, i64),
        timed: bool,
        spans: &mut Vec<Span>,
        depth: u8,
    ) -> Option<()> {
        if depth >= 64 || spans.len() > 4096 {
            return None;
        }
        if n.is_text() {
            let text = n.text()?;
            if !text.is_empty() {
                spans.push(Span {
                    text: text.to_owned(),
                    start: range.0,
                    end: if timed { range.1 } else { range.0 },
                });
            }
            return Some(());
        }
        if !n.is_element()
            || (n != root && (translated(n) || roman(n) || bg(n)))
            || matches!(
                attr(n, "ruby"),
                Some("text" | "textContainer" | "delimiter")
            )
        {
            return Some(());
        }
        if n.tag_name().name() == "br" {
            spans.push(Span {
                text: " ".into(),
                start: range.0,
                end: range.0,
            });
            return Some(());
        }
        let interval = if n == root {
            range
        } else {
            self.bounds(n, range)?
        };
        let timed = timed
            || (n != root
                && ["begin", "end", "dur"]
                    .iter()
                    .any(|key| attr(n, key).is_some()));
        let mut previous = interval.0;
        for child in n.children() {
            let parent = if attr(n, "timeContainer") == Some("seq") {
                (previous, interval.1)
            } else {
                interval
            };
            self.collect(child, root, parent, timed, spans, depth + 1)?;
            if child.is_element() {
                let end = self.bounds(child, parent)?.1;
                if end != MAX {
                    previous = end;
                }
            }
        }
        Some(())
    }
}
pub fn decode(xml: &str, offset: i64, language: &str) -> Option<Vec<Row>> {
    if xml.len() > 4_000_000 || !(-86_400_000..=86_400_000).contains(&offset) {
        return None;
    }
    let opts = ParsingOptions {
        allow_dtd: false,
        nodes_limit: 100_000,
        ..ParsingOptions::default()
    };
    let document = Document::parse_with_options(xml.trim_start_matches('\u{feff}'), opts).ok()?;
    let root = document.root_element();
    if root.tag_name().name() != "tt"
        || root
            .tag_name()
            .namespace()
            .is_some_and(|s| s != "http://www.w3.org/ns/ttml")
    {
        return None;
    }
    let read = |key: &str, fallback: f64| {
        attr(root, key)
            .and_then(|s| s.parse::<f64>().ok())
            .filter(|&f| f.is_finite() && f > 0.0)
            .unwrap_or(fallback)
    };
    let mut rate = read("frameRate", 30.0);
    if let Some(scale) = attr(root, "frameRateMultiplier") {
        let v: Vec<_> = scale
            .split_whitespace()
            .filter_map(|s| s.parse::<f64>().ok())
            .collect();
        if v.len() == 2 && v[0] > 0.0 && v[1] > 0.0 {
            rate *= v[0] / v[1];
        }
    }
    let clock = Clock {
        rate,
        ticks: read("tickRate", 1.0),
        apple: matches!(attr(root, "timing"), Some("Word" | "Line"))
            || root
                .namespaces()
                .any(|n| matches!(n.name(), Some("itunes" | "amll"))),
    };
    let shift = |x: i64| x.saturating_add(offset).clamp(0, MAX);
    let cantonese = inherited(root, "lang").is_some_and(|tag| {
        tag.eq_ignore_ascii_case("yue")
            || tag.to_ascii_lowercase().starts_with("yue-")
            || tag.to_ascii_lowercase().starts_with("zh-yue")
    });
    let mut rows = Vec::new();
    let mut group = 0;
    for p in root.descendants().filter(|n| {
        n.is_element()
            && n.tag_name().name() == "p"
            && n.ancestors()
                .any(|a| a.is_element() && a.tag_name().name() == "body")
    }) {
        if group >= 5000 {
            return None;
        }
        let ancestors: Vec<_> = p.ancestors().filter(|n| n.is_element()).collect();
        if ancestors.len() >= 64 {
            return None;
        }
        let range = ancestors
            .iter()
            .rev()
            .try_fold((0, MAX), |bounds, n| clock.bounds(*n, bounds))?;
        let secondary: Vec<_> = p
            .descendants()
            .skip(1)
            .filter(|n| n.is_element() && !separate(*n, p))
            .collect();
        let key = attr(p, "key").or_else(|| attr(p, "id"));
        let attached: Vec<_> = key
            .map(|k| {
                root.descendants()
                    .filter(|n| {
                        n.is_element()
                            && n.tag_name().name() == "text"
                            && attr(*n, "for") == Some(k)
                    })
                    .collect()
            })
            .unwrap_or_default();
        let backgrounds = secondary.iter().copied().filter(|n| bg(*n));
        for (voice, n) in std::iter::once(p).chain(backgrounds).enumerate() {
            let bounds = if n == p {
                range
            } else {
                clock.bounds(n, range)?
            };
            let mut spans = Vec::new();
            clock.collect(
                n,
                n,
                bounds,
                attr(root, "timing") == Some("Word"),
                &mut spans,
                0,
            )?;
            let main = spans.iter().map(|s| s.text.as_str()).collect::<String>();
            if main.trim().is_empty() {
                continue;
            }
            let mut translations: Vec<(String, String)> = n
                .descendants()
                .skip(1)
                .filter(|t| t.is_element() && translated(*t) && !separate(*t, n))
                .map(|t| (translation_lang(t), text_branch(t)))
                .collect();
            let mut romanization: Vec<String> = n
                .descendants()
                .skip(1)
                .filter(|t| t.is_element() && roman(*t) && !separate(*t, n))
                .map(text_branch)
                .collect();
            if voice == 0 {
                for a in &attached {
                    let parent = a.parent_element().map(|x| x.tag_name().name());
                    if parent == Some("translation") {
                        translations.push((translation_lang(*a), text_branch(*a)));
                    }
                    if parent == Some("transliteration") {
                        romanization.push(text_branch(*a));
                    }
                }
            }
            let options: Vec<_> = translations
                .iter()
                .map(|(tag, text)| (tag.as_str(), !text.trim().is_empty()))
                .collect();
            let translation = algorithms::translation(language, &options)
                .map(|i| translations[i].1.clone())
                .unwrap_or_default();
            let mut end = bounds.1;
            if end == MAX {
                end = spans
                    .iter()
                    .filter(|x| x.end < MAX)
                    .map(|x| x.end)
                    .max()
                    .unwrap_or(bounds.0);
            }
            let start = shift(bounds.0);
            end = shift(end);
            for span in &mut spans {
                span.start = shift(span.start);
                span.end = shift(span.end).min(end.max(span.start));
            }
            if attr(root, "timing") == Some("Line") || !spans.iter().any(|s| s.end > s.start) {
                spans.clear();
            }
            let ruby = n
                .descendants()
                .filter(|n| n.is_element() && attr(*n, "ruby") == Some("text"))
                .filter_map(|t| t.text())
                .collect::<Vec<_>>()
                .join(" ");
            if !ruby.is_empty() {
                romanization.push(ruby);
            }
            if romanization.is_empty() && cantonese {
                let reading = crate::culture::jyutping(&main);
                if !reading.is_empty() {
                    romanization.push(reading);
                }
            }
            rows.push(Row {
                main,
                translation,
                translations,
                romanization: romanization.join(" "),
                spans,
                start,
                end,
                background: voice != 0 || bg(n),
                group,
                duet: inherited(n, "agent").is_some_and(|a| a != "v1"),
            });
        }
        group += 1;
    }
    if rows.is_empty()
        || !root
            .descendants()
            .any(|n| n.is_element() && ["begin", "end", "dur"].iter().any(|k| attr(n, k).is_some()))
    {
        None
    } else {
        Some(rows)
    }
}
fn translation_lang(n: Elem<'_, '_>) -> String {
    n.ancestors()
        .filter(|p| p.is_element())
        .take_while(|p| {
            matches!(
                p.tag_name().name(),
                "text" | "span" | "translation" | "translations"
            )
        })
        .find_map(|p| p.attribute(("http://www.w3.org/XML/1998/namespace", "lang")))
        .unwrap_or("")
        .to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn apple_timing_words_bg_and_language() {
        let xml = r#"<tt xmlns="http://www.w3.org/ns/ttml" xmlns:i="urn:itunes" xmlns:m="http://www.w3.org/ns/ttml#metadata" i:timing="Word"><body><div><p begin="1s" end="4s" i:key="L1"><span begin="1s" end="2s">A</span><span begin="2s" end="3s">B</span><span m:role="x-translation" xml:lang="zh-Hant">繁</span><span m:role="x-translation" xml:lang="zh-CN">简</span><span begin="2s" end="4s" m:role="x-bg">回声</span></p></div></body></tt>"#;
        let rows = decode(
            &xml.replace("xmlns:i=", "xmlns:itunes=")
                .replace("i:", "itunes:"),
            100,
            "zh-CN",
        )
        .unwrap();
        assert_eq!(rows.len(), 2);
        assert_eq!(rows[0].main, "AB");
        assert_eq!(rows[0].start, 1100);
        assert_eq!(rows[0].translation, "简");
        assert!(rows[1].background);
        assert_eq!(rows[1].group, rows[0].group);
    }
    #[test]
    fn rejects_dtd_and_wrong_namespace() {
        assert!(decode(r#"<!DOCTYPE tt [<!ENTITY x SYSTEM "file:///nope">]><tt><body><p begin="1s">&x;</p></body></tt>"#,0,"zh").is_none());
        assert!(
            decode(
                r#"<tt xmlns="urn:wrong"><body><p begin="1s">hi</p></body></tt>"#,
                0,
                "zh"
            )
            .is_none()
        );
    }
}

#[test]
fn normal_ttml_offsets_from_parent() {
    let xml = "<tt><body><div begin='1s'><p begin='2s' dur='1s'>词</p></div></body></tt>";
    let rows = decode(xml, 0, "zh-CN").unwrap();
    assert_eq!((rows[0].start, rows[0].end), (3000, 4000));
}
