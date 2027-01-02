//! Only regular local files are passed to the explicitly selected demuxer.
//! A blocking frame read never holds the lock needed to kill FFmpeg on close.
use super::*;
use crate::handles::Store;
use jni::{
    objects::{JByteArray, JString},
    sys::{jbyteArray, jobjectArray, jstring},
};
use std::{
    fs,
    io::{BufRead, BufReader, Read},
    path::{Path, PathBuf},
    process::{Child, ChildStdout, Command, Stdio},
    sync::{Arc, Mutex},
};

const FORMATS: [(&str, &str); 8] = [
    ("mp4", "mov"),
    ("m4v", "mov"),
    ("mov", "mov"),
    ("webm", "matroska"),
    ("mkv", "matroska"),
    ("avi", "avi"),
    ("ts", "mpegts"),
    ("m2ts", "mpegts"),
];

fn identify(file: &Path) -> Option<(usize, &'static str)> {
    if !file.is_absolute() || !file.is_file() {
        return None;
    }
    let ext = file.extension()?.to_str()?;
    FORMATS
        .iter()
        .enumerate()
        .find_map(|(i, (suffix, demux))| suffix.eq_ignore_ascii_case(ext).then_some((i, *demux)))
        .filter(|_| fs::File::open(file).is_ok())
}

bridge!(formatVideo, |env, path: JString| -> jstring {
    let path: String = env.get_string(&path)?.into();
    match identify(Path::new(&path)) {
        Some((_, name)) => Ok(env.new_string(name)?.into_raw()),
        None => Ok(std::ptr::null_mut()),
    }
});

fn candidates(audio: &Path) -> Vec<(usize, PathBuf, &'static str)> {
    let mut files = Vec::new();
    let Some(stem) = audio.file_stem().and_then(|s| s.to_str()) else {
        return files;
    };
    let Some(dir) = audio.parent().and_then(|p| p.read_dir().ok()) else {
        return files;
    };
    let fold = |s: &str| {
        if cfg!(windows) {
            s.to_lowercase()
        } else {
            s.to_owned()
        }
    };
    let prefix = fold(&format!("{stem}.cover."));
    for entry in dir.flatten() {
        if !fold(&entry.file_name().to_string_lossy()).starts_with(&prefix) {
            continue;
        }
        let path = entry.path();
        if let Some((priority, format)) = identify(&path) {
            files.push((priority, path, format));
        }
    }
    files.sort_unstable();
    files
}

bridge!(sidecars, |env, path: JString| -> jobjectArray {
    let path: String = env.get_string(&path)?.into();
    let files = candidates(Path::new(&path));
    let out = env.new_object_array(
        (files.len() * 2).try_into()?,
        "java/lang/String",
        jni::objects::JObject::null(),
    )?;
    for (i, (_, file, format)) in files.iter().enumerate() {
        for (at, value) in [file.to_string_lossy().as_ref(), *format]
            .iter()
            .enumerate()
        {
            let s = env.auto_local(env.new_string(value)?);
            env.set_object_array_element(&out, (2 * i + at) as i32, s)?;
        }
    }
    Ok(out.into_raw())
});

bridge!(installDecoder, |env,
                         base: JString,
                         data: JByteArray|
 -> jstring {
    let base: String = env.get_string(&base)?.into();
    let bytes = env.convert_byte_array(data)?;
    let path = super::decoder_cache::install(Path::new(&base), &bytes)?;
    Ok(env.new_string(path.to_string_lossy())?.into_raw())
});

struct PipeState {
    reader: BufReader<ChildStdout>,
    line: String,
    rgba: Vec<u8>,
}

struct Decoder {
    child: Child,
    pipe: Arc<Mutex<PipeState>>,
}

impl Drop for Decoder {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}
static DECODERS: Store<Decoder> = Store::new();

bridge!(startVideo, |env,
                     executable: JString,
                     path: JString,
                     still: u8,
                     edge: i32|
 -> i64 {
    let executable: String = env.get_string(&executable)?.into();
    let path: String = env.get_string(&path)?.into();
    if !(1..=512).contains(&edge) || !Path::new(&executable).is_absolute() {
        return Err("invalid decoder request".into());
    }
    let (_, format) = identify(Path::new(&path)).ok_or("invalid video")?;
    let mut command = Command::new(executable);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x08000000);
    }
    command.args([
        "-hide_banner",
        "-loglevel",
        "error",
        "-nostdin",
        "-filter_threads",
        "1",
    ]);
    let mut filter = String::new();
    if still == 0 {
        command.args(["-stream_loop", "-1", "-readrate", "1"]);
        filter.push_str("fps=24,");
    }
    filter.push_str(&format!("scale=w='min({edge},iw)':h='min({edge},ih)':force_original_aspect_ratio=decrease:reset_sar=1"));
    command.args([
        "-protocol_whitelist",
        "file,pipe",
        "-f",
        format,
        "-threads",
        "2",
        "-max_pixels",
        "16777216",
        "-i",
        &path,
        "-map",
        "0:V:0",
        "-an",
        "-sn",
        "-dn",
        "-vf",
        &filter,
    ]);
    if still != 0 {
        command.args(["-frames:v", "1"]);
    }
    let mut child = command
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
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .stdout(Stdio::piped())
        .spawn()?;
    let pipe = Arc::new(Mutex::new(PipeState {
        reader: BufReader::with_capacity(65536, child.stdout.take().unwrap()),
        line: String::with_capacity(96),
        rgba: Vec::new(),
    }));
    DECODERS.insert(Decoder { child, pipe })
});

fn read_header_line<'a>(input: &mut impl BufRead, line: &'a mut String) -> Result<&'a str> {
    line.clear();
    let n = input.take(96).read_line(line)?;
    if n != 0 && line.pop() != Some('\n') {
        return Err("invalid video header".into());
    }
    Ok(line.as_str())
}

fn read_frame_into(
    input: &mut impl BufRead,
    poster: bool,
    line: &mut String,
    rgba: &mut Vec<u8>,
) -> Result<Option<[i32; 3]>> {
    if input.fill_buf()?.is_empty() {
        return Ok(None);
    }
    if read_header_line(input, line)? != "P7" {
        return Err("invalid video stream".into());
    }
    let mut width: Option<u32> = None;
    let mut height: Option<u32> = None;
    let mut depth_ok = false;
    let mut maxval_ok = false;
    let mut tupl_ok = false;
    for _ in 0..8 {
        let field = read_header_line(input, line)?;
        if field == "ENDHDR" {
            let w = width.ok_or("invalid RGBA video frame")?;
            let h = height.ok_or("invalid RGBA video frame")?;
            if !(1..=512).contains(&w)
                || !(1..=512).contains(&h)
                || !depth_ok
                || !maxval_ok
                || !tupl_ok
            {
                return Err("invalid RGBA video frame".into());
            }
            let size = (w * h * 4) as usize;
            rgba.resize(size, 0);
            input.read_exact(rgba)?;
            let glow = if poster {
                accent::accent(w, h, |x, y| {
                    let i = ((y * w + x) * 4) as usize;
                    i32::from_be_bytes([rgba[i + 3], rgba[i], rgba[i + 1], rgba[i + 2]])
                })[1]
            } else {
                -1
            };
            return Ok(Some([w as i32, h as i32, glow]));
        }
        if let Some((k, v)) = field.split_once(' ') {
            match k {
                "WIDTH" => width = Some(v.parse::<u32>()?),
                "HEIGHT" => height = Some(v.parse::<u32>()?),
                "DEPTH" => depth_ok = v == "4",
                "MAXVAL" => maxval_ok = v == "255",
                "TUPLTYPE" => tupl_ok = v == "RGB_ALPHA",
                _ => {}
            }
        }
    }
    Err("invalid PAM header".into())
}

#[cfg(test)]
struct Frame {
    info: [i32; 3],
    rgba: Vec<u8>,
}

#[cfg(test)]
fn frame(input: &mut impl BufRead, poster: bool) -> Result<Option<Frame>> {
    let mut line = String::with_capacity(96);
    let mut rgba = Vec::new();
    Ok(read_frame_into(input, poster, &mut line, &mut rgba)?.map(|info| Frame { info, rgba }))
}

bridge!(readRgba, |env,
                   id: i64,
                   poster: u8,
                   info: JIntArray|
 -> jbyteArray {
    let pipe = DECODERS.with(id, |d| Ok(d.pipe.clone()))?;
    let mut state = pipe.lock().map_err(|_| "invalid decoder pipe")?;
    let PipeState { reader, line, rgba } = &mut *state;
    match read_frame_into(reader, poster != 0, line, rgba)? {
        Some(frame_info) => {
            env.set_int_array_region(&info, 0, &frame_info)?;
            Ok(env.byte_array_from_slice(rgba)?.into_raw())
        }
        None => Ok(std::ptr::null_mut()),
    }
});

bridge!(stopVideo, |_env, id: i64| -> () { DECODERS.remove(id) });

#[cfg(test)]
#[path = "../../../../test/cover_video.rs"]
mod tests;

bridge!(modified, |env, path: JString| -> i64 {
    let path: String = env.get_string(&path)?.into();
    let Ok(stamp) = fs::metadata(path).and_then(|m| m.modified()) else {
        return Ok(i64::MIN);
    };
    let epoch = std::time::UNIX_EPOCH;
    Ok(match stamp.duration_since(epoch) {
        Ok(d) => d.as_nanos() as i64,
        Err(e) => -(e.duration().as_nanos().min(i64::MAX as u128) as i64),
    })
});
