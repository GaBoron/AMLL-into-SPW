//! Publish only a complete decoder. Never replace an existing, foreign file.
use crate::Result;
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    path::{Path, PathBuf},
};

const EXECUTABLE: &str = if cfg!(windows) {
    "ffmpeg.exe"
} else {
    "ffmpeg"
};

fn validate(target: &Path, bytes: &[u8]) -> Result<()> {
    let metadata = target.symlink_metadata()?;
    if !metadata.is_file() || metadata.len() != bytes.len() as u64 {
        return Err("decoder cache conflict".into());
    }
    let mut data = Vec::with_capacity(bytes.len());
    File::open(target)?
        .take(bytes.len() as u64 + 1)
        .read_to_end(&mut data)?;
    if data != bytes {
        return Err("decoder cache content mismatch".into());
    }
    Ok(())
}

fn directory(base: &Path, bytes: &[u8]) -> Result<PathBuf> {
    if !base.is_absolute() || bytes.is_empty() {
        return Err("invalid bundled decoder".into());
    }
    fs::create_dir_all(base)?;
    let mut dir = base.to_owned();
    let platform = if cfg!(windows) {
        "windows-x64"
    } else {
        "linux-x64"
    };
    let digest = format!("{:x}", Sha256::digest(bytes));
    for part in ["AMLL into SPW", "video", platform, &digest] {
        dir.push(part);
        match fs::create_dir(&dir) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {}
            Err(e) => return Err(e.into()),
        }
        let meta = dir.symlink_metadata()?;
        if !meta.is_dir() {
            return Err("unexpected decoder cache path".into());
        }
        #[cfg(windows)]
        {
            use std::os::windows::fs::MetadataExt;
            if meta.file_attributes() & 0x400 != 0 {
                return Err("redirected decoder cache".into());
            }
        }
    }
    Ok(dir)
}

pub(super) fn install(base: &Path, bytes: &[u8]) -> Result<PathBuf> {
    let dir = directory(base, bytes)?;
    let output = dir.join(EXECUTABLE);
    if !output.try_exists()? {
        let pending = dir.join(format!("ffmpeg-{:016x}.pending", fastrand::u64(..)));
        let mut open = OpenOptions::new();
        open.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            open.mode(0o700);
        }
        let mut temp = open.open(&pending)?;
        let write = temp.write_all(bytes);
        drop(temp);
        // A competing plugin loader may already have installed this same build.
        let publish = write.and_then(|_| fs::hard_link(&pending, &output));
        let _ = fs::remove_file(&pending);
        if let Err(e) = publish {
            if e.kind() != std::io::ErrorKind::AlreadyExists {
                return Err(e.into());
            }
        }
    }
    validate(&output, bytes)?;
    Ok(output)
}

#[cfg(test)]
#[path = "../../../../test/cover_cache.rs"]
mod tests;
