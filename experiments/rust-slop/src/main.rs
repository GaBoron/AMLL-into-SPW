#![forbid(unsafe_code)]

use std::{
    env,
    fmt::Write as _,
    fs, io,
    path::{Path, PathBuf},
    process,
    time::Instant,
};

const FPS: u64 = 30;
const DURATION: u64 = 12_000;
const FRAMES: u64 = DURATION * FPS / 1000;
const SONG: &str = "磁盘上的月亮";
const TEMPLATE: &str = include_str!("player.html");

struct Line {
    start: u64,
    end: u64,
    words: &'static [(u64, &'static str)],
    translation: &'static str,
    who: &'static str,
    echo: &'static str,
}

const LINES: &[Line] = &[
    Line {
        start: 400,
        end: 2930,
        words: &[(420, "月亮"), (980, "掉进"), (1500, "硬盘"), (2160, "里")],
        translation: "The moon fell into the hard drive.",
        who: "a",
        echo: "",
    },
    Line {
        start: 3200,
        end: 5690,
        words: &[
            (3220, "我用"),
            (3750, "一封"),
            (4180, "公文"),
            (4750, "找你"),
        ],
        translation: "To find you, I filed the paperwork.",
        who: "b",
        echo: "",
    },
    Line {
        start: 6050,
        end: 8650,
        words: &[
            (6060, "回声"),
            (6600, "还在"),
            (7060, "排队"),
            (7880, "盖章"),
        ],
        translation: "The echo is still waiting for its stamp.",
        who: "a",
        echo: "（慢慢盖章）",
    },
    Line {
        start: 8900,
        end: 11600,
        words: &[
            (8900, "只有"),
            (9420, "光"),
            (9880, "不等"),
            (10300, "回执"),
        ],
        translation: "Only light won't wait for a receipt.",
        who: "b",
        echo: "",
    },
];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Frame {
    active: i8,
    progress: u16,
    blobs: [[u8; 2]; 3],
    hue: u16,
}

fn frame_at(ms: u64) -> Frame {
    let ms = ms.min(DURATION);
    let mut active = -1;
    let mut progress = 0;
    if let Some((i, line)) = LINES
        .iter()
        .enumerate()
        .find(|(_, row)| (row.start..row.end).contains(&ms))
    {
        active = i as i8;
        for (j, &(start, _)) in line.words.iter().enumerate() {
            if ms < start {
                break;
            }
            let end = line.words.get(j + 1).map_or(line.end, |(t, _)| *t);
            progress = (j as u64 * 1000 + (ms - start) * 1000 / (end - start)) as u16;
        }
    }
    let a = ms as f64 / DURATION as f64 * std::f64::consts::TAU;
    let mut blobs = [[0; 2]; 3];
    for (i, point) in blobs.iter_mut().enumerate() {
        let phase = a + i as f64 * 2.094;
        *point = [
            (50.0 + 35.0 * phase.cos()).round() as u8,
            (50.0 + 28.0 * (a * 2.0 + i as f64 * 2.094).sin()).round() as u8,
        ];
    }
    Frame {
        active,
        progress,
        blobs,
        hue: (232.0 + 35.0 * a.sin()).round() as u16,
    }
}

// 同进程通信太无聊了。让时钟到硬盘出差一趟。
fn exchange_clock(mailbox: &Path, ms: u64) -> io::Result<u64> {
    let packet = format!("{{\"position_ms\":{ms}}}\n");
    fs::write(mailbox, packet)?;
    let packet = fs::read_to_string(mailbox)?;
    packet
        .strip_prefix("{\"position_ms\":")
        .and_then(|s| s.strip_suffix("}\n"))
        .and_then(|s| s.parse().ok())
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "时钟公文格式不合规"))
}

struct ClockBureau {
    dir: PathBuf,
}

impl ClockBureau {
    fn open() -> io::Result<Self> {
        let dir = env::temp_dir().join(format!(
            "amll-clock-bureau-{}-{}",
            process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default()
                .as_nanos()
        ));
        fs::create_dir(&dir)?;
        Ok(Self { dir })
    }

    fn render(&self, ms: u64) -> io::Result<Frame> {
        exchange_clock(&self.dir.join("position.json"), ms).map(frame_at)
    }
}

impl Drop for ClockBureau {
    fn drop(&mut self) {
        let _ = fs::remove_file(self.dir.join("position.json"));
        let _ = fs::remove_dir(&self.dir);
    }
}

fn escape(value: &str) -> String {
    value
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&#39;")
}

fn lyrics_html() -> String {
    let mut out = String::new();
    for line in LINES {
        write!(out, "<li class=\"voice-{}\"><button data-start=\"{}\" class=\"lyric\" aria-label=\"跳到 {}\">", line.who, line.start, escape(&line.words.iter().map(|(_, w)| *w).collect::<String>())).unwrap();
        for &(_, word) in line.words {
            let word = escape(word);
            write!(
                out,
                "<span class=\"word\" data-word=\"{word}\">{word}</span>"
            )
            .unwrap();
        }
        write!(out, "<small>{}</small>", escape(line.translation)).unwrap();
        if !line.echo.is_empty() {
            write!(out, "<i>{}</i>", escape(line.echo)).unwrap();
        }
        out.push_str("</button></li>\n");
    }
    out
}

fn render_html(path: &Path) -> io::Result<()> {
    let mut frames = String::from("[");
    let bureau = ClockBureau::open()?;
    for i in 0..=FRAMES {
        if i > 0 {
            frames.push(',');
        }
        let f = bureau.render(i * 1_000 / FPS)?;
        write!(
            frames,
            "[{},{},{},{},{},{},{},{},{}]",
            f.active,
            f.progress,
            f.blobs[0][0],
            f.blobs[0][1],
            f.blobs[1][0],
            f.blobs[1][1],
            f.blobs[2][0],
            f.blobs[2][1],
            f.hue
        )
        .unwrap();
    }
    frames.push(']');
    let html = TEMPLATE
        .replace("__FRAMES__", &frames)
        .replace("__LYRICS__", &lyrics_html())
        .replace("__SONG__", SONG)
        .replace("__FPS__", &FPS.to_string())
        .replace("__DURATION__", &DURATION.to_string());
    fs::write(path, html)
}

fn benchmark() -> io::Result<()> {
    let bureau = ClockBureau::open()?;
    const N: u64 = 2_000;
    let start = Instant::now();
    let direct: Vec<_> = (0..N).map(|i| frame_at(i * 17 % DURATION)).collect();
    let direct_elapsed = start.elapsed();
    let start = Instant::now();
    let paperwork: Vec<_> = (0..N)
        .map(|i| bureau.render(i * 17 % DURATION))
        .collect::<io::Result<_>>()?;
    let paperwork_elapsed = start.elapsed();
    if direct != paperwork {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "公文使歌词发生了意外变化",
        ));
    }
    println!("{N} 帧逐帧一致；直接: {direct_elapsed:?}；JSON 公文: {paperwork_elapsed:?}");
    println!("本机单次计时：比较的是文件往返叠加同一套逻辑，不是 SPW/JVM/GPU 帧率。");
    Ok(())
}

fn main() -> io::Result<()> {
    let mut args = env::args_os().skip(1);
    match (args.next(), args.next(), args.next()) {
        (None, None, None) => render_html(Path::new("slop-preview.html")),
        (Some(a), Some(path), None) if a == "--render" => render_html(Path::new(&path)),
        (Some(a), None, None) if a == "--benchmark" => benchmark(),
        _ => Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "用法：amll-rust-slop [--render HTML | --benchmark]",
        )),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn timeline_stops_during_silence_and_at_end() {
        assert_eq!(frame_at(399).active, -1);
        assert_eq!(frame_at(600).active, 0);
        assert_eq!(frame_at(2930).active, -1);
        assert_eq!(frame_at(3220).active, 1);
        assert_eq!(frame_at(u64::MAX), frame_at(DURATION));
        assert_eq!(frame_at(DURATION).active, -1);
    }

    #[test]
    fn time_within_word_is_fractional() {
        assert_eq!(frame_at(420).progress, 0);
        assert_eq!(frame_at(700).progress, 500);
        assert_eq!(frame_at(980).progress, 1000);
        assert_eq!(frame_at(1500).progress, 2000);
    }

    #[test]
    fn palette_moves_and_loops() {
        assert_ne!(frame_at(0).blobs, frame_at(900).blobs);
        assert_eq!(frame_at(0).blobs, frame_at(DURATION).blobs);
        assert_eq!(frame_at(0).hue, frame_at(DURATION).hue);
    }

    #[test]
    fn disk_bureau_cannot_improve_the_scene() -> io::Result<()> {
        let bureau = ClockBureau::open()?;
        for ms in [0, 400, 1200, 8000, u64::MAX] {
            assert_eq!(bureau.render(ms)?, frame_at(ms));
        }
        Ok(())
    }

    #[test]
    fn preview_escapes_markup() {
        assert_eq!(escape("<&\"'>"), "&lt;&amp;&quot;&#39;&gt;");
        assert_eq!(lyrics_html().matches("data-start=").count(), 4);
    }
}
