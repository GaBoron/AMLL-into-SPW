#[cfg(windows)]
use std::os::windows::process::CommandExt;
use std::{
    io::{self, BufRead, BufReader, Read},
    path::{Path, PathBuf},
    process::{Child, Command, Stdio},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
};

#[derive(Clone)]
pub struct Frame {
    pub width: i32,
    pub height: i32,
    pub bgra: Vec<u8>,
}
fn pam(input: &mut impl BufRead) -> io::Result<Option<Frame>> {
    fn invalid() -> io::Error {
        io::Error::new(io::ErrorKind::InvalidData, "PAM dimensions/header")
    }
    fn line(input: &mut impl BufRead) -> io::Result<String> {
        let mut s = String::new();
        input.take(96).read_line(&mut s)?;
        Ok(s)
    }
    let magic = line(input)?;
    if magic.is_empty() {
        return Ok(None);
    }
    if magic.trim_end() != "P7" {
        return Err(invalid());
    }
    let mut width = None;
    let mut height = None;
    let mut depth = None;
    let mut max = None;
    for _ in 0..9 {
        let s = line(input)?;
        let s = s.trim_end();
        if s == "ENDHDR" {
            let (w, h): (usize, usize) = (width.ok_or_else(invalid)?, height.ok_or_else(invalid)?);
            if w == 0 || h == 0 || w > 512 || h > 512 || depth != Some(4) || max != Some(255) {
                return Err(invalid());
            }
            let mut bytes = vec![0; w * h * 4];
            input.read_exact(&mut bytes)?;
            for px in bytes.chunks_exact_mut(4) {
                px.swap(0, 2);
            }
            return Ok(Some(Frame {
                width: w as i32,
                height: h as i32,
                bgra: bytes,
            }));
        }
        if let Some((k, v)) = s.split_once(' ') {
            match k {
                "WIDTH" => width = v.parse().ok(),
                "HEIGHT" => height = v.parse().ok(),
                "DEPTH" => depth = v.parse::<u8>().ok(),
                "MAXVAL" => max = v.parse::<u8>().ok(),
                _ => {}
            }
        }
    }
    Err(invalid())
}
pub struct Movie {
    pub path: PathBuf,
    done: Arc<AtomicBool>,
    cancel: Arc<AtomicBool>,
    child: Arc<Mutex<Option<Child>>>,
    recent: Arc<Mutex<Option<Arc<Frame>>>>,
}
impl Movie {
    pub fn open(decoder: &Path, path: &Path, still: bool) -> Option<Self> {
        let rank = crate::algorithms::cover_demuxer(path.extension()?.to_str()?)?;
        let format = [
            "mov", "mov", "mov", "matroska", "matroska", "avi", "mpegts", "mpegts",
        ][rank as usize];
        let mut command = Command::new(decoder);
        #[cfg(windows)]
        command.creation_flags(0x08000000);
        command.args([
            "-hide_banner",
            "-loglevel",
            "error",
            "-nostdin",
            "-filter_threads",
            "1",
        ]);
        if !still {
            command.args(["-stream_loop", "-1", "-readrate", "1"]);
        }
        command
            .args([
                "-protocol_whitelist",
                "file,pipe",
                "-f",
                format,
                "-threads",
                "2",
                "-max_pixels",
                "16777216",
                "-i",
            ])
            .arg(path)
            .args([
                "-map",
                "0:V:0",
                "-an",
                "-sn",
                "-dn",
                "-vf",
                if still {
                    "scale=320:320:force_original_aspect_ratio=decrease:reset_sar=1"
                } else {
                    "fps=24,scale=320:320:force_original_aspect_ratio=decrease:reset_sar=1"
                },
            ]);
        if still {
            command.args(["-frames:v", "1"]);
        }
        command
            .args([
                "-threads",
                "1",
                "-c:v",
                "pam",
                "-pix_fmt",
                "rgba",
                "-f",
                "image2pipe",
                "pipe:1",
            ])
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        let mut process = command.spawn().ok()?;
        let stdout = process.stdout.take()?;
        let cancel = Arc::new(AtomicBool::new(false));
        let child = Arc::new(Mutex::new(Some(process)));
        let recent = Arc::new(Mutex::new(None));
        let done = Arc::new(AtomicBool::new(false));
        let finish = done.clone();
        let (stop, proc, frames) = (cancel.clone(), child.clone(), recent.clone());
        let spawned = std::thread::Builder::new()
            .name("amll-rust-cover-decoder".into())
            .spawn(move || {
                let mut input = BufReader::new(stdout);
                while !stop.load(Ordering::Relaxed) {
                    let Ok(Some(frame)) = pam(&mut input) else {
                        break;
                    };
                    if let Ok(mut g) = frames.lock() {
                        *g = Some(Arc::new(frame));
                    }
                }
                finish.store(true, Ordering::Release);
                if let Ok(mut g) = proc.lock()
                    && let Some(mut child) = g.take()
                {
                    let _ = child.kill();
                    let _ = child.wait();
                }
            });
        let movie = Self {
            path: path.to_path_buf(),
            done,
            cancel,
            child,
            recent,
        };
        spawned.ok()?;
        Some(movie)
    }
    pub fn failed(&self) -> bool {
        self.done.load(Ordering::Acquire) && self.frame().is_none()
    }
    pub fn frame(&self) -> Option<Arc<Frame>> {
        self.recent.lock().ok()?.clone()
    }
}
impl Drop for Movie {
    fn drop(&mut self) {
        self.cancel.store(true, Ordering::Relaxed);
        if let Ok(mut g) = self.child.lock()
            && let Some(child) = g.as_mut()
        {
            let _ = child.kill();
        }
    }
}
#[test]
fn pam_swaps_rgba_to_windows_bgra() {
    let mut src =
        b"P7\nWIDTH 1\nHEIGHT 1\nDEPTH 4\nMAXVAL 255\nTUPLTYPE RGB_ALPHA\nENDHDR\n".to_vec();
    src.extend([1, 2, 3, 255]);
    let mut input = std::io::Cursor::new(src);
    let frame = pam(&mut input).unwrap().unwrap();
    assert_eq!(frame.bgra, [3, 2, 1, 255]);
    assert!(pam(&mut input).unwrap().is_none());
}
pub fn still(bytes: &[u8]) -> Option<Frame> {
    use image::{ImageReader, Limits};
    let mut reader = ImageReader::new(std::io::Cursor::new(bytes))
        .with_guessed_format()
        .ok()?;
    let mut limits = Limits::default();
    limits.max_image_width = Some(4096);
    limits.max_image_height = Some(4096);
    limits.max_alloc = Some(72 * 1024 * 1024);
    reader.limits(limits);
    let picture = reader.decode().ok()?.thumbnail(384, 384).into_rgba8();
    let width = picture.width() as i32;
    let height = picture.height() as i32;
    let mut bgra = picture.into_raw();
    for pixel in bgra.chunks_exact_mut(4) {
        pixel.swap(0, 2);
    }
    Some(Frame {
        width,
        height,
        bgra,
    })
}
