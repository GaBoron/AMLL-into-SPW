//! The window, lyrics and player display run on the native side.
use crate::algorithms::{self, Line, Timeline};
use crate::clock::Rate;
use std::sync::{
    Arc, Mutex, OnceLock,
    atomic::{AtomicI64, Ordering},
};
use std::time::Instant;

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
    document: Arc<Document>,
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
    pub spans: Vec<Span>,
    start: i64,
    end: i64,
}
pub struct Snapshot {
    pub title: String,
    pub notices: u64,
    pub playing: bool,
    pub ms: i64,
    pub active: Option<usize>,
    pub focus: usize,
    pub gap: Option<(i64, i64)>,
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
            document: Arc::new(Document::default()),
            position: 0,
            stamp: now,
            origin: now,
            playing: false,
            rate: Rate::default(),
        }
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
    let (active, focus, gap) = d.document.timeline.as_ref().map_or((None, 0, None), |t| {
        let (active, focus, gap) = t.frame(ms);
        (
            active.first().copied(),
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
        doc: d.document.clone(),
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
                    spans,
                    start,
                    end,
                });
            }
        }
        if !r.0.is_empty() {
            return None;
        }
        lines.sort_by_key(|row| row.start);
        let timed = lines.iter().any(|row| {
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
                .enumerate()
                .map(|(i, row)| Line {
                    group: i as i32,
                    start: row.start,
                    end: row.end,
                    background: false,
                })
                .collect(),
        );
        Some(Self {
            lines,
            timeline: Some(timeline),
        })
    }
}

// The native office still makes three versions of the same notice.
enum Envelope {
    Track(String),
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
    if op != 3 && op != 4 && !body.is_empty() {
        return None;
    }
    let body = match op {
        3 => Envelope::Track(std::str::from_utf8(body).ok()?.to_owned()),
        4 => Envelope::Lyrics(Document::read(Intake(body))?),
        5 => Envelope::Clock(value),
        6 => Envelope::Playing(value != 0),
        7 => Envelope::Seek(value),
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
        Envelope::Track(title) => {
            desk.title = if title.is_empty() {
                "未命名曲目".to_owned()
            } else {
                title
            };
            desk.document = Arc::new(Document::default());
            desk.anchor(0);
            desk.playing = false;
            desk.rate.reset(0, desk.nanos(), true);
        }
        Envelope::Lyrics(doc) => desk.document = Arc::new(doc),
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
        assert_eq!(issue(3, id, 0, b"test-track"), 1);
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
