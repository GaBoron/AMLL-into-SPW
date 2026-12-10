//! The window, lyrics and player display run on the native side.
use crate::algorithms::{self, Line, Timeline};
use crate::clock::Rate;
use std::sync::{
    Arc, Mutex, OnceLock,
    atomic::{AtomicI64, Ordering},
};
use std::time::Instant;
use std::{
    collections::BTreeMap,
    fs::File,
    io::Read,
    path::{Path, PathBuf},
};

const LIMIT: usize = 8 * 1024 * 1024;
static TICKET: AtomicI64 = AtomicI64::new(1);
static OFFICE: OnceLock<Mutex<Option<Office>>> = OnceLock::new();

struct Office {
    id: i64,
    desk: Desk,
}
struct Desk {
    notices: u64,
    title: String,
    host: Arc<Document>,
    local: Option<Arc<Document>>,
    supplied: Option<Arc<Document>>,
    selection: u8,
    track: String,
    path: String,
    track_revision: u64,
    duration: i64,
    footer: BTreeMap<String, (String, Vec<(String, String)>)>,
    cover: Option<(String, PathBuf)>,
    local_cover: Option<PathBuf>,
    decoder: Option<PathBuf>,
    art: Option<Arc<crate::video::Frame>>,
    pending: Option<i64>,
    spectrum_enabled: bool,
    spectrum: [f32; 24],
    spectrum_at: Option<Instant>,
    bass: f32,
    volume: Option<u8>,
    panel: Arc<Panel>,
    window_open: bool,
    position: i64,
    stamp: Instant,
    origin: Instant,
    playing: bool,
    rate: Rate,
}
#[derive(Default)]
struct Document {
    lines: Vec<Row>,
    timeline: Option<Timeline>,
}
pub struct Span {
    pub text: String,
    pub start: i64,
    pub end: i64,
}
pub struct Row {
    pub main: String,
    pub translation: String,
    pub translations: Vec<(String, String)>,
    pub spans: Vec<Span>,
    pub start: i64,
    pub end: i64,
    pub romanization: String,
    pub background: bool,
    pub duet: bool,
    pub group: i32,
}
impl Row {
    pub fn translated(&self, pref: &str) -> &str {
        if self.translations.is_empty() {
            return &self.translation;
        }
        let choices: Vec<_> = self
            .translations
            .iter()
            .map(|(tag, text)| (tag.as_str(), !text.is_empty()))
            .collect();
        algorithms::translation(pref, &choices)
            .map(|i| self.translations[i].1.as_str())
            .unwrap_or("")
    }
}
#[derive(Default)]
pub struct Panel {
    pub title: String,
    pub rows: Vec<PanelRow>,
}
pub struct PanelRow {
    pub label: String,
    pub id: i32,
    pub kind: u8,
    pub min: i32,
    pub max: i32,
    pub value: i32,
}
impl Panel {
    fn read(mut r: Intake<'_>) -> Option<Self> {
        let title = r.text()?;
        let n = r.u32()?;
        if n > 80 {
            return None;
        }
        let mut rows = Vec::new();
        for _ in 0..n {
            let kind = *r.take(1)?.first()?;
            let id = r.u32()? as i32;
            let min = r.u32()? as i32;
            let max = r.u32()? as i32;
            let value = r.u32()? as i32;
            let label = r.text()?;
            if kind > 4 || label.len() > 8192 || id > 300 || min > max {
                return None;
            }
            rows.push(PanelRow {
                label,
                id,
                kind,
                min,
                max,
                value: value.clamp(min, max),
            });
        }
        r.0.is_empty().then_some(Self { title, rows })
    }
}
pub struct Snapshot {
    pub title: String,
    pub notices: u64,
    pub playing: bool,
    pub ms: i64,
    pub active: Option<usize>,
    pub focus: usize,
    pub gap: Option<(i64, i64)>,
    pub footer: Vec<String>,
    pub cover: Option<PathBuf>,
    pub fallback_cover: Option<PathBuf>,
    pub decoder: Option<PathBuf>,
    pub art: Option<Arc<crate::video::Frame>>,
    pub duration: i64,
    pub spectrum: [f32; 24],
    pub has_spectrum: bool,
    pub bass: f32,
    pub volume: Option<u8>,
    pub panel: Arc<Panel>,
    doc: Arc<Document>,
}
impl Snapshot {
    pub fn lines(&self) -> &[Row] {
        &self.doc.lines
    }
    pub fn progress(&self, span: &Span) -> f32 {
        (self.ms.saturating_sub(span.start) as f32
            / span.end.saturating_sub(span.start).max(1) as f32)
            .clamp(0.0, 1.0)
    }
}
impl Desk {
    fn new() -> Self {
        let now = Instant::now();
        Self {
            notices: 0,
            title: "等待 SPW 报送曲目".to_owned(),
            host: Arc::new(Document::default()),
            local: None,
            supplied: None,
            selection: 0,
            track: String::new(),
            path: String::new(),
            track_revision: 0,
            duration: 0,
            footer: BTreeMap::new(),
            cover: None,
            local_cover: None,
            decoder: None,
            art: None,
            pending: None,
            spectrum_enabled: false,
            spectrum: [0.0; 24],
            spectrum_at: None,
            bass: 0.0,
            volume: None,
            panel: Arc::new(Panel::default()),
            window_open: false,
            position: 0,
            stamp: now,
            origin: now,
            playing: false,
            rate: Rate::default(),
        }
    }
    fn current(&self) -> &Arc<Document> {
        match self.selection {
            1 => self.supplied.as_ref().unwrap_or(&self.host),
            2 => &self.host,
            _ => self
                .local
                .as_ref()
                .or(self.supplied.as_ref())
                .unwrap_or(&self.host),
        }
    }
    fn accepts(&self, id: &str, path: &str) -> bool {
        if self.track.is_empty() && self.path.is_empty() {
            return false;
        }
        if !self.track.is_empty() && !id.is_empty() && self.track != id {
            return false;
        }
        if self.path.is_empty() || path.is_empty() {
            return self.path.is_empty() && path.is_empty() && !id.is_empty() && id == self.track;
        }
        fn actual_path(s: &str) -> String {
            let p = Path::new(s);
            if !p.is_absolute() {
                return s.to_owned();
            }
            let p = std::fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
            if cfg!(windows) {
                p.to_string_lossy().replace('/', "\\").to_lowercase()
            } else {
                p.to_string_lossy().into_owned()
            }
        }
        actual_path(&self.path) == actual_path(path)
    }
    fn ms(&self) -> i64 {
        self.position.saturating_add(if self.playing {
            (self.stamp.elapsed().as_secs_f64().min(1.5) * 1000.0 * self.rate.rate) as i64
        } else {
            0
        })
    }
    fn anchor(&mut self, t: i64) {
        self.position = t.max(0);
        self.stamp = Instant::now();
    }
    fn nanos(&self) -> i64 {
        self.origin.elapsed().as_nanos().min(i64::MAX as u128) as i64
    }
}
fn agency() -> &'static Mutex<Option<Office>> {
    OFFICE.get_or_init(Default::default)
}
pub fn live(id: i64) -> bool {
    agency()
        .lock()
        .ok()
        .is_some_and(|g| g.as_ref().is_some_and(|office| office.id == id))
}
pub fn snapshot(id: i64) -> Option<Snapshot> {
    let guard = agency().lock().ok()?;
    let state = guard.as_ref().filter(|p| p.id == id)?;
    let d = &state.desk;
    let ms = d.ms();
    let document = d.current();
    let (active, focus, gap) = document.timeline.as_ref().map_or((None, 0, None), |t| {
        let (active, focus, gap) = t.frame(ms);
        let first = active
            .iter()
            .copied()
            .find(|i| document.lines.get(*i).is_some_and(|line| !line.background));
        let focus = t
            .groups
            .get(focus)
            .and_then(|f| f.lines.first())
            .copied()
            .unwrap_or(0);
        (
            first.or_else(|| active.first().copied()),
            focus,
            gap.map(|(start, end, _)| (start, end)),
        )
    });
    Some(Snapshot {
        title: d.title.clone(),
        notices: d.notices,
        playing: d.playing,
        ms,
        active,
        focus,
        gap,
        footer: d
            .footer
            .iter()
            .flat_map(|(_, (name, rows))| {
                rows.iter()
                    .map(|(key, value)| format!("{key}：{value}"))
                    .chain(std::iter::once(format!("From: {name}")))
            })
            .collect(),
        cover: d
            .local_cover
            .clone()
            .or_else(|| d.cover.as_ref().map(|(_, path)| path.clone())),
        fallback_cover: if d.local_cover.is_some() {
            d.cover.as_ref().map(|(_, path)| path.clone())
        } else {
            None
        },
        decoder: d.decoder.clone(),
        art: d.art.clone(),
        duration: d.duration,
        has_spectrum: d
            .spectrum_at
            .is_some_and(|at| at.elapsed().as_millis() < 500),
        spectrum: if d
            .spectrum_at
            .is_some_and(|at| at.elapsed().as_millis() < 500)
        {
            d.spectrum
        } else {
            [0.0; 24]
        },
        bass: if d
            .spectrum_at
            .is_some_and(|at| at.elapsed().as_millis() < 500)
        {
            d.bass
        } else {
            0.0
        },
        volume: d.volume,
        panel: d.panel.clone(),
        doc: document.clone(),
    })
}

struct Intake<'a>(&'a [u8]);
impl<'a> Intake<'a> {
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let (head, tail) = self.0.split_at_checked(n)?;
        self.0 = tail;
        Some(head)
    }
    fn u32(&mut self) -> Option<u32> {
        Some(u32::from_be_bytes(self.take(4)?.try_into().ok()?))
    }
    fn i64(&mut self) -> Option<i64> {
        Some(i64::from_be_bytes(self.take(8)?.try_into().ok()?))
    }
    fn text(&mut self) -> Option<String> {
        let n = self.u32()? as usize;
        Some(std::str::from_utf8(self.take(n)?).ok()?.to_owned())
    }
}
impl Document {
    fn read(mut r: Intake<'_>) -> Option<Self> {
        let n = r.u32()? as usize;
        if n > 5000 {
            return None;
        }
        let mut lines = Vec::with_capacity(n);
        for _ in 0..n {
            let start = r.i64()?.max(0);
            let end = r.i64()?;
            let main = r.text()?;
            let translation = r.text()?;
            let words = r.u32()? as usize;
            if words > 512 {
                return None;
            }
            let mut spans = Vec::with_capacity(words);
            for _ in 0..words {
                let start = r.i64()?;
                let end = r.i64()?;
                let text = r.text()?;
                if start >= 0 && end >= start && !text.is_empty() {
                    spans.push(Span { text, start, end });
                }
            }
            if !main.trim().is_empty() {
                lines.push(Row {
                    main,
                    translation,
                    translations: Vec::new(),
                    spans,
                    start,
                    end,
                    romanization: String::new(),
                    background: false,
                    duet: false,
                    group: lines.len() as i32,
                });
            }
        }
        if !r.0.is_empty() {
            return None;
        }
        Some(Self::from_rows(lines, false))
    }
    fn from_rows(mut lines: Vec<Row>, author_has_timing: bool) -> Self {
        lines.sort_by_key(|row| row.start);
        let timed = author_has_timing
            || lines.iter().any(|row| {
                row.spans
                    .iter()
                    .filter(|s| !s.text.trim().is_empty())
                    .count()
                    > 1
                    && row
                        .spans
                        .iter()
                        .map(|s| s.text.as_str())
                        .collect::<String>()
                        == row.main
            });
        let mut next = None;
        for i in (0..lines.len()).rev() {
            let start = lines[i].start;
            if i + 1 < lines.len() && lines[i + 1].start > start {
                next = Some(lines[i + 1].start);
            }
            let row = &mut lines[i];
            if row.end <= start {
                row.end = next.unwrap_or_else(|| start.saturating_add(5000));
            }
            if !timed
                || row
                    .spans
                    .iter()
                    .map(|s| s.text.as_str())
                    .collect::<String>()
                    != row.main
            {
                row.spans.clear();
            }
        }
        let timeline = Timeline::new(
            lines
                .iter()
                .map(|row| Line {
                    group: row.group,
                    start: row.start,
                    end: row.end,
                    background: row.background,
                })
                .collect(),
        );
        Self {
            lines,
            timeline: Some(timeline),
        }
    }
}

// The native office still makes three versions of the same notice.
enum Envelope {
    Track {
        title: String,
        id: String,
        path: String,
        duration: i64,
    },
    Ttml {
        id: String,
        path: String,
        doc: Option<Document>,
        mode: u8,
    },
    ClearTtml(String, String),
    Footer {
        id: String,
        path: String,
        provider: String,
        name: String,
        entries: Vec<(String, String)>,
    },
    ClearFooter {
        id: String,
        path: String,
        provider: String,
    },
    Cover {
        id: String,
        path: String,
        provider: String,
        video: PathBuf,
    },
    ClearCover {
        id: String,
        path: String,
        provider: String,
    },
    Lyrics(Document),
    Clock(i64),
    Playing(bool),
    Seek(i64),
}
struct Docket {
    ticket: i64,
    body: Envelope,
}
fn file(op: i32, session: i64, value: i64, body: &[u8]) -> Option<Docket> {
    if !(op == 3 || op == 4 || (10..=16).contains(&op)) && !body.is_empty() {
        return None;
    }
    let mut wire = Intake(body);
    let mut text = || wire.text();
    let body = match op {
        3 => {
            let title = text()?;
            let id = text()?;
            let path = text()?;
            if !wire.0.is_empty() {
                return None;
            }
            Envelope::Track {
                title,
                id,
                path,
                duration: value.max(0),
            }
        }
        4 => Envelope::Lyrics(Document::read(wire)?),
        5 => Envelope::Clock(value),
        6 => Envelope::Playing(value != 0),
        7 => Envelope::Seek(value),
        10 | 11 => {
            let id = text()?;
            let path = text()?;
            let xml = text()?;
            let doc = if op == 11 && xml.is_empty() {
                None
            } else {
                Some(Document::from_rows(
                    crate::ttml::decode(&xml, value, "zh-CN")?,
                    true,
                ))
            };
            Envelope::Ttml {
                id,
                path,
                doc,
                mode: if op == 10 {
                    0
                } else if xml.is_empty() {
                    2
                } else {
                    1
                },
            }
        }
        12 => Envelope::ClearTtml(text()?, text()?),
        13 => {
            let id = text()?;
            let path = text()?;
            let provider = text()?;
            let name = text()?.trim().to_owned();
            let count = wire.u32()?;
            if !(1..=64).contains(&count) || !provider_id(&provider) || !single(&name, 128) {
                return None;
            }
            let mut entries = Vec::new();
            let mut total = 0;
            for _ in 0..count {
                let key = wire.text()?.trim().to_owned();
                let value = wire.text()?.trim().to_owned();
                if !single(&key, 128) || value.is_empty() || value.encode_utf16().count() > 4096 {
                    return None;
                }
                total += key.encode_utf16().count() + value.encode_utf16().count();
                entries.push((key, value));
            }
            if total > 32_768 || !wire.0.is_empty() {
                return None;
            }
            Envelope::Footer {
                id,
                path,
                provider,
                name,
                entries,
            }
        }
        14 => Envelope::ClearFooter {
            id: text()?,
            path: text()?,
            provider: text()?,
        },
        15 => {
            let id = text()?;
            let path = text()?;
            let provider = text()?;
            let video = PathBuf::from(text()?);
            if !provider_id(&provider)
                || !video.is_absolute()
                || !video.is_file()
                || video
                    .extension()
                    .and_then(|ext| ext.to_str())
                    .and_then(algorithms::cover_demuxer)
                    .is_none()
            {
                return None;
            }
            Envelope::Cover {
                id,
                path,
                provider,
                video,
            }
        }
        16 => Envelope::ClearCover {
            id: text()?,
            path: text()?,
            provider: text()?,
        },
        _ => return None,
    };
    Some(Docket {
        ticket: session,
        body,
    })
}
fn stamp(docket: Docket) -> i64 {
    let Ok(mut guard) = agency().lock() else {
        return -2;
    };
    let Some(office) = guard.as_mut().filter(|p| p.id == docket.ticket) else {
        return -3;
    };
    let desk = &mut office.desk;
    desk.notices = desk.notices.saturating_add(1);
    match docket.body {
        Envelope::Track {
            title,
            id,
            path,
            duration,
        } => {
            desk.title = if title.is_empty() {
                "未命名曲目".into()
            } else {
                title
            };
            desk.host = Arc::new(Document::default());
            desk.local = None;
            desk.supplied = None;
            desk.selection = 0;
            desk.track = id;
            desk.path = path;
            desk.duration = duration;
            desk.track_revision += 1;
            desk.footer.clear();
            desk.cover = None;
            desk.local_cover = None;
            desk.art = None;
            desk.pending = None;
            desk.spectrum_at = None;
            desk.volume = None;
            desk.panel = Arc::new(Panel::default());
            desk.anchor(0);
            desk.playing = false;
            desk.rate.reset(0, desk.nanos(), true);
            inspect_sidecar(docket.ticket, desk.track_revision, desk.path.clone());
            return desk.track_revision as i64;
        }
        Envelope::Lyrics(doc) => desk.host = Arc::new(doc),
        Envelope::Ttml {
            id,
            path,
            doc,
            mode,
        } => {
            if !desk.accepts(&id, &path) {
                return -8;
            }
            desk.supplied = doc.map(Arc::new);
            desk.selection = mode;
        }
        Envelope::ClearTtml(id, path) => {
            if !desk.accepts(&id, &path) {
                return -8;
            }
            desk.supplied = None;
            desk.selection = 0;
        }
        Envelope::Footer {
            id,
            path,
            provider,
            name,
            entries,
        } => {
            if !desk.accepts(&id, &path)
                || (!desk.footer.contains_key(&provider) && desk.footer.len() >= 16)
            {
                return -8;
            }
            desk.footer.insert(provider, (name, entries));
        }
        Envelope::ClearFooter { id, path, provider } => {
            if !desk.accepts(&id, &path) {
                return -8;
            }
            desk.footer.remove(&provider);
        }
        Envelope::Cover {
            id,
            path,
            provider,
            video,
        } => {
            if !desk.accepts(&id, &path) {
                return -8;
            }
            desk.cover = Some((provider, video));
        }
        Envelope::ClearCover { id, path, provider } => {
            if !desk.accepts(&id, &path)
                || !desk.cover.as_ref().is_some_and(|(p, _)| p == &provider)
            {
                return -8;
            }
            desk.cover = None;
        }
        Envelope::Clock(value) => {
            if desk.playing {
                desk.rate.observe(value, desk.nanos());
            }
            desk.anchor(value);
        }
        Envelope::Seek(value) => {
            desk.rate.reset(value, desk.nanos(), false);
            desk.anchor(value);
        }
        Envelope::Playing(playing) => {
            desk.anchor(desk.ms());
            desk.playing = playing;
            desk.rate.reset(desk.position, desk.nanos(), false);
        }
    }
    desk.notices.min(i64::MAX as u64) as i64
}

fn provider_id(p: &str) -> bool {
    (1..=128).contains(&p.len())
        && p.as_bytes()[0].is_ascii_alphanumeric()
        && p.bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}
fn single(s: &str, n: usize) -> bool {
    !s.is_empty()
        && s.encode_utf16().count() <= n
        && !s.chars().any(|c| matches!(c, '\n' | '\r' | '\t'))
}
pub fn wants_spectrum(id: i64, on: bool) {
    if let Ok(mut g) = agency().lock()
        && let Some(office) = g.as_mut().filter(|p| p.id == id)
    {
        office.desk.spectrum_enabled = on;
    }
}
fn levels(samples: &[f32], rate: i64) -> ([f32; 24], f32) {
    let nyquist = rate as f32 / 2.0;
    let max = samples.len().saturating_sub(1) as f32;
    let at = |hz: f32| ((hz / nyquist) * max).floor().clamp(0.0, max) as usize;
    let magnitude = |a: usize, b: usize| {
        samples[a..=b]
            .iter()
            .map(|x| if x.is_finite() { x.abs().min(1.0) } else { 0.0 })
            .fold(0.0_f32, f32::max)
    };
    let bars = std::array::from_fn(|i| {
        magnitude(
            at(45.0 * 2.0_f32.powf(i as f32 * 0.35)),
            at(45.0 * 2.0_f32.powf((i + 1) as f32 * 0.35)),
        )
    });
    (bars, magnitude(at(35.0), at(160.0)))
}
pub fn describe_window(id: i64, open: bool) {
    if let Ok(mut g) = agency().lock()
        && let Some(o) = g.as_mut().filter(|o| o.id == id)
    {
        o.desk.window_open = open;
    }
}
pub fn request(id: i64, action: i64) {
    if let Ok(mut g) = agency().lock()
        && let Some(office) = g.as_mut().filter(|d| d.id == id)
    {
        office.desk.pending = Some(action);
    }
}
fn inspect_sidecar(ticket: i64, rev: u64, path: String) {
    let audio = PathBuf::from(path);
    if !audio.is_absolute() {
        return;
    }
    let _ = std::thread::Builder::new()
        .name("amll-source-inspection".into())
        .spawn(move || {
            let tags = crate::tags::read(&audio);
            let cantonese = tags.as_ref().is_some_and(|t| t.cantonese);
            let sidecar = |ext: &str| -> Option<Vec<Row>> {
                let f = File::open(audio.with_extension(ext)).ok()?;
                let mut xml = String::new();
                f.take(4_000_001).read_to_string(&mut xml).ok()?;
                if !xml
                    .trim_start_matches(['\u{feff}', ' ', '\n', '\t', '\r'])
                    .starts_with('<')
                {
                    return None;
                }
                crate::ttml::decode(&xml, 0, "zh-CN")
            };
            let data = sidecar("ttml")
                .or_else(|| {
                    tags.as_ref().and_then(|t| {
                        t.lyrics
                            .iter()
                            .find_map(|xml| crate::ttml::decode(xml, 0, "zh-CN"))
                    })
                })
                .or_else(|| sidecar("lrc"))
                .map(|mut rows| {
                    if cantonese {
                        crate::tags::align_cantonese(&mut rows);
                    }
                    Document::from_rows(rows, true)
                });
            let Some(path) = audio.file_stem().and_then(|s| s.to_str()) else {
                return;
            };
            let found = audio.parent().and_then(|dir| {
                ["mp4", "m4v", "mov", "webm", "mkv", "avi", "ts", "m2ts"]
                    .iter()
                    .map(|ext| dir.join(format!("{path}.cover.{ext}")))
                    .find(|f| f.is_file())
            });
            if let Ok(mut lock) = agency().lock()
                && let Some(o) = lock
                    .as_mut()
                    .filter(|o| o.id == ticket && o.desk.track_revision == rev)
            {
                o.desk.local = data.map(Arc::new);
                if let Some(path) = found {
                    o.desk.local_cover = Some(path);
                }
            }
        });
}
// Pick the newest valid source in Rust; Java is only the JMX courier.
fn choose_source(now: i64, mut wire: Intake<'_>) -> Option<i64> {
    let count = wire.u32()?;
    if count > 128 {
        return None;
    }
    let mut top: Option<(i64, String, i64)> = None;
    for index in 0..count {
        let activated = wire.i64()?;
        let updated = wire.i64()?;
        let name = wire.text()?;
        let age = now.saturating_sub(updated);
        if updated != 0 && !(0..=15_000_000_000).contains(&age) {
            continue;
        }
        if top
            .as_ref()
            .is_none_or(|(at, id, _)| (activated, name.as_str()) > (*at, id.as_str()))
        {
            top = Some((activated, name, i64::from(index)));
        }
    }
    if !wire.0.is_empty() {
        return None;
    }
    Some(top.map_or(-1, |(_, _, i)| i))
}
fn issue(op: i32, session: i64, value: i64, body: &[u8]) -> i64 {
    if op == 1 {
        let id = TICKET.fetch_add(1, Ordering::Relaxed);
        {
            let Ok(mut guard) = agency().lock() else {
                return -2;
            };
            if guard.is_some() {
                return -4;
            }
            *guard = Some(Office {
                id,
                desk: Desk::new(),
            });
        }
        #[cfg(windows)]
        if crate::win32::open(id).is_err() {
            let _ = issue(2, id, 0, &[]);
            return -5;
        }
        return id;
    }
    if op == 2 {
        let Ok(mut g) = agency().lock() else {
            return -2;
        };
        if g.as_ref().is_some_and(|p| p.id == session) {
            *g = None;
        }
        return 0;
    }
    if op == 31 {
        return agency()
            .lock()
            .ok()
            .and_then(|g| {
                g.as_ref()
                    .filter(|o| o.id == session)
                    .map(|o| i64::from(o.desk.window_open))
            })
            .unwrap_or(0);
    }
    if op == 30 {
        let Some(panel) = Panel::read(Intake(body)) else {
            return -6;
        };
        let Ok(mut g) = agency().lock() else {
            return -2;
        };
        let Some(o) = g.as_mut().filter(|p| p.id == session) else {
            return -3;
        };
        o.desk.panel = Arc::new(panel);
        return 0;
    }
    if op == 24 {
        let Ok(mut g) = agency().lock() else {
            return -2;
        };
        let Some(o) = g.as_mut().filter(|p| p.id == session) else {
            return -3;
        };
        o.desk.volume = u8::try_from(value).ok().filter(|v| *v <= 100);
        return 0;
    }
    if op == 22 {
        return agency()
            .lock()
            .ok()
            .and_then(|g| {
                g.as_ref()
                    .filter(|o| o.id == session && o.desk.spectrum_enabled)
                    .map(|o| o.desk.ms())
            })
            .unwrap_or(-1);
    }
    if op == 23 {
        let mut r = Intake(body);
        let Some(n) = r.u32().map(|n| n as usize) else {
            return -6;
        };
        if !(1..=32768).contains(&n) || !(4000..=384000).contains(&value) || r.0.len() != n * 4 {
            return -6;
        }
        let samples =
            r.0.chunks_exact(4)
                .map(|b| f32::from_be_bytes(b.try_into().unwrap()))
                .collect::<Vec<_>>();
        let (bars, bass) = levels(&samples, value);
        let Ok(mut g) = agency().lock() else {
            return -2;
        };
        let Some(o) = g.as_mut().filter(|p| p.id == session) else {
            return -3;
        };
        o.desk.spectrum = bars;
        o.desk.bass = bass;
        o.desk.spectrum_at = Some(Instant::now());
        return 0;
    }
    if op == 20 {
        return if live(session) {
            choose_source(value, Intake(body)).unwrap_or(-1)
        } else {
            -1
        };
    }
    if op == 21 {
        let mut request = Intake(body);
        let Some((id, path, format, content)) = (|| {
            Some((
                request.text()?,
                request.text()?,
                request.text()?,
                request.text()?,
            ))
        })() else {
            return -6;
        };
        let rows = match format.as_str() {
            "empty" => Some(Vec::new()),
            "ttml" => crate::ttml::decode(&content, value, "zh-CN"),
            "lrc" => crate::lrc::read(&content, value),
            _ => None,
        };
        let Some(rows) = rows else {
            return -6;
        };
        let doc = Document::from_rows(rows, true);
        return stamp(Docket {
            ticket: session,
            body: Envelope::Ttml {
                id,
                path,
                doc: Some(doc),
                mode: 1,
            },
        });
    }
    if op == 19 {
        return agency()
            .lock()
            .ok()
            .and_then(|g| {
                g.as_ref()
                    .filter(|o| o.id == session)
                    .map(|o| o.desk.track_revision as i64)
            })
            .unwrap_or(-3);
    }
    if op == 18 {
        let Some(frame) = crate::video::still(body) else {
            return -6;
        };
        let Ok(mut g) = agency().lock() else {
            return -2;
        };
        let Some(o) = g
            .as_mut()
            .filter(|p| p.id == session && p.desk.track_revision as i64 == value)
        else {
            return -3;
        };
        o.desk.art = Some(Arc::new(frame));
        return 0;
    }
    if op == 17 {
        let Some(path) = std::str::from_utf8(body).ok().map(PathBuf::from) else {
            return -6;
        };
        if !path.is_absolute() || !path.is_file() {
            return -6;
        }
        let Ok(mut g) = agency().lock() else {
            return -2;
        };
        let Some(o) = g.as_mut().filter(|p| p.id == session) else {
            return -3;
        };
        o.desk.decoder = Some(path);
        return 0;
    }
    if op == 9 {
        return agency()
            .lock()
            .ok()
            .and_then(|mut g| {
                g.as_mut()
                    .filter(|o| o.id == session)
                    .and_then(|o| o.desk.pending.take())
            })
            .unwrap_or(-1);
    }
    if op == 8 {
        return snapshot(session).map_or(-3, |frame| frame.notices.min(i64::MAX as u64) as i64);
    }
    file(op, session, value, body).map_or(-6, stamp)
}

/// # Safety
/// The body pointer must identify length readable bytes for the call, or be null for length 0.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn amll_mod_dispatch(
    op: i32,
    session: i64,
    value: i64,
    body: *const u8,
    length: i32,
) -> i64 {
    if length < 0 || length as usize > LIMIT || (length > 0 && body.is_null()) {
        return -1;
    }
    std::panic::catch_unwind(|| {
        let bytes = if length == 0 {
            &[]
        } else {
            // SAFETY: the JVM allocates the segment in a confined arena for this exact call.
            unsafe { std::slice::from_raw_parts(body, length as usize) }
        };
        issue(op, session, value, bytes)
    })
    .unwrap_or(-7)
}

pub fn lyric_lift(snapshot: &Snapshot, span: &Span) -> f32 {
    algorithms::word(
        span.end.saturating_sub(span.start) as f32,
        snapshot.ms.saturating_sub(span.start) as f32,
        true,
        false,
        false,
        true,
        1,
        1,
        0,
    )[0]
}

#[cfg(test)]
mod tests {
    use super::*;
    fn text(b: &mut Vec<u8>, s: &str) {
        b.extend((s.len() as u32).to_be_bytes());
        b.extend(s.as_bytes());
    }
    fn notices() -> Vec<u8> {
        let mut b = 1u32.to_be_bytes().to_vec();
        b.extend(500i64.to_be_bytes());
        b.extend(1800i64.to_be_bytes());
        text(&mut b, "磁盘上的月亮");
        text(&mut b, "The moon over the disk.");
        b.extend(2u32.to_be_bytes());
        for (start, end, word) in [(500i64, 1000i64, "磁盘上的"), (1000, 1800, "月亮")] {
            b.extend(start.to_be_bytes());
            b.extend(end.to_be_bytes());
            text(&mut b, word);
        }
        b
    }
    #[test]
    fn rejected_packet_does_not_replace_current_lyrics() {
        let doc = notices();
        let parsed = Document::read(Intake(&doc)).unwrap();
        assert_eq!(parsed.lines[0].spans.len(), 2);
        assert!(Document::read(Intake(&doc[..doc.len() - 1])).is_none());
    }
    #[test]
    #[cfg(not(windows))]
    fn host_lifecycle_drives_native_lyrics() {
        let id = issue(1, 0, 0, &[]);
        assert!(id > 0);
        let mut track = Vec::new();
        for value in ["test-track", "track-id", ""] {
            text(&mut track, value);
        }
        assert_eq!(issue(3, id, 3000, &track), 1);
        assert_eq!(issue(4, id, 0, &notices()), 2);
        assert_eq!(issue(7, id, 750, &[]), 3);
        let s = snapshot(id).unwrap();
        assert_eq!(s.active, Some(0));
        assert_eq!(s.progress(&s.lines()[0].spans[0]), 0.5);
        assert_eq!(s.notices, 3);
        assert!(lyric_lift(&s, &s.lines()[0].spans[0]) > 0.0);
        assert_eq!(issue(2, id, 0, &[]), 0);
        assert!(snapshot(id).is_none());
        assert!(issue(5, id, 0, &[]) < 0);
    }
}

#[test]
fn bad_spectrum_samples_dont_leak_nan() {
    let mut bins = vec![0.0; 2048];
    bins[3] = 0.6;
    bins[4] = f32::NAN;
    let (_, bass) = levels(&bins, 48000);
    assert_eq!(bass, 0.6);
}
