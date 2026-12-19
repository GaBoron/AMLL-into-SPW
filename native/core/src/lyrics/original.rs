// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from AMLL core/utils/optimize-lyric.ts (4d8e027), SteveXMH and AMLL contributors.
use super::model::*;

fn normalize(mut line: Line) -> Line {
    let mut offsets = vec![0];
    let single = line.words.len() == 1;
    let mut pos = 0;
    for word in &mut line.words {
        let mut space = false;
        let mut text = String::new();
        for c in word.text.chars() {
            if !space || !c.is_whitespace() {
                text.push(if c.is_whitespace() { ' ' } else { c });
                pos += c.len_utf16();
            }
            offsets.extend(std::iter::repeat_n(pos, c.len_utf16()));
            space = c.is_whitespace()
        }
        word.text = text;
        if single && word.start_ms == 0 && word.end_ms == 0 {
            word.start_ms = line.start_ms;
            word.end_ms = line.end_ms;
        }
    }
    line.annotations.retain_mut(|a| {
        if a.start >= a.end || a.end >= offsets.len() {
            return false;
        }
        a.start = offsets[a.start];
        a.end = offsets[a.end];
        a.start < a.end
    });
    if let Some(w) = line.words.first() {
        line.start_ms = w.start_ms
    }
    if let Some(w) = line.words.last() {
        line.end_ms = w.end_ms
    }
    line
}

pub fn optimize(doc: &mut Document) {
    struct Group {
        start: i64,
        end: i64,
        voices: Vec<Line>,
    }
    let mut lines = std::mem::take(&mut doc.lines)
        .into_iter()
        .map(normalize)
        .peekable();
    let mut groups = vec![];
    while let Some(mut lead) = lines.next() {
        let mut start = lead.start_ms;
        let mut end = lead.end_ms;
        let pair = !lead.background && lines.peek().is_some_and(|l| l.background);
        lead.background = false;
        let mut voices = vec![lead];
        if pair {
            let backing = lines.next().unwrap();
            start = start.min(backing.start_ms);
            end = end.max(backing.end_ms);
            voices.push(backing);
            for w in voices
                .iter()
                .flat_map(|v| &v.words)
                .filter(|w| !w.text.trim().is_empty())
            {
                start = start.min(w.start_ms);
                end = end.max(w.end_ms);
            }
        }
        groups.push(Group { start, end, voices });
    }
    groups.sort_by_key(|g| g.start);
    for i in 0..groups.len() {
        let (prev, rest) = groups.split_at_mut(i + 1);
        let current = &mut prev[i];
        let first = rest.partition_point(|g| g.start <= current.end.saturating_sub(500));
        for next in &rest[first..] {
            let overlap = current.end.saturating_sub(next.start);
            if overlap <= 0 {
                break;
            }
            if overlap <= 100 || overlap <= next.end.saturating_sub(next.start) / 10 {
                current.end = next.start;
                break;
            }
        }
    }
    let (mut prev_start, mut prev_end, mut cluster_end) = (0, 0_i64, 0);
    for (i, g) in groups.into_iter().enumerate() {
        let overlap = prev_end.saturating_sub(g.start);
        let early = if overlap <= 0 {
            cluster_end.max(g.start.saturating_sub(600))
        } else if overlap < 400 {
            prev_start.max(g.start.saturating_sub((overlap * 7 + 5) / 10))
        } else {
            prev_start.max(g.start.saturating_sub(400))
        };
        let start = g.start.min(early).max(0);
        for mut line in g.voices {
            line.start_ms = start;
            line.end_ms = g.end;
            line.group = i as i32;
            doc.lines.push(line);
        }
        prev_start = start;
        prev_end = g.end;
        cluster_end = cluster_end.max(g.end);
    }
}
