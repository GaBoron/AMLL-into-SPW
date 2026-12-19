//! CPU preparation of artwork and immutable Skia textures.
use crate::{guard, Result};
use jni::{
    objects::{JClass, JIntArray},
    sys::jintArray,
    JNIEnv,
};

macro_rules! bridge {
    ($method:ident, |$env:ident $(, $arg:ident : $ty:ty)* $(,)?| -> $ret:ty $body:block $(,)?) => {
        #[export_name=concat!("Java_io_github_gaboron_amllspw_cover_NativeCover_", stringify!($method))]
        #[allow(non_snake_case)]
        pub extern "system" fn $method(mut env: JNIEnv, _: JClass, $($arg : $ty),*) -> $ret {
            guard(&mut env, |$env| $body)
        }
    }
}

fn ints(env: &JNIEnv, array: &JIntArray) -> Result<Vec<i32>> {
    let mut values = vec![0; env.get_array_length(array)? as usize];
    env.get_int_array_region(array, 0, &mut values)?;
    Ok(values)
}

fn output(env: &JNIEnv, values: &[i32]) -> Result<jintArray> {
    let a = env.new_int_array(values.len().try_into()?)?;
    env.set_int_array_region(&a, 0, values)?;
    Ok(a.into_raw())
}

const SIZE: usize = 128;
const BLACK: i32 = -16777216;
fn rgb(p: i32) -> [i32; 3] {
    [(p >> 16) & 255, (p >> 8) & 255, p & 255]
}
fn pack([r, g, b]: [i32; 3]) -> i32 {
    BLACK | (r << 16) | (g << 8) | b
}
fn delta(a: i32, b: i32) -> i32 {
    let x = rgb(a);
    let y = rgb(b);
    (0..3).map(|i| (x[i] - y[i]).abs()).max().unwrap()
}
fn ramp(a: f32, b: f32, v: f32) -> f32 {
    let t = ((v - a) / (b - a)).clamp(0., 1.);
    t * t * (3. - 2. * t)
}
fn side(side: usize, depth: usize, along: usize) -> usize {
    match side {
        0 => along * SIZE + depth,
        1 => along * SIZE + (SIZE - 1 - depth),
        2 => depth * SIZE + along,
        _ => (SIZE - 1 - depth) * SIZE + along,
    }
}
fn source(env: &JNIEnv, pixels: &JIntArray) -> Result<Vec<i32>> {
    if env.get_array_length(pixels)? as usize != SIZE * SIZE {
        return Err("invalid artwork sample grid".into());
    }
    ints(env, pixels)
}
mod accent;
mod artwork;
mod decoder_cache;
mod field;
mod ink;
mod lab;
mod matte;
mod texture;
mod video;
