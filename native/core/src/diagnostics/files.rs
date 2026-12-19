use crate::Result;
use regex::Regex;
use std::collections::VecDeque;
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::LazyLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use zip::{write::SimpleFileOptions, ZipWriter};

const MAX_FILES: usize = 8;
const MAX_BYTES: u64 = 2 * 1024 * 1024;
const DAY: Duration = Duration::from_secs(86400);
static NAME: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^amll-[1-9][0-9]*-[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}\.log$").unwrap()
});

fn directory(path: &Path) -> Result<()> {
    fs::create_dir_all(path)?;
    let info = fs::symlink_metadata(path)?;
    if !info.is_dir() || is_link(&info) {
        return Err("log directory unavailable".into());
    }
    Ok(())
}
fn is_link(info: &fs::Metadata) -> bool {
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        info.file_attributes() & 0x400 != 0
    }
    #[cfg(not(windows))]
    {
        info.is_symlink()
    }
}

fn open_log(path: &Path) -> Result<File> {
    let mut options = OpenOptions::new();
    options.read(true);
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt;
        options.custom_flags(0x00200000); // FILE_FLAG_OPEN_REPARSE_POINT
    }
    #[cfg(target_os = "linux")]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(0x20000); // O_NOFOLLOW on x86_64 and aarch64
    }
    let file = options.open(path)?;
    let info = file.metadata()?;
    if !info.is_file() || is_link(&info) {
        return Err("invalid log entry".into());
    }
    Ok(file)
}

struct Active {
    path: PathBuf,
    file: File,
    until: SystemTime,
    size: u64,
}
pub(super) struct Logs {
    root: PathBuf,
    active: Option<Active>,
    pending: VecDeque<(SystemTime, String)>,
    retry: SystemTime,
}

impl Logs {
    pub(super) fn new(root: PathBuf) -> Self {
        Self {
            root,
            active: None,
            pending: VecDeque::new(),
            retry: UNIX_EPOCH,
        }
    }
    fn entries(&self) -> Result<Vec<(SystemTime, PathBuf)>> {
        let dir = self.root.join("logs");
        directory(&dir)?;
        let mut entries = vec![];
        for entry in fs::read_dir(&dir)?.flatten() {
            if !NAME.is_match(&entry.file_name().to_string_lossy()) {
                continue;
            }
            if let Ok(info) = fs::symlink_metadata(entry.path()) {
                if info.is_file() && !is_link(&info) {
                    entries.push((info.modified()?, entry.path()));
                }
            }
        }
        entries.sort_by_key(|x| std::cmp::Reverse(x.0));
        Ok(entries)
    }

    pub(super) fn maintain(&mut self, now: SystemTime, reserve: usize) -> Result<bool> {
        let cutoff = now - DAY * 7;
        self.pending.retain(|(time, _)| *time >= cutoff);
        let logs = self.entries()?;
        let mut count = logs.len();
        for (i, (time, path)) in logs.into_iter().enumerate() {
            if i + reserve < MAX_FILES && time >= cutoff {
                continue;
            }
            if self.active.as_ref().is_some_and(|a| a.path == path) {
                if time >= cutoff {
                    continue;
                }
                self.active = None;
            }
            // Other live instances hold an exclusive lock until rotation.
            let Ok(file) = open_log(&path) else { continue };
            if file.try_lock().is_ok() && fs::remove_file(&path).is_ok() {
                count -= 1;
            }
        }
        Ok(count + reserve <= MAX_FILES)
    }

    fn write(&mut self, now: SystemTime, record: &str) -> Result<()> {
        if self
            .active
            .as_ref()
            .is_none_or(|a| now >= a.until || a.size + record.len() as u64 > MAX_BYTES)
        {
            self.active = None;
            if !self.maintain(now, 1)? {
                return Err("log capacity reached".into());
            }
            let id = format!("{:032x}", fastrand::u128(..));
            let path = self.root.join("logs").join(format!(
                "amll-{}-{}-{}-{}-{}-{}.log",
                std::process::id(),
                &id[..8],
                &id[8..12],
                &id[12..16],
                &id[16..20],
                &id[20..]
            ));
            let file = File::options()
                .create_new(true)
                .read(true)
                .write(true)
                .open(&path)?;
            file.try_lock()?;
            self.active = Some(Active {
                path,
                file,
                until: now + DAY,
                size: 0,
            });
        }
        let active = self.active.as_mut().unwrap();
        active.file.write_all(record.as_bytes())?;
        active.size += record.len() as u64;
        Ok(())
    }

    pub(super) fn append(&mut self, now: SystemTime, record: String) {
        if now >= self.retry {
            if self.write(now, &record).is_ok() {
                return;
            }
            self.active = None;
            self.retry = now + Duration::from_secs(60);
        }
        if self.pending.len() == 128 {
            self.pending.pop_front();
        }
        self.pending.push_back((now, record));
    }

    pub(super) fn export(&mut self, now: SystemTime) -> Result<Option<PathBuf>> {
        let cutoff = now - DAY * 7;
        self.pending.retain(|(t, _)| *t >= cutoff);
        let files = match self.entries() {
            Ok(entries) => entries
                .into_iter()
                .filter(|(t, _)| *t >= cutoff)
                .take(MAX_FILES)
                .collect::<Vec<_>>(),
            Err(_) if !self.pending.is_empty() => vec![],
            Err(_) if self.root.join("logs").is_file() => vec![],
            Err(e) => return Err(e),
        };
        if files.is_empty() && self.pending.is_empty() {
            return Ok(None);
        }
        let dir = self.root.join("exports");
        directory(&dir)?;
        let path = dir.join(format!(
            "AMLL-logs-{}-{:016x}.zip",
            now.duration_since(UNIX_EPOCH)?.as_millis(),
            fastrand::u64(..)
        ));
        let partial = path.with_extension("part");
        let file = File::create_new(&partial)?;
        let result = self.archive(file, &files).and_then(|_| {
            fs::rename(&partial, &path)?;
            Ok(Some(path))
        });
        if result.is_err() {
            let _ = fs::remove_file(partial);
        }
        result
    }

    fn archive(&mut self, file: File, logs: &[(SystemTime, PathBuf)]) -> Result<()> {
        use std::io::{Seek, SeekFrom};
        let mut zip = ZipWriter::new(file);
        let options =
            SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
        for (_, path) in logs.iter().rev() {
            let mut input = if let Some(a) = self.active.as_ref().filter(|a| &a.path == path) {
                a.file.try_clone()?
            } else {
                open_log(path)?
            };
            input.seek(SeekFrom::Start(0))?;
            let mut bytes = vec![];
            input.take(MAX_BYTES).read_to_end(&mut bytes)?;
            zip.start_file(path.file_name().unwrap().to_string_lossy(), options)?;
            zip.write_all(&bytes)?;
        }
        if !self.pending.is_empty() {
            zip.start_file("unsaved.log", options)?;
            for (_, record) in &self.pending {
                zip.write_all(record.as_bytes())?
            }
        }
        zip.finish()?.sync_all()?;
        Ok(())
    }
}
