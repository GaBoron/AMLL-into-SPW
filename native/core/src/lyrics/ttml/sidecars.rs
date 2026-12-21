use super::{attr, role, roman, translation, Annotation, Element, Line};
use std::collections::HashMap;

// Apple attaches translations and transliterations by key. Inline secondary spans
// belong to their nearest voice, never to the lead paragraph as well.
pub(super) fn secondary<'a>(
    n: Element<'a>,
    attached: &HashMap<&str, Vec<Element<'a>>>,
    is_translation: bool,
) -> Vec<Element<'a>> {
    let mut nodes: Vec<_> = n
        .descendants()
        .skip(1)
        .filter(|c| {
            if is_translation {
                translation(*c)
            } else {
                roman(*c)
            }
        })
        .filter(|c| {
            !c.ancestors()
                .skip(1)
                .take_while(|p| *p != n)
                .any(|p| role(p) == "x-bg")
        })
        .collect();
    let expected = if is_translation {
        "translation"
    } else {
        "transliteration"
    };
    if let Some(side) = attached.get(attr(n, "key")) {
        nodes.extend(
            side.iter()
                .copied()
                .filter(|c| c.parent().is_some_and(|p| p.tag_name().name() == expected)),
        );
    }
    nodes
}

pub(super) fn voice_nodes<'a>(
    roots: &[Element<'a>],
    n: Element<'a>,
    index: usize,
    attached: &HashMap<&str, Vec<Element<'a>>>,
    is_translation: bool,
) -> Vec<Element<'a>> {
    if index == 0 {
        return roots.to_owned();
    }
    let mut own = secondary(n, attached, is_translation);
    for root in roots {
        if let Some(child) = root
            .descendants()
            .skip(1)
            .filter(|c| role(*c) == "x-bg")
            .nth(index - 1)
        {
            own.push(child);
        }
    }
    own
}

/// Match only uniquely identifiable syllables. Ambiguous readings stay line-level.
pub(super) fn attach(line: &mut Line) {
    if line.romanization_syllables.is_empty()
        || line
            .words
            .len()
            .saturating_mul(line.romanization_syllables.len())
            > 1_000_000
    {
        return;
    }
    let mut slots = vec![Vec::new(); line.words.len()];
    for syllable in &line.romanization_syllables {
        let (mut best, mut second, mut slot) = (0.0f64, 0.0f64, 0);
        for (index, w) in line
            .words
            .iter()
            .enumerate()
            .filter(|(_, w)| w.timed && !w.text.trim().is_empty())
        {
            let overlap =
                (w.end_ms.min(syllable.end_ms) - w.start_ms.max(syllable.start_ms)).max(0) as f64;
            let union =
                (w.end_ms.max(syllable.end_ms) - w.start_ms.min(syllable.start_ms)).max(1) as f64;
            let fraction = overlap / (syllable.end_ms - syllable.start_ms).max(1) as f64;
            let score = if w.start_ms.abs_diff(syllable.start_ms) <= 2
                && w.end_ms.abs_diff(syllable.end_ms) <= 2
            {
                2.
            } else {
                (overlap / union).max(if fraction >= 0.9 { fraction * 0.9 } else { 0. })
            };
            if score > best {
                second = best;
                best = score;
                slot = index;
            } else {
                second = second.max(score)
            }
        }
        if best >= 0.5 && best - second > 0.05 {
            slots[slot].push(syllable.clone());
        }
    }
    let mut pos = 0;
    for (word, syllables) in line.words.iter().zip(slots) {
        let end = pos + word.text.encode_utf16().count();
        if !syllables.is_empty() {
            line.annotations.push(Annotation {
                start: pos,
                end,
                syllables,
                distribute: false,
                generated: false,
            })
        }
        pos = end;
    }
}
