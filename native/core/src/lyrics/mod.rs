//! Entire lyric documents cross JNI at load or export. No layout objects enter the engine.
mod alignment;
mod cantonese;
mod kana;
mod korean;
mod model;
mod original;
mod readings;
mod secondary;
mod sources;
mod ttml;
mod voices;
mod writer;

use crate::{guard, Result};
use jni::{
    objects::{JByteArray, JObject},
    sys::jbyteArray,
    JNIEnv,
};
use model::*;
use serde::{Deserialize, Serialize};

fn default_true() -> bool {
    true
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "camelCase")]
enum Request {
    Ttml {
        text: String,
    },
    Local {
        path: String,
    },
    Languages {
        path: String,
    },
    Spl {
        text: String,
        duration: i64,
    },
    Host {
        rows: Vec<sources::HostRow>,
        cantonese: bool,
        #[serde(default = "default_true")]
        split: bool,
    },
    Split {
        lines: Vec<Line>,
        cantonese: bool,
    },
    Original {
        document: Document,
    },
    Prepare {
        document: Document,
        vocals: bool,
        japanese: bool,
        #[serde(default)]
        furigana: bool,
        cantonese: bool,
        korean: bool,
        languages: Vec<String>,
    },
    Cantonese {
        languages: Vec<String>,
    },
    Write {
        document: Document,
    },
    Plain {
        document: Document,
        translations: bool,
        language: String,
    },
    Instrumental {
        texts: Vec<String>,
    },
    Display {
        lines: Vec<Line>,
        language: String,
    },
}

#[derive(Serialize)]
struct DisplayLine<'a> {
    translation: &'a str,
    ruby: Vec<Annotation>,
}

fn encode(value: impl Serialize) -> Result<Vec<u8>> {
    Ok(serde_json::to_vec(&value)?)
}
fn process(request: Request) -> Result<Vec<u8>> {
    match request {
        Request::Ttml { text } => encode(ttml::parse(&text)),
        Request::Local { path } => encode(sources::local(path.as_ref())),
        Request::Languages { path } => encode(sources::languages(path.as_ref())),
        Request::Spl { text, duration } => encode(sources::spl(&text, duration)),
        Request::Host {
            rows,
            cantonese,
            split,
        } => encode(sources::host(rows, cantonese, split)),
        Request::Split {
            mut lines,
            cantonese,
        } => {
            secondary::split(&mut lines, cantonese);
            encode(lines)
        }
        Request::Original { mut document } => {
            original::optimize(&mut document);
            encode(document)
        }
        Request::Prepare {
            mut document,
            vocals,
            japanese,
            furigana,
            cantonese,
            korean,
            languages,
        } => {
            if vocals {
                voices::apply(&mut document);
            }
            readings::annotate(&mut document, japanese, furigana, cantonese, korean, &languages);
            encode(document)
        }
        Request::Cantonese { languages } => encode(cantonese::matches(&languages)),
        Request::Write { document } => encode(writer::write(&document)),
        Request::Plain {
            document,
            translations,
            language,
        } => encode(document.plain(&language, translations)),
        Request::Instrumental { texts } => encode(instrumental(&texts)),
        Request::Display { lines, language } => encode(
            lines
                .iter()
                .map(|line| DisplayLine {
                    translation: line.translation(&language),
                    ruby: line.ruby(),
                })
                .collect::<Vec<_>>(),
        ),
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_lyrics_LyricEngine_exchange(
    mut env: JNIEnv,
    _: JObject,
    request: JByteArray,
) -> jbyteArray {
    guard(&mut env, |env| {
        let bytes = env.convert_byte_array(&request)?;
        let req = serde_json::from_slice(&bytes).map_err(|_| "Invalid lyric request")?;
        let reply = process(req)?;
        Ok(env.byte_array_from_slice(&reply)?.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_lyrics_LyricEngine_awaitingSince(
    _: JNIEnv,
    _: JObject,
    since: i64,
    now: i64,
    missing: u8,
    published: u8,
) -> i64 {
    if published != 0 || missing == 0 {
        i64::MIN
    } else if since == i64::MIN {
        now
    } else if now.wrapping_sub(since) >= 1_000_000_000 {
        i64::MIN
    } else {
        since
    }
}
