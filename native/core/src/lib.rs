//! Native engine. No cached JNIEnv, JNI object references or raw pointer handles.
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

pub type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;

pub fn guard<'local, T: Default>(
    env: &mut JNIEnv<'local>,
    call: impl FnOnce(&mut JNIEnv<'local>) -> Result<T>,
) -> T {
    let message = match catch_unwind(AssertUnwindSafe(|| call(env))) {
        Ok(Ok(value)) => return value,
        Ok(Err(err)) => err.to_string(),
        Err(_) => "AMLL engine panic".to_owned(),
    };
    if !env.exception_check().unwrap_or(true) {
        let _ = env.throw_new("java/lang/IllegalStateException", message);
    }
    T::default()
}
mod audio;
mod blur;
mod cover;
mod diagnostics;
mod fluid;
mod fonts;
mod handles;
mod japanese;
mod layout;
mod lyrics;
mod media;
mod poetry;
mod time;
