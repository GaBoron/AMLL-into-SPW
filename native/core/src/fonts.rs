//! Inspect collection metadata before Skia opens a single selected face.
//! The cache retains descriptors only. Skia owns the font bytes after transfer.
use crate::{guard, handles::Store, Result};
use jni::{
    objects::{JIntArray, JObject, JString},
    sys::jbyteArray,
    JNIEnv,
};
use std::{
    fs::{self, File},
    io::Read,
    path::{Path, PathBuf},
    time::SystemTime,
};

const MAX_BYTES: u64 = 128 * 1024 * 1024;

#[derive(Debug, PartialEq)]
struct Stamp {
    path: PathBuf,
    size: u64,
    modified: SystemTime,
    created: Option<SystemTime>,
    #[cfg(unix)]
    file_id: (u64, u64),
}

impl Stamp {
    fn read(path: &Path, metadata: fs::Metadata) -> Result<Self> {
        if !metadata.is_file() || !(12..=MAX_BYTES).contains(&metadata.len()) {
            return Err("字体文件为空、过大或不是普通文件（最大 128 MiB）".into());
        }
        #[cfg(unix)]
        use std::os::unix::fs::MetadataExt;
        Ok(Self {
            path: path.to_owned(),
            size: metadata.len(),
            modified: metadata.modified()?,
            created: metadata.created().ok(),
            #[cfg(unix)]
            file_id: (metadata.dev(), metadata.ino()),
        })
    }
}

#[derive(Clone, Copy)]
struct Face {
    weight: u16,
    italic: bool,
    axis: Option<(f32, f32)>,
}

impl Face {
    fn weight_for(self, requested: u16) -> u16 {
        self.axis
            .map(|(lo, hi)| f32::from(requested).clamp(lo, hi) as u16)
            .unwrap_or(self.weight)
            .clamp(1, 1000)
    }

    fn parse(font: &[u8], offset: usize) -> Result<Self> {
        let header = block(font, offset, 12)?;
        if !matches!(
            &header[..4],
            b"\x00\x01\x00\x00" | b"OTTO" | b"true" | b"typ1"
        ) {
            return Err("字体文件损坏或格式不受支持".into());
        }
        let count = usize::from(short(header, 4)?);
        if !(1..=4095).contains(&count) {
            return Err("字体包含无效的表数量".into());
        }
        let mut head = None;
        let mut os2 = None;
        let mut fvar = None;
        let (records, _) = block(font, offset + 12, count * 16)?.as_chunks::<16>();
        for entry in records {
            let table = block(font, number(entry, 8)?, number(entry, 12)?)?;
            let slot = match &entry[..4] {
                b"OS/2" => &mut os2,
                b"head" => &mut head,
                b"fvar" => &mut fvar,
                _ => continue,
            };
            if slot.replace(table).is_some() {
                return Err("字体包含重复的样式表".into());
            }
        }
        let style = head.map(|table| short(table, 44)).transpose()?.unwrap_or(0);
        let selection = os2.map(|table| short(table, 62)).transpose()?.unwrap_or(0);
        let weight = os2
            .map(|table| short(table, 4))
            .transpose()?
            .unwrap_or(if style & 1 != 0 { 700 } else { 400 });
        if !(1..=1000).contains(&weight) {
            return Err("字体的字重信息无效".into());
        }
        Ok(Self {
            weight,
            italic: style & 2 != 0 || selection & 0x201 != 0,
            axis: fvar.map(weight_axis).transpose()?.flatten(),
        })
    }
}

fn block(bytes: &[u8], start: usize, size: usize) -> Result<&[u8]> {
    bytes
        .get(start..start.saturating_add(size))
        .ok_or_else(|| "字体表数据不完整".into())
}

fn short(data: &[u8], at: usize) -> Result<u16> {
    Ok(u16::from_be_bytes(block(data, at, 2)?.try_into()?))
}

fn number(data: &[u8], at: usize) -> Result<usize> {
    Ok(u32::from_be_bytes(block(data, at, 4)?.try_into()?) as usize)
}

fn weight_axis(table: &[u8]) -> Result<Option<(f32, f32)>> {
    let header = block(table, 0, 16)?;
    let count = usize::from(short(header, 8)?);
    if short(header, 0)? != 1 || count == 0 {
        return Ok(None);
    }
    let offset = usize::from(short(header, 4)?);
    let stride = usize::from(short(header, 10)?);
    if stride < 20 || offset < 16 {
        return Err("字体可变轴数据不完整".into());
    }
    for axis in block(table, offset, count * stride)?.chunks_exact(stride) {
        if &axis[..4] != b"wght" {
            continue;
        }
        let lo = i32::from_be_bytes(axis[4..8].try_into()?) as f32 / 65536.;
        let hi = i32::from_be_bytes(axis[12..16].try_into()?) as f32 / 65536.;
        if lo > hi {
            return Err("字体字重轴范围无效".into());
        }
        return Ok(Some((lo, hi)));
    }
    Ok(None)
}

fn faces(bytes: &[u8]) -> Result<Vec<Face>> {
    let header = block(bytes, 0, 12)?;
    if &header[..4] != b"ttcf" {
        return Ok(vec![Face::parse(bytes, 0)?]);
    }
    let count = number(header, 8)?;
    if !(1..=128).contains(&count) {
        return Err("字体集合包含无效的字体数量".into());
    }
    let (entries, _) = block(bytes, 12, count * 4)?.as_chunks::<4>();
    entries
        .iter()
        .map(|entry| Face::parse(bytes, number(entry, 0)?))
        .collect()
}

fn select(faces: &[Face], requested: u16) -> Result<[i32; 4]> {
    let (index, face) = faces
        .iter()
        .enumerate()
        .min_by_key(|(_, face)| (face.weight_for(requested).abs_diff(requested), face.italic))
        .ok_or("字体集合为空")?;
    Ok([
        index as i32,
        i32::from(face.weight_for(requested)),
        face.italic as i32,
        face.axis.is_some() as i32,
    ])
}

#[derive(Default)]
struct Cache {
    stamp: Option<Stamp>,
    faces: Vec<Face>,
}

impl Cache {
    fn read(&self, path: &Path) -> Result<Option<(Self, Vec<u8>)>> {
        let extension = path
            .extension()
            .and_then(|v| v.to_str())
            .unwrap_or_default();
        if !["ttf", "ttc", "otf", "otc"]
            .iter()
            .any(|ext| extension.eq_ignore_ascii_case(ext))
        {
            return Err("请选择 TTF、OTF、TTC 或 OTC 字体文件".into());
        }
        let stamp = Stamp::read(path, fs::metadata(path)?)?;
        if self.stamp.as_ref() == Some(&stamp) {
            return Ok(None);
        }
        let mut file = File::open(path)?;
        let mut bytes = vec![0; stamp.size as usize];
        file.read_exact(&mut bytes)?;
        if file.read(&mut [0])? != 0 || Stamp::read(path, file.metadata()?)? != stamp {
            return Err("字体文件在读取时发生变化，请重新选择".into());
        }
        Ok(Some((
            Self {
                stamp: Some(stamp),
                faces: faces(&bytes)?,
            },
            bytes,
        )))
    }
}

static FONTS: Store<Cache> = Store::new();

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeFonts_create(
    mut env: JNIEnv,
    _: JObject,
) -> i64 {
    guard(&mut env, |_| FONTS.insert(Cache::default()))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeFonts_release(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
) {
    guard(&mut env, |_| FONTS.remove(id))
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeFonts_resolve(
    mut env: JNIEnv,
    _: JObject,
    id: i64,
    path: JString,
    weight: i32,
    output: JIntArray,
) -> jbyteArray {
    guard(&mut env, |env| {
        let path: String = env.get_string(&path)?.into();
        let requested = u16::try_from(weight)?;
        FONTS.with(id, |cache| {
            if let Some((next, bytes)) = cache.read(Path::new(&path))? {
                env.set_int_array_region(&output, 0, &select(&next.faces, requested)?)?;
                let result = env.byte_array_from_slice(&bytes)?;
                *cache = next;
                Ok(result.into_raw())
            } else {
                env.set_int_array_region(&output, 0, &select(&cache.faces, requested)?)?;
                Ok(std::ptr::null_mut())
            }
        })
    })
}

#[cfg(test)]
#[path = "../../../test/fonts.rs"]
mod tests;
