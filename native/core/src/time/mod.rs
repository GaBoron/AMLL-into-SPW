//! Playback, lyric selection and animation math. Clocks receive JVM monotonic
//! timestamps so event delivery and the display use the same time domain.
macro_rules! bridge {
    ($name:ident, |$env:ident $(, $arg:ident : $type:ty)* $(,)?| -> $ret:ty $body:block $(,)?) => {
        #[allow(non_snake_case)]
        #[export_name = concat!("Java_io_github_gaboron_amllspw_timeline_NativeTime_", stringify!($name))]
        pub extern "system" fn $name(mut env: jni::JNIEnv, _: jni::objects::JObject, $($arg:$type),*) -> $ret {
            crate::guard(&mut env, |$env| $body)
        }
    };
}

mod clock;
mod frame;
mod interlude;
mod motion;
mod timeline;
mod words;
