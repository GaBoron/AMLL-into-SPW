//! Simple host-independent LRC and SPW extended LRC intake.
use crate::{
    algorithms::ttml_time,
    mod_state::{Row, Span},
};
pub fn read(text: &str, offset: i64) -> Option<Vec<Row>> {
    if text.len() > 4_000_000 || offset.abs_diff(0) > 86_400_000 {
        return None;
    }
    let stamp = |s: &str| ttml_time(s, 30.0, 1.0).map(|t| t.saturating_add(offset).max(0));
    let mut rows: Vec<Row> = Vec::new();
    for line in text.lines() {
        if rows.len() >= 5000 {
            return None;
        }
        let Some((time, body)) = line
            .trim()
            .strip_prefix('[')
            .and_then(|s| s.split_once(']'))
        else {
            continue;
        };
        if !time.contains(':') {
            continue;
        }
        let Some(start) = stamp(time) else {
            continue;
        };
        let (body, end) = body
            .rsplit_once('[')
            .and_then(|(b, t)| Some((b, stamp(t.strip_suffix(']')?)?)))
            .filter(|(_, t)| *t > start)
            .unwrap_or((body, 0));
        let mut remaining = body;
        let mut marked = Vec::new();
        while let Some(next) = remaining.strip_prefix('<') {
            let Some((t, rest)) = next.split_once('>') else {
                break;
            };
            let Some(t) = stamp(t) else {
                break;
            };
            let at = rest.find('<').unwrap_or(rest.len());
            marked.push((t, rest[..at].to_owned()));
            remaining = &rest[at..];
        }
        let (main, spans) = if marked.is_empty() || !remaining.is_empty() {
            (body.trim().to_owned(), Vec::new())
        } else {
            let main = marked.iter().map(|(_, s)| s.as_str()).collect::<String>();
            let spans = marked
                .iter()
                .enumerate()
                .map(|(i, (t, s))| Span {
                    text: s.clone(),
                    start: *t,
                    end: marked
                        .get(i + 1)
                        .map_or(end.max(t.saturating_add(500)), |(next, _)| *next),
                })
                .collect();
            (main, spans)
        };
        if main.is_empty() {
            continue;
        }
        if let Some(existing) = rows.last_mut().filter(|r| r.start == start) {
            if existing.translation.is_empty() {
                existing.translation = main;
            } else if existing.romanization.is_empty() {
                existing.romanization = main;
            }
            continue;
        }
        rows.push(Row {
            main,
            translation: String::new(),
            translations: Vec::new(),
            romanization: String::new(),
            spans,
            start,
            end,
            background: false,
            duet: false,
            group: rows.len() as i32,
        });
    }
    (!rows.is_empty()).then_some(rows)
}
#[test]
fn extended_words_and_translation() {
    let rows = read(
        "[00:01.000]<00:01.000>第<00:01.500>一句[00:03.000]\n[00:01.000]First line[00:03.000]",
        100,
    )
    .unwrap();
    assert_eq!(rows[0].main, "第一句");
    assert_eq!(rows[0].translation, "First line");
    assert_eq!(rows[0].start, 1100);
    assert_eq!(rows[0].spans[1].start, 1600);
}
