use super::{model::*, sources::MAX_CHARS, voices};
use roxmltree::{Node, NodeId, ParsingOptions};
use std::collections::{HashMap, HashSet};

mod metadata;
mod sidecars;
use metadata::metadata;
use sidecars::{attach, secondary, voice_nodes};
const MAX_TIME: i64 = 604_800_000;
type Element<'a> = Node<'a, 'a>;
#[derive(Clone, Copy)]
struct Span {
    start: i64,
    end: i64,
}

fn attr<'a>(n: Element<'a>, key: &str) -> &'a str {
    n.attributes()
        .find(|v| v.name() == key)
        .map_or("", |v| v.value())
}

fn inherited<'a>(n: Element<'a>, key: &str) -> &'a str {
    n.ancestors()
        .map(|a| attr(a, key))
        .find(|s| !s.is_empty())
        .unwrap_or("")
}

fn role(n: Element<'_>) -> &str {
    attr(n, "role")
}
fn translation(n: Element<'_>) -> bool {
    matches!(role(n), "x-translation" | "translation")
}
fn roman(n: Element<'_>) -> bool {
    matches!(role(n), "x-roman" | "x-romanization" | "x-transliteration")
}
fn timed(n: Element<'_>) -> bool {
    ["begin", "end", "dur"]
        .iter()
        .any(|k| !attr(n, k).is_empty())
}
fn text(n: Element<'_>) -> String {
    n.descendants()
        .filter(|a| {
            a.is_text()
                && !a
                    .ancestors()
                    .take_while(|p| *p != n)
                    .any(|p| role(p) == "x-bg")
        })
        .filter_map(|a| a.text())
        .collect()
}
fn lang(n: Element<'_>) -> String {
    n.ancestors()
        .take_while(|a| {
            *a == n
                || matches!(
                    a.tag_name().name(),
                    "span" | "text" | "translation" | "translations"
                )
        })
        .find_map(|a| a.attribute((roxmltree::NS_XML_URI, "lang")))
        .unwrap_or("")
        .into()
}

struct Clock {
    fps: f64,
    ticks: f64,
    absolute: bool,
    ranges: HashMap<NodeId, Span>,
    has_time: bool,
}
impl Clock {
    fn new(root: Element<'_>) -> Self {
        let mut fps = attr(root, "frameRate").parse().unwrap_or(30.);
        let factors: Vec<f64> = attr(root, "frameRateMultiplier")
            .split_whitespace()
            .filter_map(|v| v.parse().ok())
            .collect();
        if let [a, b] = &factors[..] {
            if *b > 0. {
                fps *= a / b
            }
        }
        let ticks = attr(root, "tickRate").parse().unwrap_or(1.);
        let absolute = matches!(attr(root, "timing"), "Line" | "Word")
            || root
                .namespaces()
                .any(|ns| matches!(ns.name(), Some("amll" | "itunes")));
        Self {
            fps,
            ticks,
            absolute,
            ranges: HashMap::new(),
            has_time: false,
        }
    }
    fn millis(&self, raw: &str) -> Option<i64> {
        let raw = raw.trim();
        let num = |s: &str| s.parse::<f64>().ok().filter(|v| v.is_finite() && *v >= 0.);
        let ms = if raw.contains(':') {
            let parts = raw.split(':').map(num).collect::<Option<Vec<_>>>()?;
            match &parts[..] {
                [h, m, s, f] => h * 3600000. + m * 60000. + s * 1000. + f * 1000. / self.fps,
                [h, m, s] => h * 3600000. + m * 60000. + s * 1000.,
                [m, s] => m * 60000. + s * 1000.,
                _ => return None,
            }
        } else {
            let pos = raw
                .find(|c: char| c.is_ascii_alphabetic())
                .unwrap_or(raw.len());
            let unit = match &raw[pos..] {
                "ms" => 1.,
                "h" => 3600000.,
                "m" => 60000.,
                "s" | "" => 1000.,
                "f" => 1000. / self.fps,
                "t" => 1000. / self.ticks,
                _ => return None,
            };
            num(&raw[..pos])? * unit
        };
        (0.0..=MAX_TIME as f64)
            .contains(&ms)
            .then(|| ms.round() as i64)
    }

    fn resolve(&mut self, n: Element<'_>, parent: Span) -> Option<Span> {
        if let Some(s) = self.ranges.get(&n.id()) {
            return Some(*s);
        }
        self.has_time |= timed(n);
        let absolute = |s: &str| -> Option<i64> {
            let ms = self.millis(s)?;
            Some(
                if self.absolute || s.contains(':') || s.parse::<f64>().is_ok() {
                    ms
                } else {
                    parent.start + ms
                },
            )
        };
        let begin_attr = attr(n, "begin");
        let start = if begin_attr.is_empty() {
            parent.start
        } else {
            absolute(begin_attr)?
        };
        let end_attr = attr(n, "end");
        let end = if !end_attr.is_empty() {
            absolute(end_attr)?
        } else {
            let dur_attr = attr(n, "dur");
            if !dur_attr.is_empty() {
                start + self.millis(dur_attr)?
            } else {
                parent.end
            }
        };
        let end = if self.absolute {
            end
        } else {
            end.min(parent.end)
        };
        if start >= MAX_TIME || end < start || end > MAX_TIME {
            return None;
        }
        let span = Span { start, end };
        self.ranges.insert(n.id(), span);
        Some(span)
    }

    fn walk(&mut self, n: Element<'_>, parent: Span) -> Option<()> {
        if n.tag_name().name() == "head" {
            return Some(());
        }
        let mut span = self.resolve(n, parent)?;
        for child in n.children().filter(Node::is_element) {
            self.walk(child, span)?;
            if attr(n, "timeContainer") == "seq" {
                if let Some(range) = self.ranges.get(&child.id()).filter(|v| v.end != MAX_TIME) {
                    span.start = range.end;
                }
            }
        }
        Some(())
    }

    fn words(
        &mut self,
        n: Element<'_>,
        span: Span,
        explicit: bool,
        budget: &mut usize,
    ) -> Option<Vec<Word>> {
        let mut out = vec![];
        let mut rubies = HashMap::new();
        for node in n
            .descendants()
            .skip(1)
            .filter(|c| c.is_text() || c.tag_name().name() == "br")
        {
            let mut parents = vec![];
            for p in node.ancestors().skip(1).take_while(|p| *p != n) {
                parents.push(p);
            }
            if parents.iter().any(|p| {
                translation(*p)
                    || roman(*p)
                    || role(*p) == "x-bg"
                    || matches!(attr(*p, "ruby"), "text" | "textContainer" | "delimiter")
            }) {
                continue;
            }
            let mut interval = span;
            let mut has_timing = explicit;
            for parent in parents.iter().rev() {
                interval = self.resolve(*parent, interval)?;
                has_timing |= timed(*parent);
            }
            if out.len() >= 50_000 {
                return None;
            }
            *budget = budget.checked_sub(96 + node.text().unwrap_or_default().len())?;
            if !node.is_text() {
                out.push(Word::new("\n", interval.start, interval.end, false));
                continue;
            }
            let mut word = Word::new(node.text()?, interval.start, interval.end, has_timing);
            if let Some(container) = parents.iter().find(|p| attr(**p, "ruby") == "container") {
                // A container may have many timed bases. Scan its ruby subtree once.
                let syllables = match rubies.entry(container.id()) {
                    std::collections::hash_map::Entry::Occupied(slot) => slot.into_mut(),
                    std::collections::hash_map::Entry::Vacant(slot) => {
                        let mut syllables = vec![];
                        for child in container
                            .descendants()
                            .filter(|p| attr(*p, "ruby") == "text")
                        {
                            let range = self.resolve(child, interval)?;
                            let timed = !attr(child, "begin").is_empty()
                                && (!attr(child, "end").is_empty()
                                    || !attr(child, "dur").is_empty());
                            syllables.push(Syllable {
                                text: text(child),
                                start_ms: range.start,
                                end_ms: range.end,
                                timed,
                            });
                        }
                        slot.insert(syllables)
                    }
                };
                for syllable in syllables {
                    *budget = budget.checked_sub(64 + syllable.text.len() * 2)?;
                    word.ruby.push_str(&syllable.text);
                    word.ruby_syllables.push(syllable.clone());
                }
                if !word.timed {
                    for ruby in word.ruby_syllables.iter().filter(|s| s.timed) {
                        if !word.timed {
                            word.start_ms = ruby.start_ms;
                            word.end_ms = ruby.end_ms;
                        }
                        word.timed = true;
                        word.start_ms = word.start_ms.min(ruby.start_ms);
                        word.end_ms = word.end_ms.max(ruby.end_ms);
                    }
                }
            }
            out.push(word);
        }
        Some(out)
    }
}

pub fn parse(input: &str) -> Option<Document> {
    if input.encode_utf16().count() > MAX_CHARS
        || !input
            .trim_start_matches('\u{feff}')
            .trim_start()
            .starts_with('<')
    {
        return None;
    }
    let options = ParsingOptions {
        allow_dtd: false,
        nodes_limit: 250_000,
        ..Default::default()
    };
    let doc =
        roxmltree::Document::parse_with_options(input.trim_start_matches('\u{feff}'), options)
            .ok()?;
    let root = doc.root_element();
    if root.tag_name().name() != "tt"
        || !matches!(
            root.tag_name().namespace(),
            None | Some("http://www.w3.org/ns/ttml")
        )
    {
        return None;
    }
    let mut attached: HashMap<&str, Vec<Element>> = HashMap::new();
    for n in root.descendants().filter(Node::is_element) {
        if n.ancestors().nth(65).is_some() || n.attributes().len() > 128 {
            return None;
        }
        if n.attributes().any(|a| {
            matches!(
                a.name(),
                "key"
                    | "id"
                    | "for"
                    | "lang"
                    | "agent"
                    | "song-part"
                    | "songPart"
                    | "frameRateMultiplier"
            ) && a.value().len() > 1024
        }) {
            return None;
        }
        if n.tag_name().name() == "text" && !attr(n, "for").is_empty() {
            attached.entry(attr(n, "for")).or_default().push(n);
        }
    }
    let primary = root
        .descendants()
        .find(|x| x.tag_name().name() == "agent")
        .map(|x| attr(x, "id"))
        .filter(|id| !id.is_empty())
        .unwrap_or("v1");
    let mut clock = Clock::new(root);
    clock.walk(
        root,
        Span {
            start: 0,
            end: MAX_TIME,
        },
    )?;
    if !clock.has_time {
        return None;
    }
    let mut lines = vec![];
    // Account for expanded words and repeated sidecar references, in addition to the XML byte limit.
    let mut budget = MAX_CHARS * 8;
    for (id, p) in root
        .descendants()
        .filter(|p| p.tag_name().name() == "p" && clock.ranges.contains_key(&p.id()))
        .collect::<Vec<_>>()
        .into_iter()
        .enumerate()
    {
        let translations = secondary(p, &attached, true);
        let romans = secondary(p, &attached, false);
        if translations.len() + romans.len() > 1024 {
            return None;
        }
        let backing = p.descendants().skip(1).filter(|c| {
            role(*c) == "x-bg"
                && !c
                    .ancestors()
                    .skip(1)
                    .take_while(|a| *a != p)
                    .any(|a| translation(a) || roman(a))
        });
        for (index, n) in std::iter::once(p).chain(backing).enumerate() {
            if lines.len() >= 20_000 || index > 128 {
                return None;
            }
            let span = *clock.ranges.get(&n.id())?;
            let background = role(n) == "x-bg";
            let mut words = clock.words(n, span, false, &mut budget)?;
            if background {
                words = voices::unwrap_words(words)
            }
            if words.iter().all(|w| w.text.trim().is_empty()) {
                continue;
            }
            let start = if attr(n, "begin").is_empty() {
                words
                    .iter()
                    .filter(|w| w.timed)
                    .map(|w| w.start_ms)
                    .min()
                    .unwrap_or(span.start)
            } else {
                span.start
            };
            let last = words.iter().filter(|w| w.timed).map(|w| w.end_ms).max();
            let end = match last {
                Some(end) if clock.absolute => {
                    if span.end == MAX_TIME {
                        end
                    } else {
                        end.max(span.end)
                    }
                }
                Some(end) if attr(n, "end").is_empty() && attr(n, "dur").is_empty() => end,
                _ => span.end,
            }
            .max(start + 1);
            let mut variants = vec![];
            let mut seen = HashSet::new();
            for tr in voice_nodes(&translations, n, index, &attached, true) {
                let value = Translation {
                    language: lang(tr),
                    text: text(tr),
                };
                budget = budget.checked_sub(64 + value.text.len() + value.language.len())?;
                if !value.text.trim().is_empty() && seen.insert(value.clone()) {
                    variants.push(value);
                }
            }
            let mut roman_text = vec![];
            let mut seen_roman = HashSet::new();
            let mut syllables = vec![];
            for r in voice_nodes(&romans, n, index, &attached, false) {
                let value = text(r);
                budget = budget.checked_sub(64 + value.len())?;
                if seen_roman.insert(value.clone()) {
                    roman_text.push(value)
                }
                let parent = r
                    .ancestors()
                    .skip(1)
                    .take_while(|a| *a != n)
                    .find(|a| clock.ranges.contains_key(&a.id()));
                let range = clock.resolve(r, parent.map_or(span, |a| clock.ranges[&a.id()]))?;
                let explicit = !attr(r, "begin").is_empty()
                    || parent.is_some_and(|a| a.tag_name().name() == "span" && timed(a));
                for w in clock
                    .words(r, range, explicit, &mut budget)?
                    .into_iter()
                    .filter(|w| w.timed && !w.text.trim().is_empty())
                {
                    syllables.push(Syllable {
                        text: w.text,
                        start_ms: w.start_ms,
                        end_ms: w.end_ms,
                        timed: true,
                    });
                }
            }
            let romanization = if syllables.is_empty() {
                roman_text.join("\n")
            } else {
                syllables
                    .iter()
                    .map(|s| s.text.as_str())
                    .collect::<Vec<_>>()
                    .join(" ")
            };
            let agent = inherited(n, "agent");
            let section = match inherited(p, "song-part") {
                "" => inherited(p, "songPart"),
                s => s,
            };
            budget = budget.checked_sub(agent.len() + section.len() + 256)?;
            lines.push(Line {
                start_ms: start,
                end_ms: end,
                words,
                translation: select(&variants, "zh-CN").into(),
                translation_variants: variants,
                romanization,
                romanization_syllables: syllables,
                agent: agent.into(),
                duet: !agent.is_empty() && agent != primary,
                background,
                group: id as i32,
                section: section.into(),
                ..Default::default()
            });
        }
    }
    if lines.is_empty() {
        return None;
    }
    lines.sort_by_key(|l| (l.start_ms, l.group, l.background));
    let timed = match attr(root, "timing") {
        "Word" => true,
        "Line" => false,
        _ => lines
            .iter()
            .any(|l| l.words.iter().any(|w| w.timed && !w.text.trim().is_empty())),
    };
    for i in 0..lines.len() {
        let start = lines[i].start_ms;
        let next = lines.partition_point(|l| l.start_ms <= start);
        let next = lines.get(next).map_or(start + 5000, |l| l.start_ms);
        let line = &mut lines[i];
        if line.end_ms == MAX_TIME {
            line.end_ms = next
        }
        let single = timed && !line.words.iter().any(|w| w.timed);
        for w in &mut line.words {
            if single {
                w.start_ms = start;
                w.end_ms = line.end_ms;
                w.timed = !w.text.trim().is_empty();
            }
            if w.end_ms == MAX_TIME {
                w.end_ms = line.end_ms
            }
        }
        attach(line);
    }
    Some(Document {
        lines,
        metadata: metadata(root),
        origin: "TTML".into(),
        source: "UNKNOWN".into(),
        original_ttml: Some(input.to_owned()),
        cantonese: false,
    })
}
