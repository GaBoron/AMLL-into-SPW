use lofty::{config::ParseOptions, file::TaggedFileExt, probe::Probe, tag::ItemKey};
use std::path::Path;
pub struct Tags {
    pub lyrics: Vec<String>,
    pub cantonese: bool,
}
pub fn read(path: &Path) -> Option<Tags> {
    if !path.is_absolute() || !path.is_file() {
        return None;
    }
    let options = ParseOptions::new()
        .read_properties(false)
        .read_cover_art(false);
    let data = Probe::open(path).ok()?.options(options).read().ok()?;
    let mut found = Tags {
        lyrics: Vec::new(),
        cantonese: false,
    };
    for tag in data.tags() {
        for item in tag.items() {
            let Some(value) = item.value().text() else {
                continue;
            };
            match item.key() {
                ItemKey::Language => {
                    let lc = value.trim().to_lowercase();
                    found.cantonese |= matches!(lc.as_str(), "粤语" | "粵語" | "cantonese" | "yue")
                        || lc.starts_with("yue-")
                        || lc.starts_with("zh-yue");
                }
                ItemKey::Lyrics => {
                    if value.len() <= 4_000_000 {
                        found.lyrics.push(value.to_owned());
                    }
                }
                ItemKey::Unknown(name) => {
                    let key = name.rsplit(':').next().unwrap_or("").to_ascii_uppercase();
                    if matches!(
                        key.as_str(),
                        "LYRICS"
                            | "UNSYNCEDLYRICS"
                            | "SYNCEDLYRICS"
                            | "TTML"
                            | "TTMLLYRIC"
                            | "TTML_LYRICS"
                    ) && value.len() <= 4_000_000
                    {
                        found.lyrics.push(value.to_owned());
                    }
                }
                _ => {}
            }
        }
    }
    Some(found)
}
pub fn align_cantonese(rows: &mut [crate::mod_state::Row]) {
    for row in rows.iter_mut().filter(|r| r.romanization.is_empty()) {
        row.romanization = crate::culture::jyutping(&row.main);
    }
}
