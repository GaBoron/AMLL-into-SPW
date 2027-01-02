use super::*;
use crate::handles::Store;
use image::{imageops::FilterType, GenericImageView, ImageReader, Limits};
use jni::{
    objects::{JByteArray, JString},
    sys::{jbyteArray, jstring},
};
use sha2::{Digest, Sha256};
use std::{borrow::Cow, collections::VecDeque, io::Cursor, sync::LazyLock, time::Duration};

/// Indices identify JVM-owned Skia objects. Never hold a class loader or a
/// reference into a Java heap from this cache.
#[derive(Default)]
struct Cache {
    entries: VecDeque<(String, String, i32)>,
}
static CACHES: Store<Cache> = Store::new();

bridge!(newCache, |_env| -> i64 { CACHES.insert(Cache::default()) });

bridge!(freeCache, |_env, id: i64| -> () { CACHES.remove(id) });

bridge!(lookup, |env, id: i64, key: JString, by_digest: u8| -> i32 {
    let jstr = env.get_string(&key)?;
    let key = Cow::from(&jstr);
    let key = key.as_ref();
    CACHES.with(id, |cache| {
        let list = &mut cache.entries;
        let Some(at) = list
            .iter()
            .position(|(k, d, _)| if by_digest != 0 { d == key } else { k == key })
        else {
            return Ok(-1);
        };
        let entry = list.remove(at).unwrap();
        let slot = entry.2;
        list.push_back(entry);
        Ok(slot)
    })
});

bridge!(publish, |env,
                  id: i64,
                  key: JString,
                  digest: JString|
 -> i32 {
    let key: String = env.get_string(&key)?.into();
    let digest: String = env.get_string(&digest)?.into();
    CACHES.with(id, |cache| {
        let list = &mut cache.entries;
        let slot = if let Some(at) = list.iter().position(|e| e.0 == key) {
            list.remove(at).unwrap().2
        } else if list.len() >= 32 {
            list.pop_front().unwrap().2
        } else {
            list.len() as i32
        };
        list.push_back((key, digest, slot));
        Ok(slot)
    })
});

bridge!(fingerprint, |env, bytes: JByteArray| -> jstring {
    let digest = Sha256::digest(env.convert_byte_array(bytes)?);
    Ok(env.new_string(format!("{digest:x}"))?.into_raw())
});

/// Header: width, height, foreground, glow, four palette entries. Packed
/// straight ARGB pixels follow. Limit memory even for small compressed inputs.
fn decode(bytes: Vec<u8>) -> Option<Vec<i32>> {
    let mut reader = ImageReader::new(Cursor::new(bytes))
        .with_guessed_format()
        .ok()?;
    let mut limits = Limits::default();
    limits.max_image_width = Some(16384);
    limits.max_image_height = Some(16384);
    limits.max_alloc = Some(256 << 20);
    reader.limits(limits);
    let img = reader.decode().ok()?;
    let (w, h) = img.dimensions();
    if w == 0 || h == 0 {
        return None;
    }
    let argb = |[r, g, b, a]: [u8; 4]| i32::from_be_bytes([a, r, g, b]);
    let [foreground, glow] = accent::accent(w, h, |x, y| argb(img.get_pixel(x, y).0));
    let palette = [(20, 20), (75, 25), (25, 75), (70, 70)].map(|(x, y)| {
        let color = argb(img.get_pixel(w * x / 100, h * y / 100).0);
        pack(rgb(color).map(|c| c / 2 + 12))
    });
    let thumb = if w.max(h) > 512 {
        img.resize(512, 512, FilterType::CatmullRom)
    } else {
        img
    };
    let (tw, th) = thumb.dimensions();
    let mut out = Vec::with_capacity(8 + (tw * th) as usize);
    out.extend([tw as i32, th as i32, foreground, glow]);
    out.extend(palette);
    out.extend(thumb.into_rgba8().pixels().map(|p| argb(p.0)));
    Some(out)
}

bridge!(thumbnail, |env, bytes: JByteArray| -> jintArray {
    match decode(env.convert_byte_array(bytes)?) {
        Some(result) => output(env, &result),
        None => Ok(std::ptr::null_mut()),
    }
});

const MAX_RESPONSE: u64 = 8_000_000;

fn artwork_uri(url: &str) -> Option<ureq::http::Uri> {
    let uri = url.parse::<ureq::http::Uri>().ok()?;
    if !matches!(uri.scheme_str(), Some("http" | "https"))
        || uri.host()?.is_empty()
        || uri.authority()?.as_str().contains('@')
    {
        return None;
    }
    Some(uri)
}

static HTTP_AGENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
    let config = ureq::Agent::config_builder()
        .max_redirects(0)
        .timeout_connect(Some(Duration::from_secs(3)))
        .timeout_global(Some(Duration::from_secs(4)));
    // Keep the loopback-only test independent of workstation HTTP proxies.
    #[cfg(test)]
    let config = config.proxy(None);
    config.build().into()
});

fn fetch(url: &str) -> Option<Vec<u8>> {
    let uri = artwork_uri(url)?;
    let mut response = HTTP_AGENT.get(uri).call().ok()?;
    let size = response
        .headers()
        .get("content-length")
        .and_then(|h| h.to_str().ok())
        .and_then(|v| v.parse::<u64>().ok());
    if !response.status().is_success() || size.is_some_and(|n| n > MAX_RESPONSE) {
        return None;
    }
    response
        .body_mut()
        .with_config()
        .limit(MAX_RESPONSE)
        .read_to_vec()
        .ok()
}

bridge!(fetchArtwork, |env, url: JString| -> jbyteArray {
    let url: String = env.get_string(&url)?.into();
    match fetch(&url) {
        Some(bytes) => Ok(env.byte_array_from_slice(&bytes)?.into_raw()),
        None => Ok(std::ptr::null_mut()),
    }
});

#[cfg(test)]
#[path = "../../../../test/cover_artwork.rs"]
mod tests;
