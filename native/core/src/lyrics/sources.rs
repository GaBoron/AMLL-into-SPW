use super::{model::*, secondary, ttml};
use lofty::{config::ParseOptions, file::TaggedFileExt, probe::Probe, tag::ItemKey};
use regex::{Captures, Regex};
use serde::Deserialize;
use std::{
    collections::BTreeMap,
    fs,
    io::Read,
    path::{Path, PathBuf},
    sync::{LazyLock, Mutex},
    time::SystemTime,
};

pub const MAX_CHARS: usize = 4_000_000;

fn tags(audio: &Path) -> Option<lofty::file::TaggedFile> {
    if !audio.is_file() {
        return None;
    }
    Probe::open(audio)
        .ok()?
        .options(
            ParseOptions::new()
                .read_properties(false)
                .read_cover_art(false),
        )
        .read()
        .ok()
}

fn sidecar(audio: &Path, ext: &str) -> Option<Document> {
    let path = audio.with_extension(ext);
    let attr = fs::metadata(&path).ok()?;
    if !attr.is_file() || attr.len() > MAX_CHARS as u64 {
        return None;
    }
    let mut text = String::new();
    fs::File::open(path)
        .ok()?
        .take(MAX_CHARS as u64 + 1)
        .read_to_string(&mut text)
        .ok()?;
    ttml::parse(&text)
}

fn embedded(audio: &Path) -> Option<Document> {
    let file = tags(audio)?;
    for item in file.tags().iter().flat_map(|tag| tag.items()) {
        let lyrics = match item.key() {
            ItemKey::Lyrics => true,
            ItemKey::Unknown(key) => matches!(
                key.to_ascii_uppercase().as_str(),
                "LYRICS" | "UNSYNCEDLYRICS" | "SYNCEDLYRICS" | "TTML" | "TTMLLYRIC" | "TTML_LYRICS"
            ),
            _ => false,
        };
        if lyrics {
            if let Some(doc) = item.value().text().and_then(ttml::parse) {
                return Some(doc);
            }
        }
    }
    None
}

pub fn local(audio: &Path) -> Option<Document> {
    let (mut doc, source) = if let Some(doc) = sidecar(audio, "ttml") {
        (doc, "TTML_FILE")
    } else if let Some(doc) = embedded(audio) {
        (doc, "EMBEDDED_TTML")
    } else {
        (sidecar(audio, "lrc")?, "TTML_IN_LRC")
    };
    doc.source = source.to_owned();
    Some(doc)
}

struct TagCache {
    path: PathBuf,
    modified: SystemTime,
    created: Option<SystemTime>,
    size: u64,
    languages: Vec<String>,
}

pub fn languages(audio: &Path) -> Vec<String> {
    static CACHE: Mutex<Option<TagCache>> = Mutex::new(None);
    let mut cache = CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let Ok(meta) = fs::metadata(audio) else {
        *cache = None;
        return vec![];
    };
    let modified = meta.modified().unwrap_or(SystemTime::UNIX_EPOCH);
    let created = meta.created().ok();
    let same = cache.as_ref().filter(|entry| entry.path == audio);
    if let Some(old) = same.filter(|entry| {
        entry.modified == modified && entry.created == created && entry.size == meta.len()
    }) {
        return old.languages.clone();
    }
    // A temporary lock during a tag save must not clear the language of the current track.
    let Some(file) = tags(audio) else {
        return same.map(|old| old.languages.clone()).unwrap_or_default();
    };
    let languages: Vec<_> = file
        .tags()
        .iter()
        .flat_map(|tag| tag.get_strings(&ItemKey::Language))
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_owned)
        .collect();
    *cache = Some(TagCache {
        path: audio.to_owned(),
        modified,
        created,
        size: meta.len(),
        languages: languages.clone(),
    });
    languages
}

#[derive(Deserialize)]
pub struct HostRow {
    pub(super) start: i64,
    pub(super) end: i64,
    pub(super) text: String,
    pub(super) secondary: String,
    pub(super) cells: Vec<Word>,
}

pub fn host(mut rows: Vec<HostRow>, cantonese: bool, split_secondary: bool) -> Document {
    let mut timed = false;
    for row in &mut rows {
        row.start = row.start.max(0);
        row.cells
            .retain(|c| !c.text.is_empty() && c.start_ms >= row.start && c.end_ms >= c.start_ms);
        if row
            .cells
            .iter()
            .map(|c| c.text.as_str())
            .collect::<String>()
            != row.text
        {
            row.cells.clear()
        }
        timed |= row
            .cells
            .iter()
            .filter(|w| !w.text.trim().is_empty())
            .count()
            > 1;
    }
    // Calculate the next strictly later source onset even when callbacks arrive out of order.
    let mut future = Vec::new();
    for row in rows.iter_mut().rev() {
        while future.last().is_some_and(|t| *t <= row.start) {
            future.pop();
        }
        if row.end <= row.start {
            row.end = future
                .last()
                .copied()
                .unwrap_or_else(|| row.start.saturating_add(5000));
        }
        future.push(row.start);
    }
    let mut lines: Vec<_> = rows
        .into_iter()
        .enumerate()
        .filter(|(_, row)| !row.text.trim().is_empty())
        .map(|(i, row)| {
            let words = if timed && !row.cells.is_empty() {
                row.cells
            } else {
                vec![Word::new(row.text, row.start, row.end, false)]
            };
            Line {
                start_ms: row.start,
                end_ms: row.end,
                words,
                translation: row.secondary,
                group: i as i32,
                ..Default::default()
            }
        })
        .collect();
    lines.sort_by_key(|l| l.start_ms);
    if split_secondary {
        secondary::split(&mut lines, cantonese);
    }
    Document::host(lines)
}

fn time(c: &Captures<'_>) -> i64 {
    c[1].parse::<i64>().unwrap_or(0).min(1_000_000) * 60_000
        + c[2].parse::<i64>().unwrap_or(0) * 1_000
        + c.get(3)
            .map(|v| v.as_str().parse::<i64>().unwrap_or(0) * 10_i64.pow(3 - v.len() as u32))
            .unwrap_or(0)
}

static WORD: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"<([0-9]+):([0-9]{2})(?:\.([0-9]{1,3}))?>").unwrap());
fn spl_words(body: &str, start: i64, end: i64) -> Vec<Word> {
    if !WORD.is_match(body) {
        return vec![Word::new(body, start, end, false)];
    }
    let mut out = vec![];
    let (mut index, mut onset) = (0, start);
    for m in WORD.captures_iter(body) {
        let token = m.get(0).unwrap();
        let t = time(&m).clamp(start, end);
        if index < token.start() {
            out.push(Word::new(
                &body[index..token.start()],
                onset,
                t.max(onset),
                true,
            ))
        }
        onset = t;
        index = token.end();
    }
    if index < body.len() {
        out.push(Word::new(&body[index..], onset, end, true))
    }
    out
}

pub fn spl(text: &str, duration: i64) -> Document {
    static BEGIN: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^\[([0-9]+):([0-9]{2})(?:\.([0-9]{1,3}))?\]").unwrap());
    static END: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"\[([0-9]+):([0-9]{2})(?:\.([0-9]{1,3}))?\]$").unwrap());
    if text.trim().is_empty() || text.encode_utf16().count() > MAX_CHARS {
        return Document::host(vec![]);
    }
    let mut rows = BTreeMap::new();
    for row in text.lines().take(20_000) {
        let Some(stamp) = BEGIN.captures(row) else {
            continue;
        };
        let body = &row[stamp[0].len()..];
        let end = END.captures(body);
        let body = &body[..end.as_ref().map_or(body.len(), |c| body.len() - c[0].len())];
        rows.entry(time(&stamp))
            .or_insert_with(Vec::new)
            .push((body, end.as_ref().map(time)));
    }
    if rows.is_empty() {
        return Document::host(vec![Line {
            end_ms: duration.max(1),
            words: vec![Word::new(text.trim(), 0, duration.max(1), false)],
            ..Default::default()
        }]);
    }
    let mut lines = vec![];
    let mut rows = rows.into_iter().peekable();
    while let Some((start, group)) = rows.next() {
        let end = group[0]
            .1
            .or_else(|| rows.peek().map(|entry| entry.0))
            .unwrap_or(if duration > start {
                duration
            } else {
                start + 5000
            })
            .max(start);
        let words = spl_words(group[0].0, start, end);
        let translation = group[1..]
            .iter()
            .map(|r| WORD.replace_all(r.0, ""))
            .collect::<Vec<_>>()
            .join("\n");
        lines.push(Line {
            start_ms: start,
            end_ms: end,
            words,
            translation,
            group: lines.len() as i32,
            ..Default::default()
        });
    }
    secondary::split(&mut lines, false);
    Document::host(lines)
}
