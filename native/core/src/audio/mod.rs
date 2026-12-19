//! The JVM owns SPW decoder and sound device handles. All analysis, beat clocks,
//! PCM processing and routing policy operate on bounded audio blocks here.
use crate::Result;
use jni::{objects::JFloatArray, JNIEnv};

fn copy_samples(
    env: &JNIEnv,
    source: &JFloatArray,
    count: usize,
    target: &mut Vec<f32>,
) -> Result<()> {
    if count > 65536 {
        return Err("audio block too large".into());
    }
    target.resize(count, 0.0);
    if count > 0 {
        env.get_float_array_region(source, 0, target)?;
    }
    Ok(())
}
mod beats;
mod bridge;
mod pcm;
mod spectrum;
mod volume;

#[cfg(test)]
#[path = "../../../../test/audio.rs"]
mod tests;
