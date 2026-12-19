use crate::guard;
use jni::{
    objects::{JClass, JString},
    sys::jintArray,
    JNIEnv,
};
use lofty::{
    config::ParseOptions,
    file::{AudioFile, FileType, TaggedFileExt},
    probe::Probe,
};

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_NativeQuality_read(
    mut env: JNIEnv,
    _: JClass,
    path: JString,
) -> jintArray {
    guard(&mut env, |env| {
        let path: String = env.get_string(&path)?.into();
        let file = Probe::open(path)?
            .options(ParseOptions::new().read_tags(false).read_cover_art(false))
            .read()?;
        let data = file.properties();
        let lossless = matches!(
            file.file_type(),
            FileType::Aiff | FileType::Wav | FileType::Flac | FileType::Ape | FileType::WavPack
        ) || file.file_type() == FileType::Mp4 && data.bit_depth().is_some();
        let output = env.new_int_array(4)?;
        env.set_int_array_region(
            &output,
            0,
            &[
                lossless as i32,
                data.bit_depth().unwrap_or_default().into(),
                data.sample_rate().unwrap_or_default() as i32,
                data.audio_bitrate()
                    .or(data.overall_bitrate())
                    .unwrap_or_default() as i32,
            ],
        )?;
        Ok(output.into_raw())
    })
}
